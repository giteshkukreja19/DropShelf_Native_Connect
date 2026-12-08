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
    private static final int CHUNK=4*1024*1024, PICK=7, SAVE=8;
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService routeWorker=Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService heartbeatWorker=Executors.newSingleThreadScheduledExecutor();
    private volatile long lastHeartbeat=0;
    private volatile boolean authRejected=false;
    // Only a 401 from the exact pinned Mac (or an explicit Forget action) invalidates trust.
    static boolean revoked(Peer p){return p!=null&&PairingGuard.revoked(p.guardKey);}
    static synchronized boolean invalidateCredential(Context c,Peer p){
        if(p==null||p.token.isEmpty())return false;
        try{Peer saved=load(c);if(saved!=null&&!saved.token.equals(p.token))return false;}catch(Exception e){return false;}
        PairingGuard.revoke(p.guardKey);
        if(!prefs(c).edit().remove("peer").putBoolean("backgroundEnabled",false).putBoolean("directRequired",false).putBoolean("pause31",false).putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).putBoolean("pairRevoked39",true).commit())android.util.Log.e("DropShelfConnect","Could not persist revoked pairing; blocked for this process");
        return true;
    }
    private void clearRejectedPeer(){
        if(!revoked(peer))return;
        peer=null;authRejected=false;connected=false;lastHeartbeat=0;failedHeartbeats=0;offerCount=0;routeLabel="";directRequested=false;selected.clear();
        closeDirectConnections();invalidateRoute();stopDiscovery();syncBackgroundSwitch(false);disableAutomaticClipboard();
        ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),false,SystemClock.elapsedRealtime());
        message("Pairing ended · pair again to connect");
    }
    private void forgetMac(){
        Peer target=peer;if(target==null||working)return;working=true;ConnectionService.uiBusy=true;refreshControls();
        worker.execute(()->{boolean confirmed=false;try{json(target,"POST","/v1/unpair",new JSONObject());confirmed=true;}catch(HttpError e){confirmed=e.code==401;}catch(Exception ignored){}finally{working=false;ConnectionService.uiBusy=false;}
            if(confirmed)ConnectionService.endPairing(this,target);
            final boolean remote=confirmed;runOnUiThread(()->{if(destroyed)return;if(peer!=null&&!peer.token.equals(target.token))return;
                if(remote){clearRejectedPeer();message("Device forgotten on both devices");}
                else if(peer==null||revoked(target)){clearRejectedPeer();return;}
                else new AlertDialog.Builder(this).setTitle("Mac could not confirm unpairing").setMessage("Keep the pairing and retry when the Mac is reachable, or forget locally now and remove this phone on Mac later.").setNegativeButton("Keep pairing",null).setPositiveButton("Forget locally",(d,w)->{if(peer!=null&&peer.token.equals(target.token)){ConnectionService.endPairing(this,target);clearRejectedPeer();message("Forgot locally · remove this phone on Mac when available");}}).show();refreshControls();});});
    }
    private boolean credentialReadFailed=false;
    private boolean syncingBackgroundSwitch=false;
    private boolean backgroundStartPending=false;
    private volatile int failedHeartbeats=0;
    private CompoundButton backgroundSwitch;
    private static final int BACKGROUND_PERMISSION=83;
    private volatile boolean vpnAllowed=false, autoCopyText=false;
    private volatile String routeLabel="";
    private volatile boolean directRequested=false;
    private final ThreadLocal<DirectTransport> directConnections=new ThreadLocal<>();
    private final Set<DirectTransport> openDirect=Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<DirectTransport,Boolean>());
    private volatile long directDiscoveryAt=0;
    private final java.util.concurrent.atomic.AtomicBoolean directDiscoveryBusy=new java.util.concurrent.atomic.AtomicBoolean();
    private Button directButton,networkDetailsButton;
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
    }
    private TextView hotspotDetail;
    private static final int HOTSPOT_PERMISSION=82;
    private volatile Peer peer;
    private volatile boolean visible=false, working=false;
    private TextView status, offersLabel; private EditText code; private LinearLayout downloads;
    private Button send, receive; private EditText textInput; private CompoundButton autoReceive; private volatile boolean autoReceiveEnabled=true;
    private List<Uri> selected=new ArrayList<>(); private File export;
    private NsdManager nsd; private NsdManager.DiscoveryListener discovery;
    private volatile boolean resolving=false;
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
    private Button scanButton, pairButton, forgetButton, sendTextButton, pasteButton;
    private ProgressBar activityBar;
    private volatile boolean connected=false;
    private int offerCount=0;
    private volatile boolean destroyed=false;
    private LinearLayout[] pages=new LinearLayout[3];
    private ScrollView[] pageScrolls=new ScrollView[3];
    private LinearLayout nav;
    private TextView pageTitle, historyCount;
    private ImageView brandIcon;
    private LinearLayout titleGroup;
    private LinearLayout navHost;
    private TextView[] navLabels=new TextView[3];
    private ImageView[] navIcons=new ImageView[3];
    private LinearLayout[] navItems=new LinearLayout[3];
    private int activePage=-1, historyLimit=20;
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private boolean previousBackgroundReceive=false;
    private TextView backgroundStatus, autoClipboardStatus;
    private android.widget.Switch autoClipboardSwitch;
    private boolean syncingAutoClipboardSwitch;
    private final Runnable backgroundUi=new Runnable(){public void run(){if(destroyed)return;if(visible){clearRejectedPeer();syncDirectSession();if(!working&&!ConnectionService.returning){Peer recovered=ConnectionService.currentPeer(peer);if(recovered!=peer){peer=recovered;invalidateRoute();}}}if(visible&&!backgroundStartPending&&backgroundSwitch!=null&&backgroundSwitch.isChecked()!=ConnectionService.active)syncBackgroundSwitch(ConnectionService.active);if(visible&&backgroundStatus!=null){String state=ConnectionService.active?ConnectionService.status:"Background connection off";if(!autoReceiveEnabled)state+=" · Automatic receive off";if(!state.contentEquals(backgroundStatus.getText()))backgroundStatus.setText(state);}if(visible&&peer!=null&&!authRejected&&ConnectionService.recentSuccess(peer,directRequested,SystemClock.elapsedRealtime())&&(!directRequested||directReady())&&!connected){connected=true;lastHeartbeat=ConnectionService.lastSuccess;routeLabel=directRequested?"Direct Wi-Fi":"Local Wi-Fi";refreshControls();}if(visible&&previousBackgroundReceive!=ConnectionService.receiving){previousBackgroundReceive=ConnectionService.receiving;refreshControls();refreshDownloads();}if(visible){if(activePage==2)refreshAutoClipboardStatus();if(lastUiPaused!=ConnectionPolicy.paused()){lastUiPaused=ConnectionPolicy.paused();refreshControls();}uiHandler.postDelayed(this,ConnectionPolicy.paused()&&!working&&!ConnectionService.receiving?3000:1500);}}};
    private Button pauseButton, idleButton; private volatile long nextUiBeat; private boolean lastUiPaused;
    private EditText historySearch;
    private ArrayList<File> historySnapshot=new ArrayList<>();
    private Map<File,HistoryIndex.Entry> historyMetadata=Collections.emptyMap();
    private final ExecutorService historyWorker=Executors.newSingleThreadExecutor();
    private boolean historyScanning, historyDirty;
    private long historyGeneration;
    private boolean historyLoaded;
    private final java.text.DateFormat historyDateFormat=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT);
    private void releaseHistory(){historyGeneration++;historyDirty=false;historyLoaded=false;historySnapshot.clear();historyMetadata=Collections.emptyMap();downloads.removeAllViews();}
    private ScheduledFuture<?> offerPoll;
    private final Runnable historySearchRender=()->{if(!destroyed&&visible&&activePage==1&&historyLoaded)renderHistory();};

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        inbox=new File(getFilesDir(),"Received"); parts=new File(getFilesDir(),"Partial");
        inbox.mkdirs(); parts.mkdirs();
        ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),getPreferences(MODE_PRIVATE).getBoolean("pause31",false),SystemClock.elapsedRealtime());
        try { peer=load(this); } catch(Exception e) { peer=null; credentialReadFailed=true; android.util.Log.e("DropShelfConnect","Stored credential could not be opened",e); }
        directRequested=ConnectionService.active?ConnectionService.directRequired:getPreferences(MODE_PRIVATE).getBoolean("directRequired",false);vpnAllowed=getPreferences(MODE_PRIVATE).getBoolean("vpnAllowed",false); autoCopyText=getPreferences(MODE_PRIVATE).getBoolean("autoCopyText",false);
        LinearLayout shell=new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(color(R.color.ds_background)); shell.setClipChildren(true); shell.setClipToPadding(true);
        setContentView(shell);
        LinearLayout header=new LinearLayout(this); header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16),dp(6),dp(16),dp(6)); header.setMinimumHeight(dp(56)); shell.addView(header,new LinearLayout.LayoutParams(-1,-2));
        brandIcon=new ImageView(this); brandIcon.setImageResource(R.drawable.ic_dropshelf);
        brandIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(brandIcon,new LinearLayout.LayoutParams(dp(40),dp(40)));
        LinearLayout heading=new LinearLayout(this); titleGroup=heading; heading.setOrientation(LinearLayout.VERTICAL); heading.setPadding(dp(12),0,0,0);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        pageTitle=label(heading,"DropShelf",24,true,R.color.ds_text);
        if(Build.VERSION.SDK_INT>=28)pageTitle.setAccessibilityHeading(true);
        status=label(shell,"",12,false,R.color.ds_secondary); status.setPadding(dp(16),dp(4),dp(16),dp(4));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setMaxLines(3); status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Transfer status").setMessage(status.getText()).setPositiveButton("OK",null).show());
        activityBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        activityBar.setIndeterminate(true); activityBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(color(R.color.ds_accent)));
        shell.addView(activityBar,new LinearLayout.LayoutParams(-1,dp(3))); activityBar.setVisibility(View.GONE);
        navHost=new LinearLayout(this); navHost.setOrientation(LinearLayout.VERTICAL); shell.addView(navHost,new LinearLayout.LayoutParams(-1,0,1));
        android.widget.FrameLayout content=new android.widget.FrameLayout(this); navHost.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        for(int i=0;i<3;i++){
            ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true); scroll.setClipToPadding(true);
            scroll.setVerticalScrollBarEnabled(false); pageScrolls[i]=scroll;
            LinearLayout page=new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL); page.setPadding(dp(16),dp(4),dp(16),dp(16));
            page.setFocusableInTouchMode(true); ScrollView.LayoutParams pageParams=new ScrollView.LayoutParams(-1,-2,android.view.Gravity.TOP|android.view.Gravity.CENTER_HORIZONTAL); scroll.addView(page,pageParams); pages[i]=page;
            scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{int width=Math.min(r-l,dp(600));if(width>0&&page.getLayoutParams().width!=width){page.getLayoutParams().width=width;page.requestLayout();}});
            content.addView(scroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        }
        LinearLayout root=pages[0];
        LinearLayout device=card(root);
        LinearLayout deviceRow=new LinearLayout(this); deviceRow.setGravity(android.view.Gravity.CENTER_VERTICAL); device.addView(deviceRow);
        ImageView macIcon=new ImageView(this); macIcon.setImageResource(R.drawable.ds_mac); macIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); macIcon.setColorFilter(color(R.color.ds_teal));
        macIcon.setPadding(dp(10),dp(10),dp(10),dp(10));macIcon.setBackground(rounded(color(R.color.ds_connected_bg),24,false));
        deviceRow.addView(macIcon,new LinearLayout.LayoutParams(dp(44),dp(44)));
        LinearLayout deviceText=new LinearLayout(this);deviceText.setOrientation(LinearLayout.VERTICAL);deviceText.setPadding(dp(12),0,0,0);deviceRow.addView(deviceText,new LinearLayout.LayoutParams(0,-2,1));
        connectionTitle=label(deviceText,"Not paired",16,true,R.color.ds_text);
        connectionDetail=label(deviceText,"Pair once to send and receive securely.",13,false,R.color.ds_secondary);
        pairingCard=section(root); sectionTitle(pairingCard,"Pair your Mac");
        label(pairingCard,"Scan the QR or enter the code shown on your Mac.",14,false,R.color.ds_secondary);
        scanButton=action(pairingCard,"Scan QR code",true,v->scan()); buttonIcon(scanButton,R.drawable.ds_qr);
        code=field(pairingCard,"Pairing code",true);
        pairButton=button(pairingCard,"Pair using code",v->pair(code.getText().toString().trim()));
        actionsCard=card(root); sectionTitle(actionsCard,"Send to Mac");
        send=action(actionsCard,"Send files",true,v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);startActivityForResult(i,PICK);}); buttonIcon(send,R.drawable.ds_upload);
        label(actionsCard,"Text or link",13,true,R.color.ds_secondary).setPadding(0,dp(14),0,0);
        textInput=field(actionsCard,"Message or URL",false);
        LinearLayout buttons=new LinearLayout(this); buttons.setOrientation(LinearLayout.HORIZONTAL); actionsCard.addView(buttons);
        pasteButton=action(buttons,"Paste",false,v->{android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE); ClipData clip=cm==null?null:cm.getPrimaryClip(); if(clip!=null&&clip.getItemCount()>0)textInput.setText(clip.getItemAt(0).coerceToText(this));else message("Clipboard is empty");});
        sendTextButton=action(buttons,"Send text",false,v->sendText(textInput.getText().toString())); buttonIcon(sendTextButton,R.drawable.ds_send); buttonIcon(pasteButton,R.drawable.ds_clipboard);
        LinearLayout receiving=card(root); sectionTitle(receiving,"Incoming");
        offersLabel=label(receiving,"No queued files",14,false,R.color.ds_secondary);
        receive=button(receiving,"Receive queued files",v->receiveFiles());
        
        inboxCard=pages[1];
        historySearch=field(inboxCard,"Search received files",true); fieldIcon(historySearch,R.drawable.ds_search);
        LinearLayout historyActions=new LinearLayout(this);historyActions.setOrientation(LinearLayout.HORIZONTAL);inboxCard.addView(historyActions);
        button(historyActions,"Clear history",v->hideHistory(new ArrayList<>(historySnapshot)));
        button(historyActions,"Restore hidden",v->new AlertDialog.Builder(this).setTitle("Restore hidden history?").setMessage("Previously hidden received files will appear again.").setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,w)->{getPreferences(MODE_PRIVATE).edit().remove("hiddenHistory31").apply();refreshDownloads();}).show());
        label(inboxCard,"Swipe left on a row to hide it. Files are kept.",12,false,R.color.ds_secondary);
        historyCount=label(inboxCard,"",12,false,R.color.ds_secondary); historyCount.setPadding(0,dp(8),0,dp(4));
        historySearch.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int before,int count){historyLimit=20;uiHandler.removeCallbacks(historySearchRender);uiHandler.postDelayed(historySearchRender,150);}public void afterTextChanged(android.text.Editable e){}});
        downloads=new LinearLayout(this);downloads.setOrientation(LinearLayout.VERTICAL);inboxCard.addView(downloads);
        LinearLayout settings=card(pages[2]);sectionTitle(settings,"Connection & battery");
        pauseButton=button(settings,"Pause connection",v->togglePause());
        idleButton=button(settings,idleTitle(),v->chooseIdle());
        label(settings,"Pause automatic transfers and clipboard when the Mac window is closed or unreachable. Resume on reopening (up to 30–60 seconds).",12,false,R.color.ds_secondary);
        autoReceive=new android.widget.Switch(this); autoReceive.setText("Automatic receive"); autoReceive.setTextColor(color(R.color.ds_text)); autoReceive.setTextSize(15);autoReceive.setMinHeight(dp(48));
        autoReceiveEnabled=getPreferences(MODE_PRIVATE).getBoolean("autoReceive",true); autoReceive.setChecked(autoReceiveEnabled);
        autoReceive.setOnCheckedChangeListener((b,c)->{autoReceiveEnabled=c;publishBackground();getPreferences(MODE_PRIVATE).edit().putBoolean("autoReceive",c).apply();}); settingSwitch(settings,autoReceive,"Automatic receive","Receive files from your paired Mac.");
        backgroundSwitch=new android.widget.Switch(this);backgroundSwitch.setText("Stay connected in background");backgroundSwitch.setTextColor(color(R.color.ds_text));backgroundSwitch.setMinHeight(dp(48));backgroundSwitch.setChecked(false);settingSwitch(settings,backgroundSwitch,"Background connection","Stay available when using other apps.");
        backgroundStatus=label(settings,"",13,false,R.color.ds_secondary);
        button(settings,"Android battery settings",v->{try{startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(RuntimeException e){message("Open Android Settings > Apps > DropShelf Connect > Battery");}});
        backgroundSwitch.setOnCheckedChangeListener((b,c)->{if(syncingBackgroundSwitch)return;if(c){if(peer==null){b.setChecked(false);message("Pair your Mac first");return;}if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){backgroundStartPending=true;requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},BACKGROUND_PERMISSION);return;}startBackground();}else{backgroundStartPending=false;getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();stopService(new Intent(this,ConnectionService.class));}});
        LinearLayout trust=card(pages[2]);sectionTitle(trust,"Paired device");
        forgetButton=button(trust,"Forget paired Mac",v->new AlertDialog.Builder(this).setTitle("Forget paired Mac?").setMessage("End trusted pairing on both devices when reachable. Received files stay safe.").setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w)->forgetMac()).show());
        forgetButton.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{color(R.color.ds_secondary),color(R.color.ds_danger)})); buttonIcon(forgetButton,R.drawable.ds_link_off);
        android.widget.Switch clip=new android.widget.Switch(this);clip.setText("Copy received text automatically");clip.setTextColor(color(R.color.ds_text));clip.setMinHeight(dp(48));clip.setChecked(autoCopyText);clip.setOnCheckedChangeListener((b,c)->{autoCopyText=c;publishBackground();getPreferences(MODE_PRIVATE).edit().putBoolean("autoCopyText",c).apply();});LinearLayout clipboard=card(pages[2]);sectionTitle(clipboard,"Clipboard");settingSwitch(clipboard,clip,"Mac → Phone","Receive copied Mac text automatically.");
        autoClipboardSwitch=new android.widget.Switch(this);autoClipboardSwitch.setChecked(getPreferences(MODE_PRIVATE).getBoolean(AutoClipboard.ENABLED,false));
        settingSwitch(clipboard,autoClipboardSwitch,"Phone → Mac automatically (beta)","Requires DropShelf Keyboard as your default keyboard. Sends eligible new text to your trusted Mac, even with the app closed.");
        autoClipboardSwitch.setOnCheckedChangeListener((b,on)->{if(syncingAutoClipboardSwitch)return;if(!on){disableAutomaticClipboard();return;}Peer target=peer;if(target==null||!target.permanent){disableAutomaticClipboard();message("Pair a trusted Mac first");return;}new AlertDialog.Builder(this).setTitle("Enable automatic clipboard?").setMessage("New copied text may contain private information. Eligible text is sent over encrypted local Wi-Fi to this paired Mac only. Sensitive-marked clips and likely one-time codes are skipped, but unmarked secrets may still sync. Requires the basic DropShelf Keyboard in place of Gboard and an active background connection. You can switch off anytime.").setNegativeButton("Cancel",(d,w)->disableAutomaticClipboard()).setOnCancelListener(d->disableAutomaticClipboard()).setPositiveButton("Enable",(d,w)->{if(!AutoClipboard.identity(target).equals(AutoClipboard.identity(peer))){disableAutomaticClipboard();return;}getPreferences(MODE_PRIVATE).edit().putBoolean(AutoClipboard.ENABLED,true).putString(AutoClipboard.TARGET,AutoClipboard.identity(target)).apply();refreshAutoClipboardStatus();}).show();});
        autoClipboardStatus=label(clipboard,"",12,true,R.color.ds_accent_ink);
        button(clipboard,"1. Enable DropShelf Keyboard",v->startActivity(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)));
        button(clipboard,"2. Choose default keyboard",v->{android.view.inputmethod.InputMethodManager m=getSystemService(android.view.inputmethod.InputMethodManager.class);if(m!=null)m.showInputMethodPicker();});
        refreshAutoClipboardStatus();
        buttonIcon(button(clipboard,"Send current clipboard to Mac",v->startActivity(new Intent(this,ClipboardSendActivity.class))),R.drawable.ds_clipboard);
        buttonIcon(button(clipboard,"Add Send to Mac quick tile",v->addClipboardTile()),R.drawable.ds_clipboard);
        label(clipboard,"Prefer Gboard? Use Send to Mac in Quick Settings or the text selection menu.",13,false,R.color.ds_secondary);
        LinearLayout route=card(pages[2]); sectionTitle(route,"Network");
        android.widget.Switch vpn=new android.widget.Switch(this);vpn.setText("Allow private VPN transfers");vpn.setTextColor(color(R.color.ds_text));vpn.setMinHeight(dp(48));vpn.setChecked(vpnAllowed);vpn.setOnCheckedChangeListener((b,c)->{vpnAllowed=c;publishBackground();invalidateRoute();closeDirectConnections();getPreferences(MODE_PRIVATE).edit().putBoolean("vpnAllowed",c).apply();connected=false;routeLabel="";refreshControls();});settingSwitch(route,vpn,"Private VPN transfers","Allow sharing over a configured private VPN.");
        networkState=label(route,"",15,true,R.color.ds_text);
        networkState.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hotspotDetail=label(route,"",13,false,R.color.ds_secondary);
        directButton=button(route,"Connect directly",v->chooseDirectMode());buttonIcon(directButton,R.drawable.ds_wifi);
        networkDetailsButton=button(route,"Wi-Fi connection details",v->showNetworkDetails());
        networkDetailsButton.setVisibility(View.GONE);
        buttonIcon(button(route,"Measure network speed",v->measureNetwork()),R.drawable.ds_speed);
        LinearLayout advanced=new LinearLayout(this);advanced.setOrientation(LinearLayout.VERTICAL);
        Button advancedButton=button(route,"Advanced network settings",v->{boolean show=advanced.getVisibility()!=View.VISIBLE;advanced.setVisibility(show?View.VISIBLE:View.GONE);});buttonIcon(advancedButton,R.drawable.ds_settings);
        route.addView(advanced,new LinearLayout.LayoutParams(-1,-2));advanced.setVisibility(View.GONE);
        label(advanced,"If Direct Wi-Fi rediscovery fails, enter the Mac’s private IPv4 address. Internet fallback remains blocked.",13,false,R.color.ds_secondary);
        EditText routeField=field(advanced,"Mac IPv4 address",true);
        button(advanced,"Use address",v->changeRoute(routeField.getText().toString().trim()));
        pages[2].removeView(trust);pages[2].addView(trust);
        LinearLayout updates=card(pages[2]); sectionTitle(updates,"Software updates");
        Button checkUpdate=button(updates,"Check for updates",v->checkForUpdates((Button)v));
        label(updates,"Checks GitHub for preview releases. Installation is manual.",13,false,R.color.ds_secondary);
        label(pages[2],"DropShelf Connect " + installedVersionName(),12,false,R.color.ds_secondary).setPadding(0,dp(16),0,dp(8));
        View divider=new View(this);divider.setBackgroundColor(color(R.color.ds_border));navHost.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        nav=new LinearLayout(this); nav.setGravity(android.view.Gravity.CENTER);nav.setPadding(dp(8),dp(4),dp(8),dp(4)); nav.setBackgroundColor(color(R.color.ds_card));
        navHost.addView(nav,new LinearLayout.LayoutParams(-1,-2));
        String[] names={"Transfer","Files","Settings"}; int[] icons={R.drawable.ds_transfer,R.drawable.ds_files,R.drawable.ds_settings};
        for(int i=0;i<3;i++){
            final int tab=i; LinearLayout item=new LinearLayout(this);item.setOrientation(LinearLayout.VERTICAL);item.setGravity(android.view.Gravity.CENTER);item.setMinimumHeight(dp(64));item.setPadding(dp(4),dp(4),dp(4),dp(4));
            nav.addView(item,new LinearLayout.LayoutParams(0,-2,1));navItems[i]=item;
            ImageView im=new ImageView(this);im.setImageResource(icons[i]);im.setPadding(dp(16),dp(4),dp(16),dp(4));im.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);item.addView(im,new LinearLayout.LayoutParams(dp(56),dp(32)));navIcons[i]=im;
            TextView title=new TextView(this);title.setText(names[i]);title.setTextSize(12);title.setGravity(android.view.Gravity.CENTER);title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);item.addView(title);navLabels[i]=title;
            item.setContentDescription(names[i]);item.setFocusable(true);item.setOnClickListener(v->showPage(tab));
        }
        navHost.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            boolean wide=r-l>=dp(720);boolean rail=navHost.getOrientation()==LinearLayout.HORIZONTAL;
            if(wide==rail)return;
            navHost.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            nav.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
            nav.setGravity(wide?android.view.Gravity.TOP|android.view.Gravity.CENTER_HORIZONTAL:android.view.Gravity.CENTER);
            navHost.removeView(nav);navHost.removeView(divider);
            if(wide){navHost.addView(nav,0,new LinearLayout.LayoutParams(dp(88),-1));navHost.addView(divider,1,new LinearLayout.LayoutParams(dp(1),-1));content.setLayoutParams(new LinearLayout.LayoutParams(0,-1,1));}
            else{content.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));navHost.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));navHost.addView(nav,new LinearLayout.LayoutParams(-1,-2));}
            for(LinearLayout item:navItems)item.setLayoutParams(wide?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
        });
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
        }
        showPage(state==null?0:Math.max(0,Math.min(2,state.getInt("page",0))));
        status.setText(peer==null?(credentialReadFailed?"Saved credential could not be opened. Pair again to replace it safely.":"Ready to pair"):"Looking for your paired Mac…");
        refreshControls();pages[activePage].requestFocus();
        acceptIntent(getIntent());
        
        heartbeatWorker.scheduleWithFixedDelay(this::heartbeat,0,3,TimeUnit.SECONDS);
    }
    int dp(int n){return (int)(getResources().getDisplayMetrics().density*n+.5f);}
    int color(int res){return getColor(res);}
    android.graphics.drawable.GradientDrawable rounded(int fill,int radius,boolean border){
        android.graphics.drawable.GradientDrawable d=new android.graphics.drawable.GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(radius));if(border)d.setStroke(dp(1),color(R.color.ds_border));return d;
    }
    LinearLayout card(LinearLayout root){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(16),dp(14),dp(16),dp(14));c.setBackground(rounded(color(R.color.ds_card),20,false));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(12);root.addView(c,lp);return c;}
    LinearLayout section(LinearLayout root){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(0,dp(16),0,dp(6));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);root.addView(c,lp);return c;}
    TextView label(LinearLayout parent,String value,int size,boolean bold,int ink){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color(ink));t.setLineSpacing(dp(2),1);t.setTypeface(android.graphics.Typeface.create(bold?"sans-serif-medium":"sans-serif",android.graphics.Typeface.NORMAL));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(3);parent.addView(t,lp);return t;}
    EditText field(LinearLayout parent,String hint,boolean single){EditText e=new EditText(this);e.setHint(hint);e.setTextColor(color(R.color.ds_text));e.setHintTextColor(color(R.color.ds_secondary));e.setTextSize(15);e.setTypeface(android.graphics.Typeface.create("sans-serif",0));e.setSingleLine(single);if(!single){e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);e.setMinLines(1);e.setMaxLines(4);e.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);}else e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);e.setPadding(dp(12),dp(10),dp(12),dp(10));e.setMinHeight(dp(48));e.setBackground(rounded(color(R.color.ds_background),8,true));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);lp.bottomMargin=dp(4);parent.addView(e,lp);return e;}
    Button action(LinearLayout root,String s,boolean primary,View.OnClickListener click){
        Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextSize(14);b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setPadding(dp(14),dp(8),dp(14),dp(8));b.setTypeface(android.graphics.Typeface.create("sans-serif-medium",0));b.setTextColor(color(primary?R.color.ds_on_accent:R.color.ds_text));b.setStateListAnimator(null);
        android.graphics.drawable.GradientDrawable normal=rounded(color(primary?R.color.ds_accent:R.color.ds_control),16,false);
        android.graphics.drawable.StateListDrawable bg=new android.graphics.drawable.StateListDrawable();bg.addState(new int[]{-android.R.attr.state_enabled},rounded(color(R.color.ds_control),16,false));bg.addState(new int[]{},normal);
        b.setBackgroundTintList(null);b.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33888888),bg,null));b.setTextColor(new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{color(R.color.ds_secondary),color(primary?R.color.ds_on_accent:R.color.ds_text)}));
        b.setOnClickListener(v->{try{click.onClick(v);}catch(RuntimeException|LinkageError e){android.util.Log.e("DropShelfConnect","UI action failed",e);message("Action unavailable. Please retry or use the alternative control.");}});
        boolean horizontal=root.getOrientation()==LinearLayout.HORIZONTAL;LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(horizontal?0:-1,-2,horizontal?1:0);lp.topMargin=dp(8);if(horizontal)lp.setMarginEnd(root.getChildCount()==0?dp(8):0);root.addView(b,lp);return b;
    }
    Button button(LinearLayout root,String s,View.OnClickListener click){return action(root,s,false,click);}
    private void sectionTitle(LinearLayout root,String title){TextView t=label(root,title,14,true,title.equals("Clipboard")?R.color.ds_violet:title.equals("Connection & battery")?R.color.ds_teal:title.equals("Incoming")?R.color.ds_teal:R.color.ds_accent_ink);if(Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);t.setPadding(0,0,0,dp(4));}
    private void buttonIcon(Button b,int res){android.graphics.drawable.Drawable d=getDrawable(res);if(d==null)return;d=d.mutate();d.setBounds(0,0,dp(20),dp(20));b.setCompoundDrawablesRelative(d,null,null,null);b.setCompoundDrawableTintList(b.getTextColors());b.setCompoundDrawablePadding(dp(8));}
    private void fieldIcon(EditText e,int res){android.graphics.drawable.Drawable d=getDrawable(res);if(d==null)return;d=d.mutate();d.setTint(color(R.color.ds_secondary));d.setBounds(0,0,dp(20),dp(20));e.setCompoundDrawablesRelative(d,null,null,null);e.setCompoundDrawablePadding(dp(8));}
    private void settingSwitch(LinearLayout root,CompoundButton control,String title,String summary){
        control.setText(title);control.setTextSize(15);control.setTextColor(color(R.color.ds_text));control.setMinHeight(dp(48));control.setMinimumHeight(dp(48));control.setPadding(0,dp(4),0,dp(4));
        root.addView(control,new LinearLayout.LayoutParams(-1,-2));TextView detail=label(root,summary,12,false,R.color.ds_secondary);detail.setPadding(0,0,dp(8),dp(10));
        line(root);
    }
    private void line(LinearLayout root){View line=new View(this);line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);line.setBackgroundColor(color(R.color.ds_border));root.addView(line,new LinearLayout.LayoutParams(-1,Math.max(1,dp(1)/2)));}
    private int iconForFile(File f){String name=f.getName().toLowerCase(Locale.ROOT);int dot=name.lastIndexOf('.');String ext=dot<0?"":name.substring(dot+1);String mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);if(mime!=null){if(mime.startsWith("image/"))return R.drawable.ds_image;if(mime.startsWith("video/"))return R.drawable.ds_video;if(mime.startsWith("audio/"))return R.drawable.ds_audio;if(mime.equals("application/pdf"))return R.drawable.ds_pdf;}if(Arrays.asList("zip","rar","7z","tar","gz","bz2","xz","apk","dmg").contains(ext))return R.drawable.ds_archive;if(Arrays.asList("txt","md","log","csv","json","xml").contains(ext))return R.drawable.ds_textfile;return R.drawable.ds_document;}

    private void scan(){if(working||ConnectionService.receiving||ConnectionService.returning||(peer!=null&&!authRejected))return;try{Class.forName("androidx.core.content.ContextCompat");new IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setPrompt("Scan the QR displayed on your Mac").setBeepEnabled(false).initiateScan();}catch(Exception|LinkageError e){android.util.Log.e("DropShelfConnect","QR unavailable",e);message("QR scanner unavailable. Paste the pairing code instead.");}}
    private void refreshControls(){if(destroyed||status==null)return;Peer saved=peer; boolean paired=saved!=null; boolean idle=!working&&!ConnectionService.receiving&&!ConnectionService.returning;
        boolean paused=ConnectionPolicy.paused();if(pauseButton!=null){pauseButton.setText(ConnectionPolicy.localPaused?"Resume connection":"Pause connection");pauseButton.setEnabled(paired);}
        if(idleButton!=null)idleButton.setText(idleTitle());
        connectionTitle.setText(paired?(authRejected?"Pairing revoked or expired":paused?ConnectionPolicy.label():connected?"Connected to Mac":activeConnection()?"Reconnecting…":"Mac offline"):getPreferences(MODE_PRIVATE).getBoolean("pairRevoked39",false)?"Pairing ended · pair again":"Not paired"); connectionTitle.setTextColor(color(paired&&connected&&!paused?R.color.ds_success:R.color.ds_text));
        connectionDetail.setText(paired?((saved.permanent?"Trusted device":"Temporary pairing")+(connected?" · "+(routeLabel.isEmpty()?"verified connection":routeLabel):authRejected?" · verification rejected":" · currently unreachable")) : "Pair once to send and receive securely.");
        pairingCard.setVisibility(paired&&!authRejected?View.GONE:View.VISIBLE);scanButton.setEnabled(idle);pairButton.setEnabled(idle);code.setEnabled(idle);
        actionsCard.setVisibility(paired&&!authRejected?View.VISIBLE:View.GONE);send.setEnabled(paired&&idle&&!paused);sendTextButton.setEnabled(paired&&idle&&!paused);pasteButton.setEnabled(paired&&idle);textInput.setEnabled(paired&&idle);autoReceive.setEnabled(paired&&idle);receive.setEnabled(paired&&idle&&!paused&&offerCount>0);receive.setVisibility(paired&&offerCount>0?View.VISIBLE:View.GONE);forgetButton.setEnabled(paired&&idle);activityBar.setVisibility(working?View.VISIBLE:View.GONE);
        renderNetworkControls();
        offersLabel.setText(!paired?"Pair a Mac to receive files":offerCount==0?"No queued files":offerCount+" file(s) waiting from Mac");
    }
    void refreshOnUi(){runOnUiThread(this::refreshControls);}
    void message(String s){runOnUiThread(()->{if(!destroyed){if(!status.getText().toString().equals(s)){status.setText(s);if(activePage!=0&&visible&&!working)Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}refreshControls();}});}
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
    private void publishBackground(){if(revoked(peer))return;getPreferences(MODE_PRIVATE).edit().putBoolean("directRequired",directRequested).apply();ConnectionService.snapshot(peer,directRequested,autoReceiveEnabled,vpnAllowed,autoCopyText);}
    private void syncBackgroundSwitch(boolean enabled){if(backgroundSwitch!=null&&backgroundSwitch.isChecked()!=enabled){syncingBackgroundSwitch=true;backgroundSwitch.setChecked(enabled);syncingBackgroundSwitch=false;}}

    private void startBackground(){if(peer==null||revoked(peer)){clearRejectedPeer();return;}try{publishBackground();backgroundStartPending=true;getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",true).apply();startForegroundService(new Intent(this,ConnectionService.class));uiHandler.postDelayed(()->{backgroundStartPending=false;if(!destroyed){syncBackgroundSwitch(ConnectionService.active);if(!ConnectionService.active){getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();message("Background service did not start. Check notification permission.");}}},2000);message("Starting background connection…");}catch(RuntimeException e){backgroundStartPending=false;syncBackgroundSwitch(false);getPreferences(MODE_PRIVATE).edit().putBoolean("backgroundEnabled",false).apply();message("Background connection unavailable");}}
    @Override protected void onStart(){super.onStart();clearRejectedPeer();visible=true;ConnectionService.uiVisible=true;syncDirectSession();if(offerPoll==null||offerPoll.isDone())offerPoll=worker.scheduleWithFixedDelay(()->{if(visible&&ownUiConnection()&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&peer!=null&&connected&&!authRejected&&!ConnectionPolicy.paused())poll();},0,2,TimeUnit.SECONDS);uiHandler.removeCallbacks(backgroundUi);uiHandler.post(backgroundUi);nextUiBeat=0;ConnectionService.uiVisible=true;Peer recovered=ConnectionService.currentPeer(peer);if(recovered!=peer){peer=recovered;invalidateRoute();}publishBackground();ConnectionService.uiBusy=working;if(!backgroundStartPending){if(!ConnectionService.active&&peer!=null&&getPreferences(MODE_PRIVATE).getBoolean("backgroundEnabled",false)&&(Build.VERSION.SDK_INT<33||checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)){syncBackgroundSwitch(true);startBackground();}else syncBackgroundSwitch(ConnectionService.active);}if(ConnectionService.recentSuccess(peer,directRequested,SystemClock.elapsedRealtime())&&(!directRequested||directReady())){connected=true;lastHeartbeat=ConnectionService.lastSuccess;routeLabel=directRequested?"Direct Wi-Fi":"Local Wi-Fi";}refreshDownloads();refreshControls();discover();if(peer!=null&&!destroyed)heartbeatWorker.execute(this::heartbeat);}
    @Override protected void onStop(){syncDirectSession();visible=false;releaseHistory();if(offerPoll!=null){offerPoll.cancel(false);offerPoll=null;}uiHandler.removeCallbacks(historySearchRender);uiHandler.removeCallbacks(backgroundUi);publishBackground();ConnectionService.uiVisible=false;ConnectionService.kick();if(ConnectionService.active&&!working)stopDiscovery();if(!ConnectionService.active&&!working){connected=false;lastHeartbeat=0;stopDiscovery();}super.onStop();}
    @Override protected void onDestroy(){destroyed=true;uiHandler.removeCallbacks(backgroundUi);uiHandler.removeCallbacks(historySearchRender);ConnectionService.uiVisible=false;stopDiscovery();closeDirectConnections();if(!ConnectionService.active)DirectSession.stop();worker.shutdownNow();routeWorker.shutdownNow();heartbeatWorker.shutdownNow();historyWorker.shutdownNow();ConnectionService.uiBusy=false;super.onDestroy();}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);acceptIntent(i);}
    private void acceptIntent(Intent i){if(Intent.ACTION_PROCESS_TEXT.equals(i.getAction())){CharSequence t=i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);if(t!=null){showPage(0);textInput.setText(t);message("Selected text ready · tap Send text");}return;}List<Uri> list=new ArrayList<>();if(Intent.ACTION_SEND.equals(i.getAction())){Uri u=i.getParcelableExtra(Intent.EXTRA_STREAM);if(u!=null)list.add(u);}else if(Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())){ArrayList<Uri> l=i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(l!=null)list.addAll(l);}if(!list.isEmpty())confirm(list);else if(Intent.ACTION_SEND.equals(i.getAction())){CharSequence shared=i.getCharSequenceExtra(Intent.EXTRA_TEXT);if(shared!=null&&!shared.toString().isEmpty()){showPage(0);textInput.setText(shared);message("Shared text ready • tap Send text");}}}
    @Override protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);IntentResult qr=IntentIntegrator.parseActivityResult(req,res,data);if(qr!=null){if(qr.getContents()!=null)pair(qr.getContents());return;}if(res!=RESULT_OK||data==null)return;
        if(req==PICK){List<Uri> l=new ArrayList<>();if(data.getClipData()!=null)for(int k=0;k<data.getClipData().getItemCount();k++)l.add(data.getClipData().getItemAt(k).getUri());else if(data.getData()!=null)l.add(data.getData());l.removeIf(u->u==null||!"content".equals(u.getScheme()));if(!l.isEmpty()&&peer!=null&&!working)upload(l);else if(!l.isEmpty())confirm(l);}
        if(req==SAVE&&export!=null&&data.getData()!=null){File f=export;Uri dest=data.getData();worker.execute(()->{try(InputStream in=new FileInputStream(f);OutputStream out=getContentResolver().openOutputStream(dest,"w")){if(out==null)throw new IOException("Cannot save");copy(in,out);message("Saved "+f.getName());}catch(Exception e){message("Save failed: "+e.getMessage());}});}
    }
    private void confirm(List<Uri> l){l.removeIf(u->u==null||!"content".equals(u.getScheme()));if(l.isEmpty()){message("No readable selected files");return;}if(working||ConnectionService.receiving||ConnectionService.returning){message("Wait for the current transfer before sending.");return;}selected=new ArrayList<>(l);if(peer==null){message("Pair the Mac first; then send selected files.");return;}new AlertDialog.Builder(this).setTitle("Send to paired Mac?").setMessage(l.size()+" selected file(s). Original files remain untouched.").setNegativeButton("Cancel",null).setPositiveButton("Send",(d,w)->upload(l)).show();}
    private synchronized void pair(String raw){if(working||ConnectionService.receiving||ConnectionService.returning||(peer!=null&&!authRejected))return;if(raw.isEmpty()){message("Paste a pairing code first");return;}working=true;ConnectionService.uiBusy=true;message("Pairing…");worker.execute(()->{try{String invite; Peer provisional;
        String compact=raw.replaceAll("[\\s\\p{Pd}]", "").toUpperCase(Locale.ROOT);
        if(compact.matches("(?:[A-Z2-7]{12}|[A-Z2-7]{24})")){invite=compact;message("Finding Mac on the local network…");provisional=null;try{provisional=findPairUdp(compact);}catch(Exception e){android.util.Log.w("DropShelfConnect","Broadcast pairing unavailable",e);}if(provisional==null)provisional=findPair(compact);}
        else {Uri u=Uri.parse(raw);if(!"dropshelf".equals(u.getScheme())||!"pair".equals(u.getHost()))throw new IOException("Invalid pairing code");String host=u.getQueryParameter("host"),pin=u.getQueryParameter("pin"),service=u.getQueryParameter("service");invite=u.getQueryParameter("invite");int port=Integer.parseInt(u.getQueryParameter("port"));if(host==null||!host.matches("[0-9.]+")||pin==null||!pin.matches("[a-f0-9]{64}")||invite==null||service==null||port<1||port>65535)throw new IOException("Invalid pairing data");provisional=new Peer(host,port,pin,"",service,false);}
        JSONObject j=json(provisional,"POST","/v1/pair",new JSONObject().put("invite",invite).put("name",Build.MANUFACTURER+" "+Build.MODEL));String requestId=j.getString("request"), approvalPin=j.getString("pin");message("Match this code on your Mac: "+approvalPin+" • approve on Mac");long deadline=SystemClock.elapsedRealtime()+120000;JSONObject claim=null;while(SystemClock.elapsedRealtime()<deadline){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();claim=json(provisional,"POST","/v1/claim",new JSONObject().put("request",requestId));if(!claim.getBoolean("pending"))break;Thread.sleep(1200);}if(claim==null||claim.getBoolean("pending"))throw new IOException("Pairing approval expired");Peer p=new Peer(provisional.host,provisional.port,provisional.pin,claim.getString("token"),claim.getString("service"),claim.getBoolean("permanent"));if(p.permanent)store(this,p);else getPreferences(MODE_PRIVATE).edit().remove("peer").apply();peer=p;ConnectionPolicy.reset(SystemClock.elapsedRealtime());getPreferences(MODE_PRIVATE).edit().putBoolean("pairRevoked39",false).putBoolean(AutoClipboard.ENABLED,false).remove(AutoClipboard.TARGET).apply();runOnUiThread(this::disableAutomaticClipboard);credentialReadFailed=false;publishBackground();authRejected=false;failedHeartbeats=0;message(p.permanent?"Trusted device paired":"Temporary session paired");runOnUiThread(()->{code.setText("");stopDiscovery();if(visible)discover();if(!selected.isEmpty())message("Paired. Choose files again to send.");});
        }catch(Exception e){message("Pairing failed: "+e.getMessage());}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private void heartbeat(){
        Peer p=peer;if(destroyed||p==null||revoked(p)||authRejected||ConnectionService.receiving||(!activeConnection()&&!working))return;
        if(!ownUiConnection())return;
        long started=SystemClock.elapsedRealtime();ConnectionPolicy.update(started);if(!working&&started<nextUiBeat)return;
        try {
            JSONObject reply=json(p,"GET",ConnectionPolicy.heartbeat(),null);
            if(peer!=p||destroyed||(!activeConnection()&&!working))return;
            if(!reply.optBoolean("ok"))throw new IOException("Heartbeat rejected");
            boolean wasPaused=ConnectionPolicy.paused();ConnectionPolicy.observe(reply.optBoolean("macPaused"),reply.optBoolean("windowOpen",true),SystemClock.elapsedRealtime());
            String returnId=reply.optString("directReturn","");if(directRequested&&returnId.matches("[a-f0-9]{32}")&&!working&&ConnectionService.beginReturn()){try{json(p,"POST","/v1/direct-return",new JSONObject().put("id",returnId));ConnectionService.returnToRouter(this);nextUiBeat=SystemClock.elapsedRealtime()+3000;return;}catch(Exception e){ConnectionService.returning=false;throw e;}}nextUiBeat=SystemClock.elapsedRealtime()+ConnectionPolicy.interval();if(wasPaused!=ConnectionPolicy.paused())refreshOnUi();
            if(!ConnectionPolicy.paused()&&p.permanent&&autoCopyText&&visible&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this)){
                try { JSONObject clip=json(p,"GET","/v1/clipboard",null); String text=clip.optString("text",""); if(!text.isEmpty())runOnUiThread(()->{if(peer==p&&!revoked(p)&&autoCopyText&&!ConnectionPolicy.paused()&&!destroyed&&!ClipboardSync.sendingFromNotification&&ClipboardSync.unlocked(this))ClipboardSync.apply(this,text);}); } catch(Exception ignored) { /* Optional channel must not mark connection offline. */ }
            }
        }catch(Exception e){
            if(peer!=p||destroyed)return;
            nextUiBeat=SystemClock.elapsedRealtime()+ConnectionPolicy.failure(SystemClock.elapsedRealtime());
            android.util.Log.w("DropShelfConnect","Heartbeat failure: "+e.getClass().getSimpleName()+ (e instanceof HttpError?" HTTP "+((HttpError)e).code:""));
            synchronized(this){
                if(peer!=p)return;
                if(e instanceof HttpError && ((HttpError)e).code==401){authRejected=true;connected=false;lastHeartbeat=0;refreshOnUi();return;}
                if(lastHeartbeat>started)return;
                failedHeartbeats++;
                if(failedHeartbeats>=3 && SystemClock.elapsedRealtime()-lastHeartbeat>=(working?25000:15000)){boolean changed=connected;connected=false;if(changed){android.util.Log.i("DropShelfConnect","Connection offline after missed checks");refreshOnUi();}}
            }
            if(!connected&&!working){if(directReady())discoverDirect();else if(!directRequested&&SystemClock.elapsedRealtime()-lastDiscoveryRetry>15000){lastDiscoveryRetry=SystemClock.elapsedRealtime();runOnUiThread(()->{if(activeConnection()&&!connected){stopDiscovery();discover();}});}}
        }
    }
    private void poll(){Peer p=peer;try{if(p==null)return;JSONArray list=json(p,"GET","/v1/offers",null).getJSONArray("offers");runOnUiThread(()->{if(destroyed||peer!=p)return;if(offerCount!=list.length()){offerCount=list.length();refreshControls();}});if(!ConnectionPolicy.paused()&&peer==p&&activeConnection()&&ownUiConnection()&&!ConnectionService.receiving&&autoReceiveEnabled&&list.length()>0&&SystemClock.elapsedRealtime()>=nextAutoReceive)receiveFiles();}catch(Exception e){if(peer==p&&!destroyed)android.util.Log.w("DropShelfConnect","Offer poll failed: "+e.getClass().getSimpleName());}}
    private synchronized void sendText(String text){if(ConnectionPolicy.paused()){message("Resume connection first");return;}if(working||ConnectionService.receiving||ConnectionService.returning||peer==null){message("Pair first or wait for current transfer");return;}if(text.isEmpty()||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>256*1024){message("Text must be 1–256 KiB");return;}working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;worker.execute(()->{try{JSONObject body=new JSONObject().put("id",id()).put("text",text);retry(original,p->json(p,"POST","/v1/text",body));message("Text sent to Mac");runOnUiThread(()->{if(textInput.getText().toString().equals(text))textInput.setText("");});}catch(Exception e){message("Text send failed: "+e.getMessage());}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private synchronized void upload(List<Uri> list){if(ConnectionPolicy.paused()){message("Resume connection first");return;}if(working||ConnectionService.receiving||ConnectionService.returning||peer==null)return;working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;worker.execute(()->{String batch=id();try{for(Uri uri:list){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();String name=name(uri);File tmp=File.createTempFile("upload-",".part",getCacheDir());try{message("Preparing "+name);MessageDigest md=MessageDigest.getInstance("SHA-256");try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(tmp)){if(in==null)throw new IOException("Cannot read selection");copyHash(in,out,md);}String uid=id(),sha=hex(md.digest());JSONObject manifest=new JSONObject().put("id",uid).put("batch",batch).put("name",name).put("size",tmp.length()).put("sha",sha);String path="/v1/uploads/"+uid;
        JSONObject st=retry(original,p->json(p,"POST","/v1/uploads",manifest));try(RandomAccessFile f=new RandomAccessFile(tmp,"r")){int failures=0;long started=SystemClock.elapsedRealtime(),lastUI=0,initial=st.getLong("offset");while(!st.getBoolean("done")){long off=st.getLong("offset");if(off==f.length()){retry(original,p->json(p,"POST",path+"/finish",new JSONObject()));break;}if(off<0||off>f.length())throw new IOException("Invalid offset");byte[] bytes=new byte[(int)Math.min(CHUNK,f.length()-off)];f.seek(off);f.readFully(bytes);try{JSONObject ack=new JSONObject(new String(request(current(original),"PUT",path+"?offset="+off,bytes,"application/octet-stream"),java.nio.charset.StandardCharsets.UTF_8));long next=ack.getLong("offset");if(next!=off+bytes.length)throw new IOException("Unexpected acknowledgement");st=new JSONObject().put("offset",next).put("done",false);failures=0;}catch(IOException e){if(e instanceof HttpError && ((HttpError)e).code!=409)throw e;if(++failures>=5)throw e;Thread.sleep(Math.min(4000,500L<<failures));st=retry(original,p->json(p,"GET",path,null));}long now=SystemClock.elapsedRealtime();if(now-lastUI>=250||st.getLong("offset")==f.length()){lastUI=now;long sent=st.getLong("offset");message("Sending "+name+" · "+(100*sent/Math.max(1,f.length()))+"% · "+rate(sent-initial,now-started));}}}
        }finally{tmp.delete();}}message("Sent • files are in your Mac receiving shelf");runOnUiThread(()->selected.clear());}catch(Exception e){message("Transfer stopped: "+e.getMessage()+". Select files to retry.");}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private synchronized void receiveFiles(){if(ConnectionPolicy.paused())return;if(working||ConnectionService.receiving||ConnectionService.returning||peer==null)return;working=true;ConnectionService.uiBusy=true;refreshOnUi();Peer original=peer;worker.execute(()->{try{JSONArray arr=retry(original,p->json(p,"GET","/v1/offers",null)).getJSONArray("offers");for(int k=0;k<arr.length();k++){if(k>0&&ConnectionPolicy.paused())break;JSONObject j=arr.getJSONObject(k);String uid=j.getString("id"),name=safe(j.getString("name")),sha=j.getString("sha");long size=j.getLong("size");if(!uid.matches("[a-f0-9]{32}")||size<0||!sha.matches("[a-f0-9]{64}"))throw new IOException("Invalid manifest");File dir=new File(inbox,uid);dir.mkdirs();File finalFile=new File(dir,name),tmp=new File(parts,uid+".part");String path="/v1/offers/"+uid;
        if(!finalFile.exists()||!hash(finalFile).equals(sha)){MessageDigest md=MessageDigest.getInstance("SHA-256");try(RandomAccessFile f=new RandomAccessFile(tmp,"rw")){if(f.length()>size)f.setLength(0);long initial=f.length(),started=SystemClock.elapsedRealtime(),lastUI=0;f.seek(0);byte[] prefix=new byte[262144];long remain=initial;while(remain>0){int count=(int)Math.min(prefix.length,remain);f.readFully(prefix,0,count);md.update(prefix,0,count);remain-=count;}while(f.length()<size){long off=f.length();byte[] b=retry(original,p->request(p,"GET",path+"?offset="+off+"&length="+CHUNK,null,null));if(b.length==0||b.length>size-off)throw new IOException("Invalid chunk");f.seek(off);f.write(b);if(f.length()==size||f.length()/(16L*1024*1024)!=off/(16L*1024*1024))f.getFD().sync();md.update(b);long now=SystemClock.elapsedRealtime();if(now-lastUI>=250||f.length()==size){lastUI=now;message("Receiving "+name+" · "+(100*f.length()/Math.max(1,size))+"% · "+rate(f.length()-initial,now-started));}}f.getFD().sync();}if(!hex(md.digest()).equals(sha)){tmp.delete();throw new IOException("File hash mismatch");}if(!tmp.renameTo(finalFile))throw new IOException("Could not finalize file");}
        retry(original,p->json(p,"POST",path+"/finish",new JSONObject().put("sha",sha)));
        if("text".equals(j.optString("kind"))&&autoCopyText&&size<=256*1024){try(InputStream in=new FileInputStream(finalFile)){String value=new String(read(in,256*1024),java.nio.charset.StandardCharsets.UTF_8);runOnUiThread(()->{if(visible&&hasWindowFocus()&&autoCopyText&&!ConnectionPolicy.paused()&&!destroyed){android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("DropShelf text",value));}});}}
        runOnUiThread(this::refreshDownloads);}message("Received and verified");}catch(Exception e){nextAutoReceive=SystemClock.elapsedRealtime()+30000;message("Receive paused: "+e.getMessage()+". Retry when reachable.");}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private interface Op<T>{T run(Peer p)throws Exception;}
    private Peer current(Peer original)throws IOException{Peer p=peer;if(p==null||revoked(p)||!p.token.equals(original.token))throw new HttpError(401,"Pairing changed");return p;}
    private <T>T retry(Peer original,Op<T> op)throws Exception{IOException last=null;for(int i=0;i<5;i++){try{return op.run(current(original));}catch(HttpError e){throw e;}catch(IOException e){last=e;if(i<4)Thread.sleep(Math.min(4000,500L<<i));}}throw last;}
    private static class HttpError extends IOException{final int code;HttpError(int code,String s){super(s);this.code=code;}}
    private JSONObject json(Peer p,String method,String path,JSONObject body)throws Exception{return new JSONObject(new String(request(p,method,path,body==null?null:body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),"application/json"),java.nio.charset.StandardCharsets.UTF_8));}
    private static String cachedPin=""; private static SSLSocketFactory cachedFactory;
    static synchronized SSLSocketFactory factory(Peer p)throws Exception{if(p.pin.equals(cachedPin)&&cachedFactory!=null)return cachedFactory;SSLContext context=SSLContext.getInstance("TLS");context.init(null,new TrustManager[]{new X509TrustManager(){public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}public void checkClientTrusted(X509Certificate[] c,String a)throws CertificateException{throw new CertificateException("Client certificates not used");}public void checkServerTrusted(X509Certificate[] c,String a)throws CertificateException{try{if(c==null||c.length==0)throw new CertificateException("No certificate");c[0].checkValidity();if(!MessageDigest.isEqual(hex(MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())).getBytes(java.nio.charset.StandardCharsets.US_ASCII),p.pin.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))throw new CertificateException("Mac identity changed");}catch(GeneralSecurityException e){throw new CertificateException(e);}}}},new SecureRandom());cachedFactory=context.getSocketFactory();cachedPin=p.pin;return cachedFactory;}
    private byte[] request(Peer p,String method,String path,byte[] body,String content)throws Exception {
        if(revoked(p))throw new HttpError(401,"Pairing ended");
        Route route=selectRoute(p);
        try {
            DirectTransport connection=directConnections.get();
            javax.net.SocketFactory bound=route.network==null?null:route.network.getSocketFactory();
            String routeKey=route.label+":"+(route.network==null?"direct":route.network.toString());
            if(connection==null||!connection.matches(p.host,p.port,route.source,p.pin,p.token,routeKey)){
                if(connection!=null){connection.close();openDirect.remove(connection);}
                connection=new DirectTransport(p.host,p.port,route.source,p.pin,p.token,bound,routeKey,route.label);
                directConnections.set(connection);openDirect.add(connection);
            }
            openDirect.add(connection);boolean beat=path.startsWith("/v1/ping?heartbeat=1");
            DirectTransport.Reply response=connection.request(factory(p),method,path,body,content,beat?5000:30000,CHUNK+65536);
            if(response.status!=200){if(PairingGuard.rejectedResponse(response.status,p.guardKey)){ConnectionService.endPairing(this,p);runOnUiThread(this::clearRejectedPeer);}throw new HttpError(response.status,"HTTP "+response.status);}
            if(revoked(p))throw new HttpError(401,"Pairing ended");
            if(p.token.length()>0&&peer==p&&route.source!=null)ConnectionService.setDirectSource(route.source);markSuccess(p,route.label);return response.body;
        } catch(IOException e){if(!working||!path.startsWith("/v1/ping?heartbeat=1"))invalidateRoute();throw e;}
    }
    private synchronized void markSuccess(Peer p,String route){if(!p.token.isEmpty()&&peer==p&&!revoked(p)&&!authRejected&&directRequested==route.equals("Direct Wi-Fi")){boolean changed=!connected||!route.equals(routeLabel);lastHeartbeat=SystemClock.elapsedRealtime();failedHeartbeats=0;connected=true;routeLabel=route;if(changed){android.util.Log.i("DropShelfConnect","Authenticated connection: "+route);refreshOnUi();}}}
    private void closeDirectConnections(){for(DirectTransport c:openDirect)c.abort();openDirect.clear();}
    private static byte[] read(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Response too large");out.write(b,0,n);}return out.toByteArray();}
    static String rate(long bytes,long ms){return String.format(Locale.ROOT,"%.1f MB/s",bytes/1000000.0/Math.max(0.001,ms/1000.0));}
    private static void copyHash(InputStream in,OutputStream out,MessageDigest md)throws IOException{byte[] b=new byte[262144];int n;while((n=in.read(b))!=-1){out.write(b,0,n);md.update(b,0,n);}}
    private static void copy(InputStream in,OutputStream out)throws IOException{byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
    private static String id(){return UUID.randomUUID().toString().replace("-","");}
    static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
    static String hash(File f)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(f)){byte[] b=new byte[262144];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return hex(d.digest());}
    static String safe(String s){s=s.replace('\\','/');s=s.substring(s.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}]","");return s.isEmpty()||s.equals(".")||s.equals("..")?"File":s;}
    private String name(Uri u){try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())return safe(c.getString(0));}catch(Exception ignored){}return "File";}
    @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putInt("page",activePage);}
    @Override public void onBackPressed(){if(activePage!=0){showPage(0);return;}super.onBackPressed();}
    private void showPage(int page){
        boolean changed=activePage!=page;if(!changed){if(page==1)refreshDownloads();return;}activePage=page;
        // Page navigation never tears down the session. Refresh authenticated presence immediately.
        nextUiBeat=0;
        if(visible && peer!=null && !destroyed && !working) heartbeatWorker.execute(this::heartbeat);
        refreshControls();
        for(int i=0;i<3;i++){
            boolean selected=i==page;pageScrolls[i].setVisibility(selected?View.VISIBLE:View.GONE);
            int tint=color(selected?R.color.ds_accent_ink:R.color.ds_secondary);navLabels[i].setTextColor(tint);navIcons[i].setColorFilter(tint);
            navItems[i].setSelected(selected);navIcons[i].setBackground(selected?rounded(color(R.color.ds_nav_selected),16,false):null);navItems[i].setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22888888),null,rounded(0xFFFFFFFF,12,false)));navLabels[i].setTypeface(android.graphics.Typeface.create(selected?"sans-serif-medium":"sans-serif",0));
        }
        pageTitle.setText(page==0?"DropShelf":page==1?"Files":"Settings");
        brandIcon.setVisibility(page==0?View.VISIBLE:View.GONE);titleGroup.setPadding(page==0?dp(12):0,0,0,0);
        status.setVisibility(page==0?View.VISIBLE:View.GONE);if(page==2)refreshAutoClipboardStatus();
        if(page==1)refreshDownloads();else {uiHandler.removeCallbacks(historySearchRender);if(changed)releaseHistory();}
        if(changed&&android.animation.ValueAnimator.areAnimatorsEnabled()){pageScrolls[page].animate().cancel();pageScrolls[page].setAlpha(.86f);pageScrolls[page].animate().alpha(1f).setDuration(120).start();}else pageScrolls[page].setAlpha(1f);
    }
    private void refreshDownloads(){
        if(destroyed||!visible||activePage!=1)return;
        historyGeneration++;
        if(historyScanning){historyDirty=true;return;}
        historyScanning=true;historyDirty=false;
        final long generation=historyGeneration;
        final Set<String> hidden=new HashSet<>(getPreferences(MODE_PRIVATE).getStringSet("hiddenHistory31",Collections.emptySet()));
        if(!historyLoaded)historyCount.setText("Loading received files…");
        historyWorker.execute(()->{
            List<HistoryIndex.Entry> result=null;
            try{result=HistoryIndex.scan(inbox,hidden);}catch(RuntimeException e){android.util.Log.w("DropShelfConnect","History scan failed",e);}
            final List<HistoryIndex.Entry> entries=result;
            uiHandler.post(()->{
                historyScanning=false;
                if(destroyed)return;
                if(visible&&activePage==1&&generation==historyGeneration){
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
        for(File f:historySnapshot)if(f.getName().toLowerCase(Locale.ROOT).contains(q)){groups.computeIfAbsent(f.getName(),n->new ArrayList<>()).add(f);matching++;}
        historyCount.setText(matching+" received"+(matching!=groups.size()?" · "+groups.size()+" filenames":""));
        if(groups.isEmpty()){label(downloads,q.isEmpty()?"No received files yet":"No matching files",14,false,R.color.ds_secondary).setPadding(0,dp(24),0,dp(12));return;}
        int index=0;for(ArrayList<File> group:groups.values()){
            if(index++>=historyLimit)break;
            File latest=group.get(0);LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(10),dp(12),dp(10));row.setMinimumHeight(dp(72));
            ImageView glyph=new ImageView(this);int type=iconForFile(latest);glyph.setImageResource(type);int ink=type==R.drawable.ds_pdf?R.color.ds_danger:type==R.drawable.ds_image?R.color.ds_teal:type==R.drawable.ds_video||type==R.drawable.ds_audio?R.color.ds_violet:type==R.drawable.ds_archive?R.color.ds_amber:R.color.ds_accent_ink;int tintBg=type==R.drawable.ds_pdf?R.color.ds_red_bg:type==R.drawable.ds_image?R.color.ds_connected_bg:type==R.drawable.ds_video||type==R.drawable.ds_audio?R.color.ds_violet_bg:type==R.drawable.ds_archive?R.color.ds_amber_bg:R.color.ds_control;glyph.setColorFilter(color(ink));glyph.setPadding(dp(8),dp(8),dp(8),dp(8));glyph.setBackground(rounded(color(tintBg),12,false));glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(glyph,new LinearLayout.LayoutParams(dp(40),dp(40)));
            LinearLayout info=new LinearLayout(this);info.setOrientation(LinearLayout.VERTICAL);info.setPadding(dp(12),0,dp(8),0);row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            TextView title=label(info,latest.getName(),15,true,R.color.ds_text);title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label(info,group.size()>1?group.size()+" copies · "+fileSize(latest):fileSize(latest)+" · "+fileDate(latest),12,false,R.color.ds_secondary);
            ImageView arrow=new ImageView(this);arrow.setImageResource(R.drawable.ds_chevron);arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);arrow.setColorFilter(color(R.color.ds_secondary));row.addView(arrow,new LinearLayout.LayoutParams(dp(24),dp(24)));
            row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33888888),rounded(color(R.color.ds_card),14,false),null));row.setFocusable(true);row.setOnClickListener(v->{if(group.size()==1)fileActions(latest);else{String[] options=new String[group.size()];for(int i=0;i<options.length;i++){File f=group.get(i);options[i]=fileDate(f)+" · "+fileSize(f)+" · "+(i+1);}new AlertDialog.Builder(this).setTitle(latest.getName()).setItems(options,(d,w)->fileActions(group.get(w))).setNegativeButton("Cancel",null).show();}});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);downloads.addView(row,lp);attachSwipe(row,group);
        }
        if(groups.size()>historyLimit)button(downloads,"Show more",v->{historyLimit+=20;renderHistory();});
    }
    private String idleTitle(){int n=getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0);return "Auto standby: "+(n==0?"Never":n==60?"1 hour":n+" min");}
    private void chooseIdle(){int[] choices={0,10,20,30,60};String[] labels={"Never","10 minutes","20 minutes","30 minutes","1 hour"};int selected=0;for(int i=0;i<choices.length;i++)if(choices[i]==getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0))selected=i;
        new AlertDialog.Builder(this).setTitle("Auto standby after Mac closes").setSingleChoiceItems(labels,selected,(d,w)->{getPreferences(MODE_PRIVATE).edit().putInt("idleMinutes31",choices[w]).apply();ConnectionPolicy.configure(choices[w],ConnectionPolicy.localPaused,SystemClock.elapsedRealtime());nextUiBeat=0;ConnectionService.kick();refreshControls();d.dismiss();}).setNegativeButton("Cancel",null).show();}
    private void togglePause(){boolean pause=!ConnectionPolicy.localPaused;getPreferences(MODE_PRIVATE).edit().putBoolean("pause31",pause).apply();ConnectionPolicy.configure(getPreferences(MODE_PRIVATE).getInt("idleMinutes31",0),pause,SystemClock.elapsedRealtime());nextUiBeat=0;ConnectionService.kick();refreshControls();message(pause?"Connection paused · active transfer may finish":"Resuming connection");}
    private void hideHistory(List<File> group){if(group.isEmpty())return;new AlertDialog.Builder(this).setTitle("Hide received history?").setMessage("Downloaded files will be kept.").setNegativeButton("Cancel",null).setPositiveButton("Hide",(d,w)->{Set<String> hidden=new HashSet<>(getPreferences(MODE_PRIVATE).getStringSet("hiddenHistory31",Collections.emptySet()));for(File f:group)hidden.add(f.getParentFile().getName());getPreferences(MODE_PRIVATE).edit().putStringSet("hiddenHistory31",hidden).apply();refreshDownloads();}).show();}
    private void attachSwipe(View row,List<File> group){row.setOnTouchListener(new View.OnTouchListener(){float x,y;boolean dragging;public boolean onTouch(View v,android.view.MotionEvent e){switch(e.getActionMasked()){
        case android.view.MotionEvent.ACTION_DOWN:v.animate().cancel();v.setTranslationX(0);x=e.getRawX();y=e.getRawY();dragging=false;return true;
        case android.view.MotionEvent.ACTION_MOVE:float dx=e.getRawX()-x,dy=e.getRawY()-y;if(!dragging&&dx<-dp(12)&&Math.abs(dx)>Math.abs(dy)*1.5f){dragging=true;v.getParent().requestDisallowInterceptTouchEvent(true);}if(dragging)v.setTranslationX(Math.max(-dp(110),Math.min(0,dx)));return true;
        case android.view.MotionEvent.ACTION_UP:boolean hide=dragging&&e.getRawX()-x<-dp(72);if(android.animation.ValueAnimator.areAnimatorsEnabled()&&dragging)v.animate().translationX(0).setDuration(130).start();else v.setTranslationX(0);v.getParent().requestDisallowInterceptTouchEvent(false);if(hide)hideHistory(group);else if(!dragging&&Math.abs(e.getRawY()-y)<dp(12)&&Math.abs(e.getRawX()-x)<dp(12))v.performClick();return true;
        case android.view.MotionEvent.ACTION_CANCEL:v.setTranslationX(0);v.getParent().requestDisallowInterceptTouchEvent(false);return true;default:return false;}}});}
    private void fileActions(File f){
        boolean text=f.getName().equals("DropShelf-Text.txt")&&f.length()<=256*1024;
        String[] options=text?new String[]{"Copy text","Save to Files","Hide from history"}:new String[]{"Save to Files","Hide from history"};
        new AlertDialog.Builder(this).setTitle(f.getName()).setItems(options,(d,w)->{
            if(w==options.length-1){hideHistory(Collections.singletonList(f));return;}
            if(text&&w==0){try(InputStream in=new FileInputStream(f)){String value=new String(read(in,256*1024),java.nio.charset.StandardCharsets.UTF_8);android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);cm.setPrimaryClip(ClipData.newPlainText("DropShelf text",value));message("Copied received text");}catch(Exception e){message("Copy failed");}return;}
            try{export=f;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);String filename=f.getName();int dot=filename.lastIndexOf('.');String mime=dot<0?null:android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(filename.substring(dot+1).toLowerCase(Locale.ROOT));i.setType(mime==null?"application/octet-stream":mime);i.putExtra(Intent.EXTRA_TITLE,f.getName());startActivityForResult(i,SAVE);}catch(RuntimeException e){message("Save unavailable");}
        }).setNegativeButton("Cancel",null).show();
    }
    private static synchronized javax.crypto.SecretKey key()throws Exception{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);String alias="dropshelf.connect.native.beta";if(!ks.containsAlias(alias)){KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");gen.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());gen.generateKey();}return (javax.crypto.SecretKey)ks.getKey(alias,null);}
    static SharedPreferences prefs(Context context){String cls=MainActivity.class.getName(),prefix=context.getPackageName()+".";return context.getSharedPreferences(cls.startsWith(prefix)?cls.substring(prefix.length()):cls,Context.MODE_PRIVATE);}
    static synchronized void store(Context context,Peer p)throws Exception{if(revoked(p))throw new IOException("Pairing ended");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());byte[] encrypted=c.doFinal(p.json().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));if(!prefs(context).edit().putString("peer",Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(encrypted,Base64.NO_WRAP)).putBoolean("pairRevoked39",false).commit())throw new IOException("Could not save paired credential");}
    static synchronized Peer load(Context context)throws Exception{String s=prefs(context).getString("peer",null);if(s==null||prefs(context).getBoolean("pairRevoked39",false))return null;String[] a=s.split(":");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(a[0],Base64.NO_WRAP)));return Peer.read(new JSONObject(new String(c.doFinal(Base64.decode(a[1],Base64.NO_WRAP)),java.nio.charset.StandardCharsets.UTF_8)));}
    private synchronized void commitRoute(Peer old,Peer next)throws Exception{if(peer!=old||destroyed)throw new IOException("Pairing changed");if(next.permanent)store(this,next);peer=next;invalidateRoute();publishBackground();}
    private void changeRoute(String host){if(peer==null||working||ConnectionService.receiving||ConnectionService.returning){message("Pair first or wait for the transfer");return;}if(!host.matches("[0-9.]{7,15}")){message("Enter an IPv4 address");return;}try{String[] a=host.split("\\.",-1);if(a.length!=4)throw new IllegalArgumentException();int[] n=new int[4];for(int i=0;i<4;i++){n[i]=Integer.parseInt(a[i]);if(n[i]<0||n[i]>255)throw new IllegalArgumentException();}if(!(n[0]==10||n[0]==192&&n[1]==168||n[0]==172&&n[1]>=16&&n[1]<=31||n[0]==100&&n[1]>=64&&n[1]<=127))throw new IllegalArgumentException();}catch(Exception e){message("Use a private LAN or VPN IPv4 address");return;}Peer old=peer;working=true;ConnectionService.uiBusy=true;refreshOnUi();worker.execute(()->{try{Peer next=new Peer(host,old.port,old.pin,old.token,old.service,old.permanent);json(next,"GET","/v1/ping",null);String verifiedRoute=selectRoute(next).label;commitRoute(old,next);markSuccess(next,verifiedRoute);message("Verified Mac address updated");}catch(Exception e){message("Address not verified; keeping previous route");}finally{working=false;ConnectionService.uiBusy=false;ConnectionService.kick();refreshOnUi();}});}
    private void discover(){if(peer==null||directRequested||discovery!=null||destroyed||(!visible&&!ownUiConnection()&&!ConnectionService.active))return;try{nsd=(NsdManager)getSystemService(NSD_SERVICE);discovery=new NsdManager.DiscoveryListener(){public void onDiscoveryStarted(String s){}public void onDiscoveryStopped(String s){}public void onStartDiscoveryFailed(String s,int e){discovery=null;}public void onStopDiscoveryFailed(String s,int e){}public void onServiceLost(NsdServiceInfo i){}public void onServiceFound(NsdServiceInfo i){Peer p=peer;if(p==null||resolving||!i.getServiceName().equals(p.service))return;resolving=true;try{nsd.resolveService(i,new NsdManager.ResolveListener(){public void onResolveFailed(NsdServiceInfo x,int e){resolving=false;}public void onServiceResolved(NsdServiceInfo x){resolving=false;Peer old=peer;if(old==null||!x.getServiceName().equals(old.service)||ipv4(x)==null)return;String host=ipv4(x).getHostAddress();if(host==null||host.contains(":"))return;Peer next=new Peer(host,x.getPort(),old.pin,old.token,old.service,old.permanent);if(!connected&&!working&&!ConnectionService.receiving&&!ConnectionService.returning&&(!next.host.equals(old.host)||next.port!=old.port)){routeWorker.execute(()->{try{if(peer!=old||destroyed||directRequested||connected||working||ConnectionService.receiving||ConnectionService.returning)return;json(next,"GET","/v1/ping",null);if(directRequested||connected||working||ConnectionService.receiving||ConnectionService.returning)return;String verifiedRoute=selectRoute(next).label;commitRoute(old,next);markSuccess(next,verifiedRoute);refreshOnUi();}catch(Exception ignored){}});}}});}catch(Exception e){resolving=false;}}};nsd.discoverServices("_dsconnect._tcp.",NsdManager.PROTOCOL_DNS_SD,discovery);}catch(Exception ignored){discovery=null;}}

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
        final android.net.Network network; final String label; final InetAddress source;
        Route(android.net.Network n,String l){this(n,l,null);}
        Route(android.net.Network n,String l,InetAddress a){network=n;label=l;source=a;}
        HttpsURLConnection open(URL url)throws IOException{return (HttpsURLConnection)network.openConnection(url,Proxy.NO_PROXY);}
    }
    static boolean onLink(InetAddress a,InetAddress target,int bits){if(!(a instanceof Inet4Address)||!(target instanceof Inet4Address)||bits<16||bits>30)return false;byte[] x=a.getAddress(),y=target.getAddress();for(int i=0;i<bits;i++)if(((x[i/8]^y[i/8])&(128>>(i%8)))!=0)return false;return true;}
    private List<InterfaceAddress> hotspotAddresses()throws IOException{return DirectSession.addresses(this);}
    private Route cachedRoute; private String cachedRouteKey=""; private long routeAt;
    private synchronized void invalidateRoute(){cachedRoute=null;cachedRouteKey="";}
    private synchronized Route selectRoute(Peer p)throws IOException {
        String key=p.host+"|"+directRequested+"|"+vpnAllowed+"|"+DirectSession.get().iface;
        long now=SystemClock.elapsedRealtime();
        if(cachedRoute!=null&&key.equals(cachedRouteKey)&&(working||now-routeAt<3000)){
            if(!directRequested||directReady())return cachedRoute;
        }
        Route r=resolveRoute(p);cachedRoute=r;cachedRouteKey=key;routeAt=now;return r;
    }
    private Route resolveRoute(Peer p)throws IOException {
        if(!p.host.matches("[0-9.]{7,15}"))throw new IOException("IPv4 route required");
        InetAddress target=InetAddress.getByName(p.host);if(!(target instanceof Inet4Address)||target.isLoopbackAddress()||target.isAnyLocalAddress()||target.isMulticastAddress())throw new IOException("Invalid peer route");
        if(directRequested&&!directReady())throw new IOException("Direct Wi-Fi unavailable; no internet fallback");
        if(directRequested){
            android.net.ConnectivityManager manager=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);for(android.net.Network n:manager.getAllNetworks()){android.net.NetworkCapabilities c=manager.getNetworkCapabilities(n);if(c!=null&&c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))throw new IOException("Disconnect VPN for Direct Wi-Fi");}
            if(!target.isSiteLocalAddress())throw new IOException("Direct Wi-Fi requires a local address");
            List<InterfaceAddress> candidates=hotspotAddresses();for(InterfaceAddress a:candidates)if(!a.getAddress().equals(target)&&onLink(a.getAddress(),target,a.getNetworkPrefixLength()))return new Route(null,"Direct Wi-Fi",a.getAddress());
            throw new IOException("Mac has not joined the Direct Wi-Fi hotspot; no internet fallback");
        }
        android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        android.net.Network vpn=null;
        for(android.net.Network n:cm.getAllNetworks()){
            android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(n);android.net.LinkProperties props=cm.getLinkProperties(n);if(caps==null||props==null)continue;
            if(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)){if(vpnAllowed)vpn=n;continue;}
            boolean wifi=caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),ethernet=caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);if(!wifi&&!ethernet)continue;
            for(android.net.RouteInfo rt:props.getRoutes())if(!rt.hasGateway()&&rt.getDestination().getPrefixLength()>0&&rt.getDestination().contains(target))return new Route(n,wifi?"Local Wi-Fi":"Local Ethernet");
        }
        if(vpn!=null&&vpnAllowed&&(target.isSiteLocalAddress()||((target.getAddress()[0]&255)==100&&(target.getAddress()[1]&255)>=64&&(target.getAddress()[1]&255)<=127)))return new Route(vpn,"Private VPN");
        throw new IOException("No on-link Wi-Fi route; no mobile-data fallback");
    }
    private void discoverDirect(){
        Peer old=peer;if(old==null||!directReady()||destroyed||connected||working||ConnectionService.receiving||ConnectionService.returning||SystemClock.elapsedRealtime()-directDiscoveryAt<3500||!directDiscoveryBusy.compareAndSet(false,true))return;
        directDiscoveryAt=SystemClock.elapsedRealtime();routeWorker.execute(()->{try{
            for(InterfaceAddress iface:hotspotAddresses()){
                if(!directReady()||peer!=old||destroyed||working||ConnectionService.receiving||ConnectionService.returning)break;InetAddress broadcast=iface.getBroadcast();if(broadcast==null)continue;
                String nonce=id();String query="DS17|"+old.service+"|"+nonce;byte[] data=query.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                try(DatagramSocket socket=new DatagramSocket(new InetSocketAddress(iface.getAddress(),0))){socket.setBroadcast(true);socket.setSoTimeout(1300);socket.send(new DatagramPacket(data,data.length,broadcast,old.port));long deadline=SystemClock.elapsedRealtime()+1300;
                    while(SystemClock.elapsedRealtime()<deadline){byte[] buffer=new byte[256];DatagramPacket packet=new DatagramPacket(buffer,buffer.length);socket.receive(packet);
                        String response=new String(buffer,0,packet.getLength(),java.nio.charset.StandardCharsets.US_ASCII);if(!response.equals(query)||!onLink(iface.getAddress(),packet.getAddress(),iface.getNetworkPrefixLength()))continue;
                        Peer next=new Peer(packet.getAddress().getHostAddress(),old.port,old.pin,old.token,old.service,old.permanent);
                        json(next,"GET","/v1/ping?heartbeat=1",null);if(!directRequested||!directReady()||peer!=old||connected||working||ConnectionService.receiving||ConnectionService.returning)return;Route verified=selectRoute(next);if(verified.source==null||!"Direct Wi-Fi".equals(verified.label))return;commitRoute(old,next);ConnectionService.setDirectSource(verified.source);markSuccess(next,"Direct Wi-Fi");refreshOnUi();return;
                    }
                }catch(Exception ignored){}
            }
        }catch(Exception ignored){}finally{directDiscoveryBusy.set(false);}});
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
                while(SystemClock.elapsedRealtime()<until){byte[] buf=new byte[512];DatagramPacket packet=new DatagramPacket(buf,buf.length);socket.receive(packet);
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
        if(!networkProblem.isEmpty()){title="Direct connection unavailable";detail=networkProblem;}
        else if(!directRequested){title="Local network";detail="Share over your existing Wi-Fi. No internet required.";}
        else if(starting){title="Starting private Wi-Fi…";detail="Waiting for Android to create the network.";}
        else if(verified){title="Direct Wi-Fi · Connected";detail="Mac authenticated over the private local route.";}
        else if(ready){title="Join on your Mac";detail="Approve the private network on your Mac, or open connection details to join manually.";}
        else {title="Direct Wi-Fi · Not ready";detail="Stop and retry the direct connection. No internet fallback.";}
        if(!title.contentEquals(networkState.getText()))networkState.setText(title);
        if(!detail.contentEquals(hotspotDetail.getText()))hotspotDetail.setText(detail);
        networkState.setTextColor(color(verified?R.color.ds_success:R.color.ds_text));
        String actionTitle=directRequested?"Stop direct connection":"Connect directly";
        if(!actionTitle.contentEquals(directButton.getText()))directButton.setText(actionTitle);
        directButton.setEnabled(!starting&&!working&&!ConnectionService.receiving&&!ConnectionService.returning);
        networkDetailsButton.setVisibility(ready&&!networkName.isEmpty()?View.VISIBLE:View.GONE);
    }
    private void chooseDirectMode(){
        if(working||ConnectionService.receiving||ConnectionService.returning||DirectSession.get().starting)return;
        if(directRequested){exitDirectMode();return;}
        networkProblem="";refreshControls();
        new AlertDialog.Builder(this).setTitle("Direct connection")
            .setItems(new String[]{"Private hotspot (recommended)","Wi-Fi Direct group (experimental)"},(d,which)->{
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
        label(content,"3. If the network is missing, use Other Networks → Other on Mac and enter these details manually. Enable Background connection to keep this network available when you leave the app.",13,false,R.color.ds_secondary);
        label(content,"4. Return to Transfer after joining. Your saved pairing is reused; wait for Connected.",13,false,R.color.ds_secondary);
        new AlertDialog.Builder(this).setTitle("Join from Mac").setView(content).setPositiveButton("Done",null).show();
    }
    private void exitDirectMode(){
        if(working||ConnectionService.receiving||ConnectionService.returning||DirectSession.get().starting)return;
        directRequested=false;DirectSession.stop();renderedDirect=null;syncDirectSession();
        ConnectionService.setDirectSource(null);publishBackground();invalidateRoute();closeDirectConnections();connected=false;lastHeartbeat=0;routeLabel="";
        if(visible)discover();refreshControls();
    }
    private void toggleHotspot(){startPrivateNetwork("hotspot",HOTSPOT_PERMISSION);}
    private void toggleP2p(){startPrivateNetwork("p2p",P2P_PERMISSION);}
    private void startPrivateNetwork(String mode,int request){
        if(directRequested||working||ConnectionService.receiving||ConnectionService.returning)return;
        if("p2p".equals(mode)&&!getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_WIFI_DIRECT)){message("Wi-Fi Direct not supported");return;}
        String permission=Build.VERSION.SDK_INT>=33?android.Manifest.permission.NEARBY_WIFI_DEVICES:android.Manifest.permission.ACCESS_FINE_LOCATION;
        if(checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{permission},request);return;}
        Peer p=peer;Route original=null;if(p!=null&&p.permanent)try{Route candidate=resolveRoute(p);if(candidate.network!=null&&(candidate.label.equals("Local Wi-Fi")||candidate.label.equals("Local Ethernet")))original=candidate;}catch(Exception ignored){}
        directRequested=true;ConnectionService.setDirectSource(null);publishBackground();invalidateRoute();closeDirectConnections();connected=false;lastHeartbeat=0;routeLabel="";stopDiscovery();
        DirectSession.start(this,mode,p,original==null?null:original.network,original==null?"Local Wi-Fi":original.label);syncDirectSession();
    }
    @Override public void onRequestPermissionsResult(int req,String[] permissions,int[] results){super.onRequestPermissionsResult(req,permissions,results);if(req==P2P_PERMISSION||req==HOTSPOT_PERMISSION){if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED){if(req==P2P_PERMISSION)toggleP2p();else toggleHotspot();}else message("Nearby devices permission is required for a direct connection.");}if(req==BACKGROUND_PERMISSION){backgroundStartPending=false;if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED&&backgroundSwitch.isChecked())startBackground();else backgroundSwitch.setChecked(false);}}
    private void stopDiscovery(){if(nsd!=null&&discovery!=null)try{nsd.stopServiceDiscovery(discovery);}catch(Exception ignored){}discovery=null;}
    private void checkForUpdates(Button button) {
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
}
