package com.boski.dropshelf.share;
/** Link estimates are hints, not measured transfer speed. VPN always ranks below on-link LAN. */
final class RouteRanking {
    static boolean prefer(long candidate,long best,String candidateId,String bestId){return bestId==null||candidate>best||(candidate==best&&candidateId.compareTo(bestId)<0);}
    static long score(boolean vpn,boolean ethernet,int up,int down,boolean recentlyFailed){
        long bandwidth=up>0&&down>0?Math.min(up,down):ethernet?100000:10000;
        return (vpn?0:1_000_000_000L)+Math.min(10_000_000L,bandwidth)-(recentlyFailed?2_000_000_000L:0);
    }
}
