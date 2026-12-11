package com.boski.dropshelf.share;
public class BackgroundCadenceTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        ConnectionPolicy.reset(0);
        check(ConnectionPolicy.backgroundInterval(false,true,0)==3000);
        check(ConnectionPolicy.backgroundInterval(false,true,3)==3000);
        check(ConnectionPolicy.backgroundInterval(true,true,10)==3000);
        check(ConnectionPolicy.backgroundInterval(false,false,0)==5000);
        check(ConnectionPolicy.allowNetworkKick(0));check(!ConnectionPolicy.allowNetworkKick(1999));check(ConnectionPolicy.allowNetworkKick(2000));
        ConnectionPolicy.configure(0,true,2100);check(ConnectionPolicy.backgroundInterval(false,false,3)==30000);
        System.out.println("Background cadence tests passed");
    }
}
