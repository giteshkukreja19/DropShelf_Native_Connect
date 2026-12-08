package com.boski.dropshelf.share;
/** UI scheduling only. The service owns background idle connectivity. */
final class UiWorkPolicy {
    static boolean heartbeatNeeded(boolean destroyed, boolean visible, boolean working){return !destroyed&&(visible||working);}
    static long uiDelay(boolean paired, boolean paused, boolean busy){return busy||paired&&!paused?1500L:3000L;}
}
