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
    private static volatile State state=new State("",false,"","","",false,"",null,Collections.emptySet());
    private static WifiManager.LocalOnlyHotspotReservation reservation;
    private static WifiP2pManager manager;
    private static WifiP2pManager.Channel channel;
    private static boolean owned;
    private static Context appContext;
    private static volatile long generation;
    static final class State {
        final String mode,ssid,password,security,error,iface; final boolean starting,hidden; final Set<String> before;
        State(String m,boolean s,String n,String p,String sec,boolean h,String e,String i,Set<String> b){mode=m;starting=s;ssid=n;password=p;security=sec;hidden=h;error=e;iface=i;before=b;}
        boolean ready(){return !ssid.isEmpty()&&!password.isEmpty();}
        boolean requested(){return !mode.isEmpty();}
    }
    static State get(){return state;}
    private static void set(State next){state=next;ConnectionService.kick();}
    private static Set<String> addressesBefore(){Set<String> a=new HashSet<>();try{Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();if(all!=null)for(NetworkInterface i:Collections.list(all))for(InterfaceAddress x:i.getInterfaceAddresses())if(x.getAddress() instanceof Inet4Address)a.add(i.getName()+"/"+x.getAddress().getHostAddress());}catch(SocketException ignored){}return Collections.unmodifiableSet(a);}
    static List<InterfaceAddress> addresses(Context c)throws java.io.IOException{
        State s=state;List<InterfaceAddress> out=new ArrayList<>();if(!s.ready())return out;
        if(s.iface!=null){NetworkInterface n=NetworkInterface.getByName(s.iface);if(n!=null&&n.isUp())for(InterfaceAddress a:n.getInterfaceAddresses())if(a.getAddress() instanceof Inet4Address&&a.getAddress().isSiteLocalAddress())out.add(a);return out;}
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);Set<String> excluded=new HashSet<>();
        for(Network n:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(n);LinkProperties p=cm.getLinkProperties(n);if(caps!=null&&p!=null&&(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))excluded.add(p.getInterfaceName());}
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();if(all!=null)for(NetworkInterface n:Collections.list(all)){if(!n.isUp()||n.isLoopback()||n.isPointToPoint()||excluded.contains(n.getName())||!n.getName().toLowerCase(Locale.ROOT).matches("(wlan|swlan|ap|softap|wifi|p2p|br|bridge).*"))continue;for(InterfaceAddress a:n.getInterfaceAddresses()){InetAddress ip=a.getAddress();if(ip instanceof Inet4Address&&ip.isSiteLocalAddress()&&a.getNetworkPrefixLength()>=16&&a.getNetworkPrefixLength()<=30&&!s.before.contains(n.getName()+"/"+ip.getHostAddress()))out.add(a);}}return out;
    }
    private static void release(){WifiManager.LocalOnlyHotspotReservation r=reservation;reservation=null;if(r!=null)try{r.close();}catch(RuntimeException ignored){} WifiP2pManager m=manager;WifiP2pManager.Channel ch=channel;boolean remove=owned;manager=null;channel=null;owned=false;if(ch!=null){if(remove&&m!=null)removeGroup(m,ch);else close(ch);}}
    private static void close(WifiP2pManager.Channel ch){if(Build.VERSION.SDK_INT>=27)try{ch.close();}catch(RuntimeException ignored){}}
    private static void removeGroup(WifiP2pManager m,WifiP2pManager.Channel ch){try{m.removeGroup(ch,new WifiP2pManager.ActionListener(){public void onSuccess(){close(ch);}public void onFailure(int reason){close(ch);}});}catch(RuntimeException e){close(ch);}}
    static void stop(){if(Looper.myLooper()!=Looper.getMainLooper()){main.post(DirectSession::stop);return;}generation++;release();set(new State("",false,"","","",false,"",null,Collections.emptySet()));ConnectionService.setDirectSource(null);}
    private static void failed(long g,String error){if(g!=generation)return;State s=state;generation++;release();set(new State(s.mode,false,"","","",false,error,null,s.before));ConnectionService.setDirectSource(null);android.util.Log.w("DropShelfConnect",error);}
    private static void ready(long g,String ssid,String password,String sec,boolean hidden,String iface,MainActivity.Peer peer,Network original,String route){if(g!=generation)return;if(ssid==null||ssid.isEmpty()||password==null||password.length()<8){failed(g,"Android did not provide protected network details. Stop and retry.");return;}State s=state;State next=new State(s.mode,false,ssid,password,sec,hidden,"",iface,s.before);set(next);if(peer==null||!peer.permanent||original==null)return;
        handoff.execute(()->{for(int attempt=0;attempt<2&&generation==g;attempt++){try(DirectTransport t=new DirectTransport(peer.host,peer.port,null,peer.pin,peer.token,original.getSocketFactory(),"join",route)){JSONObject body=new JSONObject().put("ssid",next.ssid).put("password",next.password).put("mode",next.mode);if(generation!=g)return;ConnectivityManager cm=appContext.getSystemService(ConnectivityManager.class);LinkProperties lp=cm.getLinkProperties(original);NetworkCapabilities caps=cm.getNetworkCapabilities(original);InetAddress target=InetAddress.getByName(peer.host);boolean onLink=false;if(lp!=null&&caps!=null&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))for(RouteInfo rt:lp.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(target)){onLink=true;break;}if(!onLink)return;DirectTransport.Reply r=t.request(MainActivity.factory(peer),"POST","/v1/direct-offer",body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),"application/json",5000,4096);if(r.status==200)return; if(PairingGuard.rejectedResponse(r.status,peer.guardKey)){ConnectionService.endPairing(appContext,peer);return;} if(r.status==403||r.status==409)return;}catch(Exception ignored){}if(attempt==0)try{Thread.sleep(1000);}catch(InterruptedException e){return;}}android.util.Log.i("DropShelfConnect","Original LAN unavailable for automatic join; use manual details");});
    }
    static void start(Context context,String mode,MainActivity.Peer peer,Network original,String route){
        if(state.requested())stop();Context c=context.getApplicationContext();appContext=c;long g=++generation;set(new State(mode,true,"","","",false,"",null,addressesBefore()));
        main.postDelayed(()->{if(g==generation&&state.starting)failed(g,"Android did not finish creating the private network. Retry.");},25000);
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
