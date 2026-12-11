import SwiftUI
import CryptoKit
import Security
import Darwin
import AppKit
import CoreWLAN
import CoreLocation
import CoreImage.CIFilterBuiltins
import UniformTypeIdentifiers

struct PhoneBattery: Decodable, Equatable, Sendable { let percent: Int; let charging: Bool }
struct PhoneNotificationCount: Decodable, Equatable, Identifiable, Sendable { let app: String; let count: Int; var id: String { app } }
struct PhoneTelemetry: Decodable, Equatable, Sendable { let battery: PhoneBattery?; let notifications: [PhoneNotificationCount]?; var storage: ConnectStorageSample? = nil }
struct Device: Decodable, Identifiable, Equatable, Sendable { let id: String; let name: String; let permanent: Bool; let online: Bool; var route: String? = nil; var paused: Bool? = nil; var connectionState: String? = nil; var telemetry: PhoneTelemetry? = nil; var lastSeen: Double? = nil; var permissions: ConnectDevicePermissions? = nil }
struct CancelledTransfer: Decodable, Sendable { let id: String; let batch: String; let owner: String; let direction: String }
struct Snapshot: Decodable, Sendable { let pairings: [PairRequest]; let devices: [Device]; let received: [Item]?; let pending: [Item]; let offers: [Item]?; let historyRevision: String?; let addresses: [String]; let service: String; let directJoin: DirectJoin?; let directReturn: DirectReturn?; let macPaused: Bool?; let cancelledTransfers: [CancelledTransfer]? }
typealias SharedEngine = SharedConnectDescriptor
typealias ClientLease = SharedConnectLease
struct ComponentInfo: Decodable { let engineVersion: String; let adminAPI: Int; let peerProtocol: Int; let stateFormat: Int; let payloadSHA256: String?; let bluetoothClipboardAPI: Int?; let bluetoothDirectOfferAPI: Int?; let remoteFilesAPI: Int?; let remoteCatalogAPI: Int?; let remotePreviewAPI: Int? }

