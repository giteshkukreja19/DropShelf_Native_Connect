package com.boski.dropshelf.share;
public class ConnectionPolicyTest {
    private static void check(boolean v){if(!v)throw new AssertionError();}
    public static void main(String[] args){
        ConnectionPolicy.configure(10,false,1000);
        ConnectionPolicy.observe(false,true,1000);
        ConnectionPolicy.update(600999);check(!ConnectionPolicy.paused());
        ConnectionPolicy.observe(false,false,601000);check(ConnectionPolicy.standby);
        check(ConnectionPolicy.interval()==30000);check(ConnectionPolicy.heartbeat().endsWith("0"));
        ConnectionPolicy.observe(false,true,631000);check(!ConnectionPolicy.paused());
        ConnectionPolicy.configure(10,true,631001);check(ConnectionPolicy.localPaused);
        ConnectionPolicy.observe(false,true,632000);check(ConnectionPolicy.paused());
        ConnectionPolicy.configure(10,false,633000);check(!ConnectionPolicy.paused());
        ConnectionPolicy.observe(true,true,634000);check(ConnectionPolicy.paused());
        ConnectionPolicy.observe(false,true,635000);check(!ConnectionPolicy.paused());
        check(ConnectionPolicy.failure(636000)==3000);check(ConnectionPolicy.failure(637000)==6000);
        ConnectionPolicy.configure(0,false,638000);ConnectionPolicy.update(9999999);check(!ConnectionPolicy.standby);
        check(ConnectionPolicy.nextDelay(1000,4000,0,true)==3000);
        check(ConnectionPolicy.nextDelay(1000,31000,0,true)==30000);
        check(ConnectionPolicy.nextDelay(1000,4000,61000,true)==60000);
        check(ConnectionPolicy.nextDelay(1000,0,0,false)==30000);
        check(ConnectionPolicy.nextDelay(1000,999,0,true)==250);
        check(ConnectionPolicy.backgroundDelay(1000,999,0,true)==1000);
        check(ConnectionPolicy.backgroundDelay(1000,4000,0,true)==3000);
        check(ConnectionPolicy.backgroundDelay(1000,0,61000,true)==60000); // handoff preserves retry
        check(ConnectionPolicy.backgroundDelay(1000,0,0,false)==30000);
        check(ConnectionPolicy.backgroundDelay(1000,31000,0,true)==30000);
        ConnectionPolicy.configure(10,true,10000000);ConnectionPolicy.observe(true,false,10000000);ConnectionPolicy.reset(10000001);check(!ConnectionPolicy.paused());check(ConnectionPolicy.failure(10000002)==3000);check(ConnectionPolicy.minutes==10);
        System.out.println("Connection policy tests passed");
    }
}
