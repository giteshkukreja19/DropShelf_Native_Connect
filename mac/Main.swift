import SwiftUI
import Darwin
import AppKit
import CoreWLAN
import CoreLocation
import CoreImage.CIFilterBuiltins
import UniformTypeIdentifiers

struct PhoneBattery: Decodable, Equatable { let percent: Int; let charging: Bool }
struct PhoneNotificationCount: Decodable, Equatable, Identifiable { let app: String; let count: Int; var id: String { app } }
struct PhoneTelemetry: Decodable, Equatable { let battery: PhoneBattery?; let notifications: [PhoneNotificationCount]? }
struct Device: Decodable, Identifiable, Equatable { let id: String; let name: String; let permanent: Bool; let online: Bool; var route: String? = nil; var paused: Bool? = nil; var connectionState: String? = nil; var telemetry: PhoneTelemetry? = nil }
struct RemoteFileEntry: Decodable, Identifiable { let id: String; let name: String }
struct RemoteFileCatalog: Decodable { let grant: String; let files: [RemoteFileEntry]; let expiresIn: Int; let pending: Bool }
struct RemoteFileRequest: Decodable { let ok: Bool; let request: String }
struct PairRequest: Decodable, Identifiable, Equatable { let request: String; let name: String; let pin: String; var id: String { request } }
struct Item: Decodable, Identifiable, Equatable { let id: String; let batch: String; let name: String; let path: String?; let size: Int64; let done: Bool; let kind: String?; var owner: String? = nil; var created: Double? = nil; var offset: Int64? = nil; var stalled: Bool? = nil }
struct DirectJoin: Decodable, Equatable { let id: String; let device: String; let ssid: String; let mode: String }
struct DirectReturn: Decodable { let id: String; let device: String; let ack: Bool }
struct ReturnReceipt: Decodable { let id: String }
struct JoinCredentials: Decodable { let ssid: String; let password: String }
struct CancelledTransfer: Decodable { let id: String; let batch: String; let owner: String; let direction: String }
struct Snapshot: Decodable { let pairings: [PairRequest]; let devices: [Device]; let received: [Item]?; let pending: [Item]; let offers: [Item]?; let historyRevision: String?; let addresses: [String]; let service: String; let directJoin: DirectJoin?; let directReturn: DirectReturn?; let macPaused: Bool?; let cancelledTransfers: [CancelledTransfer]? }
struct QueueResult: Decodable { let queued: Int; let batch: String }
struct ClipboardMessage: Decodable { let text: String?; let id: String? }
struct Ready: Decodable { let adminPort: Int }
struct SharedEngine: Decodable, Equatable { let schema: Int; let engineVersion: String; let adminPort: Int; let pid: Int; let token: String }
struct ClientLease: Decodable { let primary: Bool }
struct ComponentInfo: Decodable { let engineVersion: String; let adminAPI: Int; let peerProtocol: Int; let stateFormat: Int; let payloadSHA256: String? }
final class LoopbackOnly: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
struct Invite: Decodable { let code: String; let expiresIn: Int }