@MainActor final class Model: ObservableObject {
    @Published var bluetoothOffline = UserDefaults.standard.bool(forKey:"bluetoothOfflineRC5") {
        didSet { UserDefaults.standard.set(bluetoothOffline, forKey:"bluetoothOfflineRC5"); if !bluetoothOffline { offlineBluetooth.stop() } else { Task { await refresh() } } }
    }
    private var pairingRelayUntil = Date.distantPast
    private var forgottenRelayUntil = Date.distantPast
    private var pairingRelayRequests = Set<String>()
    @Published private(set) var bluetoothStatus = "Bluetooth offline sharing off"
    private lazy var offlineBluetooth: BluetoothOfflineController = {
        let controller = BluetoothOfflineController()
        controller.status = { [weak self] value in if self?.bluetoothStatus != value { NSLog("DropShelfConnect Bluetooth: %@", value) }; self?.bluetoothStatus = value }
        return controller
    }()
    private func reconcileBluetooth(_ snapshot: Snapshot) {
        // Only the verified engine's fixed peer listener; never its admin port.
        let foreground = NSApp.windows.contains { $0.isVisible && !$0.isMiniaturized && $0.canBecomeMain }
        // On a capable signed engine keep discovery available during foreground LAN use,
        // so an explicit private-hotspot invitation can arrive without waiting for the LAN lease to expire.
        guard ConnectBluetoothHostPolicy.relayAllowed(ready:ready,fresh:stateFresh,primary:primaryClient,verified:selectionStillActive(),adminPort:adminPort), ConnectBluetoothHostPolicy.validService(snapshot.service) else { offlineBluetooth.stop(); return }
        if Date() < forgottenRelayUntil && offlineBluetooth.hasRelay && snapshot.devices.isEmpty { offlineBluetooth.suspendDiscovery(); bluetoothStatus = "Finishing forget · existing control only"; return }
        if globalPaused || snapshot.macPaused == true || (Date() >= explicitResumeUntil && !snapshot.devices.isEmpty && snapshot.devices.allSatisfy { $0.paused == true }) {
            offlineBluetooth.suspendDiscovery(); bluetoothStatus = "Paused · pairing kept"; return
        }
        if Date() < pairingRelayUntil && !snapshot.pairings.isEmpty {
            for request in snapshot.pairings where pairingRelayRequests.insert(request.request).inserted { pairingRelayUntil = Date().addingTimeInterval(125) }
        }
        let pairing = foreground && Date() < pairingRelayUntil
        let trusted = bluetoothOffline && snapshot.devices.contains(where: { $0.permanent && ($0.paused != true || Date() < explicitResumeUntil) })
        guard pairing || trusted else { offlineBluetooth.stop(); if bluetoothOffline { bluetoothStatus = "Bluetooth enabled · waiting for trusted pairing or resume" }; return }
        offlineBluetooth.configure(service: snapshot.service, port: 43831, foreground: foreground)
    }
    var canRefreshBluetooth: Bool { ready && !connectionPaused && !sending && !exporting && !switchingWiFi && !requestingReturn && returnID == nil && devices.contains { $0.permanent } }
    var canStopBluetoothWait: Bool { bluetoothOffline && canRefreshBluetooth && !offlineBluetooth.hasRelay && !devices.contains { $0.online && $0.route == "Bluetooth" } && pending.isEmpty && pendingOfferCount == 0 }
    func refreshBluetoothConnection() {
        guard canRefreshBluetooth else { return }
        Task { await refresh(); guard canRefreshBluetooth else { return }; if bluetoothOffline { offlineBluetooth.refreshDiscovery() };  }
    }
    func stopBluetoothWait() { guard canStopBluetoothWait else { return }; bluetoothOffline = false }
    @Published var moduleManifest: ConnectManifest?
    @Published var moduleError: String?
    @Published var loadingModule = false
    func loadModule() async {
        guard ready, !loadingModule else { return }
        loadingModule = true; moduleManifest = nil; moduleError = nil
        defer { loadingModule = false }
        let port = adminPort, credential = token
        do {
            let data = try await requestData("/ui/manifest")
            guard ready, adminPort == port, token == credential, !Task.isCancelled else { return }
            moduleManifest = try ConnectManifest.validated(data, expectedVersion: attachedEngine?.engineVersion ?? EngineTrustPolicy.activeBaseline)
        } catch { moduleError = "Module UI unavailable. Retry or use the classic layout." }
    }
    func moduleAvailable(_ id: String) -> Bool {
        guard ready, moduleManifest != nil else { return false }
        if ConnectManifest.bindings.contains(id) { return primaryClient }
        switch id {
        case "host.wifiAccess": return false
        case "host.sendClipboard": return trustedTarget() != nil
        case "host.receivedFolder", "host.openLogs": return true
        default: return !historyBusy && moduleManifest?.allowsEngineAction(id) == true
        }
    }
    func moduleHostAction(_ id: String) {
        guard moduleAvailable(id) else { return }
        switch id {
        case "host.wifiAccess": requestWiFiAccess()
        case "host.sendClipboard": sendClipboardNow()
        case "host.receivedFolder": openReceived()
        case "host.openLogs": openLogs()
        default: break
        }
    }
    func moduleEngineAction(_ id: String) async throws {
        guard moduleAvailable(id), moduleManifest?.allowsEngineAction(id) == true else {
            throw NSError(domain:"ConnectModule",code:1,userInfo:[NSLocalizedDescriptionKey:"Action unavailable"])
        }
        historyBusy = true; defer { historyBusy = false }
        let _: ModuleActionReply = try await request("/ui/action",body:["schema":1,"action":id])
        message = "Connect action completed"; await refresh()
    }
    private struct ModuleActionReply: Decodable { let ok: Bool?; let removed: Int? }
    @Published var checkingUpdate = false
    @Published var updateResult: String?
    @Published var updateAvailable = false
    func checkForUpdates() {
        guard !checkingUpdate else { return }; checkingUpdate = true; updateAvailable = false
        Task {
            defer { checkingUpdate = false }
            do {
                let current = Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? ""
                let next = try await ReleaseCheck.check(current: current)
                updateAvailable = next != nil
                updateResult = next.map { "Version \($0) is available. Open GitHub to review and install the preview manually." } ?? "No newer preview with a Mac installer was found."
            } catch { updateResult = "Could not check GitHub. Verify internet access and repository visibility, then retry." }
        }
    }
    @Published var pairings: [PairRequest] = []
    @Published var manualPause = UserDefaults.standard.bool(forKey:"manualPause31") {
        didSet { if manualPause { offlineBluetooth.suspendDiscovery() } }
    }
    @Published private(set) var pauseUpdating = false
    private var explicitResumeUntil = Date.distantPast
    func setSharingPaused(_ pause: Bool) {
        guard ready, primaryClient, !pauseUpdating, !policyBusy, !sending, !exporting, !pairingBusy, !pairingDecisionBusy else { return }
        UserDefaults.standard.set(pause,forKey:"manualPause31")
        let awaiting = Set(devices.filter { $0.online && $0.paused != true }.map(\.id))
        explicitResumeUntil = pause ? .distantPast : Date().addingTimeInterval(35)
        manualPause = pause; pauseUpdating = true
        if pause { code=""; pairingRelayUntil = .distantPast; offlineBluetooth.suspendDiscovery() }
        message = pause ? "Pausing sharing…" : "Resuming sharing…"
        Task {
            await publishPolicy()
            await refresh()
            if publishedPause == pause {
                if pause {
                    // Engine 0.49 reports the phone's authenticated phonePaused bit. It is
                    // an observed peer pause, not a nonce-bound acknowledgement.
                    let deadline = ProcessInfo.processInfo.systemUptime + 8
                    var observed = false
                    while !awaiting.isEmpty && ready && manualPause && ProcessInfo.processInfo.systemUptime < deadline {
                        if let snapshot: Snapshot = try? await request("/status"), snapshot.macPaused == true {
                            let confirmed = Set(snapshot.devices.filter { $0.paused == true }.map(\.id))
                            if awaiting.isSubset(of: confirmed) { observed = true; break }
                        }
                        try? await Task.sleep(nanoseconds: 400_000_000)
                    }
                    message = observed ? "Disconnected · phone reports paused" : "Paused on Mac · phone confirmation unavailable"
                } else { message = "Sharing resumed" }
            } else { message = "Connection policy not confirmed · retry when engine is available" }
            pauseUpdating = false
        }
    }
    private var publishedPause: Bool?, publishedWindow: Bool?, policyBusy = false
    private var historyRevision: String?
    var connectionPaused: Bool { (primaryClient ? manualPause : remotePaused) || devices.first(where:{$0.id == selected})?.paused == true }
    func publishPolicy() async {
        guard ready,primaryClient,!policyBusy else { return }
        let window = NSApp.windows.contains { $0.isVisible && !$0.isMiniaturized && $0.canBecomeMain }
        let pause = manualPause
        guard publishedPause != pause || publishedWindow != window else { return }
        policyBusy=true; defer { policyBusy=false }
        do { let _: [String:Bool] = try await request("/connection-policy",body:["paused":pause,"windowOpen":window]);publishedPause=pause;publishedWindow=window } catch { publishedPause=nil;publishedWindow=nil }
    }
    @Published var historyEnabled = false { didSet { if !historyEnabled { clipboardHistory.clear() } } }
    @Published private(set) var clipboardHistory = ClipboardHistory()
    private var historyScope: String { devices.contains(where: { $0.id == selected && $0.permanent }) ? selected : "" }
    func saveCurrentClipboard() {
        guard historyEnabled, !historyScope.isEmpty else { message="Select a trusted phone and enable history first"; return }
        let pb=NSPasteboard.general, types=Set((pb.types ?? []).map(\.rawValue))
        guard types.isDisjoint(with:["org.nspasteboard.ConcealedType","org.nspasteboard.TransientType","org.nspasteboard.AutoGeneratedType"]), let text=pb.string(forType:.string), clipboardHistory.save(text,scope:historyScope) else { message="No eligible clipboard text"; return }
        message="Saved to this session"
    }
    func clearClipboardHistory() { clipboardHistory.clear() }
    func reuseClipboardHistory(_ text: String) {
        guard historyEnabled,!historyScope.isEmpty,clipboardHistory.entries.contains(text) else { return }
        outgoingText=text
    }
    func copySavedText(_ text: String) {
        guard historyEnabled,!historyScope.isEmpty,clipboardHistory.entries.contains(text) else { return }
        let pb=NSPasteboard.general;pb.clearContents();if pb.setString(text,forType:.string) { pb.setData(Data(),forType:NSPasteboard.PasteboardType("org.nspasteboard.AutoGeneratedType"));lastClipboardChange=pb.changeCount;message="Copied saved text" }
    }
    func handoffLink() {
        guard let url=ClipboardHistory.link(outgoingText), let target=devices.first(where: { $0.id == selected && $0.permanent && $0.online }), ready,stateFresh,!connectionPaused else { message="Enter an HTTPS link and select a connected trusted phone";return }
        let alert=NSAlert();alert.messageText="Send link to \(target.name)?";alert.informativeText=url.absoluteString;alert.addButton(withTitle:"Send link");alert.addButton(withTitle:"Cancel")
        guard alert.runModal() == .alertFirstButtonReturn, selected==target.id,devices.contains(where: { $0.id==target.id && $0.permanent && $0.online }),ready,stateFresh,!connectionPaused else { return }
        outgoingText=url.absoluteString;sendText()
    }
    func openReceivedLink(_ item: Item) {
        guard item.done,item.kind=="text",item.size<=16384,let file=try? receivedURL(item),let text=try? String(contentsOf:file,encoding:.utf8),let url=ClipboardHistory.link(text) else { message="This item is not a supported HTTPS link";return }
        let alert=NSAlert();alert.messageText="Open received link?";alert.informativeText=url.absoluteString;alert.addButton(withTitle:"Open");alert.addButton(withTitle:"Cancel");if alert.runModal() == .alertFirstButtonReturn { NSWorkspace.shared.open(url) }
    }
    @Published var outgoingText = ""
    @Published var autoCopy = UserDefaults.standard.bool(forKey:"autoCopyText") { didSet { UserDefaults.standard.set(autoCopy,forKey:"autoCopyText") } }
    @Published var autoSend = UserDefaults.standard.bool(forKey:"clipboardAutoSend25") { didSet { lastClipboardChange = NSPasteboard.general.changeCount; UserDefaults.standard.set(autoSend,forKey:"clipboardAutoSend25"); UserDefaults.standard.set(autoSend ? selected : "",forKey:"clipboardTarget25") } }
    private var lastClipboardChange = NSPasteboard.general.changeCount
    private var clipboardSending = false
    private var clipboardReceiving = false
    private let clipboardFlow = ClipboardFlow()
    private var clipboardScope = UUID()
    private var seenText = Set<String>()
    private var initialSnapshot = true
    @Published var devices: [Device] = [] { didSet { if historyEnabled && historyScope.isEmpty { historyEnabled=false } } }
    @Published var received: [Item] = [] { didSet { historyGroupsDirty=true } }
    @Published var historyBusy = false
    @Published var pending: [Item] = [] { didSet { historyGroupsDirty=true } }
    @Published var offers: [Item] = [] { didSet { pendingOfferCount=offers.reduce(0){$0+($1.done ? 0 : 1)} } }
    private(set) var pendingOfferCount=0
    struct HistoryGroup: Identifiable { let id: String; let items: [Item]; let newest: Double; let incomplete: Bool }
    private var historyGroupsDirty=true
    private var cachedGroups: [HistoryGroup]=[]
    func historyGroups() -> [HistoryGroup] {
        if historyGroupsDirty {
            cachedGroups=Dictionary(grouping:received+pending,by:{$0.batch}).map { key,items in HistoryGroup(id:key,items:items,newest:items.compactMap(\.created).max() ?? 0,incomplete:items.contains{ !$0.done }) }.sorted { a,b in if a.incomplete != b.incomplete { return a.incomplete }; return a.newest == b.newest ? a.id < b.id : a.newest > b.newest }
            historyGroupsDirty=false
        }
        return cachedGroups
    }
    @Published var files: [URL] = []
    @Published var multiSendEnabled = false
    @Published private(set) var multiRecipients = Set<String>()
    struct RecipientResult: Identifiable {
        let id: String
        let name: String
        var detail: String
    }
    @Published private(set) var recipientResults: [RecipientResult] = []
    var eligibleFileRecipients: [Device] {
        devices.filter { MultiDevicePolicy.canSelect(trusted:$0.permanent,connected:deviceState($0) == "Connected",paused:$0.paused == true) }
    }
    var canMultiSend: Bool {
        ready && stateFresh && !globalPaused && !sending && !switchingWiFi && !requestingReturn && returnID == nil && MultiDevicePolicy.validSelection(multiRecipients,eligible:Set(eligibleFileRecipients.map(\.id)),fileCount:files.count)
    }
    func setMultiRecipient(_ id: String, enabled: Bool) {
        guard !sending else { return }
        if !enabled { multiRecipients.remove(id); return }
        guard multiRecipients.count < MultiDevicePolicy.maxRecipients, eligibleFileRecipients.contains(where:{$0.id == id}) else { return }
        multiRecipients.insert(id)
    }
    func clearMultiRecipients() { guard !sending else { return }; multiRecipients.removeAll() }
    var remoteBrowsingSupported: Bool { remoteFilesCapable && ready && stateFresh && !globalPaused }
    var remoteCatalogExtended: Bool { remoteBrowsingSupported && remoteCatalogCapable }
    var remotePreviewSupported: Bool { remoteCatalogExtended && remotePreviewCapable }
    var remoteRecipients: [Device] { eligibleFileRecipients.filter { $0.permissions?.remoteFiles != false && $0.permissions?.receiveFiles != false } }
    func remoteCatalog(device: String, query: String = "", filter: RemoteCatalogFilter = .all, grant: String? = nil, offset: Int = 0, folder: String? = nil) async throws -> RemoteFileCatalog {
        guard remoteBrowsingSupported, !globalPaused, remoteRecipients.contains(where:{$0.id == device}) else { throw NSError(domain:"RemoteFiles",code:1,userInfo:[NSLocalizedDescriptionKey:"Connect a trusted phone using a compatible engine first."]) }
        return try await request("/remote-files/list",body:RemoteCatalogQuery.body(device:device,extended:remoteCatalogExtended,query:query,filter:filter,grant:grant,offset:offset,previews:remotePreviewSupported,folder:folder))
    }
    func requestRemoteFile(device: String, grant: String, file: String) async throws -> RemoteFileRequest {
        guard remoteBrowsingSupported, !globalPaused, remoteRecipients.contains(where:{$0.id == device}) else { throw NSError(domain:"RemoteFiles",code:1,userInfo:[NSLocalizedDescriptionKey:"Phone is no longer available."]) }
        return try await request("/remote-files/request",body:["device":device,"grant":grant,"file":file])
    }
    func sendMultiple() {
        guard canMultiSend else { return }
        let targets = eligibleFileRecipients.filter { multiRecipients.contains($0.id) }
        let submitted = files, epoch = attachmentEpoch
        let alert = NSAlert()
        alert.messageText = "Send to \(targets.count) trusted devices?"
        alert.informativeText = "\(submitted.count) file(s) will be queued separately for each selected phone:\n" + targets.map(\.name).joined(separator:"\n") + "\nClipboard synchronization is unchanged."
        alert.addButton(withTitle:"Queue files"); alert.addButton(withTitle:"Cancel")
        guard alert.runModal() == .alertFirstButtonReturn, canMultiSend, attachmentEpoch == epoch, files == submitted, multiRecipients == Set(targets.map(\.id)) else { return }
        sending = true
        recipientResults = targets.map { RecipientResult(id:$0.id,name:$0.name,detail:"Not queued") }
        // Require an explicit new selection for any subsequent send. An ambiguous
        // network failure is never automatically retried (the engine may have queued it).
        multiRecipients.removeAll()
        trackedOutgoing = nil; trackedOutgoingDevice = nil
        Task {
            defer { sending = false }
            var confirmed = 0
            for (index,target) in targets.enumerated() {
                guard ready, stateFresh, attachmentEpoch == epoch, !globalPaused, !switchingWiFi, !requestingReturn, returnID == nil else {
                    recipientResults[index].detail = "Not queued · engine or network changed"; continue
                }
                guard eligibleFileRecipients.contains(where:{$0.id == target.id}) else {
                    recipientResults[index].detail = "Not queued · device unavailable"; continue
                }
                recipientResults[index].detail = "Preparing…"
                do {
                    let receipt: QueueResult = try await request("/queue",body:try QueueSubmission.fileBody(submitted,device:target.id))
                    if (try? QueueSubmission.confirmFiles(receipt,count:submitted.count)) != nil {
                        confirmed += 1; recipientResults[index].detail = "Queued \(receipt.queued) file(s)"
                    } else { recipientResults[index].detail = "Unexpected receipt · check history" }
                } catch { recipientResults[index].detail = "Unconfirmed · check history before retry" }
                await refresh()
            }
            if confirmed == targets.count { files.removeAll { submitted.contains($0) } }
            message = MultiDevicePolicy.result(confirmed:confirmed,total:targets.count)
        }
    }
    @Published var host = ""
    @Published var networkAddresses: [String] = []
    @Published var permanent = true
    @Published var code = ""
    @Published private(set) var pairingQR = ""
    @Published var expiry = Date.distantPast
    @Published var selected = UserDefaults.standard.string(forKey:"selectedDevice29") ?? UserDefaults.standard.string(forKey:"clipboardTarget25") ?? "" { didSet { UserDefaults.standard.set(selected,forKey:"selectedDevice29"); if oldValue != selected { historyEnabled=false; if autoSend { autoSend = false }; if autoCopy { autoCopy = false }; clipboardScope=UUID(); clipboardFlow.reset(); lastClipboardChange = NSPasteboard.general.changeCount } } }
    @Published var message = "Starting Share Core…"
    @Published var ready = false
    @Published var pairingBusy = false
    @Published var sending = false
    @Published var fileActionError: String?
    @Published var exporting = false
    @Published var directJoin: DirectJoin?
    @Published var autoJoin = false { didSet { joinObservation = nil } }
    @Published var autoReturn = UserDefaults.standard.bool(forKey:"autoReturn126") { didSet { UserDefaults.standard.set(autoReturn,forKey:"autoReturn126"); idleSince=nil } }
    private var directDevice: String?
    private var directVerified = false
    private var idleSince: Date?
    private var returnID: String?
    private var returnDeadline: Date?
    private var returnAttempted = false
    private var requestingReturn = false
    private var sawDirectTransfer = false
    @Published var switchingWiFi = false
    @Published var previousWiFi: String?
    @Published var directWiFiName: String?
    private let wifiLocation = CLLocationManager()
    func requestWiFiAccess() { wifiLocation.requestWhenInUseAuthorization() }
    private var previousInterface: String?
    private var joinedBSSID: String?
    private var inspectingDirectNetwork=false
    private var ignoredJoin: String?
    private var joinObservation: NetworkStability.Observation?
    private var lastSwitchAttempt: TimeInterval?
    var canSwitchWiFi: Bool { ready && stateFresh && primaryClient && !switchingWiFi && !requestingReturn && returnID == nil && !sending && !exporting && pending.isEmpty && pendingOfferCount == 0 }
    func considerJoin(_ offer: DirectJoin?) { directJoin=nil; joinObservation=nil }
    func ignoreJoin(_ offer: DirectJoin) { ignoredJoin = offer.id; directJoin = nil }
    // Credential retrieval consumes the engine's short-lived join offer. Scan first,
    // then revalidate the selected engine, peer and transfer state before consuming it.
    private func joinStillAllowed(_ offer: DirectJoin, epoch: UUID, automatic: Bool) -> Bool {
        NetworkStability.joinAllowed(
            sameAttachment: attachmentEpoch == epoch && ready && stateFresh && selectionStillActive(),
            primary: primaryClient,
            trusted: devices.contains(where: { $0.id == offer.device && $0.permanent && $0.paused != true }),
            idle: !connectionPaused && !sending && !exporting && !requestingReturn && returnID == nil && pending.isEmpty && pendingOfferCount == 0 && directWiFiName == nil,
            automatic: automatic, autoEnabled: autoJoin, selected: selected == offer.device,
            anyOnline: devices.contains(where: { $0.online && $0.route != "Bluetooth" }))
    }
    // CoreWLAN's immutable scan result is handed from one worker to another;
    // no scanning or association runs on the main actor.
    private struct JoinScan: @unchecked Sendable {
        let network: CWNetwork
        let previousSSID: String?
        let previousBSSID: String?
        let targetBSSID: String
        let interfaceName: String
    }
    func joinDirect(_ offer: DirectJoin, automatic: Bool = false) { ignoreJoin(offer); message = NetworkStability.privateJoinUnavailable }
    func clearDirectSession() {
        previousWiFi=nil; previousInterface=nil; joinedBSSID=nil; directWiFiName=nil; directDevice=nil; directVerified=false; idleSince=nil; returnID=nil; returnDeadline=nil; returnAttempted=false; sawDirectTransfer=false
    }
    func requestReturn() {
        guard canSwitchWiFi, let device=directDevice, previousWiFi != nil else { return }
        guard devices.contains(where:{$0.id==device && $0.online && $0.route=="Direct Wi-Fi"}) else { restoreWiFi(); return }
        requestingReturn=true; returnAttempted=true
        Task {
            defer { requestingReturn=false }
            do { let receipt: ReturnReceipt = try await request("/direct-return",body:["device":device]); returnID=receipt.id; returnDeadline=Date().addingTimeInterval(46); message="Waiting for phone to finish Direct Wi-Fi…" }
            catch { message="Return request deferred: \(error.localizedDescription)" }
        }
    }
    private func monitorDirect(_ response: DirectReturn?) {
        guard let joinedName=directWiFiName, let device=directDevice else { return }
        if !switchingWiFi && !inspectingDirectNetwork, let iface=previousInterface, let bssid=joinedBSSID {
            inspectingDirectNetwork=true
            Task {
                defer { inspectingDirectNetwork=false }
                let changed = await Task.detached(priority:.utility) {
                    guard let wifi=CWWiFiClient.shared().interface(), wifi.interfaceName==iface, let current=wifi.ssid(), let currentBSSID=wifi.bssid() else { return false }
                    return current != joinedName || currentBSSID != bssid
                }.value
                if changed && !switchingWiFi && directWiFiName==joinedName && joinedBSSID==bssid && directDevice==device { clearDirectSession();autoJoin=false;message="Wi-Fi changed manually; auto-join paused to preserve your network." }
            }
        }
        if let id=returnID {
            if response?.id==id && response?.device==device && response?.ack==true {
                // The phone accepted a transfer-safe return. Never override a manually chosen Wi-Fi.
                returnID=nil; returnDeadline=nil; restoreWiFi(); return
            }
            if let deadline=returnDeadline, Date()>=deadline { returnID=nil; returnDeadline=nil; message="Phone did not confirm return; use Stop direct connection on Android and return manually." }
            return
        }
        let online=devices.contains(where:{$0.id==device && $0.online && $0.route=="Direct Wi-Fi"})
        if online { directVerified=true }
        if !pending.isEmpty || pendingOfferCount > 0 { sawDirectTransfer=true; idleSince=nil }
        guard canSwitchWiFi, !returnAttempted, autoReturn, previousWiFi != nil else { idleSince=nil; return }
        guard directVerified else { idleSince=nil; return }
        // Only return after a completed transfer or after the phone explicitly leaves the direct route.
        let localAgain=devices.contains(where:{$0.id==device && $0.online && $0.route=="Local Wi-Fi"})
        guard (online && sawDirectTransfer) || localAgain else { idleSince=nil; return }
        if idleSince==nil { idleSince=Date(); return }
        guard Date().timeIntervalSince(idleSince!)>=60 else { return }
        if online { requestReturn() } else if localAgain { returnAttempted=true; restoreWiFi() }
    }
    func restoreWiFi() { clearDirectSession(); message = "Wi-Fi network left unchanged." }

