package com.boski.dropshelf.share;
import java.io.*;import java.net.*;import javax.net.ssl.*;
public class RC9RouteRecoveryTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  check(TransferRoutePolicy.cacheFresh(2999,0));check(!TransferRoutePolicy.cacheFresh(3000,0));check(!TransferRoutePolicy.cacheFresh(9,10));
  check(TransferRoutePolicy.networkFailure(new SocketTimeoutException()));check(TransferRoutePolicy.networkFailure(new EOFException()));
  SocketException wrapped=new SocketException("wrapped");wrapped.initCause(new SSLHandshakeException("certificate"));check(!TransferRoutePolicy.networkFailure(wrapped));
  EOFException wrappedCert=new EOFException();wrappedCert.initCause(new java.security.cert.CertificateException());check(!TransferRoutePolicy.networkFailure(wrappedCert));
  check(!TransferRoutePolicy.networkFailure(new IOException("HTTP 403")));
  TransferRoutePolicy p=new TransferRoutePolicy();p.failed("Local Wi-Fi",wrapped);check(p.capacity("Local Wi-Fi")==4194304);p.failed("Local Wi-Fi",new SocketTimeoutException());check(p.capacity("Local Wi-Fi")==524288);check(p.capacity("Bluetooth")==65536);
  System.out.println("RC9 route expiry, TLS classification, adaptive chunks passed");
 }
}
