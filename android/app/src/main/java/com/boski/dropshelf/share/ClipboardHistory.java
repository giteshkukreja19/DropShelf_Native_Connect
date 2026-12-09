package com.boski.dropshelf.share;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
/** Bounded, opt-in, activity-memory-only history. No background clipboard reads. */
final class ClipboardHistory {
    static final int LIMIT=20, MAX_BYTES=16*1024;
    private String scope="";
    private final ArrayList<String> values=new ArrayList<>();
    void select(String identity){if(!scope.equals(identity)){values.clear();scope=identity;}}
    void clear(){values.clear();}
    List<String> entries(String identity){select(identity);return new ArrayList<>(values);}
    boolean save(String identity,String text){select(identity);if(identity.isEmpty()||!eligible(text))return false;values.remove(text);values.add(0,text);if(values.size()>LIMIT)values.remove(values.size()-1);return true;}
    static boolean eligible(String text){return text!=null&&!text.trim().isEmpty()&&text.getBytes(StandardCharsets.UTF_8).length<=MAX_BYTES&&!ClientSafety.sensitiveClipboard(text);}
    static URI link(String text){if(text==null)return null;String s=text.trim();if(s.getBytes(StandardCharsets.UTF_8).length>4096||ClientSafety.sensitiveClipboard(s)||s.indexOf('\\')>=0)return null;for(int i=0;i<s.length();i++)if(Character.isWhitespace(s.charAt(i))||Character.isISOControl(s.charAt(i)))return null;try{URI uri=new URI(s);return "https".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&!uri.getHost().isEmpty()&&uri.getRawUserInfo()==null?uri:null;}catch(Exception e){return null;}}
}
