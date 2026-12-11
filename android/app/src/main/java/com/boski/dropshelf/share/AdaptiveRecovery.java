package com.boski.dropshelf.share;
import java.io.IOException;
final class AdaptiveRecovery {
    static boolean heartbeatFallback(boolean lan, boolean eligible, boolean current, boolean idle, boolean paused, IOException error) {
        return lan && eligible && current && idle && !paused && TransferRoutePolicy.networkFailure(error);
    }
    static long retryDelay(long normal, boolean eligible, boolean paused, boolean transientFailure) {
        return eligible && !paused && transientFailure ? Math.min(normal, 4000L) : normal;
    }
    static boolean releaseWarmRoute(long first, long now) {return first >= 0 && now >= first && now-first >= 8000L;}
    static boolean adoptNewerPresence(long local, long background) {return background>0 && background>local;}
}
