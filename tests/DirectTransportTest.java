package com.boski.dropshelf.share;
import java.net.*;import java.io.*;import java.security.*;import java.security.cert.*;import javax.net.ssl.*;
public class DirectTransportTest {
 public static void main(String[] a)throws Exception {
  KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null);try(InputStream in=new FileInputStream(a[0])){store.setCertificateEntry("mac",CertificateFactory.getInstance("X.509").generateCertificate(in));}
  TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(store);SSLContext ctx=SSLContext.getInstance("TLS");ctx.init(null,tm.getTrustManagers(),null);
  try(DirectTransport transport=new DirectTransport("127.0.0.1",Integer.parseInt(a[1]),InetAddress.getByName("127.0.0.1"),"test",a[2])){
   for(int i=0;i<3;i++)if(transport.request(ctx.getSocketFactory(),"GET","/v1/ping?heartbeat=1",null,null,5000,65536).status!=200)throw new AssertionError("ping");
   byte[] payload=new byte[4*1024*1024];var put=transport.request(ctx.getSocketFactory(),"PUT","/v1/probe",payload,"application/octet-stream",5000,65536);if(put.status!=200)throw new AssertionError("upload");
   var get=transport.request(ctx.getSocketFactory(),"GET","/v1/probe?length=4194304",null,null,5000,4194304);if(get.status!=200||get.body.length!=4194304)throw new AssertionError("download");
  }
  System.out.println("Direct TLS client requests passed");
 }
}
