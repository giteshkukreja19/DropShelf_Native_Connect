package com.boski.dropshelf.share;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
/** A transport rejection is not permission to delete a durable pairing.
 * Only pinned authenticated responses are observed. Older requests cannot
 * override newer authentication evidence, and credentials are scoped by hash.
 */
final class PairingRecovery {
    private static final AtomicLong serial=new AtomicLong();
    private static final LinkedHashMap<String,Observation> states=new LinkedHashMap<>();
    private static final class Observation {
        final long sequence; final boolean rejected;
        Observation(long s,boolean r){sequence=s;rejected=r;}
    }
    static long begin(){return serial.incrementAndGet();}
    static synchronized void observe(String key,long sequence,int status){
        if(key==null||key.isEmpty()||(status!=200&&status!=401)||PairingGuard.revoked(key))return;
        Observation old=states.get(key);
        if(old!=null&&sequence<=old.sequence)return;
        states.remove(key);states.put(key,new Observation(sequence,status==401));
        while(states.size()>64)states.remove(states.keySet().iterator().next());
    }
    static synchronized boolean rejected(String key){Observation v=states.get(key);return v!=null&&v.rejected;}
}
