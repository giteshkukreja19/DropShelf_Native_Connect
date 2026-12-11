package com.boski.dropshelf.share;

import java.util.HashSet;
import java.util.Set;

/** A bounded interface-readiness gate, not a claim that another device can see the AP. */
final class DirectReadiness {
    enum Result { WAIT, READY, TIMEOUT }
    private static final long MIN_AGE=2500, STABLE_FOR=1000, LIMIT=12000;
    private final long started;
    private long unchangedSince;
    private Set<String> previous=new HashSet<>();
    DirectReadiness(long started){this.started=started;this.unchangedSince=started;}
    Result observe(long now, Set<String> addresses){
        if(now-started>=LIMIT)return Result.TIMEOUT;
        if(!previous.equals(addresses)){previous=new HashSet<>(addresses);unchangedSince=now;}
        if(!previous.isEmpty()&&now-started>=MIN_AGE&&now-unchangedSince>=STABLE_FOR)return Result.READY;
        return Result.WAIT;
    }
}
