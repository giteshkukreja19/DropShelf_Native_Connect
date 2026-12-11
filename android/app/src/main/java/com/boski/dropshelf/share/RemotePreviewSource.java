package com.boski.dropshelf.share;
import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.util.Size;
import android.util.Base64;
import java.io.*;
import java.util.*;
/** Bounded SAF tree metadata and small optional thumbnails; never accesses storage outside the grant. */
final class RemotePreviewSource {
    static Map<Uri,String> tree(ContentResolver resolver,Uri tree)throws IOException{
        Map<Uri,String> result=new LinkedHashMap<>();walk(resolver,tree,DocumentsContract.getTreeDocumentId(tree),"",0,new HashSet<>(),new int[]{0},result);if(result.isEmpty())throw new IOException("No eligible files in selected folder");return result;
    }
    private static void walk(ContentResolver resolver,Uri tree,String id,String folder,int depth,Set<String> visited,int[] count,Map<Uri,String> result)throws IOException{
        if(depth>4||!visited.add(id))return;
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        String[] cols={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor cursor=resolver.query(children,cols,null,null,null)){
            if(cursor==null)throw new IOException("Cannot read selected folder");
            while(cursor.moveToNext()){
                if(++count[0]>200||result.size()>=50)throw new IOException("Choose a smaller folder (50 files maximum)");
                String child=cursor.getString(0),name=cursor.getString(1),mime=cursor.getString(2);if(child==null||name==null)continue;
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){
                    if(depth>=4||!safe(name))continue;String path=folder.isEmpty()?name:folder+"/"+name;walk(resolver,tree,child,path,depth+1,visited,count,result);
                }else result.put(DocumentsContract.buildDocumentUriUsingTree(tree,child),folder);
            }
        }
    }
    private static boolean safe(String n){return !n.isEmpty()&&n.equals(n.trim())&&!n.equals(".")&&!n.equals("..")&&!n.contains("/")&&!n.contains("\\")&&n.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=120&&n.chars().noneMatch(x->x<32||x==127);}
    static String thumbnail(ContentResolver resolver,Uri uri){
        if(Build.VERSION.SDK_INT<29)return null;Bitmap bitmap=null;
        try{bitmap=resolver.loadThumbnail(uri,new Size(96,96),null);if(bitmap==null||bitmap.getWidth()>128||bitmap.getHeight()>128)return null;ByteArrayOutputStream out=new ByteArrayOutputStream();if(!bitmap.compress(Bitmap.CompressFormat.JPEG,55,out)||out.size()>8192)return null;return Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP);}catch(Exception ignored){return null;}finally{if(bitmap!=null)bitmap.recycle();}
    }
}
