package com.boski.dropshelf.share;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Process-scoped route circuit breaker, shared by foreground and background.
 * Keys contain the existing pairing fingerprint, endpoint and local network ID;
 * never a raw credential. All deadlines use the caller's monotonic clock.
 * A candidate is not authenticated merely because its circuit is open/closed.
 */
final class AceRouteHealth {
    private static final int MAX_ROUTES=32;
    static final AceRouteHealth SHARED=new AceRouteHealth();
    private static final class Health { int failures; long retryAt; }
    private final LinkedHashMap<String,Health> routes=new LinkedHashMap<>(16,0.75f,true);
    private static String key(String peer,String endpoint,String network){return peer+"|"+endpoint+"|"+network;}
    synchronized boolean cooling(String peer,String endpoint,String network,long now){
        Health v=routes.get(key(peer,endpoint,network));return v!=null&&now<v.retryAt;
    }
    synchronized boolean failed(String peer,String endpoint,String network,long now,IOException error){
        // Never interpret a certificate, TLS or protocol failure as a routing failure.
        if(!TransferRoutePolicy.networkFailure(error))return false;
        String k=key(peer,endpoint,network);Health v=routes.get(k);
        if(v==null){v=new Health();routes.put(k,v);}
        v.failures=Math.min(5,v.failures+1);
        v.retryAt=now+Math.min(30000L,2000L << (v.failures-1));
        while(routes.size()>MAX_ROUTES){Iterator<String> i=routes.keySet().iterator();i.next();i.remove();}
        return true;
    }
    synchronized void verified(String peer,String endpoint,String network){routes.remove(key(peer,endpoint,network));}
    synchronized void refresh(String peer){routes.keySet().removeIf(k->k.startsWith(peer+"|"));}
    synchronized int size(){return routes.size();}
    static boolean useBluetooth(boolean eligible,boolean hasLan,boolean cooling){return eligible&&(!hasLan||cooling);}
    static long score(boolean ethernet,int up,int down,boolean cooling){return RouteRanking.score(false,ethernet,up,down,cooling);}
}
