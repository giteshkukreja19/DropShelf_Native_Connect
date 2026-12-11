package com.boski.dropshelf.share;
public class NetworkWakeTest {
    public static void main(String[] args){
        if(ConnectionPolicy.canWakeForNetworkChange(false,100,0))throw new AssertionError("busy");
        if(ConnectionPolicy.canWakeForNetworkChange(true,100,101))throw new AssertionError("backoff bypass");
        if(!ConnectionPolicy.canWakeForNetworkChange(true,101,101))throw new AssertionError("deadline");
        if(!ConnectionPolicy.canWakeForNetworkChange(true,102,0))throw new AssertionError("idle");
        System.out.println("Network wake policy passed");
    }
}
