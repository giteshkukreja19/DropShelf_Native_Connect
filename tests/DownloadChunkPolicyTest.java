package com.boski.dropshelf.share;
import java.io.*;
import java.net.*;
import javax.net.ssl.SSLHandshakeException;
public class DownloadChunkPolicyTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    static void good(DownloadChunkPolicy p,int n){for(int i=0;i<n;i++)p.succeeded(p.size(),100);}
    public static void main(String[] args){
        DownloadChunkPolicy p=new DownloadChunkPolicy();check(p.size()==DownloadChunkPolicy.MAX);
        p.failed();check(p.size()==DownloadChunkPolicy.MIN);good(p,2);check(p.size()==DownloadChunkPolicy.MIN);
        p.succeeded(1,100);good(p,2);check(p.size()==DownloadChunkPolicy.MIN);p.succeeded(p.size(),2001);good(p,3);check(p.size()==2*DownloadChunkPolicy.MIN);
        good(p,3);check(p.size()==4*DownloadChunkPolicy.MIN);good(p,3);check(p.size()==DownloadChunkPolicy.MAX);good(p,100);check(p.size()==DownloadChunkPolicy.MAX);
        p.failed();good(p,5);check(p.size()==DownloadChunkPolicy.MIN);good(p,1);check(p.size()==2*DownloadChunkPolicy.MIN);p.failed();good(p,11);check(p.size()==DownloadChunkPolicy.MIN);good(p,1);check(p.size()==2*DownloadChunkPolicy.MIN);
        check(DownloadChunkPolicy.retryable(new SocketTimeoutException()));check(DownloadChunkPolicy.retryable(new SocketException()));check(DownloadChunkPolicy.retryable(new EOFException()));
        check(!DownloadChunkPolicy.retryable(new SSLHandshakeException("pin")));check(!DownloadChunkPolicy.retryable(new IOException("HTTP 401")));check(!DownloadChunkPolicy.retryable(new InterruptedIOException()));
        long m=16L*1024*1024;check(TransferIO.checkpointBeforeFinal(m-1,m,2*m));check(!TransferIO.checkpointBeforeFinal(m-1,m,m));check(!TransferIO.checkpointBeforeFinal(0,1,2*m));check(!TransferIO.checkpointBeforeFinal(0,0,0));
        System.out.println("Download chunk recovery and checkpoint policy passed");
    }
}
