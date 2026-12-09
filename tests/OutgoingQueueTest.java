package com.boski.dropshelf.share;
import java.io.*;import java.nio.file.*;import java.util.*;import java.util.zip.*;
public class OutgoingQueueTest {
 static void check(boolean b)throws Exception{if(!b)throw new Exception("assertion failed");}
 static void invalid(TransferIO.Check f)throws Exception{try{f.run();throw new Exception("Expected rejection");}catch(IOException expected){}}
 public static void main(String[] args)throws Exception{
  File dir=Files.createTempDirectory("queue-test").toFile();String a="a".repeat(32),b="b".repeat(32),sha="c".repeat(64),target="d".repeat(64);
  OutgoingQueue.Item first=new OutgoingQueue.Item(a,"first.txt",sha,3),second=new OutgoingQueue.Item(b,"second.bin",sha,2);
  OutgoingQueue q=new OutgoingQueue(dir,a,target,Arrays.asList(first,second),0,false);
  Files.write(q.file(first).toPath(),new byte[]{1,2,3});Files.write(q.file(second).toPath(),new byte[]{4,5});q.save();
  q=OutgoingQueue.load(dir);check(q.next==0&&q.batch.equals(a)&&q.target.equals(target)&&q.items.get(0).id.equals(a));q.advance();
  q=OutgoingQueue.load(dir);check(q.next==1&&!q.file(first).exists()&&q.file(second).exists());q.cancelling=true;q.save();check(OutgoingQueue.load(dir).cancelling);
  invalid(()->new OutgoingQueue(dir,a,target,Arrays.asList(first,first),0,false));invalid(()->new OutgoingQueue.Item("../bad","x",sha,2));
  q.discard();check(!OutgoingQueue.exists(dir)&&!q.file(second).exists());
  ByteArrayOutputStream out=new ByteArrayOutputStream();try(FolderArchive.Writer zip=new FolderArchive.Writer(out)){zip.entry("Folder",true,null,()->{});zip.entry("Folder/Empty",true,null,()->{});zip.entry("Folder/file.txt",false,new ByteArrayInputStream(new byte[]{9,8}),()->{});invalid(()->zip.entry("Folder/../bad",false,new ByteArrayInputStream(new byte[0]),()->{}));invalid(()->zip.entry("Folder/FILE.TXT",false,new ByteArrayInputStream(new byte[0]),()->{}));}
  try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))){check(zip.getNextEntry().getName().equals("Folder/"));check(zip.getNextEntry().getName().equals("Folder/Empty/"));check(zip.getNextEntry().getName().equals("Folder/file.txt"));check(Arrays.equals(zip.readAllBytes(),new byte[]{9,8}));check(zip.getNextEntry()==null);}
  check(RouteRanking.score(false,true,100000,100000,false)>RouteRanking.score(false,false,30000,30000,false));check(RouteRanking.score(false,true,100000,100000,true)<RouteRanking.score(false,false,30000,30000,false));
  check(RouteRanking.score(false,false,1000,1000,false)>RouteRanking.score(true,false,100000,100000,false));dir.delete();System.out.println("Queue, folder archive and route policy tests passed");
 }
}
