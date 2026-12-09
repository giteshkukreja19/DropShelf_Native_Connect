package com.boski.dropshelf.share;
import java.io.*;
import java.util.*;
import java.util.zip.*;
/** Safe archive path construction; folder sharing is an explicit ZIP, never remote extraction. */
final class FolderArchive {
    static final int MAX_ENTRIES=10000, MAX_DEPTH=32;
    static String segment(String name)throws IOException {
        if(name==null||name.isEmpty()||name.equals(".")||name.equals("..")||name.length()>255||name.indexOf('/')>=0||name.indexOf('\\')>=0||name.indexOf(':')>=0)throw new IOException("Unsupported folder entry name");
        for(int i=0;i<name.length();i++)if(Character.isISOControl(name.charAt(i)))throw new IOException("Invalid folder entry name");return name;
    }
    static final class Writer implements Closeable {
        private final ZipOutputStream zip;private final Set<String> names=new HashSet<>();private final byte[] buffer=new byte[256*1024];private long total;
        Writer(OutputStream out){zip=new ZipOutputStream(out);zip.setLevel(Deflater.BEST_SPEED);}
        void entry(String path,boolean directory,InputStream in,TransferIO.Check check)throws IOException {
            String[] pieces=path.split("/",-1);if(pieces.length>MAX_DEPTH+1)throw new IOException("Folder nesting limit");for(String s:pieces)segment(s);
            if(names.size()>=MAX_ENTRIES||!names.add(java.text.Normalizer.normalize(path,java.text.Normalizer.Form.NFC).toLowerCase(Locale.ROOT)))throw new IOException("Duplicate or excessive folder entries");
            check.run();zip.putNextEntry(new ZipEntry(path+(directory?"/":"")));if(!directory){if(in==null)throw new IOException("Unreadable folder file");int n;while((n=in.read(buffer))!=-1){check.run();if(n==0)continue;if(n>TransferIO.MAX_FILE-total)throw new IOException("Folder exceeds 100 GiB");zip.write(buffer,0,n);total+=n;}}zip.closeEntry();
        }
        public void close()throws IOException{zip.close();}
    }
}
