package com.boski.dropshelf.share;
/** Per-session timings. Monotonic clock only; no credentials stored. */
final class DirectHandoffGate {
    static final long APPROVAL_WINDOW_MS=45000L;
    static final long BUSY_WAIT_MS=15000L;
    static final long BUSY_POLL_MS=500L;
    static boolean mayWait(long start,long now){return now>=start && now-start<BUSY_WAIT_MS;}
    static boolean cooling(long until,long now){return now<until;}
    static long cooldown(long now){return now+APPROVAL_WINDOW_MS;}
    static long secondsRemaining(long until,long now){return until<=now?0:1+(until-now-1)/1000;}
    static long recoveryInterval(boolean direct){return direct?4000L:15000L;}
    // A remembered mode is not a live Android hotspot reservation.
    static boolean restoreDirect(boolean sessionRequested){return sessionRequested;}
}
