package com.boski.dropshelf.share;
import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicBoolean;
/** Single-use in-process socket adapter. Carries opaque TLS bytes only; no listener survives open(). */
final class BluetoothStreamBridge implements Closeable {
    private final InputStream input; private final OutputStream output; private final Closeable channel;
    private final AtomicBoolean closed=new AtomicBoolean();
    private Socket client, relay; private boolean opened;
    BluetoothStreamBridge(InputStream input,OutputStream output,Closeable channel){
        this.input=java.util.Objects.requireNonNull(input);this.output=java.util.Objects.requireNonNull(output);this.channel=java.util.Objects.requireNonNull(channel);
    }
    synchronized Socket open(int timeout)throws IOException {
        if(opened||closed.get()||timeout<=0)throw new IOException("Bridge unavailable");opened=true;
        // Connect before exposing any port. Accept only the exact socket created here.
        InetAddress loop=InetAddress.getByName("127.0.0.1");
        try(ServerSocket listener=new ServerSocket(0,1,loop)){
            listener.setSoTimeout(timeout);client=new Socket(Proxy.NO_PROXY);client.bind(new InetSocketAddress(loop,0));
            client.connect(new InetSocketAddress(loop,listener.getLocalPort()),timeout);
            relay=listener.accept();if(!relay.getRemoteSocketAddress().equals(client.getLocalSocketAddress()))throw new IOException("Unexpected local peer");
            final Socket endpoint=relay;
            pump(endpoint.getInputStream(),output,"ds-bt-out");pump(input,endpoint.getOutputStream(),"ds-bt-in");return client;
        }catch(IOException|RuntimeException e){close();throw e;}
    }
    private void pump(InputStream from,OutputStream to,String name){
        Thread t=new Thread(()->{try{byte[] buf=new byte[8192];int n;while(!closed.get()&&(n=from.read(buf))!=-1){if(n>0){to.write(buf,0,n);to.flush();}}}catch(IOException ignored){}finally{close();}},name);
        t.setDaemon(true);t.start();
    }
    @Override public synchronized void close(){if(!closed.compareAndSet(false,true))return;quiet(client);quiet(relay);quiet(channel);}
    private static void quiet(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
}
