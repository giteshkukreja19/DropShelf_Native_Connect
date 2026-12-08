package com.boski.dropshelf.share;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class HistoryIndexTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("ds-history-test");
        try {
            for(int i=0;i<1000;i++) {Path folder=Files.createDirectory(root.resolve(String.format("%04d",i)));Path file=Files.write(folder.resolve("file"+(i%25)+".txt"),new byte[]{1,2});Files.setLastModifiedTime(file,java.nio.file.attribute.FileTime.fromMillis(1700000000000L+i*1000L));}
            Set<String> hidden=Collections.singleton("0999");long start=System.nanoTime();List<HistoryIndex.Entry> a=HistoryIndex.scan(root.toFile(),hidden);long elapsed=System.nanoTime()-start;
            check(a.size()==999);check(a.get(0).file.getParentFile().getName().equals("0998"));check(a.get(0).size==2);check(a.equals(HistoryIndex.scan(root.toFile(),hidden)));
            Files.write(a.get(0).file.toPath(),new byte[]{1,2,3});check(!a.equals(HistoryIndex.scan(root.toFile(),hidden)));check(Files.exists(root.resolve("0999/file24.txt")));
            check(HistoryIndex.scan(root.toFile(),Collections.emptySet()).size()==1000);
            java.util.concurrent.atomic.AtomicInteger checks=new java.util.concurrent.atomic.AtomicInteger();
            check(HistoryIndex.scan(root.toFile(),Collections.emptySet(),()->checks.incrementAndGet()>10).isEmpty());
            check(checks.get()==11);
            check(HistoryIndex.scan(root.toFile(),Collections.emptySet(),()->true).isEmpty());
            check(HistoryIndex.scan(root.toFile(),Collections.emptySet(),()->false).size()==1000);
            Files.createSymbolicLink(root.resolve("linked-folder"),root.resolve("0000"));
            Files.createSymbolicLink(root.resolve("0001/link.txt"),root.resolve("0000/file0.txt"));
            check(HistoryIndex.scan(root.toFile(),Collections.emptySet()).size()==1000);
            System.out.printf(Locale.ROOT,"History scan: 999 visible / 1000 total; %.1f ms on this host; ordering, hidden entries, duplicate names and metadata invalidation passed%n",elapsed/1e6);
        } finally {try(java.util.stream.Stream<Path> paths=Files.walk(root)){paths.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(IOException e){throw new UncheckedIOException(e);}});}}
    }
}
