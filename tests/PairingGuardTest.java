package com.boski.dropshelf.share;
public class PairingGuardTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        String old=PairingGuard.fingerprint("token-old"),fresh=PairingGuard.fingerprint("token-new");
        check(!old.equals("token-old")&&!old.equals(fresh));
        check(PairingGuard.rejectedResponse(401,old));
        for(int code:new int[]{200,400,403,404,409,429,500,503})check(!PairingGuard.rejectedResponse(code,old));
        check(!PairingGuard.rejectedResponse(401,""));
        PairingGuard.revoke(old);check(PairingGuard.revoked(old));check(!PairingGuard.revoked(fresh));
        check(PairingGuard.revoked(PairingGuard.fingerprint("token-old")));
        for(int i=0;i<70;i++)PairingGuard.revoke(PairingGuard.fingerprint("session-"+i));
        check(!PairingGuard.revoked(old));check(PairingGuard.revoked(PairingGuard.fingerprint("session-69")));
        System.out.println("Revocation guard tests passed");
    }
}
