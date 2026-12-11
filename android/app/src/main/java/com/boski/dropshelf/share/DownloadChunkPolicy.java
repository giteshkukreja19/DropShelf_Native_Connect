package com.boski.dropshelf.share;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;

/** Per-file, bounded LAN download recovery. No wire or authentication changes. */
final class DownloadChunkPolicy {
    static final int MIN=512*1024, MAX=4*1024*1024;
    private int size=MAX, streak=0, required=3;
    private boolean reducedBefore;
    int size(){return size;}
    static boolean retryable(IOException error){
        // Never retry protocol, TLS validation, permission, or explicit HTTP errors here.
        return error instanceof SocketTimeoutException || error instanceof SocketException || error instanceof EOFException;
    }
    void failed(){
        if(reducedBefore)required=Math.min(24,required*2);
        reducedBefore=true;
        size=MIN;streak=0;
    }
    void succeeded(int bytes,long millis){
        if(size>=MAX)return;
        // A short last chunk or slow response is not evidence of spare capacity.
        if(bytes!=size||millis<0||millis>2000){streak=0;return;}
        if(++streak>=required){size=Math.min(MAX,size*2);streak=0;}
    }
}
