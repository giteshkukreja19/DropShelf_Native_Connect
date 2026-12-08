package com.boski.dropshelf.share;
/** Pure timing policy; no credentials or clipboard data. */
final class ConnectionPolicy {
    static volatile boolean localPaused, macPaused, standby;
    static volatile int minutes;
    private static long lastOpen=-1;
    private static int failures;
    private static long lastNetworkKick=-1;
    static synchronized void configure(int value, boolean paused, long now) {
        if(value!=minutes){minutes=value;lastOpen=now;standby=false;}
        localPaused=paused;if(lastOpen<0)lastOpen=now;
    }
    static synchronized void reset(long now){localPaused=false;macPaused=false;standby=false;lastOpen=now;failures=0;lastNetworkKick=-1;}
    static synchronized void observe(boolean paused, boolean windowOpen, long now) {
        macPaused=paused;failures=0;if(windowOpen||lastOpen<0)lastOpen=now;update(now);
    }
    static synchronized void update(long now){if(lastOpen<0)lastOpen=now;standby=minutes>0&&now-lastOpen>=minutes*60000L;}
    static synchronized long failure(long now){update(now);failures=Math.min(6,failures+1);return standby||localPaused||macPaused?60000L:Math.min(60000L,3000L << (failures-1));}
    // Sleep until the actual deadline, not every three seconds during standby.
    // A lifecycle or network callback can kick the scheduler earlier.
    static long nextDelay(long now,long poll,long retry,boolean eligible){
        if(!eligible)return 30000L;
        return Math.max(250L,Math.max(poll,retry)-now);
    }
    // Keep the 15s engine presence lease comfortably above normal idle heartbeats.
    // Clipboard-enabled sessions remain responsive; busy transfers retain their existing path.
    static long backgroundInterval(boolean clipboard, boolean receive, int emptyPolls){
        if(paused())return 30000L;
        return !clipboard&&(!receive||emptyPolls>=3)?5000L:3000L;
    }
    static synchronized boolean allowNetworkKick(long now){
        if(lastNetworkKick>=0&&now-lastNetworkKick<2000L)return false;
        lastNetworkKick=now;return true;
    }
    static boolean paused(){return localPaused||macPaused||standby;}
    static long interval(){return paused()?30000L:3000L;}
    static String heartbeat(){return "/v1/ping?heartbeat=1&phonePaused="+((localPaused||standby)?"1":"0");}
    static String label(){return localPaused?"Paused on phone":macPaused?"Paused on Mac":standby?"Battery standby · waiting for Mac":"Connected";}
}
