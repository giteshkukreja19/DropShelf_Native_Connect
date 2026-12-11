package com.boski.dropshelf.share;
import java.io.*;
import java.nio.file.FileSystemException;
public class ReceiveRetryPolicyTest {
 static void check(boolean v){if(!v)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  ReceiveRetryPolicy p=new ReceiveRetryPolicy();String a="a".repeat(32),b="b".repeat(32);
  p.failed("peerA",a,100);check(!p.eligible("peerA",a,101,false));check(p.eligible("peerA",b,101,false));check(p.eligible("peerB",a,101,false));check(p.eligible("peerA",a,101,true));check(p.eligible("peerA",a,30100,false));
  p.succeeded("peerA",a);check(p.eligible("peerA",a,102,false));
  check(ReceiveRetryPolicy.sessionFailure(new IOException("HTTP 401")));check(!ReceiveRetryPolicy.sessionFailure(new IOException("HTTP 409")));check(ReceiveRetryPolicy.sessionFailure(new javax.net.ssl.SSLHandshakeException("private")));check(ReceiveRetryPolicy.sessionFailure(new InterruptedIOException()));
  check(ReceiveRetryPolicy.detail(new FileSystemException("secret file",null,"Permission denied")).equals("FileSystemException: Permission denied"));check(!ReceiveRetryPolicy.detail(new IOException("secret")).contains("secret"));
  DirectTransport t=new DirectTransport("127.0.0.1",1234,null,"test","");t.abort();check(!t.matches("127.0.0.1",1234,null,"test","","direct"));try{t.request(null,"GET","/v1/ping",null,null,100,100);throw new AssertionError();}catch(InterruptedIOException expected){}
  System.out.println("Receive queue isolation, safe diagnostics and aborted transport policy passed");
 }
}
