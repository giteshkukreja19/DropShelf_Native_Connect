package com.boski.dropshelf.share;
import java.io.*;import java.net.*;import javax.net.ssl.*;
public class RC12TransferTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  TransferRoutePolicy p=new TransferRoutePolicy();String lan="Local Wi-Fi", direct="Direct Wi-Fi",bt="Bluetooth";
  check(p.requestSize(lan,3)==3);check(p.requestSize(bt,Long.MAX_VALUE)==65536);check(p.requestSize(direct,Long.MAX_VALUE)==4194304);
  p.failed(direct,new SocketTimeoutException());check(p.capacity(direct)==524288);check(p.capacity(lan)==4194304);
  p.failed(lan,new EOFException());check(p.capacity(lan)==524288);for(int i=0;i<3;i++)p.succeeded(direct,524288,100);check(p.capacity(direct)==1048576);check(p.capacity(lan)==524288);
  SocketException e=new SocketException("outer");e.initCause(new SSLHandshakeException("pin"));check(TransferRoutePolicy.securityFailure(e));check(!TransferRoutePolicy.networkFailure(e));p.failed(direct,e);check(p.capacity(direct)==1048576);
  Throwable cycle=new IOException();Throwable next=new IOException();cycle.initCause(next);next.initCause(cycle);check(TransferRoutePolicy.securityFailure(cycle));
  check(!TransferRoutePolicy.securityFailure(new SocketTimeoutException()));check(TransferRoutePolicy.networkFailure(new EOFException()));
  try{p.requestSize(bt,0);throw new AssertionError();}catch(IllegalArgumentException expected){}
  System.out.println("RC12 independent Wi-Fi adaptation, bounded final chunks and fail-closed security tests passed");
 }
}
