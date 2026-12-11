package com.boski.dropshelf.share;
import java.net.*;import java.io.*;import javax.net.ssl.*;
public final class TransferRoutePolicyTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){TransferRoutePolicy p=new TransferRoutePolicy();String lan="Local Wi-Fi",bt="Bluetooth";
 check(p.capacity(lan)==4194304&&p.capacity(bt)==65536);p.failed(lan,new SocketTimeoutException());check(p.capacity(lan)==524288);check(p.capacity(bt)==65536);
 for(int i=0;i<4;i++)p.succeeded(bt,65536,10);check(p.capacity(lan)==524288);
 for(int i=0;i<3;i++)p.succeeded(lan,524288,100);check(p.capacity(lan)==1048576);
 p.failed(lan,new SSLHandshakeException("pin"));p.failed(lan,new IOException("HTTP 401"));check(p.capacity(lan)==1048576);
 check(!TransferRoutePolicy.networkFailure(new SSLException("TLS")));check(!TransferRoutePolicy.networkFailure(new InterruptedIOException()));check(TransferRoutePolicy.networkFailure(new EOFException()));check(p.capacity("Direct Wi-Fi")==4194304);
 System.out.println("RC8 transfer route policy passed");}
}
