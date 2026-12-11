package com.boski.dropshelf.share;
/** Transport admission state. No radio or network operations; monotonic clock supplied by caller. */
final class BluetoothRouteLifecycle {
    private long generation, retryAt; private int failures; private boolean pending, ready;
    synchronized long begin(long now, boolean trusted, boolean enabled, boolean activeTransfer, boolean lanReady) {
        if(!trusted||!enabled||activeTransfer||lanReady||pending||ready||now<retryAt)return 0;
        pending=true;return ++generation;
    }
    synchronized boolean authenticated(long id) { if(!pending||id!=generation)return false;pending=false;ready=true;failures=0;retryAt=0;return true; }
    synchronized void failed(long id,long now) { if(id!=generation||(!pending&&!ready))return;pending=false;ready=false;failures=Math.min(6,failures+1);retryAt=now+Math.min(60000L,1000L<<failures);generation++; }
    synchronized void invalidate(){generation++;pending=false;ready=false;retryAt=0;failures=0;}
    synchronized boolean usable(){return ready;}
}