    private var process: Process?
    private var adminPort = 0
    private var token = ""
    private let clientID = UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased()
    @Published private(set) var primaryClient = false
    @Published private(set) var remotePaused = false
    @Published private(set) var stateFresh = false
    var globalPaused: Bool { primaryClient ? manualPause : remotePaused }
    func deviceState(_ d: Device) -> String {
        if globalPaused || d.paused == true || d.connectionState == "paused" { return "Paused" }
        guard ready, stateFresh, d.online else { return "Offline" }
        return "Connected"
    }
    private var running = false
    private var startup: Task<Void,Never>?
    private var lastLease = Date.distantPast
    private var failureCount = 0
    private var nextStart = Date.distantPast
    private var startupFailures = 0
    private var attachedEngine: SharedEngine?
    private var hostLaunchLease: ConnectHostLaunchLease?
    var runningEngineVersion: String? { ready ? attachedEngine?.engineVersion : nil }
    private var attachmentEpoch = UUID()
    private var leaseRenewing = false
    @Published private(set) var pairingDecisionBusy = false
    private var state: URL!
    private var readyFile: URL!
    private var timer: Timer?
    private var maintenanceTick = MaintenanceTickGate()
    private var polling = false
    private var trackedOutgoing: QueueResult?
    private var trackedOutgoingDevice: String?
    private let session = ConnectAdminTransport.session()
    func start() {
        guard !running else { return }
        running=true
        do {
            state = try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true).appendingPathComponent("DropShelfConnectNative",isDirectory:true)
            try FileManager.default.createDirectory(at:state,withIntermediateDirectories:true,attributes:[.posixPermissions:0o700])
            scheduleClock(); beginAttachment()
        } catch { running=false; message="Startup: \(error.localizedDescription)" }
    }
    private func selection() throws -> SharedEngineSelection {
        guard let bundled=Bundle.main.url(forResource:"server",withExtension:"py") else { throw SharedEngineSelection.Failure.invalid }
        return try SharedEngineSelection.load(state:state,bundled:bundled)
    }
    private func selectionStillActive() -> Bool {
        guard let attachedEngine else { return false }
        return SharedEngineSelection.matches(state:state,version:attachedEngine.engineVersion,digest:attachedSelectionDigest)
    }
    private var attachedSelectionDigest: String?
    private var bluetoothClipboardCapable = false
    private var remoteFilesCapable = false
    private var remoteCatalogCapable = false
    private var remotePreviewCapable = false
    @Published private(set) var bluetoothDirectOfferCapable = false
    private var bluetoothClipboardBlocked: Bool { offlineBluetooth.hasRelay && !bluetoothClipboardCapable }
    private func descriptor() -> SharedEngine? {
        guard let selected=try? ConnectSharedSelection.load(state:state) else { return nil }
        return SharedConnectDescriptor.read(state,expected:selected.version)
    }
    private func attach() async -> Bool {
        guard let selected=try? selection(), let d=descriptor(), d.engineVersion==selected.version else { return false }
        adminPort=d.adminPort;token=d.token
        do {
            let info:ComponentInfo=try await request("/component/info")
            guard info.engineVersion==d.engineVersion,EngineTrustPolicy.canAttach(version: info.engineVersion, adminAPI: info.adminAPI, peerProtocol: info.peerProtocol, stateFormat: info.stateFormat,verifiedSelection:selected.metadataSHA256 != nil), selected.payloadSHA256 == nil || selected.payloadSHA256 == info.payloadSHA256,running,!Task.isCancelled else { return false }
            guard descriptor() == d, (try? selection()) == selected else { return false }
            let lease:ClientLease=try await request("/client/lease",body:["client":clientID,"pid":Int(ProcessInfo.processInfo.processIdentifier)])
            let snapshot:Snapshot=try await request("/status")
            guard running,!Task.isCancelled,descriptor() == d,(try? selection()) == selected else { return false }
            if attachedEngine != d { code = ""; expiry = .distantPast; pairings = []; pairingRelayUntil = .distantPast; pairingRelayRequests.removeAll() }
            attachedEngine=d;remoteFilesCapable=info.remoteFilesAPI == 1;remoteCatalogCapable=info.remoteCatalogAPI == 1;remotePreviewCapable=info.remotePreviewAPI == 1;bluetoothClipboardCapable=info.bluetoothClipboardAPI == 1;bluetoothDirectOfferCapable=info.bluetoothDirectOfferAPI == 1;attachedSelectionDigest=selected.metadataSHA256;attachmentEpoch=UUID();startupFailures=0
            remotePaused=snapshot.macPaused ?? false; manualPause=remotePaused || (lease.primary && UserDefaults.standard.bool(forKey:"manualPause31")); stateFresh=false; primaryClient=lease.primary;lastClipboardChange=NSPasteboard.general.changeCount;lastLease=Date();failureCount=0;ready=true;historyRevision=nil;initialSnapshot=true;publishedPause=nil;publishedWindow=nil
            message=primaryClient ? "Ready • Local Wi-Fi / Bluetooth" : "Ready • shared DropShelf engine"
            await publishPolicy();await refresh();return true
        } catch { return false }
    }
    private func beginAttachment() {
        guard running,startup==nil,Date()>=nextStart else { return }
        if hostLaunchLease == nil {
            if let admission=try? ConnectHostLaunchLease.acquire(state:state,exclusive:false,admission:true) {
                hostLaunchLease=try? ConnectHostLaunchLease.acquire(state:state,exclusive:false)
                withExtendedLifetime(admission) {}
            }
        }
        guard let hostLaunchLease, (try? hostLaunchLease.validate()) != nil else {
            message = "Connect engine migration or launch lock unavailable • waiting"
            nextStart = Date().addingTimeInterval(4)
            return
        }
        startup=Task { [weak self] in
            guard let self else { return };defer {
                self.startup=nil
                self.nextStart=Date().addingTimeInterval(EngineStartupPolicy.retryDelay(self.startupFailures))
                if !self.ready { self.startupFailures=min(self.startupFailures+1,3) }
            }
            guard let admission=try? ConnectHostLaunchLease.acquire(state:self.state,exclusive:false,admission:true) else { self.message="Engine update in progress • waiting";return }
            defer { withExtendedLifetime(admission) {} }
            if await self.attach() { return }
            guard self.running,!Task.isCancelled else { return }
            if self.process?.isRunning != true {
                guard self.hostLaunchLease != nil else { return }
                let lock = EngineStartupPolicy.lockState(self.state.appendingPathComponent("instance.lock").path)
                guard lock == .available else {
                    self.message = lock == .held ? "Another Connect engine is running • waiting for compatible attachment" : "Cannot safely inspect the Connect engine lock • check permissions"
                    return
                }
                do {
                    if let old=self.readyFile { try? FileManager.default.removeItem(at:old) }; self.readyFile=self.state.appendingPathComponent("ready-\(UUID().uuidString).json")
                    let selected=try self.selection(); let script=selected.script
                    guard let python=Bundle.main.object(forInfoDictionaryKey:"SharePython") as? String else { throw NSError(domain:"ShareBeta",code:1) }
                    let p=Process();p.executableURL=URL(fileURLWithPath:python)
                    p.arguments=["-I","-B",script.path,"--state",self.state.path,"--ready",self.readyFile.path,"--parent-pid",String(ProcessInfo.processInfo.processIdentifier)]
                    var env=ProcessInfo.processInfo.environment;env["DROPSHELF_ADMIN_TOKEN"]=UUID().uuidString+UUID().uuidString;env["PATH"]="/usr/bin:/bin:/usr/sbin:/sbin:/opt/homebrew/bin:/usr/local/bin";p.environment=env
                    let log=self.state.appendingPathComponent("core.log");if !FileManager.default.fileExists(atPath:log.path){FileManager.default.createFile(atPath:log.path,contents:nil,attributes:[.posixPermissions:0o600])}
                    let out=try FileHandle(forWritingTo:log);try out.seekToEnd();p.standardOutput=out;p.standardError=out
                    guard (try? self.selection()) == selected else { throw SharedEngineSelection.Failure.maintenance }
                    try p.run();self.process=p
                } catch { self.message="Startup: \(error.localizedDescription)";return }
            }
            for _ in 0..<40 {
                guard self.running,!Task.isCancelled else { return }
                if await self.attach(){return}
                if self.process?.isRunning != true {break}
                try? await Task.sleep(nanoseconds:250_000_000)
            }
            self.message="Waiting for verified shared engine"
        }
    }
    private func renewLease() async {
        guard ready,!leaseRenewing,Date().timeIntervalSince(lastLease)>=8 else { return }
        let epoch=attachmentEpoch
        leaseRenewing=true; defer { leaseRenewing=false }
        lastLease=Date()
        do { let lease:ClientLease=try await request("/client/lease",body:["client":clientID,"pid":Int(ProcessInfo.processInfo.processIdentifier)])
            guard ready,attachmentEpoch == epoch else { return }
            if primaryClient != lease.primary {
                if lease.primary {
                    let snapshot:Snapshot=try await request("/status")
                    guard ready,attachmentEpoch == epoch else { return }
                    remotePaused=snapshot.macPaused ?? false; manualPause=remotePaused || (lease.primary && UserDefaults.standard.bool(forKey:"manualPause31"))
                }
                resetShareOwnership(); offlineBluetooth.stop(); clipboardScope=UUID(); clipboardFlow.reset(); primaryClient=lease.primary;stateFresh=false;publishedPause=nil;publishedWindow=nil;lastClipboardChange=NSPasteboard.general.changeCount;initialSnapshot=true
            }
        } catch { if ready,attachmentEpoch == epoch { loseConnection() } }
    }
    private func loseConnection() {
        stopWatchFolder()
        resetShareOwnership(); clipboardScope=UUID(); clipboardFlow.reset(); offlineBluetooth.stop(); pairingRelayUntil = .distantPast; pairingRelayRequests.removeAll(); attachmentEpoch=UUID();ready=false;stateFresh=false;joinObservation=nil;idleSince=nil;primaryClient=false;moduleManifest=nil;message="Reconnecting to shared engine…";nextStart=Date();beginAttachment()
    }
    private func scheduleClock() {
        timer?.invalidate()
        guard running else { return }
        // Keep the fast clipboard/transfer cadence only when it is useful.
        let windowOpen=NSApp.windows.contains { $0.isVisible && !$0.isMiniaturized && $0.canBecomeMain }
        let active=sending || !pending.isEmpty || pendingOfferCount>0 || directWiFiName != nil || switchingWiFi || !code.isEmpty
        let clipboardReady=ready && stateFresh && devices.contains { $0.id == selected && $0.permanent && $0.online }
        let interval=RefreshCadence.interval(active:active,windowOpen:windowOpen,paused:connectionPaused,clipboardEnabled:clipboardReady && (autoCopy || autoSend))
        let clock=Timer(timeInterval:ready && primaryClient ? min(interval, 3.0) : interval,repeats:false) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.running else { return }
                self.scheduleClock()
                guard self.maintenanceTick.begin() else { return }
                defer { self.maintenanceTick.end() }
                if self.ready {
                    // Cheap pointer gate on each tick; full cryptographic verification at attachment.
                    if !self.selectionStillActive() { self.loseConnection(); return }
                }
                if !self.ready { self.beginAttachment(); return }
                let epoch = self.attachmentEpoch
                await self.renewLease()
                if self.running && self.ready && self.primaryClient && self.attachmentEpoch == epoch {
                    await self.publishPolicy()
                    guard self.running, self.ready, self.primaryClient, self.attachmentEpoch == epoch else { return }
                    self.checkClipboard(); await self.receiveClipboard()
                }
            }
            Task { @MainActor in await self?.refresh() }
        }
        clock.tolerance=interval*0.15;RunLoop.main.add(clock,forMode:.common);timer=clock
    }
    func stop() { stopWatchFolder(); resetShareOwnership(); clipboardScope=UUID(); clipboardFlow.reset(); offlineBluetooth.stop(); attachmentEpoch=UUID();running=false;startup?.cancel();timer?.invalidate();timer=nil;ready=false;primaryClient=false;moduleManifest=nil;process=nil; if let f=readyFile {try? FileManager.default.removeItem(at:f)} }
    func retryCore() { guard !ready else { return };startupFailures=0;nextStart=Date();beginAttachment() }
    private func request<T: Decodable>(_ path: String, body: [String: Any]? = nil) async throws -> T {
        let data = try await requestData(path, body: body)
        return try JSONDecoder().decode(T.self, from: data)
    }
    private func requestData(_ path: String, body: [String: Any]? = nil) async throws -> Data {
        if ready && !selectionStillActive() { throw SharedEngineSelection.Failure.maintenance }
        let epoch = attachmentEpoch, port = adminPort, credential = token, wasReady = ready
        let r = try ConnectAdminTransport.request(port:port,token:credential,path:path,body:body)
        let data = try await ConnectAdminTransport.exchange(r,session:session)
        guard EngineStartupPolicy.acceptsResponse(requestEpoch:epoch,currentEpoch:attachmentEpoch,
            sameEndpoint:adminPort == port && token == credential,running:running,
            cancelled:Task.isCancelled,selectionValid:!wasReady || (ready && selectionStillActive())) else {
            throw SharedEngineSelection.Failure.maintenance
        }
        return data
    }
    func refresh() async {
        guard ready, !polling else { return }; let epoch=attachmentEpoch; polling = true; defer { polling = false }
        do { let data = try await requestData(historyRevision.map { "/status?history=\($0)" } ?? "/status"); let s = try await StatusDecodePolicy.decode(Snapshot.self, from:data); guard ready,attachmentEpoch == epoch,!Task.isCancelled else { return }; if !selectionStillActive() { loseConnection(); return }; if !stateFresh { stateFresh=true }; reconcileBluetooth(s); if pairings != s.pairings { pairings = s.pairings }; if devices != s.devices { devices = s.devices }; if let items = s.received, received != items { if directWiFiName != nil { let oldIDs=Set(received.map(\.id)); if items.contains(where: { !oldIDs.contains($0.id) }) { sawDirectTransfer=true; idleSince=nil } }; received = items };
            for item in (s.received ?? []) where item.kind == "text" && !seenText.contains(item.id) {
                seenText.insert(item.id)
                if primaryClient && !initialSnapshot && autoCopy && !connectionPaused && item.owner == selected && devices.contains(where: { $0.id == selected && $0.permanent }) { copyText(item) }
            }
            initialSnapshot = false; let paused=s.macPaused ?? false; if remotePaused != paused { remotePaused=paused }; if !primaryClient && manualPause != remotePaused { manualPause=remotePaused }; failureCount=0; if networkAddresses != s.addresses { networkAddresses = s.addresses }; if pending != s.pending { pending = s.pending }; if let items = s.offers, offers != items { if directWiFiName != nil { let oldPending=Set(offers.filter{!$0.done}.map(\.id)); if items.contains(where: { $0.done && oldPending.contains($0.id) }) { sawDirectTransfer=true; idleSince=nil } }; offers = items }; historyRevision=s.historyRevision; if let tracking = trackedOutgoing { let batch = offers.filter { $0.batch == tracking.batch }; if s.cancelledTransfers?.contains(where: { $0.batch == tracking.batch && $0.direction == "outgoing" }) == true { trackedOutgoing=nil; trackedOutgoingDevice=nil; message="Outgoing batch cancelled • completed files kept" } else if batch.count == tracking.queued { let remaining = batch.filter { !$0.done }.count; if message.hasPrefix("Queued ") || message.hasPrefix("Outgoing queue:") { let next = remaining == 0 ? "Delivered • \(tracking.queued) file(s) verified by phone" : "Outgoing queue: \(remaining) of \(tracking.queued) pending"; if message != next { message = next } }; if remaining == 0 { trackedOutgoing = nil } } else if let owner = trackedOutgoingDevice, !s.devices.contains(where: { $0.id == owner }) { trackedOutgoing = nil; trackedOutgoingDevice = nil; message = "Outgoing batch cancelled • pairing ended" } }; if host.isEmpty, let address = s.addresses.first { host = address }; if !devices.contains(where: {$0.id == selected}) { let next = devices.first?.id ?? ""; if selected != next { selected = next } }; if !code.isEmpty && (Date() > expiry || !s.pairings.isEmpty) { code = "" }; if message == "Core status temporarily unavailable" { message = "Ready • Local Wi-Fi / Bluetooth" }; if primaryClient { considerJoin(s.directJoin); monitorDirect(s.directReturn); publishDirectShare(s) } }
        catch { guard ready,attachmentEpoch == epoch,!Task.isCancelled else { return }; if stateFresh { stateFresh=false };joinObservation=nil;idleSince=nil;failureCount += 1;if message != "Core status temporarily unavailable" { message="Core status temporarily unavailable" };if failureCount>=2 {loseConnection()} }
    }

    // Share extension is an unprivileged request producer. Only this already attached host queues.
    private let directShareCoordinator = DirectShareCoordinator()
    private var shareEpoch=UUID()
    private func resetShareOwnership() {
        if primaryClient,let root=try? ShareInbox.sharedRoot() { directShareCoordinator.withdraw(root:root,epoch:shareEpoch) }; shareEpoch=UUID()
    }
    private func directShareTargets() -> [ShareInbox.Target] {
        guard ready, stateFresh, primaryClient, selectionStillActive(), !globalPaused, !pauseUpdating, !switchingWiFi, !requestingReturn, returnID == nil, !exporting else { return [] }
        return eligibleFileRecipients.filter { $0.permissions?.sendFiles != false }.map { .init(id:$0.id, name:$0.name, route:$0.route ?? "Authenticated connection") }
    }
    private func publishDirectShare(_ snapshot: Snapshot) {
        guard primaryClient, let root = try? ShareInbox.sharedRoot() else { return }
        let archive = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("DropShelfConnectNative/ShareImports-v1", isDirectory: true)
        directShareCoordinator.tick(root: root, archive: archive, epoch: shareEpoch,
            targets: directShareTargets(), offers: offers.map { .init(batch: $0.batch, id: $0.id, done: $0.done) },
            cancelled: Set((snapshot.cancelledTransfers ?? []).filter { $0.direction == "outgoing" }.map(\.batch)),
            hostBusy: sending, currentEpoch: { self.shareEpoch }, currentTargets: { self.directShareTargets() },
            setBusy: { self.sending = $0 }, queueText: { text, device in
                let r: [String:Int] = try await self.request("/queue-text", body:try QueueSubmission.textBody(text,device:device))
                try QueueSubmission.confirmText(r)
            }, queueFiles: { urls, device in
                let r: QueueResult = try await self.request("/queue", body:try QueueSubmission.fileBody(urls,device:device))
                return .init(batch: r.batch, count: r.queued)
            }, report: { self.message = $0 }, refresh: { await self.refresh() })
    }

    func pair() {
        guard ready, !globalPaused, !pairingBusy, !pairingDecisionBusy, pairings.isEmpty else { return }
        let epoch=attachmentEpoch, mode=permanent
        pairingBusy=true
        Task {
            defer { pairingBusy=false }
            do {
                let snapshot:Snapshot=try await request("/status")
                guard ready,attachmentEpoch == epoch else { return }
                pairings=snapshot.pairings
                guard pairings.isEmpty else { code="";message="Review the pending pairing request first";return }
                // One opaque invite; the QR adds TLS and service identity for offline pairing.
                let address = snapshot.addresses.first(where: { $0.range(of: "^[0-9]{1,3}(\\.[0-9]{1,3}){3}$", options: .regularExpression) != nil }) ?? "127.0.0.1"
                var pin = ""
                if mode {
                    let pem = try String(contentsOf: state.appendingPathComponent("cert.pem"), encoding: .utf8)
                    let encoded = pem.components(separatedBy: .newlines).filter { !$0.isEmpty && !$0.hasPrefix("-----") }.joined()
                    guard let der = Data(base64Encoded: encoded), SecCertificateCreateWithData(nil, der as CFData) != nil,
                          snapshot.service.range(of: "^DSConnect-[a-f0-9]{12}$", options: .regularExpression) != nil else {
                        message = "Engine identity unavailable. Refresh and try again."; return
                    }
                    pin = SHA256.hash(data: der).map { String(format:"%02x", $0) }.joined()
                }
                let invite:Invite = try await request("/invite",body:["opaque":true,"permanent":mode])
                guard ready,attachmentEpoch == epoch,!globalPaused else { return }
                let compact = invite.code.replacingOccurrences(of:"-",with:"")
                guard compact.range(of:"^[A-Z2-7]{12}$",options:.regularExpression) != nil else { message="Invalid engine invitation"; return }
                pairingQR = mode ? "dropshelf://pair?host=\(address)&port=43831&pin=\(pin)&invite=\(compact)&service=\(snapshot.service)" : invite.code
                code=invite.code;expiry=Date().addingTimeInterval(Double(invite.expiresIn))
                if mode { pairingRelayUntil=expiry;pairingRelayRequests.removeAll();bluetoothOffline=true;reconcileBluetooth(snapshot);offlineBluetooth.refreshDiscovery() }
                message=mode ? "Scan QR for Bluetooth or Wi-Fi • enter code on local Wi-Fi" : "Enter code or scan QR on local Wi-Fi"
            } catch { if ready,attachmentEpoch == epoch { message=error.localizedDescription } }
        }
    }
    func approve(_ p: PairRequest, _ allow: Bool) {
        guard ready,!pairingDecisionBusy,!pairingBusy,pairings.contains(p) else { return }
        let epoch=attachmentEpoch;pairingDecisionBusy=true
        Task {
            defer { pairingDecisionBusy=false }
            do {
                let _: [String:Bool]=try await request("/approve",body:["request":p.request,"approve":allow])
                guard ready,attachmentEpoch == epoch else { return }
                code=""; if !allow { pairingRelayUntil = .distantPast }; message=allow ? "Approved • phone will finish pairing" : "Pairing declined";await refresh()
            } catch { if ready,attachmentEpoch == epoch { message=error.localizedDescription;await refresh() } }
        }
    }
    func copyText(_ item: Item) { guard item.kind == "text", item.size <= 262144, let url=try? receivedURL(item), let text=try? String(contentsOf:url,encoding:.utf8) else { return }; NSPasteboard.general.clearContents(); NSPasteboard.general.setString(text,forType:.string); lastClipboardChange = NSPasteboard.general.changeCount; message = "Received text copied" }
    func sendText() { guard ready,stateFresh else { message="Shared engine unavailable"; return }; guard !connectionPaused, !switchingWiFi, !requestingReturn, returnID == nil else { message="Resume connection first"; return }; let text=outgoingText, device=selected, epoch=attachmentEpoch; Task { guard selected==device,attachmentEpoch==epoch,ready,stateFresh,!connectionPaused else { return }; do { let reply: [String:Int] = try await request("/queue-text",body:try QueueSubmission.textBody(text,device:device)); try QueueSubmission.confirmText(reply); if historyEnabled,historyScope==device,attachmentEpoch==epoch { clipboardHistory.save(text,scope:device) }; if outgoingText==text { outgoingText = "" }; message="Text queued"; await refresh() } catch { message=error.localizedDescription } } }
    func copyPairCode() { guard !code.isEmpty, Date() < expiry else { return }; NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code,forType:.string); lastClipboardChange=NSPasteboard.general.changeCount }
    private func clipboardContext() -> ClipboardContext {
        ClipboardContext(ready:ready && !bluetoothClipboardBlocked,fresh:stateFresh,primary:primaryClient,paused:connectionPaused,bluetooth:bluetoothClipboardCapable,selected:selected,peers:devices.filter { $0.permissions?.clipboard != false }.map { ClipboardPeer(id:$0.id,name:$0.name,permanent:$0.permanent,online:$0.online,paused:$0.paused == true,route:$0.route) })
    }
    func trustedTarget() -> Device? {
        guard let target=clipboardContext().preferred(allowFallback:true) else { return nil }
        return devices.first { $0.id == target.id }
    }
    var canManuallyReceiveClipboard: Bool { !clipboardReceiving && !clipboardSending && clipboardContext().preferred(allowFallback:false) != nil }
    func receiveClipboardNow() {
        guard canManuallyReceiveClipboard else { message="Select a connected trusted phone and enable this host's clipboard access first"; return }
        Task { await receiveClipboard(manual:true) }
    }
    func receiveClipboard(manual: Bool = false) async {
         
        guard (manual || autoCopy), !clipboardReceiving, !clipboardSending, let target=clipboardContext().preferred(allowFallback:false) else { return }
        let epoch=attachmentEpoch, scope=clipboardScope, before=NSPasteboard.general.changeCount
        clipboardReceiving=true; defer { clipboardReceiving=false }
        do {
            let result=try await clipboardFlow.receive(scope:scope,device:target.id,before:before,validContext:{ self.attachmentEpoch == epoch && self.clipboardScope == scope && self.selected == target.id && (manual || self.autoCopy) && self.clipboardContext().target(target.id) != nil },read:{ try await self.request("/clipboard-read",body:["device":target.id]) },currentChange:{ NSPasteboard.general.changeCount },write:{ text in
                let pb=NSPasteboard.general; pb.clearContents()
                guard pb.setString(text,forType:.string) else { self.message="Could not update Mac clipboard"; return false }
                pb.setData(Data(),forType:NSPasteboard.PasteboardType("org.nspasteboard.AutoGeneratedType"))
                self.lastClipboardChange=pb.changeCount; self.message="Clipboard received from \(target.name)"; return true
            },ack:{ id in let reply: [String:Bool] = try await self.request("/clipboard-read",body:["device":target.id,"ack":id]); guard reply["ok"] == true else { throw QueueSubmission.Failure.uncertain } })
            if manual && result == .empty { message="No pending phone clipboard text" }
            if manual && result == .blocked { message="Clipboard text blocked by privacy policy" }
        } catch { if manual { message="Could not receive phone clipboard: \(error.localizedDescription)" } }
    }
    func queueClipboard(_ text:String,to device:Device,automatic:Bool = false) {
        guard !clipboardSending,!clipboardReceiving,ClipboardFlow.valid(text,automatic:automatic),clipboardContext().target(device.id) != nil else { return }
        clipboardSending=true
        let epoch=attachmentEpoch, scope=clipboardScope, initialSelection=selected
        Task {
            defer { clipboardSending=false }
            do {
                let queued=try await clipboardFlow.send(text:text,automatic:automatic,validContext:{ self.attachmentEpoch == epoch && self.clipboardScope == scope && self.selected == initialSelection && (!automatic || self.autoSend) && self.clipboardContext().target(device.id) != nil },queue:{ let reply: [String:Int] = try await self.request("/clipboard-send",body:["device":device.id,"text":text]); try QueueSubmission.confirmText(reply) })
                if queued && attachmentEpoch == epoch { message="Clipboard queued for \(device.name)"; await refresh() }
            } catch { message="Clipboard send failed: \(error.localizedDescription)" }
        }
    }
    func sendClipboardNow() {
        let pb=NSPasteboard.general
        guard ClipboardFlow.accepts(Set((pb.types ?? []).map(\.rawValue))),let target=trustedTarget(),let text=pb.string(forType:.string) else { message="Copy text and connect a trusted phone first"; return }
        queueClipboard(text,to:target)
    }
    func sendRichClipboard() {
        guard let target=serviceTarget(),primaryClient,clipboardContext().target(target.id) != nil,target.permissions?.clipboard != false,target.permissions?.sendFiles != false else { message="Select an authorized trusted phone first";return }
        let pb=NSPasteboard.general
        guard ClipboardFlow.accepts(Set((pb.types ?? []).map(\.rawValue))) else { message="Clipboard blocked by privacy policy";return }
        let epoch=attachmentEpoch,change=pb.changeCount
        let urls=(pb.readObjects(forClasses:[NSURL.self],options:[.urlReadingFileURLsOnly:true]) as? [URL]) ?? []
        if RichClipboardPolicy.allowsFiles(urls) {
            let prompt=NSAlert();prompt.messageText="Send copied files to \(target.name)?";prompt.informativeText="\(urls.count) file(s) will be transferred as files, not automatically pasted.";prompt.addButton(withTitle:"Send");prompt.addButton(withTitle:"Cancel")
            guard prompt.runModal() == .alertFirstButtonReturn,pb.changeCount==change,attachmentEpoch==epoch,serviceTarget()?.id==target.id,clipboardContext().target(target.id) != nil else {return}
            submitSystemShare(files:urls,text:nil,to:target,richClipboard:true);return
        }
        guard let data=pb.data(forType:.png),RichClipboardPolicy.allowsImage(data) else {message="Copy files or a PNG image (up to 16 MiB) first";return}
        let panel=NSSavePanel();panel.title="Save and send clipboard image";panel.nameFieldStringValue="Clipboard-\(UUID().uuidString.prefix(8)).png";panel.allowedContentTypes=[.png]
        guard panel.runModal() == .OK,let url=panel.url,pb.changeCount==change,attachmentEpoch==epoch,serviceTarget()?.id==target.id,clipboardContext().target(target.id) != nil else {return}
        do {try data.write(to:url,options:.withoutOverwriting);submitSystemShare(files:[url],text:nil,to:target,richClipboard:true)} catch {message="Unable to save clipboard image: \(error.localizedDescription)"}
    }
    func copyReceivedFile(_ item: Item) {
        guard item.done,item.kind != "text",let url=try? receivedURL(item) else {return}
        let pb=NSPasteboard.general;pb.clearContents();if pb.writeObjects([url as NSURL]) {pb.setData(Data(),forType:NSPasteboard.PasteboardType("org.nspasteboard.AutoGeneratedType"));lastClipboardChange=pb.changeCount;message="Received file reference copied"}
    }
    func checkClipboard() {
        guard primaryClient,autoSend,!clipboardReceiving,!clipboardSending else { return }
        let pb=NSPasteboard.general,change=pb.changeCount
        guard change != lastClipboardChange else { return }; lastClipboardChange=change
        guard let target=clipboardContext().preferred(allowFallback:false),let device=devices.first(where:{$0.id==target.id}),ClipboardFlow.accepts(Set((pb.types ?? []).map(\.rawValue))),let text=pb.string(forType:.string),ClipboardFlow.valid(text,automatic:true) else { return }
        queueClipboard(text,to:device,automatic:true)
    }
    func serviceTarget() -> Device? {
        guard ready, stateFresh, selectionStillActive(), !globalPaused, !connectionPaused, !sending, !exporting else { return nil }
        let eligible = devices.filter { $0.permanent && $0.online && $0.paused != true && $0.connectionState != "paused" }
        if !selected.isEmpty { return eligible.first { $0.id == selected } }
        return eligible.count == 1 ? eligible.first : nil
    }
    func submitSystemShare(files urls: [URL], text: String?, to target: Device, richClipboard: Bool = false) {
        guard serviceTarget()?.id == target.id, (!richClipboard || clipboardContext().target(target.id) != nil), !switchingWiFi, !requestingReturn, returnID == nil else { message="Sharing unavailable; no items sent"; return }
        let epoch=attachmentEpoch
        sending=true
        message="Preparing system share…"
        Task {
            defer { sending=false }
            let copies: [URL]
            do { copies = text == nil ? try await Task.detached(priority:.utility) { try SystemShareArchive.copy(urls) }.value : [] }
            catch { message="Could not prepare selected files. Nothing sent: \(error.localizedDescription)"; return }
            guard ready, stateFresh, selectionStillActive(), attachmentEpoch == epoch, !connectionPaused, (!richClipboard || clipboardContext().target(target.id) != nil), devices.contains(where: { $0.id == target.id && $0.permanent && $0.online && $0.paused != true }) else { message="Connection changed; no items sent"; return }
            do {
                if let text=text {
                    let result: [String:Int] = try await request("/queue-text",body:try QueueSubmission.textBody(text,device:target.id))
                    try QueueSubmission.confirmText(result)
                    message="Text queued for \(target.name)"
                } else {
                    let r: QueueResult = try await request("/queue",body:try QueueSubmission.fileBody(copies,device:target.id))
                    _ = try QueueSubmission.confirmFiles(r,count:copies.count)
                    trackedOutgoing=r;trackedOutgoingDevice=target.id
                    message="Queued \(r.queued) file(s) • waiting for phone"
                }
                await refresh()
            } catch { message="System share could not be confirmed: \(error.localizedDescription)" }
        }
    }
    @Published private(set) var watchedFolder: String? = nil
    private var watchTask: Task<Void,Never>?
    private var watchGeneration=UUID()
    func stopWatchFolder() { watchGeneration=UUID();watchTask?.cancel();watchTask=nil;watchedFolder=nil }
    func chooseWatchFolder() {
        guard watchTask==nil,primaryClient,let target=serviceTarget(),selected==target.id,target.permissions?.sendFiles != false else {message="Select a trusted connected phone first";return}
        let p=NSOpenPanel();p.canChooseDirectories=true;p.canChooseFiles=false;p.allowsMultipleSelection=false;p.message="Choose a folder to send new regular files from to \(target.name) this session. Existing files and subfolders are ignored."
        let epoch=attachmentEpoch
        guard p.runModal() == .OK,let chosen=p.url,attachmentEpoch==epoch,serviceTarget()?.id==target.id else{return}
        let root=chosen.resolvingSymlinksInPath().standardizedFileURL,generation=UUID();watchGeneration=generation
        watchedFolder=root.path
        watchTask=Task { [weak self] in
            guard let self else {return}
            defer {if self.watchGeneration==generation {self.stopWatchFolder()}}
            do {
                let rootIdentity=try WatchFolderPolicy.rootIdentity(root)
                let initial=try await Task.detached(priority:.utility){try WatchFolderPolicy.scan(root,expectedRoot:rootIdentity)}.value
                guard !Task.isCancelled,self.watchGeneration==generation else{return}
                var policy=WatchFolderPolicy(baseline:initial)
                self.message="Watching new files in \(root.lastPathComponent)"
                while !Task.isCancelled {
                    try await Task.sleep(nanoseconds:3_000_000_000)
                    guard self.watchGeneration==generation,self.attachmentEpoch==epoch,self.primaryClient,self.selected==target.id,self.ready,self.stateFresh,!self.globalPaused,!self.connectionPaused,self.devices.contains(where:{$0.id==target.id && $0.permanent && $0.online && $0.permissions?.sendFiles != false && $0.paused != true}) else {self.message="Folder watch stopped: connection or permissions changed";return}
                    if self.sending {continue}
                    let rows=try await Task.detached(priority:.utility){try WatchFolderPolicy.scan(root,expectedRoot:rootIdentity)}.value
                    guard !Task.isCancelled,self.watchGeneration==generation,self.attachmentEpoch==epoch,self.primaryClient,self.serviceTarget()?.id==target.id,self.devices.contains(where:{$0.id==target.id && $0.permissions?.sendFiles != false}) else {return}
                    let files=policy.observe(rows).map {URL(fileURLWithPath:$0.path)}
                    if files.isEmpty {continue}
                    self.sending=true
                    do {defer{self.sending=false};let receipt:QueueResult=try await self.request("/queue",body:try QueueSubmission.fileBody(files,device:target.id));_=try QueueSubmission.confirmFiles(receipt,count:files.count);self.message="Watch folder queued \(files.count) file(s)"}
                    catch {self.message="Watch submission not confirmed. Review outgoing history; watch stopped.";return}
                }
            } catch {if !Task.isCancelled {self.message="Folder watch stopped: \(error.localizedDescription)"}}
        }
    }
    func choose() { let p = NSOpenPanel(); p.allowsMultipleSelection = true; p.canChooseDirectories = false; if p.runModal() == .OK { add(p.urls) } }
    func add(_ urls: [URL]) {
        guard !sending else { return }
        var next = files
        for u in urls where u.isFileURL && !next.contains(u) {
            if (try? u.resourceValues(forKeys:[.isRegularFileKey]).isRegularFile) == true { next.append(u) }
            if next.count > MultiDevicePolicy.maxFiles { message="Choose at most 100 files per batch"; return }
        }
        files = next
    }
    func send() {
        guard !connectionPaused, !switchingWiFi, !requestingReturn, returnID == nil, !sending, ready, stateFresh, !selected.isEmpty, devices.contains(where:{$0.id == selected}), (1...MultiDevicePolicy.maxFiles).contains(files.count) else { return }
        sending = true; let submitted = files, device = selected; message = "Preparing files…"
        Task {
            defer { sending = false }
            do {
                let r: QueueResult = try await request("/queue",body:try QueueSubmission.fileBody(submitted,device:device))
                _ = try QueueSubmission.confirmFiles(r,count:submitted.count)
                files.removeAll { submitted.contains($0) }
                trackedOutgoing = r; trackedOutgoingDevice = device; message = "Queued \(r.queued) file(s) • waiting for phone"; await refresh()
            } catch { message = "Could not confirm queue • selections kept: \(error.localizedDescription)" }
        }
    }
    func dismissPending(_ item: Item) {
        guard ready, item.stalled == true, !historyBusy else { return }
        historyBusy = true
        Task {
            defer { historyBusy = false }
            do { let _: [String:Bool] = try await request("/pending-dismiss",body:["id":item.id]); message = "Stalled entry removed • partial data kept"; await refresh() }
            catch { reportFileError("Remove stalled transfer",error) }
        }
    }
    func hideHistory(_ ids: [String]? = nil) {
        guard ready, !historyBusy else { return }
        historyBusy = true
        let body: [String:Any] = ids.map { ["mode":"selected","ids":$0] } ?? ["mode":"all"]
        Task {
            defer { historyBusy = false }
            do {
                let r: [String:Int] = try await request("/history-hide",body:body)
                message = "Removed \(r["removed"] ?? 0) history entries · files kept"
                await refresh()
            } catch { reportFileError("Clear history",error) }
        }
    }
    func clearLogs() {
        guard ready, !historyBusy else { return }
        historyBusy = true
        Task {
            defer { historyBusy = false }
            do { let _: [String:Bool] = try await request("/logs-clear",body:[:]); message = "Diagnostic logs cleared" }
            catch { reportFileError("Clear diagnostic logs",error) }
        }
    }
    func openLogs() { guard let state=state else { return }; NSWorkspace.shared.activateFileViewerSelecting([state.appendingPathComponent("core.log")]) }
    var receivingFolderPath: String { receivedRoot?.appendingPathComponent("Files", isDirectory:true).path ?? "Not available" }
    private var receivedRoot: URL? { state?.appendingPathComponent("Received", isDirectory:true) }
    private func reportFileError(_ action: String, _ error: Error) {
        fileActionError = "\(action): \(error.localizedDescription)"
        message = fileActionError ?? "File action failed"
    }
    func receivedURL(_ item: Item) throws -> URL {
        guard let root = receivedRoot else { throw ReceivedFiles.Failure(detail:"The storage location is not ready.") }
        return try ReceivedFiles.source(path:item.path, done:item.done, root:root)
    }
    func openReceived() {
        do {
            guard let root = receivedRoot else { throw ReceivedFiles.Failure(detail:"The storage location is not ready.") }
            let folder = root.appendingPathComponent("Files", isDirectory:true)
            var directory: ObjCBool = false
            guard FileManager.default.fileExists(atPath:folder.path,isDirectory:&directory), directory.boolValue else { throw ReceivedFiles.Failure(detail:"The receiving folder is not available yet.") }
            guard NSWorkspace.shared.open(folder) else { throw ReceivedFiles.Failure(detail:"Finder could not open the receiving folder.") }
        } catch { reportFileError("Received folder",error) }
    }
    func openFile(_ item: Item) {
        do {
            let url = try receivedURL(item)
            guard NSWorkspace.shared.open(url) else { throw ReceivedFiles.Failure(detail:"macOS could not open this file. Try Reveal in Finder and choose an app.") }
            message = "Opened \(item.name)"
        } catch { reportFileError("Open",error) }
    }
    func revealFile(_ item: Item) {
        do {
            let url = try receivedURL(item)
            NSWorkspace.shared.activateFileViewerSelecting([url])
            message = "Revealed \(item.name) in Finder"
        } catch { reportFileError("Reveal",error) }
    }
    func saveAs(_ item: Item) {
        guard !exporting else { return }
        do {
            let source = try receivedURL(item)
            guard let root = receivedRoot else { return }
            exporting = true
            let panel = NSSavePanel()
            panel.nameFieldStringValue = item.name
            panel.directoryURL = FileManager.default.urls(for:.downloadsDirectory,in:.userDomainMask).first
            panel.canCreateDirectories = true
            panel.prompt = "Save"
            let completion: (NSApplication.ModalResponse) -> Void = { [weak self] response in
                guard let self = self else { return }
                guard response == .OK, let dest = panel.url else { self.exporting = false; return }
                let replace = FileManager.default.fileExists(atPath:dest.path)
                self.message = "Saving \(item.name)…"
                Task { @MainActor in
                    defer { self.exporting = false }
                    do {
                        try await Task.detached(priority:.utility) { try ReceivedFiles.export(source,to:dest,protectedRoot:root,replace:replace) }.value
                        self.message = "Saved \(dest.lastPathComponent)"
                    } catch { self.reportFileError("Save As",error) }
                }
            }
            if let window = NSApp.keyWindow ?? NSApp.mainWindow { panel.beginSheetModal(for:window,completionHandler:completion) }
            else { panel.begin(completionHandler:completion) }
        } catch { reportFileError("Save As",error) }
    }
    func supportsTransferControl(_ item: Item) -> Bool {
        ready && stateFresh && primaryClient && !item.done && devices.contains { $0.id == item.owner && $0.permissions != nil }
    }
    func setTransferPaused(_ item: Item, direction: String) {
        guard supportsTransferControl(item), let owner=item.owner, let body=ConnectTransferControl.body(device:owner,batch:item.batch,direction:direction,paused:item.transferPaused==true) else { return }
        let epoch=attachmentEpoch
        Task { do { guard ready, stateFresh, primaryClient, attachmentEpoch == epoch else { return }; let _:Data=try await requestData("/transfer-control",body:body); await refresh(); message=item.transferPaused==true ? "Transfer resumed" : "Transfer paused" } catch { message=error.localizedDescription } }
    }
    func changePermissions(_ d: Device, _ policy: ConnectDevicePermissions) {
        guard ready, stateFresh, primaryClient, devices.contains(where: { $0.id == d.id && $0.permissions == d.permissions }), d.permissions != nil else { return }
        let epoch=attachmentEpoch
        Task { do { guard ready, stateFresh, primaryClient, attachmentEpoch == epoch else { return }; let _: Data = try await requestData("/device-privacy",body:["device":d.id,"permissions":policy.wire]); await refresh(); message="Device permissions saved" } catch { message=error.localizedDescription } }
    }
    func revoke(_ d: Device) { let confirm = NSAlert(); confirm.messageText = "Forget \(d.name)?"; confirm.informativeText = "This ends trusted pairing and cancels pending transfers. Received files are kept. The phone learns of the change on its next authenticated connection."; confirm.addButton(withTitle:"Forget"); confirm.addButton(withTitle:"Cancel"); guard confirm.runModal() == .alertFirstButtonReturn else { return }; Task { do { let _: [String:Bool] = try await request("/revoke",body:["device":d.id]); code = ""; pairingRelayUntil = .distantPast; forgottenRelayUntil = Date().addingTimeInterval(45); await refresh(); message = "Device forgotten • pair again to connect" } catch { message = error.localizedDescription } } }
}

