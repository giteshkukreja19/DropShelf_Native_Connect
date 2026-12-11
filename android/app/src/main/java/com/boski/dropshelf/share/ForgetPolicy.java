package com.boski.dropshelf.share;
/** Applies only to a reply already authenticated by the existing pinned TLS transport. */
final class ForgetPolicy {
    static final long REMOTE_DEADLINE_MS=6000;
    static boolean definitive(int status,String error){return status==401&&"Pairing expired or revoked".equals(error);}
    static long boundedRetry(long normal,long accelerated){return normal>=12000?normal:accelerated;}
    static long discoveryInterval(int failures){return failures>=3?60000:10000;}
}
