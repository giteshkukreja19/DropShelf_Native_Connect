package com.boski.dropshelf.share;

import android.app.*;
import android.os.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.net.nsd.*;
import android.provider.OpenableColumns;
import android.security.keystore.*;
import android.util.Base64;
import android.view.View;
import android.widget.*;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import org.json.*;
import javax.net.ssl.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.security.*;
import java.security.cert.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private final ClipboardHistory clipboardHistory=new ClipboardHistory();
    private boolean historyEnabled=false;
    private String historyOwner="";
    private String historyScope(){Peer p=peer;return p!=null&&p.permanent&&!revoked(p)?AutoClipboard.identity(p):"";}
    private void rememberSharedText(String scope,String text){if(historyEnabled&&visible&&!destroyed&&scope.equals(historyOwner)&&scope.equals(historyScope()))clipboardHistory.save(scope,text);}
    private void clipboardHistoryDialog(){
        String scope=historyScope();if(!scope.equals(historyOwner)){historyEnabled=false;clipboardHistory.clear();}if(scope.isEmpty()){clipboardHistory.clear();message("Pair a trusted Mac first");return;}
        if(!historyEnabled){new AlertDialog.Builder(this).setTitle("Enable clipboard history?").setMessage("Only text you explicitly save or send from this screen is kept in memory. Up to 20 entries; cleared when this activity closes or the trusted Mac changes. Avoid saving passwords or private text.").setNegativeButton("Cancel",null).setPositiveButton("Enable",(d,w)->{if(scope.equals(historyScope())){historyOwner=scope;historyEnabled=true;clipboardHistoryDialog();}}).show();return;}
        List<String> entries=clipboardHistory.entries(scope);ArrayList<String> labels=new ArrayList<>();labels.add("Save current clipboard");labels.add("Clear and turn off history");for(String text:entries){String line=text.replace('\n',' ').replace('\r',' ');labels.add(line.length()>100?line.substring(0,100)+"…":line);}
        new AlertDialog.Builder(this).setTitle("Clipboard history · this session").setItems(labels.toArray(new String[0]),(d,w)->{if(!scope.equals(historyScope())||!historyEnabled||!visible)return;if(w==0){String text=null;try{text=ClipboardSync.readFocused(this);}catch(RuntimeException ignored){}if(!clipboardHistory.save(scope,text))message("No eligible clipboard text");else message("Saved to this session");}else if(w==1){historyEnabled=false;clipboardHistory.clear();message("Clipboard history cleared");}else{String text=entries.get(w-2);new AlertDialog.Builder(this).setTitle("Reuse saved text").setMessage(text.length()>500?text.substring(0,500)+"…":text).setNegativeButton("Cancel",null).setNeutralButton("Copy",(dialog,n)->{if(scope.equals(historyScope())&&historyEnabled&&visible&&ClipboardSync.apply(this,text))message("Copied");}).setPositiveButton("Use in composer",(dialog,n)->{if(scope.equals(historyScope())&&historyEnabled&&visible){showPage(0);textComposer.setVisibility(View.VISIBLE);textInput.setText(text);}}).show();}}).setNegativeButton("Close",null).show();
    }
    private void handoffLink(){String scope=historyScope();java.net.URI link=ClipboardHistory.link(textInput.getText().toString());if(scope.isEmpty()||link==null){message("Enter an HTTPS link and pair a trusted Mac");return;}String text=link.toString();new AlertDialog.Builder(this).setTitle("Send link to your Mac?").setMessage(text).setNegativeButton("Cancel",null).setPositiveButton("Send link",(d,w)->{if(scope.equals(historyScope())&&visible)sendText(text);}).show();}
    private void openHandoffLink(String text){java.net.URI link=ClipboardHistory.link(text);if(link==null){message("This text is not a supported HTTPS link");return;}new AlertDialog.Builder(this).setTitle("Open received link?").setMessage(link.toString()).setNegativeButton("Cancel",null).setPositiveButton("Open",(d,w)->{try{Intent i=new Intent(Intent.ACTION_VIEW,Uri.parse(link.toString()));i.addCategory(Intent.CATEGORY_BROWSABLE);startActivity(i);}catch(RuntimeException e){message("No browser available");}}).show();}
    private static final int CHUNK=4*1024*1024, PICK=7, SAVE=8, PICK_FOLDER=92, PICK_REMOTE=93, PICK_REMOTE_TREE=94;
    private static ScheduledThreadPoolExecutor scheduler(){ScheduledThreadPoolExecutor e=new ScheduledThreadPoolExecutor(1);e.setRemoveOnCancelPolicy(true);return e;}
    private final ScheduledExecutorService worker=scheduler();
    private final ExecutorService routeWorker=Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService heartbeatWorker=scheduler();
    private ScheduledFuture<?> heartbeatPoll; // main-thread owned
    private void reconcileHeartbeat(boolean immediate){
        if(peer==null||forgettingPeer!=null||!UiWorkPolicy.heartbeatNeeded(destroyed,visible,working)){if(heartbeatPoll!=null){heartbeatPoll.cancel(false);heartbeatPoll=null;}return;}
        if(heartbeatPoll==null||heartbeatPoll.isDone()){heartbeatPoll=heartbeatWorker.scheduleWithFixedDelay(()->{try{heartbeat();}finally{if(!visible&&!working)uiHandler.post(()->reconcileHeartbeat(false));}},0,UiWorkPolicy.heartbeatTickMillis(),TimeUnit.MILLISECONDS);}
        else if(immediate)heartbeatWorker.execute(this::heartbeat);
    }
    private volatile long lastHeartbeat=0;
    private long lastUiHeartbeatAttempt=-1; // heartbeat worker only
    private volatile boolean authRejected=false;
    // Only explicit Forget or a pinned engine's definitive expired/revoked response invalidates pairing.
    static boolean revoked(Peer p){return p!=null&&PairingGuard.revoked(p.guardKey);}
    static synchronized boolean invalidateCredential(Context c,Peer p){
        if(p==null||p.token.isEmpty())return false;
        try{Peer saved=load(c);if(saved!=null&&!saved.guardKey.equals(p.guardKey))return false;}catch(Exception e){return false;}
        PairingGuard.revoke(p.guardKey);
        if(!prefs(c).edit().remove("peer").putString("forgetOwner24",p.guardKey).remove("remotePauseOwner19").remove("remotePause19").remove(BluetoothOfflineRoute.PREF).remove(BluetoothOfflineRoute.TARGET).putBoolean("backgroundEnabled",false).putBoolean("directRequired",false).putBoolean("pause31",false).putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).putBoolean("pairRevoked39",true).commit())android.util.Log.e("DropShelfConnect","Could not persist revoked pairing; blocked for this process");
        return true;
    }
    static boolean definitiveRevocation(Peer p,DirectTransport.Reply r){
        if(p==null||p.token.isEmpty()||r.status!=401||r.body==null||r.body.length>4096)return false;
        try{return ForgetPolicy.definitive(r.status,new JSONObject(new String(r.body,java.nio.charset.StandardCharsets.UTF_8)).optString("error"));}catch(Exception ignored){return false;}
    }
    static boolean forgetPending(Context c,Peer p){return p!=null&&!p.guardKey.isEmpty()&&p.guardKey.equals(prefs(c).getString("forgetOwner24",""));}
    private void handleRejection(Peer p,DirectTransport.Reply r){
        Peer current=peer;if(current==null||!current.guardKey.equals(p.guardKey)||revoked(p))return;
        if(definitiveRevocation(p,r)){android.util.Log.i("DropShelfConnect","Pinned engine confirmed pairing expired or revoked");ConnectionService.endPairing(this,p);runOnUiThread(this::clearRejectedPeer);}
        else if(r.status==401){android.util.Log.w("DropShelfConnect","Unclassified authentication rejection; credential retained");refreshOnUi();}
    }
    private void syncAuthRecovery(){Peer p=peer;boolean rejected=p!=null&&PairingRecovery.rejected(p.guardKey);if(rejected!=authRejected){authRejected=rejected;if(rejected){connected=false;lastHeartbeat=0;}refreshControls();}}
    private void clearRejectedPeer(){
        if(!revoked(peer))return;
        peer=null;reconcileHeartbeat(false);if(offlineBluetoothSwitch!=null)offlineBluetoothSwitch.setChecked(false);supportsTransferCancel=false;supportsRemoteFiles=false;clearRemoteGrant();authRejected=false;connected=false;lastHeartbeat=0;failedHeartbeats=0;offerCount=0;routeLabel="";directRequested=false;if(fileConfirmation!=null)fileConfirmation.dismiss();
        closeDirectConnections();invalidateRoute();stopDiscovery();syncBackgroundSwitch(false);disableAutomaticClipboard();
        ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),false,SystemClock.elapsedRealtime());
        message("Pairing ended · pair again to connect");
    }
    private static synchronized boolean beginForget(Context c,Peer target){
        try{Peer saved=load(c);if(saved!=null&&!saved.guardKey.equals(target.guardKey))return false;}catch(Exception e){return false;}
        return prefs(c).edit().remove("peer").putBoolean("pairRevoked39",true).putString("forgetOwner24",target.guardKey).putBoolean("backgroundEnabled",false).putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).commit();
    }
    private volatile Peer forgettingPeer;
    private void finishForget(Peer target,boolean remote){
        if(forgettingPeer!=target)return;
        ConnectionService.endPairing(this,target);
        forgettingPeer=null;working=false;ConnectionService.uiBusy=false;
        clearRejectedPeer();reconcileHeartbeat(false);
        if(!destroyed)message(remote?"Device forgotten on both devices":"Device forgotten locally · no reconnect. Remove on Mac if still listed.");
    }
    private void forgetMac(){
        Peer target=peer;if(target==null||working||ConnectionService.receiving||ConnectionService.returning)return;
        // Durable local intent first. A process death cannot reload the old credential.
        if(!beginForget(this,target)) {message("Could not save Forget; try again");return;}
        forgettingPeer=target;working=true;ConnectionService.uiBusy=true;
        boolean online=connected;Route candidate=null;
        if(online&&"Bluetooth".equals(routeLabel)&&BluetoothOfflineRoute.controlChannelOpen())candidate=new Route(null,"Bluetooth");
        else if(online&&!ConnectionPolicy.paused()){synchronized(this){if(cachedRoute!=null&&cachedRouteKey.startsWith(target.guardKey+"|")&&cachedRoute.network!=null&&TransferRoutePolicy.localLan(cachedRoute.label)&&cachedRoute.label.equals(routeLabel))candidate=cachedRoute;}}
        connected=false;lastHeartbeat=0;stopDiscovery();reconcileHeartbeat(false);refreshControls();
        final Route existing=candidate;
        if(existing==null){finishForget(target,false);return;}
        // At most one attempt over an existing route. No discovery or retry loop.
        uiHandler.postDelayed(()->finishForget(target,false),ForgetPolicy.REMOTE_DEADLINE_MS);
        worker.execute(()->{boolean confirmed=false;try{if(forgettingPeer==target&&!revoked(target)){
            byte[] result=requestOnRoute(target,existing,"POST","/v1/unpair",new byte[]{123,125},2,"application/json");
            confirmed=new JSONObject(new String(result,java.nio.charset.StandardCharsets.UTF_8)).optBoolean("ok");
        }}catch(Exception ignored){}final boolean remote=confirmed||revoked(target);runOnUiThread(()->finishForget(target,remote));});
    }
    private boolean credentialReadFailed=false;
    private boolean syncingBackgroundSwitch=false;
    private boolean backgroundStartPending=false;
    private volatile int failedHeartbeats=0;
    private CompoundButton backgroundSwitch;
    private static final int BACKGROUND_PERMISSION=83;
    private volatile boolean vpnAllowed=false, autoCopyText=false;
    private volatile String routeLabel="";
    private static final int OFFLINE_BLUETOOTH_PERMISSION=732;
    private static final int QR_BLUETOOTH_PERMISSION=1732; private String pendingPairQr;
    private android.widget.Switch offlineBluetoothSwitch;
    private TextView bluetoothWaitHome, bluetoothWaitRoute;
    private PreviewButton bluetoothRefreshHome, bluetoothRefreshRoute, bluetoothStopHome, bluetoothStopRoute;
    private long lastManualBluetoothRefresh;
    private boolean connectionIdle(){return peer!=null&&!revoked(peer)&&!ConnectionPolicy.paused()&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&!destroyed;}
    private boolean bluetoothRefreshAllowed(){return connectionIdle();}
    private boolean lanRecoveryAllowed(){return connectionIdle()&&!directRequested&&visible&&(!connected||"Bluetooth".equals(routeLabel));}
    private synchronized void clearRouteCacheForRetry(){Peer p=peer;if(p!=null)AceRouteHealth.SHARED.refresh(p.guardKey);invalidateRoute();}
    private void refreshBluetoothConnection(){
        if(!connectionIdle())return;
        long now=SystemClock.elapsedRealtime();if(now-lastManualBluetoothRefresh<1500)return;lastManualBluetoothRefresh=now;
        if(directRequested){retryDirectConnection();return;}
        clearRouteCacheForRetry();
        boolean bluetoothReady=BluetoothOfflineRoute.eligible(this,peer)&&BluetoothOfflineRoute.retryDiscovery();
        nextUiBeat=0;lastDiscoveryRetry=now;stopDiscovery();discover();reconcileHeartbeat(true);ConnectionService.kick();
        message(bluetoothReady?"Retrying available routes · Wi-Fi preferred":"Refreshing Wi-Fi · existing Bluetooth attempt may continue");renderBluetoothWait();
    }
    private void retryDirectConnection(){
        if(!connectionIdle()||!directRequested)return;
        DirectSession.State ds=DirectSession.get();
        if(ds.starting){message("Private Wi-Fi is starting · please wait");return;}
        if(ds.ready()){
            clearRouteCacheForRetry();nextUiBeat=0;
            if(!connected){DirectSession.retryOffer(peer);directDiscoveryAt=SystemClock.elapsedRealtime()-3500L;discoverDirect();}
            reconcileHeartbeat(true);ConnectionService.kick();
            message(connected?"Verifying Direct Wi-Fi":"Checking private Wi-Fi · see connection status");return;
        }
        String mode="p2p".equals(ds.mode)?"p2p":"hotspot";
        exitDirectMode();startPrivateNetwork(mode,"p2p".equals(mode)?P2P_PERMISSION:HOTSPOT_PERMISSION);
    }
    private void stopBluetoothWait(){if(bluetoothRefreshAllowed()&&!connected&&!directRequested&&BluetoothOfflineRoute.eligible(this,peer)&&offlineBluetoothSwitch!=null){offlineBluetoothSwitch.setChecked(false);message("Bluetooth waiting stopped · Wi-Fi remains available");renderBluetoothWait();}}
    private void renderBluetoothWait(){
        boolean eligible=BluetoothOfflineRoute.eligible(this,peer);
        boolean refresh=bluetoothRefreshAllowed(),stop=refresh&&!connected&&!directRequested&&eligible;
        String detail=ConnectionPolicy.paused()?"Connection paused · resume to retry":connected?"Connected · "+routeLabel:directRequested?"Waiting for Direct Wi-Fi · open network details":eligible?BluetoothOfflineRoute.discoveryStatus():"Waiting for local Wi-Fi";
        for(TextView v:new TextView[]{bluetoothWaitHome,bluetoothWaitRoute})if(v!=null){v.setVisibility(peer!=null&&!revoked(peer)&&!ConnectionPolicy.paused()&&!connected&&!directRequested?View.VISIBLE:View.GONE);if(!detail.contentEquals(v.getText()))v.setText(detail);}
        for(PreviewButton v:new PreviewButton[]{bluetoothRefreshHome,bluetoothRefreshRoute})if(v!=null){v.setVisibility(peer!=null&&!ConnectionPolicy.paused()&&(v==bluetoothRefreshRoute||!connected)?View.VISIBLE:View.GONE);v.setEnabled(refresh);v.setText(directRequested?"Retry Direct Wi-Fi":connected?"Refresh connection":"Retry connection");}
        for(PreviewButton v:new PreviewButton[]{bluetoothStopHome,bluetoothStopRoute})if(v!=null){v.setVisibility(v==bluetoothStopRoute&&eligible&&!connected&&!directRequested?View.VISIBLE:View.GONE);v.setEnabled(stop);}
    }
    private volatile boolean directRequested=false;
    private final ThreadLocal<DirectTransport> directConnections=new ThreadLocal<>();
    private final Set<DirectTransport> openDirect=Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<DirectTransport,Boolean>());
    private volatile long directDiscoveryAt=0;
    private final java.util.concurrent.atomic.AtomicBoolean directDiscoveryBusy=new java.util.concurrent.atomic.AtomicBoolean();
    private PreviewButton directButton,networkDetailsButton, directRetryButton, routeChoiceButton;
    private TextView networkState;
    private String networkName="",networkPassword="",networkSecurity="",networkProblem="";
    private boolean networkHidden=false;
    private DirectSession.State renderedDirect;
    private static final int P2P_PERMISSION=84;
    private boolean directReady(){return DirectSession.get().ready();}
    private void syncDirectSession(){
        DirectSession.State ds=DirectSession.get();if(renderedDirect==ds)return;boolean wasDirect=renderedDirect!=null&&renderedDirect.requested();renderedDirect=ds;if(wasDirect&&!ds.requested()){directRequested=false;connected=false;lastHeartbeat=0;routeLabel="";closeDirectConnections();if(visible)discover();}
        networkName=ds.ssid;networkPassword=ds.password;networkSecurity=ds.security;networkHidden=ds.hidden;networkProblem=ds.error;
        if(ds.requested())directRequested=true;
        if(!ds.ready()&&directRequested){connected=false;lastHeartbeat=0;}
        invalidateRoute();refreshControls();
        if(ds.ready()&&visible){directDiscoveryAt=SystemClock.elapsedRealtime()-3500L;nextUiBeat=0;discoverDirect();reconcileHeartbeat(true);ConnectionService.kick();}
    }
    private TextView hotspotDetail;
    private static final int HOTSPOT_PERMISSION=82;
    private volatile Peer peer;
    private volatile boolean visible=false, working=false;
    private TextView status, offersLabel; private EditText code; private LinearLayout downloads;
    private View send; private PreviewButton receive; private EditText textInput; private CompoundButton autoReceive; private volatile boolean autoReceiveEnabled=true;
    private File export;
    private AlertDialog fileConfirmation;
    private NsdManager nsd; private volatile NsdManager.DiscoveryListener discovery;
    private final java.util.concurrent.atomic.AtomicLong discoveryGeneration=new java.util.concurrent.atomic.AtomicLong();
    private long lastDiscoveryRetry=0; private volatile long nextAutoReceive=0;
    private File inbox, parts;
    static final class Peer {
        final String host,pin,token,service,guardKey; final int port; final boolean permanent;
        Peer(String h,int p,String f,String t,String s,boolean b){host=h;port=p;pin=f;token=t;service=s;permanent=b;guardKey=PairingGuard.fingerprint(t);}
        JSONObject json() throws JSONException {return new JSONObject().put("host",host).put("port",port).put("pin",pin).put("token",token).put("service",service).put("permanent",permanent);}
        static Peer read(JSONObject j)throws JSONException{return new Peer(j.getString("host"),j.getInt("port"),j.getString("pin"),j.getString("token"),j.getString("service"),j.getBoolean("permanent"));}
    }
    private LinearLayout pairingCard, actionsCard, inboxCard;
    private TextView connectionTitle, connectionDetail;
    private PreviewButton scanButton, pairButton, forgetButton, sendTextButton, pasteButton;
    private ProgressBar activityBar;
    private volatile boolean connected=false;
    private int offerCount=0;
    private volatile boolean destroyed=false;
    private LinearLayout[] pages=new LinearLayout[5];
    private ScrollView[] pageScrolls=new ScrollView[5];
    private LinearLayout nav;
    private TextView historyCount, deviceTitle, deviceDetail;
    private PreviewButton devicePairShortcut, heroManage, workspacePause;
    private View quickText;
    private PreviewButton quickPaste;
    private TextView heroStatus, transferHeadline, fileShareStatus, workspaceRoute, receiveState, receiveHint;
    private View receivePair, receiveManage, incomingShortcut, transferPanel;
    private FileShareGate renderedFileGate;
    private boolean renderedQueuePresent;
    private PreviewButton cancelSendButton, pauseQueueButton, resumeQueueButton, folderButton, discardQueueButton;
    private volatile boolean pauseSendRequested=false;
    // These grants are intentionally memory-only, limited to the current Activity.
    private PreviewButton remotePublishButton, remoteCheckButton, remoteRevokeButton, remoteTreeButton;
    private volatile boolean supportsRemotePreview;
    private TextView remoteStatus;
    private final Map<String,Uri> remoteFiles=new LinkedHashMap<>();
    private final Map<String,String> remoteNames=new LinkedHashMap<>();
    private volatile boolean supportsRemoteFiles=false;
    private Peer remotePickerPeer;
    private String remoteGrant="";
    private Peer remotePeer;
    private long remoteDeadline;
    private boolean remoteBusy;
    private boolean remoteAllowed(){return supportsRemoteFiles&&peer!=null&&peer.permanent&&connected&&!authRejected&&!revoked(peer)&&!ConnectionPolicy.paused()&&!working&&!ConnectionService.receiving&&!ConnectionService.returning;}
    private boolean sameRemotePeer(Peer p){return p!=null&&peer!=null&&p.token.equals(peer.token)&&p.pin.equals(peer.pin)&&p.service.equals(peer.service)&&!revoked(peer);}
    private void clearRemoteGrant(){remoteFiles.clear();remoteNames.clear();remoteGrant="";remotePeer=null;remoteDeadline=0;}
    private boolean remoteLive(){return supportsRemoteFiles&&!remoteGrant.isEmpty()&&sameRemotePeer(remotePeer)&&SystemClock.elapsedRealtime()<remoteDeadline&&!ConnectionPolicy.paused();}
    private void updateRemoteControls(){if(remotePublishButton==null)return;if(!remoteLive())clearRemoteGrant();boolean live=remoteLive();remotePublishButton.setEnabled(remoteAllowed()&&!remoteBusy&&!live);if(remoteTreeButton!=null)remoteTreeButton.setEnabled(supportsRemotePreview&&remoteAllowed()&&!remoteBusy&&!live);remoteCheckButton.setEnabled(remoteAllowed()&&live&&!remoteBusy&&!OutgoingQueue.exists(queueDir()));remoteRevokeButton.setEnabled(live&&!remoteBusy);remoteStatus.setText(!supportsRemoteFiles?"Requires a compatible engine":live?remoteFiles.size()+" selected file(s) · temporary access":"No active browsing permission");}
    private void chooseRemoteFiles(){if(!remoteAllowed()||remoteBusy||remoteLive())return;Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);remotePickerPeer=peer;startActivityForResult(i,PICK_REMOTE);}
    private void confirmRemoteFiles(Intent data){
        Set<Uri> unique=new LinkedHashSet<>();if(data.getClipData()!=null){for(int k=0;k<data.getClipData().getItemCount()&&k<=50;k++)unique.add(data.getClipData().getItemAt(k).getUri());if(data.getClipData().getItemCount()>50){message("Select at most 50 files");return;}}else if(data.getData()!=null)unique.add(data.getData());
        unique.removeIf(u->u==null||!"content".equals(u.getScheme()));if(unique.isEmpty()||unique.size()>50||!remoteAllowed()||remoteLive()||remoteBusy)return;
        final Peer target=remotePickerPeer;remotePickerPeer=null;if(!sameRemotePeer(target))return;final List<Uri> selected=new ArrayList<>(unique);
        new AlertDialog.Builder(this).setTitle("Allow Mac to browse selected files?").setMessage("Names, sizes, media types and up to 12 small media previews for these "+selected.size()+" files will be shared for five minutes. Each download requires your approval. No storage-wide permission is granted.").setNegativeButton("Cancel",null).setPositiveButton("Allow",(d,w)->publishRemoteFiles(target,selected)).show();
    }
    private void chooseRemoteTree(){if(!supportsRemotePreview||!remoteAllowed()||remoteBusy||remoteLive())return;Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);remotePickerPeer=peer;startActivityForResult(i,PICK_REMOTE_TREE);}
    private void confirmRemoteTree(Uri tree){final Peer target=remotePickerPeer;remotePickerPeer=null;if(tree==null||!android.provider.DocumentsContract.isTreeUri(tree)||!sameRemotePeer(target)||!remoteAllowed()||remoteLive()||remoteBusy)return;
        new AlertDialog.Builder(this).setTitle("Allow temporary folder browsing?").setMessage("Share names, subfolder labels and up to 12 small previews from this selected folder for five minutes. Maximum 50 files and four folder levels. Each download requires approval.").setNegativeButton("Cancel",null).setPositiveButton("Allow",(d,w)->publishRemoteFiles(target,null,tree)).show();}
    private void publishRemoteFiles(Peer target,List<Uri> selected){publishRemoteFiles(target,selected,null);}
    private void publishRemoteFiles(Peer target,List<Uri> selected,Uri tree){
        if(!remoteAllowed()||!sameRemotePeer(target)||remoteLive()||remoteBusy)return;remoteBusy=true;updateRemoteControls();
        worker.execute(()->{try{Map<String,Uri> mapped=new LinkedHashMap<>();Map<String,String> names=new LinkedHashMap<>();JSONArray list=new JSONArray();JSONObject caps=json(current(target),"GET","/v1/ping",null);if(caps.optInt("remoteFilesAPI")!=1)throw new IOException("Remote browsing needs a compatible engine");boolean metadata=caps.optInt("remoteCatalogAPI")==1, previews=caps.optInt("remotePreviewAPI")==1; if(tree!=null&&!previews)throw new IOException("Folder browsing requires a compatible engine"); Map<Uri,String> chosen=new LinkedHashMap<>();if(tree!=null)chosen.putAll(RemotePreviewSource.tree(getContentResolver(),tree));else for(Uri u:selected)chosen.put(u,"");int previewCount=0;for(Map.Entry<Uri,String> choice:chosen.entrySet()){Uri u=choice.getKey();if(destroyed||!sameRemotePeer(target)||ConnectionPolicy.paused())throw new IOException("Browsing authorization changed");String key=id(),n=name(u).trim();if(n.isEmpty())n="File";while(n.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>180)n=n.substring(0,n.offsetByCodePoints(n.length(),-1));mapped.put(key,u);names.put(key,n);JSONObject entry=new JSONObject().put("id",key).put("name",n);if(metadata){try{String mime=getContentResolver().getType(u);if(mime!=null&&!mime.equals("application/octet-stream"))entry.put("media",mime.startsWith("image/")?"image":mime.startsWith("video/")?"video":"other");}catch(Exception ignored){}try(android.database.Cursor cursor=getContentResolver().query(u,new String[]{android.provider.OpenableColumns.SIZE},null,null,null)){if(cursor!=null&&cursor.moveToFirst()&&!cursor.isNull(0)&&cursor.getLong(0)>=0)entry.put("size",cursor.getLong(0));}catch(Exception ignored){}}if(previews){if(!choice.getValue().isEmpty())entry.put("folder",choice.getValue());if(previewCount<12&&("image".equals(entry.optString("media"))||"video".equals(entry.optString("media")))){String thumb=RemotePreviewSource.thumbnail(getContentResolver(),u);if(thumb!=null){entry.put("thumbnail",thumb);previewCount++;}}}list.put(entry);}if(destroyed||!sameRemotePeer(target)||ConnectionPolicy.paused())throw new IOException("Browsing authorization changed");
            JSONObject reply=json(current(target),"POST","/v1/remote-files/publish",new JSONObject().put("files",list));String grant=reply.getString("grant");if(!grant.matches("[a-f0-9]{32}"))throw new IOException("Invalid grant");
            runOnUiThread(()->{if(destroyed||!sameRemotePeer(target)||ConnectionPolicy.paused())return;remoteFiles.putAll(mapped);remoteNames.putAll(names);remotePeer=target;remoteGrant=grant;remoteDeadline=SystemClock.elapsedRealtime()+Math.min(300,Math.max(0,reply.optInt("expiresIn",0)))*1000L;message("Selected files available on Mac. Check requests to approve a download.");});
        }catch(Exception e){message("Could not enable browsing: "+e.getMessage());}finally{runOnUiThread(()->{remoteBusy=false;updateRemoteControls();});}});
    }
    private void revokeRemoteFiles(){if(remoteBusy||!remoteLive())return;final Peer target=remotePeer;final String grant=remoteGrant;clearRemoteGrant();remoteBusy=true;updateRemoteControls();worker.execute(()->{try{json(current(target),"POST","/v1/remote-files/revoke",new JSONObject().put("grant",grant));message("Browsing access revoked");}catch(Exception e){message("Access stopped locally · remote names expire within five minutes");}finally{runOnUiThread(()->{remoteBusy=false;updateRemoteControls();});}});}
    private void checkRemoteRequests(){if(remoteBusy||!remoteAllowed()||!remoteLive()||OutgoingQueue.exists(queueDir()))return;final Peer target=remotePeer;final String grant=remoteGrant;remoteBusy=true;updateRemoteControls();worker.execute(()->{try{JSONObject reply=json(current(target),"POST","/v1/remote-files/inbox",new JSONObject().put("grant",grant));JSONObject request=reply.optJSONObject("request");runOnUiThread(()->{if(destroyed||!visible||!remoteLive()||!grant.equals(remoteGrant))return;if(request==null){message("No pending download requests");return;}String file=request.optString("file"),requestID=request.optString("id");Uri uri=remoteFiles.get(file);if(uri==null||!requestID.matches("[a-f0-9]{32}"))return;new AlertDialog.Builder(this).setTitle("Approve Mac download?").setMessage("Send "+remoteNames.get(file)+" to your trusted Mac?").setNegativeButton("Deny",(d,w)->resolveRemoteRequest(target,grant,requestID,uri,false)).setPositiveButton("Send",(d,w)->resolveRemoteRequest(target,grant,requestID,uri,true)).show();});}catch(Exception e){message("Could not check requests: "+e.getMessage());}finally{runOnUiThread(()->{remoteBusy=false;updateRemoteControls();});}});}
    private void resolveRemoteRequest(Peer target,String grant,String request,Uri uri,boolean approve){if(remoteBusy||!remoteLive()||!grant.equals(remoteGrant)||!sameRemotePeer(target)||!remoteAllowed()||(approve&&OutgoingQueue.exists(queueDir())))return;remoteBusy=true;updateRemoteControls();worker.execute(()->{try{json(current(target),"POST","/v1/remote-files/resolve",new JSONObject().put("grant",grant).put("request",request).put("approve",approve));runOnUiThread(()->{if(destroyed)return;remoteBusy=false;if(approve&&visible&&remoteLive()&&grant.equals(remoteGrant)&&sameRemotePeer(target)&&remoteAllowed()&&!OutgoingQueue.exists(queueDir()))beginQueuedSend(Collections.singletonList(uri),null,false);else message(approve?"Request closed; select again if needed":"Download request denied");updateRemoteControls();});}catch(Exception e){message("Could not confirm request: "+e.getMessage());runOnUiThread(()->{remoteBusy=false;updateRemoteControls();});}});}

    private File queueDir(){return new File(getNoBackupFilesDir(),"OutgoingQueue");}
    private static String queueIdentity(Peer p)throws Exception{return hex(MessageDigest.getInstance("SHA-256").digest((p.pin+"\n"+p.token+"\n"+p.service).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
    private volatile boolean sendingFiles=false, cancelSendRequested=false, supportsTransferCancel=false;
    private LinearLayout textComposer;
    private LinearLayout navHost;
    private TextView[] navLabels=new TextView[5];
    private Icon[] navIcons=new Icon[5];
    private LinearLayout[] navItems=new LinearLayout[5];
    private int activePage=-1, historyLimit=20, historyFilter=0;
    private int settingsDetail=-1;
    private final LinearLayout[] settingsPanels=new LinearLayout[5];
    private LinearLayout settingsMenu;
    private TextView settingsHeading,settingsSubtitle;
    private PreviewButton settingsBack;
    private LinearLayout incomingGroup;
    private View connectionActions;
    private LinearLayout[] historyChips=new LinearLayout[3];
    private ConnectUi ui;
    @Override protected void attachBaseContext(Context base){
        int mode=prefs(base).getInt("appearance109",0);
        if(mode==1||mode==2){android.content.res.Configuration c=new android.content.res.Configuration(base.getResources().getConfiguration());c.uiMode=(c.uiMode&~android.content.res.Configuration.UI_MODE_NIGHT_MASK)|(mode==2?android.content.res.Configuration.UI_MODE_NIGHT_YES:android.content.res.Configuration.UI_MODE_NIGHT_NO);base=base.createConfigurationContext(c);}
        super.attachBaseContext(base);
    }
    private void chooseAppearance(int mode){
        if(prefs(this).getInt("appearance109",0)==mode)return;
        if(working||ConnectionService.receiving||ConnectionService.returning||directRequested||fileConfirmation!=null||backgroundStartPending){message("Finish the current connection or transfer before changing appearance");return;}
        prefs(this).edit().putInt("appearance109",mode).apply();recreate();
    }
    private LinearLayout chip(LinearLayout row,String name,boolean selected,View.OnClickListener callback){
        int unselected=color(row==historyFilterRow?R.color.ds_card:R.color.ds_control);
        LinearLayout b=ui.chip(name,selected,color(selected?R.color.ds_on_accent:R.color.ds_text),selected?color(R.color.ds_accent):unselected,()->{});
        b.setOnClickListener(callback);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(row.getChildCount()>0)lp.setMarginStart(dp(7));row.addView(b,lp);return b;
    }
    private LinearLayout historyFilterRow;
    private void updateHistoryChips(){for(int i=0;i<historyChips.length;i++){LinearLayout b=historyChips[i];if(b==null)continue;boolean selected=i==historyFilter;ui.updateChip(b,selected,color(selected?R.color.ds_on_accent:R.color.ds_text),color(selected?R.color.ds_accent:R.color.ds_card));}}
    private void recordSent(String id,String name,long size){try{SentHistory.record(this,id,name,size);if(visible){uiHandler.removeCallbacks(sentHistoryRender);uiHandler.postDelayed(sentHistoryRender,200);}}catch(Exception e){android.util.Log.w("DropShelfConnect","Sent history unavailable",e);}}

    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private boolean previousBackgroundReceive=false;
    private TextView backgroundStatus, autoClipboardStatus;
    private android.widget.Switch autoClipboardSwitch;
    private boolean syncingAutoClipboardSwitch;
    private final Runnable backgroundUi=new Runnable(){public void run(){if(destroyed)return;if(visible){clearRejectedPeer();syncAuthRecovery();syncDirectSession();if(!working&&!ConnectionService.returning){Peer recovered=ConnectionService.currentPeer(peer);if(recovered!=peer){peer=recovered;connected=false;lastHeartbeat=0;nextUiBeat=0;invalidateRoute();refreshControls();}}}if(visible&&!backgroundStartPending&&backgroundSwitch!=null&&backgroundSwitch.isChecked()!=ConnectionService.active)syncBackgroundSwitch(ConnectionService.active);if(visible&&backgroundStatus!=null){String state=ConnectionService.active?(connected&&!authRejected&&!ConnectionPolicy.paused()&&ownUiConnection()?"Connected · "+routeLabel+" · app open":ConnectionService.status):"Background connection off";if(!autoReceiveEnabled)state+=" · Automatic receive off";if(!state.contentEquals(backgroundStatus.getText()))backgroundStatus.setText(state);}if(visible&&peer!=null&&!ConnectionPolicy.paused()&&!authRejected&&ConnectionService.recentSuccess(peer,directRequested,SystemClock.elapsedRealtime())&&(!directRequested||directReady())&&(!connected||AdaptiveRecovery.adoptNewerPresence(lastHeartbeat,ConnectionService.lastSuccess))){connected=true;lastHeartbeat=ConnectionService.lastSuccess;routeLabel=ConnectionService.lastRoute;refreshControls();}if(visible&&previousBackgroundReceive!=ConnectionService.receiving){previousBackgroundReceive=ConnectionService.receiving;refreshControls();refreshDownloads();}if(visible){boolean queueNow=OutgoingQueue.exists(queueDir());if(queueNow!=renderedQueuePresent||fileShareGate(queueNow)!=renderedFileGate)refreshControls();renderBluetoothWait();if(directRequested)renderNetworkControls();if(activePage==2)refreshAutoClipboardStatus();if(lastLocalPause!=ConnectionPolicy.localPaused){lastLocalPause=ConnectionPolicy.localPaused;nextUiBeat=0;reconcileHeartbeat(true);}if(lastUiPaused!=ConnectionPolicy.paused()){lastUiPaused=ConnectionPolicy.paused();if(lastUiPaused){connected=false;stopDiscovery();}refreshControls();}if(connected&&!working&&!ConnectionService.receiving&&ClientSafety.stalePresence(SystemClock.elapsedRealtime(),Math.max(lastHeartbeat,ConnectionService.recentSuccess(peer,directRequested,SystemClock.elapsedRealtime())?ConnectionService.lastSuccess:0),false,ConnectionPolicy.paused())){connected=false;nextUiBeat=0;refreshControls();}if(directRequested&&!connected)discoverDirect();else if(lanRecoveryAllowed()&&SystemClock.elapsedRealtime()-lastDiscoveryRetry>=ForgetPolicy.discoveryInterval(failedHeartbeats)){lastDiscoveryRetry=SystemClock.elapsedRealtime();stopDiscovery();discover();}uiHandler.postDelayed(this,UiWorkPolicy.uiDelay(peer!=null,ConnectionPolicy.paused(),working||ConnectionService.receiving||ConnectionService.returning));}}};
    private PreviewButton pauseButton, idleButton; private volatile long nextUiBeat; private boolean lastUiPaused,lastLocalPause;
    private EditText historySearch;
    private ArrayList<File> historySnapshot=new ArrayList<>();
    private Map<File,HistoryIndex.Entry> historyMetadata=Collections.emptyMap();
    private final ExecutorService historyWorker=Executors.newSingleThreadExecutor();
    private boolean historyScanning, historyDirty;
    private java.util.concurrent.atomic.AtomicBoolean historyCancellation; // main-thread owned; worker reads flag
    private long historyGeneration;
    private boolean historyLoaded;
    private final java.text.DateFormat historyDateFormat=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT);
    private void releaseHistory(){if(historyCancellation!=null)historyCancellation.set(true);historyGeneration++;historyDirty=false;historyLoaded=false;historySnapshot.clear();historyMetadata=Collections.emptyMap();downloads.removeAllViews();}
    private ScheduledFuture<?> offerPoll;
    private final Runnable sentHistoryRender=()->{if(!destroyed&&visible&&activePage==1&&historyLoaded)renderHistory();};
    private final Runnable historySearchRender=()->{if(!destroyed&&visible&&activePage==1&&historyLoaded)renderHistory();};

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui=new ConnectUi(this,isDark());
        inbox=new File(getFilesDir(),"Received"); parts=new File(getFilesDir(),"Partial");
        inbox.mkdirs(); parts.mkdirs();
        ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),getPreferences(MODE_PRIVATE).getBoolean("pause31",false),SystemClock.elapsedRealtime());
        try { peer=load(this); restoreRemotePause(this,peer); } catch(Exception e) { peer=null; credentialReadFailed=true; android.util.Log.e("DropShelfConnect","Stored credential could not be opened",e); }
        DirectSession.stop();directRequested=false;
        if(!directRequested&&getPreferences(MODE_PRIVATE).getBoolean("directRequired",false)){
            getPreferences(MODE_PRIVATE).edit().putBoolean("directRequired",false).apply();
            android.util.Log.i("DropShelfConnect","Previous private network ended; Automatic connection restored");
        }
        vpnAllowed=getPreferences(MODE_PRIVATE).getBoolean("vpnAllowed",false); autoCopyText=getPreferences(MODE_PRIVATE).getBoolean("autoCopyText",false);
        LinearLayout shell=new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(color(R.color.ds_background)); shell.setClipChildren(true); shell.setClipToPadding(true);
        getWindow().setStatusBarColor(color(R.color.ds_background));getWindow().setNavigationBarColor(color(R.color.ds_card));getWindow().getDecorView().setSystemUiVisibility(isDark()?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        setContentView(shell);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        status=new TextView(this); status.setTextSize(13);status.setTextColor(color(R.color.ds_secondary));status.setIncludeFontPadding(false);status.setLineSpacing(dp(3),1);status.setPadding(0,dp(7),0,0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setMaxLines(3); status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Transfer status").setMessage(status.getText()).setPositiveButton("OK",null).show());
        activityBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        activityBar.setIndeterminate(true); activityBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(color(R.color.ds_accent)));activityBar.setProgressTintList(android.content.res.ColorStateList.valueOf(color(R.color.ds_accent)));
        activityBar.setVisibility(View.GONE);
        navHost=new LinearLayout(this); navHost.setOrientation(LinearLayout.VERTICAL); shell.addView(navHost,new LinearLayout.LayoutParams(-1,0,1));
        // A compact app bar; no decorative dashboard or marketing header.
        LinearLayout workspace=previewRow();workspace.setPadding(dp(20),dp(8),dp(16),dp(6));workspace.setBaselineAligned(false);workspace.setMinimumHeight(dp(48));
        TextView brand=label(workspace,"DropShelf Connect",20,true,R.color.ds_text);brand.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));brand.setSingleLine(true);brand.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView buildLabel=label(workspace,"v"+installedVersionName(),11,false,R.color.ds_secondary);buildLabel.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));buildLabel.setSingleLine(true);buildLabel.setPadding(dp(8),0,0,0);
        navHost.addView(workspace,new LinearLayout.LayoutParams(-1,-2));
        android.widget.FrameLayout content=new android.widget.FrameLayout(this); navHost.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        for(int i=0;i<5;i++){
            ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);pageScrolls[i]=scroll;
            LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setPadding(dp(20),dp(8),dp(20),dp(24));
            page.setFocusableInTouchMode(true);page.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            scroll.addView(page,new ScrollView.LayoutParams(-1,-2,android.view.Gravity.TOP|android.view.Gravity.CENTER_HORIZONTAL));pages[i]=page;
            String[] headings={"Send","Activity","Settings","Devices","Receive"};
            String[] subtitles={"Choose your Mac and what to share.","Sent and received files","Preferences and privacy","Manage your trusted Mac","Receive from your paired Mac."};
            TextView heading=label(page,headings[i],32,true,R.color.ds_text);heading.setPadding(0,dp(4),0,dp(3));if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
            TextView sub=label(page,subtitles[i],14,false,R.color.ds_secondary);sub.setPadding(0,0,0,dp(10));if(i==2){settingsHeading=heading;settingsSubtitle=sub;}
            content.addView(scroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        }
        LinearLayout root=pages[0];
        previewSection(root,"Your device");
        LinearLayout device=card(root);device.setBackground(rounded(color(R.color.ds_card),24,true));device.setPadding(dp(16),dp(16),dp(16),dp(12));
        LinearLayout heroTop=previewRow();device.addView(heroTop,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout macIcon=new LinearLayout(this);macIcon.setGravity(android.view.Gravity.CENTER);macIcon.setBackground(shape(color(R.color.ds_nav_selected),50));macIcon.addView(previewIcon("mac",34));heroTop.addView(macIcon,new LinearLayout.LayoutParams(dp(64),dp(64)));previewSpace(heroTop,14);
        LinearLayout deviceWords=new LinearLayout(this);deviceWords.setOrientation(LinearLayout.VERTICAL);heroTop.addView(deviceWords,new LinearLayout.LayoutParams(0,-2,1));
        connectionTitle=label(deviceWords,"Your Mac",19,true,R.color.ds_text);
        heroStatus=label(deviceWords,"",14,true,R.color.ds_secondary);heroStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        workspaceRoute=label(deviceWords,"",12,false,R.color.ds_secondary);
        connectionDetail=label(device,"",13,false,R.color.ds_secondary);connectionDetail.setPadding(0,dp(8),0,dp(4));
        bluetoothWaitHome=label(device,"",12,false,R.color.ds_secondary);bluetoothWaitHome.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout heroActions=previewRow();if(getResources().getConfiguration().fontScale>1.2f||getResources().getConfiguration().screenWidthDp<360)heroActions.setOrientation(LinearLayout.VERTICAL);device.addView(heroActions,new LinearLayout.LayoutParams(-1,-2));
        workspacePause=button(heroActions,"Disconnect",v->togglePause());
        bluetoothRefreshHome=button(heroActions,"Retry",v->refreshBluetoothConnection());
        heroManage=quietAction(device,"Manage device",v->showPage(3));connectionActions=heroActions;
        bluetoothStopHome=quietAction(device,"Stop Bluetooth retry",v->stopBluetoothWait());
        pairingCard=card(root);sectionTitle(pairingCard,"Connect a Mac");
        label(pairingCard,"Open Connect on Mac and scan its QR code.",14,false,R.color.ds_secondary);
        scanButton=action(pairingCard,"Scan QR code",true,v->scan());buttonIcon(scanButton,R.drawable.ds_qr);
        LinearLayout manualPair=new LinearLayout(this);manualPair.setOrientation(LinearLayout.VERTICAL);manualPair.setVisibility(View.GONE);
        quietAction(pairingCard,"Enter a short code instead",v->{boolean show=manualPair.getVisibility()!=View.VISIBLE;manualPair.setVisibility(show?View.VISIBLE:View.GONE);((PreviewButton)v).setText(show?"Hide manual entry":"Enter a short code instead");});
        pairingCard.addView(manualPair,new LinearLayout.LayoutParams(-1,-2));
        label(manualPair,"Use the same local Wi-Fi network for manual codes.",12,false,R.color.ds_secondary);
        code=field(manualPair,"12-character pairing code",true);pairButton=button(manualPair,"Connect",v->pair(code.getText().toString().trim()));
        previewSection(root,"Choose content");actionsCard=section(root);actionsCard.setPadding(0,dp(4),0,0);
        send=action(actionsCard,"Send files",true,v->openFileShare(false));buttonIcon((PreviewButton)send,R.drawable.ds_send);send.setMinimumHeight(dp(76));
        LinearLayout quick=previewRow();if(getResources().getConfiguration().fontScale>1.25f||getResources().getConfiguration().screenWidthDp<340)quick.setOrientation(LinearLayout.VERTICAL);actionsCard.addView(quick,new LinearLayout.LayoutParams(-1,-2));
        quickText=button(quick,"Text",v->openTextComposer(false));buttonIcon((PreviewButton)quickText,R.drawable.ds_clipboard);
        quickPaste=button(quick,"Clipboard",v->openTextComposer(true));buttonIcon(quickPaste,R.drawable.ds_clipboard);
        folderButton=button(actionsCard,"Folder (ZIP)",v->openFileShare(true));buttonIcon(folderButton,R.drawable.ds_archive);
        fileShareStatus=label(actionsCard,"",13,false,R.color.ds_secondary);fileShareStatus.setPadding(dp(4),dp(5),dp(4),0);fileShareStatus.setVisibility(View.GONE);
        LinearLayout remoteCard=card(pages[1]);remoteCard.setVisibility(View.GONE);sectionTitle(remoteCard,"Remote browsing");
        label(remoteCard,"Let your trusted Mac browse selected file names for five minutes. Approve each download on this phone. Requires a compatible engine.",13,false,R.color.ds_secondary);
        remoteStatus=label(remoteCard,"No active browsing permission",13,false,R.color.ds_secondary);
        remotePublishButton=button(remoteCard,"Choose files for Mac",v->chooseRemoteFiles());
        remoteTreeButton=button(remoteCard,"Choose folder for Mac",v->chooseRemoteTree());
        remoteCheckButton=button(remoteCard,"Check download requests",v->checkRemoteRequests());
        remoteRevokeButton=button(remoteCard,"Revoke browsing access",v->revokeRemoteFiles());
        button(remoteCard,"Close remote browsing",v->remoteCard.setVisibility(View.GONE));
        textComposer=new LinearLayout(this);textComposer.setOrientation(LinearLayout.VERTICAL);actionsCard.addView(textComposer,new LinearLayout.LayoutParams(-1,-2));textComposer.setVisibility(View.GONE);sectionTitle(textComposer,"Send a message");
        textInput=field(textComposer,"Message or URL",false);
        LinearLayout buttons=previewRow();textComposer.addView(buttons);
        pasteButton=action(buttons,"Paste",false,v->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE); ClipData clip=cm==null?null:cm.getPrimaryClip(); if(clip!=null&&clip.getItemCount()>0)textInput.setText(clip.getItemAt(0).coerceToText(this));else message("Clipboard is empty");});
        sendTextButton=action(buttons,"Send text",false,v->sendText(textInput.getText().toString()));buttonIcon(sendTextButton,R.drawable.ds_send);buttonIcon(pasteButton,R.drawable.ds_clipboard);
        button(textComposer,"Send HTTPS link",v->handoffLink());button(textComposer,"Clipboard history",v->clipboardHistoryDialog());
        quietAction(textComposer,"Close composer",v->closeComposer());
        LinearLayout activity=card(root);transferPanel=activity;transferHeadline=label(activity,"Transfer queue",17,true,R.color.ds_text);buttonIcon(quietAction(activity,"Transfer history",v->showPage(1)),R.drawable.ds_files);cancelSendButton=button(activity,"Cancel sending",v->{if(sendingFiles){cancelSendRequested=true;BluetoothOfflineRoute.abort();message("Stopping after current network operation…");}});cancelSendButton.setVisibility(View.GONE);
        pauseQueueButton=button(activity,"Pause sending",v->{pauseSendRequested=true;message("Pausing after current network operation…");});
        resumeQueueButton=button(activity,"Resume / retry queue",v->beginQueuedSend(null,null,false));
        discardQueueButton=button(activity,"Cancel queued transfer",v->cancelQueued());
        incomingShortcut=quietAction(root,"Receive from Mac",v->showPage(4));
        LinearLayout receiver=pages[4];
        LinearLayout receiveHero=card(receiver);receiveHero.setGravity(android.view.Gravity.CENTER_HORIZONTAL);receiveHero.setPadding(dp(20),dp(24),dp(20),dp(18));
        LinearLayout receiveOrb=new LinearLayout(this);receiveOrb.setGravity(android.view.Gravity.CENTER);receiveOrb.setBackground(shape(color(R.color.ds_nav_selected),64));receiveOrb.addView(previewIcon("download",46));receiveHero.addView(receiveOrb,new LinearLayout.LayoutParams(dp(112),dp(112)));
        receiveState=label(receiveHero,"Checking connection",22,true,R.color.ds_text);receiveState.setGravity(android.view.Gravity.CENTER);receiveState.setPadding(0,dp(18),0,dp(4));receiveState.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        receiveHint=label(receiveHero,"",14,false,R.color.ds_secondary);receiveHint.setGravity(android.view.Gravity.CENTER);receiveHint.setPadding(0,0,0,dp(12));
        receivePair=action(receiveHero,"Pair your Mac",true,v->showPage(0));
        receiveManage=quietAction(receiveHero,"Manage connection",v->showPage(3));
        incomingGroup=card(receiver);sectionTitle(incomingGroup,"Incoming files");
        offersLabel=label(incomingGroup,"No files waiting",15,false,R.color.ds_secondary);
        receive=action(incomingGroup,"Receive files",true,v->receiveFiles());
        quietAction(receiver,"Receiving preferences",v->{showPage(2);showSettingsDetail(1);});
        quietAction(receiver,"Received files",v->{historyFilter=1;historyLimit=20;updateHistoryChips();showPage(1);});

        inboxCard=pages[1];
        LinearLayout searchBox=previewRow();searchBox.setPadding(dp(14),0,dp(14),0);searchBox.setMinimumHeight(dp(48)) /* accessible search target */;searchBox.setBackground(ui.shape(color(R.color.ds_card),18));searchBox.addView(new Icon("search",color(R.color.ds_secondary)),new LinearLayout.LayoutParams(dp(20),dp(20)));previewSpace(searchBox,10);
        historySearch=new EditText(this);historySearch.setSingleLine(true);historySearch.setTextSize(15);historySearch.setTextColor(color(R.color.ds_text));historySearch.setHintTextColor(color(R.color.ds_secondary));historySearch.setHint("Search files");historySearch.setPadding(0,dp(6),0,dp(6));historySearch.setBackgroundColor(android.graphics.Color.TRANSPARENT);historySearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);historySearch.setOnEditorActionListener((v,id,event)->{if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;clearPageInputFocus();return true;});searchBox.addView(historySearch,new LinearLayout.LayoutParams(0,-2,1));PreviewButton clearSearch=new PreviewButton("Clear",false);clearSearch.setQuiet(true);clearSearch.setVisibility(View.GONE);clearSearch.setOnClickListener(v->{historySearch.setText("");clearPageInputFocus();});searchBox.addView(clearSearch,new LinearLayout.LayoutParams(-2,-2));LinearLayout.LayoutParams searchLp=new LinearLayout.LayoutParams(-1,-2);searchLp.topMargin=dp(6);inboxCard.addView(searchBox,searchLp);
        LinearLayout filters=previewRow();historyFilterRow=filters;LinearLayout.LayoutParams filterLp=new LinearLayout.LayoutParams(-1,-2);filterLp.topMargin=dp(3);inboxCard.addView(filters,filterLp);String[] filterNames={"All","Received","Sent"};for(int i=0;i<3;i++){final int k=i;historyChips[i]=chip(filters,filterNames[i],i==historyFilter,v->{historyFilter=k;historyLimit=20;updateHistoryChips();renderHistory();});}
        LinearLayout historyTools=previewRow();inboxCard.addView(historyTools,new LinearLayout.LayoutParams(-1,-2));
        historyCount=label(historyTools,"",12,false,R.color.ds_secondary);historyCount.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));historyCount.setPadding(0,dp(2),0,dp(2));
        historySearch.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){clearSearch.setVisibility(s.length()==0?View.GONE:View.VISIBLE);historyLimit=20;uiHandler.removeCallbacks(historySearchRender);uiHandler.postDelayed(historySearchRender,150);}public void afterTextChanged(android.text.Editable e){}});
        PreviewButton manageHistory=quietAction(historyTools,"History options",v->new AlertDialog.Builder(this).setTitle("History options").setItems(new String[]{"Select received entries…","Hide received history","Restore hidden history","Delete received history","Delete sent history"},(d,which)->{
            if(which==0)chooseHistoryEntries();
            else if(which==1)hideHistory(new ArrayList<>(historySnapshot));
            else if(which==2)new AlertDialog.Builder(this).setTitle("Restore hidden history?").setMessage("Hidden entries return. Deleted history does not return. Downloaded files are kept.").setNegativeButton("Cancel",null).setPositiveButton("Restore",(dialog,w)->{getPreferences(MODE_PRIVATE).edit().remove("hiddenHistory31").apply();refreshDownloads();}).show();
            else if(which==3)confirmDeleteReceivedHistory();
            else new AlertDialog.Builder(this).setTitle("Delete sent history?").setMessage("Only sent history entries are deleted. Original files are kept.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(dialog,w)->{SentHistory.clear(this);renderHistory();}).show();
        }).setNegativeButton("Cancel",null).show());manageHistory.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));manageHistory.setContentDescription("History options");
        quietAction(inboxCard,"Browse files for Mac",v->{clearPageInputFocus();remoteCard.setVisibility(View.VISIBLE);pageScrolls[1].post(()->pageScrolls[1].smoothScrollTo(0,remoteCard.getTop()));});
        downloads=new LinearLayout(this);downloads.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams historyLp=new LinearLayout.LayoutParams(-1,-2);historyLp.topMargin=dp(4);inboxCard.removeView(remoteCard);inboxCard.addView(remoteCard);inboxCard.addView(downloads,historyLp);

        LinearLayout appearance=card(pages[2]);settingsPanels[0]=appearance;label(appearance,"Theme",16,true,R.color.ds_text);label(appearance,"Choose a look or follow Android",12,false,R.color.ds_secondary);LinearLayout modes=previewRow();LinearLayout.LayoutParams modesLp=new LinearLayout.LayoutParams(-1,-2);modesLp.topMargin=dp(10);appearance.addView(modes,modesLp);String[] modeNames={"System","Light","Dark"};for(int i=0;i<3;i++){final int k=i;chip(modes,modeNames[i],prefs(this).getInt("appearance109",0)==i,v->chooseAppearance(k));}
        LinearLayout sharing=card(pages[2]);settingsPanels[1]=sharing;
        autoReceive=new android.widget.Switch(this); autoReceive.setText("Automatic receive"); autoReceive.setTextColor(color(R.color.ds_text)); autoReceive.setTextSize(15);autoReceive.setMinHeight(dp(48));
        autoReceiveEnabled=getPreferences(MODE_PRIVATE).getBoolean("autoReceive",true); autoReceive.setChecked(autoReceiveEnabled);
        autoReceive.setOnCheckedChangeListener((b,c)->{autoReceiveEnabled=c;publishBackground();getPreferences(MODE_PRIVATE).edit().putBoolean("autoReceive",c).apply();}); settingSwitch(sharing,autoReceive,"Automatic receive","Receive files from your paired Mac.");
        previewSection(pages[3],"Trusted device");LinearLayout trust=card(pages[3]);LinearLayout trustRow=previewRow();trust.addView(trustRow,new LinearLayout.LayoutParams(-1,-2));trustRow.addView(previewIcon("mac",32));previewSpace(trustRow,10);LinearLayout trustText=new LinearLayout(this);trustText.setOrientation(LinearLayout.VERTICAL);trustRow.addView(trustText,new LinearLayout.LayoutParams(0,-2,1));
        deviceTitle=label(trustText,"No paired device",17,true,R.color.ds_text);
        deviceDetail=label(trustText,"Pair a Mac to share privately.",13,false,R.color.ds_secondary);line(trust);
        devicePairShortcut=action(trust,"Pair your Mac",true,v->showPage(0));
        forgetButton=button(trust,"Forget paired Mac",v->new AlertDialog.Builder(this).setTitle("Forget paired Mac?").setMessage("End trusted pairing on both devices when reachable. Received files stay safe.").setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w)->forgetMac()).show());
        forgetButton.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{color(R.color.ds_secondary),color(R.color.ds_danger)})); buttonIcon(forgetButton,R.drawable.ds_link_off);forgetButton.setQuiet(true);
        android.widget.Switch clip=new android.widget.Switch(this);clip.setText("Copy received text automatically");clip.setTextColor(color(R.color.ds_text));clip.setMinHeight(dp(48));clip.setChecked(autoCopyText);clip.setOnCheckedChangeListener((b,c)->{autoCopyText=c;publishBackground();getPreferences(MODE_PRIVATE).edit().putBoolean("autoCopyText",c).apply();});LinearLayout clipboard=card(pages[2]);settingsPanels[2]=clipboard;settingSwitch(clipboard,clip,"Mac → Phone","Receive copied Mac text automatically.");
        autoClipboardSwitch=new android.widget.Switch(this);autoClipboardSwitch.setChecked(getPreferences(MODE_PRIVATE).getBoolean(AutoClipboard.ENABLED,false));
        settingSwitch(clipboard,autoClipboardSwitch,"Phone → Mac (beta)","Automatic sync uses DropShelf Keyboard.");
        autoClipboardSwitch.setOnCheckedChangeListener((b,on)->{if(syncingAutoClipboardSwitch)return;if(!on){disableAutomaticClipboard();return;}Peer target=peer;if(target==null||!target.permanent){disableAutomaticClipboard();message("Pair a trusted Mac first");return;}new AlertDialog.Builder(this).setTitle("Enable automatic clipboard?").setMessage("New copied text may contain private information. Eligible text is sent over encrypted local Wi-Fi to this paired Mac only. Sensitive-marked clips and likely one-time codes are skipped, but unmarked secrets may still sync. Requires the basic DropShelf Keyboard in place of Gboard and an active background connection. You can switch off anytime.").setNegativeButton("Cancel",(d,w)->disableAutomaticClipboard()).setOnCancelListener(d->disableAutomaticClipboard()).setPositiveButton("Enable",(d,w)->{if(!AutoClipboard.identity(target).equals(AutoClipboard.identity(peer))){disableAutomaticClipboard();return;}getPreferences(MODE_PRIVATE).edit().putBoolean(AutoClipboard.ENABLED,true).putString(AutoClipboard.TARGET,AutoClipboard.identity(target)).apply();refreshAutoClipboardStatus();}).show();});
        autoClipboardStatus=label(clipboard,"",12,false,R.color.ds_secondary);
        LinearLayout keyboardOptions=new LinearLayout(this);keyboardOptions.setOrientation(LinearLayout.VERTICAL);button(clipboard,"Advanced clipboard settings",v->{boolean show=keyboardOptions.getVisibility()!=View.VISIBLE;keyboardOptions.setVisibility(show?View.VISIBLE:View.GONE);((PreviewButton)v).setText(show?"Hide advanced clipboard settings":"Advanced clipboard settings");});clipboard.addView(keyboardOptions,new LinearLayout.LayoutParams(-1,-2));keyboardOptions.setVisibility(View.GONE);
        button(keyboardOptions,"1. Enable DropShelf Keyboard",v->startActivity(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)));
        button(keyboardOptions,"2. Choose default keyboard",v->{android.view.inputmethod.InputMethodManager m=getSystemService(android.view.inputmethod.InputMethodManager.class);if(m!=null)m.showInputMethodPicker();});
        button(clipboard,"Clipboard history (session only)",v->clipboardHistoryDialog());
        refreshAutoClipboardStatus();
        buttonIcon(button(keyboardOptions,"Send current clipboard to Mac",v->startActivity(new Intent(this,ClipboardSendActivity.class))),R.drawable.ds_clipboard);
        button(keyboardOptions,"Send copied file or image",v->{try{List<Uri> uris=ClipboardSync.readRichFocused(this);if(uris.isEmpty())message("No shareable files or images in clipboard");else confirm(uris);}catch(RuntimeException e){message("Clipboard content unavailable");}});
        buttonIcon(button(keyboardOptions,"Add Send to Mac quick tile",v->addClipboardTile()),R.drawable.ds_clipboard);
        label(keyboardOptions,"Prefer Gboard? Use Send to Mac in Quick Settings or the text selection menu.",13,false,R.color.ds_secondary);
        LinearLayout telemetryCard=card(pages[2]);settingsPanels[3]=telemetryCard;
        quietAction(telemetryCard,"Background connection settings",v->showPage(3));
        button(telemetryCard,"Battery & notification sharing",v->deviceTelemetryDialog());
        label(telemetryCard,"Optional · trusted Mac only · app counts, never notification contents. Requires a compatible engine.",12,false,R.color.ds_secondary);
        int availabilityStart=pages[3].getChildCount();previewSection(pages[3],"Availability");LinearLayout settings=card(pages[3]);
        backgroundSwitch=new android.widget.Switch(this);backgroundSwitch.setText("Stay connected in background");backgroundSwitch.setTextColor(color(R.color.ds_text));backgroundSwitch.setMinHeight(dp(48));backgroundSwitch.setChecked(false);settingSwitch(settings,backgroundSwitch,"Background connection","Stay available when using other apps.");
        backgroundStatus=label(settings,"",13,false,R.color.ds_secondary);
        LinearLayout connectionOptions=new LinearLayout(this);connectionOptions.setOrientation(LinearLayout.VERTICAL);
        PreviewButton connectionMore=quietAction(settings,"More connection options",v->{boolean expanded=connectionOptions.getVisibility()!=View.VISIBLE;connectionOptions.setVisibility(expanded?View.VISIBLE:View.GONE);((PreviewButton)v).setText(expanded?"Hide connection options":"More connection options");});buttonIcon(connectionMore,R.drawable.ds_settings);
        settings.addView(connectionOptions,new LinearLayout.LayoutParams(-1,-2));connectionOptions.setVisibility(View.GONE);
        pauseButton=button(connectionOptions,"Pause connection",v->togglePause());
        idleButton=button(connectionOptions,idleTitle(),v->chooseIdle());
        label(connectionOptions,"Pause automatic transfers and clipboard when the Mac is unreachable.",12,false,R.color.ds_secondary);
        button(connectionOptions,"Android battery settings",v->{try{startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(RuntimeException e){message("Open Android Settings > Apps > DropShelf Connect > Battery");}});
        backgroundSwitch.setOnCheckedChangeListener((b,c)->{if(syncingBackgroundSwitch)return;if(c){if(peer==null){b.setChecked(false);message("Pair your Mac first");return;}if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){backgroundStartPending=true;requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},BACKGROUND_PERMISSION);return;}startBackground();}else{backgroundStartPending=false;getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();stopService(new Intent(this,ConnectionService.class));}});
        offlineBluetoothSwitch=new android.widget.Switch(this);offlineBluetoothSwitch.setChecked(BluetoothOfflineRoute.eligible(this,peer));
        settingSwitch(settings,offlineBluetoothSwitch,"Bluetooth fallback","Automatically use Bluetooth when local Wi-Fi is unavailable.");
        offlineBluetoothSwitch.setOnCheckedChangeListener((b,on)->{
            if(on&&Build.VERSION.SDK_INT<29){b.setChecked(false);message("Bluetooth L2CAP needs Android 10 or newer");return;}
            if(on&&(peer==null||!peer.permanent)){b.setChecked(false);message("Pair a trusted Mac first");return;}
            if(on&&!BluetoothOfflineRoute.permissions(this)){b.setChecked(false);if(Build.VERSION.SDK_INT>=31)requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT,android.Manifest.permission.BLUETOOTH_ADVERTISE},OFFLINE_BLUETOOTH_PERMISSION);return;}
            getPreferences(MODE_PRIVATE).edit().putBoolean(BluetoothOfflineRoute.PREF,on).putString(BluetoothOfflineRoute.TARGET,on?peer.guardKey:"").apply();if(!on)BluetoothOfflineRoute.abort();invalidateRoute();nextUiBeat=0;reconcileHeartbeat(true);ConnectionService.kick();renderBluetoothWait();
        });
        previewSection(pages[3],"Connection");LinearLayout route=card(pages[3]);
        View routeHeading=pages[3].getChildAt(pages[3].getChildCount()-2);pages[3].removeView(routeHeading);pages[3].removeView(route);pages[3].addView(routeHeading,4);pages[3].addView(route,5);

        networkState=label(route,"",17,true,R.color.ds_text);
        networkState.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hotspotDetail=label(route,"",13,false,R.color.ds_secondary);
        bluetoothWaitRoute=label(route,"",13,false,R.color.ds_secondary);bluetoothWaitRoute.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bluetoothRefreshRoute=action(route,"Refresh connection",true,v->refreshBluetoothConnection());
        bluetoothStopRoute=quietAction(route,"Stop Bluetooth retry",v->stopBluetoothWait());
        directButton=button(route,"Connect directly",v->chooseDirectMode());buttonIcon(directButton,R.drawable.ds_wifi);directButton.setVisibility(View.GONE);
        networkDetailsButton=button(route,"Wi-Fi connection details",v->showNetworkDetails());
        networkDetailsButton.setVisibility(View.GONE);
        // The shared Refresh action already retries Direct Wi-Fi when requested.
        routeChoiceButton=quietAction(route,"Refresh automatic connection",v->refreshBluetoothConnection());routeChoiceButton.setVisibility(View.GONE);
        LinearLayout advanced=new LinearLayout(this);advanced.setOrientation(LinearLayout.VERTICAL);
        PreviewButton advancedButton=quietAction(route,"Advanced network settings",v->{boolean show=advanced.getVisibility()!=View.VISIBLE;advanced.setVisibility(show?View.VISIBLE:View.GONE);((PreviewButton)v).setText(show?"Hide advanced network settings":"Advanced network settings");});buttonIcon(advancedButton,R.drawable.ds_settings);
        route.addView(advanced,new LinearLayout.LayoutParams(-1,-2));advanced.setVisibility(View.GONE);
        buttonIcon(button(advanced,"Measure network speed",v->measureNetwork()),R.drawable.ds_speed);
        android.widget.Switch vpn=new android.widget.Switch(this);vpn.setText("Allow private VPN transfers");vpn.setTextColor(color(R.color.ds_text));vpn.setMinHeight(dp(48));vpn.setChecked(vpnAllowed);vpn.setOnCheckedChangeListener((b,c)->{vpnAllowed=c;publishBackground();invalidateRoute();closeDirectConnections();getPreferences(MODE_PRIVATE).edit().putBoolean("vpnAllowed",c).apply();connected=false;routeLabel="";refreshControls();});settingSwitch(advanced,vpn,"Private VPN transfers","Allow sharing over a configured private VPN.");
        label(advanced,"Optional local IPv4 address for LAN recovery. Internet fallback remains blocked.",13,false,R.color.ds_secondary);
        EditText routeField=field(advanced,"Mac IPv4 address",true);
        button(advanced,"Use address",v->changeRoute(routeField.getText().toString().trim()));
        
        trust.removeView(forgetButton);previewSection(pages[3],"Pairing management");LinearLayout pairingManagement=card(pages[3]);pairingManagement.addView(forgetButton,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout updates=card(pages[2]);settingsPanels[4]=updates; label(updates,"DropShelf Connect",18,true,R.color.ds_text);label(updates,"Version "+installedVersionName(),13,false,R.color.ds_secondary);
        PreviewButton checkUpdate=button(updates,"Check for updates",v->checkForUpdates((PreviewButton)v));
        label(updates,"Checks GitHub for preview releases. Installation is manual.",13,false,R.color.ds_secondary);
        settingsMenu=card(pages[2]);
        String[] sectionNames={"Appearance","Receiving","Clipboard","Device & battery","About & updates"};
        String[] sectionDescriptions={"System, light or dark","Automatic file receive","Sync direction, keyboard and history","Background access and device status","Version and updates"};
        String[] settingIcons={"appearance","folder","message","devices","info"};
        for(int i=0;i<sectionNames.length;i++){final int index=i;settingLink(settingsMenu,sectionNames[i],sectionDescriptions[i],settingIcons[i],()->showSettingsDetail(index));if(i<sectionNames.length-1)line(settingsMenu);}
        settingsBack=quietAction(pages[2],"‹ All settings",v->showSettingsDetail(-1));
        pages[2].removeView(settingsBack);pages[2].addView(settingsBack,2);
        showSettingsDetail(-1);
        LinearLayout liveStrip=new LinearLayout(this);liveStrip.setOrientation(LinearLayout.VERTICAL);liveStrip.setPadding(dp(20),dp(2),dp(20),dp(6));
        liveStrip.addView(status,new LinearLayout.LayoutParams(-1,-2));LinearLayout.LayoutParams progressLp=new LinearLayout.LayoutParams(-1,dp(5));progressLp.topMargin=dp(4);liveStrip.addView(activityBar,progressLp);navHost.addView(liveStrip,new LinearLayout.LayoutParams(-1,-2));
        View divider=new View(this);divider.setBackgroundColor(color(R.color.ds_border));navHost.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        nav=new LinearLayout(this); nav.setGravity(android.view.Gravity.CENTER);nav.setPadding(dp(12),dp(5),dp(12),dp(6)); nav.setBackgroundColor(color(R.color.ds_card));
        navHost.addView(nav,new LinearLayout.LayoutParams(-1,-2));
        String[] names={"Send","Activity","Settings","Devices","Receive"}; String[] icons={"upload","history","settings","devices","download"};
        for(int i:new int[]{0,4,1,3,2}){
            final int tab=i; LinearLayout item=new LinearLayout(this);item.setOrientation(LinearLayout.VERTICAL);item.setGravity(android.view.Gravity.CENTER);item.setMinimumHeight(dp(60));item.setPadding(dp(2),dp(5),dp(2),dp(4));
            LinearLayout.LayoutParams itemLp=new LinearLayout.LayoutParams(0,-2,1);itemLp.setMarginEnd(dp(i==2?0:4));nav.addView(item,itemLp);navItems[i]=item;
            Icon im=previewIcon(icons[i],23);item.addView(im);navIcons[i]=im;
            TextView title=new TextView(this);title.setText(names[i]);title.setTextSize(12);title.setIncludeFontPadding(false);title.setGravity(android.view.Gravity.CENTER);title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);LinearLayout.LayoutParams titleLp=new LinearLayout.LayoutParams(-2,-2);titleLp.topMargin=dp(3);item.addView(title,titleLp);navLabels[i]=title;
            item.setContentDescription(names[i]);item.setFocusable(true);item.setOnClickListener(v->showPage(tab));
        }
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            shell.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets bars=insets.getInsets(android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout());
                android.graphics.Insets ime=insets.getInsets(android.view.WindowInsets.Type.ime());
                v.setPadding(bars.left,bars.top,bars.right,Math.max(bars.bottom,ime.bottom));
                nav.setVisibility(insets.isVisible(android.view.WindowInsets.Type.ime())?View.GONE:View.VISIBLE);
                return insets;
            });
            shell.requestApplyInsets();
        }else shell.setFitsSystemWindows(true);
        showPage(state==null?0:Math.max(0,Math.min(4,state.getInt("page",0))));
        status.setText(peer==null?(credentialReadFailed?"Saved credential could not be opened. Pair again to replace it safely.":"Ready to pair"):"Looking for your paired Mac…");
        refreshControls();pages[activePage].requestFocus();
        if(state==null)acceptIntent(getIntent());else {historyFilter=Math.max(0,Math.min(2,state.getInt("historyFilter",0)));updateHistoryChips();historySearch.setText(state.getString("historyQuery",""));String draft=state.getString("draft","");textInput.setText(draft);if(state.getBoolean("composer",false))textComposer.setVisibility(View.VISIBLE);}
        
        // Foreground lifecycle owns the heartbeat scheduler; a busy transfer may finish in background.
    }
    private boolean isDark(){return (getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;}
    private android.graphics.drawable.GradientDrawable shape(int color,int radius){android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}
    private void clickable(View v,int color,int radius,Runnable action){v.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(isDark()?0x22FFFFFF:0x16000000),shape(color,radius),shape(android.graphics.Color.WHITE,radius)));v.setOnClickListener(w->action.run());v.setFocusable(true);}
    int dp(int n){return (int)(getResources().getDisplayMetrics().density*n+.5f);}
    int color(int res){return getColor(res);}
    android.graphics.drawable.GradientDrawable rounded(int fill,int radius,boolean border){
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(radius));if(border)d.setStroke(dp(1),color(R.color.ds_border));return d;
    }
    LinearLayout card(LinearLayout root){LinearLayout c=ui.card(color(R.color.ds_card));c.setPadding(dp(18),dp(14),dp(18),dp(14));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(10);root.addView(c,lp);return c;}
    LinearLayout section(LinearLayout root){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(0,dp(16),0,dp(6));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);root.addView(c,lp);return c;}
    TextView label(LinearLayout parent,String value,int size,boolean bold,int ink){TextView t=ui.label(value,size,color(ink),bold);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(3);parent.addView(t,lp);return t;}
    EditText field(LinearLayout parent,String hint,boolean single){EditText e=new EditText(this);e.setHint(hint);e.setTextColor(color(R.color.ds_text));e.setHintTextColor(color(R.color.ds_secondary));e.setTextSize(15);e.setTypeface(android.graphics.Typeface.create("sans-serif",0));e.setSingleLine(single);if(!single){e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);e.setMinLines(1);e.setMaxLines(4);e.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);}else e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);e.setPadding(dp(12),dp(10),dp(12),dp(10));e.setMinHeight(dp(48));e.setBackground(rounded(color(R.color.ds_control),18,false));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);lp.bottomMargin=dp(4);parent.addView(e,lp);return e;}
    // Adapted directly from the approved preview's button(): centered row, icon, gap and text.
    private final class PreviewButton extends LinearLayout {
        private final TextView caption;
        private ImageView image;
        private final boolean primary;
        private boolean quiet;
        PreviewButton(String name,boolean primary){
            super(MainActivity.this);this.primary=primary;ui.configureAction(this);setMinimumHeight(dp(52));setPadding(dp(12),dp(9),dp(12),dp(9));
            caption=ui.actionLabel(name,color(primary?R.color.ds_on_accent:R.color.ds_text));
            addView(caption,new LinearLayout.LayoutParams(-2,-2));caption.setMaxLines(4);caption.setEllipsize(android.text.TextUtils.TruncateAt.END);setText(name);
            setTextColor(new android.content.res.ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{color(R.color.ds_secondary),color(primary?R.color.ds_on_accent:R.color.ds_text)}));
            setFocusable(true);setClickable(true);updateEnabledAppearance();
        }
        @Override public CharSequence getAccessibilityClassName(){return android.widget.Button.class.getName();}
        CharSequence getText(){return caption.getText();}
        void setText(CharSequence value){if(!android.text.TextUtils.equals(caption.getText(),value))caption.setText(value);setContentDescription(value);}
        void setTextColor(int value){setTextColor(android.content.res.ColorStateList.valueOf(value));}
        void setTextColor(android.content.res.ColorStateList value){caption.setTextColor(value);if(image!=null)image.setImageTintList(value);}
        void setMinHeight(int value){setMinimumHeight(value);}
        void setQuiet(boolean value){quiet=value;updateEnabledAppearance();}
        void setIcon(int res){if(image==null){image=new ImageView(MainActivity.this);image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(21),dp(21));p.setMarginEnd(dp(9));addView(image,0,p);}image.setImageResource(res);image.setImageTintList(caption.getTextColors());image.setEnabled(isEnabled());}
        @Override public void setEnabled(boolean enabled){if(isEnabled()==enabled)return;super.setEnabled(enabled);if(caption!=null)updateEnabledAppearance();}
        private void updateEnabledAppearance(){caption.setEnabled(isEnabled());if(image!=null)image.setEnabled(isEnabled());int fill=quiet?android.graphics.Color.TRANSPARENT:color(primary&&isEnabled()?R.color.ds_accent:R.color.ds_control);setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(isDark()?0x22FFFFFF:0x16000000),shape(fill,16),shape(android.graphics.Color.WHITE,16)));}
    }
    PreviewButton action(LinearLayout root,String s,boolean primary,View.OnClickListener click){
        PreviewButton b=new PreviewButton(s,primary);
        b.setOnClickListener(v->{if(!v.isEnabled())return;try{click.onClick(v);}catch(RuntimeException|LinkageError e){android.util.Log.e("DropShelfConnect","UI action failed",e);message("Action unavailable. Please retry or use the alternative control.");}});
        boolean horizontal=root.getOrientation()==LinearLayout.HORIZONTAL;LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(horizontal?0:-1,-2,horizontal?1:0);lp.topMargin=dp(5);if(horizontal&&root.getChildCount()>0)lp.setMarginStart(dp(7));root.addView(b,lp);return b;
    }
    PreviewButton button(LinearLayout root,String s,View.OnClickListener click){return action(root,s,false,click);}
    private PreviewButton quietAction(LinearLayout root,String title,View.OnClickListener click){PreviewButton b=button(root,title,click);b.setQuiet(true);return b;}
    private void settingLink(LinearLayout parent,String title,String summary,String symbol,Runnable click){
        LinearLayout row=previewRow();row.setMinimumHeight(dp(64));row.setPadding(dp(4),dp(9),dp(4),dp(9));
        LinearLayout tile=new LinearLayout(this);tile.setGravity(android.view.Gravity.CENTER);tile.setBackground(shape(color(R.color.ds_control),12));tile.addView(previewIcon(symbol,22));row.addView(tile,new LinearLayout.LayoutParams(dp(42),dp(42)));previewSpace(row,12);
        LinearLayout words=new LinearLayout(this);words.setOrientation(LinearLayout.VERTICAL);row.addView(words,new LinearLayout.LayoutParams(0,-2,1));label(words,title,15,true,R.color.ds_text);label(words,summary,12,false,R.color.ds_secondary);
        row.addView(previewIcon("chevron",20));clickable(row,android.graphics.Color.TRANSPARENT,12,click);row.setContentDescription(title+", "+summary);parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    private void showSettingsDetail(int index){
        if(settingsMenu==null||settingsBack==null)return;
        settingsDetail=index;String[] titles={"Appearance","Receiving","Clipboard","Device & battery","About & updates"};
        settingsHeading.setText(index<0?"Settings":titles[index]);settingsSubtitle.setVisibility(index<0?View.VISIBLE:View.GONE);
        settingsMenu.setVisibility(index<0?View.VISIBLE:View.GONE);settingsBack.setVisibility(index<0?View.GONE:View.VISIBLE);
        for(int i=0;i<settingsPanels.length;i++)settingsPanels[i].setVisibility(i==index?View.VISIBLE:View.GONE);
        pages[2].requestFocus();pageScrolls[2].scrollTo(0,0);
    }
    private void closeComposer(){clearPageInputFocus();textComposer.setVisibility(View.GONE);}

    private void sectionTitle(LinearLayout root,String title){TextView t=label(root,title,14,true,title.equals("Clipboard")?R.color.ds_violet:title.equals("Connection & battery")?R.color.ds_teal:title.equals("Incoming")?R.color.ds_teal:R.color.ds_accent_ink);if(Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);t.setPadding(0,0,0,dp(4));}
    private void buttonIcon(PreviewButton b,int res){b.setIcon(res);}
    private void fieldIcon(EditText e,int res){android.graphics.drawable.Drawable d=getDrawable(res);if(d==null)return;d=d.mutate();d.setTint(color(R.color.ds_secondary));d.setBounds(0,0,dp(20),dp(20));e.setCompoundDrawablesRelative(d,null,null,null);e.setCompoundDrawablePadding(dp(8));}
    private void settingSwitch(LinearLayout root,CompoundButton control,String title,String summary){
        control.setText("");control.setContentDescription(title);control.setMinHeight(dp(48));control.setMinimumHeight(dp(48));control.setPadding(0,0,0,0);
        if(control instanceof android.widget.Switch)ui.styleSwitch((android.widget.Switch)control,color(R.color.ds_accent),color(R.color.ds_secondary));
        LinearLayout row=previewRow();row.setPadding(0,dp(3),0,dp(3));LinearLayout text=new LinearLayout(this);text.setOrientation(LinearLayout.VERTICAL);row.addView(text,new LinearLayout.LayoutParams(0,-2,1));label(text,title,15,true,R.color.ds_text);TextView desc=label(text,summary,12,false,R.color.ds_secondary);desc.setPadding(0,dp(3),0,0);previewSpace(row,10);row.addView(control,new LinearLayout.LayoutParams(-2,-2));root.addView(row,new LinearLayout.LayoutParams(-1,-2));line(root);
    }
    private void line(LinearLayout root){View line=new View(this);line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);line.setBackgroundColor(color(R.color.ds_border));root.addView(line,new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)/2)));}
    private int iconForFile(File f){String name=f.getName().toLowerCase(Locale.ROOT);int dot=name.lastIndexOf('.');String ext=dot<0?"":name.substring(dot+1);String mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);if(mime!=null){if(mime.startsWith("image/"))return R.drawable.ds_image;if(mime.startsWith("video/"))return R.drawable.ds_video;if(mime.startsWith("audio/"))return R.drawable.ds_audio;if(mime.equals("application/pdf"))return R.drawable.ds_pdf;}if(Arrays.asList("zip","rar","7z","tar","gz","bz2","xz","apk","dmg").contains(ext))return R.drawable.ds_archive;if(Arrays.asList("txt","md","log","csv","json","xml").contains(ext))return R.drawable.ds_textfile;return R.drawable.ds_document;}

    private void scan(){if(working||ConnectionService.receiving||ConnectionService.returning||(peer!=null&&!authRejected))return;try{Class.forName("androidx.core.content.ContextCompat");new IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setOrientationLocked(false).setPrompt("Keep the entire Mac QR inside the frame. Move back slightly if blurry.").setBeepEnabled(false).initiateScan();}catch(Exception|LinkageError e){android.util.Log.e("DropShelfConnect","QR unavailable",e);message("QR scanner unavailable. Paste the pairing code instead.");}}
    private FileShareGate fileShareGate(boolean queued){
        Peer p=peer;return FileShareGate.evaluate(p!=null,authRejected||revoked(p),ConnectionPolicy.paused(),working||ConnectionService.receiving||ConnectionService.returning,queued);
    }
    private void openFileShare(boolean folder){
        boolean queued=OutgoingQueue.exists(queueDir());FileShareGate gate=fileShareGate(queued);refreshControls();
        if(gate==FileShareGate.RECOVER_QUEUE){
            new AlertDialog.Builder(this).setTitle("Outgoing transfer waiting")
                .setMessage("Resume the saved transfer or manage its cancellation before starting another. Original files are kept.")
                .setPositiveButton("Resume / retry",(d,w)->beginQueuedSend(null,null,false))
                .setNeutralButton("Manage queue",(d,w)->cancelQueued())
                .setNegativeButton("Close",null).show();return;
        }
        if(gate!=FileShareGate.READY){message(gate.detail);return;}
        if(folder){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),PICK_FOLDER);return;}
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(i,PICK);
    }
    private void refreshControls(){if(destroyed||status==null)return;Peer observed=peer;authRejected=observed!=null&&PairingRecovery.rejected(observed.guardKey);if(authRejected){connected=false;lastHeartbeat=0;}if(historyEnabled&&!historyOwner.equals(historyScope())){historyEnabled=false;clipboardHistory.clear();}Peer saved=peer; boolean paired=saved!=null&&!revoked(saved)&&!forgetPending(this,saved); boolean idle=!working&&!ConnectionService.receiving&&!ConnectionService.returning;
        boolean paused=ConnectionPolicy.paused();if(pauseButton!=null){pauseButton.setText((ConnectionPolicy.localPaused||ConnectionPolicy.standby)?"Resume connection":ConnectionPolicy.macPaused?"Check Mac connection":"Disconnect");pauseButton.setEnabled(paired);}
        if(idleButton!=null)idleButton.setText(idleTitle());
        WorkspaceConnection display=WorkspaceConnection.resolve(paired,authRejected,ConnectionPolicy.localPaused,ConnectionPolicy.macPaused,ConnectionPolicy.standby,connected);
        connectionTitle.setText(paired?"Paired Mac":getPreferences(MODE_PRIVATE).getBoolean("pairRevoked39",false)?"Pairing ended":"Pair your Mac");connectionTitle.setTextColor(color(R.color.ds_text));
        if(heroStatus!=null){boolean online=display==WorkspaceConnection.CONNECTED;if(!display.title.contentEquals(heroStatus.getText())){heroStatus.setText(display.title);heroStatus.setTextColor(color(online?R.color.ds_success:R.color.ds_secondary));heroStatus.setBackground(null);}heroManage.setText("Manage device");heroManage.setVisibility(paired&&!authRejected?View.VISIBLE:View.GONE);}
        if(workspaceRoute!=null){String verifiedRoute=display.route(routeLabel);if(!verifiedRoute.contentEquals(workspaceRoute.getText()))workspaceRoute.setText(verifiedRoute);}
        if(workspacePause!=null){String action=display.action();workspacePause.setVisibility(action.isEmpty()?View.GONE:View.VISIBLE);workspacePause.setText(action);workspacePause.setEnabled(idle&&paired);}
        if(cancelSendButton!=null){cancelSendButton.setVisibility(sendingFiles?View.VISIBLE:View.GONE);cancelSendButton.setEnabled(!cancelSendRequested);}
        boolean queued=OutgoingQueue.exists(queueDir());
        FileShareGate fileGate=fileShareGate(queued);
        if(fileGate!=renderedFileGate||queued!=renderedQueuePresent){
            android.util.Log.i("DropShelfConnect","File share state: "+fileGate.name()+"; queue="+queued);
            renderedFileGate=fileGate;renderedQueuePresent=queued;
        }
        if(fileShareStatus!=null){if(!fileGate.detail.contentEquals(fileShareStatus.getText()))fileShareStatus.setText(fileGate.detail);fileShareStatus.setVisibility(fileGate==FileShareGate.READY?View.GONE:View.VISIBLE);}
        if(pauseQueueButton!=null){pauseQueueButton.setVisibility(sendingFiles&&queued?View.VISIBLE:View.GONE);pauseQueueButton.setEnabled(!pauseSendRequested&&!cancelSendRequested);}
        if(resumeQueueButton!=null){resumeQueueButton.setVisibility(queued&&!sendingFiles?View.VISIBLE:View.GONE);resumeQueueButton.setEnabled(paired&&idle&&!paused&&!authRejected);}
        if(discardQueueButton!=null){discardQueueButton.setVisibility(queued&&!sendingFiles?View.VISIBLE:View.GONE);discardQueueButton.setEnabled(idle);}
        if(folderButton!=null){folderButton.setEnabled(fileGate.actionable());folderButton.setAlpha(fileGate.actionable()?1f:.55f);}
        updateRemoteControls();
        if(transferHeadline!=null)transferHeadline.setText(cancelSendRequested&&sendingFiles?"Stopping transfer…":working||ConnectionService.receiving?"Transfer in progress":queued?"Outgoing files queued":status.getText().toString().startsWith("Cancelled")||status.getText().toString().startsWith("Stopped locally")?"Sending stopped":offerCount>0?"Files waiting":!paired?"Ready to pair":!connected?"Waiting for connection":"You’re all caught up");
        if(quickText!=null){quickText.setEnabled(paired&&idle&&!paused&&!authRejected);quickText.setAlpha(quickText.isEnabled()?1f:.55f);if(quickPaste!=null){quickPaste.setEnabled(quickText.isEnabled());quickPaste.setAlpha(quickPaste.isEnabled()?1f:.55f);}}
        connectionDetail.setText(display.detail(paired&&saved.permanent));
        if(deviceTitle!=null){deviceTitle.setText(paired?"Paired Mac":"No paired device");deviceTitle.setTextColor(connectionTitle.getCurrentTextColor());deviceDetail.setText(display.detail(paired&&saved.permanent)+" · "+display.title);devicePairShortcut.setVisibility(paired&&!authRejected?View.GONE:View.VISIBLE);devicePairShortcut.setEnabled(idle);}
        pairingCard.setVisibility(paired&&!authRejected?View.GONE:View.VISIBLE);scanButton.setEnabled(idle);pairButton.setEnabled(idle);code.setEnabled(idle);
        actionsCard.setVisibility(View.VISIBLE);send.setEnabled(fileGate.actionable());send.setAlpha(send.isEnabled()?1f:.55f);sendTextButton.setEnabled(paired&&idle&&!paused&&!authRejected);pasteButton.setEnabled(paired&&idle&&!paused&&!authRejected);textInput.setEnabled(paired&&idle&&!authRejected);autoReceive.setEnabled(paired&&idle);receive.setEnabled(paired&&idle&&!paused&&offerCount>0);receive.setVisibility(paired&&offerCount>0?View.VISIBLE:View.GONE);forgetButton.setEnabled(paired&&idle);activityBar.setVisibility(working||ConnectionService.receiving?View.VISIBLE:View.GONE);if(!working){activityBar.setIndeterminate(true);activityBar.setProgress(0);}
        renderNetworkControls();renderBluetoothWait();
        String transferStatus=status.getText().toString();boolean staleBackground=transferStatus.equals("Starting background connection…")&&!backgroundStartPending;boolean staleRetry=(paused||!paired)&&(transferStatus.startsWith("Retrying available routes")||transferStatus.startsWith("Refreshing Wi-Fi")||transferStatus.startsWith("Looking for your paired Mac"));boolean routineIdle=(connected||paused)&&(transferStatus.equals("Looking for your paired Mac…")||transferStatus.equals("Ready to pair"));status.setVisibility(staleBackground||routineIdle||staleRetry?View.GONE:View.VISIBLE);
        offersLabel.setText(!paired?"Pair a Mac to receive files":offerCount==0?"No queued files":offerCount+" file(s) waiting from Mac");if(incomingGroup!=null)incomingGroup.setVisibility(View.VISIBLE);
        if(receiveState!=null){receiveState.setText(!paired?"Pair your Mac":display==WorkspaceConnection.CONNECTED?"Ready to receive":display.title);receiveHint.setText(display==WorkspaceConnection.CONNECTED?display.route(routeLabel)+" · trusted Mac only":display.detail(paired&&saved.permanent));receivePair.setVisibility(!paired||authRejected?View.VISIBLE:View.GONE);receiveManage.setVisibility(paired&&!authRejected?View.VISIBLE:View.GONE);}
        if(incomingShortcut!=null)incomingShortcut.setVisibility(paired?View.VISIBLE:View.GONE);
        if(transferPanel!=null)transferPanel.setVisibility(queued||working||sendingFiles||ConnectionService.receiving||ConnectionService.returning?View.VISIBLE:View.GONE);
    }
    void refreshOnUi(){runOnUiThread(this::refreshControls);}
    private void transferMessage(String s,int percent){runOnUiThread(()->{if(destroyed||!working||activityBar==null)return;activityBar.setIndeterminate(percent<0);if(percent>=0)activityBar.setProgress(percent);});message(s);}
    void message(String s){runOnUiThread(()->{if(!destroyed&&status!=null){if(!status.getText().toString().equals(s)){status.setText(s);if(activePage!=0&&visible&&!working)Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}refreshControls();}});}
    private boolean activeConnection(){return visible||ConnectionService.active;}
    private boolean ownUiConnection(){return !ConnectionService.receiving&&(visible||working||!ConnectionService.active);}
    private void disableAutomaticClipboard(){getPreferences(MODE_PRIVATE).edit().putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).apply();if(autoClipboardSwitch!=null){syncingAutoClipboardSwitch=true;autoClipboardSwitch.setChecked(false);syncingAutoClipboardSwitch=false;}refreshAutoClipboardStatus();}
    private void refreshAutoClipboardStatus(){if(autoClipboardStatus==null)return;String state;if(!getPreferences(MODE_PRIVATE).getBoolean(AutoClipboard.ENABLED,false))state="Off · manual shortcuts available";else if(!AutoClipboard.identity(peer).equals(getPreferences(MODE_PRIVATE).getString(AutoClipboard.TARGET,""))||peer==null)state="Re-enable for this trusted Mac";else if(!AutoClipboard.defaultKeyboard(this))state="Setup required · select DropShelf Keyboard";else if(!ConnectionService.active)state="Enable background connection";else if(ConnectionPolicy.paused())state="Paused · resume connection";else state="Ready to sync eligible new text";if(!state.contentEquals(autoClipboardStatus.getText()))autoClipboardStatus.setText(state);}
    private void addClipboardTile(){
        if(Build.VERSION.SDK_INT>=33){try{
            StatusBarManager manager=getSystemService(StatusBarManager.class);
            if(manager!=null){manager.requestAddTileService(new ComponentName(this,ClipboardTileService.class),"Send to Mac",android.graphics.drawable.Icon.createWithResource(this,R.drawable.ds_clipboard),getMainExecutor(),result->{if(!destroyed)message("Open Quick Settings or edit its tiles to find Send to Mac");});return;}
        }catch(RuntimeException ignored){}}
        new AlertDialog.Builder(this).setTitle("Add Send to Mac").setMessage("Swipe down twice, tap Edit (pencil), and drag Send to Mac into your active Quick Settings tiles.").setPositiveButton("OK",null).show();
    }
    private void publishBackground(){if(revoked(peer)||forgetPending(this,peer))return;getPreferences(MODE_PRIVATE).edit().putBoolean("directRequired",directRequested).apply();ConnectionService.snapshot(peer,directRequested,autoReceiveEnabled,vpnAllowed,autoCopyText);}
    private void syncBackgroundSwitch(boolean enabled){if(backgroundSwitch!=null&&backgroundSwitch.isChecked()!=enabled){syncingBackgroundSwitch=true;backgroundSwitch.setChecked(enabled);syncingBackgroundSwitch=false;}}

    private void startBackground(){if(peer==null||revoked(peer)){clearRejectedPeer();return;}try{publishBackground();backgroundStartPending=true;getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",true).apply();startForegroundService(new Intent(this,ConnectionService.class));uiHandler.postDelayed(()->{backgroundStartPending=false;if(!destroyed){syncBackgroundSwitch(ConnectionService.active);if(!ConnectionService.active){getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();message("Background service did not start. Check notification permission.");}}},2000);message("Starting background connection…");}catch(RuntimeException e){backgroundStartPending=false;syncBackgroundSwitch(false);getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();message("Background connection unavailable");}}
    @Override protected void onStart(){super.onStart();clearRejectedPeer();visible=true;ConnectionPolicy.setForeground(true,SystemClock.elapsedRealtime());ConnectionService.uiVisible=true;syncDirectSession();if(offerPoll==null||offerPoll.isDone())offerPoll=worker.scheduleWithFixedDelay(()->{if(visible&&ownUiConnection()&&!working&&(!"Bluetooth".equals(routeLabel)||SystemClock.elapsedRealtime()-lastBluetoothOfferPoll>=4000)&&!ConnectionService.receiving&&!ConnectionService.returning&&peer!=null&&connected&&!authRejected&&!ConnectionPolicy.paused())poll();},0,UiWorkPolicy.offerIntervalMillis(),TimeUnit.MILLISECONDS);uiHandler.removeCallbacks(backgroundUi);uiHandler.post(backgroundUi);nextUiBeat=0;ConnectionService.uiVisible=true;Peer recovered=ConnectionService.currentPeer(peer);if(recovered!=peer){peer=recovered;invalidateRoute();}publishBackground();ConnectionService.uiBusy=working;if(!backgroundStartPending){if(!ConnectionService.active&&peer!=null&&getPreferences(MODE_PRIVATE).getBoolean("backgroundEnabled",false)&&(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)){syncBackgroundSwitch(true);startBackground();}else syncBackgroundSwitch(ConnectionService.active);}if(ConnectionService.recentSuccess(peer,directRequested,SystemClock.elapsedRealtime())&&(!directRequested||directReady())){connected=true;lastHeartbeat=ConnectionService.lastSuccess;routeLabel=directRequested?"Direct Wi-Fi":ConnectionService.lastRoute;}refreshDownloads();refreshControls();discover();reconcileHeartbeat(true);}
    @Override protected void onStop(){syncDirectSession();visible=false;ConnectionPolicy.setForeground(false,SystemClock.elapsedRealtime());releaseHistory();if(offerPoll!=null){offerPoll.cancel(false);offerPoll=null;}uiHandler.removeCallbacks(historySearchRender);uiHandler.removeCallbacks(backgroundUi);uiHandler.removeCallbacks(sentHistoryRender);reconcileHeartbeat(false);publishBackground();ConnectionService.uiVisible=false;ConnectionService.handoff();if(ConnectionService.active&&!working)stopDiscovery();if(!ConnectionService.active&&!working){BluetoothOfflineRoute.abort();connected=false;lastHeartbeat=0;stopDiscovery();}super.onStop();}
    @Override protected void onDestroy(){historyEnabled=false;clipboardHistory.clear();destroyed=true;clearRemoteGrant();if(fileConfirmation!=null)fileConfirmation.dismiss();export=null;if(historyCancellation!=null)historyCancellation.set(true);reconcileHeartbeat(false);uiHandler.removeCallbacksAndMessages(null);ConnectionService.uiVisible=false;stopDiscovery();closeDirectConnections();if(!ConnectionService.active)DirectSession.stop();worker.shutdownNow();routeWorker.shutdownNow();heartbeatWorker.shutdownNow();historyWorker.shutdownNow();ConnectionService.uiBusy=false;super.onDestroy();}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);acceptIntent(i);}
    private void acceptIntent(Intent i){try{acceptIntentChecked(i);}catch(RuntimeException e){message("Unable to read shared content. Choose files in Connect instead.");}}
    private void acceptIntentChecked(Intent i){if(i==null)return;if(Intent.ACTION_PROCESS_TEXT.equals(i.getAction())){CharSequence t=i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);if(t!=null){showPage(0);textComposer.setVisibility(View.VISIBLE);textInput.setText(t);message("Selected text ready · tap Send text");}return;}List<Uri> list=new ArrayList<>();if(Intent.ACTION_SEND.equals(i.getAction())){Uri u=i.getParcelableExtra(Intent.EXTRA_STREAM);if(u!=null)list.add(u);}else if(Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())){ArrayList<Uri> l=i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(l!=null)list.addAll(l);}if(!list.isEmpty())confirm(list);else if(Intent.ACTION_SEND.equals(i.getAction())){CharSequence shared=i.getCharSequenceExtra(Intent.EXTRA_TEXT);if(shared!=null&&!shared.toString().isEmpty()){showPage(0);textComposer.setVisibility(View.VISIBLE);textInput.setText(shared);message("Shared text ready • tap Send text");}}}
    @Override protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);IntentResult qr=IntentIntegrator.parseActivityResult(req,res,data);if(qr!=null){if(qr.getContents()!=null)pair(qr.getContents());return;}if(res!=RESULT_OK||data==null)return;
        if(req==PICK_REMOTE){confirmRemoteFiles(data);return;}
        if(req==PICK_REMOTE_TREE){confirmRemoteTree(data.getData());return;}
        if(req==PICK){List<Uri> l=new ArrayList<>();if(data.getClipData()!=null)for(int k=0;k<data.getClipData().getItemCount();k++)l.add(data.getClipData().getItemAt(k).getUri());else if(data.getData()!=null)l.add(data.getData());l.removeIf(u->u==null||!"content".equals(u.getScheme()));if(!l.isEmpty())confirm(l);}
        if(req==PICK_FOLDER&&data.getData()!=null){Uri tree=data.getData();if("content".equals(tree.getScheme())&&android.provider.DocumentsContract.isTreeUri(tree))new AlertDialog.Builder(this).setTitle("Send selected folder?").setMessage("The folder is packaged as a ZIP, preserving its files and subfolders. Originals are kept.").setNegativeButton("Cancel",null).setPositiveButton("Send",(d,w)->beginQueuedSend(null,tree,false)).show();}
        if(req==SAVE&&export!=null&&data.getData()!=null){File f=export;export=null;Uri dest=data.getData();worker.execute(()->{try(InputStream in=new FileInputStream(f);OutputStream out=getContentResolver().openOutputStream(dest,"w")){if(out==null)throw new IOException("Cannot save");copy(in,out);message("Saved "+f.getName());}catch(Exception e){message("Save failed: "+e.getMessage());}});}
    }
    private void confirm(List<Uri> input){
        List<Uri> list=new ArrayList<>(new LinkedHashSet<>(input));list.removeIf(u->u==null||!"content".equals(u.getScheme()));
        if(list.isEmpty()){message("No readable selected files");return;}
        if(OutgoingQueue.exists(queueDir())){message("Resume or cancel the existing outgoing queue first.");return;}
        if(working||ConnectionService.receiving||ConnectionService.returning||fileConfirmation!=null){message("Finish the current selection or transfer first.");return;}
        final Peer target=peer;if(target==null||revoked(target)){message("Pair the Mac first, then choose files again.");return;}
        if(ConnectionPolicy.paused()){message("Resume connection first");return;}
        fileConfirmation=new AlertDialog.Builder(this).setTitle("Send to paired Mac?").setMessage(list.size()+" selected file(s). Original files remain untouched.")
            .setNegativeButton("Cancel",null).setPositiveButton("Send",(d,w)->{if(peer!=null&&peer.token.equals(target.token)&&!revoked(peer))upload(list);else message("Pairing changed. Choose files again.");}).create();
        fileConfirmation.setOnDismissListener(d->fileConfirmation=null);fileConfirmation.show();
    }
    private synchronized void pair(String raw){pair(raw,true);}
    private JSONObject pairingJson(Peer p,BluetoothOfflineRoute.PairingChannel channel,String path,JSONObject body)throws Exception{
        if(channel==null)return json(p,"POST",path,body);
        DirectTransport.Reply r=channel.request(path,body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if(r.status!=200)throw new HttpError(r.status,"Pairing HTTP "+r.status);
        return new JSONObject(new String(r.body,java.nio.charset.StandardCharsets.UTF_8));
    }
    private synchronized void pair(String raw,boolean askBluetooth){if(working||ConnectionService.receiving||ConnectionService.returning||(peer!=null&&!authRejected))return;if(raw.isEmpty()||raw.length()>2048){message("Enter a valid pairing code");return;}if(askBluetooth&&raw.startsWith("dropshelf://pair?")&&Build.VERSION.SDK_INT>=31&&!BluetoothOfflineRoute.permissions(this)){pendingPairQr=raw;requestPermissions(new String[]{android.Manifest.permission.BLUETOOTH_CONNECT,android.Manifest.permission.BLUETOOTH_ADVERTISE},QR_BLUETOOTH_PERMISSION);return;}
        working=true;ConnectionService.uiBusy=true;message("Pairing…");worker.execute(()->{BluetoothOfflineRoute.PairingChannel channel=null;try{String invite; Peer provisional;
        String compact=raw.replaceAll("[\\s\\p{Pd}]", "").toUpperCase(Locale.ROOT);
        if(compact.matches("(?:[A-Z2-7]{12}|[A-Z2-7]{24})")){invite=compact;message("Finding Mac on the local network…");provisional=null;try{provisional=findPairUdp(compact);}catch(Exception e){android.util.Log.w("DropShelfConnect","Broadcast pairing unavailable",e);}if(provisional==null)provisional=findPair(compact);}
        else {Uri u=Uri.parse(raw);if(!"dropshelf".equals(u.getScheme())||!"pair".equals(u.getHost()))throw new IOException("Invalid pairing code");String host=u.getQueryParameter("host"),pin=u.getQueryParameter("pin"),service=u.getQueryParameter("service");invite=u.getQueryParameter("invite");int port=Integer.parseInt(u.getQueryParameter("port"));if(!ClientSafety.pairing(host,port,pin,invite,service))throw new IOException("Invalid pairing data");provisional=new Peer(host,port,pin,"",service,false);}
        if(raw.startsWith("dropshelf://pair?")){
            boolean viaBluetooth="127.0.0.1".equals(provisional.host);
            if(!viaBluetooth){try{
                Route route=selectRoute(provisional);
                if(route.network==null||!TransferRoutePolicy.localLan(route.label))throw new IOException("No existing LAN");
                try(DirectTransport probe=new DirectTransport(provisional.host,provisional.port,null,provisional.pin,"",route.network.getSocketFactory(),"pairing-preflight",route.label)){probe.verifyPeer(factory(provisional),3500);}
            }catch(IOException noLAN){if(TransferRoutePolicy.securityFailure(noLAN))throw noLAN;viaBluetooth=true;}}
            if(viaBluetooth){message("Pairing over Bluetooth · keep Mac Connect open");channel=new BluetoothOfflineRoute.PairingChannel(this,provisional);}
        }
        JSONObject j=pairingJson(provisional,channel,"/v1/pair",new JSONObject().put("invite",invite).put("name",Build.MANUFACTURER+" "+Build.MODEL));String requestId=j.getString("request"), approvalPin=j.getString("pin");message("Match this code on your Mac: "+approvalPin+" • approve on Mac");long deadline=SystemClock.elapsedRealtime()+120000;JSONObject claim=null;while(SystemClock.elapsedRealtime()<deadline){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();claim=pairingJson(provisional,channel,"/v1/claim",new JSONObject().put("request",requestId));if(!claim.getBoolean("pending"))break;Thread.sleep(1200);}if(claim==null||claim.getBoolean("pending"))throw new IOException("Pairing approval expired");Peer p=new Peer(provisional.host,provisional.port,provisional.pin,claim.getString("token"),claim.getString("service"),claim.getBoolean("permanent"));if(p.permanent)store(this,p);else getPreferences(MODE_PRIVATE).edit().remove("peer").apply();peer=p;if(channel!=null){channel.close();channel=null;}else BluetoothOfflineRoute.abort();boolean enableBT=p.permanent&&BluetoothOfflineRoute.permissions(this);getPreferences(MODE_PRIVATE).edit().putBoolean(BluetoothOfflineRoute.PREF,enableBT).putString(BluetoothOfflineRoute.TARGET,enableBT?p.guardKey:"").commit();runOnUiThread(()->{if(offlineBluetoothSwitch!=null)offlineBluetoothSwitch.setChecked(enableBT);});ConnectionPolicy.reset(SystemClock.elapsedRealtime());ConnectionPolicy.bindPeer(p.guardKey,false,SystemClock.elapsedRealtime());getPreferences(MODE_PRIVATE).edit().putBoolean("pairRevoked39",false).putBoolean("pause31",false).remove("remotePauseOwner19").remove("remotePause19").putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).apply();runOnUiThread(this::disableAutomaticClipboard);credentialReadFailed=false;publishBackground();authRejected=false;failedHeartbeats=0;android.util.Log.i("DropShelfConnect",p.permanent?"Trusted QR pairing saved":"Temporary QR pairing complete");message(p.permanent?"Trusted device paired":"Temporary session paired");runOnUiThread(()->{code.setText("");stopDiscovery();if(visible){discover();nextUiBeat=0;reconcileHeartbeat(true);}});
        }catch(Exception e){android.util.Log.w("DropShelfConnect","Pairing failed: "+e.getClass().getSimpleName()+(e instanceof HttpError?" HTTP "+((HttpError)e).code:""));message("Pairing failed: "+e.getMessage());}finally{if(channel!=null)channel.close();working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private void deviceTelemetryDialog(){
        final Peer target=peer;final String identity=AutoClipboard.identity(target);
        if(identity.isEmpty()||revoked(target)){message("Pair a trusted Mac first");return;}
        android.content.SharedPreferences prefs=MainActivity.prefs(this);
        boolean same=identity.equals(prefs.getString(DeviceTelemetry.TARGET,""));
        boolean[] selected={same&&prefs.getBoolean(DeviceTelemetry.BATTERY,false),same&&prefs.getBoolean(DeviceTelemetry.NOTIFICATIONS,false),same&&prefs.getBoolean(DeviceTelemetry.STORAGE,false)};
        new AlertDialog.Builder(this).setTitle("Share device status?").setMultiChoiceItems(new String[]{"Battery level and charging","Public notification app counts (no content)","Available storage (compatible engine required)"},selected,(d,i,on)->selected[i]=on)
          .setPositiveButton("Save",(d,w)->{if(!identity.equals(AutoClipboard.identity(peer))||revoked(target))return;prefs.edit().putString(DeviceTelemetry.TARGET,identity).putBoolean(DeviceTelemetry.BATTERY,selected[0]).putBoolean(DeviceTelemetry.NOTIFICATIONS,selected[1]).putBoolean(DeviceTelemetry.STORAGE,selected[2]).apply();DeviceTelemetry.settingsChanged();if(selected[1]&&!DeviceNotificationListener.available(this)){new AlertDialog.Builder(this).setTitle("Notification access required").setMessage("Android grants access to notifications. Connect only shares app identifiers and counts for public notifications; no titles, text, actions or images are sent. You can revoke access anytime in Android Settings.").setNegativeButton("Later",null).setPositiveButton("Open settings",(a,b)->{try{startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));}catch(RuntimeException e){message("Open Android notification access settings");}}).show();}message("Device status settings saved");})
          .setNeutralButton("Turn off all",(d,w)->{prefs.edit().putBoolean(DeviceTelemetry.BATTERY,false).putBoolean(DeviceTelemetry.NOTIFICATIONS,false).putBoolean(DeviceTelemetry.STORAGE,false).apply();DeviceTelemetry.settingsChanged();message("Sharing stopped · remote status expires within 90 seconds if offline");}).setNegativeButton("Cancel",null).show();
    }
    private JSONObject heartbeatWithFallback(Peer p)throws Exception {
        String path=ConnectionPolicy.heartbeat(); Route route=selectRoute(p);
        try { return new JSONObject(new String(requestOnRoute(p,route,"GET",path,null,0,null),java.nio.charset.StandardCharsets.UTF_8)); }
        catch(IOException e) {
            if(!AdaptiveRecovery.heartbeatFallback(TransferRoutePolicy.localLan(route.label),BluetoothOfflineRoute.eligible(this,p),peer==p&&!destroyed&&!revoked(p)&&!PairingRecovery.rejected(p.guardKey),!working&&!ConnectionService.receiving&&!ConnectionService.returning&&ownUiConnection(),(!ConnectionPolicy.mayOpenBluetooth(SystemClock.elapsedRealtime())&&!BluetoothOfflineRoute.controlChannelOpen())||directRequested,e))throw e;
            android.util.Log.i("DropShelfConnect","LAN heartbeat failed; trying authenticated Bluetooth immediately");
            return new JSONObject(new String(requestOnRoute(p,new Route(null,"Bluetooth"),"GET",path,null,0,null),java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    private void heartbeat(){
        Peer p=peer;if(destroyed||p==null||forgettingPeer!=null||revoked(p)||(authRejected&&working)||("Bluetooth".equals(routeLabel)&&working)||ConnectionService.receiving||(!activeConnection()&&!working))return;
        if(!ownUiConnection())return;
        long started=SystemClock.elapsedRealtime();ConnectionPolicy.update(started);if(!UiWorkPolicy.heartbeatDue(working,started,nextUiBeat,lastUiHeartbeatAttempt))return;lastUiHeartbeatAttempt=started;
        try {
            JSONObject reply=heartbeatWithFallback(p);
            if(peer!=p||destroyed||forgettingPeer!=null||revoked(p)||(!activeConnection()&&!working)||!ownUiConnection())return;
            if(!reply.optBoolean("ok"))throw new IOException("Heartbeat rejected");
            supportsTransferCancel=reply.optInt("transferCancelAPI",0)>=1;boolean remoteSupported=!"Bluetooth".equals(routeLabel)&&reply.optInt("remoteFilesAPI",0)==1;boolean previewSupported=remoteSupported&&reply.optInt("remotePreviewAPI")==1;if(supportsRemoteFiles!=remoteSupported||supportsRemotePreview!=previewSupported){supportsRemoteFiles=remoteSupported;supportsRemotePreview=previewSupported;refreshOnUi();}boolean wasPaused=ConnectionPolicy.paused();if(!observeRemotePause(this,p,reply,started))return; if(ConnectionPolicy.macPaused!=reply.optBoolean("macPaused"))return; if(wasPaused!=ConnectionPolicy.paused() || (ConnectionPolicy.macPaused && !ConnectionPolicy.pauseReported())) { try { long ackStart=SystemClock.elapsedRealtime(); JSONObject ack=heartbeatWithFallback(p); if(peer==p&&!destroyed&&ownUiConnection()&&observeRemotePause(this,p,ack,ackStart))ConnectionPolicy.notePauseReported(); } catch(Exception ignored){ /* persisted pause remains enforced; retry control only */ } }
            String returnId=reply.optString("directReturn","");if(directRequested&&returnId.matches("[a-f0-9]{32}")&&!working&&ConnectionService.beginReturn()){try{json(p,"POST","/v1/direct-return",new JSONObject().put("id",returnId));ConnectionService.returnToRouter(this);nextUiBeat=SystemClock.elapsedRealtime()+3000;return;}catch(Exception e){ConnectionService.returning=false;throw e;}}nextUiBeat=SystemClock.elapsedRealtime()+ConnectionPolicy.interval();if(ConnectionPolicy.paused()){connected=false;lastHeartbeat=0;}else if(wasPaused){nextUiBeat=0;}if(!ConnectionPolicy.paused()&&!directRequested)markSuccess(p,routeLabel);refreshOnUi();
            if(!working&&visible&&!"Bluetooth".equals(routeLabel)&&reply.optInt("deviceTelemetryAPI",0)==1)DeviceTelemetry.publish(this,p,()->peer==p&&!revoked(p)&&visible&&!working&&!destroyed&&!ConnectionPolicy.paused(),reply.optInt("deviceStorageAPI",0)>=1,body->json(p,"POST","/v1/device-telemetry",body));
            if(!ConnectionPolicy.paused()&&(!"Bluetooth".equals(routeLabel)||BluetoothOfflineRoute.clipboardReady())&&p.permanent&&autoCopyText&&visible&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this)){
                try { ClipboardDelivery.poll(this,AutoClipboard.identity(p),reply.optInt("clipboardAPI",1)>=2,()->peer==p&&!revoked(p)&&autoCopyText&&visible&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&!ConnectionPolicy.paused()&&!destroyed&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this),(method,path,body)->json(p,method,path,body)); } catch(Exception ignored) { /* Optional channel must not mark connection offline. */ }
            }
        }catch(Exception e){
            if(peer!=p||destroyed||forgettingPeer!=null||revoked(p))return;
            long retryDelay=ConnectionPolicy.failure(SystemClock.elapsedRealtime());
            retryDelay=ForgetPolicy.boundedRetry(retryDelay,AdaptiveRecovery.retryDelay(retryDelay,!directRequested&&!working&&BluetoothOfflineRoute.eligible(this,p),ConnectionPolicy.paused(),!TransferRoutePolicy.securityFailure(e)&&!(e instanceof HttpError)));
            nextUiBeat=SystemClock.elapsedRealtime()+retryDelay;
            android.util.Log.w("DropShelfConnect","Heartbeat failure: "+e.getClass().getSimpleName()+ (e instanceof HttpError?" HTTP "+((HttpError)e).code:""));
            synchronized(this){
                if(peer!=p)return;
                if(e instanceof HttpError && ((HttpError)e).code==401){if(PairingRecovery.rejected(p.guardKey)){authRejected=true;connected=false;lastHeartbeat=0;}refreshOnUi();return;}
                if(lastHeartbeat>started)return;
                failedHeartbeats++;
                if(failedHeartbeats>=3 && SystemClock.elapsedRealtime()-lastHeartbeat>=(working?25000:15000)){boolean changed=connected;connected=false;if(changed){android.util.Log.i("DropShelfConnect","Connection offline after missed checks");refreshOnUi();}}
            }
            if(!ConnectionPolicy.paused()&&!connected&&!working&&directReady()&&!TransferRoutePolicy.securityFailure(e)){discoverDirect();if(!(e instanceof HttpError))DirectSession.recoverInvitation(p,DirectSession.get());}
        }
    }
    private volatile long lastBluetoothOfferPoll;
    private void poll(){lastBluetoothOfferPoll=SystemClock.elapsedRealtime();Peer p=peer;try{if(p==null||PairingRecovery.rejected(p.guardKey))return;JSONArray list=json(p,"GET","/v1/offers",null).getJSONArray("offers");runOnUiThread(()->{if(destroyed||peer!=p)return;if(offerCount!=list.length()){offerCount=list.length();refreshControls();}});if(!ConnectionPolicy.paused()&&peer==p&&activeConnection()&&ownUiConnection()&&!ConnectionService.receiving&&autoReceiveEnabled&&list.length()>0&&SystemClock.elapsedRealtime()>=nextAutoReceive&&hasEligibleOffer(p,list))receiveFiles(false);}catch(Exception e){if(peer==p&&!destroyed)android.util.Log.w("DropShelfConnect","Offer poll failed: "+e.getClass().getSimpleName());}}
    private synchronized void sendText(String text){if(ConnectionPolicy.paused()){message("Resume connection first");return;}if(working||ConnectionService.receiving||ConnectionService.returning||peer==null){message("Pair first or wait for current transfer");return;}if(text.isEmpty()||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>256*1024){message("Text must be 1–256 KiB");return;}working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;worker.execute(()->{try{JSONObject body=new JSONObject().put("id",id()).put("text",text);retry(original,p->json(p,"POST","/v1/text",body));message("Text sent to Mac");runOnUiThread(()->{rememberSharedText(AutoClipboard.identity(original),text);if(!destroyed&&textInput!=null&&textInput.getText().toString().equals(text))textInput.setText("");});}catch(Exception e){message("Text send failed: "+e.getMessage());}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private synchronized void upload(List<Uri> list){beginQueuedSend(new ArrayList<>(new LinkedHashSet<>(list)),null,false);}
    private void cancelQueued(){
        if(working)return;
        new AlertDialog.Builder(this).setTitle("Cancel queued transfer?").setMessage("Completed files remain on Mac. Pending files are cancelled remotely when supported. You can discard local staging if the original Mac is no longer reachable.")
            .setNegativeButton("Keep queue",null).setPositiveButton("Cancel transfer",(d,w)->beginQueuedSend(null,null,true))
            .setNeutralButton("Discard local only",(d,w)->new AlertDialog.Builder(this).setTitle("Discard local queue?").setMessage("This will remove staged copies only. A partial transfer may remain on Mac; remote cancellation is not confirmed.").setNegativeButton("Keep",null).setPositiveButton("Discard",(a,b)->discardLocalQueue()).show()).show();
    }
    private synchronized void discardLocalQueue(){if(working||!OutgoingQueue.LOCK.tryLock())return;try{OutgoingQueue.discardLocal(queueDir());message("Local queue discarded · Mac may still have pending data");}catch(Exception e){message("Could not discard queue: "+e.getMessage());}finally{OutgoingQueue.LOCK.unlock();refreshControls();}}
    private void checkSendCancelled() throws InterruptedIOException {if(cancelSendRequested||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Sending stopped");}
    private void checkQueueRunning(Peer original)throws IOException {checkSendCancelled();Peer actual=current(original);if(!original.pin.equals(actual.pin)||!original.service.equals(actual.service))throw new IOException("Mac identity changed");if(pauseSendRequested||ConnectionPolicy.localPaused)throw new InterruptedIOException("Transfer paused");}
    private String stagedHash(File file,Peer original)throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[] b=new byte[256*1024];int n;while((n=in.read(b))!=-1){checkQueueRunning(original);md.update(b,0,n);}}checkQueueRunning(original);return hex(md.digest());
    }
    private long lastSpaceCheck;
    private void checkStaging(Peer original,File dir)throws IOException {
        checkQueueRunning(original);long now=SystemClock.elapsedRealtime();if(now-lastSpaceCheck>=1000){lastSpaceCheck=now;if(dir.getUsableSpace()<64L*1024*1024)throw new IOException("Not enough free space for staging (64 MiB reserve)");}
    }
    private OutgoingQueue prepareQueue(List<Uri> list,Uri tree,Peer original)throws Exception {
        File dir=queueDir();if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create outgoing storage");
        if(OutgoingQueue.exists(dir))throw new IOException("Resume the existing queue first");OutgoingQueue.cleanStaging(dir);lastSpaceCheck=-1000;checkStaging(original,dir);
        if(tree==null&&(list==null||list.isEmpty()||list.size()>OutgoingQueue.MAX_ITEMS))throw new IOException("Select 1–100 files per batch");
        List<OutgoingQueue.Item> items=new ArrayList<>();boolean saved=false;
        try{
            if(tree!=null){String uid=id();File file=new File(dir,uid+".part");String doc=android.provider.DocumentsContract.getTreeDocumentId(tree);Uri root=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,doc);String folder=FolderArchive.segment(name(root));
                transferMessage("Preparing folder archive · "+folder,-1);
                try(FolderArchive.Writer zip=new FolderArchive.Writer(new FileOutputStream(file))){archiveDocument(tree,doc,folder,zip,0,original,new HashSet<String>());}
                try(RandomAccessFile f=new RandomAccessFile(file,"rw")){f.getFD().sync();}
                checkQueueRunning(original);items.add(new OutgoingQueue.Item(uid,folder+".zip",stagedHash(file,original),file.length()));
            }else for(Uri uri:list){checkQueueRunning(original);String uid=id(),filename=name(uri);File file=new File(dir,uid+".part");transferMessage("Preparing "+(items.size()+1)+"/"+list.size()+" · "+filename,-1);MessageDigest md=MessageDigest.getInstance("SHA-256");
                try(InputStream in=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(file)){if(in==null)throw new IOException("Cannot read selection");TransferIO.copyHash(in,out,md,()->checkStaging(original,dir));out.getFD().sync();}items.add(new OutgoingQueue.Item(uid,filename,hex(md.digest()),file.length()));}
            OutgoingQueue q=new OutgoingQueue(dir,id(),queueIdentity(original),items,0,false);q.save();saved=true;return q;
        }finally{if(!saved)OutgoingQueue.cleanStaging(dir);}
    }
    private void archiveDocument(Uri tree,String doc,String path,FolderArchive.Writer zip,int depth,Peer original,Set<String> ancestors)throws Exception {
        checkQueueRunning(original);if(depth>FolderArchive.MAX_DEPTH||!ancestors.add(doc))throw new IOException("Folder recursion limit");
        try{zip.entry(path,true,null,()->checkStaging(original,queueDir()));Uri children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,doc);
            String[] cols={android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE};
            try(Cursor c=getContentResolver().query(children,cols,null,null,null)){if(c==null)throw new IOException("Cannot read folder");while(c.moveToNext()){checkQueueRunning(original);String child=c.getString(0),childPath=path+"/"+FolderArchive.segment(c.getString(1));if(android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)))archiveDocument(tree,child,childPath,zip,depth+1,original,ancestors);else{Uri u=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,child);try(InputStream in=getContentResolver().openInputStream(u)){zip.entry(childPath,false,in,()->checkStaging(original,queueDir()));}}}}
        }finally{ancestors.remove(doc);}
    }
    private void cancelRemoteQueue(OutgoingQueue q,Peer original)throws Exception {
        if(!q.target.equals(queueIdentity(original)))throw new IOException("Queue belongs to another pairing");
        q.cancelling=true;q.save();
        JSONObject info=retry(original,p->json(p,"GET","/v1/ping",null));
        // Use only the authenticated current engine capability.
        if(info.optInt("transferCancelAPI",0)<1)throw new IOException("Engine cannot confirm cancellation; use Discard local only if needed");
        try{JSONObject result=retry(original,p->json(p,"POST","/v1/transfer-cancel",new JSONObject().put("batch",q.batch).put("direction","incoming")));message("Cancelled · "+result.optInt("completed")+" completed file(s) kept");}
        catch(HttpError e){if(e.code!=404)throw e;message("Cancelled · no remote batch found");}q.discard();
    }
    private synchronized void beginQueuedSend(List<Uri> list,Uri tree,boolean cancelOnly){
        if(working||ConnectionService.receiving||ConnectionService.returning||peer==null||revoked(peer)||authRejected){message("Pair the Mac or wait for the current transfer");return;}
        if(ConnectionPolicy.paused()&&!cancelOnly){message("Resume connection first");return;}
        working=true;sendingFiles=true;cancelSendRequested=false;pauseSendRequested=false;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;
        worker.execute(()->{OutgoingQueue q=null;boolean locked=OutgoingQueue.LOCK.tryLock();try{
            if(!locked)throw new IOException("Another client operation is finishing");
            q=(list!=null||tree!=null)?prepareQueue(list,tree,original):OutgoingQueue.load(queueDir());
            if(!q.target.equals(queueIdentity(original)))throw new IOException("Queue belongs to the original pairing; discard locally or reconnect that pairing");
            if(cancelOnly||q.cancelling){cancelRemoteQueue(q,original);return;}
            final String batch=q.batch;boolean fresh=list!=null||tree!=null;while(q.next<q.items.size()){
                checkQueueRunning(original);OutgoingQueue.Item entry=q.items.get(q.next);String uid=entry.id,name=entry.name,item=(q.next+1)+"/"+q.items.size()+" · "+name;File tmp=q.file(entry);
                if(!tmp.isFile()||tmp.length()!=entry.size||(!fresh&&!stagedHash(tmp,original).equals(entry.sha)))throw new IOException("Staged file missing or modified; original files are untouched");
                checkQueueRunning(original);JSONObject manifest=new JSONObject().put("id",uid).put("batch",batch).put("name",name).put("size",entry.size).put("sha",entry.sha);String path="/v1/uploads/"+uid;
                JSONObject st=retry(original,p->json(p,"POST","/v1/uploads",manifest));try(RandomAccessFile f=new RandomAccessFile(tmp,"r")){int failures=0;TransferRoutePolicy chunks=new TransferRoutePolicy();long started=SystemClock.elapsedRealtime(),lastUI=0,initial=st.getLong("offset");byte[] bytes=new byte[(int)Math.min(CHUNK,f.length())];while(!st.getBoolean("done")){checkQueueRunning(original);long off=st.getLong("offset");if(off<0||off>f.length())throw new IOException("Invalid remote offset");if(off==f.length()){transferMessage("Verifying "+item+" on Mac",-1);JSONObject finished=retry(original,p->json(p,"POST",path+"/finish",new JSONObject()));if(!finished.getBoolean("done")||finished.getLong("offset")!=f.length())throw new IOException("Delivery not confirmed");st=finished;break;}Peer transferPeer=current(original);Route transferRoute=selectRoute(transferPeer);int count=TransferIO.chunkLength(off,f.length(),Math.min(bytes.length,chunks.capacity(transferRoute.label)));f.seek(off);f.readFully(bytes,0,count);long chunkStart=SystemClock.elapsedRealtime();try{JSONObject ack=new JSONObject(new String(requestOnRoute(transferPeer,transferRoute,"PUT",path+"?offset="+off,bytes,count,"application/octet-stream"),java.nio.charset.StandardCharsets.UTF_8));long next=ack.getLong("offset");if(next!=off+count)throw new IOException("Unexpected acknowledgement");st=new JSONObject().put("offset",next).put("done",false);failures=0;chunks.succeeded(transferRoute.label,count,SystemClock.elapsedRealtime()-chunkStart);}catch(IOException e){checkQueueRunning(original);if(TransferRoutePolicy.securityFailure(e)||e instanceof HttpError && ((HttpError)e).code!=409)throw e;chunks.failed(transferRoute.label,e);if(++failures>=5)throw e;Thread.sleep(Math.min(4000,500L<<failures));st=retry(original,p->json(p,"GET",path,null));}long now=SystemClock.elapsedRealtime();if(now-lastUI>=250||st.getLong("offset")==f.length()){lastUI=now;long sent=st.getLong("offset");transferMessage("Sending "+item+" · "+TransferIO.percent(sent,f.length())+"% · "+rate(sent-initial,now-started)+TransferIO.eta(sent-initial,f.length()-sent,now-started),TransferIO.percent(sent,f.length()));}}if(!st.getBoolean("done")||st.getLong("offset")!=f.length())throw new IOException("Delivery not confirmed");}

                recordSent(uid,name,entry.size);q.advance();
            }q.discard();message("Sent · all queued files verified on Mac");
        }catch(Exception e){
            if(locked&&q!=null&&cancelSendRequested){try{cancelRemoteQueue(q,original);}catch(Exception failure){message("Cancellation pending · "+failure.getMessage());}}
            else if(q!=null)message((pauseSendRequested?"Paused":"Queue retained")+" · tap Resume / retry queue. "+(e.getMessage()==null?"":e.getMessage()));
            else message(cancelSendRequested?"Cancelled before sending":"Preparation stopped: "+e.getMessage());
        }finally{if(locked)OutgoingQueue.LOCK.unlock();sendingFiles=false;cancelSendRequested=false;pauseSendRequested=false;working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});
    }
    private boolean hasEligibleOffer(Peer p,JSONArray offers){long now=SystemClock.elapsedRealtime();for(int i=0;i<offers.length();i++){JSONObject offer=offers.optJSONObject(i);if(ReceiveRetryPolicy.SHARED.eligible(p.guardKey,offer==null?"":offer.optString("id",""),now,false))return true;}return false;}
    private void receiveFiles(){receiveFiles(true);}
    private synchronized void receiveFiles(boolean manual){if(ConnectionPolicy.paused())return;if(working||ConnectionService.receiving||ConnectionService.returning||peer==null)return;working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;worker.execute(()->{try{JSONArray arr=retry(original,p->json(p,"GET","/v1/offers",null)).getJSONArray("offers");int completed=0,failed=0,skipped=0;for(int k=0;k<arr.length();k++){if(ConnectionPolicy.paused())break;current(original);JSONObject j=arr.optJSONObject(k);String uid=j==null?"":j.optString("id","");if(!ReceiveRetryPolicy.SHARED.eligible(original.guardKey,uid,SystemClock.elapsedRealtime(),manual)){skipped++;continue;}try{if(j==null)throw new IOException("Invalid manifest");uid=j.getString("id");String name=safe(j.getString("name")),sha=j.getString("sha");long size=j.getLong("size");if(!uid.matches("[a-f0-9]{32}")||size<0||size>TransferIO.MAX_FILE||!sha.matches("[a-f0-9]{64}"))throw new IOException("Invalid manifest");File dir=new File(inbox,uid);TransferIO.prepareReceiveDirectory(dir);TransferIO.prepareReceiveDirectory(parts);File finalFile=new File(dir,name),tmp=new File(parts,uid+".part");String path="/v1/offers/"+uid;
        if(finalFile.exists()&&(!finalFile.isFile()||finalFile.length()!=size||!hash(finalFile).equals(sha)))throw new IOException("Existing received file differs; it has been kept");
        if(!finalFile.exists()){transferMessage("Preparing receive · "+(k+1)+"/"+arr.length()+" · "+name,-1);MessageDigest md=MessageDigest.getInstance("SHA-256");try(RandomAccessFile f=TransferIO.openReceivePartial(tmp)){if(f.length()>size)f.setLength(0);long initial=f.length(),started=SystemClock.elapsedRealtime(),lastUI=0;TransferRoutePolicy chunks=new TransferRoutePolicy();f.seek(0);byte[] prefix=new byte[262144];long remain=initial;while(remain>0){int count=(int)Math.min(prefix.length,remain);f.readFully(prefix,0,count);md.update(prefix,0,count);remain-=count;}while(f.length()<size){if(ConnectionPolicy.paused())throw new InterruptedIOException("Receive paused");long off=f.length();byte[] b=retry(original,p->{Route chunkRoute=selectRoute(p);int capacity=chunks.requestSize(chunkRoute.label,size-off);long begin=SystemClock.elapsedRealtime();try{byte[] data=requestOnRoute(p,chunkRoute,"GET",path+"?offset="+off+"&length="+capacity,null,0,null);if(data.length==0||data.length>size-off||data.length>capacity)throw new IOException("Invalid chunk");chunks.succeeded(chunkRoute.label,data.length,SystemClock.elapsedRealtime()-begin);return data;}catch(IOException e){chunks.failed(chunkRoute.label,e);throw e;}});f.seek(off);f.write(b);if(TransferIO.checkpointBeforeFinal(off,f.length(),size))f.getFD().sync();md.update(b);long now=SystemClock.elapsedRealtime();if(now-lastUI>=250||f.length()==size){lastUI=now;transferMessage("Receiving "+(k+1)+"/"+arr.length()+" · "+name+" · "+TransferIO.percent(f.length(),size)+"% · "+rate(f.length()-initial,now-started)+TransferIO.eta(f.length()-initial,size-f.length(),now-started),TransferIO.percent(f.length(),size));}}f.getFD().sync();}if(!hex(md.digest()).equals(sha)){tmp.delete();throw new IOException("File hash mismatch");}TransferIO.publishVerified(tmp,finalFile);}
        if(ConnectionPolicy.paused())throw new InterruptedIOException("Receive paused");
        retry(original,p->json(p,"POST",path+"/finish",new JSONObject().put("sha",sha)));
        ReceiveRetryPolicy.SHARED.succeeded(original.guardKey,uid);completed++;
        if("text".equals(j.optString("kind"))&&autoCopyText&&size<=256*1024){try(InputStream in=new FileInputStream(finalFile)){String value=new String(read(in,256*1024),java.nio.charset.StandardCharsets.UTF_8);runOnUiThread(()->{if(visible&&hasWindowFocus()&&autoCopyText&&!ConnectionPolicy.paused()&&!destroyed&&peer!=null&&peer.token.equals(original.token)&&peer.permanent&&!revoked(peer)){ClipboardSync.apply(this,value);}});}}
        runOnUiThread(this::refreshDownloads);}
        catch(Exception e){if(ConnectionPolicy.paused()||revoked(original)||ReceiveRetryPolicy.sessionFailure(e))throw e;ReceiveRetryPolicy.SHARED.failed(original.guardKey,uid,SystemClock.elapsedRealtime());failed++;android.util.Log.w("DropShelfConnect","Foreground receive item failed: "+ReceiveRetryPolicy.detail(e));}}
        message(ConnectionPolicy.paused()?"Receive paused":failed+skipped>0?completed+" verified · "+(failed+skipped)+" waiting to retry":"Received and verified");}catch(Exception e){nextAutoReceive=SystemClock.elapsedRealtime()+30000;android.util.Log.w("DropShelfConnect","Foreground receive session failed: "+ReceiveRetryPolicy.detail(e));message("Receive paused: "+ReceiveRetryPolicy.detail(e)+". Retry when reachable.");}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private interface Op<T>{T run(Peer p)throws Exception;}
    private Peer current(Peer original)throws IOException{Peer p=peer;if(p==null||revoked(p)||!p.token.equals(original.token))throw new HttpError(401,"Pairing changed");return p;}
    private <T>T retry(Peer original,Op<T> op)throws Exception{IOException last=null;for(int i=0;i<5;i++){try{return op.run(current(original));}catch(HttpError|javax.net.ssl.SSLException e){throw e;}catch(IOException e){if(TransferRoutePolicy.securityFailure(e))throw e;last=e;if(i<4)Thread.sleep(Math.min(4000,500L<<i));}}throw last;}
    private static class HttpError extends IOException{final int code;HttpError(int code,String s){super(s);this.code=code;}}
    private JSONObject json(Peer p,String method,String path,JSONObject body)throws Exception{return new JSONObject(new String(request(p,method,path,body==null?null:body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),"application/json"),java.nio.charset.StandardCharsets.UTF_8));}
    private static String cachedPin=""; private static SSLSocketFactory cachedFactory;
    static synchronized SSLSocketFactory factory(Peer p)throws Exception{if(p.pin.equals(cachedPin)&&cachedFactory!=null)return cachedFactory;SSLContext context=SSLContext.getInstance("TLS");context.init(null,new TrustManager[]{new X509TrustManager(){public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}public void checkClientTrusted(X509Certificate[] c,String a)throws CertificateException{throw new CertificateException("Client certificates not used");}public void checkServerTrusted(X509Certificate[] c,String a)throws CertificateException{try{if(c==null||c.length==0)throw new CertificateException("No certificate");c[0].checkValidity();if(!MessageDigest.isEqual(hex(MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())).getBytes(java.nio.charset.StandardCharsets.US_ASCII),p.pin.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new CertificateException("Mac identity changed");}catch(GeneralSecurityException e){throw new CertificateException(e);}}}},new SecureRandom());cachedFactory=context.getSocketFactory();cachedPin=p.pin;return cachedFactory;}
    private byte[] request(Peer p,String method,String path,byte[] body,String content)throws Exception {
        return request(p,method,path,body,body==null?0:body.length,content);
    }
    private byte[] request(Peer p,String method,String path,byte[] body,int bodyLength,String content)throws Exception {
        return requestOnRoute(p,selectRoute(p),method,path,body,bodyLength,content);
    }
    private byte[] requestOnRoute(Peer p,Route route,String method,String path,byte[] body,int bodyLength,String content)throws Exception {
        if(revoked(p))throw new HttpError(401,"Pairing ended");
        if(forgetPending(this,p)&&!(forgettingPeer==p&&path.equals("/v1/unpair")))throw new InterruptedIOException("Pairing forgotten");
        if(!p.token.isEmpty()&&!ConnectionPolicy.mayUseRequest(path))throw new InterruptedIOException("Sharing paused");
        if(directRequested!=route.label.equals("Direct Wi-Fi")||("Private VPN".equals(route.label)&&!vpnAllowed))throw new InterruptedIOException("Route policy changed");
        try {
            if("Bluetooth".equals(route.label)){
                DirectTransport.Reply response=BluetoothOfflineRoute.request(this,p,method,path,body,bodyLength,content,30000,CHUNK+65536);
                if(response.status!=200){if(response.status==401)handleRejection(p,response);throw new HttpError(response.status,"HTTP "+response.status);}
                if(revoked(p)||forgetPending(this,p)&&!path.equals("/v1/unpair"))throw new HttpError(401,"Pairing ended");if(!path.startsWith("/v1/ping?heartbeat=1"))markSuccess(p,route.label);else routeLabel=route.label;return response.body;
            }
            // Keep Bluetooth available until the replacement has passed pinned TLS and authorization.
            DirectTransport connection=directConnections.get();
            javax.net.SocketFactory bound=route.network==null?null:route.network.getSocketFactory();
            if(route.proof!=null)route.proof.verify(this);
            String routeKey=route.label+":"+(route.proof!=null?route.proof.key():route.network==null?"direct":route.network.toString());
            if(connection==null||!connection.matches(p.host,p.port,route.source,p.pin,p.token,routeKey)){
                if(connection!=null){connection.close();openDirect.remove(connection);}
                connection=new DirectTransport(p.host,p.port,route.source,p.pin,p.token,bound,routeKey,route.label);
                directConnections.set(connection);openDirect.add(connection);
            }
            openDirect.add(connection);
            DirectTransport.Reply response=connection.request(factory(p),method,path,body,bodyLength,content,UiWorkPolicy.controlTimeout(method,path,method.equals("POST")&&path.startsWith("/v1/uploads/")&&path.endsWith("/finish")?120000:30000),CHUNK+65536);
            if(response.status!=200){if(response.status==401)handleRejection(p,response);throw new HttpError(response.status,"HTTP "+response.status);}
            if(revoked(p)||forgetPending(this,p)&&!path.equals("/v1/unpair"))throw new HttpError(401,"Pairing ended");
            if(route.proof!=null){try{route.proof.verify(this);}catch(IOException lost){connection.abort();invalidateRoute();throw lost;}if(!directRequested)throw new InterruptedIOException("Direct route changed");}
            if(p.token.length()>0&&peer==p&&forgettingPeer==null&&!revoked(p)&&!authRejected&&directRequested==route.label.equals("Direct Wi-Fi")){
                if(route.network!=null)AceRouteHealth.SHARED.verified(p.guardKey,p.host+":"+p.port,route.network.toString());
                if(TransferRoutePolicy.localLan(route.label))BluetoothOfflineRoute.preferNetwork(p.guardKey,SystemClock.elapsedRealtime());
                if(route.source!=null)ConnectionService.setDirectSource(route.source);
            }if(route.proof!=null||!path.startsWith("/v1/ping?heartbeat=1"))markSuccess(p,route.label,route.proof==null?null:route.proof.session);else routeLabel=route.label;return response.body;
        } catch(IOException e){if(route.proof!=null&&TransferRoutePolicy.securityFailure(e))DirectSession.noteSecurityFailure(route.proof.session);if((TransferRoutePolicy.networkFailure(e)||(TransferRoutePolicy.bluetooth(route.label)&&!(e instanceof HttpError)&&!TransferRoutePolicy.securityFailure(e)&&!(e instanceof InterruptedIOException)))&&(!working||!path.startsWith("/v1/ping?heartbeat=1")))markRouteFailure(p,route,e);throw e;}
    }
    private synchronized void markSuccess(Peer p,String route){markSuccess(p,route,null);}
    private synchronized void markSuccess(Peer p,String route,DirectSession.State session){if("Direct Wi-Fi".equals(route)&&(session==null||session!=DirectSession.get()))return;if(!p.token.isEmpty()&&peer==p&&forgettingPeer==null&&!ConnectionPolicy.paused()&&!revoked(p)&&!PairingRecovery.rejected(p.guardKey)&&directRequested==route.equals("Direct Wi-Fi")){boolean changed=authRejected||!connected||!route.equals(routeLabel);authRejected=false;lastHeartbeat=SystemClock.elapsedRealtime();failedHeartbeats=0;connected=true;routeLabel=route;if("Direct Wi-Fi".equals(route))DirectSession.noteVerified(session);if(changed){android.util.Log.i("DropShelfConnect","Authenticated connection: "+route);refreshOnUi();}}}
    private void closeDirectConnections(){BluetoothOfflineRoute.abort();for(DirectTransport c:openDirect)c.abort();openDirect.clear();}
    private static byte[] read(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Response too large");out.write(b,0,n);}return out.toByteArray();}
    static String rate(long bytes,long ms){double perSecond=bytes/Math.max(0.001,ms/1000.0);return perSecond<1000000?String.format(Locale.ROOT,"%.1f KB/s",perSecond/1000.0):String.format(Locale.ROOT,"%.1f MB/s",perSecond/1000000.0);}
    private static void copy(InputStream in,OutputStream out)throws IOException{byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
    private static String id(){return UUID.randomUUID().toString().replace("-","");}
    static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
    static String hash(File f)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[262144];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest());}
    static String safe(String s){s=s.replace('\\','/');s=s.substring(s.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}]","");return s.isEmpty()||s.equals(".")||s.equals("..")?"File":s;}
    private String name(Uri u){try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return safe(c.getString(0));}catch(Exception ignored){}return "File";}
    @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putInt("page",activePage);state.putInt("historyFilter",historyFilter);state.putString("historyQuery",historySearch.getText().toString());state.putString("draft",textInput.getText().toString());state.putBoolean("composer",textComposer.getVisibility()==View.VISIBLE);}
    @Override public void onBackPressed(){if(activePage==2&&settingsDetail>=0){showSettingsDetail(-1);return;}if(activePage==0&&textComposer.getVisibility()==View.VISIBLE){closeComposer();return;}if(activePage!=0){showPage(0);return;}super.onBackPressed();}
    private void clearPageInputFocus(){
        View focused=getCurrentFocus();if(focused instanceof EditText){android.view.inputmethod.InputMethodManager keyboard=getSystemService(android.view.inputmethod.InputMethodManager.class);if(keyboard!=null)keyboard.hideSoftInputFromWindow(focused.getWindowToken(),0);focused.clearFocus();}
        if(activePage>=0&&pages[activePage]!=null)pages[activePage].requestFocus();
    }
    private void openTextComposer(boolean paste){
        if(quickText==null||!quickText.isEnabled())return;
        textComposer.setVisibility(View.VISIBLE);textInput.requestFocus();
        if(paste&&pasteButton.isEnabled())pasteButton.performClick();
        pageScrolls[0].post(()->{pageScrolls[0].smoothScrollTo(0,actionsCard.getTop()+textComposer.getTop());if(!paste&&textInput.isEnabled()){android.view.inputmethod.InputMethodManager keyboard=getSystemService(android.view.inputmethod.InputMethodManager.class);if(keyboard!=null)keyboard.showSoftInput(textInput,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);}});
    }
    private void showPage(int page){
        boolean changed=activePage!=page;if(!changed){if(page==1)refreshDownloads();if(page==2&&settingsDetail>=0)showSettingsDetail(-1);return;}clearPageInputFocus();activePage=page;
        // Tab navigation is local UI work, not a network lifecycle event.
        // The normal heartbeat and onStart recovery remain active.
        refreshControls();
        for(int i=0;i<5;i++){
            boolean selected=i==page;pageScrolls[i].setVisibility(selected?View.VISIBLE:View.GONE);
            int tint=color(selected?R.color.ds_accent_ink:R.color.ds_secondary);navLabels[i].setTextColor(tint);navIcons[i].setInk(tint);
            navItems[i].setSelected(selected);navIcons[i].setBackground(null);navItems[i].setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(isDark()?0x22FFFFFF:0x16000000),shape(color(selected?R.color.ds_nav_selected:R.color.ds_card),19),shape(android.graphics.Color.WHITE,19)));navLabels[i].setTypeface(android.graphics.Typeface.create(selected?"sans-serif-medium":"sans-serif",0));
        }
        if(page==2){showSettingsDetail(-1);refreshAutoClipboardStatus();}
        if(page==1)refreshDownloads();else {uiHandler.removeCallbacks(historySearchRender);if(changed)releaseHistory();}
        pageScrolls[page].setAlpha(1f);pages[page].requestFocus();
    }
    private void refreshDownloads(){
        if(destroyed||!visible||activePage!=1)return;
        historyGeneration++;
        if(historyScanning){historyDirty=true;return;}
        historyScanning=true;historyDirty=false;
        final java.util.concurrent.atomic.AtomicBoolean cancellation=new java.util.concurrent.atomic.AtomicBoolean();historyCancellation=cancellation;
        final long generation=historyGeneration;
        final Set<String> hidden=new HashSet<>(getPreferences(MODE_PRIVATE).getStringSet("hiddenHistory31",Collections.emptySet()));
        hidden.addAll(getPreferences(MODE_PRIVATE).getStringSet("deletedHistory112",Collections.emptySet()));
        if(!historyLoaded)historyCount.setText("Loading received files…");
        historyWorker.execute(()->{
            List<HistoryIndex.Entry> result=null;
            try{result=HistoryIndex.scan(inbox,hidden,cancellation::get);}catch(RuntimeException e){android.util.Log.w("DropShelfConnect","History scan failed",e);}
            final List<HistoryIndex.Entry> entries=result;
            uiHandler.post(()->{
                historyScanning=false;historyCancellation=null;
                if(destroyed)return;
                if(!cancellation.get()&&visible&&activePage==1&&generation==historyGeneration){
                    if(entries==null){historyCount.setText("Unable to load history · reopen Files to retry");}
                    else {
                        ArrayList<File> files=new ArrayList<>(entries.size());Map<File,HistoryIndex.Entry> metadata=new HashMap<>();
                        for(HistoryIndex.Entry entry:entries){files.add(entry.file);metadata.put(entry.file,entry);}
                        boolean changed=!historyLoaded||!files.equals(historySnapshot)||!metadata.equals(historyMetadata);
                        historySnapshot=files;historyMetadata=metadata;historyLoaded=true;if(changed)renderHistory();
                    }
                }
                if(historyDirty&&visible&&activePage==1)refreshDownloads();
            });
        });
    }
    private String fileSize(File f){HistoryIndex.Entry e=historyMetadata.get(f);return android.text.format.Formatter.formatFileSize(this,e==null?f.length():e.size);}
    private String fileDate(File f){HistoryIndex.Entry e=historyMetadata.get(f);return historyDateFormat.format(new Date(e==null?f.lastModified():e.modified));}
    private void renderHistory(){
        if(downloads==null||historySearch==null)return;
        downloads.removeAllViews();String q=historySearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        LinkedHashMap<String,ArrayList<File>> groups=new LinkedHashMap<>();int matching=0;
        for(File f:historySnapshot)if(historyFilter!=2&&f.getName().toLowerCase(Locale.ROOT).contains(q)){groups.computeIfAbsent(f.getName(),n->new ArrayList<>()).add(f);matching++;}
        List<SentHistory.Entry> sent=historyFilter==1?Collections.emptyList():SentHistory.search(this,q);
        historyCount.setText((historyFilter==2?"":matching+" received")+(historyFilter==0?" · ":"")+(historyFilter==1?"":sent.size()+" sent"));
        if(groups.isEmpty()&&sent.isEmpty()){label(downloads,q.isEmpty()?"No files in this view yet":"No matching files",14,false,R.color.ds_secondary).setPadding(0,dp(24),0,dp(12));return;}
        int index=0;for(ArrayList<File> group:groups.values()){
            if(index++>=historyLimit)break;
            File latest=group.get(0);String detail="Received · "+(group.size()>1?group.size()+" copies · "+fileSize(latest):fileSize(latest)+" · "+fileDate(latest));
            LinearLayout row=historyRow(latest.getName(),detail);
            row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33888888),rounded(color(R.color.ds_card),19,false),null));row.setFocusable(true);row.setOnClickListener(v->{if(group.size()==1)fileActions(latest);else{String[] options=new String[group.size()];for(int i=0;i<options.length;i++){File f=group.get(i);options[i]=fileDate(f)+" · "+fileSize(f)+" · "+(i+1);}new AlertDialog.Builder(this).setTitle(latest.getName()).setItems(options,(d,w)->fileActions(group.get(w))).setNegativeButton("Cancel",null).show();}});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);downloads.addView(row,lp);attachSwipe(row,group);
        }
        if(!sent.isEmpty()){
            if(historyFilter==0)previewSection(downloads,"Sent files");
            int n=0;for(SentHistory.Entry e:sent){if(n++>=historyLimit)break;String detail="Sent · "+android.text.format.Formatter.formatFileSize(this,e.size)+" · "+historyDateFormat.format(new Date(e.time));LinearLayout row=historyRow(e.name,detail);ui.click(row,color(R.color.ds_card),19,()->new AlertDialog.Builder(this).setTitle(e.name).setMessage(detail+"\n\nDelivery confirmed by Mac. Original files are kept.").setNegativeButton("Close",null).setPositiveButton("Delete history entry",(d,w)->{SentHistory.remove(this,e.id);renderHistory();}).show());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);downloads.addView(row,lp);}

        }
        if(groups.size()>historyLimit||sent.size()>historyLimit)button(downloads,"Show more",v->{historyLimit+=20;renderHistory();});
    }
    private String idleTitle(){int n=getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0);return "Auto standby: "+(n==0?"Never":n==60?"1 hour":n+" min");}
    private void chooseIdle(){int[] choices={0,10,20,30,60};String[] labels={"Never","10 minutes","20 minutes","30 minutes","1 hour"};int selected=0;for(int i=0;i<choices.length;i++)if(choices[i]==getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0))selected=i;
        new AlertDialog.Builder(this).setTitle("Auto standby after Mac closes").setSingleChoiceItems(labels,selected,(d,w)->{getPreferences(MODE_PRIVATE).edit().putInt("idleMinutes31",choices[w]).apply();ConnectionPolicy.configure(choices[w],ConnectionPolicy.localPaused,SystemClock.elapsedRealtime());nextUiBeat=0;ConnectionService.kick();refreshControls();d.dismiss();}).setNegativeButton("Cancel",null).show();}
    private void togglePause(){if(ConnectionPolicy.standby&&!ConnectionPolicy.localPaused&&!ConnectionPolicy.macPaused){ConnectionPolicy.wakeStandby(SystemClock.elapsedRealtime());clearRouteCacheForRetry();nextUiBeat=0;BluetoothOfflineRoute.retryDiscovery();ConnectionService.kick();reconcileHeartbeat(true);refreshControls();message("Resuming connection");return;}if(ConnectionPolicy.macPaused&&!ConnectionPolicy.localPaused){ConnectionPolicy.requestResumeProbe(SystemClock.elapsedRealtime());BluetoothOfflineRoute.retryDiscovery();nextUiBeat=0;ConnectionService.kick();reconcileHeartbeat(true);message("Checking Mac · resume sharing on Mac first");return;}boolean pause=!ConnectionPolicy.localPaused;getPreferences(MODE_PRIVATE).edit().putBoolean("pause31",pause).apply();ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),pause,SystemClock.elapsedRealtime());nextUiBeat=0;ConnectionService.kick();reconcileHeartbeat(true);refreshControls();if(pause){connected=false;stopDiscovery();}else{ConnectionPolicy.wakeStandby(SystemClock.elapsedRealtime());clearRouteCacheForRetry();BluetoothOfflineRoute.retryDiscovery();}message(pause?"Disconnected by you · pairing saved":"Resuming connection");}
    private LinearLayout historyRow(String name,String detail){LinearLayout row=ui.fileRow(name,detail,previewIcon(fileSymbol(name),23),new Icon("chevron",color(R.color.ds_secondary)),color(R.color.ds_text),color(R.color.ds_secondary),color(R.color.ds_control));row.setPadding(dp(10),dp(7),dp(10),dp(7));row.setMinimumHeight(dp(60));return row;}
    private void chooseHistoryEntries(){
        if(!historyLoaded){message("Wait for history to load");return;}
        String q=historySearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<File> files=new ArrayList<>();for(File f:historySnapshot){if(f.getName().toLowerCase(Locale.ROOT).contains(q))files.add(f);if(files.size()==100)break;}
        if(files.isEmpty()){message("No matching received entries");return;}
        CharSequence[] labels=new CharSequence[files.size()];boolean[] checked=new boolean[files.size()];
        for(int i=0;i<files.size();i++)labels[i]=files.get(i).getName()+" · "+fileDate(files.get(i));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Select received history (up to 100)").setMultiChoiceItems(labels,checked,(d,i,on)->checked[i]=on)
            .setNegativeButton("Cancel",null).setNeutralButton("Hide",(d,w)->{List<File> chosen=chosenHistory(files,checked);if(!chosen.isEmpty())hideHistory(chosen);})
            .setPositiveButton("Delete entries",(d,w)->{List<File> chosen=chosenHistory(files,checked);if(!chosen.isEmpty())new AlertDialog.Builder(this).setTitle("Delete selected history?").setMessage(chosen.size()+" entries. Downloaded files stay safe.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(a,b)->deleteReceivedEntries(chosen)).show();}).create();
        dialog.show();
    }
    private List<File> chosenHistory(List<File> files,boolean[] checked){List<File> result=new ArrayList<>();for(int i=0;i<files.size();i++)if(checked[i])result.add(files.get(i));return result;}
    private void deleteReceivedEntries(Collection<File> files){
        Set<String> deleted=new HashSet<>(getPreferences(MODE_PRIVATE).getStringSet("deletedHistory112",Collections.emptySet()));
        for(File f:files){File parent=f.getParentFile();if(parent!=null&&inbox.equals(parent.getParentFile()))deleted.add(parent.getName());}
        getPreferences(MODE_PRIVATE).edit().putStringSet("deletedHistory112",deleted).apply();refreshDownloads();
    }
    private void confirmDeleteReceivedHistory(){new AlertDialog.Builder(this).setTitle("Delete received history?").setMessage("Remove all current received history entries, including hidden entries. Downloaded files will be kept. Deleted entries cannot be restored using Restore hidden history.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{
        if(destroyed)return;historyWorker.execute(()->{try{List<HistoryIndex.Entry> entries=HistoryIndex.scan(inbox,Collections.emptySet());ArrayList<File> files=new ArrayList<>();for(HistoryIndex.Entry e:entries)files.add(e.file);uiHandler.post(()->{if(!destroyed)deleteReceivedEntries(files);});}catch(RuntimeException e){message("Could not clear history. Try again.");}});
    }).show();}
    private void hideHistory(List<File> group){if(group.isEmpty())return;new AlertDialog.Builder(this).setTitle("Hide received history?").setMessage("Downloaded files will be kept.").setNegativeButton("Cancel",null).setPositiveButton("Hide",(d,w)->{Set<String> hidden=new HashSet<>(getPreferences(MODE_PRIVATE).getStringSet("hiddenHistory31",Collections.emptySet()));for(File f:group)hidden.add(f.getParentFile().getName());getPreferences(MODE_PRIVATE).edit().putStringSet("hiddenHistory31",hidden).apply();refreshDownloads();}).show();}
    private void attachSwipe(View row,List<File> group){row.setOnTouchListener(new View.OnTouchListener(){float x,y;boolean dragging;public boolean onTouch(View v,android.view.MotionEvent e){switch(e.getActionMasked()){
        case android.view.MotionEvent.ACTION_DOWN:v.animate().cancel();v.setTranslationX(0);x=e.getRawX();y=e.getRawY();dragging=false;return true;
        case android.view.MotionEvent.ACTION_MOVE:float dx=e.getRawX()-x,dy=e.getRawY()-y;if(!dragging&&dx<-dp(12)&&Math.abs(dx)>Math.abs(dy)*1.5f){dragging=true;v.getParent().requestDisallowInterceptTouchEvent(true);}if(dragging)v.setTranslationX(Math.max(-dp(110),Math.min(0,dx)));return true;
        case android.view.MotionEvent.ACTION_UP:boolean hide=dragging&&e.getRawX()-x<-dp(72);if(android.animation.ValueAnimator.areAnimatorsEnabled()&&dragging)v.animate().translationX(0).setDuration(130).start();else v.setTranslationX(0);v.getParent().requestDisallowInterceptTouchEvent(false);if(hide)hideHistory(group);else if(!dragging&&Math.abs(e.getRawY()-y)<dp(12)&&Math.abs(e.getRawX()-x)<dp(12))v.performClick();return true;
        case android.view.MotionEvent.ACTION_CANCEL:v.setTranslationX(0);v.getParent().requestDisallowInterceptTouchEvent(false);return true;default:return false;}}});}
    private void fileActions(File f){
        boolean text=f.getName().equals("DropShelf-Text.txt")&&f.length()<=256*1024;
        String[] options=text?new String[]{"Copy text","Open as HTTPS link","Save to Files","Hide from history","Delete history entry"}:new String[]{"Save to Files","Hide from history","Delete history entry"};
        new AlertDialog.Builder(this).setTitle(f.getName()).setItems(options,(d,w)->{
            if(w==options.length-1){new AlertDialog.Builder(this).setTitle("Delete history entry?").setMessage("The downloaded file will be kept. This history entry cannot be restored.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(dialog,index)->deleteReceivedEntries(Collections.singletonList(f))).show();return;}
            if(w==options.length-2){hideHistory(Collections.singletonList(f));return;}
            if(text&&w==1){try(InputStream in=new FileInputStream(f)){openHandoffLink(new String(read(in,256*1024),java.nio.charset.StandardCharsets.UTF_8));}catch(Exception e){message("Could not read link");}return;}
            if(text&&w==0){try(InputStream in=new FileInputStream(f)){String value=new String(read(in,256*1024),java.nio.charset.StandardCharsets.UTF_8);android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("DropShelf text",value));message("Copied received text");}catch(Exception e){message("Copy failed");}return;}
            try{export=f;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);String filename=f.getName();int dot=filename.lastIndexOf('.');String mime=dot<0?null:android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(filename.substring(dot+1).toLowerCase(Locale.ROOT));i.setType(mime==null?"application/octet-stream":mime);i.putExtra(Intent.EXTRA_TITLE,f.getName());startActivityForResult(i,SAVE);}catch(RuntimeException e){message("Save unavailable");}
        }).setNegativeButton("Cancel",null).show();
    }
    private static synchronized javax.crypto.SecretKey key()throws Exception{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);String alias="dropshelf.connect.native.beta";if(!ks.containsAlias(alias)){KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");gen.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());gen.generateKey();}return (javax.crypto.SecretKey)ks.getKey(alias,null);}
    static SharedPreferences prefs(Context context){String cls=MainActivity.class.getName(),prefix=context.getPackageName()+".";return context.getSharedPreferences(cls.startsWith(prefix)?cls.substring(prefix.length()):cls,Context.MODE_PRIVATE);}
    static synchronized void store(Context context,Peer p)throws Exception{if(revoked(p)||forgetPending(context,p))throw new IOException("Pairing ended");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());byte[] encrypted=c.doFinal(p.json().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));if(!prefs(context).edit().putString("peer",Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(encrypted,Base64.NO_WRAP)).putBoolean("pairRevoked39",false).commit())throw new IOException("Could not save paired credential");}
    static void restoreRemotePause(Context c,Peer p){
        if(p!=null && !revoked(p) && !forgetPending(c,p)) {
            boolean savedPause=p.guardKey.equals(prefs(c).getString("remotePauseOwner19","")) && prefs(c).getBoolean("remotePause19",false);
            ConnectionPolicy.bindPeer(p.guardKey,savedPause,SystemClock.elapsedRealtime());
        }
    }
    static synchronized boolean observeRemotePause(Context c,Peer p,JSONObject reply,long started){
        if(p==null||revoked(p)||forgetPending(c,p)||!reply.optBoolean("ok")||!reply.has("macPaused"))return false;
        if(!ConnectionPolicy.observeForPeer(p.guardKey,reply.optBoolean("macPaused"),reply.optBoolean("windowOpen",true),started,SystemClock.elapsedRealtime()))return false;
        rememberRemotePause(c,p,reply.optBoolean("macPaused")); return true;
    }
    static void rememberRemotePause(Context c,Peer p,boolean paused){
        if(p==null || p.token.isEmpty() || revoked(p) || forgetPending(c,p) || !ConnectionPolicy.ownsPeer(p.guardKey)) return;
        if(!p.guardKey.equals(prefs(c).getString("remotePauseOwner19","")) || prefs(c).getBoolean("remotePause19",false)!=paused) prefs(c).edit().putString("remotePauseOwner19",p.guardKey).putBoolean("remotePause19",paused).commit();
    }
    static synchronized Peer load(Context context)throws Exception{String s=prefs(context).getString("peer",null);if(s==null||prefs(context).getBoolean("pairRevoked39",false))return null;String[] a=s.split(":");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(a[0],Base64.NO_WRAP)));return Peer.read(new JSONObject(new String(c.doFinal(Base64.decode(a[1],Base64.NO_WRAP)),java.nio.charset.StandardCharsets.UTF_8)));}
    private synchronized void commitRoute(Peer old,Peer next)throws Exception{if(peer!=old||destroyed)throw new IOException("Pairing changed");if(next.permanent)store(this,next);peer=next;invalidateRoute();publishBackground();}
    private void changeRoute(String host){if(peer==null||working||ConnectionService.receiving||ConnectionService.returning){message("Pair first or wait for the transfer");return;}if(!host.matches("[0-9.]{7,15}")){message("Enter an IPv4 address");return;}try{String[] a=host.split("\\.",-1);if(a.length!=4)throw new IllegalArgumentException();int[] n=new int[4];for(int i=0;i<4;i++){n[i]=Integer.parseInt(a[i]);if(n[i]<0||n[i]>255)throw new IllegalArgumentException();}if(!(n[0]==10||n[0]==192&&n[1]==168||n[0]==172&&n[1]>=16&&n[1]<=31||n[0]==100&&n[1]>=64&&n[1]<=127))throw new IllegalArgumentException();}catch(Exception e){message("Use a private LAN or VPN IPv4 address");return;}Peer old=peer;working=true;ConnectionService.uiBusy=true;refreshOnUi();worker.execute(()->{try{Peer next=new Peer(host,old.port,old.pin,old.token,old.service,old.permanent);Route verifiedRoute=selectRoute(next);JSONObject evidence=new JSONObject(new String(requestOnRoute(next,verifiedRoute,"GET","/v1/ping?heartbeat=1",null,0,null),java.nio.charset.StandardCharsets.UTF_8));if(!evidence.optBoolean("ok"))throw new IOException("Mac did not authenticate");if(verifiedRoute.proof!=null){if(!next.host.equals(evidence.optString("localAddress")))throw new IOException("Unexpected Mac address");verifiedRoute.proof.verify(this);}commitRoute(old,next);markSuccess(next,verifiedRoute.label,verifiedRoute.proof==null?null:verifiedRoute.proof.session);message("Verified Mac address updated");}catch(Exception e){message("Address not verified; keeping previous route");}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private boolean currentDiscovery(long generation){return !destroyed&&discoveryGeneration.get()==generation;}
    private synchronized void discover(){
        if(peer==null||revoked(peer)||forgettingPeer!=null||ConnectionPolicy.paused()||directRequested||discovery!=null||destroyed||(!visible&&!ownUiConnection()&&!ConnectionService.active))return;
        final long generation=discoveryGeneration.incrementAndGet();
        final java.util.concurrent.atomic.AtomicBoolean resolving=new java.util.concurrent.atomic.AtomicBoolean();
        try{
            final NsdManager manager=(NsdManager)getSystemService(NSD_SERVICE);nsd=manager;
            discovery=new NsdManager.DiscoveryListener(){
                public void onDiscoveryStarted(String s){}
                public void onDiscoveryStopped(String s){uiHandler.post(()->clearDiscoveryGeneration(generation));}
                public void onStartDiscoveryFailed(String s,int e){uiHandler.post(()->clearDiscoveryGeneration(generation));}
                public void onStopDiscoveryFailed(String s,int e){}
                public void onServiceLost(NsdServiceInfo i){}
                public void onServiceFound(NsdServiceInfo i){
                    Peer p=peer;
                    if(!currentDiscovery(generation)||p==null||!i.getServiceName().equals(p.service)||!resolving.compareAndSet(false,true))return;
                    try{manager.resolveService(i,new NsdManager.ResolveListener(){
                        public void onResolveFailed(NsdServiceInfo x,int e){resolving.set(false);}
                        public void onServiceResolved(NsdServiceInfo x){
                            boolean queued=false;
                            try{
                                Peer old=peer;
                                if(!currentDiscovery(generation)||old!=p||!x.getServiceName().equals(old.service)||ipv4(x)==null)return;
                                String host=ipv4(x).getHostAddress();if(host==null||host.contains(":"))return;
                                Peer next=new Peer(host,x.getPort(),old.pin,old.token,old.service,old.permanent);
                                if(!lanRecoveryAllowed()||(next.host.equals(old.host)&&next.port==old.port&&!"Bluetooth".equals(routeLabel)))return;
                                routeWorker.execute(()->{
                                    try{
                                        if(!currentDiscovery(generation)||peer!=old||!lanRecoveryAllowed())return;
                                        Route candidate=resolveRoute(next);
                                        if(candidate.network==null||!("Local Wi-Fi".equals(candidate.label)||"Local Ethernet".equals(candidate.label)))return;
                                        try(DirectTransport probe=new DirectTransport(next.host,next.port,null,next.pin,next.token,candidate.network.getSocketFactory(),"lan-recovery",candidate.label)){
                                            DirectTransport.Reply reply=probe.request(factory(next),"GET","/v1/ping?heartbeat=1",null,null,5000,4096);
                                            if(PairingGuard.rejectedResponse(reply.status,next.guardKey)){
                                                if(peer==old)handleRejection(old,reply);return;
                                            }
                                            if(reply.status!=200||!new JSONObject(new String(reply.body,java.nio.charset.StandardCharsets.UTF_8)).optBoolean("ok"))return;
                                        }
                                        synchronized(MainActivity.this){
                                            if(!currentDiscovery(generation)||peer!=old||!lanRecoveryAllowed())return;
                                            commitRoute(old,next);AceRouteHealth.SHARED.verified(next.guardKey,next.host+":"+next.port,candidate.network.toString());markSuccess(next,candidate.label);
                                        }
                                        refreshOnUi();
                                    }catch(Exception ignored){}finally{resolving.set(false);}
                                });queued=true;
                            }catch(RuntimeException ignored){}finally{if(!queued)resolving.set(false);}
                        }
                    });}catch(Exception e){resolving.set(false);}
                }
            };manager.discoverServices("_dsconnect._tcp.",NsdManager.PROTOCOL_DNS_SD,discovery);
        }catch(Exception ignored){clearDiscoveryGeneration(generation);}
    }
    private synchronized void clearDiscoveryGeneration(long generation){if(currentDiscovery(generation)){discoveryGeneration.incrementAndGet();discovery=null;}}

    private synchronized void measureNetwork(){
        if(working||ConnectionService.receiving||ConnectionService.returning||peer==null){message("Pair first or wait for transfer");return;}
        working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;
        worker.execute(()->{try{Peer p=current(original);json(p,"GET","/v1/ping",null);byte[] probe=new byte[CHUNK];
            long start=SystemClock.elapsedRealtime();byte[] received=request(p,"GET","/v1/probe?length="+CHUNK,null,null);long down=SystemClock.elapsedRealtime()-start;
            if(received.length!=CHUNK)throw new IOException("Incomplete network probe");
            start=SystemClock.elapsedRealtime();JSONObject ack=new JSONObject(new String(request(p,"PUT","/v1/probe",probe,"application/octet-stream"),java.nio.charset.StandardCharsets.UTF_8));long up=SystemClock.elapsedRealtime()-start;
            if(ack.getInt("bytes")!=CHUNK)throw new IOException("Incomplete upload probe");
            String result=routeLabel+" · Mac → phone "+rate(CHUNK,down)+" · phone → Mac "+rate(CHUNK,up);message(result);
            runOnUiThread(()->{if(!destroyed)new AlertDialog.Builder(this).setTitle("Encrypted network speed").setMessage(result+"\n4 MiB each way; excludes file preparation and disk writes. Real files may be slower.").setPositiveButton("OK",null).show();});
        }catch(Exception e){message("Speed test failed: "+e.getMessage());}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});
    }
    static final class Route {
        final android.net.Network network; final String label; final InetAddress source; final DirectSession.RouteProof proof;
        Route(android.net.Network n,String l){this(n,l,null);}
        Route(android.net.Network n,String l,InetAddress a){this(n,l,a,null);}
        Route(android.net.Network n,String l,InetAddress a,DirectSession.RouteProof p){network=n;label=l;source=a;proof=p;}
        HttpsURLConnection open(URL url)throws IOException{return (HttpsURLConnection)network.openConnection(url,Proxy.NO_PROXY);}
    }
    static boolean onLink(InetAddress a,InetAddress target,int bits){if(!(a instanceof Inet4Address)||!(target instanceof Inet4Address)||bits<16||bits>30)return false;byte[] x=a.getAddress(),y=target.getAddress();for(int i=0;i<bits;i++)if(((x[i/8]^y[i/8])&(128>>(i%8)))!=0)return false;return true;}
    private List<InterfaceAddress> hotspotAddresses()throws IOException{return DirectSession.addresses(this);}
    private Route cachedRoute; private String cachedRouteKey=""; private long routeAt;
    private synchronized void markRouteFailure(Peer p,Route route,IOException error){
        if(peer==p&&route.network!=null&&!revoked(p))AceRouteHealth.SHARED.failed(p.guardKey,p.host+":"+p.port,route.network.toString(),SystemClock.elapsedRealtime(),error);
        invalidateRoute();
    }
    private synchronized void invalidateRoute(){cachedRoute=null;cachedRouteKey="";}
    private synchronized Route selectRoute(Peer p)throws IOException {
        String key=p.guardKey+"|"+p.host+"|"+p.port+"|"+directRequested+"|"+vpnAllowed+"|"+DirectSession.get().iface;
        long now=SystemClock.elapsedRealtime();
        if(cachedRoute!=null&&key.equals(cachedRouteKey)&&TransferRoutePolicy.cacheFresh(now,routeAt)){
            if(!directRequested&&cachedRoute.network!=null&&routeStillLocal(p,cachedRoute.network)&&!AceRouteHealth.SHARED.cooling(p.guardKey,p.host+":"+p.port,cachedRoute.network.toString(),now))return cachedRoute;
        }
        Route r=resolveRoute(p);cachedRoute=r;cachedRouteKey=key;routeAt=now;return r;
    }
    private boolean routeStillLocal(Peer p,android.net.Network n){
        if(!p.host.matches("[0-9.]{7,15}"))return false;
        try{android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(n);android.net.LinkProperties props=cm.getLinkProperties(n);
            if(caps==null||props==null||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)||!(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)))return false;
            InetAddress ip=InetAddress.getByName(p.host);for(android.net.RouteInfo rt:props.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(ip))return true;
        }catch(Exception ignored){}return false;
    }
    private Route resolveRoute(Peer p)throws IOException {
        if("127.0.0.1".equals(p.host)&&BluetoothOfflineRoute.eligible(this,p))return new Route(null,"Bluetooth");
        if(!p.host.matches("[0-9.]{7,15}"))throw new IOException("IPv4 route required");
        InetAddress target=InetAddress.getByName(p.host);if(!(target instanceof Inet4Address)||target.isLoopbackAddress()||target.isAnyLocalAddress()||target.isMulticastAddress())throw new IOException("Invalid peer route");
        if(directRequested&&!directReady())throw new IOException("Direct Wi-Fi unavailable; no internet fallback");
        if(directRequested){
            DirectSession.RouteProof proof=DirectSession.routeProof(this,p.host);
            return new Route(null,"Direct Wi-Fi",proof.endpoint.address,proof);
        }
        android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        android.net.Network vpn=null;Route best=null;long bestScore=Long.MIN_VALUE;
        for(android.net.Network n:cm.getAllNetworks()){
            android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(n);android.net.LinkProperties props=cm.getLinkProperties(n);if(caps==null||props==null)continue;
            if(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)){if(vpnAllowed)vpn=n;continue;}
            boolean wifi=caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),ethernet=caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);if(!wifi&&!ethernet)continue;
            for(android.net.RouteInfo rt:props.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(target)){long score=AceRouteHealth.score(ethernet,caps.getLinkUpstreamBandwidthKbps(),caps.getLinkDownstreamBandwidthKbps(),AceRouteHealth.SHARED.cooling(p.guardKey,p.host+":"+p.port,n.toString(),SystemClock.elapsedRealtime()));if(RouteRanking.prefer(score,bestScore,n.toString(),best==null?null:best.network.toString())){bestScore=score;best=new Route(n,wifi?"Local Wi-Fi":"Local Ethernet");}break;}
        }
        boolean bluetoothEligible=BluetoothOfflineRoute.eligible(this,p);
        boolean cooling=best!=null&&AceRouteHealth.SHARED.cooling(p.guardKey,p.host+":"+p.port,best.network.toString(),SystemClock.elapsedRealtime());
        if(best!=null&&!AceRouteHealth.useBluetooth(bluetoothEligible,true,cooling))return best;
        if(vpn!=null&&vpnAllowed&&(target.isSiteLocalAddress()||((target.getAddress()[0]&255)==100&&(target.getAddress()[1]&255)>=64&&(target.getAddress()[1]&255)<=127)))return new Route(vpn,"Private VPN");
        if(BluetoothOfflineRoute.eligible(this,p))return new Route(null,"Bluetooth");
        if(best!=null)return best;
        throw new IOException("No on-link Wi-Fi route; no mobile-data fallback");
    }
    private boolean directProbeAllowed(Peer old,DirectSession.State session){
        return old!=null&&!old.token.isEmpty()&&peer==old&&!revoked(old)&&!authRejected&&visible&&!destroyed&&directRequested&&session.ready()&&DirectSession.get()==session&&!connected&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&!ConnectionPolicy.localPaused&&!ConnectionPolicy.standby;
    }
    private void discoverDirect(){
        Peer old=peer;DirectSession.State session=DirectSession.get();long now=SystemClock.elapsedRealtime();
        if(!directProbeAllowed(old,session)||now-directDiscoveryAt<3500||!directDiscoveryBusy.compareAndSet(false,true))return;
        directDiscoveryAt=now;
        try{routeWorker.execute(()->{try{
            int interfaces=0;
            for(InterfaceAddress iface:hotspotAddresses()){
                if(!directProbeAllowed(old,session)||interfaces>=3)break;
                InetAddress broadcast=iface.getBroadcast();if(broadcast==null)continue;interfaces++;
                String query="DS17|"+old.service+"|"+UUID.randomUUID().toString().replace("-","");byte[] data=query.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                try(DatagramSocket socket=new DatagramSocket(new InetSocketAddress(iface.getAddress(),0))){
                    socket.setBroadcast(true);DirectProbeWindow window=new DirectProbeWindow(SystemClock.elapsedRealtime());
                    byte[] buffer=new byte[256];DatagramPacket packet=new DatagramPacket(buffer,buffer.length);Set<InetAddress> checked=new HashSet<>();
                    while(directProbeAllowed(old,session)){
                        long t=SystemClock.elapsedRealtime();if(window.expired(t))break;
                        if(window.shouldSend(t)){socket.send(new DatagramPacket(data,data.length,broadcast,old.port));window.sent(t);}
                        socket.setSoTimeout(window.waitMillis(SystemClock.elapsedRealtime()));packet.setLength(buffer.length);
                        try{socket.receive(packet);}catch(SocketTimeoutException timeout){continue;}
                        if(window.expired(SystemClock.elapsedRealtime())||!directProbeAllowed(old,session))break;
                        InetAddress target=packet.getAddress();String response=new String(buffer,0,packet.getLength(),java.nio.charset.StandardCharsets.US_ASCII);
                        if(!response.equals(query)||!target.isSiteLocalAddress()||target.equals(iface.getAddress())||!onLink(iface.getAddress(),target,iface.getNetworkPrefixLength())||checked.contains(target))continue;
                        // Bound authentication attempts even if bogus responses arrive. A UDP echo is never proof of identity.
                        if(checked.size()>=2)break;checked.add(target);
                        Peer next=new Peer(target.getHostAddress(),old.port,old.pin,old.token,old.service,old.permanent);
                        Route verified=resolveRoute(next);if(verified.proof==null||verified.proof.session!=session||!iface.getAddress().equals(verified.source)||!"Direct Wi-Fi".equals(verified.label))continue;
                        if(!directProbeAllowed(old,session))return;
                        // Discovery probes own a short-lived connection; do not populate transfer caches.
                        try(DirectTransport probe=new DirectTransport(next.host,next.port,verified.source,next.pin,next.token,null,"foreground-direct-recovery","Direct Wi-Fi")){
                            DirectTransport.Reply reply=probe.request(factory(next),"GET","/v1/ping?heartbeat=1",null,null,5000,4096);
                            if(!directProbeAllowed(old,session))return;
                            if(PairingGuard.rejectedResponse(reply.status,next.guardKey)){
                                handleRejection(old,reply);return;
                            }
                            if(reply.status!=200)continue;JSONObject proof=new JSONObject(new String(reply.body,java.nio.charset.StandardCharsets.UTF_8));if(!proof.optBoolean("ok")||!next.host.equals(proof.optString("localAddress")))continue;
                        }catch(Exception failure){
                            if(TransferRoutePolicy.securityFailure(failure)){
                                DirectSession.noteSecurityFailure(session);android.util.Log.w("DropShelfConnect","Direct discovery authentication failed");return;
                            }
                            continue;
                        }
                        if(!directProbeAllowed(old,session))return;
                        verified.proof.verify(this);if(!directProbeAllowed(old,session))return;
                        commitRoute(old,next);ConnectionService.setDirectSource(verified.source);markSuccess(next,"Direct Wi-Fi",session);refreshOnUi();return;
                    }
                }catch(Exception failure){if(TransferRoutePolicy.securityFailure(failure))return;}
            }
        }catch(Exception ignored){}finally{directDiscoveryBusy.set(false);}});}catch(RejectedExecutionException e){directDiscoveryBusy.set(false);}
    }
    private Peer findPairUdp(String secret)throws Exception {
        if(secret.length()!=12)return null;
        String tag=hex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(java.nio.charset.StandardCharsets.US_ASCII))).substring(0,32);
        String prefix="DS21PAIR|"+tag+"|"+id();
        byte[] query=prefix.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        ArrayList<InterfaceAddress> candidates=new ArrayList<>();
        if(directRequested){if(!directReady())return null;candidates.addAll(hotspotAddresses());}
        else {
            android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
            for(android.net.Network network:cm.getAllNetworks()){
                android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(network);android.net.LinkProperties props=cm.getLinkProperties(network);
                if(caps==null||props==null||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)||!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))continue;
                if(props.getInterfaceName()==null)continue;NetworkInterface iface=NetworkInterface.getByName(props.getInterfaceName());if(iface!=null)candidates.addAll(iface.getInterfaceAddresses());
            }
        }
        int attempts=0;
        for(InterfaceAddress addr:candidates){
            if(!(addr.getAddress() instanceof Inet4Address)||!addr.getAddress().isSiteLocalAddress()||addr.getBroadcast()==null||++attempts>4)continue;
            try(DatagramSocket socket=new DatagramSocket(new InetSocketAddress(addr.getAddress(),0))){
                socket.setBroadcast(true);socket.setSoTimeout(900);socket.send(new DatagramPacket(query,query.length,addr.getBroadcast(),43831));long until=SystemClock.elapsedRealtime()+900;
                byte[] buf=new byte[512];DatagramPacket packet=new DatagramPacket(buf,buf.length);
                while(SystemClock.elapsedRealtime()<until){packet.setLength(buf.length);socket.receive(packet);
                    if(!onLink(addr.getAddress(),packet.getAddress(),addr.getNetworkPrefixLength()))continue;
                    String response=new String(buf,0,packet.getLength(),java.nio.charset.StandardCharsets.US_ASCII);String[] fields=response.split("\\|",-1);
                    if(fields.length!=6||!response.startsWith(prefix+"|")||!fields[3].matches("[a-f0-9]{64}")||!fields[4].matches("DSConnect-[a-f0-9]{12}")||!fields[5].matches("[a-f0-9]{64}"))continue;
                    Mac h=Mac.getInstance("HmacSHA256");h.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.US_ASCII),"HmacSHA256"));String signed=String.join("|",Arrays.copyOf(fields,5));String expected=hex(h.doFinal(signed.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
                    if(!MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),fields[5].getBytes(java.nio.charset.StandardCharsets.US_ASCII)))continue;
                    Peer candidate=new Peer(packet.getAddress().getHostAddress(),43831,fields[3],"",fields[4],false);selectRoute(candidate);return candidate;
                }
            }catch(IOException e){android.util.Log.d("DropShelfConnect","Pair discovery fallback: "+e.getClass().getSimpleName());}
        }
        return null;
    }
    private Peer findPair(String secret)throws Exception {
        String serviceName="DS-"+hex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(java.nio.charset.StandardCharsets.US_ASCII))).substring(0,32);
        NsdManager manager=(NsdManager)getSystemService(NSD_SERVICE);CountDownLatch latch=new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Peer> found=new java.util.concurrent.atomic.AtomicReference<>();java.util.concurrent.atomic.AtomicBoolean resolvingNow=new java.util.concurrent.atomic.AtomicBoolean();
        NsdManager.DiscoveryListener listener=new NsdManager.DiscoveryListener(){
            public void onDiscoveryStarted(String s){}public void onDiscoveryStopped(String s){}public void onStartDiscoveryFailed(String s,int e){latch.countDown();}public void onStopDiscoveryFailed(String s,int e){}public void onServiceLost(NsdServiceInfo i){}
            public void onServiceFound(NsdServiceInfo i){if(!serviceName.equals(i.getServiceName())||!resolvingNow.compareAndSet(false,true))return;try{manager.resolveService(i,new NsdManager.ResolveListener(){
                public void onResolveFailed(NsdServiceInfo x,int e){resolvingNow.set(false);}
                public void onServiceResolved(NsdServiceInfo x){try{Map<String,byte[]> attrs=x.getAttributes();String pin=attr(attrs,"pin"),svc=attr(attrs,"svc"),proof=attr(attrs,"proof");
                    if(!pin.matches("[a-f0-9]{64}")||!svc.matches("DSConnect-[a-f0-9]{12}")||!proof.matches("[a-f0-9]{64}")||ipv4(x)==null||x.getPort()<1||x.getPort()>65535)return;
                    Mac h=Mac.getInstance("HmacSHA256");h.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.US_ASCII),"HmacSHA256"));String expected=hex(h.doFinal(("DS16|"+pin+"|"+svc).getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
                    if(!MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),proof.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))return;
                    found.set(new Peer(ipv4(x).getHostAddress(),x.getPort(),pin,"",svc,false));latch.countDown();
                }catch(Exception ignored){}finally{resolvingNow.set(false);}}
            });}catch(Exception e){resolvingNow.set(false);}}
        };
        manager.discoverServices("_dspair._tcp.",NsdManager.PROTOCOL_DNS_SD,listener);
        try{if(!latch.await(20,TimeUnit.SECONDS)||found.get()==null)throw new IOException("Mac not discovered. Use same Wi-Fi and generate a fresh code.");return found.get();}finally{try{manager.stopServiceDiscovery(listener);}catch(Exception ignored){}}
    }
    private static InetAddress ipv4(NsdServiceInfo info){if(Build.VERSION.SDK_INT>=34){for(InetAddress address:info.getHostAddresses())if(address instanceof Inet4Address)return address;}InetAddress address=info.getHost();return address instanceof Inet4Address?address:null;}
    private static String attr(Map<String,byte[]> map,String key){byte[] b=map.get(key);return b==null?"":new String(b,java.nio.charset.StandardCharsets.US_ASCII);}
    // This panel reports requested mode separately from actual authenticated reachability.
    private void renderNetworkControls(){
        if(directButton==null||networkState==null||destroyed)return;
        boolean starting=DirectSession.get().starting;
        boolean ready=directReady();
        boolean verified=directRequested&&ready&&connected&&"Direct Wi-Fi".equals(routeLabel);
        String title,detail;
        if(!networkProblem.isEmpty()){title="Direct connection unavailable";detail=networkProblem+" · Retry Direct Wi-Fi or choose Automatic.";}
        else if(!directRequested){title=ConnectionPolicy.paused()?"Connection paused":connected?routeLabel:"Automatic connection";detail=connected?"Connected · Automatic mode":"Wi-Fi preferred · Bluetooth fallback when enabled.";}
        else if(starting){title="Starting private Wi-Fi…";detail="Waiting for Android to create the network and obtain a stable private address.";}
        else if(verified){title="Direct Wi-Fi · Connected";detail="Mac authenticated over the private local route.";}
        else if(ready){title="Join on your Mac";detail=DirectSession.handoffStatus().isEmpty()?"Open connection details to join on Mac; wait for Connected before sending.":DirectSession.handoffStatus();}
        else {title="Direct Wi-Fi · Not ready";detail="Stop and retry the direct connection. No internet fallback.";}
        if(!title.contentEquals(networkState.getText()))networkState.setText(title);
        if(!detail.contentEquals(hotspotDetail.getText()))hotspotDetail.setText(detail);
        networkState.setTextColor(color(verified?R.color.ds_success:R.color.ds_text));
        String actionTitle=starting?"Cancel private network":directRequested?"Stop direct connection":"Set up Direct Wi-Fi";
        if(!actionTitle.contentEquals(directButton.getText()))directButton.setText(actionTitle);
        directButton.setEnabled(!working&&!ConnectionService.receiving&&!ConnectionService.returning);
        directButton.setVisibility(View.GONE);networkDetailsButton.setVisibility(View.GONE);
        if(directRetryButton!=null){directRetryButton.setVisibility(directRequested?View.VISIBLE:View.GONE);directRetryButton.setEnabled(connectionIdle()&&!starting);}
        if(routeChoiceButton!=null)routeChoiceButton.setEnabled(connectionIdle()&&!starting);
    }
    private void chooseConnectionMode(){
        if(!connectionIdle())return;
        new AlertDialog.Builder(this).setTitle("Choose connection mode")
            .setItems(new String[]{"Automatic (Wi-Fi preferred, Bluetooth fallback)","Private hotspot (Bluetooth-assisted)","Wi-Fi Direct group (experimental)"},(d,which)->{
                if(!connectionIdle())return;
                if(which==0){if(directRequested)exitDirectMode();refreshBluetoothConnection();return;}
                String mode=which==1?"hotspot":"p2p";
                if(directRequested&&mode.equals(DirectSession.get().mode)){retryDirectConnection();return;}
                if(directRequested)exitDirectMode();startPrivateNetwork(mode,which==1?HOTSPOT_PERMISSION:P2P_PERMISSION);
            }).setNegativeButton("Cancel",null).show();
    }
    private void chooseDirectMode(){
        if(working||ConnectionService.receiving||ConnectionService.returning)return;
        if(directRequested){exitDirectMode();return;}
        networkProblem="";refreshControls();
        new AlertDialog.Builder(this).setTitle("Direct connection")
            .setItems(new String[]{"Private hotspot (Bluetooth-assisted)","Wi-Fi Direct group (experimental)"},(d,which)->{
                if(which==0)toggleHotspot();else toggleP2p();
            }).setNegativeButton("Cancel",null).show();
    }
    private void clearNetworkDetails(){networkName="";networkPassword="";networkSecurity="";networkHidden=false;}
    private void showNetworkDetails(){
        if(!directReady()||networkName.isEmpty())return;
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(24),dp(8),dp(24),dp(12));
        label(content,"1. On Mac, open Wi-Fi and choose this network.",14,false,R.color.ds_text);
        TextView ssid=label(content,networkName,16,true,R.color.ds_text);ssid.setTextIsSelectable(true);
        label(content,"2. Enter the password",14,false,R.color.ds_text);
        TextView password=label(content,networkPassword.isEmpty()?"No password provided by Android":networkPassword,16,true,R.color.ds_text);password.setTextIsSelectable(false);
        label(content,"Security: "+networkSecurity+(networkHidden?" · Hidden network":""),12,false,R.color.ds_secondary);
        label(content,"3. Keep Connect open. If the network is missing, stop the direct connection and retry once. Enable Background connection before leaving the app.",13,false,R.color.ds_secondary);
        label(content,"4. Return to Transfer after joining. Your saved pairing is reused; wait for Connected.",13,false,R.color.ds_secondary);
        new AlertDialog.Builder(this).setTitle("Join from Mac").setView(content).setPositiveButton("Done",null).show();
    }
    private void exitDirectMode(){
        if(working||ConnectionService.receiving||ConnectionService.returning)return;
        directRequested=false;DirectSession.stop();renderedDirect=null;syncDirectSession();
        ConnectionService.setDirectSource(null);publishBackground();invalidateRoute();closeDirectConnections();connected=false;lastHeartbeat=0;routeLabel="";
        if(visible)discover();nextUiBeat=0;reconcileHeartbeat(true);ConnectionService.kick();refreshControls();
    }
    private void toggleHotspot(){startPrivateNetwork("hotspot",HOTSPOT_PERMISSION);}
    private void toggleP2p(){startPrivateNetwork("p2p",P2P_PERMISSION);}
    private void startPrivateNetwork(String mode,int request){message("Private network switching disabled · using existing Wi-Fi or Bluetooth");}
    @Override public void onRequestPermissionsResult(int req,String[] permissions,int[] results){super.onRequestPermissionsResult(req,permissions,results);if(req==QR_BLUETOOTH_PERMISSION){String raw=pendingPairQr;pendingPairQr=null;if(raw!=null&&!destroyed)pair(raw,false);return;}if(req==OFFLINE_BLUETOOTH_PERMISSION){if(BluetoothOfflineRoute.permissions(this)&&offlineBluetoothSwitch!=null)offlineBluetoothSwitch.setChecked(true);else message("Nearby devices permission is required");return;}if(req==P2P_PERMISSION||req==HOTSPOT_PERMISSION){if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED){if(req==P2P_PERMISSION)toggleP2p();else toggleHotspot();}else message("Nearby devices permission is required for a direct connection.");}if(req==BACKGROUND_PERMISSION){backgroundStartPending=false;if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED&&backgroundSwitch.isChecked())startBackground();else backgroundSwitch.setChecked(false);}}
    private synchronized void stopDiscovery(){discoveryGeneration.incrementAndGet();NsdManager.DiscoveryListener previous=discovery;discovery=null;if(nsd!=null&&previous!=null)try{nsd.stopServiceDiscovery(previous);}catch(Exception ignored){}}
    private void checkForUpdates(PreviewButton button) {
        button.setEnabled(false); button.setText("Checking…");
        final String current=installedVersionName();
        new Thread(()->{
            String result=null; boolean success=false;
            try { result=ReleaseCheck.check(current); success=true; } catch(Exception ignored) {}
            final String next=result; final boolean ok=success;
            runOnUiThread(()->{
                if(destroyed || isFinishing())return;
                button.setEnabled(true);button.setText("Check for updates");
                AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("Software updates")
                    .setMessage(!ok?"Could not check GitHub. Verify internet access and repository visibility, then retry.":next==null?"No newer preview was found.":"Version "+next+" is available. Open GitHub to review and install it manually.")
                    .setNegativeButton("Close",null);
                if(ok&&next!=null)dialog.setPositiveButton("Open GitHub",(d,w)->{
                    try { startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(ReleaseCheck.RELEASES_PAGE))); }
                    catch(ActivityNotFoundException e){Toast.makeText(this,"No browser available",Toast.LENGTH_SHORT).show();}
                });
                dialog.show();
            });
        },"Connect-release-check").start();
    }
    private String installedVersionName() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return version == null ? "Unknown" : version;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "Unknown";
        }
    }

    private String fileSymbol(String name){String n=name.toLowerCase(Locale.ROOT);int dot=n.lastIndexOf('.');String ext=dot<0?"":n.substring(dot+1);String mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);if(mime!=null&&mime.startsWith("image/"))return "image";if(mime!=null&&mime.startsWith("video/"))return "video";if(Arrays.asList("zip","rar","7z","tar","gz","apk","dmg").contains(ext))return "archive";return "file";}
    private LinearLayout previewRow(){LinearLayout r=new LinearLayout(this);r.setOrientation(LinearLayout.HORIZONTAL);r.setGravity(android.view.Gravity.CENTER_VERTICAL);return r;}
    private Icon previewIcon(String kind,int size){Icon i=new Icon(kind,color(R.color.ds_accent));i.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);return i;}
    private void previewSpace(LinearLayout parent,int size){parent.addView(new View(this),new LinearLayout.LayoutParams(dp(size),1));}
    private void previewSection(LinearLayout parent,String title){TextView t=label(parent,title,17,true,R.color.ds_text);t.setPadding(0,dp(18),0,0);if(Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);}
    private LinearLayout previewTile(LinearLayout parent,String name,String detail,String symbol,View.OnClickListener listener){
        LinearLayout tile=new LinearLayout(this);tile.setOrientation(LinearLayout.VERTICAL);tile.setPadding(dp(12),dp(10),dp(12),dp(10));tile.addView(previewIcon(symbol,24));
        TextView nameLabel=label(tile,name,17,true,R.color.ds_text);nameLabel.setPadding(0,dp(8),0,0);TextView desc=label(tile,detail,12,false,R.color.ds_secondary);desc.setPadding(0,dp(3),0,0);
        clickable(tile,color(R.color.ds_card),24,()->{if(!tile.isEnabled())return;try{listener.onClick(tile);}catch(RuntimeException|LinkageError e){android.util.Log.e("DropShelfConnect","UI action failed",e);message("Action unavailable. Please retry.");}});tile.setContentDescription(name+", "+detail);parent.addView(tile,new LinearLayout.LayoutParams(0,-2,1));return tile;
    }
    private final class Icon extends View {
        final String kind;final android.graphics.Paint p=new android.graphics.Paint(3);int col;
        Icon(String k,int color){super(MainActivity.this);kind=k;col=color;}
        void setInk(int color){col=color;invalidate();}
        @Override protected void onDraw(android.graphics.Canvas canvas){super.onDraw(canvas);canvas.save();canvas.scale(getWidth()/24f,getHeight()/24f);p.setColor(col);p.setStyle(android.graphics.Paint.Style.STROKE);p.setStrokeWidth(1.65f);p.setStrokeCap(android.graphics.Paint.Cap.ROUND);p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            switch(kind){
            case "appearance":canvas.drawCircle(12,12,8,p);canvas.drawArc(7,4,17,20,270,180,false,p);break;
            case "info":canvas.drawCircle(12,12,9,p);line(canvas,12,11,12,17);canvas.drawCircle(12,7,0.7f,p);break;
            case "home":path(canvas,3,11,12,3,21,11);path(canvas,5,10,5,21,10,21,10,15,14,15,14,21,19,21,19,10);break;
            case "mac":canvas.drawRoundRect(2,3,22,16,2,2,p);line(canvas,8,20,16,20);line(canvas,12,16,12,20);break;
            case "phone":canvas.drawRoundRect(6,2,18,22,3,3,p);line(canvas,10,18,14,18);break;
            case "devices":canvas.drawRoundRect(2,4,16,15,2,2,p);line(canvas,5,19,11,19);canvas.drawRoundRect(17,10,22,21,1.3f,1.3f,p);break;
            case "transfer":path(canvas,3,8,20,8,16,4);path(canvas,21,16,4,16,8,20);break;
            case "wifi":canvas.drawArc(1,4,23,24,223,94,false,p);canvas.drawArc(5,9,19,23,223,94,false,p);canvas.drawArc(9,14,15,20,223,94,false,p);canvas.drawCircle(12,20,0.8f,p);break;
            case "folder":path(canvas,3,6,9,6,11,9,21,9,21,20,3,20,3,6);break;
            case "settings":canvas.drawCircle(12,12,4,p);for(int i=0;i<8;i++){double a=i*Math.PI/4;line(canvas,12+(float)Math.cos(a)*7,12+(float)Math.sin(a)*7,12+(float)Math.cos(a)*10,12+(float)Math.sin(a)*10);}break;
            case "download":path(canvas,4,13,4,21,20,21,20,13);path(canvas,7,11,12,16,17,11);line(canvas,12,3,12,16);break;
            case "upload":path(canvas,4,13,4,21,20,21,20,13);path(canvas,7,8,12,3,17,8);line(canvas,12,3,12,16);break;
            case "message":path(canvas,3,4,21,4,21,16,11,16,6,21,6,16,3,16,3,4);line(canvas,7,9,17,9);line(canvas,7,12,14,12);break;
            case "chevron":path(canvas,9,5,16,12,9,19);break;
            case "search":canvas.drawCircle(10,10,6,p);line(canvas,14.5f,14.5f,21,21);break;
            case "history":canvas.drawCircle(12,12,9,p);path(canvas,12,6,12,12,16,14);break;
            case "image":canvas.drawRoundRect(3,3,21,21,2,2,p);canvas.drawCircle(8,8,2,p);path(canvas,4,18,10,12,14,16,17,13,21,17);break;
            case "video":canvas.drawRoundRect(2,5,15,19,2,2,p);path(canvas,15,10,22,6,22,18,15,14);break;
            case "plus":line(canvas,12,4,12,20);line(canvas,4,12,20,12);break;
            case "link":path(canvas,3,15,8,20,13,15);path(canvas,11,9,16,4,21,9,16,14);line(canvas,3,3,21,21);break;
            case "archive":canvas.drawRoundRect(4,3,20,21,2,2,p);line(canvas,4,8,20,8);line(canvas,9,12,15,12);break;
            default:path(canvas,5,2,14,2,20,8,20,22,5,22,5,2);path(canvas,14,2,14,8,20,8);line(canvas,8,13,17,13);line(canvas,8,17,17,17);
            }canvas.restore();}
        private void line(android.graphics.Canvas c,float a,float b,float x,float y){c.drawLine(a,b,x,y,p);}private void path(android.graphics.Canvas c,float... v){android.graphics.Path path=new android.graphics.Path();path.moveTo(v[0],v[1]);for(int i=2;i<v.length;i+=2)path.lineTo(v[i],v[i+1]);c.drawPath(path,p);}
    }
}
