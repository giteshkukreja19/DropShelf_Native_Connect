package com.boski.dropshelf.share;
public class ClipboardEventGateTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){ClipboardEventGate g=new ClipboardEventGate();byte[] a={1,2},b={2,3};check(!g.duplicate(a,100));g.sent(a,100);check(g.duplicate(a,1599));check(!g.duplicate(a,1600));check(!g.duplicate(b,200));check(!g.duplicate(a,99));a[0]=9;check(g.duplicate(new byte[]{1,2},200));g.reset();check(!g.duplicate(new byte[]{1,2},200));System.out.println("Clipboard duplicate-window tests passed");}
}
