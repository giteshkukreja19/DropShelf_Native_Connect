package com.boski.dropshelf.share;
/** File-picker availability, distinct from queue-recovery availability. */
enum FileShareGate {
    READY(""), NOT_PAIRED("Pair a Mac to share files."), REVOKED("Pairing is no longer valid."),
    PAUSED("Resume the connection to share files."), BUSY("Finish the current transfer or connection operation first."),
    RECOVER_QUEUE("Outgoing transfer waiting. Tap Send files or Send folder to resume or manage it.");
    final String detail;
    FileShareGate(String detail){this.detail=detail;}
    boolean actionable(){return this==READY||this==RECOVER_QUEUE;}
    static FileShareGate evaluate(boolean paired,boolean revoked,boolean paused,boolean busy,boolean queued){
        if(revoked)return REVOKED;if(!paired)return NOT_PAIRED;if(paused)return PAUSED;if(busy)return BUSY;
        return queued?RECOVER_QUEUE:READY;
    }
}
