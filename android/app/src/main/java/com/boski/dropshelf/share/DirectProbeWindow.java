package com.boski.dropshelf.share;

/** Bounded foreground UDP probe schedule. Use monotonic milliseconds only. */
final class DirectProbeWindow {
    private static final long WINDOW=1300, SPACING=400;
    private final long started;
    private long next;
    private int count;
    DirectProbeWindow(long now){started=now;next=now;}
    boolean expired(long now){return now-started>=WINDOW;}
    boolean shouldSend(long now){return count<3&&!expired(now)&&now>=next;}
    void sent(long now){if(!shouldSend(now))throw new IllegalStateException("Probe not due");count++;next=now+SPACING;}
    int waitMillis(long now){long end=started+WINDOW;long wake=count<3?Math.min(end,next):end;return (int)Math.max(1,wake-now);}
}
