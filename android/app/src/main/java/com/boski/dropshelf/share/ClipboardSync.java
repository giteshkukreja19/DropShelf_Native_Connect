package com.boski.dropshelf.share;

import android.app.KeyguardManager;
import android.content.*;
import android.os.PersistableBundle;
import java.nio.charset.StandardCharsets;

/** Reads only through a focused user action or the explicitly selected default IME. */
final class ClipboardSync {
    static volatile boolean sendingFromNotification;
    private static final String LABEL="DropShelf received clipboard";
    static boolean unlocked(Context c){KeyguardManager k=c.getSystemService(KeyguardManager.class);return k!=null&&!k.isDeviceLocked();}
    static boolean allowed(String text){
        if(text==null||text.isEmpty()||text.length()>256*1024||text.getBytes(StandardCharsets.UTF_8).length>256*1024)return false;
        return !ClientSafety.sensitiveClipboard(text);
    }
    static String readFocused(Context c){
        if(!unlocked(c))return null;
        ClipboardManager m=c.getSystemService(ClipboardManager.class);if(m==null)return null;
        ClipData clip=m.getPrimaryClip();if(clip==null||clip.getItemCount()!=1)return null;
        ClipDescription d=clip.getDescription();PersistableBundle extras=d.getExtras();
        if(LABEL.contentEquals(d.getLabel()==null?"":d.getLabel())||"DropShelf text".contentEquals(d.getLabel()==null?"":d.getLabel())||(extras!=null&&extras.getBoolean("android.content.extra.IS_SENSITIVE",false)))return null;
        CharSequence value=clip.getItemAt(0).getText();String text=value==null?null:value.toString();return allowed(text)?text:null;
    }
    static java.util.List<android.net.Uri> readRichFocused(Context c){
        java.util.List<android.net.Uri> out=new java.util.ArrayList<>();if(!unlocked(c))return out;
        ClipboardManager manager=c.getSystemService(ClipboardManager.class);ClipData clip=manager==null?null:manager.getPrimaryClip();if(clip==null||clip.getItemCount()<1||clip.getItemCount()>16)return out;
        ClipDescription d=clip.getDescription();PersistableBundle extras=d.getExtras();if(LABEL.contentEquals(d.getLabel()==null?"":d.getLabel())||(extras!=null&&extras.getBoolean("android.content.extra.IS_SENSITIVE",false)))return out;
        for(int i=0;i<clip.getItemCount();i++){android.net.Uri uri=clip.getItemAt(i).getUri();if(uri==null||!"content".equals(uri.getScheme()))return java.util.Collections.emptyList();if(!out.contains(uri))out.add(uri);}return out;
    }
    static boolean apply(Context c,String text){
        if(!allowed(text)||!unlocked(c))return false;
        try{ClipboardManager m=c.getSystemService(ClipboardManager.class);if(m==null)return false;
            ClipData clip=ClipData.newPlainText(LABEL,text);PersistableBundle flags=new PersistableBundle();flags.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(flags);m.setPrimaryClip(clip);return true;
        }catch(RuntimeException e){android.util.Log.w("DropShelfConnect","Clipboard write unavailable: "+e.getClass().getSimpleName());return false;}
    }
}
