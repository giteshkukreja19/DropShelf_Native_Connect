package com.boski.dropshelf.share;

import android.Manifest;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelUuid;
import android.os.SystemClock;
import java.io.*;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** On-demand Android peripheral. All data is the existing pinned TLS stream. */
final class BluetoothOfflineRoute {
    static final String PREF="offlineBluetoothRC5", TARGET="offlineBluetoothTargetRC5";
    static final int CHUNK=64*1024;
    private static final UUID SERVICE=UUID.fromString("e0fa4d8d-9bed-4b12-a91a-443d727f80b0");
    private static final UUID ENDPOINT=UUID.fromString("e0fa4d8d-9bed-4b12-a91a-443d727f80b1");
    private static final ReentrantLock LOCK=new ReentrantLock(true);
    private static final Object STATE=new Object();
    private static final ExecutorService CLEANUP=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"DS-Bluetooth-cleanup");t.setDaemon(true);return t;});
    private static volatile Session session;
    private static volatile DirectTransport transport;
    private static volatile String identity="";
    private static volatile long retryAt;
    private static final java.util.concurrent.atomic.AtomicLong generation=new java.util.concurrent.atomic.AtomicLong();
    private static volatile boolean clipboardSupported;
    private static int failures;
    private static long firstLanSuccess=-1; // LOCK-owned
    private static volatile String phase="Waiting for connection";
    private static volatile boolean securityBackoff;
    static String discoveryStatus(){long remaining=Math.max(0,retryAt-SystemClock.elapsedRealtime());return remaining>0?phase+" · retry in "+((remaining+999)/1000)+"s":phase;}
    /** Refresh never interrupts an in-flight request or bypasses security backoff. */
    static boolean retryDiscovery(){if(!LOCK.tryLock())return false;try{if(securityBackoff&&SystemClock.elapsedRealtime()<retryAt)return false;retryAt=0;failures=0;return true;}finally{LOCK.unlock();}}
    static boolean permissions(Context c){return Build.VERSION.SDK_INT>=29&&(Build.VERSION.SDK_INT<31||
        (c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED&&c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)==PackageManager.PERMISSION_GRANTED));}
    static boolean eligible(Context c,MainActivity.Peer p){return p!=null&&p.permanent&&!MainActivity.revoked(p)&&p.port==43831&&p.service.matches("DSConnect-[a-f0-9]{12}")&&permissions(c)&&MainActivity.prefs(c).getBoolean(PREF,false)&&p.guardKey.equals(MainActivity.prefs(c).getString(TARGET,""));}
    static boolean clipboardReady(){return clipboardSupported;}
    static void abort(){
        DirectTransport t;Session s;
        synchronized(STATE){generation.incrementAndGet();clipboardSupported=false;t=transport;transport=null;s=session;session=null;}
        if(t!=null)t.abort();if(s!=null){if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()){s.closed.set(true);CLEANUP.execute(s::close);}else s.close();}
    }
    static void preferNetwork(String key,long now){if(LOCK.tryLock()){try{
        if(transport==null&&session==null){firstLanSuccess=-1;return;}
        if(!identity.equals(key)){firstLanSuccess=-1;abort();return;}
        if(firstLanSuccess<0){firstLanSuccess=now;return;}
        // Keep the already-authenticated route warm for pause delivery and LAN loss.
        // Radio loss, explicit disable, identity change and lifecycle cleanup still close it.
    }finally{LOCK.unlock();}}}
    static DirectTransport.Reply request(Context context,MainActivity.Peer p,String method,String path,byte[] body,int length,String type,int timeout,int max)throws Exception{
        if(!eligible(context,p))throw new IOException("Enable Bluetooth offline sharing on a trusted pairing first");
        if(MainActivity.forgetPending(context,p)&&!(path.equals("/v1/unpair")&&controlChannelOpen()))throw new InterruptedIOException("Pairing forgotten");
        if(!ConnectionPolicy.mayUseRequest(path))throw new InterruptedIOException("Sharing paused");
        if(!ConnectionPolicy.mayOpenBluetooth(SystemClock.elapsedRealtime()) && !controlChannelOpen())throw new InterruptedIOException("Sharing paused · no reconnect");
        if(path.startsWith("/v1/pair")||(path.startsWith("/v1/direct-")&&!(method.equals("POST")&&path.equals("/v1/direct-offer")))||path.startsWith("/v1/remote-files/")||path.startsWith("/v1/device-telemetry"))throw new IOException("This action needs Wi-Fi");
        if(!LOCK.tryLock(30,TimeUnit.SECONDS))throw new IOException("Bluetooth session busy");
        try{
            if(!eligible(context,p))throw new IOException("Bluetooth disabled or pairing ended");
            if(MainActivity.forgetPending(context,p)&&!(path.equals("/v1/unpair")&&controlChannelOpen()))throw new InterruptedIOException("Pairing forgotten");
            if(!ConnectionPolicy.mayUseRequest(path) || (!ConnectionPolicy.mayOpenBluetooth(SystemClock.elapsedRealtime())&&!controlChannelOpen()))throw new InterruptedIOException("Sharing paused");
            firstLanSuccess=-1;
            if(!identity.equals(p.guardKey)){abort();identity=p.guardKey;failures=0;retryAt=0;securityBackoff=false;}
            if(path.startsWith("/v1/clipboard")&&!clipboardSupported)throw new IOException("Bluetooth clipboard requires the signed Bluetooth-capable engine");
            if(SystemClock.elapsedRealtime()<retryAt)throw new IOException("Bluetooth reconnect backoff");
            final long epoch=generation.get();
            DirectTransport t;
            synchronized(STATE){
                if(epoch!=generation.get()||!eligible(context,p))throw new InterruptedIOException("Bluetooth session ended");
                t=transport;
                if(t==null){t=DirectTransport.bluetooth(p.host,p.port,p.pin,p.token,ignored->open(context.getApplicationContext(),p,epoch));transport=t;}
            }
            try{
                DirectTransport.Reply result=t.request(MainActivity.factory(p),method,path,body,length,type,Math.max(timeout,30000),max);
                if(epoch!=generation.get()||!eligible(context,p))throw new InterruptedIOException("Bluetooth session ended");
                if(result.status==200){failures=0;retryAt=0;securityBackoff=false;phase="Authenticated Bluetooth connection";
                    if(path.startsWith("/v1/ping")){
                        boolean supported=false;try{supported=new org.json.JSONObject(new String(result.body,java.nio.charset.StandardCharsets.UTF_8)).optInt("bluetoothClipboardAPI",0)==1;}catch(Exception ignored){}
                        synchronized(STATE){if(epoch==generation.get())clipboardSupported=supported;}
                    }
                }
                return result;
            }catch(Exception e){android.util.Log.w("DropShelfConnect","Bluetooth request failed: "+e.getClass().getSimpleName()+"; stage="+phase);abort();securityBackoff=TransferRoutePolicy.securityFailure(e);phase=securityBackoff?"Bluetooth authentication failed":"Bluetooth not connected · waiting to retry";failures=Math.min(5,failures+1);retryAt=SystemClock.elapsedRealtime()+Math.min(15000,500L<<failures);throw e;}
        }finally{LOCK.unlock();}
    }
    /** Single worker-owned, QR-scoped channel. No bearer, no transfer endpoints, no persistence. */
    static final class PairingChannel implements Closeable {
        private final Context c; private final MainActivity.Peer p; private final long epoch, deadline;
        private final DirectTransport wire; private boolean closed;
        PairingChannel(Context context,MainActivity.Peer peer)throws Exception {
            c=context.getApplicationContext();p=peer;
            if(!pairingEligible(c,p)){android.util.Log.w("DropShelfConnect","Bluetooth QR unavailable: permission or QR identity");throw new IOException("Bluetooth pairing needs a valid QR and Nearby devices permission");}
            if(!LOCK.tryLock(5,TimeUnit.SECONDS))throw new IOException("Bluetooth busy");
            try {abort();epoch=generation.get();deadline=SystemClock.elapsedRealtime()+155000;
                wire=DirectTransport.bluetoothPairing(p.host,p.port,p.pin,ignored->open(c,p,epoch,true));
                synchronized(STATE){if(epoch!=generation.get())throw new InterruptedIOException("Pairing cancelled");transport=wire;}
            }catch(Exception e){android.util.Log.w("DropShelfConnect","Bluetooth QR channel failed: "+e.getClass().getSimpleName());abort();LOCK.unlock();throw e;}
        }
        DirectTransport.Reply request(String path,byte[] body)throws Exception {
            if(closed||epoch!=generation.get()||SystemClock.elapsedRealtime()>=deadline||!pairingEligible(c,p))throw new InterruptedIOException("Bluetooth pairing expired or cancelled");
            return wire.request(MainActivity.factory(p),"POST",path,body,"application/json",30000,8192);
        }
        @Override public void close(){if(!closed){closed=true;abort();LOCK.unlock();}}
    }
    private static boolean pairingEligible(Context c,MainActivity.Peer p){return p!=null&&p.token.isEmpty()&&p.port==43831&&p.pin.matches("[a-f0-9]{64}")&&p.service.matches("DSConnect-[a-f0-9]{12}")&&permissions(c);}
    static boolean controlChannelOpen(){Session s=session;return s!=null&&!s.closed.get()&&s.socket!=null&&s.socket.isConnected();}
    private static Socket open(Context c,MainActivity.Peer p,long epoch)throws IOException{
        if(!ConnectionPolicy.mayOpenBluetooth(SystemClock.elapsedRealtime()))throw new InterruptedIOException("Sharing paused · no new Bluetooth connection");
        return open(c,p,epoch,false);
    }
    private static Socket open(Context c,MainActivity.Peer p,long epoch,boolean pairing)throws IOException{
        Session old;Session s=new Session(c,p.service);
        synchronized(STATE){if(epoch!=generation.get()||(!pairing&&MainActivity.forgetPending(c,p))||!(pairing?pairingEligible(c,p):eligible(c,p)))throw new InterruptedIOException("Bluetooth stopped");old=session;session=s;}
        if(old!=null)old.close();
        try{if(epoch!=generation.get())throw new InterruptedIOException("Bluetooth stopped");return s.open(epoch);}catch(IOException|RuntimeException e){s.close();throw e;}
    }
    private static final class Session implements Closeable {
        private final Context c;private final String target;
        private final AtomicBoolean closed=new AtomicBoolean();
        private final CountDownLatch added=new CountDownLatch(1),advertised=new CountDownLatch(1);
        private volatile boolean serviceOK,advertiseOK;
        private volatile BluetoothServerSocket listener;private volatile BluetoothSocket socket;
        private volatile BluetoothGattServer gatt;private volatile BluetoothLeAdvertiser advertiser;
        private volatile AdvertiseCallback advertCallback;private volatile BluetoothDevice peer;
        private volatile byte[] endpoint;
        Session(Context c,String target){this.c=c;this.target=target;}
        private void check(long epoch)throws IOException{if(closed.get()||epoch!=generation.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Bluetooth session stopped");}
        Socket open(long epoch)throws IOException {
            try{
                check(epoch);phase="Preparing Bluetooth service…";BluetoothManager manager=c.getSystemService(BluetoothManager.class);BluetoothAdapter a=manager==null?null:manager.getAdapter();
                if(a==null||!a.isEnabled())throw new IOException("Bluetooth unavailable");
                BluetoothServerSocket created=a.listenUsingInsecureL2capChannel();listener=created;if(closed.get()){quiet(created);throw new InterruptedIOException();}
                int psm=created.getPsm();if(psm<1||psm>65535)throw new IOException("Invalid Bluetooth endpoint");
                byte[] value=new byte[8];String hex=target.substring(10);for(int i=0;i<6;i++)value[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);value[6]=(byte)(psm>>>8);value[7]=(byte)psm;endpoint=value;
                BluetoothGattServer server=manager.openGattServer(c,new BluetoothGattServerCallback(){
                    @Override public void onServiceAdded(int status,BluetoothGattService s){serviceOK=status==BluetoothGatt.GATT_SUCCESS&&SERVICE.equals(s.getUuid());added.countDown();}
                    @Override public void onConnectionStateChange(BluetoothDevice d,int status,int state){BluetoothGattServer g=gatt;if(g==null||closed.get())return;if(state==BluetoothProfile.STATE_CONNECTED){if(status!=BluetoothGatt.GATT_SUCCESS||(peer!=null&&!peer.equals(d)))g.cancelConnection(d);else peer=d;}else if(d.equals(peer))peer=null;}
                    @Override public void onCharacteristicReadRequest(BluetoothDevice d,int id,int offset,BluetoothGattCharacteristic ch){BluetoothGattServer g=gatt;if(g==null||closed.get())return;boolean ok=d.equals(peer)&&ENDPOINT.equals(ch.getUuid())&&offset==0;try{g.sendResponse(d,id,ok?BluetoothGatt.GATT_SUCCESS:BluetoothGatt.GATT_FAILURE,offset,ok?endpoint:null);}catch(RuntimeException ignored){}}
                });gatt=server;if(server==null)throw new IOException("Bluetooth GATT unavailable");if(closed.get()){server.close();throw new InterruptedIOException();}
                BluetoothGattService service=new BluetoothGattService(SERVICE,BluetoothGattService.SERVICE_TYPE_PRIMARY);service.addCharacteristic(new BluetoothGattCharacteristic(ENDPOINT,BluetoothGattCharacteristic.PROPERTY_READ,BluetoothGattCharacteristic.PERMISSION_READ));
                if(!server.addService(service)||!added.await(5,TimeUnit.SECONDS)||!serviceOK)throw new IOException("Bluetooth GATT registration failed");check(epoch);
                advertiser=a.getBluetoothLeAdvertiser();if(advertiser==null)throw new IOException("Bluetooth advertising unavailable");
                AdvertiseCallback cb=new AdvertiseCallback(){@Override public void onStartSuccess(AdvertiseSettings s){advertiseOK=true;advertised.countDown();}@Override public void onStartFailure(int error){android.util.Log.w("DropShelfConnect","Bluetooth advertisement failure code="+error);advertised.countDown();}};advertCallback=cb;
                advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(true).setTimeout(30000).build(),new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).setIncludeDeviceName(false).build(),cb);
                if(closed.get()){stopAdvertising();throw new InterruptedIOException();}
                if(!advertised.await(5,TimeUnit.SECONDS)||!advertiseOK)throw new IOException("Bluetooth advertisement failed");check(epoch);
                phase="Advertising · waiting for Mac (up to 25s)…";android.util.Log.i("DropShelfConnect","Bluetooth advertisement ready; awaiting Mac");BluetoothSocket connected=created.accept(25000);socket=connected;if(closed.get()){quiet(connected);throw new InterruptedIOException("Bluetooth stopped");}check(epoch);
                if(peer==null||!connected.getRemoteDevice().equals(peer))throw new IOException("Bluetooth channel peer changed");
                stopAdvertising();quiet(created);listener=null;
                final OutputStream raw=connected.getOutputStream();final int mtu=Math.max(1,Math.min(4096,connected.getMaxTransmitPacketSize()));
                OutputStream bounded=new OutputStream(){@Override public void write(int b)throws IOException{raw.write(b);}@Override public void write(byte[] b,int off,int len)throws IOException{while(len>0){int n=Math.min(len,mtu);raw.write(b,off,n);off+=n;len-=n;}}@Override public void flush()throws IOException{raw.flush();}};
                phase="Bluetooth channel open · verifying TLS…";android.util.Log.i("DropShelfConnect","Bluetooth L2CAP open; verifying TLS");return new BluetoothStreamBridge(connected.getInputStream(),bounded,this).open(5000);
            }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("Bluetooth interrupted");}catch(SecurityException|IllegalStateException e){throw new IOException("Bluetooth permission or radio unavailable",e);}
        }
        private void stopAdvertising(){BluetoothLeAdvertiser a=advertiser;AdvertiseCallback cb=advertCallback;if(a!=null&&cb!=null)try{a.stopAdvertising(cb);}catch(RuntimeException ignored){}}
        @Override public void close(){closed.set(true);added.countDown();advertised.countDown();stopAdvertising();quiet(listener);quiet(socket);BluetoothGattServer g=gatt;if(g!=null)try{g.close();}catch(RuntimeException ignored){}}
        private static void quiet(Closeable c){if(c!=null)try{c.close();}catch(IOException|RuntimeException ignored){}}
    }
}
