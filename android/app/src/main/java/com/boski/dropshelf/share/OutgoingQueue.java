package com.boski.dropshelf.share;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/** One durable FIFO batch, kept in app-private storage. No credentials are stored. */
final class OutgoingQueue {
    static final ReentrantLock LOCK = new ReentrantLock();
    static final int MAX_ITEMS=100;
    static final class Item {
        final String id,name,sha; final long size;
        Item(String id,String name,String sha,long size)throws IOException {
            if(!id.matches("[a-f0-9]{32}")||name.isEmpty()||name.length()>1024||!sha.matches("[a-f0-9]{64}")||size<0||size>TransferIO.MAX_FILE)throw new IOException("Invalid queued file");
            this.id=id;this.name=name;this.sha=sha;this.size=size;
        }
    }
    final File dir; final String batch,target; final List<Item> items; int next; boolean cancelling;
    OutgoingQueue(File dir,String batch,String target,List<Item> items,int next,boolean cancelling)throws IOException {
        if(!batch.matches("[a-f0-9]{32}")||!target.matches("[a-f0-9]{64}")||items.isEmpty()||items.size()>MAX_ITEMS||next<0||next>items.size())throw new IOException("Invalid transfer queue");
        HashSet<String> ids=new HashSet<>();for(Item i:items)if(!ids.add(i.id))throw new IOException("Duplicate queue ID");
        this.dir=dir;this.batch=batch;this.target=target;this.items=Collections.unmodifiableList(new ArrayList<>(items));this.next=next;this.cancelling=cancelling;
    }
    static boolean exists(File dir){return new File(dir,"queue.bin").isFile();}
    File file(Item i){return new File(dir,i.id+".part");}
    void save()throws IOException {
        File tmp=new File(dir,"queue.tmp"), dest=new File(dir,"queue.bin");
        try(FileOutputStream fos=new FileOutputStream(tmp);DataOutputStream out=new DataOutputStream(new BufferedOutputStream(fos))){out.writeInt(1);out.writeUTF(batch);out.writeUTF(target);out.writeInt(next);out.writeBoolean(cancelling);out.writeInt(items.size());for(Item i:items){out.writeUTF(i.id);out.writeUTF(i.name);out.writeUTF(i.sha);out.writeLong(i.size);}out.flush();fos.getFD().sync();}
        Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    static OutgoingQueue load(File dir)throws IOException {
        File source=new File(dir,"queue.bin");if(source.length()>512*1024)throw new IOException("Queue metadata too large");
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(source)))){
            if(in.readInt()!=1)throw new IOException("Unknown queue format");String batch=in.readUTF(),target=in.readUTF();int next=in.readInt();boolean cancel=in.readBoolean();int count=in.readInt();if(count<1||count>MAX_ITEMS)throw new IOException("Invalid queue length");List<Item> list=new ArrayList<>();for(int n=0;n<count;n++)list.add(new Item(in.readUTF(),in.readUTF(),in.readUTF(),in.readLong()));if(in.read()!=-1)throw new IOException("Invalid queue trailing data");return new OutgoingQueue(dir,batch,target,list,next,cancel);
        }
    }
    void advance()throws IOException {int previous=next;next++;try{save();}catch(IOException e){next=previous;throw e;}Files.deleteIfExists(file(items.get(previous)).toPath());}
    void discard()throws IOException {discardLocal(dir);}
    static void discardLocal(File dir)throws IOException {Files.deleteIfExists(new File(dir,"queue.bin").toPath());cleanStaging(dir);}
    static void cleanStaging(File dir)throws IOException {File[] files=dir.listFiles();if(files==null)return;for(File f:files)if(f.getName().matches("[a-f0-9]{32}\\.part|queue\\.tmp"))Files.deleteIfExists(f.toPath());}
}
