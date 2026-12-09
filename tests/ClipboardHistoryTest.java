package com.boski.dropshelf.share;
public class ClipboardHistoryTest {
    static void check(boolean v){if(!v)throw new AssertionError();}
    public static void main(String[] args){
        ClipboardHistory h=new ClipboardHistory();
        check(!h.save("","hello"));check(!h.save("mac1","123456"));check(!h.save("mac1","A".repeat(16385)));
        check(!h.save("mac1","dropshelf://pair?secret=x"));check(h.save("mac1","hello"));check(h.save("mac1","hello"));check(h.entries("mac1").size()==1);
        for(int i=0;i<40;i++)check(h.save("mac1","message "+i));check(h.entries("mac1").size()==20);check(h.entries("mac1").get(0).equals("message 39"));
        check(h.entries("mac2").isEmpty());check(h.entries("mac1").isEmpty());check(h.save("mac1","again"));h.clear();check(h.entries("mac1").isEmpty());
        check(ClipboardHistory.link(" https://example.com/a?b=c ")!=null);
        for(String s:new String[]{"javascript:alert(1)","file:///tmp/a","http://example.com","https://user:pass@example.com","https://example.com/a b","https://example.com\\evil","https:///missing","https://example.com/#pair=secret","https://example.com\nnext"})check(ClipboardHistory.link(s)==null);
        System.out.println("Clipboard history and HTTPS handoff tests passed");
    }
}
