package com.boski.dropshelf.share;
import java.io.*;import java.net.*;import java.util.*;
public class BluetoothStreamBridgeTest {
 public static void main(String[] args)throws Exception{
  try(ServerSocket server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());Socket wire=new Socket(server.getInetAddress(),server.getLocalPort());Socket remote=server.accept();BluetoothStreamBridge bridge=new BluetoothStreamBridge(wire.getInputStream(),wire.getOutputStream(),wire);Socket local=bridge.open(3000)){
   local.setSoTimeout(3000);remote.setSoTimeout(3000);byte[] a=new byte[131072],b=new byte[131072];new Random(1).nextBytes(a);new Random(2).nextBytes(b);
   local.getOutputStream().write(a);if(!Arrays.equals(a,new DataInputStream(remote.getInputStream()).readNBytes(a.length)))throw new AssertionError("outbound");
   remote.getOutputStream().write(b);if(!Arrays.equals(b,new DataInputStream(local.getInputStream()).readNBytes(b.length)))throw new AssertionError("inbound");
   try{bridge.open(1000);throw new AssertionError("reopen");}catch(IOException expected){}
   bridge.close();if(!local.isClosed()||!wire.isClosed())throw new AssertionError("close");
  }System.out.println("Bridge duplex integrity, single-use and closure passed");
 }
}
