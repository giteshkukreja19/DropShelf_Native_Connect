package com.boski.dropshelf.share;
import java.io.*;
import java.nio.charset.StandardCharsets;
public final class DirectHeaderTest {
    static byte[] buf=new byte[8192];
    static String read(String text)throws IOException{return DirectTransport.readHeaderLine(new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1)),buf);}
    static void reject(String text)throws Exception{try{read(text);throw new AssertionError("Accepted malformed header");}catch(IOException expected){}}
    public static void main(String[] args)throws Exception{
        if(!read("Content-Length: 42\r\n").equals("Content-Length: 42")||!read("\r\n").isEmpty()||!read("X: a\tb\r\n").equals("X: a\tb"))throw new AssertionError();
        reject("x\n");reject("x\rX");reject("x\u0000\r\n");reject("x\u007f\r\n");reject("x\u00ff\r\n");reject("x".repeat(8193)+"\r\n");reject("incomplete");
        if(read("x".repeat(8192)+"\r\n").length()!=8192||!read("short\r\n").equals("short"))throw new AssertionError("reused buffer");
        System.out.println("Bounded header parser passed");
    }
}