struct QR: View {
    let text: String
    @State private var image: NSImage?
    @State private var renderedText = ""
    @State private var modules = 1
    // Integer points per module avoid fractional resampling on Retina displays.
    private var step: CGFloat { CGFloat(max(1, 288 / (modules + 8))) }
    var body: some View {
        Group {
            if let image = image, renderedText == text {
                Image(nsImage:image).interpolation(.none).resizable()
                    .frame(width:CGFloat(modules)*step,height:CGFloat(modules)*step)
                    .padding(4*step).background(.white)
                    .accessibilityLabel("Pairing QR code")
            } else { ProgressView().frame(width:288,height:288) }
        }
        .task(id:text) {
            image = nil; renderedText = ""
            let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8)
            filter.correctionLevel = "M"
            if let out = filter.outputImage, let cg = CIContext().createCGImage(out, from:out.extent),
               cg.width == cg.height, (21...185).contains(cg.width), !Task.isCancelled {
                modules = cg.width
                image = NSImage(cgImage:cg,size:NSSize(width:CGFloat(cg.width),height:CGFloat(cg.height)))
                renderedText = text
            }
        }
    }
}
struct ConnectBrandIcon: View {
    @Environment(\.colorScheme) private var scheme
    private static let light = Bundle.main.url(forResource:"ConnectLight",withExtension:"png").flatMap { NSImage(contentsOf:$0) }
    private static let dark = Bundle.main.url(forResource:"ConnectDark",withExtension:"png").flatMap { NSImage(contentsOf:$0) }
    var body: some View {
        if let image = scheme == .dark ? Self.dark : Self.light {
            Image(nsImage:image).resizable().scaledToFit().frame(width:44,height:44).accessibilityHidden(true)
        } else { Image(systemName:"arrow.left.arrow.right.circle.fill").font(.system(size:30)).foregroundStyle(.blue) }
    }
}
@MainActor struct RemoteBrowserPanel: View {
    @ObservedObject var model: Model
    @State private var target = ""
    @State private var catalog: RemoteFileCatalog?
    @State private var notice = "Choose files on the phone, then refresh here."
    @State private var busy = false
    @State private var expiry = Date.distantPast
    @State private var query = ""
    @State private var filter: RemoteCatalogFilter = .all
    @State private var folder: String?
    @State private var folderOptions: [String] = []
    var body: some View {
        DisclosureGroup("Browse Android files") {
            VStack(alignment:.leading,spacing:8) {
                if !model.remoteBrowsingSupported {
                    Text("Requires a verified compatible engine.").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("Only files explicitly selected on Android are shown. Each download requires approval on the phone.").font(.caption).foregroundStyle(.secondary)
                    Picker("Phone",selection:$target) {
                        Text("Select trusted phone").tag("")
                        ForEach(model.remoteRecipients) { d in Text(d.name).tag(d.id) }
                    }.disabled(busy)
                    if model.remoteCatalogExtended {
                        Picker("View",selection:$filter) { ForEach(RemoteCatalogFilter.allCases) { Text($0.label).tag($0) } }.disabled(busy)
                        TextField("Search selected files",text:$query).onSubmit { refresh() }.disabled(busy)
                    }
                    if model.remotePreviewSupported && !folderOptions.isEmpty {
                        Picker("Folder",selection:$folder) {
                            Text("All folders").tag(nil as String?)
                            ForEach(folderOptions,id:\.self) { name in Text(name.isEmpty ? "Selected root" : name).tag(Optional(name)) }
                        }.disabled(busy)
                    }
                    Button("Refresh selected files") { refresh() }.disabled(busy || target.isEmpty)
                    if let catalog, model.remoteRecipients.contains(where:{$0.id == target}) {
                        TimelineView(.periodic(from:.now,by:1)) { context in
                            if context.date < expiry {
                                ScrollView { VStack(alignment:.leading,spacing:6) {
                                    ForEach(catalog.files) { item in
                                        HStack { if let image=RemotePreviewImage.decode(item.thumbnail) { Image(nsImage:image).resizable().scaledToFit().frame(width:36,height:36) } else { Image(systemName:item.symbol).frame(width:36) }; VStack(alignment:.leading) { Text(item.name).lineLimit(1); if let folder=item.folder,!folder.isEmpty { Text(folder).font(.caption2).foregroundStyle(.secondary).lineLimit(1) }; if let size=item.size { Text(ByteCountFormatter.string(fromByteCount:size,countStyle:.file)).font(.caption2).foregroundStyle(.secondary) } }; Spacer(); Button("Request") { ask(item,catalog:catalog) }.disabled(busy || catalog.pending) }
                                    }
                                } }.frame(maxHeight:180)
                                if let total=catalog.total { Text("\(total) matching files").font(.caption).foregroundStyle(.secondary) }
                                if let next=catalog.nextOffset { Button("Next page") { refresh(grant:catalog.grant,offset:next) }.disabled(busy || catalog.pending) }
                            } else { Text("Permission expired. Choose files again on Android.").font(.caption).foregroundStyle(.secondary) }
                        }
                    }
                    Text(notice).font(.caption).foregroundStyle(.secondary)
                }
            }.padding(.vertical,6)
        }.onChange(of:target) { _,_ in catalog=nil;folder=nil;folderOptions=[];expiry = .distantPast;notice="Choose files on the phone, then refresh here." }
         .onChange(of:model.remoteBrowsingSupported) { _,_ in catalog=nil;folderOptions=[];folder=nil;expiry = .distantPast }
         .onChange(of:query) { _,_ in catalog=nil;expiry = .distantPast }
         .onChange(of:filter) { _,_ in catalog=nil;expiry = .distantPast }
         .onChange(of:folder) { _,_ in catalog=nil;expiry = .distantPast }
         .onDisappear { catalog=nil;folderOptions=[];folder=nil;expiry = .distantPast }
    }
    private func refresh(grant: String? = nil, offset: Int = 0) {
        guard !busy else { return };busy=true;catalog=nil;let device=target;let search=query;let selectedFilter=filter;let selectedFolder=folder;let started=Date()
        Task { defer { busy=false };do { let result=try await model.remoteCatalog(device:device,query:search,filter:selectedFilter,grant:grant,offset:offset,folder:selectedFolder);guard target==device,query==search,filter==selectedFilter,folder==selectedFolder,model.remoteBrowsingSupported,model.remoteRecipients.contains(where:{$0.id == device}) else{return};catalog=result;folderOptions=result.folders ?? [];expiry=started.addingTimeInterval(Double(max(0,min(300,result.expiresIn))));notice=result.pending ? "Request waiting on Android." : "Select a file to request." } catch { notice=error.localizedDescription } }
    }
    private func ask(_ item: RemoteFileEntry,catalog chosen:RemoteFileCatalog) {
        guard !busy,Date()<expiry else{return};busy=true;let device=target
        Task { defer {busy=false};do{let result=try await model.requestRemoteFile(device:device,grant:chosen.grant,file:item.id);guard target==device else{return};catalog=nil;notice=result.ok ? "Request sent. Open Android Connect → Check download requests to approve." : "Request not accepted."}catch{catalog=nil;notice=error.localizedDescription} }
    }
}

