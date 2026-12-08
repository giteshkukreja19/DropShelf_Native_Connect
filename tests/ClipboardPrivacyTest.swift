import Foundation
@main struct ClipboardPrivacyTest {
    static func main() {
        for value in ["123456", "ABCD-EFGH-IJKL", "abcdefghijkl", "ABCD EFGH IJKL", "prefix dropshelf://pair?host=x", "ABCD-EFGH-IJKL-MNOP", "ABCD—EFGH—IJKL"] { precondition(ClipboardPrivacy.sensitive(value), value) }
        for value in ["Meeting at 10:30 tomorrow.", "https://example.com", "hello"] { precondition(!ClipboardPrivacy.sensitive(value), value) }
        print("Mac clipboard privacy filter passed")
    }
}
