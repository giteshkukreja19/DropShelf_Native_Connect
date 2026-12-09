package com.boski.dropshelf.share;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;

/** Bounded HTTP/1.1 over a pinned TLS socket explicitly bound to a hotspot address. */
final class DirectTransport implements Closeable {
    private final String host, pin, token;
    private final int port;
    private final InetAddress source;
    private final javax.net.SocketFactory bound; private final String routeKey,label;
    private volatile SSLSocket socket;
    private BufferedInputStream in;
    private BufferedOutputStream out;
    private long lastUsed;
    private final byte[] headerBuffer=new byte[8192];
    static final class Reply { final int status; final byte[] body; Reply(int s,byte[] b){status=s;body=b;} }
    DirectTransport(String host,int port,InetAddress source,String pin,String token){this(host,port,source,pin,token,null,"direct","Direct Wi-Fi");}
    DirectTransport(String host,int port,InetAddress source,String pin,String token,javax.net.SocketFactory bound,String routeKey,String label){this.host=host;this.port=port;this.source=source;this.pin=pin;this.token=token;this.bound=bound;this.routeKey=routeKey;this.label=label;}
    boolean matches(String h,int p,InetAddress s,String f,String t,String key){return host.equals(h)&&port==p&&java.util.Objects.equals(source,s)&&pin.equals(f)&&token.equals(t)&&routeKey.equals(key);}
    private void connect(SSLSocketFactory factory,int timeout) throws IOException {
        if(socket!=null&&!socket.isClosed()&&System.nanoTime()-lastUsed<20_000_000_000L){socket.setSoTimeout(timeout);return;}
        close(); Socket raw=bound==null?new Socket(Proxy.NO_PROXY):bound.createSocket();
        try {
            if(source!=null)raw.bind(new InetSocketAddress(source,0));raw.setTcpNoDelay(true);raw.setSendBufferSize(1024*1024);raw.setReceiveBufferSize(1024*1024);raw.setSoTimeout(timeout);
            raw.connect(new InetSocketAddress(host,port),Math.min(timeout,5000));
            if(source!=null&&!raw.getLocalAddress().equals(source))throw new IOException("Unexpected local interface");
            socket=(SSLSocket)factory.createSocket(raw,host,port,true);socket.setSoTimeout(timeout);
            java.util.ArrayList<String> protocols=new java.util.ArrayList<>();for(String p:socket.getSupportedProtocols())if(p.equals("TLSv1.2")||p.equals("TLSv1.3"))protocols.add(p);
            socket.setEnabledProtocols(protocols.toArray(new String[0]));socket.startHandshake();
            // The supplied factory verifies the exact previously approved certificate pin.
            in=new BufferedInputStream(socket.getInputStream(),65536);out=new BufferedOutputStream(socket.getOutputStream(),65536);
        }catch(IOException|RuntimeException e){try{raw.close();}catch(IOException ignored){}close();throw e;}
    }
    static String readHeaderLine(InputStream input,byte[] buffer) throws IOException {
        int count=0,c;
        while((c=input.read())!=-1){
            if(c=='\r'){if(input.read()!='\n')throw new IOException("Invalid HTTP line");return new String(buffer,0,count,StandardCharsets.US_ASCII);}
            if((c<32&&c!='\t')||c>=127||count>=buffer.length)throw new IOException("Invalid HTTP header");
            buffer[count++]=(byte)c;
        }
        throw new EOFException("Peer closed connection");
    }
    private String line() throws IOException {return readHeaderLine(in,headerBuffer);}
    Reply request(SSLSocketFactory factory,String method,String path,byte[] body,String type,int timeout,int max) throws IOException {
        return request(factory,method,path,body,body==null?0:body.length,type,timeout,max);
    }
    /** Sends just the valid prefix of a reusable buffer. The caller owns it until return. */
    Reply request(SSLSocketFactory factory,String method,String path,byte[] body,int bodyLength,String type,int timeout,int max) throws IOException {
        if(bodyLength<0||(body==null?bodyLength!=0:bodyLength>body.length))throw new IOException("Invalid request body length");
        if(!ClientSafety.request(host,port,method,path,token,label,type,body!=null))throw new IOException("Invalid request");
        try {
            connect(factory,timeout);
            String head=method+" "+path+" HTTP/1.1\r\nHost: "+host+":"+port+"\r\nConnection: keep-alive\r\nX-DS-Route: "+label+"\r\n";
            if(!token.isEmpty())head+="Authorization: Bearer "+token+"\r\n";
            if(body!=null)head+="Content-Type: "+type+"\r\nContent-Length: "+bodyLength+"\r\n";
            out.write((head+"\r\n").getBytes(StandardCharsets.US_ASCII));if(body!=null)out.write(body,0,bodyLength);out.flush();
            String statusLine=line();if(!statusLine.matches("HTTP/1\\.[01] [2-5][0-9]{2}( .*)?"))throw new IOException("Invalid response");int status=Integer.parseInt(statusLine.substring(9,12));
            int length=-1;boolean mustClose=statusLine.startsWith("HTTP/1.0");int headers=0,headerBytes=statusLine.length()+2;
            for(String h;(h=line()).length()!=0;){headerBytes+=h.length()+2;if(++headers>64||headerBytes>32768)throw new IOException("Too many headers");int split=h.indexOf(':');if(split<1)throw new IOException("Invalid header");String k=h.substring(0,split),v=h.substring(split+1).trim();if(!k.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+"))throw new IOException("Invalid header name");
                if(k.equalsIgnoreCase("Content-Length")){if(length!=-1||!v.matches("[0-9]{1,9}"))throw new IOException("Invalid length");length=Integer.parseInt(v);}
                if(k.equalsIgnoreCase("Transfer-Encoding"))throw new IOException("Unsupported framing");if(k.equalsIgnoreCase("Connection"))for(String part:v.split(","))if(part.trim().equalsIgnoreCase("close"))mustClose=true;
            }
            if(length<0||length>max)throw new IOException("Invalid response length");byte[] result=new byte[length];new DataInputStream(in).readFully(result);lastUsed=System.nanoTime();if(mustClose)close();return new Reply(status,result);
        }catch(IOException|RuntimeException e){close();throw e;}
    }
    void abort(){SSLSocket active=socket;if(active!=null)try{active.close();}catch(IOException ignored){}}
    @Override public void close(){if(socket!=null)try{socket.close();}catch(IOException ignored){}socket=null;in=null;out=null;}
}