@MainActor struct Content: View {
    @ObservedObject var m: Model
    @State private var confirmCleanup = false
    @State private var clearingLogs = false
    @State private var historyLimit = 30
    @State private var showModule = false
    @State private var showPairing = false
    @State private var compactPairingQR = false
    @State private var page: ConnectPage = .share
    private enum ConnectPage: String, CaseIterable, Identifiable {
        case share = "Share", activity = "Activity", devices = "Devices", settings = "Settings"
        var id: String { rawValue }
    }
    private func fileIcon(_ item: Item) -> String {
        guard item.done else { return "arrow.down.circle" }
        switch URL(fileURLWithPath:item.name).pathExtension.lowercased() {
        case "png","jpg","jpeg","heic","webp","gif": return "photo"
        case "mp4","mov","mkv","avi": return "film"
        case "mp3","m4a","wav","aac": return "waveform"
        case "zip","tar","gz","7z": return "archivebox"
        case "pdf": return "doc.richtext"
        case "txt","md": return "doc.text"
        default: return "doc"
        }
    }
    private func fileTint(_ item: Item) -> Color {
        switch fileIcon(item) { case "photo": return .teal; case "film","waveform": return .purple; case "archivebox": return .orange; case "doc.richtext": return .red; default: return .blue }
    }
    private var pairingSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                    Text("Scan the QR for trusted pairing over Bluetooth or Wi-Fi. Enter the short code on local Wi-Fi.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                    Text("Connection type").font(.caption).foregroundStyle(.secondary)
                    Picker("Connection type",selection:$m.permanent) { Text("Trusted device").tag(true); Text("One-time (1 hour)").tag(false) }.labelsHidden().pickerStyle(.segmented).frame(maxWidth:.infinity).accessibilityLabel("Connection type")
                    Button("Generate pairing code") { compactPairingQR = false; m.pair() }.disabled(!m.ready || m.globalPaused || m.pairingBusy || m.pairingDecisionBusy || !m.pairings.isEmpty)
                    if !m.code.isEmpty {
                        TimelineView(.periodic(from: .now, by: 1)) { context in
                            let remaining = max(0, Int(ceil(m.expiry.timeIntervalSince(context.date))))
                            if remaining > 0 {
                                if m.pairingQR.hasPrefix("dropshelf://") {
                                    Toggle("Simpler QR (same Wi-Fi only)",isOn:$compactPairingQR)
                                    Text(compactPairingQR ? "Both devices must use the same local network." : "Bluetooth or Wi-Fi • no internet required.")
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                QR(text:compactPairingQR && m.pairingQR.hasPrefix("dropshelf://") ? m.code : m.pairingQR)
                                    .frame(maxWidth:.infinity)
                                Text(m.code).font(.title2.monospaced()).textSelection(.enabled).frame(maxWidth:.infinity)
                                HStack { Button("Copy code") { m.copyPairCode() }; Text(String(format:"%d:%02d",remaining/60,remaining%60)).monospacedDigit().font(.caption).foregroundStyle(.secondary) }.frame(maxWidth:.infinity)
                                Text("Manual code: local Wi-Fi only • single-use").font(.caption).foregroundStyle(.secondary)
                            } else { Text("Code expired · generate a new code").font(.caption).foregroundStyle(.secondary) }
                        }
                    }
                    ForEach(m.pairings) { p in VStack(alignment:.leading) { Text("Verify \(p.name)").font(.headline); Text(p.pin).font(.title.monospacedDigit()); Text("Match the code on your phone.").font(.caption); HStack { Button("Decline") { m.approve(p,false) }; Button("Approve") { m.approve(p,true) }.buttonStyle(.borderedProminent) }.disabled(!m.ready || m.pairingDecisionBusy || m.pairingBusy) } }
        }
    }
    private var directSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                    if let offer = m.directJoin {
                        Text("Join \(offer.ssid)").font(.callout).lineLimit(2)
                        HStack { Button("Join") { m.joinDirect(offer) }.buttonStyle(.borderedProminent).disabled(!m.canSwitchWiFi || m.directWiFiName != nil); Button("Dismiss") { m.ignoreJoin(offer) } }
                    }
                    if m.switchingWiFi { ProgressView().controlSize(.small) }
                    if let name = m.directWiFiName { Text("Joined \(name) • verify phone status").font(.caption).foregroundStyle(.secondary).lineLimit(2); if m.previousWiFi != nil { Button("Return to previous Wi-Fi") { m.requestReturn() }.disabled(!m.canSwitchWiFi) }; Button("Clear direct session") { m.clearDirectSession() }.disabled(!m.canSwitchWiFi) }
        }
    }
    private var diagnosticsSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                    DisclosureGroup("Connection diagnostics") {
                        ForEach(m.networkAddresses, id: \.self) { address in
                            HStack { Text(address).font(.caption.monospaced()).textSelection(.enabled); Spacer(); Button("Copy") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(address,forType:.string) }.buttonStyle(.borderless) }
                        }
                        Text("If automatic discovery fails, enter the existing local Mac address in Android Settings.").font(.caption2).foregroundStyle(.secondary)
                    }.font(.caption)
        }
    }
    private var devicesSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                    if m.globalPaused { Text("Disconnected by you · pairing retained").font(.caption).foregroundStyle(.secondary) }
                    ForEach(m.devices) { d in VStack(alignment:.leading,spacing:4) { HStack { Circle().fill(m.deviceState(d) == "Connected" ? Color.green : Color.gray).frame(width:8,height:8); Text(d.name).lineLimit(2).truncationMode(.tail).help(d.name).frame(maxWidth:.infinity,alignment:.leading); VStack(alignment:.trailing,spacing:2) { Text(m.deviceState(d)).font(.caption).foregroundStyle(m.deviceState(d) == "Connected" ? Color.green : Color.secondary); Text(d.permanent ? "Trusted" : "Temporary").font(.caption2); if m.deviceState(d) == "Connected", let route=d.route, !route.isEmpty { Text(route).font(.caption2).foregroundStyle(.secondary) } }.fixedSize(horizontal:true,vertical:false); Button { m.revoke(d) } label: { Image(systemName:"xmark.circle") }.buttonStyle(.borderless).help("Forget device") }
                        if m.deviceState(d) != "Connected", let seen=d.lastSeen, seen.isFinite, seen>0 { Text("Last seen " + Date(timeIntervalSince1970:seen).formatted(date:.abbreviated,time:.shortened)).font(.caption2).foregroundStyle(.secondary) }
                        if let policy=d.permissions { Menu("Device permissions") {
                            Button(policy.receiveFiles ? "Block incoming files" : "Allow incoming files") { var p=policy; p.receiveFiles.toggle(); m.changePermissions(d,p) }
                            Button(policy.sendFiles ? "Block outgoing files" : "Allow outgoing files") { var p=policy; p.sendFiles.toggle(); m.changePermissions(d,p) }
                            Button(policy.clipboard ? "Block clipboard" : "Allow clipboard") { var p=policy; p.clipboard.toggle(); m.changePermissions(d,p) }
                            Button(policy.deviceStatus ? "Block device status" : "Allow device status") { var p=policy; p.deviceStatus.toggle(); m.changePermissions(d,p) }
                            Button(policy.remoteFiles ? "Block remote browsing" : "Allow remote browsing") { var p=policy; p.remoteFiles.toggle(); m.changePermissions(d,p) }
                        }.font(.caption) }
                        if m.deviceState(d) == "Connected", let status=d.telemetry {
                            if let b=status.battery, (0...100).contains(b.percent) { Label("\(b.percent)%" + (b.charging ? " · Charging" : ""),systemImage:b.charging ? "battery.100percent.bolt" : "battery.100percent").font(.caption).foregroundStyle(.secondary) }
                            if let storage=status.storage, storage.valid { Label(ByteCountFormatter.string(fromByteCount:storage.availableBytes,countStyle:.file)+" available",systemImage:"internaldrive").font(.caption).foregroundStyle(.secondary) }
                            if let items=status.notifications { DisclosureGroup("Notifications · \(items.reduce(0){$0+min(999,max(0,$1.count))})") { if items.isEmpty { Text("No shared notifications").font(.caption).foregroundStyle(.secondary) }; ForEach(items.prefix(12)) { item in HStack { Text(item.app).lineLimit(1).truncationMode(.middle); Spacer(); Text("\(item.count)").monospacedDigit() }.font(.caption) }; Text("App counts only · no message content").font(.caption2).foregroundStyle(.secondary) }.font(.caption) }
                        }
                    } }
        }
    }
    private var sendSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                        VStack(alignment:.leading,spacing:6) {
                            if m.files.isEmpty {
                                VStack(spacing:8) {
                                    Image(systemName:"square.and.arrow.up").font(.system(size:28,weight:.light)).foregroundStyle(Color.accentColor)
                                    Text("Drop files here").font(.headline)
                                    Text("Or choose files below").font(.caption).foregroundStyle(.secondary)
                                }.frame(maxWidth:.infinity,minHeight:94)
                            }
                            ForEach(m.files,id:\.self) { f in HStack { Image(systemName:"doc"); Text(f.lastPathComponent).lineLimit(1); Spacer(); Button { m.files.removeAll{$0==f} } label:{Image(systemName:"xmark")}.buttonStyle(.borderless).disabled(m.sending) } }
                        }.padding(10).background(.thinMaterial,in:RoundedRectangle(cornerRadius:12)).dropDestination(for:URL.self) { urls,_ in guard !m.sending else { return false }; m.add(urls); return !urls.isEmpty }
                        HStack {
                            Button("Choose files") { m.choose() }.disabled(m.sending)
                            Spacer()
                            Toggle("Multiple devices",isOn:$m.multiSendEnabled).toggleStyle(.checkbox).disabled(m.sending)
                        }
                        if m.multiSendEnabled {
                            Text("Select connected trusted phones · up to 8").font(.caption).foregroundStyle(.secondary)
                            ForEach(m.devices.filter(\.permanent)) { d in
                                HStack {
                                    Toggle(d.name,isOn:Binding(get:{m.multiRecipients.contains(d.id)},set:{m.setMultiRecipient(d.id,enabled:$0)}))
                                        .toggleStyle(.checkbox).disabled(m.sending || (!m.multiRecipients.contains(d.id) && (!m.eligibleFileRecipients.contains(where:{$0.id == d.id}) || m.multiRecipients.count >= MultiDevicePolicy.maxRecipients)))
                                    Spacer()
                                    Text(m.deviceState(d)).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            if m.eligibleFileRecipients.isEmpty { Text("No connected trusted phones").font(.caption).foregroundStyle(.secondary) }
                            if !m.multiRecipients.isEmpty { Button("Clear selection") { m.clearMultiRecipients() }.disabled(m.sending) }
                            Button(m.sending ? "Preparing…" : "Send to \(m.multiRecipients.count) device(s)") { m.sendMultiple() }
                                .buttonStyle(.borderedProminent).disabled(!m.canMultiSend)
                            ForEach(m.recipientResults) { result in
                                HStack { Text(result.name).lineLimit(1); Spacer(); Text(result.detail).font(.caption).foregroundStyle(.secondary) }
                            }
                        } else {
                            HStack {
                                Picker("To",selection:$m.selected) { Text("Select device").tag(""); ForEach(m.devices) { Text($0.name).tag($0.id) } }.labelsHidden().frame(maxWidth:.infinity)
                                Button(m.sending ? "Preparing…" : "Send") { m.send() }.buttonStyle(.borderedProminent).disabled(m.files.isEmpty || m.files.count > MultiDevicePolicy.maxFiles || m.selected.isEmpty || !m.ready || !m.stateFresh || m.sending || m.connectionPaused)
                            }
                        }
                        if m.files.count > MultiDevicePolicy.maxFiles { Text("Choose at most 100 files per batch.").font(.caption).foregroundStyle(.secondary) }
                        if m.multiSendEnabled { Text("Text and clipboard still use the single device below.").font(.caption).foregroundStyle(.secondary); Picker("Text recipient",selection:$m.selected) { Text("Select device").tag(""); ForEach(m.devices) { Text($0.name).tag($0.id) } }.disabled(m.sending) }
                        if !m.offers.isEmpty { Text("Outgoing: \(m.pendingOfferCount) pending · \(m.offers.count-m.pendingOfferCount) received").font(.caption).foregroundStyle(.secondary) }
                        RemoteBrowserPanel(model:m)
        }
    }
    private var clipboardSlot: some View {
        VStack(alignment:.leading,spacing:8) {
                        TextField("Text to send",text:$m.outgoingText).textFieldStyle(.roundedBorder)
                        HStack { Button("Paste clipboard") { m.outgoingText = NSPasteboard.general.string(forType:.string) ?? "" }; Button("Send text") { m.sendText() }.disabled(m.outgoingText.isEmpty || m.selected.isEmpty || m.connectionPaused) }
                        Button("Send HTTPS link") { m.handoffLink() }.disabled(ClipboardHistory.link(m.outgoingText)==nil || m.selected.isEmpty || m.connectionPaused)
                        DisclosureGroup("Clipboard history · this session") {
                            Toggle("Keep explicitly saved and sent text in memory",isOn:$m.historyEnabled)
                            Text("Up to 20 entries. No background recording or disk storage. Avoid saving private text.").font(.caption).foregroundStyle(.secondary)
                            if m.historyEnabled {
                                HStack { Button("Save clipboard") { m.saveCurrentClipboard() }; Button("Clear") { m.clearClipboardHistory() }.disabled(m.clipboardHistory.entries.isEmpty) }
                                ForEach(m.clipboardHistory.entries,id:\.self) { text in Menu { Button("Copy") { m.copySavedText(text) }; Button("Use in composer") { m.reuseClipboardHistory(text) } } label: { Text(String(text.prefix(100))).lineLimit(1) } }
                            }
                        }
        }
    }
    private var historySlot: some View {
        LazyVStack(alignment:.leading, spacing: 8) {
                        VStack(alignment:.leading,spacing:4) {
                            Text("Received files location").font(.caption.weight(.medium))
                            Text(m.receivingFolderPath).font(.caption).foregroundStyle(.secondary).textSelection(.enabled).lineLimit(2).help(m.receivingFolderPath)
                            Text("Custom locations require the next compatible shared engine.").font(.caption2).foregroundStyle(.secondary)
                        }
                        Text("Clearing history keeps downloaded files in the received folder.").font(.caption).foregroundStyle(.secondary)
                        let groups = m.historyGroups()
                        if groups.isEmpty { Text("Files sent from Android appear here automatically.").foregroundStyle(.secondary).font(.callout) }
                        let visibleLimit = max(historyLimit,groups.prefix(while: { $0.incomplete }).count)
                        ForEach(groups.prefix(visibleLimit)) { group in
                            let items=group.items
                            VStack(alignment:.leading,spacing:6) {
                                    HStack {
                                        Label("From Android · \(items.count) \(items.count == 1 ? "file" : "files")",systemImage:"square.stack").font(.subheadline.bold())
                                        Spacer()
                                        if items.contains(where: { $0.done }) {
                                            Button { m.hideHistory(items.filter { $0.done }.map(\.id)) } label: { Image(systemName:"xmark.circle") }
                                                .buttonStyle(.borderless).foregroundStyle(.secondary).disabled(!m.ready || m.historyBusy).help("Remove completed entries from this shelf; keep files").accessibilityLabel("Remove completed shelf history")
                                        }
                                    }
                                    ForEach(items) { item in
                                        HStack(spacing:8) {
                                            HStack(spacing:6) {
                                                Image(systemName:fileIcon(item)).foregroundStyle(fileTint(item)).frame(width:26,height:26).background(fileTint(item).opacity(0.12),in:RoundedRectangle(cornerRadius:6))
                                                Text(item.name).lineLimit(1).truncationMode(.middle).help(item.name)
                                            }
                                            .frame(maxWidth:.infinity,alignment:.leading)
                                            .onDrag { if let url = try? m.receivedURL(item) { return NSItemProvider(object:url as NSURL) }; return NSItemProvider() }
                                            if item.done {
                                                HStack(spacing:5) {
                                                    if item.kind == "text" { Menu("Text") { Button("Copy") { m.copyText(item) }; Button("Open HTTPS link…") { m.openReceivedLink(item) } } }
                                                    if item.kind != "text" { Button("Copy file") { m.copyReceivedFile(item) } }
                                                    Button("Open") { m.openFile(item) }.help("Open file")
                                                    Button("Reveal") { m.revealFile(item) }.help("Reveal in Finder")
                                                    Button("Save As…") { m.saveAs(item) }.disabled(m.exporting).help("Save a separate copy")
                                                    Button { m.hideHistory([item.id]) } label: { Image(systemName:"xmark") }.disabled(!m.ready || m.historyBusy).help("Remove from history; keep file").accessibilityLabel("Remove from history")
                                                }.buttonStyle(.bordered).controlSize(.small).fixedSize(horizontal:true,vertical:false)
                                            } else {
                                                VStack(alignment:.trailing,spacing:3) {
                                                    Text(item.transferPaused == true ? "Paused" : item.stalled == true ? "Stalled · no activity" : "Receiving…").font(.caption).foregroundStyle(item.stalled == true ? Color.orange : Color.blue).fixedSize()
                                                    if item.size > 0 {
                                                        ProgressView(value:Double(item.offset ?? 0),total:Double(item.size)).frame(width:95)
                                                        Text("\(Int(100 * Double(item.offset ?? 0) / Double(item.size)))%").font(.caption2).foregroundStyle(.secondary)
                                                    }
                                                }
                                                if m.supportsTransferControl(item) { Button(item.transferPaused == true ? "Resume" : "Pause") { m.setTransferPaused(item,direction:"incoming") }.buttonStyle(.bordered).controlSize(.small) }
                                                if item.stalled == true && item.transferPaused != true {
                                                    Button { m.dismissPending(item) } label: { Image(systemName:"xmark") }.buttonStyle(.bordered).disabled(m.historyBusy || !m.ready).help("Hide stalled transfer; preserve partial data").accessibilityLabel("Remove stalled transfer")
                                                }
                                            }
                                        }.padding(.vertical,3)
                                        if item.id != items.last?.id { Divider() }
                                    }
                                }.padding(10).frame(maxWidth:.infinity,alignment:.leading).background(.thinMaterial,in:RoundedRectangle(cornerRadius:8))
                        }
                        if groups.count>visibleLimit { Button("Show more history (\(groups.count-visibleLimit) remaining)") { historyLimit=visibleLimit+30 }.buttonStyle(.bordered).frame(maxWidth:.infinity) }
        }
    }
    private func moduleBinding(_ key: String) -> Binding<Bool>? {
        switch key {
        case "autoJoin": return nil
        case "autoReturn": return nil
        case "manualPause": return Binding(get:{m.globalPaused},set:{m.setSharingPaused($0)})
        case "autoCopy": return $m.autoCopy
        case "autoSend": return $m.autoSend
        default: return nil
        }
    }
    private func moduleSlot(_ key: String) -> AnyView? {
        switch key {
        case "pairing": return AnyView(pairingSlot)
        case "directNetwork": return AnyView(Text("Existing Wi-Fi or Bluetooth · network unchanged").font(.caption).foregroundStyle(.secondary))
        case "devices": return AnyView(devicesSlot)
        case "sendShelf": return AnyView(VStack(alignment: .leading, spacing: 12) { sendSlot; clipboardSlot })
        case "receivedHistory": return AnyView(historySlot)
        case "diagnostics": return AnyView(diagnosticsSlot)
        default: return nil
        }
    }
    private var moduleLayout: some View {
        ScrollView {
            VStack(alignment:.leading, spacing:12) {
                if let manifest = m.moduleManifest, m.ready {
                    ConnectManifestView(manifest: manifest, bindingFor: moduleBinding, slotFor: moduleSlot,
                        hostAction: m.moduleHostAction, engineAction: { try await m.moduleEngineAction($0) }, isAvailable: m.moduleAvailable)
                } else {
                    Text(m.moduleError ?? (m.ready ? "Loading module interface…" : "Waiting for the shared engine"))
                        .foregroundStyle(.secondary)
                    Button("Reload module") { Task { await m.loadModule() } }.disabled(!m.ready || m.loadingModule)
                }
            }.frame(maxWidth:.infinity,alignment:.leading).padding(4)
        }.task(id: m.ready) { if m.ready { await m.loadModule() } }
    }
    private func section<ContentView: View>(_ title: String, @ViewBuilder content: () -> ContentView) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.headline)
            content()
        }.frame(maxWidth: .infinity, alignment: .leading)
            .padding(16).background(Color(nsColor:.controlBackgroundColor), in: RoundedRectangle(cornerRadius: 14))
            .overlay { RoundedRectangle(cornerRadius:14).strokeBorder(Color.primary.opacity(0.07)) }
    }
    private var selectedDevice: Device? { m.devices.first { $0.id == m.selected } }
    private var connectedDevice: Device? { m.pauseUpdating ? nil : selectedDevice.flatMap { m.deviceState($0) == "Connected" ? $0 : nil } }
    private var statusTitle: String {
        if m.pauseUpdating { return "Updating connection" }
        if m.globalPaused { return m.primaryClient ? "Disconnected by you" : "Sharing paused" }
        if !m.ready || !m.stateFresh { return "Engine unavailable" }
        if connectedDevice != nil { return "Connected" }
        if m.devices.isEmpty { return "Not paired" }
        if selectedDevice == nil { return "Choose a device" }
        if selectedDevice?.paused == true || selectedDevice?.connectionState == "paused" { return "Paused on phone" }
        return "Reconnecting"
    }
    private var statusIcon: String {
        if m.globalPaused { return "pause.circle.fill" }
        if connectedDevice != nil { return "checkmark.circle.fill" }
        return "circle.dashed"
    }
    private var connectionAction: some View {
        Button { m.setSharingPaused(!m.globalPaused) } label: {
            Label(m.globalPaused ? "Resume" : "Disconnect", systemImage:m.globalPaused ? "play.fill" : "pause.fill")
        }.buttonStyle(.bordered).disabled(!m.ready || !m.primaryClient || m.pauseUpdating || m.sending || m.exporting)
    }
    private var sharePage: some View {
        VStack(alignment:.leading,spacing:14) {
            HStack(spacing:14) {
                Image(systemName:"iphone").font(.system(size:30,weight:.medium)).foregroundStyle(Color.accentColor)
                    .frame(width:58,height:58).background(Color.accentColor.opacity(0.12),in:RoundedRectangle(cornerRadius:15))
                VStack(alignment:.leading,spacing:6) {
                    Text(selectedDevice?.name ?? "Your Android device").font(.title3.weight(.semibold)).lineLimit(2)
                    Label(statusTitle,systemImage:statusIcon).font(.subheadline.weight(.medium))
                        .foregroundStyle(m.globalPaused ? Color.orange : connectedDevice != nil ? Color.green : Color.secondary)
                    Text(m.globalPaused ? "Pairing kept. Resume when ready." : connectedDevice?.route ?? (m.devices.isEmpty ? "Pair once to share securely." : "Waiting for an authenticated route."))
                        .font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength:8)
                VStack(alignment:.trailing,spacing:6) {
                    if m.devices.isEmpty { Button("Pair device") { page = .devices }.buttonStyle(.borderedProminent) }
                    else {
                        connectionAction
                        if !m.globalPaused && connectedDevice == nil { Button("Retry") { m.refreshBluetoothConnection() }.buttonStyle(.borderless).disabled(!m.canRefreshBluetooth) }
                        if m.devices.count > 1 { Button("Choose device") { page = .devices }.buttonStyle(.borderless) }
                    }
                }
            }.padding(16).frame(maxWidth:.infinity,alignment:.leading)
                .background(Color.accentColor.opacity(0.065),in:RoundedRectangle(cornerRadius:16))
                .overlay { RoundedRectangle(cornerRadius:16).strokeBorder(Color.accentColor.opacity(0.15)) }
            HStack(spacing:12) {
                workspaceMetric("Waiting to send", value:m.pendingOfferCount, icon:"arrow.up.circle")
                workspaceMetric("Receiving", value:m.pending.count, icon:"arrow.down.circle")
            }
            section("Send files") { sendSlot }
            section("Send text") {
                clipboardSlot
                Button("Send clipboard to phone") { m.sendClipboardNow() }.disabled(m.trustedTarget() == nil)
            }
        }
    }
    private func workspaceMetric(_ name:String,value:Int,icon:String) -> some View {
        Button { page = .activity } label: {
            HStack(spacing:10) {
                Image(systemName:icon).font(.title2).foregroundStyle(Color.accentColor)
                VStack(alignment:.leading,spacing:2) {
                    Text("\(value)").font(.title3.weight(.semibold)).monospacedDigit()
                    Text(name).font(.caption).foregroundStyle(.secondary)
                }
                Spacer(minLength:0)
                Image(systemName:"chevron.right").font(.caption2).foregroundStyle(.secondary)
            }.padding(12).frame(maxWidth:.infinity,alignment:.leading)
                .background(Color(nsColor:.controlBackgroundColor),in:RoundedRectangle(cornerRadius:12))
        }.buttonStyle(.plain).accessibilityLabel("\(name): \(value)")
    }
    private var activityPage: some View {
        VStack(alignment:.leading,spacing:18) {
            section("Outgoing") {
                HStack { Label("\(m.pendingOfferCount) waiting",systemImage:"arrow.up.circle"); Spacer(); Button("Send files") { page = .share } }
                Text("\(m.offers.count - m.pendingOfferCount) delivered").font(.caption).foregroundStyle(.secondary)
                ForEach(Array(m.offers.suffix(20).reversed())) { item in
                    HStack(spacing:8) {
                        Image(systemName:item.done ? "checkmark.circle" : "arrow.up.circle")
                        VStack(alignment:.leading,spacing:2) {
                            Text(item.name).lineLimit(1)
                            Text(ByteCountFormatter.string(fromByteCount:item.size,countStyle:.file)).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Text(item.done ? "Delivered" : item.transferPaused == true ? "Paused" : "Waiting").font(.caption).foregroundStyle(.secondary)
                        if m.supportsTransferControl(item) { Button(item.transferPaused == true ? "Resume" : "Pause") { m.setTransferPaused(item,direction:"outgoing") }.buttonStyle(.bordered).controlSize(.small) }
                    }
                }
                Button("Review unfinished Share request…") { m.reviewShareInbox() }

            }
            section("Received") {
                HStack {
                    Button("Open folder") { m.openReceived() }.disabled(!m.ready)
                    Spacer()
                    Button("Clear history") { clearingLogs = false; confirmCleanup = true }.disabled(!m.ready || m.historyBusy || m.received.isEmpty)
                }
                historySlot
            }
        }
    }
    private var devicesPage: some View {
        VStack(alignment:.leading,spacing:18) {
            section("Trusted devices") {
                if m.devices.isEmpty { Text("No paired devices yet").foregroundStyle(.secondary) }
                if m.devices.count > 1 {
                    Picker("Active recipient",selection:$m.selected) { ForEach(m.devices) { Text($0.name).tag($0.id) } }.disabled(m.sending)
                }
                devicesSlot
                if !m.devices.isEmpty {
                    HStack { connectionAction; Spacer(); Button("Retry connection") { m.refreshBluetoothConnection() }.disabled(!m.canRefreshBluetooth) }
                }
            }
            section("Pair a device") {
                if showPairing || m.devices.isEmpty || !m.pairings.isEmpty || !m.code.isEmpty { pairingSlot }
                else { Button("Pair another device") { showPairing = true }.disabled(m.globalPaused) }
            }
        }
    }
    private var settingsPage: some View {
        VStack(alignment:.leading,spacing:18) {
            section("Connection") {
                Toggle("Bluetooth fallback",isOn:$m.bluetoothOffline)
                Text("Automatic routing: existing local Wi-Fi or Bluetooth").font(.callout).foregroundStyle(.secondary)
                Text("Never changes your Wi-Fi network.").font(.caption).foregroundStyle(.secondary)
                if !m.globalPaused { Text(m.bluetoothStatus).font(.caption).foregroundStyle(.secondary) }
                diagnosticsSlot
            }
            section("Clipboard privacy") {
                let trusted = m.devices.contains { $0.id == m.selected && $0.permanent }
                let enabled = m.ready && m.stateFresh && m.primaryClient && trusted
                Toggle("Automatically receive phone clipboard",isOn:$m.autoCopy).disabled(!enabled)
                Toggle("Automatically send copied Mac text",isOn:$m.autoSend).disabled(!enabled)
                Text(m.autoSend || m.autoCopy ? "Automatic sync enabled for selected direction(s)" : "Manual copy & paste • send or receive only when requested").font(.caption).foregroundStyle(.secondary)
                HStack {
                    Button("Manual only") { m.autoSend=false; m.autoCopy=false }.disabled(!m.autoSend && !m.autoCopy)
                    Button("Send clipboard") { m.sendClipboardNow() }.disabled(m.trustedTarget()==nil)
                    Button("Receive clipboard") { m.receiveClipboardNow() }.disabled(!m.canManuallyReceiveClipboard)
                }
                Button("Send copied files or image") { m.sendRichClipboard() }.disabled(!enabled || m.connectionPaused)
                Text("Images and files are manual transfers. They are not automatically pasted on the phone.").font(.caption).foregroundStyle(.secondary)
                Button("Review Share Inbox…") { m.reviewShareInbox() }
                Text("System-wide: select text or files, then choose Send to Android in Services. Enable Services in Keyboard Shortcuts if needed.").font(.caption).foregroundStyle(.secondary)
                if !m.ready || !m.stateFresh {
                    Label("Waiting for the shared engine. Refresh the connection.",systemImage:"info.circle").font(.caption).foregroundStyle(.secondary)
                } else if !m.primaryClient {
                    Label("Another host owns automatic clipboard sharing. Quit Main DropShelf if you want to manage it here, then wait for this app to become the primary client.",systemImage:"info.circle").font(.caption).foregroundStyle(.secondary)
                } else if !trusted {
                    Label("Select a trusted phone in Devices first.",systemImage:"info.circle").font(.caption).foregroundStyle(.secondary)
                } else if m.connectionPaused {
                    Text("Clipboard sharing resumes when you resume the connection.").font(.caption).foregroundStyle(.secondary)
                }
                Text("Trusted devices only. Automatic Android sending requires DropShelf Keyboard.").font(.caption).foregroundStyle(.secondary)
            }
            section("Watch folders") {
                if let path=m.watchedFolder {Text(path).font(.caption).lineLimit(2);Button("Stop watching") {m.stopWatchFolder()}}
                else {Button("Choose watch folder") {m.chooseWatchFolder()}.disabled(!m.ready || !m.stateFresh || !m.primaryClient || m.selected.isEmpty || m.connectionPaused)}
                Text("Session only. New top-level files are queued after two stable scans. Stops on pause, disconnect or uncertain submission.").font(.caption).foregroundStyle(.secondary)
            }
            section("About and diagnostics") {
                Text("Version \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "Unknown") · Engine \(m.runningEngineVersion ?? "Not running")").font(.callout).foregroundStyle(.secondary)
                Button(m.checkingUpdate ? "Checking…" : "Check for Updates") { m.checkForUpdates() }.disabled(m.checkingUpdate)
                Button("Reveal diagnostic log") { m.openLogs() }
                Button("Clear diagnostic logs…") { clearingLogs = true; confirmCleanup = true }.disabled(!m.ready || m.historyBusy)
                Button("Open module interface") { showModule = true }
            }
        }
    }
    private func navIcon(_ item: ConnectPage) -> String {
        switch item { case .share: return "arrow.left.arrow.right"; case .activity: return "folder"; case .devices: return "laptopcomputer.and.iphone"; case .settings: return "gearshape" }
    }
    private var navigation: some View {
        VStack(alignment:.leading,spacing:8) {
            HStack(spacing:9) {
                ConnectBrandIcon().frame(width:34,height:34)
                VStack(alignment:.leading,spacing:2) {
                    Text("DropShelf").font(.headline)
                    Text("Connect").font(.caption).foregroundStyle(.secondary)
                }
            }.padding(.bottom,18)
            ForEach(ConnectPage.allCases) { item in
                Button { page=item; showModule=false } label: {
                    HStack(spacing:10) {
                        Image(systemName:navIcon(item)).font(.system(size:16,weight:.medium)).frame(width:22)
                        Text(item.rawValue).font(.callout.weight(page == item && !showModule ? .semibold : .regular))
                        Spacer(minLength:0)
                    }.padding(.horizontal,10).frame(height:40)
                        .foregroundStyle(page == item && !showModule ? Color.accentColor : Color.primary)
                        .background(page == item && !showModule ? Color.accentColor.opacity(0.12) : Color.clear,in:RoundedRectangle(cornerRadius:9))
                }.buttonStyle(.plain).accessibilityAddTraits(page == item && !showModule ? .isSelected : [])
            }
            Spacer(minLength:8)
            Divider()
            Label(statusTitle,systemImage:statusIcon).font(.caption.weight(.medium)).lineLimit(2)
                .foregroundStyle(m.globalPaused ? Color.orange : connectedDevice != nil ? Color.green : Color.secondary)
            if let route=connectedDevice?.route, !m.globalPaused { Text(route).font(.caption).foregroundStyle(.secondary) }
            Text("Engine \(m.runningEngineVersion ?? "—")").font(.caption2).foregroundStyle(.secondary)
        }.padding(14).frame(width:174).frame(maxHeight:.infinity,alignment:.topLeading).background(.regularMaterial)
    }
    private var pageSubtitle: String {
        switch page {
        case .share: return "Send files, text and clipboard."
        case .activity: return "Track deliveries and received files."
        case .devices: return "Pair once. Manage trusted devices."
        case .settings: return "Availability, privacy and diagnostics."
        }
    }
    var body: some View {
        HStack(spacing:0) {
            navigation
            Divider()
            VStack(alignment:.leading,spacing:12) {
                HStack(alignment:.center) {
                    VStack(alignment:.leading,spacing:4) {
                        Text(showModule ? "Module interface" : page.rawValue).font(.largeTitle.weight(.semibold))
                        Text(showModule ? "Compatibility view" : pageSubtitle).font(.callout).foregroundStyle(.secondary)
                    }
                    Spacer(minLength:8)
                    if showModule { Button("Back") { showModule=false } }
                }
                if showModule { moduleLayout }
                else {
                    ScrollView {
                        VStack(alignment:.leading,spacing:14) {
                            switch page {
                            case .share: sharePage
                            case .activity: activityPage
                            case .devices: devicesPage
                            case .settings: settingsPage
                            }
                        }.frame(maxWidth:820).frame(maxWidth:.infinity,alignment:.center).padding(.vertical,4).padding(.horizontal,2)
                    }
                }
                Divider()
                HStack {
                    Text(m.message).font(.caption).foregroundStyle(.secondary).lineLimit(2).frame(maxWidth:.infinity,alignment:.leading).help(m.message)
                    if !m.ready { Button("Retry engine") { m.retryCore() } }
                }.frame(minHeight:22)
            }.padding(18).frame(maxWidth:.infinity,maxHeight:.infinity).background(Color(nsColor:.windowBackgroundColor))
        }.frame(minWidth:730,minHeight:540)
        .confirmationDialog(clearingLogs ? "Clear diagnostic logs?" : "Clear received history?",isPresented:$confirmCleanup,titleVisibility:.visible) {
            Button(clearingLogs ? "Clear logs" : "Clear history",role:.destructive) { if clearingLogs { m.clearLogs() } else { m.hideHistory() } }
            Button("Cancel",role:.cancel) {}
        } message: { Text(clearingLogs ? "Existing diagnostic messages will be erased. New events will continue to be logged." : "Downloaded files, trusted pairing and active transfers will be kept. Only completed entries will be removed from this list.") }
        .alert("Software Updates",isPresented:Binding(get:{ m.updateResult != nil },set:{ if !$0 { m.updateResult = nil } })) {
            if m.updateAvailable { Button("Open GitHub Releases") { if let url = URL(string: ReleaseCheck.releasesPage) { NSWorkspace.shared.open(url) } } }
            Button("OK",role:.cancel) { m.updateResult = nil }
        } message: { Text(m.updateResult ?? "") }
        .alert("File action failed",isPresented:Binding(get:{ m.fileActionError != nil },set:{ if !$0 { m.fileActionError = nil } })) {
            Button("OK",role:.cancel) { m.fileActionError = nil }
        } message: { Text(m.fileActionError ?? "") }
    }
}
@MainActor final class Delegate: NSObject, NSApplicationDelegate { var model: Model?
    func applicationDidFinishLaunching(_ notification: Notification) { NSApp.servicesProvider=self; NSUpdateDynamicServices() }
    @objc func sendToAndroid(_ pboard: NSPasteboard, userData: String?, error: AutoreleasingUnsafeMutablePointer<NSString?>) {
        guard let model=model, let device=model.serviceTarget() else { error.pointee="Select a connected trusted Android device in DropShelf Connect first."; return }
        guard let selection = try? ShareServiceInput.read(pboard, maxFiles: SystemShareArchive.maxFiles) else { error.pointee="Choose supported regular files or text."; return }
        let urls = selection.files, text = selection.text
        let confirm=NSAlert()
        confirm.messageText="Send to \(device.name)?"
        confirm.informativeText=text == nil ? "Send \(urls.count) selected file(s) over your trusted connection." : "Send the selected text over your trusted connection."
        confirm.addButton(withTitle:"Send"); confirm.addButton(withTitle:"Cancel")
        NSApp.activate(ignoringOtherApps:true)
        guard confirm.runModal() == .alertFirstButtonReturn else { return }
        guard model.serviceTarget()?.id == device.id else { error.pointee="Connection changed; nothing sent."; return }
        model.submitSystemShare(files:urls,text:text,to:device)
    }
    @objc func copyToPhone(_ pboard: NSPasteboard, userData: String?, error: AutoreleasingUnsafeMutablePointer<NSString?>) {
        guard let model=model, let device=model.trustedTarget(), let text=ShareServiceInput.clipboard(pboard) else { error.pointee="Select eligible text and connect a trusted phone first."; return }
        model.queueClipboard(text,to:device)
    }
     func applicationWillTerminate(_ notification: Notification) { model?.stop() }; func applicationShouldTerminateAfterLastWindowClosed(_ sender:NSApplication)->Bool { false } }
