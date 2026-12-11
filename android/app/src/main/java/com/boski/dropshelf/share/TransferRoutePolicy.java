package com.boski.dropshelf.share;
import java.io.IOException;
import javax.net.ssl.SSLException;
/** Per-file, bounded adaptive LAN chunks; Bluetooth retains its verified 64 KiB size. */
final class TransferRoutePolicy {
    static final int BLUETOOTH_CHUNK=64*1024;
    private final DownloadChunkPolicy lan=new DownloadChunkPolicy(), direct=new DownloadChunkPolicy();
    static boolean bluetooth(String label){return "Bluetooth".equals(label);}
    static boolean localLan(String label){return "Local Wi-Fi".equals(label)||"Local Ethernet".equals(label);}
    static boolean securityFailure(Throwable e){
        // Unknown/cyclic chains are fail-closed, not a reason to reroute.
        Throwable cause=e;
        for(int i=0;cause!=null;i++,cause=cause.getCause()){
            if(i>=32||cause instanceof SSLException||cause instanceof java.security.cert.CertificateException||cause instanceof SecurityException)return true;
        }
        return false;
    }
    static boolean networkFailure(IOException e){return !securityFailure(e)&&DownloadChunkPolicy.retryable(e);}
    static boolean cacheFresh(long now,long selectedAt){return now>=selectedAt&&now-selectedAt<3000;}

    private DownloadChunkPolicy wifiPolicy(String label){return localLan(label)?lan:"Direct Wi-Fi".equals(label)?direct:null;}
    int capacity(String label){DownloadChunkPolicy policy=wifiPolicy(label);return bluetooth(label)?BLUETOOTH_CHUNK:policy!=null?policy.size():DownloadChunkPolicy.MAX;}
    int requestSize(String label,long remaining){if(remaining<=0)throw new IllegalArgumentException("No remaining data");return (int)Math.min(remaining,capacity(label));}
    void failed(String label,IOException e){DownloadChunkPolicy policy=wifiPolicy(label);if(policy!=null&&networkFailure(e))policy.failed();}
    void succeeded(String label,int bytes,long millis){DownloadChunkPolicy policy=wifiPolicy(label);if(policy!=null)policy.succeeded(bytes,millis);}
}
