package com.boski.dropshelf.share;
import java.net.*;import java.io.*;import java.security.*;import java.security.cert.*;import java.nio.charset.StandardCharsets;import javax.net.ssl.*;import java.util.*;
public class TransferWireTest {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 static String text(DirectTransport.Reply r){check(r.status==200,"HTTP "+r.status);return new String(r.body,StandardCharsets.UTF_8);}
 public static void main(String[] a)throws Exception {
  KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null);try(InputStream in=new FileInputStream(a[0])){store.setCertificateEntry("mac",CertificateFactory.getInstance("X.509").generateCertificate(in));}
  TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(store);SSLContext ctx=SSLContext.getInstance("TLS");ctx.init(null,tm.getTrustManagers(),null);
  String uid=a[3],batch=a[4];byte[] buf=new byte[4*1024*1024];new Random(23).nextBytes(buf);byte[] tail=new byte[19];new Random(24).nextBytes(tail);
  MessageDigest digest=MessageDigest.getInstance("SHA-256");digest.update(buf);digest.update(tail);String sha=HexFormat.of().formatHex(digest.digest());
  long size=buf.length+tail.length;String manifest="{\"id\":\""+uid+"\",\"batch\":\""+batch+"\",\"name\":\"wire23.bin\",\"size\":"+size+",\"sha\":\""+sha+"\"}";
  String path="/v1/uploads/"+uid;
  try(DirectTransport t=new DirectTransport("127.0.0.1",Integer.parseInt(a[1]),InetAddress.getByName("127.0.0.1"),"test",a[2])){
   check(text(t.request(ctx.getSocketFactory(),"POST","/v1/uploads",manifest.getBytes(StandardCharsets.UTF_8),"application/json",5000,65536)).contains("0"),"manifest");
   check(text(t.request(ctx.getSocketFactory(),"PUT",path+"?offset=0",buf,buf.length,"application/octet-stream",10000,65536)).contains(Integer.toString(buf.length)),"first offset");
   System.arraycopy(tail,0,buf,0,tail.length);
   check(text(t.request(ctx.getSocketFactory(),"PUT",path+"?offset="+buf.length,buf,tail.length,"application/octet-stream",10000,65536)).contains(Long.toString(size)),"tail offset");
   check(text(t.request(ctx.getSocketFactory(),"POST",path+"/finish","{}".getBytes(StandardCharsets.UTF_8),"application/json",10000,65536)).matches("(?s).*\"done\"\\s*:\\s*true.*"),"hash and completion");
   try{t.request(ctx.getSocketFactory(),"PUT",path,buf,buf.length+1,"application/octet-stream",5000,65536);throw new AssertionError("length check");}catch(IOException expected){}
   check(text(t.request(ctx.getSocketFactory(),"GET",path,null,null,5000,65536)).matches("(?s).*\"done\"\\s*:\\s*true.*"),"persistent completion");
  }
  System.out.println("Verified upload: full chunk, 19-byte tail, SHA-256 and completion status");
 }
}
