package com.boski.dropshelf.share;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
public final class ReceiveStoragePublishTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("ds-receive");
        try {
            Path parts=root.resolve("Partial"), received=root.resolve("Received/id");
            TransferIO.prepareReceiveDirectory(parts.toFile());TransferIO.prepareReceiveDirectory(received.toFile());
            Path partial=parts.resolve("id.part"),dest=received.resolve("file");
            byte[] bytes={1,2,3,4,5};
            try(RandomAccessFile f=TransferIO.openReceivePartial(partial.toFile())){f.write(bytes);f.getFD().sync();}
            Files.write(dest,new byte[]{9});
            try{TransferIO.publishVerified(partial.toFile(),dest.toFile());throw new AssertionError();}catch(FileAlreadyExistsException expected){}
            check(Arrays.equals(Files.readAllBytes(dest),new byte[]{9}));check(Arrays.equals(Files.readAllBytes(partial),bytes));
            Files.delete(dest);
            try{TransferIO.publishVerified(partial.toFile(),root.resolve("missing/file").toFile());throw new AssertionError();}catch(TransferIO.ReceiveStorageException expected){check(ReceiveRetryPolicy.detail(expected).startsWith("Publish verified file:"));}
            check(Arrays.equals(Files.readAllBytes(partial),bytes));
            TransferIO.publishVerified(partial.toFile(),dest.toFile());
            check(!Files.exists(partial));check(Arrays.equals(Files.readAllBytes(dest),bytes));
            // Empty files and two concurrent publishers targeting the same name.
            Path a=parts.resolve("a"),b=parts.resolve("b"),target=received.resolve("race");
            Files.write(a,new byte[0]);Files.write(b,new byte[]{6});
            AtomicInteger ok=new AtomicInteger(),collisions=new AtomicInteger();ExecutorService pool=Executors.newFixedThreadPool(2);
            try {
                Callable<Void> pa=()->{publish(a,target,ok,collisions);return null;};
                Callable<Void> pb=()->{publish(b,target,ok,collisions);return null;};
                Future<Void> fa=pool.submit(pa),fb=pool.submit(pb);fa.get();fb.get();
                check(ok.get()==1&&collisions.get()==1&&Files.exists(a)!=Files.exists(b));
                check(Files.exists(a)?Arrays.equals(Files.readAllBytes(target),new byte[]{6}):Files.size(target)==0);
            }finally{pool.shutdownNow();}
            try{TransferIO.openReceivePartial(received.toFile());throw new AssertionError();}catch(TransferIO.ReceiveStorageException expected){check(ReceiveRetryPolicy.detail(expected).startsWith("Open receive partial:"));}
            System.out.println("Receive publication, collision, retry preservation and concurrent-publisher tests passed");
        }finally{try(java.util.stream.Stream<Path> paths=Files.walk(root)){for(Path p:(Iterable<Path>)paths.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(p);}}
    }
    static void publish(Path src,Path dest,AtomicInteger ok,AtomicInteger collisions)throws IOException {
        try{TransferIO.publishVerified(src.toFile(),dest.toFile());ok.incrementAndGet();}catch(FileAlreadyExistsException e){collisions.incrementAndGet();}
    }
}
