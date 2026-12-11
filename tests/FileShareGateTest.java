package com.boski.dropshelf.share;
public class FileShareGateTest {
    public static void main(String[] args){
        for(int bits=0;bits<32;bits++){
            boolean paired=(bits&1)!=0,revoked=(bits&2)!=0,paused=(bits&4)!=0,busy=(bits&8)!=0,queued=(bits&16)!=0;
            FileShareGate gate=FileShareGate.evaluate(paired,revoked,paused,busy,queued);
            boolean allowed=paired&&!revoked&&!paused&&!busy;
            if(gate.actionable()!=allowed||(gate==FileShareGate.READY)!=(allowed&&!queued)||(gate==FileShareGate.RECOVER_QUEUE)!=(allowed&&queued))throw new AssertionError("gate "+bits);
            if((gate.detail.isEmpty())!=(gate==FileShareGate.READY))throw new AssertionError("reason "+bits);
        }
        System.out.println("File-share gate: all 32 states passed");
    }
}
