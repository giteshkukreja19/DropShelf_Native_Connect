package com.boski.dropshelf.share;
import java.util.Locale;
/** Pure client validation. No network or credential persistence. */
final class ClientSafety {
    static boolean ipv4(String host){
        if(host==null||host.length()>15)return false;
        int groups=0,n=0,digits=0;boolean zero=false;
        for(int i=0;i<=host.length();i++){
            char c=i==host.length()?'.':host.charAt(i);
            if(c=='.'){if(digits==0||n>255||++groups>4)return false;n=0;digits=0;zero=false;continue;}
            if(c<'0'||c>'9'||digits==3||zero)return false;
            if(digits==0&&c=='0')zero=true;n=n*10+c-'0';digits++;
        }
        return groups==4;
    }
    static boolean pairing(String host,int port,String pin,String invite,String service){
        return ipv4(host)&&port>0&&port<=65535&&pin!=null&&pin.matches("[a-f0-9]{64}")&&invite!=null&&invite.matches("(?:[A-Za-z0-9_-]{43}|[A-Z2-7]{12})")&&service!=null&&service.matches("DSConnect-[a-f0-9]{12}");
    }
    static boolean request(String host,int port,String method,String path,String token,String label,String type,boolean hasBody){
        if(!ipv4(host)||port<1||port>65535||method==null||!method.matches("GET|POST|PUT")||path==null||path.length()>4096||!path.startsWith("/v1/")||token==null||!token.matches("[A-Za-z0-9_-]{0,256}")||label==null||!label.matches("[A-Za-z0-9 -]{1,64}"))return false;
        for(int i=0;i<path.length();i++)if(path.charAt(i)<=32||path.charAt(i)>=127)return false;
        return !("GET".equals(method)&&hasBody)&&(!hasBody||"application/json".equals(type)||"application/octet-stream".equals(type));
    }
    static boolean sensitiveClipboard(String text){
        if(text==null)return true;
        String t=text.trim(),lower=t.toLowerCase(Locale.ROOT);
        if(t.matches("[0-9]{4,8}")||t.matches("[A-Z2-7]{4}(-[A-Z2-7]{4}){2,5}")||lower.contains("dropshelf://pair")||lower.contains("#pair="))return true;
        String compact=t.replaceAll("[\\s\\p{Pd}]", "").toUpperCase(Locale.ROOT);
        return compact.matches("[A-Z2-7]{12}|[A-Z2-7]{24}");
    }
    static boolean stalePresence(long now,long last,boolean busy,boolean paused){
        return last<=0||now<last||now-last>(busy?25000L:paused?45000L:15000L);
    }
}