@MainActor final class Model: ObservableObject {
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
        case "host.wifiAccess": return primaryClient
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
    @Published var manualPause = UserDefaults.standard.bool(forKey:"manualPause31") { didSet { UserDefaults.standard.set(manualPause,forKey:"manualPause31"); Task { await publishPolicy() } } }
    private var publishedPause: Bool?, publishedWindow: Bool?, policyBusy = false
    private var lastTimedRefresh = Date.distantPast
    private var historyRevision: String?
    func timedRefresh() async {
        let interval: TimeInterval = connectionPaused ? 4 : publishedWindow == false ? 3 : 1
        guard Date().timeIntervalSince(lastTimedRefresh) >= interval - 0.1 else { return };lastTimedRefresh=Date();await refresh()
    }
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
    private var appliedClipboardID: String?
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
    var remoteBrowsingSupported: Bool { runningEngineVersion == "0.44.0" && ready && stateFresh }
    func remoteCatalog(device: String) async throws -> RemoteFileCatalog {
        guard remoteBrowsingSupported, !globalPaused, eligibleFileRecipients.contains(where:{$0.id == device}) else { throw NSError(domain:"RemoteFiles",code:1,userInfo:[NSLocalizedDescriptionKey:"Connect a trusted phone using engine 0.44.0 first."]) }
        return try await request("/remote-files/list",body:["device":device])
    }
    func requestRemoteFile(device: String, grant: String, file: String) async throws -> RemoteFileRequest {
        guard remoteBrowsingSupported, !globalPaused, eligibleFileRecipients.contains(where:{$0.id == device}) else { throw NSError(domain:"RemoteFiles",code:1,userInfo:[NSLocalizedDescriptionKey:"Phone is no longer available."]) }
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
                    let receipt: QueueResult = try await request("/queue",body:["device":target.id,"paths":submitted.map(\.path)])
                    if receipt.queued == submitted.count {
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
    @Published var expiry = Date.distantPast
    @Published var selected = UserDefaults.standard.string(forKey:"selectedDevice29") ?? UserDefaults.standard.string(forKey:"clipboardTarget25") ?? "" { didSet { UserDefaults.standard.set(selected,forKey:"selectedDevice29"); if oldValue != selected { historyEnabled=false; if autoSend { autoSend = false }; if autoCopy { autoCopy = false }; appliedClipboardID = nil; lastClipboardChange = NSPasteboard.general.changeCount } } }
    @Published var message = "Starting Share Core…"
    @Published var ready = false
    @Published var pairingBusy = false
    @Published var sending = false
    @Published var fileActionError: String?
    @Published var exporting = false
    @Published var directJoin: DirectJoin?
    @Published var autoJoin = false
    @Published var autoReturn = UserDefaults.standard.bool(forKey:"autoReturn36") { didSet { UserDefaults.standard.set(autoReturn,forKey:"autoReturn36"); idleSince=nil } }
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
    private var ignoredJoin: String?
    var canSwitchWiFi: Bool { primaryClient && !switchingWiFi && !requestingReturn && returnID == nil && !sending && !exporting && pending.isEmpty && pendingOfferCount == 0 }
    func considerJoin(_ offer: DirectJoin?) {
        let eligible = offer.flatMap { candidate in devices.contains(where: { $0.id == candidate.device && $0.permanent }) && candidate.id != ignoredJoin ? candidate : nil }
        if directJoin != eligible { directJoin = eligible }
        if primaryClient, !connectionPaused, autoJoin, let candidate = eligible, candidate.device == selected, canSwitchWiFi, directWiFiName == nil { joinDirect(candidate) }
    }
    func ignoreJoin(_ offer: DirectJoin) { ignoredJoin = offer.id; directJoin = nil }
    func joinDirect(_ offer: DirectJoin) {
        guard ready, !connectionPaused, canSwitchWiFi, directWiFiName == nil, directJoin == offer, devices.contains(where: { $0.id == offer.device && $0.permanent }) else { return }
        switchingWiFi = true; ignoredJoin = offer.id; directJoin = nil; message = "Joining private Wi-Fi…"
        Task {
            defer { switchingWiFi = false }
            do {
                let credentials: JoinCredentials = try await request("/direct-join", body: ["id":offer.id])
                guard credentials.ssid == offer.ssid else { throw NSError(domain:"WiFi",code:1) }
                let result = try await Task.detached(priority:.userInitiated) { () -> (String?, String?) in
                    guard let interface = CWWiFiClient.shared().interface() else { throw NSError(domain:"WiFi",code:2) }
                    let old = interface.ssid(), name = interface.interfaceName
                    var candidate: CWNetwork?
                    for attempt in 0..<3 {
                        let matches = (try? interface.scanForNetworks(withSSID: Data(credentials.ssid.utf8))) ?? []
                        candidate = matches.filter({ $0.ssidData == Data(credentials.ssid.utf8) }).max(by: { $0.rssiValue < $1.rssiValue })
                        if candidate != nil { break }
                        if attempt < 2 { Thread.sleep(forTimeInterval: 0.8) }
                    }
                    guard let network = candidate else { throw NSError(domain:"WiFi",code:3) }
                    try interface.associate(to:network,password:credentials.password)
                    return (old,name)
                }.value
                previousWiFi = result.0; previousInterface = result.1; directWiFiName = credentials.ssid; directDevice=offer.device; directVerified=false; idleSince=nil; returnAttempted=false; sawDirectTransfer=false
                message = "Wi-Fi joined • waiting for authenticated phone connection"
            } catch { message = "Auto-join unavailable. Allow Wi-Fi/Location access if requested, or use the phone’s manual connection details." }
        }
    }
    func clearDirectSession() {
        previousWiFi=nil; previousInterface=nil; directWiFiName=nil; directDevice=nil; directVerified=false; idleSince=nil; returnID=nil; returnDeadline=nil; returnAttempted=false; sawDirectTransfer=false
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
        guard directWiFiName != nil, let device=directDevice else { return }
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
        if !pending.isEmpty || offers.contains(where: {!$0.done}) { sawDirectTransfer=true; idleSince=nil }
        guard canSwitchWiFi, !returnAttempted, autoReturn, previousWiFi != nil else { return }
        guard directVerified else { return }
        // Only return after a completed transfer or after the phone explicitly leaves the direct route.
        let localAgain=devices.contains(where:{$0.id==device && $0.online && $0.route=="Local Wi-Fi"})
        guard sawDirectTransfer || localAgain else { idleSince=nil; return }
        if idleSince==nil { idleSince=Date(); return }
        guard Date().timeIntervalSince(idleSince!)>=60 else { return }
        if online { requestReturn() } else if localAgain { returnAttempted=true; restoreWiFi() }
    }
    func restoreWiFi() {
        guard canSwitchWiFi, let name=previousWiFi, let interface=previousInterface, let direct=directWiFiName else { return }
        switchingWiFi=true
        Task {
            defer { switchingWiFi=false }
            let restored = await Task.detached(priority:.utility) { () -> Int in
                guard let wifi=CWWiFiClient.shared().interface(), wifi.interfaceName==interface else { return 0 }
                if wifi.ssid()==name { return 1 }
                if let current=wifi.ssid(), current != direct { return 2 }
                // No password in arguments; macOS may use its previously saved network credential.
                let p=Process(); p.executableURL=URL(fileURLWithPath:"/usr/sbin/networksetup")
                p.arguments=["-setairportnetwork",interface,name]; p.standardOutput=FileHandle.nullDevice; p.standardError=FileHandle.nullDevice
                do {
                    let done=DispatchSemaphore(value:0); p.terminationHandler={_ in done.signal()}; try p.run()
                    guard done.wait(timeout:.now()+20) == .success else { if p.isRunning { p.terminate() }; return 0 }
                    guard p.terminationStatus==0 else { return 0 }
                    for _ in 0..<10 { if wifi.ssid()==name { return 1 }; Thread.sleep(forTimeInterval:0.4) }
                    return 0
                } catch { return 0 }
            }.value
            if restored==1 { clearDirectSession(); message="Previous Wi-Fi restored" }
            else if restored==2 { clearDirectSession(); message="Wi-Fi changed manually; your current network was preserved" }
            else { message="Restore Wi-Fi from macOS Wi-Fi settings; saved credentials may require approval." }
        }
    }

    private var process: Process?
    private var adminPort = 0
    private var token = ""
    private let clientID = UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased()
    @Published private(set) var primaryClient = false
    @Published private(set) var remotePaused = false
    @Published private(set) var stateFresh = false
    var globalPaused: Bool { primaryClient ? manualPause : remotePaused }
    func deviceState(_ d: Device) -> String {
        guard ready, stateFresh, d.online else { return "Offline" }
        return globalPaused || d.paused == true || d.connectionState == "paused" ? "Paused" : "Connected"
    }
    private var running = false
    private var startup: Task<Void,Never>?
    private var lastLease = Date.distantPast
    private var failureCount = 0
    private var nextStart = Date.distantPast
    private var startupFailures = 0
    private var attachedEngine: SharedEngine?
    private var hostLaunchLease: EngineHostLaunchLease?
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
    private let session = URLSession(configuration: .ephemeral, delegate: LoopbackOnly(), delegateQueue: nil)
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
    private func descriptor() -> SharedEngine? {
        let f=state.appendingPathComponent("shared-engine.json")
        guard let attrs=try? FileManager.default.attributesOfItem(atPath:f.path),
              attrs[.type] as? FileAttributeType == .typeRegular,
              (attrs[.ownerAccountID] as? NSNumber)?.uint32Value == getuid(),
              let permissions=attrs[.posixPermissions] as? NSNumber, permissions.intValue & 0o077 == 0,
              let size=attrs[.size] as? NSNumber,size.intValue <= 4096,
              let data=try? Data(contentsOf:f),let d=try? JSONDecoder().decode(SharedEngine.self,from:data),
              d.schema==1,(1...65535).contains(d.adminPort),d.pid>1,d.pid<=Int(Int32.max),kill(Int32(d.pid),0)==0,
              (32...256).contains(d.token.utf8.count),d.token.utf8.allSatisfy({$0>=33 && $0<=126}) else { return nil }
        return d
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
            if attachedEngine != d { code = ""; expiry = .distantPast; pairings = [] }
            attachedEngine=d;attachedSelectionDigest=selected.metadataSHA256;attachmentEpoch=UUID();startupFailures=0
            remotePaused=snapshot.macPaused ?? false; manualPause=remotePaused; stateFresh=false; primaryClient=lease.primary;lastClipboardChange=NSPasteboard.general.changeCount;lastLease=Date();failureCount=0;ready=true;historyRevision=nil;initialSnapshot=true;publishedPause=nil;publishedWindow=nil
            message=primaryClient ? "Ready • Direct Wi-Fi / Local Wi-Fi" : "Ready • shared DropShelf engine"
            await publishPolicy();await refresh();return true
        } catch { return false }
    }
    private func beginAttachment() {
        guard running,startup==nil,Date()>=nextStart else { return }
        if hostLaunchLease == nil { hostLaunchLease = EngineHostLaunchLease.acquire(state:state) }
        guard hostLaunchLease != nil else {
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
                    remotePaused=snapshot.macPaused ?? false; manualPause=remotePaused
                }
                primaryClient=lease.primary;publishedPause=nil;publishedWindow=nil;lastClipboardChange=NSPasteboard.general.changeCount;initialSnapshot=true
            }
        } catch { if ready,attachmentEpoch == epoch { loseConnection() } }
    }
    private func loseConnection() {
        attachmentEpoch=UUID();ready=false;stateFresh=false;primaryClient=false;moduleManifest=nil;message="Reconnecting to shared engine…";nextStart=Date();beginAttachment()
    }
    private func scheduleClock() {
        timer?.invalidate()
        guard running else { return }
        // Keep the fast clipboard/transfer cadence only when it is useful.
        let windowOpen=NSApp.windows.contains { $0.isVisible && !$0.isMiniaturized && $0.canBecomeMain }
        let active=sending || !pending.isEmpty || pendingOfferCount>0 || directWiFiName != nil || switchingWiFi || !code.isEmpty
        let clipboardReady=ready && stateFresh && devices.contains { $0.id == selected && $0.permanent && $0.online }
        let interval=RefreshCadence.interval(active:active,windowOpen:windowOpen,paused:connectionPaused,clipboardEnabled:clipboardReady && (autoCopy || autoSend))
        let clock=Timer(timeInterval:interval,repeats:false) { [weak self] _ in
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
            Task { @MainActor in await self?.timedRefresh() }
        }
        clock.tolerance=interval*0.15;RunLoop.main.add(clock,forMode:.common);timer=clock
    }
    func stop() { attachmentEpoch=UUID();running=false;startup?.cancel();timer?.invalidate();timer=nil;ready=false;primaryClient=false;moduleManifest=nil;process=nil; if let f=readyFile {try? FileManager.default.removeItem(at:f)} }
    func retryCore() { guard !ready else { return };startupFailures=0;nextStart=Date();beginAttachment() }
    private func request<T: Decodable>(_ path: String, body: [String: Any]? = nil) async throws -> T {
        let data = try await requestData(path, body: body)
        return try JSONDecoder().decode(T.self, from: data)
    }
    private func requestData(_ path: String, body: [String: Any]? = nil) async throws -> Data {
        if ready && !selectionStillActive() { throw SharedEngineSelection.Failure.maintenance }
        let epoch = attachmentEpoch, port = adminPort, credential = token, wasReady = ready
        var r = URLRequest(url: URL(string: "http://127.0.0.1:\(adminPort)\(path)")!); r.timeoutInterval = path.hasPrefix("/status") || path.hasPrefix("/clipboard-") || path.hasPrefix("/client/") || path.hasPrefix("/component/") || path.hasPrefix("/ui/") || path.hasPrefix("/remote-files/") ? 4 : (["/invite", "/approve"].contains(path) ? 10 : 300)
        r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        if let body = body { r.httpMethod = "POST"; r.setValue("application/json", forHTTPHeaderField: "Content-Type"); r.httpBody = try JSONSerialization.data(withJSONObject: body) }
        let (data,response) = try await session.data(for: r)
        guard EngineStartupPolicy.acceptsResponse(requestEpoch:epoch,currentEpoch:attachmentEpoch,
            sameEndpoint:adminPort == port && token == credential,running:running,
            cancelled:Task.isCancelled,selectionValid:!wasReady || (ready && selectionStillActive())) else {
            throw SharedEngineSelection.Failure.maintenance
        }
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { let detail = (try? JSONSerialization.jsonObject(with: data) as? [String:Any])?["error"] as? String ?? "Request failed"; throw NSError(domain: "ShareBeta", code: 2, userInfo: [NSLocalizedDescriptionKey:detail]) }
        return data
    }
    func refresh() async {
        guard ready, !polling else { return }; let epoch=attachmentEpoch; polling = true; defer { polling = false }
        do { let s: Snapshot = try await request(historyRevision.map { "/status?history=\($0)" } ?? "/status"); guard ready,attachmentEpoch == epoch else { return }; stateFresh=true; if pairings != s.pairings { pairings = s.pairings }; if devices != s.devices { devices = s.devices }; if let items = s.received, received != items { if directWiFiName != nil { let oldIDs=Set(received.map(\.id)); if items.contains(where: { !oldIDs.contains($0.id) }) { sawDirectTransfer=true; idleSince=nil } }; received = items };
            for item in (s.received ?? []) where item.kind == "text" && !seenText.contains(item.id) {
                seenText.insert(item.id)
                if primaryClient && !initialSnapshot && autoCopy && !connectionPaused && item.owner == selected && devices.contains(where: { $0.id == selected && $0.permanent }) { copyText(item) }
            }
            initialSnapshot = false; remotePaused=s.macPaused ?? false; if !primaryClient && manualPause != remotePaused { manualPause=remotePaused }; failureCount=0; if networkAddresses != s.addresses { networkAddresses = s.addresses }; if pending != s.pending { pending = s.pending }; if let items = s.offers, offers != items { if directWiFiName != nil { let oldPending=Set(offers.filter{!$0.done}.map(\.id)); if items.contains(where: { $0.done && oldPending.contains($0.id) }) { sawDirectTransfer=true; idleSince=nil } }; offers = items }; historyRevision=s.historyRevision; if let tracking = trackedOutgoing { let batch = offers.filter { $0.batch == tracking.batch }; if s.cancelledTransfers?.contains(where: { $0.batch == tracking.batch && $0.direction == "outgoing" }) == true { trackedOutgoing=nil; trackedOutgoingDevice=nil; message="Outgoing batch cancelled • completed files kept" } else if batch.count == tracking.queued { let remaining = batch.filter { !$0.done }.count; if message.hasPrefix("Queued ") || message.hasPrefix("Outgoing queue:") { message = remaining == 0 ? "Delivered • \(tracking.queued) file(s) verified by phone" : "Outgoing queue: \(remaining) of \(tracking.queued) pending" }; if remaining == 0 { trackedOutgoing = nil } } else if let owner = trackedOutgoingDevice, !s.devices.contains(where: { $0.id == owner }) { trackedOutgoing = nil; trackedOutgoingDevice = nil; message = "Outgoing batch cancelled • pairing ended" } }; if host.isEmpty, let address = s.addresses.first { host = address }; if !devices.contains(where: {$0.id == selected}) { selected = devices.first?.id ?? "" }; if !code.isEmpty && (Date() > expiry || !s.pairings.isEmpty) { code = "" }; if message == "Core status temporarily unavailable" { message = "Ready • Direct Wi-Fi / Local Wi-Fi" }; if primaryClient { considerJoin(s.directJoin); monitorDirect(s.directReturn) } }
        catch { guard ready,attachmentEpoch == epoch else { return }; stateFresh=false;failureCount += 1;message="Core status temporarily unavailable";if failureCount>=2 {loseConnection()} }
    }
    func pair() {
        guard ready, !pairingBusy, !pairingDecisionBusy, pairings.isEmpty else { return }
        let epoch=attachmentEpoch, mode=permanent
        pairingBusy=true
        Task {
            defer { pairingBusy=false }
            do {
                let snapshot:Snapshot=try await request("/status")
                guard ready,attachmentEpoch == epoch else { return }
                pairings=snapshot.pairings
                guard pairings.isEmpty else { code="";message="Review the pending pairing request first";return }
                let invite:Invite=try await request("/invite",body:["opaque":true,"permanent":mode])
                guard ready,attachmentEpoch == epoch else { return }
                code=invite.code;expiry=Date().addingTimeInterval(Double(invite.expiresIn));message="Enter code or scan QR within two minutes"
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
                code="";message=allow ? "Approved • phone will finish pairing" : "Pairing declined";await refresh()
            } catch { if ready,attachmentEpoch == epoch { message=error.localizedDescription;await refresh() } }
        }
    }
    func copyText(_ item: Item) { guard item.kind == "text", item.size <= 262144, let path=item.path, let text=try? String(contentsOfFile:path,encoding:.utf8) else { return }; NSPasteboard.general.clearContents(); NSPasteboard.general.setString(text,forType:.string); lastClipboardChange = NSPasteboard.general.changeCount; message = "Received text copied" }
    func sendText() { guard ready,stateFresh else { message="Shared engine unavailable"; return }; guard !connectionPaused, !switchingWiFi, !requestingReturn, returnID == nil else { message="Resume connection first"; return }; let text=outgoingText, device=selected, epoch=attachmentEpoch; Task { guard selected==device,attachmentEpoch==epoch,ready,stateFresh,!connectionPaused else { return }; do { let _: [String:Int] = try await request("/queue-text",body:["device":device,"text":text]); if historyEnabled,historyScope==device,attachmentEpoch==epoch { clipboardHistory.save(text,scope:device) }; if outgoingText==text { outgoingText = "" }; message="Text queued"; await refresh() } catch { message=error.localizedDescription } } }
    func copyPairCode() { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code,forType:.string); lastClipboardChange=NSPasteboard.general.changeCount }
    func trustedTarget() -> Device? {
        guard ready,stateFresh,!connectionPaused else { return nil }
        if let d=devices.first(where:{$0.id==selected && $0.permanent && $0.online}) { return d }
        guard selected.isEmpty else { return nil }; let candidates=devices.filter{$0.permanent && $0.online}; return candidates.count==1 ? candidates[0] : nil
    }
    func receiveClipboard() async {
        guard ready, stateFresh, primaryClient, autoCopy, !connectionPaused, !clipboardReceiving, !clipboardSending, let target=devices.first(where: { $0.id == selected && $0.permanent }) else { return }
        clipboardReceiving = true; defer { clipboardReceiving = false }
        do {
            let before = NSPasteboard.general.changeCount, epoch = attachmentEpoch
            let result: ClipboardMessage = try await request("/clipboard-read",body:["device":target.id])
            guard ready, stateFresh, attachmentEpoch == epoch, primaryClient, autoCopy, !connectionPaused, selected == target.id, let id=result.id, let text=result.text, !text.isEmpty, text.utf8.count <= 262144, !ClipboardPrivacy.sensitive(text) else { return }
            if appliedClipboardID != id {
                guard NSPasteboard.general.changeCount == before else { return }
                let pb=NSPasteboard.general; pb.clearContents()
                guard pb.setString(text,forType:.string) else { message="Could not update Mac clipboard"; return }
                pb.setData(Data(), forType:NSPasteboard.PasteboardType("org.nspasteboard.AutoGeneratedType"))
                lastClipboardChange=pb.changeCount; appliedClipboardID=id
                message="Clipboard received from \(target.name)"
            }
            let _: [String:Bool] = try await request("/clipboard-read",body:["device":target.id,"ack":id])
        } catch { /* Retain undelivered text in its short-lived mailbox. */ }
    }
    func queueClipboard(_ text: String, to device: Device) {
        guard !connectionPaused, !clipboardSending, ready, stateFresh, device.permanent, device.online, device.route != "Private VPN", !text.isEmpty, text.utf8.count <= 262144 else { return }
        clipboardSending=true
        let epoch=attachmentEpoch, initialSelection=selected
        Task { defer { clipboardSending=false }; guard ready, stateFresh, attachmentEpoch == epoch, selected == initialSelection, !connectionPaused, devices.contains(where: { $0.id == device.id && $0.permanent && $0.online && $0.route != "Private VPN" }) else { return }; do { let _: [String:Int] = try await request("/clipboard-send",body:["device":device.id,"text":text]); message="Clipboard queued for \(device.name)"; await refresh() } catch { message="Clipboard send failed: \(error.localizedDescription)" } }
    }
    func sendClipboardNow() { let pb = NSPasteboard.general; let types = Set((pb.types ?? []).map(\.rawValue)); guard types.isDisjoint(with:["org.nspasteboard.ConcealedType","org.nspasteboard.TransientType","org.nspasteboard.AutoGeneratedType"]), let target=trustedTarget(), let text=pb.string(forType:.string) else { message="Copy text and connect a trusted phone first"; return }; queueClipboard(text,to:target) }
    func checkClipboard() {
        guard primaryClient, autoSend, !clipboardReceiving else { return }
        let pb=NSPasteboard.general, change=pb.changeCount
        guard change != lastClipboardChange, !clipboardSending else { return }; lastClipboardChange=change
        guard autoSend, !connectionPaused, !clipboardSending, let target=devices.first(where: { $0.id == selected && $0.permanent && $0.online && $0.route != "Private VPN" }) else { return }
        let types=Set((pb.types ?? []).map(\.rawValue))
        guard types.isDisjoint(with:["org.nspasteboard.ConcealedType","org.nspasteboard.TransientType","org.nspasteboard.AutoGeneratedType"]), let text=pb.string(forType:.string), !text.isEmpty, text.utf8.count <= 262144 else { return }
        guard !ClipboardPrivacy.sensitive(text) else { return }
        queueClipboard(text,to:target)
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
                let r: QueueResult = try await request("/queue",body:["device":device,"paths":submitted.map(\.path)])
                guard r.queued == submitted.count else { message = "Unexpected queue receipt; selections kept. Check outgoing queue before retrying."; return }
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
    func revoke(_ d: Device) { let confirm = NSAlert(); confirm.messageText = "Forget \(d.name)?"; confirm.informativeText = "This ends trusted pairing and cancels pending transfers. Received files are kept. The phone learns of the change on its next authenticated connection."; confirm.addButton(withTitle:"Forget"); confirm.addButton(withTitle:"Cancel"); guard confirm.runModal() == .alertFirstButtonReturn else { return }; Task { do { let _: [String:Bool] = try await request("/revoke",body:["device":d.id]); code = ""; await refresh(); message = "Device forgotten • pair again to connect" } catch { message = error.localizedDescription } } }
}

