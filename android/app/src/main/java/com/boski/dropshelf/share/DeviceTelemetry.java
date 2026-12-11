package com.boski.dropshelf.share;

import android.content.*;
import android.os.BatteryManager;
import android.os.SystemClock;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Uses the existing authenticated heartbeat worker. No new timer, storage or wake lock. */
final class DeviceTelemetry {
    static final String TARGET="deviceStatusTarget116", BATTERY="deviceBattery116", NOTIFICATIONS="deviceNotifications116", STORAGE="deviceStorage150";
    private static String lastPeer="";private static long next;private static boolean sent;
    private static volatile boolean changed=true;
    interface Sender {JSONObject send(JSONObject body)throws Exception;}
    static void settingsChanged(){changed=true;}
    static synchronized void publish(Context c,MainActivity.Peer p,BooleanSupplier live,boolean storageSupported,Sender sender){
        String id=AutoClipboard.identity(p);if(id.isEmpty()||!live.getAsBoolean())return;
        if(!lastPeer.equals(id)){lastPeer=id;next=0;sent=false;}
        long now=SystemClock.elapsedRealtime();boolean immediate=changed;changed=false;if(!immediate&&now<next)return;
        SharedPreferences pref=MainActivity.prefs(c);boolean same=id.equals(pref.getString(TARGET,""));boolean battery=same&&pref.getBoolean(BATTERY,false),notifications=same&&pref.getBoolean(NOTIFICATIONS,false),storage=storageSupported&&same&&pref.getBoolean(STORAGE,false);
        if(!battery&&!notifications&&!storage&&!sent){next=now+30000;return;}
        next=now+30000;
        try{
            JSONObject payload=new JSONObject();
            if(battery){Intent b=c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b!=null){int level=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=b.getIntExtra(BatteryManager.EXTRA_SCALE,-1),status=b.getIntExtra(BatteryManager.EXTRA_STATUS,-1);if(level>=0&&scale>0&&level<=scale)payload.put("battery",new JSONObject().put("percent",(int)Math.round(level*100.0/scale)).put("charging",status==BatteryManager.BATTERY_STATUS_CHARGING||status==BatteryManager.BATTERY_STATUS_FULL));}}
            if(storage){android.os.StatFs fs=new android.os.StatFs(c.getFilesDir().getAbsolutePath());long free=fs.getAvailableBytes(),total=fs.getTotalBytes();if(free>=0&&total>0&&free<=total)payload.put("storage",new JSONObject().put("availableBytes",free).put("totalBytes",total));}
            if(notifications&&ClipboardSync.unlocked(c)){JSONArray summary=DeviceNotificationListener.summary(c);if(summary!=null)payload.put("notifications",summary);}
            boolean stillSame=id.equals(pref.getString(TARGET,""));
            if(!live.getAsBoolean()||changed||battery!=(stillSame&&pref.getBoolean(BATTERY,false))||notifications!=(stillSame&&pref.getBoolean(NOTIFICATIONS,false))||storage!=(storageSupported&&stillSame&&pref.getBoolean(STORAGE,false)))return;
            if(sender.send(payload).optBoolean("ok"))sent=payload.length()>0;
        }catch(Exception ignored){/* Optional status channel must not mark connection offline. */}
    }
}
