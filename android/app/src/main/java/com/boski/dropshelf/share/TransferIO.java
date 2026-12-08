package com.boski.dropshelf.share;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;

/** Transfer helpers shared by foreground and background clients; no protocol changes. */
final class TransferIO {
    static final long MAX_FILE=100L*1024*1024*1024;
    interface Check { void run() throws IOException; }
    static long copyHash(InputStream in,OutputStream out,MessageDigest digest,Check check)throws IOException {
        byte[] buffer=new byte[256*1024]; long total=0;
        while(true){check.run();int count=in.read(buffer);if(count<0)break;if(count==0){int value=in.read();if(value<0)break;buffer[0]=(byte)value;count=1;}
            check.run();if(count>MAX_FILE-total)throw new IOException("File exceeds 100 GiB limit");out.write(buffer,0,count);digest.update(buffer,0,count);total+=count;}
        check.run();return total;
    }
    static int chunkLength(long offset,long size,int capacity)throws IOException {
        if(offset<0||size<0||offset>=size||capacity<=0)throw new IOException("Invalid transfer offset");
        return (int)Math.min((long)capacity,size-offset);
    }
    static int percent(long done,long size){if(size<=0)return 100;return (int)Math.floor(100.0*Math.min(Math.max(0L,done),size)/size);}
    static String eta(long moved,long remaining,long elapsedMillis){
        if(moved<=0||remaining<=0||elapsedMillis<2000)return "";
        double seconds=(double)remaining/moved*elapsedMillis/1000.0;
        if(!Double.isFinite(seconds)||seconds>86400)return "";
        long s=Math.max(1L,(long)Math.ceil(seconds));return s<60?" · ~"+s+"s left":s<3600?" · ~"+((s+59)/60)+"m left":" · ~"+((s+3599)/3600)+"h left";
    }
    /** Both paths live in the app-private files directory. A hard link publishes atomically without replacement. */
    static void publishVerified(File partial,File dest)throws IOException {
        Files.createLink(dest.toPath(),partial.toPath());
        // The verified destination is already durable enough to retry acknowledgement. A leftover partial is safe.
        try{Files.deleteIfExists(partial.toPath());}catch(IOException ignored){}
    }
}
