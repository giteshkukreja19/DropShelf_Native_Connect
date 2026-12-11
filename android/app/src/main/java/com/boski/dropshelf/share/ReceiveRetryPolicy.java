package com.boski.dropshelf.share;

import java.io.*;
import java.nio.file.FileSystemException;
import java.util.*;

/** Shared, bounded per-offer retry policy. No filenames, tokens or message contents are logged. */
final class ReceiveRetryPolicy {
    static final ReceiveRetryPolicy SHARED=new ReceiveRetryPolicy();
    private final LinkedHashMap<String,Long> deadlines=new LinkedHashMap<>(16,0.75f,true);
    private String key(String peer,String id){return peer+":"+(id!=null&&id.matches("[a-f0-9]{32}")?id:"invalid");}
    synchronized boolean eligible(String peer,String id,long now,boolean manual){
        Long deadline=deadlines.get(key(peer,id));return manual||deadline==null||now>=deadline;
    }
    synchronized void failed(String peer,String id,long now){
        deadlines.put(key(peer,id),now+30000L);
        while(deadlines.size()>512)deadlines.remove(deadlines.keySet().iterator().next());
    }
    synchronized void succeeded(String peer,String id){deadlines.remove(key(peer,id));}
    static boolean sessionFailure(Exception e){
        String m=e.getMessage();return "HTTP 401".equals(m)||"HTTP 403".equals(m)||"Pairing changed".equals(m)||"Pairing ended".equals(m)||e instanceof javax.net.ssl.SSLHandshakeException||e instanceof InterruptedException||e instanceof InterruptedIOException&&!(e instanceof java.net.SocketTimeoutException);
    }
    static String detail(Exception e){
        if(e instanceof TransferIO.ReceiveStorageException){TransferIO.ReceiveStorageException storage=(TransferIO.ReceiveStorageException)e;Throwable cause=storage.getCause();return storage.stage+": "+(cause instanceof Exception?detail((Exception)cause):"IOException");}
        String m=e.getMessage();
        if(m!=null&&m.matches("HTTP [0-9]{3}"))return m;
        if(e instanceof FileSystemException){String reason=((FileSystemException)e).getReason();
            if(reason!=null)for(String allowed:new String[]{"Operation not permitted","Permission denied","No space left on device","Invalid cross-device link","File exists","Read-only file system","Operation not supported","No such file or directory"})if(reason.equalsIgnoreCase(allowed))return e.getClass().getSimpleName()+": "+allowed;}
        if(m!=null)for(String allowed:new String[]{"Invalid manifest","Invalid chunk","Digest mismatch","File hash mismatch","Existing received file differs; it has been kept","Invalid response","Invalid response length","Invalid HTTP header","Invalid header","Invalid length","Unsupported framing","Peer closed connection","No local Wi-Fi route","Direct Wi-Fi unavailable","Direct interface lost","No direct on-link route","VPN active"})if(m.equals(allowed))return e.getClass().getSimpleName()+": "+allowed;
        return e.getClass().getSimpleName();
    }
}
