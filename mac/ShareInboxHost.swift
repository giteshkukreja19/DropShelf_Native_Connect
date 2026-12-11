import AppKit
import Foundation

@MainActor extension Model {
    func reviewShareInbox() {
        do {
            let root = try ShareInbox.sharedRoot()
            let legacy = try? ShareInbox.read(ShareInbox.pending(root))
            let direct = try ShareInbox.directBatches(root)
            guard let batch = legacy ?? direct.first else { message = "No pending items from the Share menu"; return }
            if batch.direct != nil {
                guard !sending else { message = "Share request is being processed"; return }
                let receipt = try? ShareInbox.load(ShareInbox.Receipt.self, from: ShareInbox.receiptURL(root, batch.id))
                let alert = NSAlert(); alert.messageText = "Previous Share request"
                alert.informativeText = (receipt?.detail ?? "Queue result unknown. Check Activity and the phone before sending again.") + "\n\nDiscarding the request does not cancel an already queued transfer. Archived files are retained."
                alert.addButton(withTitle: "Keep"); alert.addButton(withTitle: "Discard request")
                if alert.runModal() == .alertSecondButtonReturn, !sending { try ShareInbox.discard(root, expected: batch.id); message = "Share request discarded" }
                return
            }
            let alert = NSAlert(); alert.messageText = "Review shared items"
            let summary = batch.text != nil ? "One text item" : batch.files.joined(separator: "\n")
            alert.informativeText = summary + "\n\nImport into Connect, then choose your trusted phone and send. Nothing is sent automatically."
            alert.addButton(withTitle: "Import"); alert.addButton(withTitle: "Cancel"); alert.addButton(withTitle: "Discard")
            NSApp.activate(ignoringOtherApps: true)
            let choice = alert.runModal()
            if choice == .alertThirdButtonReturn {
                let confirm = NSAlert(); confirm.messageText = "Discard these pending items?"; confirm.addButton(withTitle: "Discard"); confirm.addButton(withTitle: "Cancel")
                if confirm.runModal() == .alertFirstButtonReturn { try ShareInbox.discard(root, expected: batch.id); message = "Pending share discarded" }
                return
            }
            guard choice == .alertFirstButtonReturn else { return }
            guard !sending, files.isEmpty, outgoingText.isEmpty else { message = "Finish or clear the current share first. Your new items remain in the inbox."; return }
            let archive = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("DropShelfConnectNative/ShareImports-v1", isDirectory: true)
            // Mark busy while the local file copy runs; keep the inbox if the copy fails.
            sending = true
            Task { @MainActor in
                defer { sending = false }
                do {
                    let (imported, urls) = try await Task.detached(priority: .utility) { try ShareInbox.importBatch(root, to: archive, expected: batch.id) }.value
                    guard files.isEmpty, outgoingText.isEmpty else { message = "Current share changed; copied items retained in ShareImports-v1."; return }
                    try ShareInbox.discard(root, expected: batch.id)
                    if let text = imported.text { outgoingText = text; message = "Imported text. Choose a device and Send text." }
                    else { files = urls; message = "Imported \(urls.count) file(s). Choose a device and Send." }
                } catch { message = "Share import failed: \(error.localizedDescription)" }
            }
        } catch { message = "Share inbox: \(error.localizedDescription)" }
    }
}
