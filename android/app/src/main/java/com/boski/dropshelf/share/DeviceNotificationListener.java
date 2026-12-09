package com.boski.dropshelf.share;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.TreeMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** No notification payloads retained, read or forwarded. Only app identifiers and counts. */
public final class DeviceNotificationListener extends NotificationListenerService {
    private static volatile DeviceNotificationListener current;
    @Override public void onListenerConnected(){super.onListenerConnected();current=this;}
    @Override public void onListenerDisconnected(){if(current==this)current=null;super.onListenerDisconnected();}
    @Override public void onDestroy(){if(current==this)current=null;super.onDestroy();}
    static boolean available(Context c){try {NotificationManager m=c.getSystemService(NotificationManager.class);ComponentName self=new ComponentName(c,DeviceNotificationListener.class);if(android.os.Build.VERSION.SDK_INT>=27)return m!=null&&m.isNotificationListenerAccessGranted(self);String enabled=android.provider.Settings.Secure.getString(c.getContentResolver(),"enabled_notification_listeners");if(enabled!=null)for(String item:enabled.split(":"))if(self.equals(ComponentName.unflattenFromString(item)))return true;return false;}catch(RuntimeException e){return false;}}
    static JSONArray summary(Context c) throws Exception {
        DeviceNotificationListener listener=current;if(listener==null||!available(c))return null;
        StatusBarNotification[] list=listener.getActiveNotifications();if(list==null)return null;
        Map<String,Integer> counts=new TreeMap<>();
        for(StatusBarNotification n:list){if(n==null||n.getPackageName().equals(c.getPackageName()))continue;Notification note=n.getNotification();if(note==null||note.visibility!=Notification.VISIBILITY_PUBLIC||(note.flags&Notification.FLAG_GROUP_SUMMARY)!=0)continue;
            String app=n.getPackageName();if(app.length()>160||!app.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))continue;
            if(counts.containsKey(app)||counts.size()<12)counts.put(app,Math.min(999,counts.getOrDefault(app,0)+1));
        }
        JSONArray result=new JSONArray();for(Map.Entry<String,Integer> e:counts.entrySet())result.put(new JSONObject().put("app",e.getKey()).put("count",e.getValue()));return result;
    }
}