struct QR: View {
    let text: String
    @State private var image: NSImage?
    var body: some View {
        Group {
            if let image = image { Image(nsImage:image).interpolation(.none).resizable().scaledToFit() }
            else { ProgressView() }
        }.frame(width:156,height:156).padding(12).background(.white)
        .task(id:text) {
            let filter = CIFilter.qrCodeGenerator(); filter.message = Data(text.utf8)
            if let out = filter.outputImage, let cg = CIContext().createCGImage(out, from:out.extent) {
                image = NSImage(cgImage:cg,size:NSSize(width:out.extent.width,height:out.extent.height))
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
    var body: some View {
        DisclosureGroup("Browse Android files") {
            VStack(alignment:.leading,spacing:8) {
                if !model.remoteBrowsingSupported {
                    Text("Requires verified engine 0.44.0.").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("Only files explicitly selected on Android are shown. Each download requires approval on the phone.").font(.caption).foregroundStyle(.secondary)
                    Picker("Phone",selection:$target) {
                        Text("Select trusted phone").tag("")
                        ForEach(model.eligibleFileRecipients) { d in Text(d.name).tag(d.id) }
                    }.disabled(busy)
                    Button("Refresh selected files") { refresh() }.disabled(busy || target.isEmpty)
                    if let catalog, model.eligibleFileRecipients.contains(where:{$0.id == target}) {
                        TimelineView(.periodic(from:.now,by:1)) { context in
                            if context.date < expiry {
                                ScrollView { VStack(alignment:.leading,spacing:6) {
                                    ForEach(catalog.files) { item in
                                        HStack { Image(systemName:"doc"); Text(item.name).lineLimit(1); Spacer(); Button("Request") { ask(item,catalog:catalog) }.disabled(busy || catalog.pending) }
                                    }
                                } }.frame(maxHeight:180)
                            } else { Text("Permission expired. Choose files again on Android.").font(.caption).foregroundStyle(.secondary) }
                        }
                    }
                    Text(notice).font(.caption).foregroundStyle(.secondary)
                }
            }.padding(.vertical,6)
        }.onChange(of:target) { _,_ in catalog=nil;expiry = .distantPast;notice="Choose files on the phone, then refresh here." }
         .onChange(of:model.remoteBrowsingSupported) { _,_ in catalog=nil;expiry = .distantPast }
         .onDisappear { catalog=nil;expiry = .distantPast }
    }
    private func refresh() {
        guard !busy else { return };busy=true;catalog=nil;let device=target
        Task { defer { busy=false };do { let result=try await model.remoteCatalog(device:device);guard target==device,model.remoteBrowsingSupported else{return};catalog=result;expiry=Date().addingTimeInterval(Double(max(0,min(300,result.expiresIn))));notice=result.pending ? "Request waiting on Android." : "Select a file to request." } catch { notice=error.localizedDescription } }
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
                    Text("Pair on the same local network. No address needed.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                    Text("Connection type").font(.caption).foregroundStyle(.secondary)
                    Picker("Connection type",selection:$m.permanent) { Text("Trusted device").tag(true); Text("One-time (1 hour)").tag(false) }.labelsHidden().pickerStyle(.segmented).frame(maxWidth:.infinity).accessibilityLabel("Connection type")
                    Button("Generate secure code") { m.pair() }.disabled(!m.ready || m.pairingBusy || m.pairingDecisionBusy || !m.pairings.isEmpty)
                    if !m.code.isEmpty { QR(text:m.code); Text(m.code).font(.system(.callout,design:.monospaced)).textSelection(.enabled).lineLimit(2); Button("Copy pairing code") { m.copyPairCode() }; Text("Single-use • 2 min • keep private").font(.caption) }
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
                        Text("If automatic discovery fails, enter the hotspot-side Mac address in Android Settings.").font(.caption2).foregroundStyle(.secondary)
                    }.font(.caption)
        }
    }
    private var devicesSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                    if m.connectionPaused { Text("Paused · pairing retained").font(.caption).foregroundStyle(.secondary) }
                    ForEach(m.devices) { d in VStack(alignment:.leading,spacing:4) { HStack { Circle().fill(m.deviceState(d) == "Connected" ? Color.green : Color.gray).frame(width:8,height:8); Text(d.name).lineLimit(2).truncationMode(.tail).help(d.name).frame(maxWidth:.infinity,alignment:.leading); VStack(alignment:.trailing,spacing:2) { Text(m.deviceState(d)).font(.caption).foregroundStyle(m.deviceState(d) == "Connected" ? Color.green : Color.secondary); Text(d.permanent ? "Trusted" : "Temporary").font(.caption2); if m.deviceState(d) == "Connected", let route=d.route, !route.isEmpty { Text(route).font(.caption2).foregroundStyle(.secondary) } }.fixedSize(horizontal:true,vertical:false); Button { m.revoke(d) } label: { Image(systemName:"xmark.circle") }.buttonStyle(.borderless).help("Forget device") }
                        if m.deviceState(d) == "Connected", let status=d.telemetry {
                            if let b=status.battery, (0...100).contains(b.percent) { Label("\(b.percent)%" + (b.charging ? " · Charging" : ""),systemImage:b.charging ? "battery.100percent.bolt" : "battery.100percent").font(.caption).foregroundStyle(.secondary) }
                            if let items=status.notifications { DisclosureGroup("Notifications · \(items.reduce(0){$0+min(999,max(0,$1.count))})") { if items.isEmpty { Text("No shared notifications").font(.caption).foregroundStyle(.secondary) }; ForEach(items.prefix(12)) { item in HStack { Text(item.app).lineLimit(1).truncationMode(.middle); Spacer(); Text("\(item.count)").monospacedDigit() }.font(.caption) }; Text("App counts only · no message content").font(.caption2).foregroundStyle(.secondary) }.font(.caption) }
                        }
                    } }
        }
    }
    private var sendSlot: some View {
        VStack(alignment:.leading, spacing: 8) {
                        RemoteBrowserPanel(model:m)
                        VStack(alignment:.leading,spacing:6) {
                            if m.files.isEmpty { Text("Drop files here or choose files").foregroundStyle(.secondary).frame(maxWidth:.infinity,minHeight:70) }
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
                                                    Button("Open") { m.openFile(item) }.help("Open file")
                                                    Button("Reveal") { m.revealFile(item) }.help("Reveal in Finder")
                                                    Button("Save As…") { m.saveAs(item) }.disabled(m.exporting).help("Save a separate copy")
                                                    Button { m.hideHistory([item.id]) } label: { Image(systemName:"xmark") }.disabled(!m.ready || m.historyBusy).help("Remove from history; keep file").accessibilityLabel("Remove from history")
                                                }.buttonStyle(.bordered).controlSize(.small).fixedSize(horizontal:true,vertical:false)
                                            } else {
                                                VStack(alignment:.trailing,spacing:3) {
                                                    Text(item.stalled == true ? "Stalled · no activity" : "Receiving…").font(.caption).foregroundStyle(item.stalled == true ? Color.orange : Color.blue).fixedSize()
                                                    if item.size > 0 {
                                                        ProgressView(value:Double(item.offset ?? 0),total:Double(item.size)).frame(width:95)
                                                        Text("\(Int(100 * Double(item.offset ?? 0) / Double(item.size)))%").font(.caption2).foregroundStyle(.secondary)
                                                    }
                                                }
                                                if item.stalled == true {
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
        case "autoJoin": return $m.autoJoin
        case "autoReturn": return $m.autoReturn
        case "manualPause": return $m.manualPause
        case "autoCopy": return $m.autoCopy
        case "autoSend": return $m.autoSend
        default: return nil
        }
    }
    private func moduleSlot(_ key: String) -> AnyView? {
        switch key {
        case "pairing": return AnyView(pairingSlot)
        case "directNetwork": return AnyView(directSlot)
        case "devices": return AnyView(devicesSlot)
        case "sendShelf": return AnyView(sendSlot)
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
    var body: some View {
        VStack(alignment:.leading, spacing:14) {
            HStack { ConnectBrandIcon(); VStack(alignment:.leading) { Text("DropShelf Connect").font(.title2.bold()); Text("\(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "Unknown") · Engine \(m.runningEngineVersion ?? "Not running")").font(.caption).foregroundStyle(.secondary) }; Spacer(); Label(m.connectionPaused ? "Paused" : m.devices.contains(where:{$0.online}) ? "Connected" : "Offline",systemImage:m.connectionPaused ? "pause.circle.fill" : m.devices.contains(where:{$0.online}) ? "checkmark.circle.fill" : "circle.dashed").font(.caption.weight(.semibold)).foregroundStyle(m.connectionPaused ? Color.orange : m.devices.contains(where:{$0.online}) ? Color.green : Color.secondary).padding(.horizontal,10).padding(.vertical,6).background(.thinMaterial,in:Capsule()) }
            if showModule { moduleLayout } else {
            HStack(alignment:.top,spacing:16) {
                ScrollView {
                VStack(alignment:.leading, spacing:10) {
                    Text("Pair Android").font(.headline)
                    pairingSlot
                    Text("Direct Wi-Fi").font(.headline)
                    Text("Start a private network on Android. Approve the join here, or join manually if the original Wi-Fi is unavailable.").font(.caption).foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                    Toggle("Auto-join selected trusted phone",isOn:$m.autoJoin).disabled(!m.primaryClient).font(.caption)
                    Toggle("Return to previous Wi-Fi after transfers",isOn:$m.autoReturn).disabled(!m.primaryClient).font(.caption)
                    if m.autoReturn { Text("Returns after 60 seconds with no pending files.").font(.caption2).foregroundStyle(.secondary) }
                    Button("Allow Wi-Fi discovery") { m.requestWiFiAccess() }.font(.caption)
                    directSlot
                    diagnosticsSlot
                    Text("Devices").font(.headline)
                    Button(m.manualPause ? "Resume connection" : "Pause connection") { m.manualPause.toggle() }.disabled(!m.ready || !m.primaryClient)
                    devicesSlot
                }.frame(maxWidth:.infinity,alignment:.leading).padding(.trailing,6)
                }.frame(width:300, alignment:.topLeading)
                Divider()
                ScrollView {
                    LazyVStack(alignment:.leading,spacing:12) {
                        Text("Send shelf").font(.headline)
                    sendSlot
                        Divider(); Toggle("Automatically receive phone clipboard",isOn:$m.autoCopy).disabled(!m.primaryClient)
                        Toggle("Automatically send copied Mac text to trusted phone",isOn:$m.autoSend).disabled(!m.primaryClient)
                        Text("Text only · trusted devices · works with the window closed. Android automatic sending requires DropShelf Keyboard; manual sharing works with other keyboards. Turn off sync before copying private content.").font(.caption).foregroundStyle(.secondary)
                        Button("Send clipboard to phone") { m.sendClipboardNow() }.disabled(m.trustedTarget()==nil)
                        HStack { Text("Receiving shelves").font(.headline); Spacer(); Button("Clear history") { clearingLogs = false; confirmCleanup = true }.disabled(!m.ready || m.historyBusy || m.received.isEmpty); Button("Received folder") { m.openReceived() }.disabled(!m.ready) }
                    historySlot
                    }.padding(.trailing,4)
                }
            }
            }
            Divider(); HStack { Text(m.message).font(.caption).foregroundStyle(.secondary).lineLimit(2).frame(maxWidth:.infinity,alignment:.leading); if !m.ready { Button("Retry core") { m.retryCore() } }; Button(showModule ? "Classic UI" : "Module UI") { showModule.toggle() }; Button(m.checkingUpdate ? "Checking…" : "Check for Updates") { m.checkForUpdates() }.disabled(m.checkingUpdate); Menu("Logs") {
                Button("Reveal diagnostic log") { m.openLogs() }
                Button("Clear diagnostic logs…") { clearingLogs = true; confirmCleanup = true }.disabled(!m.ready || m.historyBusy)
            }.fixedSize() }.frame(height:32)
        }.padding(18).frame(minWidth:900,minHeight:600)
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
    @objc func copyToPhone(_ pboard: NSPasteboard, userData: String?, error: AutoreleasingUnsafeMutablePointer<NSString?>) {
        guard let model=model, let device=model.trustedTarget(), let text=pboard.string(forType:.string), !text.isEmpty, text.utf8.count<=262144 else { error.pointee="Open DropShelf Connect and connect a trusted phone first."; return }
        model.queueClipboard(text,to:device)
    }
     func applicationWillTerminate(_ notification: Notification) { model?.stop() }; func applicationShouldTerminateAfterLastWindowClosed(_ sender:NSApplication)->Bool { false } }
@main @MainActor struct ShareBeta: App {
    @NSApplicationDelegateAdaptor(Delegate.self) var delegate
    @StateObject private var model = Model()
    var body: some Scene {
        WindowGroup("DropShelf Connect",id:"main") { Content(m:model).onAppear { delegate.model=model; model.start() } }.windowStyle(.titleBar).defaultSize(width:1000,height:680)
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
        Button(model.manualPause ? "Resume connection" : "Pause connection") { model.manualPause.toggle() }.disabled(!model.ready || !model.primaryClient)
        Toggle("Send clipboard automatically",isOn:$model.autoSend).disabled(!model.primaryClient)
        Toggle("Receive clipboard automatically",isOn:$model.autoCopy).disabled(!model.primaryClient)
        Button("Send clipboard now") { model.sendClipboardNow() }.disabled(model.trustedTarget()==nil)
        Divider()
        Button("Quit DropShelf Connect") { NSApp.terminate(nil) }
    }
}
