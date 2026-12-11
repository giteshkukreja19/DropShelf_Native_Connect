package com.boski.dropshelf.share;
/** Pure timing policy; no credentials or clipboard data. */
final class ConnectionPolicy {
    static volatile boolean localPaused, macPaused, standby;
    static volatile int minutes;
    private static long lastOpen=-1;
    private static final ConnectionStability session = new ConnectionStability();
    private static boolean foreground;
    private static int failures;
    private static long lastNetworkKick=-1;
    private static long resumeProbeUntil=-1;
    private static long lastObservationStart=-1;
    private static boolean pauseReported;
    static synchronized void configure(int value, boolean paused, long now) {
        if(value!=minutes){minutes=value;lastOpen=now;standby=false;}
        localPaused=paused;if(paused)resumeProbeUntil=-1;if(lastOpen<0)lastOpen=now;
    }
    static synchronized void setForeground(boolean visible,long now){boolean entered=visible&&!foreground;foreground=visible;if(entered){lastOpen=now;standby=false;failures=0;}update(now);}
    static synchronized void wakeStandby(long now){lastOpen=now;standby=false;failures=0;}
    static synchronized void reset(long now){session.reset(now);localPaused=false;macPaused=false;standby=false;lastOpen=now;failures=0;lastNetworkKick=-1;resumeProbeUntil=-1;lastObservationStart=now;pauseReported=false;}
    static synchronized void observe(boolean paused, boolean windowOpen, long now) {
        if(macPaused!=paused)pauseReported=false;macPaused=paused;resumeProbeUntil=-1;failures=0;if(windowOpen||foreground||lastOpen<0)lastOpen=now;update(now);
    }
    static synchronized boolean observeFresh(boolean paused,boolean windowOpen,long started,long now){
        if(started<lastObservationStart)return false;lastObservationStart=started;observe(paused,windowOpen,now);return true;
    }
    static synchronized void bindPeer(String key, boolean savedRemotePause, long now) {
        if(session.bind(key,now)) { macPaused=savedRemotePause; pauseReported=false; resumeProbeUntil=-1; lastObservationStart=now; failures=0; lastNetworkKick=-1; }
    }
    static synchronized boolean observeForPeer(String key, boolean paused, boolean windowOpen, long started, long now) {
        if(!session.accepts(key,started,now))return false;
        return observeFresh(paused,windowOpen,started,now);
    }
    static synchronized boolean ownsPeer(String key){return session.owns(key);}
    static synchronized boolean pauseReported(){return pauseReported;}
    static synchronized void notePauseReported(){pauseReported=macPaused;}
    static synchronized void update(long now){if(lastOpen<0)lastOpen=now;standby=!foreground&&minutes>0&&now-lastOpen>=minutes*60000L;}
    static synchronized long failure(long now){update(now);failures=Math.min(6,failures+1);return standby||localPaused||macPaused?60000L:Math.min(60000L,3000L << (failures-1));}
    // Sleep until the actual deadline, not every three seconds during standby.
    // A lifecycle or network callback can kick the scheduler earlier.
    static long nextDelay(long now,long poll,long retry,boolean eligible){
        if(!eligible)return 30000L;
        return Math.max(250L,Math.max(poll,retry)-now);
    }
    // Slow I/O can consume the entire normal interval. Avoid immediate repeated
    // background network work, but preserve normal deadlines and failure backoff.
    static long backgroundDelay(long now,long poll,long retry,boolean eligible){
        return Math.max(1000L,nextDelay(now,poll,retry,eligible));
    }
    // Keep the 15s engine presence lease comfortably above normal idle heartbeats.
    // Auto-receive and clipboard sessions stay responsive even after empty polls.
    // Without either opt-in, retain the slower idle cadence.
    static long backgroundInterval(boolean clipboard, boolean receive, int emptyPolls){
        if(paused())return 30000L;
        return !clipboard&&!receive?5000L:3000L;
    }
    static boolean canWakeForNetworkChange(boolean idle, long now, long retryDeadline){
        return idle && !paused() && now>=retryDeadline;
    }
    static synchronized boolean allowNetworkKick(long now){
        if(lastNetworkKick>=0&&now-lastNetworkKick<2000L)return false;
        lastNetworkKick=now;return true;
    }
    static synchronized void requestResumeProbe(long now){if(!localPaused && macPaused)resumeProbeUntil=now+35000L;}
    static synchronized boolean mayOpenBluetooth(long now){return !localPaused && (!macPaused || now<resumeProbeUntil);}
    static synchronized void restoreMacPause(boolean paused){macPaused=paused;resumeProbeUntil=-1;pauseReported=false;}
    static boolean mayUseRequest(String path){return !paused() || path.startsWith("/v1/ping?") || path.equals("/v1/unpair");}
    static boolean paused(){return localPaused||macPaused||standby;}
    static long interval(){return paused()?30000L:3000L;}
    static String heartbeat(){return "/v1/ping?heartbeat=1&phonePaused="+((localPaused||macPaused)?"1":"0");}
    static String label(){return localPaused?"Paused on phone":macPaused?"Paused on Mac":standby?"Battery standby · waiting for Mac":"Connected";}
}
