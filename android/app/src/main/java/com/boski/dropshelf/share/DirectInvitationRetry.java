package com.boski.dropshelf.share;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLException;
/** Only retry the read-only capability probe; never replay a credential POST automatically. */
final class DirectInvitationRetry {
    static final int MAX_ATTEMPTS=3;
    static long delay(int completed){return completed==1?2000L:4000L;}
    static boolean retry(int completed, Throwable error, boolean stillAllowed, boolean postStarted){
        if(completed<1||completed>=MAX_ATTEMPTS||!stillAllowed||postStarted||!(error instanceof IOException))return false;
        Throwable t=error;
        for(int i=0;t!=null;i++,t=t.getCause()){
            if(i>=32||t instanceof SSLException||t instanceof java.security.cert.CertificateException||t instanceof SecurityException||t instanceof InterruptedException||(t instanceof InterruptedIOException&&!(t instanceof SocketTimeoutException)))return false;
        }
        return true;
    }
}
