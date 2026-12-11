package com.boski.dropshelf.share;

import android.content.Context;
import android.net.*;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Process-owned private network. All mutations run on the main looper. No Activity references. */
final class DirectSession {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService handoff=Executors.newSingleThreadExecutor();
    private static final ExecutorService readinessWorker=Executors.newSingleThreadExecutor();
    private static volatile State state=new State("",false,"","","",false,"",null,Collections.emptySet());
    private static WifiManager.LocalOnlyHotspotReservation reservation;
    private static WifiP2pManager manager;
    private static WifiP2pManager.Channel channel;
    private static boolean owned;
    private static Context appContext;
    private static volatile long generation;
    private static volatile String handoffStatus="";
    private static long offerBusy=-1; // main looper owned
    private static volatile State verifiedSession;
    private static volatile String sessionPeer="";
    // Main-looper owned. Never resend a possibly accepted invitation during its approval window.
    private static volatile long invitationRetryAt;
    private static long deferredGeneration=-1;
    private static void resetHandoff(){verifiedSession=null;invitationRetryAt=0;deferredGeneration=-1;}
    static boolean currentVerified(){State s=state;return s.ready()&&verifiedSession==s;}
    static void noteVerified(State session){if(session==state&&session.ready()){verifiedSession=session;session.recovery.success(SystemClock.elapsedRealtime());}}
    static void noteSecurityFailure(State session){if(session==state)session.recovery.securityFailure();}
    // Called by foreground and service failure paths. Main looper serializes offer ownership.
    static void recoverInvitation(MainActivity.Peer peer, State expected){
        main.post(()->{
            long now=SystemClock.elapsedRealtime();long g=generation;
            if(state!=expected||!expected.ready()||peer==null||!sessionPeer.equals(peer.guardKey)||MainActivity.revoked(peer))return;
            boolean idle=!ConnectionService.uiBusy&&!ConnectionService.receiving&&!ConnectionService.returning&&!ConnectionService.clipboardInProgress();
            boolean eligible=peer.permanent&&!ConnectionPolicy.paused()&&appContext!=null&&BluetoothOfflineRoute.eligible(appContext,peer);
            if(!expected.recovery.claim(now,idle,eligible,offerBusy==g||deferredGeneration==g||DirectHandoffGate.cooling(invitationRetryAt,now)))return;
            verifiedSession=null;invitationRetryAt=0;BluetoothOfflineRoute.retryDiscovery();
            scheduleOffer(g,expected,peer,null,"Local Wi-Fi");
        });
    }
    static final class RouteProof {
        final State session;final DirectRouteGuard.Candidate endpoint;final String host;
        RouteProof(State s,DirectRouteGuard.Candidate e,String h){session=s;endpoint=e;host=h;}
        String key(){return session.routeEpoch+":"+endpoint.iface+":"+endpoint.address.getHostAddress()+"/"+endpoint.prefix;}
        void verify(Context c)throws java.io.IOException{
            RouteProof fresh=routeProof(c,host);if(fresh.session!=session||!DirectRouteGuard.same(endpoint,fresh.endpoint))throw new java.io.InterruptedIOException("Direct interface changed; reconcile transfer state");
        }
    }
    static RouteProof routeProof(Context c,String host)throws java.io.IOException{
        State s=state;if(!s.ready()||!ClientSafety.ipv4(host))throw new java.io.IOException("Direct Wi-Fi unavailable");
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);if(cm==null)throw new java.io.IOException("Direct network unavailable");
        for(Network n:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(n);if(caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))throw new java.io.IOException("VPN active");}
        ArrayList<DirectRouteGuard.Candidate> candidates=new ArrayList<>();
        for(InterfaceAddress a:addresses(c,s)){
            NetworkInterface iface=NetworkInterface.getByInetAddress(a.getAddress());
            if(iface!=null&&iface.isUp())candidates.add(new DirectRouteGuard.Candidate(a.getAddress(),a.getNetworkPrefixLength(),iface.getName()));
        }
        DirectRouteGuard.Candidate result=DirectRouteGuard.select(candidates,InetAddress.getByName(host));
        if(s!=state)throw new java.io.InterruptedIOException("Direct session changed");return new RouteProof(s,result,host);
    }
    static String handoffStatus(){
        State s=state;
        if(verifiedSession==s&&s.ready())return "Private Wi-Fi authenticated previously · checking the current route…";
        long remaining=DirectHandoffGate.secondsRemaining(invitationRetryAt,SystemClock.elapsedRealtime());
        String detail=handoffStatus;
        if(remaining>0)return detail+" · Retry available in "+remaining+"s";
        if(invitationRetryAt>0&&s.ready())return "Waiting for Mac connection · Retry invitation or open Wi-Fi details.";
        return detail;
    }
    static final class State {
        final String routeEpoch=UUID.randomUUID().toString();
        final DirectRecoveryPolicy recovery=new DirectRecoveryPolicy();
        final String mode,ssid,password,security,error,iface; final boolean starting,hidden; final Set<String> before;
        State(String m,boolean s,String n,String p,String sec,boolean h,String e,String i,Set<String> b){mode=m;starting=s;ssid=n;password=p;security=sec;hidden=h;error=e;iface=i;before=b;}
        boolean ready(){return !ssid.isEmpty()&&!password.isEmpty();}
        boolean requested(){return !mode.isEmpty();}
    }
    static State get(){return state;}
    private static void set(State next){state=next;ConnectionService.kick();}
    private static Set<String> addressesBefore(){Set<String> a=new HashSet<>();try{Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();if(all!=null)for(NetworkInterface i:Collections.list(all))for(InterfaceAddress x:i.getInterfaceAddresses())if(x.getAddress() instanceof Inet4Address)a.add(i.getName()+"/"+x.getAddress().getHostAddress());}catch(SocketException ignored){}return Collections.unmodifiableSet(a);}
    static List<InterfaceAddress> addresses(Context c)throws java.io.IOException{
        return addresses(c,state);
    }
    private static List<InterfaceAddress> addresses(Context c,State s)throws java.io.IOException{
        List<InterfaceAddress> out=new ArrayList<>();if(!s.ready())return out;
        if(s.iface!=null){NetworkInterface n=NetworkInterface.getByName(s.iface);if(n!=null&&n.isUp())for(InterfaceAddress a:n.getInterfaceAddresses())if(a.getAddress() instanceof Inet4Address&&a.getAddress().isSiteLocalAddress())out.add(a);return out;}
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);Set<String> excluded=new HashSet<>();
        for(Network n:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(n);LinkProperties p=cm.getLinkProperties(n);if(caps!=null&&p!=null&&(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)||(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&p.getRoutes().stream().anyMatch(RouteInfo::isDefaultRoute))))excluded.add(p.getInterfaceName());}
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();if(all!=null)for(NetworkInterface n:Collections.list(all)){if(!n.isUp()||n.isLoopback()||n.isPointToPoint()||excluded.contains(n.getName())||!n.getName().toLowerCase(Locale.ROOT).matches("(wlan|swlan|ap|softap|wifi|p2p|br|bridge).*"))continue;for(InterfaceAddress a:n.getInterfaceAddresses()){InetAddress ip=a.getAddress();if(ip instanceof Inet4Address&&ip.isSiteLocalAddress()&&a.getNetworkPrefixLength()>=16&&a.getNetworkPrefixLength()<=30&&!s.before.contains(n.getName()+"/"+ip.getHostAddress()))out.add(a);}}return out;
    }
    private static void release(){WifiManager.LocalOnlyHotspotReservation r=reservation;reservation=null;if(r!=null)try{r.close();}catch(RuntimeException ignored){} WifiP2pManager m=manager;WifiP2pManager.Channel ch=channel;boolean remove=owned;manager=null;channel=null;owned=false;if(ch!=null){if(remove&&m!=null)removeGroup(m,ch);else close(ch);}}
    private static void close(WifiP2pManager.Channel ch){if(Build.VERSION.SDK_INT>=27)try{ch.close();}catch(RuntimeException ignored){}}
    private static void removeGroup(WifiP2pManager m,WifiP2pManager.Channel ch){try{m.removeGroup(ch,new WifiP2pManager.ActionListener(){public void onSuccess(){close(ch);}public void onFailure(int reason){close(ch);}});}catch(RuntimeException e){close(ch);}}
    static void stop(){if(Looper.myLooper()!=Looper.getMainLooper()){main.post(DirectSession::stop);return;}generation++;resetHandoff();handoffStatus="";release();set(new State("",false,"","","",false,"",null,Collections.emptySet()));ConnectionService.setDirectSource(null);}
    private static void failed(long g,String error){if(g!=generation)return;State s=state;generation++;resetHandoff();handoffStatus="";release();set(new State(s.mode,false,"","","",false,error,null,s.before));ConnectionService.setDirectSource(null);android.util.Log.w("DropShelfConnect",error);}
    private static void ready(long g,String ssid,String password,String sec,boolean hidden,String iface,MainActivity.Peer peer,Network original,String route){if(g!=generation)return;if(ssid==null||ssid.isEmpty()||password==null||password.length()<8){failed(g,"Android did not provide protected network details. Stop and retry.");return;}State s=state;State next=new State(s.mode,false,ssid,password,sec,hidden,"",iface,s.before);
        if("hotspot".equals(s.mode)){
            android.util.Log.i("DropShelfConnect","Private hotspot reservation received; checking local interface");
            checkReadiness(g,next,peer,original,route,new DirectReadiness(SystemClock.elapsedRealtime()));
        }else publishReady(g,next,peer,original,route);
    }
    private static void checkReadiness(long g,State next,MainActivity.Peer peer,Network original,String route,DirectReadiness gate){
        if(g!=generation||!state.starting||reservation==null)return;
        Context c=appContext;
        readinessWorker.execute(()->{
            Set<String> snapshot=new TreeSet<>();
            try{for(InterfaceAddress a:addresses(c,next))snapshot.add(a.getAddress().getHostAddress()+"/"+a.getNetworkPrefixLength());}catch(Exception ignored){}
            main.post(()->{
                if(g!=generation||!state.starting||reservation==null)return;
                DirectReadiness.Result result=gate.observe(SystemClock.elapsedRealtime(),snapshot);
                if(result==DirectReadiness.Result.READY){
                    android.util.Log.i("DropShelfConnect","Private hotspot interface stable; join from Mac");
                    publishReady(g,next,peer,original,route);
                }else if(result==DirectReadiness.Result.TIMEOUT){
                    failed(g,"Private Wi-Fi did not obtain a stable local address. Stop direct connection and retry, or use existing Wi-Fi.");
                }else main.postDelayed(()->checkReadiness(g,next,peer,original,route,gate),500);
            });
        });
    }
    private static void publishReady(long g,State next,MainActivity.Peer peer,Network original,String route){
        if(g!=generation||!state.starting)return;
        sessionPeer=peer==null?"":peer.guardKey;next.recovery.reset(SystemClock.elapsedRealtime());set(next); scheduleOffer(g,next,peer,original,route);
    }
    // Called only for an explicit Direct Wi-Fi request or its manual retry.
    static void retryOffer(MainActivity.Peer peer){
        State s=state;
        if(!s.ready()||peer==null||!sessionPeer.equals(peer.guardKey)||offerBusy==generation||deferredGeneration==generation)return;
        if(DirectHandoffGate.cooling(invitationRetryAt,SystemClock.elapsedRealtime())){
            return;
        }
        verifiedSession=null;invitationRetryAt=0;
        if("hotspot".equals(s.mode))BluetoothOfflineRoute.retryDiscovery();
        scheduleOffer(generation,s,peer,null,"Local Wi-Fi");
    }
    private static boolean sessionEligible(long g,State next,MainActivity.Peer peer){
        return g==generation&&state==next&&verifiedSession!=next&&next.ready()&&peer!=null&&peer.permanent&&!MainActivity.revoked(peer)&&!ConnectionPolicy.paused();
    }
    private static void scheduleOffer(long g,State next,MainActivity.Peer peer,Network original,String route){
        if(!sessionEligible(g,next,peer)||offerBusy==g||deferredGeneration==g)return;
        deferredGeneration=g;
        waitForIdle(g,next,peer,original,route,SystemClock.elapsedRealtime());
    }
    private static void waitForIdle(long g,State next,MainActivity.Peer peer,Network original,String route,long started){
        if(deferredGeneration!=g)return;
        if(!sessionEligible(g,next,peer)){deferredGeneration=-1;return;}
        if(canOffer(g,next,peer)){deferredGeneration=-1;offer(g,next,peer,original,route);return;}
        if(!DirectHandoffGate.mayWait(started,SystemClock.elapsedRealtime())){
            deferredGeneration=-1;handoffStatus="Connection busy · Retry Direct Wi-Fi when the current transfer finishes.";ConnectionService.kick();return;
        }
        handoffStatus="Waiting for current connection activity to finish…";
        main.postDelayed(()->waitForIdle(g,next,peer,original,route,started),DirectHandoffGate.BUSY_POLL_MS);
    }
    private static boolean canOffer(long g,State next,MainActivity.Peer peer){
        return g==generation&&state==next&&verifiedSession!=next&&next.ready()&&peer!=null&&peer.permanent&&!MainActivity.revoked(peer)&&!ConnectionPolicy.paused()&&!ConnectionService.uiBusy&&!ConnectionService.receiving&&!ConnectionService.returning&&!ConnectionService.clipboardInProgress();
    }
    private static boolean onLink(Context c,Network original,MainActivity.Peer peer)throws Exception{
        if(original==null)return false;
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        LinkProperties lp=cm.getLinkProperties(original);NetworkCapabilities caps=cm.getNetworkCapabilities(original);
        if(lp==null||caps==null||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||!(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))return false;
        InetAddress target=InetAddress.getByName(peer.host);
        for(RouteInfo rt:lp.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(target))return true;
        return false;
    }
    // The worker owns the attempt; retries are limited to a read-only authenticated ping.
    private static DirectTransport.Reply probeBluetooth(Context c,long g,State next,MainActivity.Peer peer)throws Exception{
        for(int attempt=1;attempt<=DirectInvitationRetry.MAX_ATTEMPTS;attempt++){
            if(!canOffer(g,next,peer)||!BluetoothOfflineRoute.eligible(c,peer))return null;
            handoffStatus="Connecting over Bluetooth · attempt "+attempt+" of "+DirectInvitationRetry.MAX_ATTEMPTS;
            try{return BluetoothOfflineRoute.request(c,peer,"GET","/v1/ping",null,0,null,30000,4096);}
            catch(Exception e){
                boolean allowed=canOffer(g,next,peer)&&BluetoothOfflineRoute.eligible(c,peer);
                if(!"hotspot".equals(next.mode)||!DirectInvitationRetry.retry(attempt,e,allowed,false))throw e;
                handoffStatus="Bluetooth not ready · retrying automatically…";
                // Do not clear the adapter's security backoff. Check cancellation before the next request.
                try{Thread.sleep(DirectInvitationRetry.delay(attempt));}catch(InterruptedException stop){Thread.currentThread().interrupt();throw stop;}
            }
        }
        return null;
    }
    private static void offer(long g,State next,MainActivity.Peer peer,Network original,String route){
        if(!canOffer(g,next,peer)||offerBusy==g)return;
        final Context c=appContext;if(c==null)return;
        offerBusy=g;next.recovery.attempted(SystemClock.elapsedRealtime());handoffStatus="hotspot".equals(next.mode)?"Connecting over Bluetooth to send private Wi-Fi invitation…":"Sending secure Wi-Fi invitation…";
        handoff.execute(()->{
            String outcome="Use Wi-Fi connection details to join from Mac.";
            boolean maybeDelivered=false;
            try{
                if(!canOffer(g,next,peer))return;
                byte[] body=new JSONObject().put("ssid",next.ssid).put("password",next.password).put("mode",next.mode).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                DirectTransport.Reply r=null;
                // Explicit router-free hotspot mode never uses the previous LAN for invitation delivery.
                if(!"hotspot".equals(next.mode)&&onLink(c,original,peer)){
                    try(DirectTransport t=new DirectTransport(peer.host,peer.port,null,peer.pin,peer.token,original.getSocketFactory(),"join",route)){
                        if(!canOffer(g,next,peer))return;
                        r=t.request(MainActivity.factory(peer),"POST","/v1/direct-offer",body,"application/json",5000,4096);
                    }catch(java.io.IOException e){if(TransferRoutePolicy.securityFailure(e)||!TransferRoutePolicy.networkFailure(e))throw e;}
                }
                if(r==null&&"hotspot".equals(next.mode)&&!BluetoothOfflineRoute.eligible(c,peer))outcome="Enable Bluetooth offline sharing on both devices, then Retry; or join manually.";
                if(r==null&&BluetoothOfflineRoute.eligible(c,peer)&&canOffer(g,next,peer)){
                    DirectTransport.Reply ping=probeBluetooth(c,g,next,peer);
                    if(ping==null||!canOffer(g,next,peer))return;
                    if(ping.status==401){android.util.Log.w("DropShelfConnect","Direct ping rejected authentication; credential retained");return;}
                    if(ping.status==200&&new JSONObject(new String(ping.body,java.nio.charset.StandardCharsets.UTF_8)).optInt("bluetoothDirectOfferAPI",0)==1&&canOffer(g,next,peer)){
                        // An ambiguous POST result must not replace an invitation the Mac may be using.
                        handoffStatus="Authenticated Bluetooth · sending private Wi-Fi invitation…";
                        try{maybeDelivered=true;r=BluetoothOfflineRoute.request(c,peer,"POST","/v1/direct-offer",body,body.length,"application/json",30000,4096);maybeDelivered=r.status==200;}
                        catch(Exception e){if(TransferRoutePolicy.securityFailure(e))throw e;outcome="Invitation delivery uncertain. Check Mac for Join before pressing Retry.";return;}
                    }else outcome="Bluetooth invitation requires active signed engine 0.47.0 or compatible newer engine. Join manually or activate the engine.";
                }
                if(r!=null){
                    if(r.status==401){android.util.Log.w("DropShelfConnect","Direct request rejected authentication; credential retained");return;}
                    if(r.status==200)outcome="hotspot".equals(next.mode)?"Bluetooth invitation sent. Approve Join on your Mac.":"Invitation sent. Approve Join on your Mac.";
                    else if(r.status==409)outcome="Mac is busy or paused. Retry when idle.";
                    else outcome="Mac could not accept the invitation. Join manually.";
                }
            }catch(Exception e){if(TransferRoutePolicy.securityFailure(e))noteSecurityFailure(next);outcome=TransferRoutePolicy.securityFailure(e)?"Authentication failed. Check your trusted pairing.":"Invitation unavailable. Retry or join manually.";}
            finally{final String message=outcome;final boolean cooldown=maybeDelivered;main.post(()->{if(offerBusy==g)offerBusy=-1;if(g==generation&&state==next&&verifiedSession!=next){handoffStatus=message;if(cooldown&&"hotspot".equals(next.mode))invitationRetryAt=DirectHandoffGate.cooldown(SystemClock.elapsedRealtime());ConnectionService.kick();}});}
        });
    }
    static void start(Context context,String mode,MainActivity.Peer peer,Network original,String route){
        if(state.requested())stop();Context c=context.getApplicationContext();appContext=c;long g=++generation;resetHandoff();handoffStatus="";set(new State(mode,true,"","","",false,"",null,addressesBefore()));
        main.postDelayed(()->{if(g==generation&&state.starting)failed(g,"Android did not finish creating the private network. Stop and retry.");},40000);
        try{if("hotspot".equals(mode)){
            WifiManager wifi=c.getSystemService(WifiManager.class);if(wifi==null)throw new IllegalStateException();
            wifi.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback(){
                public void onStarted(WifiManager.LocalOnlyHotspotReservation r){if(g!=generation){r.close();return;}reservation=r;try{if(Build.VERSION.SDK_INT>=30){android.net.wifi.SoftApConfiguration cfg=r.getSoftApConfiguration();int type=cfg.getSecurityType();ready(g,cfg.getSsid(),cfg.getPassphrase(),type==1?"WPA2 Personal":type==2?"WPA2/WPA3 Personal":type==3?"WPA3 Personal":"Android security type "+type,cfg.isHiddenSsid(),null,peer,original,route);}else{android.net.wifi.WifiConfiguration cfg=r.getWifiConfiguration();ready(g,cfg.SSID,cfg.preSharedKey,"WPA2 Personal",cfg.hiddenSSID,null,peer,original,route);}}catch(RuntimeException e){failed(g,"Could not read private hotspot details");}}
                public void onStopped(){failed(g,"Android stopped the hotspot. Stop and retry.");}
                public void onFailed(int reason){failed(g,"Android hotspot error "+reason+". Check Wi-Fi and Nearby devices.");}
            },main);
        }else{
            WifiP2pManager m=c.getSystemService(WifiP2pManager.class);if(m==null)throw new IllegalStateException();WifiP2pManager.Channel ch=m.initialize(c,Looper.getMainLooper(),()->failed(g,"Android closed the Wi-Fi Direct channel"));if(ch==null)throw new IllegalStateException();manager=m;channel=ch;
            m.requestGroupInfo(ch,existing->{if(g!=generation)return;if(existing!=null){failed(g,"Another Wi-Fi Direct group exists. Disconnect it first.");return;}try{m.createGroup(ch,new WifiP2pManager.ActionListener(){public void onSuccess(){if(g!=generation){removeGroup(m,ch);return;}owned=true;readGroup(g,m,ch,0,peer,original,route);}public void onFailure(int reason){failed(g,"Wi-Fi Direct error "+reason+". Stop and retry.");}});}catch(RuntimeException e){failed(g,"Could not create Wi-Fi Direct group");}});
        }}catch(RuntimeException e){failed(g,"Private network could not start. Check Wi-Fi and Nearby devices permission.");}
    }
    private static void readGroup(long g,WifiP2pManager m,WifiP2pManager.Channel ch,int attempt,MainActivity.Peer peer,Network original,String route){if(g!=generation)return;try{m.requestGroupInfo(ch,group->{if(g!=generation)return;if(group==null||!group.isGroupOwner()||group.getInterface()==null||group.getPassphrase()==null||group.getNetworkName()==null){if(attempt<9)main.postDelayed(()->readGroup(g,m,ch,attempt+1,peer,original,route),700);else failed(g,"Wi-Fi Direct group details unavailable");return;}ready(g,group.getNetworkName(),group.getPassphrase(),"WPA2 Personal",false,group.getInterface(),peer,original,route);});}catch(RuntimeException e){failed(g,"Could not read Wi-Fi Direct details");}}
}
