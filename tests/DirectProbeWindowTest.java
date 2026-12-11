package com.boski.dropshelf.share;
public final class DirectProbeWindowTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        DirectProbeWindow p=new DirectProbeWindow(100);
        check(p.shouldSend(100));p.sent(100);check(p.waitMillis(100)==400);check(!p.shouldSend(499));
        check(p.shouldSend(500));p.sent(500);check(p.shouldSend(900));p.sent(900);
        check(!p.shouldSend(1300));check(p.waitMillis(1300)==100);check(p.expired(1400));check(p.waitMillis(1400)==1);
        DirectProbeWindow delayed=new DirectProbeWindow(0);delayed.sent(0);
        check(delayed.shouldSend(1100));delayed.sent(1100);check(!delayed.shouldSend(1101));check(delayed.expired(1300));
        DirectProbeWindow expired=new DirectProbeWindow(0);check(!expired.shouldSend(1300));
        System.out.println("Bounded direct probe policy passed");
    }
}
