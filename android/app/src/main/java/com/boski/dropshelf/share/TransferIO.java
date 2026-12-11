package com.boski.dropshelf.share;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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
    // Final sync is unconditional after the loop, including zero-length files.
    static boolean checkpointBeforeFinal(long before,long after,long size){
        long interval=16L*1024*1024;
        return after<size && after/interval>before/interval;
    }
    static int percent(long done,long size){if(size<=0)return 100;return (int)Math.floor(100.0*Math.min(Math.max(0L,done),size)/size);}
    static String eta(long moved,long remaining,long elapsedMillis){
        if(moved<=0||remaining<=0||elapsedMillis<2000)return "";
        double seconds=(double)remaining/moved*elapsedMillis/1000.0;
        if(!Double.isFinite(seconds)||seconds>86400)return "";
        long s=Math.max(1L,(long)Math.ceil(seconds));return s<60?" · ~"+s+"s left":s<3600?" · ~"+((s+59)/60)+"m left":" · ~"+((s+3599)/3600)+"h left";
    }
    /** Fixed-stage errors are safe to report without revealing a private path. */
    static final class ReceiveStorageException extends IOException {
        final String stage;
        ReceiveStorageException(String stage, IOException cause){super(stage,cause);this.stage=stage;}
    }
    static void prepareReceiveDirectory(File directory)throws IOException {
        try {
            Path path=directory.toPath();
            Files.createDirectories(path);
            if(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Invalid receive directory");
        }catch(IOException e){throw new ReceiveStorageException("Prepare receive directory",e);}
    }
    static RandomAccessFile openReceivePartial(File partial)throws IOException {
        try {
            Path path=partial.toPath();
            if(Files.exists(path,LinkOption.NOFOLLOW_LINKS)&&!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("Invalid receive partial");
            return new RandomAccessFile(partial,"rw");
        }catch(IOException e){throw new ReceiveStorageException("Open receive partial",e);}
    }
    /** Both paths are private to this app; serialize publishers in the app process.
     * Android may deny hard links even inside private storage. Use a same-filesystem
     * move without replacement. Keep the verified partial on failure for retry.
     * The caller has already synced and hash-verified it; acknowledgement follows success.
     */
    static synchronized void publishVerified(File partial,File dest)throws IOException {
        Path source=partial.toPath(), target=dest.toPath();
        try {
            if(!Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS))throw new IOException("Invalid receive partial");
            if(!Files.isDirectory(target.getParent(),LinkOption.NOFOLLOW_LINKS))throw new IOException("Invalid receive directory");
            if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))throw new FileAlreadyExistsException(target.toString());
            // No REPLACE_EXISTING or ATOMIC_MOVE (the latter can replace a target).
            Files.move(source,target);
        }catch(FileAlreadyExistsException e){throw e;}
        catch(IOException e){throw new ReceiveStorageException("Publish verified file",e);}
    }
}