@main @MainActor struct ShareBeta: App {
    @NSApplicationDelegateAdaptor(Delegate.self) var delegate
    @StateObject private var model = Model()
    var body: some Scene {
        WindowGroup("DropShelf Connect",id:"main") { Content(m:model).onAppear { delegate.model=model; model.start() } }.windowStyle(.titleBar).defaultSize(width:860,height:700)
        MenuBarExtra("DropShelf Connect",systemImage:"arrow.left.arrow.right.circle") {
            ClipboardMenu(model:model).onAppear { delegate.model=model; model.start() }
        }
    }
}

@MainActor struct ClipboardMenu: View {
    @ObservedObject var model: Model
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        Button("Open DropShelf Connect") { openWindow(id:"main"); NSApp.activate(ignoringOtherApps:true) }
        Divider()
        Button(model.globalPaused ? "Resume connection" : "Disconnect") { model.setSharingPaused(!model.globalPaused) }.disabled(!model.ready || !model.primaryClient || model.pauseUpdating || model.sending || model.exporting)
        Toggle("Send clipboard automatically",isOn:$model.autoSend).disabled(!model.primaryClient)
        Toggle("Receive clipboard automatically",isOn:$model.autoCopy).disabled(!model.primaryClient)
        Button("Review Share Inbox…") { openWindow(id:"main"); NSApp.activate(ignoringOtherApps:true); model.reviewShareInbox() }
        Button("Send clipboard now") { model.sendClipboardNow() }.disabled(model.trustedTarget()==nil)
        Button("Receive phone clipboard now") { model.receiveClipboardNow() }.disabled(!model.canManuallyReceiveClipboard)
        Divider()
        Button("Quit DropShelf Connect") { NSApp.terminate(nil) }
    }
}
