import Foundation
// Best-effort filtering of pairing credentials and OTP-like values. Not a general secret detector.
enum ClipboardPrivacy {
    static func sensitive(_ text: String) -> Bool {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = clean.lowercased()
        if lower.contains("dropshelf://pair") || lower.contains("#pair=") || clean.range(of: "^[0-9]{4,8}$", options: .regularExpression) != nil || clean.range(of: "^[A-Z2-7]{4}(-[A-Z2-7]{4}){2,5}$", options: .regularExpression) != nil { return true }
        let compact = clean.replacingOccurrences(of: #"[\s\p{Pd}]"#, with: "", options: .regularExpression).uppercased()
        return compact.range(of: "^([A-Z2-7]{12}|[A-Z2-7]{24})$", options: .regularExpression) != nil
    }
}
