package com.boski.dropshelf.share;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;
import java.util.*;
import org.json.*;

/** User-enabled foreground session. Owns an independent LAN receiver while the UI is away.
 * Uses a process-owned private network while the foreground service is active. */
public final class ConnectionService extends Service {
    static volatile boolean active,uiVisible,uiBusy,receiving,returning;
    static volatile boolean directRequired;
    private static volatile InetAddress directSource;
    static void setDirectSource(InetAddress source){InetAddress old=directSource;directSource=source;if(!Objects.equals(old,source))kick();}
    static volatile long lastSuccess;
    static volatile String status="Background connection off";
    static boolean hasDirectSource(){return directSource!=null;}
    static synchronized void endPairing(Context context,MainActivity.Peer rejected){
        if(rejected==null||rejected.token.isEmpty())return;
        if(paired!=null&&!sameIdentity(paired,rejected))return; // delayed response for an old pairing
        if(!MainActivity.invalidateCredential(context,rejected))return;
        paired=null;lastSuccess=0;directRequired=false;directSource=null;autoClipboard=false;autoReceive=false;active=false;returning=false;
        status="Pairing ended · pair again";ConnectionPolicy.reset(SystemClock.elapsedRealtime());
        ConnectionService s=instance;if(s!=null){DirectTransport t=s.transport;if(t!=null)t.abort();DirectTransport clip=s.clipboardTransport;if(clip!=null)clip.abort();}
        Context app=context.getApplicationContext();new Handler(Looper.getMainLooper()).post(()->{synchronized(ConnectionService.class){if(paired!=null)return;DirectSession.stop();app.stopService(new Intent(app,ConnectionService.class));}});
        android.util.Log.i("DropShelfConnect","Pairing ended; background reconnect stopped");
    }
    static synchronized MainActivity.Peer currentPeer(MainActivity.Peer old){MainActivity.Peer p=paired;return active&&sameIdentity(old,p)?p:old;}
    static synchronized boolean recentSuccess(MainActivity.Peer p,boolean direct,long now){return active&&directRequired==direct&&sameRoute(paired,p)&&lastSuccess>0&&now-lastSuccess<12000;}
    private static boolean sameIdentity(MainActivity.Peer a,MainActivity.Peer b){return a!=null&&b!=null&&a.pin.equals(b.pin)&&a.token.equals(b.token)&&a.service.equals(b.service)&&a.permanent==b.permanent;}
    private static boolean sameRoute(MainActivity.Peer a,MainActivity.Peer b){return sameIdentity(a,b)&&a.host.equals(b.host)&&a.port==b.port;}
    static void kick(){ConnectionService s=instance;if(s!=null&&s.worker!=null&&s.kickQueued.compareAndSet(false,true))try{s.worker.execute(()->{s.kickQueued.set(false);s.nextRetry=0;s.nextPoll=0;s.emptyPolls=0;s.runScheduledTick();});}catch(RejectedExecutionException ignored){s.kickQueued.set(false);}}
    private static volatile MainActivity.Peer paired;
    private static volatile boolean autoReceive, autoClipboard;
    private static volatile ConnectionService instance;
    private static final int CHUNK=4*1024*1024;
    private static final String CHANNEL="dropshelf_connection";
    private volatile ScheduledExecutorService worker;
    private final java.util.concurrent.atomic.AtomicBoolean kickQueued=new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService clipboardWorker=Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean clipboardBusy=new java.util.concurrent.atomic.AtomicBoolean();
    private volatile DirectTransport clipboardTransport;
    private AutoClipboard automaticClipboard;
    boolean clipboardInFlight(){return clipboardBusy.get();}
    boolean autoClipboardReady(){return active&&instance==this&&!ConnectionPolicy.paused()&&!ClipboardSync.sendingFromNotification&&AutoClipboard.authorized(this,paired);}
    private volatile DirectTransport transport;
    private long nextRetry, lastDiscovery, nextPoll;
    private int emptyPolls; // worker-owned, saturating idle counter
    private ScheduledFuture<?> scheduledTick; // worker-owned, never accessed by Activity
    private static final int ROUTER_TIMEOUT=12000;
    private String notificationStatus="";
    private ConnectivityManager.NetworkCallback networkCallback;
    static synchronized void snapshot(MainActivity.Peer p,boolean direct,boolean auto,boolean vpn,boolean clip){
        if(MainActivity.revoked(p))return;
        if(!sameRoute(paired,p)||directRequired!=direct)lastSuccess=0;
        if(!sameRoute(paired,p))paired=p;directRequired=direct;autoReceive=auto;autoClipboard=clip;if(!direct)directSource=null;
    }
    static synchronized boolean beginReturn(){if(returning||uiBusy||receiving||!directRequired)return false;returning=true;return true;}
    static void returnToRouter(Context context){
        Context c=context.getApplicationContext();new Handler(Looper.getMainLooper()).post(()->{
            try{if(!directRequired)return;directRequired=false;directSource=null;lastSuccess=0;MainActivity.prefs(c).edit().putBoolean("directRequired",false).apply();DirectSession.stop();}finally{returning=false;kick();}
        });
    }
    private Notification notification(String detail){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,ConnectionService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent pause=PendingIntent.getService(this,3,new Intent(this,ConnectionService.class).setAction("pause-toggle"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent clipboard=PendingIntent.getActivity(this,2,new Intent(this,ClipboardSendActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("DropShelf Connect").setContentText(detail).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,"Send clipboard",clipboard).build()).addAction(new Notification.Action.Builder(null,ConnectionPolicy.localPaused?"Resume":"Pause",pause).build()).addAction(new Notification.Action.Builder(null,"Stop background",stop).build()).build();
    }
    private void report(String detail){
        status=detail;if(detail.equals(notificationStatus)||!active)return;notificationStatus=detail;
        try{getSystemService(NotificationManager.class).notify(42,notification(detail));}catch(RuntimeException ignored){}
        android.util.Log.i("DropShelfConnect",detail);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&"pause-toggle".equals(intent.getAction())&&active){boolean paused=!ConnectionPolicy.localPaused;MainActivity.prefs(this).edit().putBoolean("pause31",paused).apply();ConnectionPolicy.configure(MainActivity.prefs(this).getInt("idleMinutes31",0),paused,SystemClock.elapsedRealtime());report(paused?"Paused on phone":"Resuming connection");kick();return START_STICKY;}
        if(intent!=null&&"stop".equals(intent.getAction())){MainActivity.prefs(this).edit().putBoolean("backgroundEnabled",false).apply();active=false;if(!uiVisible)DirectSession.stop();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return START_NOT_STICKY;}
        if(!MainActivity.prefs(this).getBoolean("backgroundEnabled",false)){stopSelf();return START_NOT_STICKY;}
        try {
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"Paired device connection",NotificationManager.IMPORTANCE_LOW));
            startForeground(42,notification("Starting background connection…"));active=true;instance=this;
            synchronized(ConnectionService.class){
                if(paired==null||MainActivity.revoked(paired)){MainActivity.Peer saved=MainActivity.load(this);if(saved==null||!saved.permanent){active=false;stopSelf();return START_NOT_STICKY;}paired=saved;directRequired=MainActivity.prefs(this).getBoolean("directRequired",false);autoReceive=MainActivity.prefs(this).getBoolean("autoReceive",true);autoClipboard=MainActivity.prefs(this).getBoolean("autoCopyText",false);}
            }
            ConnectionPolicy.configure(MainActivity.prefs(this).getInt("idleMinutes31",0),MainActivity.prefs(this).getBoolean("pause31",false),SystemClock.elapsedRealtime());
            if(worker==null){ScheduledThreadPoolExecutor scheduler=new ScheduledThreadPoolExecutor(1);scheduler.setRemoveOnCancelPolicy(true);worker=scheduler;worker.execute(this::runScheduledTick);
                try{ConnectivityManager cm=getSystemService(ConnectivityManager.class);networkCallback=new ConnectivityManager.NetworkCallback(){@Override public void onAvailable(Network n){if(ConnectionPolicy.allowNetworkKick(SystemClock.elapsedRealtime()))kick();}@Override public void onLost(Network n){if(ConnectionPolicy.allowNetworkKick(SystemClock.elapsedRealtime()))kick();}};cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),networkCallback);}catch(RuntimeException e){networkCallback=null;}
            }
            if(automaticClipboard==null)automaticClipboard=new AutoClipboard(this);
            report("Background connection enabled");
        }catch(Exception e){active=false;android.util.Log.e("DropShelfConnect","Cannot start background connection",e);stopSelf();return START_NOT_STICKY;}
        return paired!=null&&paired.permanent?START_STICKY:START_NOT_STICKY;
    }
    private boolean permitted(MainActivity.Peer p){return active&&p!=null&&!MainActivity.revoked(p)&&paired==p&&(!uiVisible||receiving)&&!uiBusy&&!returning;}
    private Network localNetwork(MainActivity.Peer p)throws IOException {
        if(!p.host.matches("[0-9.]{7,15}"))throw new IOException("Invalid address");InetAddress ip=InetAddress.getByName(p.host);
        if(!(ip instanceof Inet4Address)||ip.isLoopbackAddress()||ip.isAnyLocalAddress()||ip.isMulticastAddress())throw new IOException("Invalid local address");
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities caps=cm.getNetworkCapabilities(n);LinkProperties props=cm.getLinkProperties(n);
            if(caps==null||props==null||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;
            if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))continue;
            for(RouteInfo rt:props.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(ip))return n;
        }
        throw new IOException("No local Wi-Fi route");
    }
    private InetAddress checkedDirectSource(MainActivity.Peer p)throws IOException {
        InetAddress target=InetAddress.getByName(p.host);
        if(!target.isSiteLocalAddress())throw new IOException("Direct Wi-Fi unavailable");
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))throw new IOException("VPN active");}
        for(InterfaceAddress addr:DirectSession.addresses(this))if(!addr.getAddress().equals(target)&&MainActivity.onLink(addr.getAddress(),target,addr.getNetworkPrefixLength()))return addr.getAddress();
        throw new IOException("No direct on-link route");
    }
    private byte[] req(MainActivity.Peer p,Network n,String method,String path,byte[] body)throws Exception {
        // A transfer already in progress may finish its current chunk after the UI becomes visible,
        // but cannot continue after revocation, direct-mode activation, or service stop.
        if(!active||paired!=p||MainActivity.revoked(p))throw new InterruptedIOException("Background session changed");
        InetAddress source=directRequired?checkedDirectSource(p):null;
        if((directRequired&&n!=null)||(!directRequired&&n==null))throw new InterruptedIOException("Background route changed");
        String routeKey=source!=null?"background-direct:"+source.getHostAddress():"background:"+n.toString();DirectTransport t=transport;
        if(t==null||!t.matches(p.host,p.port,source,p.pin,p.token,routeKey)){if(t!=null)t.close();t=new DirectTransport(p.host,p.port,source,p.pin,p.token,n==null?null:n.getSocketFactory(),routeKey,source==null?"Local Wi-Fi":"Direct Wi-Fi");transport=t;}
        DirectTransport.Reply reply=t.request(MainActivity.factory(p),method,path,body,body==null?null:"application/json",path.startsWith("/v1/ping?heartbeat=1")?5000:(directRequired?30000:ROUTER_TIMEOUT),CHUNK+65536);
        if(reply.status!=200){if(PairingGuard.rejectedResponse(reply.status,p.guardKey))endPairing(this,p);throw new IOException("HTTP "+reply.status);}
        if(!active||paired!=p||MainActivity.revoked(p))throw new InterruptedIOException("Pairing ended");
        if(source!=null)directSource=source;lastSuccess=SystemClock.elapsedRealtime();return reply.body;
    }
    private void recover(MainActivity.Peer old){
        long now=SystemClock.elapsedRealtime();if(!permitted(old)||now-lastDiscovery<10000)return;lastDiscovery=now;
        try{
            ConnectivityManager cm=getSystemService(ConnectivityManager.class);
            ArrayList<InterfaceAddress> addresses=new ArrayList<>();ArrayList<Network> networks=new ArrayList<>();
            if(directRequired){
                for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return;}
                for(InterfaceAddress a:DirectSession.addresses(this)){addresses.add(a);networks.add(null);}
            }else{
                for(Network n:cm.getAllNetworks()){
                    NetworkCapabilities c=cm.getNetworkCapabilities(n);LinkProperties lp=cm.getLinkProperties(n);
                    if(c==null||lp==null||c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||(!c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))continue;
                    NetworkInterface iface=NetworkInterface.getByName(lp.getInterfaceName());if(iface==null||!iface.isUp())continue;
                    for(InterfaceAddress a:iface.getInterfaceAddresses())if(a.getAddress() instanceof Inet4Address&&a.getAddress().isSiteLocalAddress()){addresses.add(a);networks.add(n);}
                }
            }
            for(int i=0;i<Math.min(addresses.size(),3)&&permitted(old);i++){
                InterfaceAddress a=addresses.get(i);Network n=networks.get(i);InetAddress broadcast=a.getBroadcast();if(broadcast==null||a.getNetworkPrefixLength()<16||a.getNetworkPrefixLength()>30)continue;
                String query="DS17|"+old.service+"|"+UUID.randomUUID().toString().replace("-","");byte[] bytes=query.getBytes(StandardCharsets.US_ASCII);
                try(DatagramSocket socket=new DatagramSocket(null)){
                    if(n!=null)n.bindSocket(socket);socket.bind(new InetSocketAddress(a.getAddress(),0));socket.setBroadcast(true);socket.setSoTimeout(900);socket.send(new DatagramPacket(bytes,bytes.length,broadcast,old.port));
                    long deadline=SystemClock.elapsedRealtime()+900;
                    DatagramPacket packet=new DatagramPacket(new byte[256],256);
                    while(permitted(old)&&SystemClock.elapsedRealtime()<deadline){
                        packet.setLength(packet.getData().length);socket.receive(packet);InetAddress target=packet.getAddress();
                        if(!query.equals(new String(packet.getData(),0,packet.getLength(),StandardCharsets.US_ASCII))||!MainActivity.onLink(a.getAddress(),target,a.getNetworkPrefixLength())||!target.isSiteLocalAddress()||target.equals(a.getAddress()))continue;
                        MainActivity.Peer next=new MainActivity.Peer(target.getHostAddress(),old.port,old.pin,old.token,old.service,old.permanent);
                        InetAddress source=directRequired?a.getAddress():null;
                        if(directRequired){if(!source.equals(checkedDirectSource(next)))continue;}else if(!n.equals(localNetwork(next)))continue;
                        try(DirectTransport probe=new DirectTransport(next.host,next.port,source,next.pin,next.token,n==null?null:n.getSocketFactory(),"background-recovery",directRequired?"Direct Wi-Fi":"Local Wi-Fi")){
                            DirectTransport.Reply r=probe.request(MainActivity.factory(next),"GET","/v1/ping?heartbeat=1",null,null,5000,4096);
                            if(PairingGuard.rejectedResponse(r.status,next.guardKey)){endPairing(this,next);return;}
                            if(r.status!=200||!new JSONObject(new String(r.body,StandardCharsets.UTF_8)).optBoolean("ok"))continue;
                            synchronized(ConnectionService.class){if(!permitted(old))return;if(next.permanent)MainActivity.store(this,next);paired=next;if(source!=null)directSource=source;lastSuccess=SystemClock.elapsedRealtime();}
                            nextRetry=0;report("Connected in background · "+(source!=null?"Direct Wi-Fi":"Local Wi-Fi"));return;
                        }
                    }
                }catch(Exception ignored){/* Try next verified local interface. */}
            }
        }catch(Exception e){android.util.Log.w("DropShelfConnect","Background discovery failed: "+e.getClass().getSimpleName());}
    }
    private void runScheduledTick(){
        // Kick and timer both run on the same executor: no overlapping receivers.
        if(scheduledTick!=null){scheduledTick.cancel(false);scheduledTick=null;}
        if(!active)return;
        try { tick(); }
        finally {
            ScheduledExecutorService w=worker;
            if(active&&w!=null&&!w.isShutdown()){
                long delay=ConnectionPolicy.nextDelay(SystemClock.elapsedRealtime(),nextPoll,nextRetry,permitted(paired));
                try{scheduledTick=w.schedule(this::runScheduledTick,delay,TimeUnit.MILLISECONDS);}catch(RejectedExecutionException ignored){}
            }
        }
    }
    private void tick(){
        MainActivity.Peer p=paired;if(!permitted(p)){DirectTransport old=transport;if(old!=null)old.close();transport=null;if(active&&uiVisible)report("Background connection enabled · app open");return;}long now=SystemClock.elapsedRealtime();ConnectionPolicy.update(now);if(now<nextRetry||now<nextPoll)return;if(directRequired&&!DirectSession.get().ready()){nextPoll=now+30000;report("Private network unavailable · reopen app to restart it");return;}
        PowerManager.WakeLock wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"DropShelf:background-receive");
        wake.setReferenceCounted(false);
        android.net.wifi.WifiManager.WifiLock wifi=null;
        try {
            wake.acquire(120000);
            Network n=directRequired?null:localNetwork(p);JSONObject beat=new JSONObject(new String(req(p,n,"GET",ConnectionPolicy.heartbeat(),null),StandardCharsets.UTF_8));
            ConnectionPolicy.observe(beat.optBoolean("macPaused"),beat.optBoolean("windowOpen",true),SystemClock.elapsedRealtime());
            String returnId=beat.optString("directReturn","");if(directRequired&&returnId.matches("[a-f0-9]{32}")&&permitted(p)&&beginReturn()){try{req(p,n,"POST","/v1/direct-return",new JSONObject().put("id",returnId).toString().getBytes(StandardCharsets.UTF_8));returnToRouter(this);nextPoll=SystemClock.elapsedRealtime()+3000;return;}catch(Exception e){returning=false;throw e;}}
            nextRetry=0;nextPoll=SystemClock.elapsedRealtime()+ConnectionPolicy.backgroundInterval(autoClipboard,autoReceive,emptyPolls);
            if(ConnectionPolicy.paused()){report(ConnectionPolicy.label());DirectTransport t=transport;if(t!=null)t.close();transport=null;return;}
            report("Connected in background · "+(directRequired?"Direct Wi-Fi":"Local Wi-Fi")+(autoReceive?"":" · Auto receive off"));
            if(beat.optInt("deviceTelemetryAPI",0)==1)DeviceTelemetry.publish(this,p,()->permitted(p)&&!ConnectionPolicy.paused(),body->new JSONObject(new String(req(p,n,"POST","/v1/device-telemetry",body.toString().getBytes(StandardCharsets.UTF_8)),StandardCharsets.UTF_8)));
            if(autoClipboard&&p.permanent&&permitted(p)&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this)){
                try { ClipboardDelivery.poll(this,AutoClipboard.identity(p),beat.optInt("clipboardAPI",1)>=2,()->permitted(p)&&autoClipboard&&!ConnectionPolicy.paused()&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this),(method,path,body)->new JSONObject(new String(req(p,n,method,path,body==null?null:body.toString().getBytes(StandardCharsets.UTF_8)),StandardCharsets.UTF_8))); }catch(Exception ignored){ /* Optional clipboard channel. */ }
            }
            if(!autoReceive||!permitted(p)||ConnectionPolicy.paused())return;
            JSONArray list=new JSONObject(new String(req(p,n,"GET","/v1/offers",null),StandardCharsets.UTF_8)).getJSONArray("offers");
            if(!permitted(p))return;
            if(list.length()==0){emptyPolls=Math.min(3,emptyPolls+1);nextPoll=SystemClock.elapsedRealtime()+ConnectionPolicy.backgroundInterval(autoClipboard,autoReceive,emptyPolls);return;}
            emptyPolls=0;nextPoll=SystemClock.elapsedRealtime()+ConnectionPolicy.interval();
            // Publish the lease before rechecking foreground state. The foreground receiver also checks this lease.
            receiving=true;if(uiVisible||!permitted(p))return;report("Receiving file in background…");
            if(!directRequired&&Build.VERSION.SDK_INT<34)try{
                android.net.wifi.WifiManager wm=getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
                wifi=wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,"DropShelf:router-transfer"); wifi.setReferenceCounted(false);wifi.acquire();
            }catch(RuntimeException e){android.util.Log.w("DropShelfConnect","Wi-Fi performance lock unavailable");}
            long batchStart=SystemClock.elapsedRealtime();
            for(int i=0;i<list.length()&&i<8&&permitted(p);i++){
                if(i>0&&(uiVisible||ConnectionPolicy.paused()||SystemClock.elapsedRealtime()-batchStart>30000))break;
                wake.acquire(120000); download(p,n,list.getJSONObject(i),wake);
            }
        }catch(Exception e){if(MainActivity.revoked(p)||!active)return;emptyPolls=0;nextRetry=SystemClock.elapsedRealtime()+ConnectionPolicy.failure(SystemClock.elapsedRealtime());String detail=e.getMessage();report("Background reconnecting"+(detail!=null&&detail.matches("HTTP [0-9]{3}|No local Wi-Fi route|Direct Wi-Fi unavailable|Direct interface lost|No direct on-link route|VPN active")?" · "+detail:" · local connection interrupted"));DirectTransport t=transport;if(t!=null)t.close();transport=null;receiving=false;if(!"HTTP 401".equals(detail)&&!"HTTP 403".equals(detail))recover(p);if(ConnectionPolicy.paused())report(ConnectionPolicy.label());}
        finally{receiving=false;try{if(wifi!=null&&wifi.isHeld())wifi.release();}finally{if(wake.isHeld())wake.release();}}
    }
    // Explicit user action only. Separate short-lived pinned connection, so a file download
    // cannot delay a clipboard request for its entire duration.
    static void sendFromShortcut(android.app.Activity activity,String text,java.util.function.Consumer<String> callback){
        if(!ClipboardSync.allowed(text)){callback.accept("No shareable text or sensitive content");return;}
        if(ConnectionPolicy.paused()){callback.accept("Connection paused · resume first");return;}
        if(active&&instance!=null){sendClipboard(text,callback);return;}
        if(!MainActivity.prefs(activity).getBoolean("backgroundEnabled",false)){callback.accept("Enable Background connection first in DropShelf Settings");return;}
        try{activity.startForegroundService(new Intent(activity,ConnectionService.class));}catch(RuntimeException e){callback.accept("Android blocked background connection startup");return;}
        Handler h=new Handler(Looper.getMainLooper());long deadline=SystemClock.elapsedRealtime()+4000;
        h.post(new Runnable(){public void run(){if(activity.isFinishing()||activity.isDestroyed())return;if(active&&instance!=null){sendClipboard(text,callback);return;}if(SystemClock.elapsedRealtime()>=deadline){callback.accept("Background service did not start · check battery and notification settings");return;}h.postDelayed(this,150);}});
    }
    static void sendAutomaticClipboard(String text,java.util.function.BooleanSupplier current,java.util.function.Consumer<String> callback){sendClipboardInternal(text,callback,true,current); }
    static void sendClipboard(String text,java.util.function.Consumer<String> callback){sendClipboardInternal(text,callback,false,()->true);}
    private static void sendClipboardInternal(String text,java.util.function.Consumer<String> callback,boolean automatic,java.util.function.BooleanSupplier current){
        ConnectionService s=instance;MainActivity.Peer p=paired;
        if(!ClipboardSync.allowed(text)){callback.accept("No shareable text or sensitive content");return;}
        if(ConnectionPolicy.paused()){callback.accept("Connection paused · resume first");return;}
        if(s==null||!active||p==null||!p.permanent){callback.accept("Enable Background connection with a trusted Mac first");return;}
        if(automatic&&(!s.autoClipboardReady()||!current.getAsBoolean())){callback.accept("Automatic clipboard disabled");return;}
        if(!s.clipboardBusy.compareAndSet(false,true)){callback.accept("Another clipboard send is in progress");return;}
        final boolean direct=directRequired;
        try{s.clipboardWorker.execute(()->{
            String error=null;
            try{
                if(!active||instance!=s||paired!=p||directRequired!=direct||!ClipboardSync.unlocked(s)||ConnectionPolicy.paused()||(automatic&&(!s.autoClipboardReady()||!current.getAsBoolean())))throw new IOException("Connection changed or phone locked");
                InetAddress source=direct?s.checkedDirectSource(p):null;
                Network n=direct?null:s.localNetwork(p);
                try(DirectTransport t=new DirectTransport(p.host,p.port,source,p.pin,p.token,n==null?null:n.getSocketFactory(),"clipboard",direct?"Direct Wi-Fi":"Local Wi-Fi")){
                    s.clipboardTransport=t;
                    if(!active||instance!=s||paired!=p||directRequired!=direct||!ClipboardSync.unlocked(s)||ConnectionPolicy.paused()||(automatic&&(!s.autoClipboardReady()||!current.getAsBoolean())))throw new IOException("Connection changed or phone locked");
                    byte[] body=new JSONObject().put("text",text).toString().getBytes(StandardCharsets.UTF_8);
                    DirectTransport.Reply reply=t.request(MainActivity.factory(p),"POST","/v1/clipboard",body,"application/json",5000,4096);
                    if(PairingGuard.rejectedResponse(reply.status,p.guardKey))endPairing(s,p);
                    if(reply.status!=200)throw new IOException(reply.status==401||reply.status==403?"Trusted local pairing required":"Mac rejected clipboard (HTTP "+reply.status+")");
                    if(active&&paired==p)lastSuccess=SystemClock.elapsedRealtime();
                }
            }catch(Exception e){error=e instanceof IOException&&e.getMessage()!=null&&e.getMessage().matches("Trusted local pairing required|Mac rejected clipboard \\(HTTP [0-9]{3}\\)|No local Wi-Fi route|Direct Wi-Fi unavailable|Direct interface lost|No direct on-link route|VPN active")?e.getMessage():"Clipboard not sent · check local connection and trusted pairing";kick();android.util.Log.w("DropShelfConnect","Clipboard request failed: "+e.getClass().getSimpleName());}
            finally{s.clipboardTransport=null;s.clipboardBusy.set(false);}
            final String result=error;new Handler(Looper.getMainLooper()).post(()->callback.accept(result));
        });}catch(RejectedExecutionException e){s.clipboardBusy.set(false);callback.accept("Background connection stopped");}
    }
    private void download(MainActivity.Peer p,Network n,JSONObject offer,PowerManager.WakeLock wake)throws Exception{
        long started=SystemClock.elapsedRealtime();
        String uid=offer.getString("id"),name=MainActivity.safe(offer.getString("name")),sha=offer.getString("sha");long size=offer.getLong("size");
        if(!uid.matches("[a-f0-9]{32}")||!sha.matches("[a-f0-9]{64}")||size<0||size>100L*1024*1024*1024)throw new IOException("Invalid manifest");
        File dir=new File(getFilesDir(),"Received/"+uid),parts=new File(getFilesDir(),"Partial");dir.mkdirs();parts.mkdirs();
        File dest=new File(dir,name),partial=new File(parts,uid+".part");String path="/v1/offers/"+uid;
        if(dest.exists()&&(!dest.isFile()||dest.length()!=size||!MainActivity.hash(dest).equals(sha)))throw new IOException("Existing received file differs; it has been kept");
        if(!dest.exists()){
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(RandomAccessFile f=new RandomAccessFile(partial,"rw")){
                if(f.length()>size)f.setLength(0);long remain=f.length();byte[] prefix=new byte[262144];f.seek(0);
                while(remain>0){int count=(int)Math.min(prefix.length,remain);f.readFully(prefix,0,count);digest.update(prefix,0,count);remain-=count;}
                int chunk=CHUNK;
                while(f.length()<size){
                    if(!permitted(p))return;wake.acquire(120000);long off=f.length();byte[] b;
                    try{b=req(p,n,"GET",path+"?offset="+off+"&length="+chunk,null);}
                    catch(IOException e){
                        if(directRequired||!permitted(p)||e.getMessage()!=null&&e.getMessage().startsWith("HTTP "))throw e;
                        chunk=512*1024;android.util.Log.w("DropShelfConnect","Router chunk retry at offset "+off+" · "+e.getClass().getSimpleName());
                        b=req(p,n,"GET",path+"?offset="+off+"&length="+chunk,null);
                    }
                    if(b.length==0||b.length>size-off||b.length>chunk)throw new IOException("Invalid chunk");f.seek(off);f.write(b);if(f.length()==size||f.length()/(16L*1024*1024)!=off/(16L*1024*1024))f.getFD().sync();digest.update(b);
                }
                f.getFD().sync();
            }
            if(!MainActivity.hex(digest.digest()).equals(sha)){partial.delete();throw new IOException("Digest mismatch");}
            TransferIO.publishVerified(partial,dest);
        }
        req(p,n,"POST",path+"/finish",new JSONObject().put("sha",sha).toString().getBytes(StandardCharsets.UTF_8));
        report("File received and verified · background connected");
        android.util.Log.i("DropShelfConnect","Background transfer verified: "+size+" bytes in "+(SystemClock.elapsedRealtime()-started)+" ms · "+(directRequired?"direct":"router"));
    }
    @Override public void onDestroy(){if(automaticClipboard!=null){automaticClipboard.close();automaticClipboard=null;}active=false;if(!uiVisible)DirectSession.stop();lastSuccess=0;status="Background connection stopped";instance=null;if(networkCallback!=null)try{getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);}catch(RuntimeException ignored){}if(worker!=null)worker.shutdownNow();clipboardWorker.shutdownNow();DirectTransport clip=clipboardTransport;if(clip!=null)clip.abort();DirectTransport t=transport;if(t!=null)t.abort();super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
