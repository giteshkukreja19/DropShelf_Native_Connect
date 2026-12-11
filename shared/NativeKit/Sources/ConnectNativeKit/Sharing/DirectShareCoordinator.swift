import Foundation

/// One request state machine for every host. Hosts supply only verified snapshots,
/// a private archive location and authenticated queue operations. No automatic replay.
@MainActor final class DirectShareCoordinator {
    struct Offer { let batch: String; let id: String; let done: Bool }
    struct QueueReceipt { let batch: String; let count: Int }
    private var receipts: [UUID: ShareInbox.Receipt] = [:]
    private var recoveryEpoch: UUID?
    private(set) var busy = false

    func withdraw(root:URL, epoch:UUID) {
        guard let prior=try? ShareInbox.load(ShareInbox.Availability.self,from:ShareInbox.availabilityURL(root)),prior.host==epoch else { return }
        try? ShareInbox.write(ShareInbox.Availability(host:epoch,at:Date(),targets:[]),to:ShareInbox.availabilityURL(root))
    }

    @discardableResult
    func tick(root: URL, archive: URL, epoch: UUID, targets: [ShareInbox.Target],
              offers: [Offer], cancelled: Set<String>, hostBusy: Bool,
              currentEpoch: @escaping @MainActor () -> UUID,
              currentTargets: @escaping @MainActor () -> [ShareInbox.Target],
              setBusy: @escaping @MainActor (Bool) -> Void,
              queueText: @escaping @MainActor (String, String) async throws -> Void,
              queueFiles: @escaping @MainActor ([URL], String) async throws -> QueueReceipt,
              report: @escaping @MainActor (String) -> Void,
              refresh: @escaping @MainActor () async -> Void) -> Task<Void, Never>? {
        do {
            try ShareInbox.directory(root)
            try ShareInbox.write(ShareInbox.Availability(host: epoch, at: Date(), targets: (hostBusy || busy) ? [] : targets), to: ShareInbox.availabilityURL(root))
            if recoveryEpoch != epoch {
                receipts = try ShareInbox.queuedReceipts(root)
                recoveryEpoch = epoch
            }
            for (id, prior) in Array(receipts) {
                guard let batch = prior.engineBatch else { continue }
                let items = offers.filter { $0.batch == batch }.map { ShareInbox.DeliveryItem(id: $0.id, done: $0.done) }
                let next = ShareInbox.reconcile(prior, items: items, cancelled: cancelled.contains(batch))
                if next.state != prior.state || next.delivered != prior.delivered { try ShareInbox.write(next, to: ShareInbox.receiptURL(root, id)) }
                if next.state == "delivered" || next.state == "cancelled" { receipts.removeValue(forKey: id) } else { receipts[id] = next }
            }
            guard !hostBusy, !busy else { return nil }
            let batches = try ShareInbox.directBatches(root)
            for old in batches where ShareInbox.claimed(root, expected: old.id) {
                guard let receipt = try? ShareInbox.recoverClaim(root, batch: old) else { continue }
                if receipt.state == "queued" { receipts[old.id] = receipt }
                if ["queued", "delivered", "textQueued", "rejected", "cancelled"].contains(receipt.state) { try? ShareInbox.discard(root, expected: old.id) }
            }
            guard let batch = try ShareInbox.directBatches(root).first(where: { !ShareInbox.claimed(root, expected: $0.id) }), let intent = batch.direct else { return nil }
            let receiptURL = ShareInbox.receiptURL(root, batch.id)
            guard ShareInbox.authorized(intent, host: epoch, targets: targets) else {
                try ShareInbox.claim(root, expected: batch.id)
                try ShareInbox.write(ShareInbox.Receipt(id: batch.id, state: "rejected", detail: "Connection changed or expired. Nothing queued."), to: receiptURL)
                try ShareInbox.discard(root, expected: batch.id)
                return nil
            }
            try ShareInbox.claim(root, expected: batch.id)
            busy = true; setBusy(true)
            return Task { @MainActor in
                defer { self.busy = false; setBusy(false) }
                var submitted = false
                do {
                    try ShareInbox.write(ShareInbox.Receipt(id: batch.id, state: "preparing", detail: "Preparing files…"), to: receiptURL)
                    let (imported, urls) = try await Task.detached(priority: .utility) { try ShareInbox.importBatch(root, to: archive, expected: batch.id) }.value
                    guard !Task.isCancelled, epoch == currentEpoch(), ShareInbox.authorized(intent, host: epoch, targets: currentTargets()) else {
                        try ShareInbox.write(ShareInbox.Receipt(id: batch.id, state: "rejected", detail: "Connection changed. Nothing queued."), to: receiptURL)
                        try ShareInbox.discard(root, expected: batch.id); return
                    }
                    submitted = true
                    let receipt: ShareInbox.Receipt
                    if let text = imported.text {
                        try await queueText(text, intent.target)
                        receipt = .init(id: batch.id, state: "textQueued", detail: "Text queued. Check Activity for delivery.")
                    } else {
                        let result = try await queueFiles(urls, intent.target)
                        guard result.count == urls.count, !result.batch.isEmpty else { throw ShareInbox.Failure.invalid }
                        receipt = .init(id: batch.id, state: "queued", detail: "Queued \(result.count) file(s) · waiting for phone", engineBatch: result.batch, count: result.count, delivered: 0)
                    }
                    // Record the durable receipt before discarding the inbox. If discard fails,
                    // recovery finds the existing receipt, not a second queue submission.
                    try ShareInbox.write(receipt, to: receiptURL)
                    if receipt.state == "queued", self.recoveryEpoch == epoch { self.receipts[batch.id] = receipt }
                    try? ShareInbox.discard(root, expected: batch.id)
                    report(receipt.detail)
                    await refresh()
                } catch {
                    let detail = submitted ? "Queue result uncertain. Check Activity before retrying." : "Preparation failed. Nothing queued."
                    try? ShareInbox.write(ShareInbox.Receipt(id: batch.id, state: submitted ? "uncertain" : "rejected", detail: detail), to: receiptURL)
                    if !submitted { try? ShareInbox.discard(root, expected: batch.id) }
                    report(detail)
                }
            }
        } catch { return nil } // Never send if durable request state cannot be recorded.
    }
}
