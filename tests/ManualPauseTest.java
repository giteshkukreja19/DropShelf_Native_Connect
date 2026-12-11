package com.boski.dropshelf.share;
public class ManualPauseTest {
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 public static void main(String[] args){
  ConnectionPolicy.reset(1000); ConnectionPolicy.configure(0,false,1000);
  check(ConnectionPolicy.mayOpenBluetooth(1000),"normal connection");
  ConnectionPolicy.configure(0,true,1001);
  check(!ConnectionPolicy.mayOpenBluetooth(1002),"local pause blocks new Bluetooth");
  check(!ConnectionPolicy.mayUseRequest("/v1/offers"),"local pause blocks data");
  check(ConnectionPolicy.mayUseRequest("/v1/ping?heartbeat=1&phonePaused=1"),"control heartbeat allowed");
  check(!ConnectionPolicy.canWakeForNetworkChange(true,2000,0),"no network wake while paused");
  ConnectionPolicy.requestResumeProbe(2001);check(!ConnectionPolicy.mayOpenBluetooth(2002),"no override local pause");
  ConnectionPolicy.configure(0,false,2003);check(ConnectionPolicy.mayOpenBluetooth(2004),"local resume");
  ConnectionPolicy.observe(true,true,2010);check(!ConnectionPolicy.mayOpenBluetooth(2011),"Mac pause blocks reconnect");
  check(!ConnectionPolicy.mayUseRequest("/v1/uploads"),"Mac pause blocks files");
  ConnectionPolicy.requestResumeProbe(3000);check(ConnectionPolicy.mayOpenBluetooth(3001),"explicit probe");
  check(!ConnectionPolicy.mayUseRequest("/v1/offers"),"probe not sharing authorization");
  check(!ConnectionPolicy.mayOpenBluetooth(38000),"probe expires");
  ConnectionPolicy.requestResumeProbe(38001);ConnectionPolicy.observe(true,true,38002);check(!ConnectionPolicy.mayOpenBluetooth(38003),"Mac still paused");
  ConnectionPolicy.requestResumeProbe(39000);ConnectionPolicy.observe(false,true,39001);check(ConnectionPolicy.mayOpenBluetooth(39002)&&ConnectionPolicy.mayUseRequest("/v1/offers"),"authenticated resume");
  ConnectionPolicy.restoreMacPause(true);check(!ConnectionPolicy.mayOpenBluetooth(40000),"restored remote pause");
  ConnectionPolicy.reset(40001);ConnectionPolicy.configure(1,false,40001);ConnectionPolicy.update(100002);check(ConnectionPolicy.standby&&ConnectionPolicy.mayOpenBluetooth(100003)&&!ConnectionPolicy.mayUseRequest("/v1/offers"),"standby remains resumable");
  System.out.println("Manual pause policy tests passed (16 checks)");
 }
}
