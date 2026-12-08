package com.boski.dropshelf.share;
import java.io.File;
import java.util.*;
/** One metadata snapshot per file, independent of Android UI and network. */
final class HistoryIndex {
    static final class Entry {
        final File file; final long size,modified;
        Entry(File file,long size,long modified){this.file=file;this.size=size;this.modified=modified;}
        @Override public boolean equals(Object o){if(!(o instanceof Entry))return false;Entry e=(Entry)o;return file.equals(e.file)&&size==e.size&&modified==e.modified;}
        @Override public int hashCode(){return Objects.hash(file,size,modified);}
    }
    static List<Entry> scan(File inbox,Set<String> hidden){
        List<Entry> result=new ArrayList<>();File[] dirs=inbox.listFiles();
        if(dirs!=null)for(File dir:dirs){if(Thread.currentThread().isInterrupted())break;if(hidden.contains(dir.getName()))continue;File[] files=dir.listFiles();if(files!=null)for(File f:files)if(f.isFile())result.add(new Entry(f,f.length(),f.lastModified()));}
        result.sort(Comparator.<Entry>comparingLong(e->e.modified).reversed().thenComparing(e->e.file.getAbsolutePath()));return result;
    }
}
