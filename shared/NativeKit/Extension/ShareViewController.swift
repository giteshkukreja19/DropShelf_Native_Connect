import AppKit
import UniformTypeIdentifiers

@objc(DSShareViewController)
final class DSShareViewController: NSViewController {
    private let status = NSTextField(wrappingLabelWithString: "Checking connected devices…")
    private let summary = NSTextField(wrappingLabelWithString: "")
    private let devices = NSPopUpButton(frame:.zero,pullsDown:false)
    private let progress = NSProgressIndicator()
    private lazy var save = NSButton(title:"Send",target:self,action:#selector(addItems))
    private lazy var cancel = NSButton(title:"Cancel",target:self,action:#selector(cancelRequest))
    private var timer: Timer?
    private var targets: [ShareInbox.Target] = []
    private var busy = false
    private var requestID: UUID?
    private var started = Date.distantPast
    private var root: URL?
    private var providers: [NSItemProvider] { (extensionContext?.inputItems ?? []).compactMap { $0 as? NSExtensionItem }.flatMap { $0.attachments ?? [] } }
    override func loadView() {
        let heading=NSTextField(labelWithString:"Send to Android"); heading.font = .systemFont(ofSize:18,weight:.semibold)
        let names=providers.compactMap(\.suggestedName)
        summary.stringValue = names.isEmpty ? "\(providers.count) selected item(s)" : names.prefix(3).joined(separator:"\n") + (names.count > 3 ? "\n+ \(names.count-3) more" : "")
        summary.maximumNumberOfLines=4; status.maximumNumberOfLines=4
        progress.style = .bar; progress.minValue=0; progress.maxValue=1; progress.isIndeterminate=true; progress.isHidden=true
        let buttons=NSStackView(views:[cancel,save]); buttons.orientation = .horizontal; buttons.spacing=8
        let stack=NSStackView(views:[heading,summary,devices,status,progress,buttons]); stack.orientation = .vertical; stack.alignment = .leading; stack.spacing=12
        stack.edgeInsets=NSEdgeInsets(top:18,left:20,bottom:18,right:20)
        let container=NSView(frame:NSRect(x:0,y:0,width:400,height:246)); container.addSubview(stack); stack.translatesAutoresizingMaskIntoConstraints=false
        NSLayoutConstraint.activate([stack.leadingAnchor.constraint(equalTo:container.leadingAnchor),stack.trailingAnchor.constraint(equalTo:container.trailingAnchor),stack.topAnchor.constraint(equalTo:container.topAnchor),stack.bottomAnchor.constraint(lessThanOrEqualTo:container.bottomAnchor),devices.widthAnchor.constraint(equalToConstant:350),progress.widthAnchor.constraint(equalToConstant:350)])
        devices.addItem(withTitle:"Choose connected phone"); devices.target=self; devices.action=#selector(selectionChanged); save.keyEquivalent="\r"; view=container; preferredContentSize=container.frame.size
        root=try? ShareInbox.sharedRoot(); save.isEnabled=false; tick()
        timer=Timer.scheduledTimer(withTimeInterval:0.5,repeats:true) { [weak self] _ in self?.tick() }
    }
    deinit { timer?.invalidate() }
    @objc private func selectionChanged() { updateAvailability() }
    private func updateAvailability() {
        guard !busy, requestID == nil else { return }
        let next=root.flatMap { ShareInbox.available($0) }?.targets ?? []
        if next != targets {
            let previous=devices.selectedItem?.representedObject as? String
            targets=next; devices.removeAllItems(); devices.addItem(withTitle:"Choose connected phone")
            for t in next { devices.addItem(withTitle:t.name + " · " + t.route); devices.lastItem?.representedObject=t.id }
            if let previous=previous, let index=next.firstIndex(where:{$0.id == previous}) { devices.selectItem(at:index+1) }
            else if previous == nil && next.count == 1 { devices.selectItem(at:1) }
        }
        let selected=devices.selectedItem?.representedObject as? String
        save.isEnabled = selected != nil && (1...ShareInbox.maxFiles).contains(providers.count)
        status.stringValue = (next.isEmpty ? "No connected phone. Keep the test host running and connect your phone." : (selected == nil ? "Choose a trusted phone." : "Ready to send securely."))
    }
    private func tick() {
        if let id=requestID, let root=root {
            if let receipt=try? ShareInbox.load(ShareInbox.Receipt.self,from:ShareInbox.receiptURL(root,id)), receipt.id == id {
                status.stringValue=receipt.detail
                if let count=receipt.count, let delivered=receipt.delivered, count>0 { progress.isIndeterminate=false; progress.doubleValue=Double(delivered)/Double(count) }
                if receipt.state == "delivered" { finish(); return }
                if ["textQueued","rejected","uncertain","cancelled"].contains(receipt.state) {
                    progress.stopAnimation(nil); progress.isHidden=true; cancel.title="Close"; cancel.isEnabled=true; busy=false; timer?.invalidate(); return
                }
                if receipt.state == "queued" { cancel.title="Done"; cancel.isEnabled=true }
            }
            if Date().timeIntervalSince(started)>120 { status.stringValue="Check Activity for the final result. No automatic retry."; cancel.title="Close"; cancel.isEnabled=true; busy=false; progress.stopAnimation(nil); timer?.invalidate() }
        } else { updateAvailability() }
    }
    private func finish() { timer?.invalidate(); extensionContext?.completeRequest(returningItems:[],completionHandler:nil) }
    @objc private func cancelRequest() {
        if requestID != nil { finish(); return } // Closing after submission never cancels or resends a transfer.
        guard !busy else { return }; timer?.invalidate(); extensionContext?.cancelRequest(withError:NSError(domain:NSCocoaErrorDomain,code:NSUserCancelledError))
    }
    @objc private func addItems() {
        guard !busy, requestID == nil, let root=root, let a=ShareInbox.available(root), let target=devices.selectedItem?.representedObject as? String, a.targets.contains(where:{$0.id == target}), (1...ShareInbox.maxFiles).contains(providers.count) else { updateAvailability(); return }
        busy=true; save.isEnabled=false; devices.isEnabled=false; cancel.isEnabled=false; status.stringValue="Preparing selected items…"; progress.isHidden=false; progress.startAnimation(nil)
        do {
            let stage=try ShareInbox.makeStage(root,direct:true), id=UUID()
            let worker=StageWorker(providers:providers,root:root,stage:stage,id:id,intent:.init(host:a.host,target:target,expires:Date().addingTimeInterval(120)))
            worker.run { [weak self] result in DispatchQueue.main.async {
                guard let self=self else { return }
                switch result {
                case .success: self.requestID=id; self.started=Date(); self.status.stringValue="Waiting for Connect to queue…"
                case .failure(let error): self.busy=false; self.devices.isEnabled=true; self.cancel.isEnabled=true; self.progress.stopAnimation(nil); self.progress.isHidden=true; self.status.stringValue=error.localizedDescription; self.save.isEnabled=true
                }
            } }
        } catch { busy=false; devices.isEnabled=true; cancel.isEnabled=true; progress.isHidden=true; status.stringValue=error.localizedDescription; save.isEnabled=true }
    }
}

private final class StageWorker {
    let providers: [NSItemProvider], root: URL, stage: URL
    let id: UUID, intent: ShareInbox.Intent
    private let queue = DispatchQueue(label: "com.boski.dropshelf.share.stage")
    private var names: [String] = [], used: Int64 = 0, text: String?
    init(providers: [NSItemProvider], root: URL, stage: URL, id: UUID, intent: ShareInbox.Intent) { self.providers = providers; self.root = root; self.stage = stage; self.id = id; self.intent = intent }
    func run(_ done: @escaping (Result<Void,Error>) -> Void) { queue.async { self.next(0, done) } }
    private func fail(_ error: Error, _ done: (Result<Void,Error>) -> Void) { try? FileManager.default.removeItem(at: stage); done(.failure(error)) }
    private func next(_ index: Int, _ done: @escaping (Result<Void,Error>) -> Void) {
        if index == providers.count {
            do { try ShareInbox.publish(.init(schema: 1, id: id, files: names, text: text, direct: intent), stage: stage, root: root); done(.success(())) }
            catch { fail(error,done) }; return
        }
        let p = providers[index]
        let fileType = UTType.fileURL.identifier
        if p.hasItemConformingToTypeIdentifier(fileType) {
            p.loadItem(forTypeIdentifier: fileType, options: nil) { item, error in
                // Consume security-scoped URLs within the provider callback, before the grant expires.
                do {
                    if let error = error { throw error }
                    let url = (item as? URL) ?? (item as? Data).flatMap { URL(dataRepresentation: $0, relativeTo: nil) }
                    guard let url = url, url.isFileURL else { throw ShareInbox.Failure.invalid }
                    let scoped = url.startAccessingSecurityScopedResource(); defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    let result = try ShareInbox.copyFile(url, into: self.stage, names: self.names, used: self.used)
                    self.queue.async { self.names.append(result.0); self.used += result.1; self.next(index+1,done) }
                } catch { self.queue.async { self.fail(error,done) } }
            }
        } else if providers.count == 1 && p.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            p.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { item, error in
                self.queue.async {
                    if let error = error { self.fail(error,done); return }
                    guard let value = (item as? String) ?? (item as? Data).flatMap({ String(data:$0,encoding:.utf8) }), !value.isEmpty, value.utf8.count <= ShareInbox.maxText else { self.fail(ShareInbox.Failure.invalid,done); return }
                    self.text = value; self.next(index+1,done)
                }
            }
        } else { fail(ShareInbox.Failure.invalid,done) }
    }
}
