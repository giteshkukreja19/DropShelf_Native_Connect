package com.boski.dropshelf.share;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
/** Process-only guard against old route callbacks restoring a revoked token.
 * Never retain the bearer itself in the guard; the durable credential is removed separately. */
final class PairingGuard {
    private static final LinkedHashSet<String> rejected=new LinkedHashSet<>();
    static String fingerprint(String token){
        if(token==null||token.isEmpty())return "";
        try { byte[] digest=MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(digest);
        } catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static boolean rejectedResponse(int status,String key){return status==401&&key!=null&&!key.isEmpty();}
    static synchronized boolean revoked(String key){return key!=null&&!key.isEmpty()&&rejected.contains(key);}
    static synchronized void revoke(String key){if(key==null||key.isEmpty())return;rejected.add(key);while(rejected.size()>64)rejected.remove(rejected.iterator().next());}
}
