package com.boski.dropshelf.share;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Bounded metadata only. Never stores file content, paths or credentials. */
final class SentHistory {
    private static final String PREF="sentFiles109";
    private static final int LIMIT=250;
    static final class Entry {
        final String id,name; final long size,time;
        Entry(String id,String name,long size,long time){this.id=id;this.name=name;this.size=size;this.time=time;}
    }
    private static JSONArray read(Context c){try{return new JSONArray(MainActivity.prefs(c).getString(PREF,"[]"));}catch(Exception e){return new JSONArray();}}
    static synchronized void record(Context c,String id,String name,long size)throws Exception {
        if(!id.matches("[a-f0-9]{32}")||size<0)return;
        JSONArray old=read(c), next=new JSONArray();
        next.put(new JSONObject().put("id",id).put("name",name).put("size",size).put("time",System.currentTimeMillis()));
        for(int i=0;i<old.length()&&next.length()<LIMIT;i++){JSONObject row=old.optJSONObject(i);if(row!=null&&!id.equals(row.optString("id")))next.put(row);}
        MainActivity.prefs(c).edit().putString(PREF,next.toString()).apply();
    }
    static synchronized List<Entry> search(Context c,String q){
        ArrayList<Entry> result=new ArrayList<>();JSONArray rows=read(c);
        for(int i=0;i<Math.min(rows.length(),LIMIT);i++){JSONObject row=rows.optJSONObject(i);if(row==null)continue;String name=row.optString("name");long size=row.optLong("size",-1), time=row.optLong("time",0);if(!name.isEmpty()&&size>=0&&time>0&&name.toLowerCase(Locale.ROOT).contains(q))result.add(new Entry(row.optString("id"),name,size,time));}
        return result;
    }
    static synchronized void remove(Context c,String id){if(id==null||id.isEmpty())return;JSONArray old=read(c),next=new JSONArray();for(int i=0;i<old.length();i++){JSONObject row=old.optJSONObject(i);if(row!=null&&!id.equals(row.optString("id")))next.put(row);}MainActivity.prefs(c).edit().putString(PREF,next.toString()).apply();}
    static synchronized void clear(Context c){MainActivity.prefs(c).edit().remove(PREF).apply();}
}
