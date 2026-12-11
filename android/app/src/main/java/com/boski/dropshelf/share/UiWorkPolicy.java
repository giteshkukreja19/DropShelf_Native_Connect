package com.boski.dropshelf.share;
/** UI scheduling only. The service owns background idle connectivity. */
final class UiWorkPolicy {
    static boolean heartbeatNeeded(boolean destroyed, boolean visible, boolean working){return !destroyed&&(visible||working);}
    // Foreground-only offer check. The caller still gates on authenticated, unpaused and idle state.
    static long offerIntervalMillis(){return 1000L;}
    // Check the deadline with at most one second of scheduling slippage; do not send
    // a heartbeat every tick. Active transfers retain their original 3s cadence.
    static long heartbeatTickMillis(){return 1000L;}
    static boolean heartbeatDue(boolean working,long now,long deadline,long lastAttempt){
        return working ? lastAttempt<0 || now-lastAttempt>=3000L : now>=deadline;
    }
    // Only small, read-only control requests get the shorter per-I/O timeout.
    static int controlTimeout(String method,String path,int fallback){
        return "GET".equals(method) && ("/v1/ping".equals(path)||path.startsWith("/v1/ping?heartbeat=1")||"/v1/offers".equals(path)) ? 5000 : fallback;
    }
    static long uiDelay(boolean paired, boolean paused, boolean busy){return busy||paired&&!paused?1500L:3000L;}
}
