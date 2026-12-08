package com.boski.dropshelf.share;

import android.content.*;
import android.database.ContentObserver;
import android.os.*;
import android.provider.Settings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;


/** Main-thread observer; only enabled with explicit consent and our default IME. */
final class AutoClipboard implements AutoCloseable {
    static final String ENABLED="autoClipboard33", TARGET="autoClipboardTarget33";
    private final ConnectionService service;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ClipboardManager manager;
    private final SharedPreferences prefs;
    private final ClipboardManager.OnPrimaryClipChangedListener listener=this::changed;
    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener=(p,k)->{if(ENABLED.equals(k)||TARGET.equals(k))handler.post(this::refresh);};
    private final ContentObserver keyboardObserver=new ContentObserver(handler){@Override public void onChange(boolean self){refresh();}};
    private boolean listening,inFlight;
    private volatile boolean closed;
    private volatile long generation;
    private long deadline;
    private final ClipboardEventGate gate=new ClipboardEventGate();
    private final Runnable dispatch=this::dispatch;
    static boolean defaultKeyboard(Context c){
        try{String id=Settings.Secure.getString(c.getContentResolver(),Settings.Secure.DEFAULT_INPUT_METHOD);
            ComponentName selected=id==null?null:ComponentName.unflattenFromString(id);
            return new ComponentName(c,DropShelfKeyboard.class).equals(selected);
        }catch(RuntimeException e){return false;}
    }
    static String identity(MainActivity.Peer p){
        if(p==null||!p.permanent)return "";
        try{return android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest((p.pin+"\n"+p.token+"\n"+p.service).getBytes(StandardCharsets.UTF_8)),android.util.Base64.NO_WRAP);}catch(Exception e){return "";}
    }
    static boolean authorized(Context c,MainActivity.Peer p){
        SharedPreferences prefs=MainActivity.prefs(c);String id=identity(p);
        return !id.isEmpty()&&prefs.getBoolean(ENABLED,false)&&id.equals(prefs.getString(TARGET,""))&&defaultKeyboard(c)&&ClipboardSync.unlocked(c)&&!DropShelfKeyboard.sensitiveEditor;
    }
    AutoClipboard(ConnectionService s){service=s;manager=s.getSystemService(ClipboardManager.class);prefs=MainActivity.prefs(s);prefs.registerOnSharedPreferenceChangeListener(preferenceListener);try{s.getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),false,keyboardObserver);}catch(RuntimeException ignored){}refresh();}
    private void refresh(){
        if(closed)return;
        boolean wanted=manager!=null&&prefs.getBoolean(ENABLED,false)&&defaultKeyboard(service);
        if(wanted==listening)return;
        handler.removeCallbacks(dispatch);generation++;gate.reset();deadline=0;
        try{if(wanted)manager.addPrimaryClipChangedListener(listener);else if(manager!=null)manager.removePrimaryClipChangedListener(listener);listening=wanted;}catch(RuntimeException e){listening=false;}
    }
    private void changed(){
        if(closed||!listening)return;
        // Always drop earlier events, including when the latest change is sensitive or empty.
        generation++;handler.removeCallbacks(dispatch);deadline=SystemClock.elapsedRealtime()+3000;
        if(service.autoClipboardReady())handler.postDelayed(dispatch,120);
    }
    private void dispatch(){
        if(closed||!listening||!service.autoClipboardReady()||SystemClock.elapsedRealtime()>deadline)return;
        if(inFlight||service.clipboardInFlight()){handler.postDelayed(dispatch,150);return;}
        String text;try{text=ClipboardSync.readFocused(service);}catch(RuntimeException e){return;}
        if(text==null)return;
        byte[] digest;try{digest=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));}catch(Exception e){return;}
        if(gate.duplicate(digest,SystemClock.elapsedRealtime()))return;
        long sentGeneration=generation;inFlight=true;
        ConnectionService.sendAutomaticClipboard(text,()->!closed&&sentGeneration==generation,error->{inFlight=false;if(closed)return;if(error==null&&sentGeneration==generation)gate.sent(digest,SystemClock.elapsedRealtime());if(sentGeneration!=generation&&SystemClock.elapsedRealtime()<=deadline&&service.autoClipboardReady()){handler.removeCallbacks(dispatch);handler.post(dispatch);}});
    }
    @Override public void close(){closed=true;handler.removeCallbacksAndMessages(null);prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener);try{service.getContentResolver().unregisterContentObserver(keyboardObserver);}catch(RuntimeException ignored){}if(listening&&manager!=null)try{manager.removePrimaryClipChangedListener(listener);}catch(RuntimeException ignored){}listening=false;gate.reset();}
}
