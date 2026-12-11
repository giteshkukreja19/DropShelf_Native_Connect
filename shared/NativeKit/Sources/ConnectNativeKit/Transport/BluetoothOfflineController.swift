#if os(macOS)
import Foundation
import CoreBluetooth

/// Opt-in central; only relays opaque TLS to the verified engine peer listener.
/// GATT data is routing metadata, never identity/authentication.
final class BluetoothOfflineController: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    private let service = CBUUID(string: "E0FA4D8D-9BED-4B12-A91A-443D727F80B0")
    private let endpoint = CBUUID(string: "E0FA4D8D-9BED-4B12-A91A-443D727F80B1")
    private var manager: CBCentralManager?
    private var peer: CBPeripheral?
    private var bridge: BluetoothTLSBridge?
    private var timer: Timer?
    private var target = ""
    private var peerPort: UInt16 = 0
    private var backoff: TimeInterval = 1
    private var generation = UUID()
    private var enabled = false
    private var discoverySuspended = false
    private var foreground = false
    private var manualUntil: TimeInterval = 0
    private var scanning = false
    var connecting: Bool { peer != nil && bridge == nil }
    var status: ((String) -> Void)?
    var hasRelay: Bool { bridge != nil }
    func configure(service name: String, port: UInt16, foreground: Bool) {
        let wasSuspended = discoverySuspended
        discoverySuspended = false
        let becameForeground = foreground && !self.foreground
        self.foreground = foreground
        guard name.range(of: "^DSConnect-[a-f0-9]{12}$", options: .regularExpression) != nil, port == 43831 else { stop(); return }
        if enabled && name == target && port == peerPort {
            if (wasSuspended || becameForeground) && peer == nil && !scanning { scan() }
            return
        }
        stop(); enabled = true; target = name; peerPort = port; backoff = 1
        if manager == nil { manager = CBCentralManager(delegate: self, queue: .main) }
        else { scan() }
    }
    // Keep an already-open control relay, but never initiate a new connection while paused.
    func suspendDiscovery() {
        discoverySuspended = true; scanning = false; manualUntil = 0
        timer?.invalidate(); timer = nil; manager?.stopScan()
        if bridge == nil {
            generation = UUID(); let old = peer; peer = nil
            if let old { manager?.cancelPeripheralConnection(old); old.delegate = nil }
        }
        status?("Paused · pairing kept")
    }
    func stop() {
        guard enabled || bridge != nil || peer != nil else { return }
        enabled = false; manualUntil = 0; scanning = false; generation = UUID(); timer?.invalidate(); timer = nil
        manager?.stopScan(); let old = peer; peer = nil
        let relay = bridge; bridge = nil; relay?.stop()
        if let old { manager?.cancelPeripheralConnection(old); old.delegate = nil }
        status?("Bluetooth offline sharing off")
    }
    private func later(_ seconds: TimeInterval, _ action: @escaping () -> Void) {
        timer?.invalidate(); let epoch = generation
        let next = Timer(timeInterval: seconds, repeats: false) { [weak self] _ in
            guard let self, self.enabled, self.generation == epoch else { return }; action()
        }
        timer = next; RunLoop.main.add(next, forMode: .common)
    }
    /// Only restart discovery while idle. An in-progress handshake or relay is never torn down by Refresh.
    func refreshDiscovery() {
        guard enabled, !discoverySuspended else { return }
        manualUntil = ProcessInfo.processInfo.systemUptime + 45
        if bridge != nil { status?("Bluetooth relay open · waiting for authenticated engine traffic"); return }
        if peer != nil { status?("Connecting to phone · please keep Bluetooth enabled"); return }
        backoff = 1; scan()
    }
    private func scan() {
        guard enabled, !discoverySuspended, let manager, manager.state == .poweredOn, peer == nil else { return }
        manager.stopScan(); scanning = true; status?("Searching for paired phone · waiting for Android advertisement…")
        let interactive = foreground || ProcessInfo.processInfo.systemUptime < manualUntil
        manager.scanForPeripherals(withServices: [service], options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        later(interactive ? 30 : 12) { [weak self] in
            guard let self else { return }; self.manager?.stopScan(); self.scanning = false
            self.status?("Waiting for phone · automatic retry continues")
            let active = self.foreground || ProcessInfo.processInfo.systemUptime < self.manualUntil
            self.later(active ? 2 : 8) { [weak self] in self?.scan() }
        }
    }
    private func failed(_ detail: String) {
        guard enabled else { return }
        generation = UUID(); scanning = false; timer?.invalidate(); timer = nil
        manager?.stopScan(); let old = peer; peer = nil
        let relay = bridge; bridge = nil; relay?.stop()
        if let old { manager?.cancelPeripheralConnection(old); old.delegate = nil }
        if discoverySuspended { status?("Paused · pairing kept"); return }
        status?(detail); let delay = min(backoff, foreground ? 4 : 15); backoff = min(15, backoff * 2)
        later(delay) { [weak self] in self?.scan() }
    }
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard enabled else { return }
        if central.state == .poweredOn { if peer == nil { scan() } }
        else { failed("Bluetooth unavailable · check permission and radio") }
    }
    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData a: [String: Any], rssi: NSNumber) {
        guard enabled, !discoverySuspended, peer == nil, (a[CBAdvertisementDataIsConnectable] as? NSNumber)?.boolValue != false else { return }
        c.stopScan(); scanning = false; peer = p; p.delegate = self; status?("Phone found · connecting over Bluetooth…"); c.connect(p, options: nil)
        later(15) { [weak self] in self?.failed("Bluetooth discovery timed out · retrying") }
    }
    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) { guard enabled, peer === p else { return }; status?("Phone connected · discovering secure transport…"); p.discoverServices([service]) }
    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) { if peer === p { failed("Bluetooth connection failed · retrying") } }
    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) { if peer === p { failed("Bluetooth disconnected · retrying") } }
    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard enabled, peer === p else { return }
        guard error == nil, let s = p.services?.first(where: { $0.uuid == service }) else { failed("Bluetooth service unavailable"); return }
        p.discoverCharacteristics([endpoint], for: s)
    }
    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        guard enabled, peer === p else { return }
        guard error == nil, let ch = s.characteristics?.first(where: { $0.uuid == endpoint }) else { failed("Bluetooth endpoint unavailable"); return }
        p.readValue(for: ch)
    }
    func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        guard enabled, peer === p, ch.uuid == endpoint else { return }
        // 6 bytes of public service ID + 2-byte PSM; fits the default ATT MTU.
        guard error == nil, let d = ch.value, d.count == 8 else { failed("Bluetooth endpoint invalid"); return }
        let b = Array(d); let id = b.prefix(6).map { String(format: "%02x", $0) }.joined()
        let psm = (UInt16(b[6]) << 8) | UInt16(b[7])
        guard target == "DSConnect-" + id, psm != 0 else { failed("Bluetooth endpoint belongs to another Mac"); return }
        status?("Opening Bluetooth data channel…"); p.openL2CAPChannel(psm)
    }
    func peripheral(_ p: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard enabled, peer === p, bridge == nil else {
            channel?.inputStream?.close(); channel?.outputStream?.close(); return
        }
        let epoch = generation
        guard error == nil, let channel, let relay = BluetoothTLSBridge(channel: channel, verifiedPeerPort: peerPort, ended: { [weak self] _ in
            guard let self, self.enabled, self.generation == epoch, self.peer != nil else { return }
            self.failed("Bluetooth relay ended · retrying")
        }) else { failed("Bluetooth relay unavailable"); return }
        timer?.invalidate(); timer = nil; bridge = relay; backoff = 1
        status?("Bluetooth relay open · waiting for authenticated engine traffic")
        relay.start()
    }
}

#endif
