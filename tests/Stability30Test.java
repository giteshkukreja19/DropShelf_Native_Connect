package com.boski.dropshelf.share;
public final class Stability30Test {
    static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    public static void main(String[] args){
        for(int i=0;i<500;i++){
            ConnectionPolicy.reset(100);
            ConnectionPolicy.bindPeer("A",true,101);
            check(ConnectionPolicy.macPaused,"restore A pause");
            check(!ConnectionPolicy.observeForPeer("A",false,true,100,110),"pre-bind result");
            check(ConnectionPolicy.observeForPeer("A",false,true,111,112),"current result");
            check(!ConnectionPolicy.macPaused,"resume confirmed");
            ConnectionPolicy.bindPeer("A",true,113);
            check(!ConnectionPolicy.macPaused,"recreation cannot restore older persisted state");
            check(!ConnectionPolicy.observeForPeer("A",true,true,111,114),"equal-time duplicate");
            check(!ConnectionPolicy.observeForPeer("A",true,true,110,115),"out of order result");
            check(!ConnectionPolicy.observeForPeer("A",true,true,200,116),"future start");
            ConnectionPolicy.bindPeer("B",false,117);
            check(!ConnectionPolicy.observeForPeer("A",true,true,118,119),"wrong identity");
            check(!ConnectionPolicy.macPaused,"new pairing must not inherit pause");
            check(ConnectionPolicy.observeForPeer("B",true,true,120,121),"B pause");
            ConnectionPolicy.configure(0,true,122);
            check(ConnectionPolicy.observeForPeer("B",false,true,123,124),"remote resume");
            check(ConnectionPolicy.localPaused && !ConnectionPolicy.mayUseRequest("/v1/offers"),"local pause preserved");
            ConnectionPolicy.reset(125);
            check(!ConnectionPolicy.observeForPeer("B",true,true,126,127),"forgotten identity cannot revive");
            check(!ConnectionPolicy.ownsPeer("B"),"identity cleared");
        }
        System.out.println("500 pairing-generation / stale-observation sequences passed");
    }
}
