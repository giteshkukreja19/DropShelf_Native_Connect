package com.boski.dropshelf.share;
import java.util.Arrays;
/** Short duplicate window, no clipboard text retained. A deliberate later copy is sent again. */
final class ClipboardEventGate {
    private byte[] digest;
    private long sentAt;
    boolean duplicate(byte[] value,long now){return digest!=null&&now>=sentAt&&now-sentAt<1500&&Arrays.equals(digest,value);}
    void sent(byte[] value,long now){digest=value.clone();sentAt=now;}
    void reset(){digest=null;sentAt=0;}
}
