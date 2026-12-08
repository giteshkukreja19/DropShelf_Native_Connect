package com.boski.dropshelf.share;

import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

final class ReleaseCheck {
    static final String RELEASES_PAGE="https://github.com/giteshkukreja19/DropShelf_Native_Connect/releases";
    static final String API="https://api.github.com/repos/giteshkukreja19/DropShelf_Native_Connect/releases?per_page=30";
    static int[] version(String s) {
        if(!s.matches("(0|[1-9][0-9]{0,7})\\.(0|[1-9][0-9]{0,7})\\.(0|[1-9][0-9]{0,7})"))return null;
        String[] a=s.split("\\.");return new int[]{Integer.parseInt(a[0]),Integer.parseInt(a[1]),Integer.parseInt(a[2])};
    }
    static boolean newer(int[] a,int[] b) {for(int i=0;i<3;i++){if(a[i]!=b[i])return a[i]>b[i];}return false;}
    static String newest(JSONArray releases,String current)throws Exception {
        int[] best=version(current);if(best==null)throw new IOException("Unknown app version");String result=null;
        for(int i=0;i<releases.length();i++){
            JSONObject r=releases.getJSONObject(i);if(r.getBoolean("draft"))continue;
            String tag=r.getString("tag_name");if(!tag.startsWith("v"))continue;String v=tag.substring(1);
            int[] candidate=version(v);if(candidate==null||!newer(candidate,best))continue;
            JSONArray assets=r.getJSONArray("assets");for(int j=0;j<assets.length();j++){
                JSONObject a=assets.getJSONObject(j);String name=a.getString("name");
                if(a.getLong("size")>0&&(name.equals("DropShelf-Connect-Android-"+v+"-debug.apk")||name.equals("DropShelf-Connect-Android-"+v+".apk"))){best=candidate;result=v;break;}
            }
        }return result;
    }
    static String check(String current)throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(API).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(15000);c.setRequestProperty("Accept","application/vnd.github+json");
        try {
            if(c.getResponseCode()!=200)throw new IOException("GitHub unavailable");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int n;long deadline=System.nanoTime()+20_000_000_000L;
                while((n=in.read(buffer))!=-1){if(out.size()+n>4*1024*1024||System.nanoTime()>deadline)throw new IOException("Response limit");out.write(buffer,0,n);}
                return newest(new JSONArray(new String(out.toByteArray(),StandardCharsets.UTF_8)),current);
            }
        }finally{c.disconnect();}
    }
}
