import Foundation
@main struct ClipboardHistoryTest {
 static func main() {
    var h=ClipboardHistory()
    precondition(!h.save("hello",scope:""));precondition(!h.save("123456",scope:"phone1"));precondition(!h.save(String(repeating:"A",count:16385),scope:"phone1"));precondition(!h.save("dropshelf://pair?secret=x",scope:"phone1"))
    precondition(h.save("hello",scope:"phone1"));precondition(h.save("hello",scope:"phone1"));precondition(h.entries.count==1)
    for i in 0..<40 { precondition(h.save("message \(i)",scope:"phone1")) };precondition(h.entries.count==20);precondition(h.entries.first=="message 39")
    h.select("phone2");precondition(h.entries.isEmpty);h.select("phone1");precondition(h.entries.isEmpty);precondition(h.save("again",scope:"phone1"));h.clear();precondition(h.entries.isEmpty)
    precondition(ClipboardHistory.link(" https://example.com/a?b=c ") != nil)
    for s in ["javascript:alert(1)","file:///tmp/a","http://example.com","https://user:pass@example.com","https://example.com/a b","https://example.com\\evil","https:///missing","https://example.com/#pair=secret","https://example.com\nnext"] { precondition(ClipboardHistory.link(s)==nil,s) }
    print("Clipboard history and HTTPS handoff tests passed")
 }
}
