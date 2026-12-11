import Foundation

/// Shared queue validation and acknowledgement semantics. A thrown error never authorizes a retry.
enum QueueSubmission {
    enum Failure: LocalizedError {
        case input, uncertain
        var errorDescription:String? { switch self { case .input:return "Choose eligible regular files or 1–256 KiB of text.";case .uncertain:return "Queue not confirmed. Check outgoing history before retrying." } }
    }
    static func fileBody(_ urls:[URL],device:String) throws -> [String:Any] {
        guard !device.isEmpty,(1...100).contains(urls.count),urls.allSatisfy({ u in
            u.isFileURL && ((try? u.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey])).map { $0.isRegularFile == true && $0.isSymbolicLink != true } ?? false)
        }) else { throw Failure.input }
        return ["device":device,"paths":urls.map(\.path)]
    }
    static func textBody(_ text:String,device:String) throws -> [String:Any] {
        guard !device.isEmpty,(1...262144).contains(text.utf8.count) else { throw Failure.input }
        return ["device":device,"text":text]
    }
    static func confirmFiles(_ receipt:QueueResult,count:Int) throws -> QueueResult {
        guard receipt.queued==count,!receipt.batch.isEmpty else { throw Failure.uncertain };return receipt
    }
    static func confirmText(_ receipt:[String:Int]) throws {
        guard receipt["queued"]==1 else { throw Failure.uncertain }
    }
}
