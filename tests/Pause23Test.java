package com.boski.dropshelf.share;
public final class Pause23Test {
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 public static void main(String[] args){
  for(int i=0;i<250;i++){
   ConnectionPolicy.reset(100);ConnectionPolicy.configure(0,false,100);
   check(ConnectionPolicy.observeFresh(true,true,120,130));
   check(ConnectionPolicy.heartbeat().endsWith("1"));
   check(!ConnectionPolicy.observeFresh(false,true,110,140));
   check(ConnectionPolicy.macPaused&&!ConnectionPolicy.mayOpenBluetooth(140));
   check(!ConnectionPolicy.mayUseRequest("/v1/offers"));
   check(ConnectionPolicy.mayUseRequest("/v1/ping?heartbeat=1&phonePaused=1"));
   ConnectionPolicy.notePauseReported();check(ConnectionPolicy.pauseReported());
   ConnectionPolicy.restoreMacPause(true);check(!ConnectionPolicy.pauseReported()&&!ConnectionPolicy.mayOpenBluetooth(150));
   ConnectionPolicy.requestResumeProbe(160);check(ConnectionPolicy.mayOpenBluetooth(161));
   check(ConnectionPolicy.observeFresh(false,true,170,180));check(ConnectionPolicy.heartbeat().endsWith("0"));
   check(!ConnectionPolicy.observeFresh(true,true,160,190));check(!ConnectionPolicy.paused());
   ConnectionPolicy.configure(0,true,200);check(ConnectionPolicy.heartbeat().endsWith("1"));
  }
  System.out.println("250 stale-response and pause/resume policy sequences passed");
 }
}
