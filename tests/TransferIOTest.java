package com.boski.dropshelf.share;
import java.io.*;import java.nio.file.*;import java.security.*;import java.util.*;
public class TransferIOTest {
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  byte[] input=new byte[4*1024*1024+19];new Random(23).nextBytes(input);
  ByteArrayOutputStream out=new ByteArrayOutputStream();MessageDigest md=MessageDigest.getInstance("SHA-256");
  check(TransferIO.copyHash(new ByteArrayInputStream(input),out,md,()->{})==input.length);
  check(Arrays.equals(input,out.toByteArray()));check(Arrays.equals(md.digest(),MessageDigest.getInstance("SHA-256").digest(input)));
  int[] calls={0};out.reset();try{TransferIO.copyHash(new ByteArrayInputStream(input),out,md,()->{if(++calls[0]==5)throw new InterruptedIOException("cancel");});throw new AssertionError();}catch(InterruptedIOException expected){check(out.size()>0&&out.size()<input.length);}
  check(TransferIO.chunkLength(input.length-19,input.length,4*1024*1024)==19);try{TransferIO.chunkLength(-1,10,4);throw new AssertionError();}catch(IOException expected){}
  check(TransferIO.percent(50,100)==50);check(TransferIO.percent(0,0)==100);check(TransferIO.percent(50L*1024*1024*1024,100L*1024*1024*1024)==50);
  check(TransferIO.eta(10,20,5000).equals(" · ~10s left"));check(TransferIO.eta(10,20,100).isEmpty());
  Path dir=Files.createTempDirectory("transfer23");Path p=dir.resolve("part"),d=dir.resolve("file");try{Files.write(p,input);Files.write(d,new byte[]{1});try{TransferIO.publishVerified(p.toFile(),d.toFile());throw new AssertionError();}catch(FileAlreadyExistsException expected){check(Files.size(d)==1&&Files.size(p)==input.length);}Files.delete(d);TransferIO.publishVerified(p.toFile(),d.toFile());check(!Files.exists(p)&&Arrays.equals(input,Files.readAllBytes(d)));}finally{Files.deleteIfExists(p);Files.deleteIfExists(d);Files.deleteIfExists(dir);}
  System.out.println("Transfer IO tests passed");
 }
}
