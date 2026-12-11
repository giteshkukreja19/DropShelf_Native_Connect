package com.boski.dropshelf.share;

/** Bounded retry of a user-started private session. No automatic new hotspot,
 * no retries after authentication failures, and no retries during transfer. */
final class DirectRecoveryPolicy {
    private static final long INITIAL_GRACE=75000L, RETRY_INTERVAL=90000L, LOSS_GRACE=30000L;
    private long readyAt, lastAttempt, lastSuccess=-1;
    private int retries;
    private boolean blocked;
    synchronized void reset(long now){readyAt=now;lastAttempt=now;lastSuccess=-1;retries=0;blocked=false;}
    synchronized void success(long now){if(now>=readyAt){lastSuccess=now;retries=0;}}
    synchronized void attempted(long now){lastAttempt=Math.max(lastAttempt,now);}
    synchronized void securityFailure(){blocked=true;}
    synchronized boolean claim(long now,boolean idle,boolean eligible,boolean invitationOutstanding){
        if(blocked||!idle||!eligible||invitationOutstanding||now<readyAt||now<lastAttempt||retries>=2)return false;
        if(now-readyAt<INITIAL_GRACE||now-lastAttempt<RETRY_INTERVAL||(lastSuccess>=0&&(now<lastSuccess||now-lastSuccess<LOSS_GRACE)))return false;
        retries++;lastAttempt=now;return true;
    }
}
