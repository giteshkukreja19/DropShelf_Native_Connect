package com.boski.dropshelf.share;
public class UiWorkPolicyTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        for(boolean destroyed:new boolean[]{false,true})for(boolean visible:new boolean[]{false,true})for(boolean working:new boolean[]{false,true}){
            check(UiWorkPolicy.heartbeatNeeded(destroyed,visible,working)==(!destroyed&&(visible||working)));
        }
        check(UiWorkPolicy.offerIntervalMillis()==1000L);
        check(UiWorkPolicy.heartbeatTickMillis()==1000L);
        check(!UiWorkPolicy.heartbeatDue(false,3999,4000,1000));
        check(UiWorkPolicy.heartbeatDue(false,4000,4000,1000));
        check(!UiWorkPolicy.heartbeatDue(false,59999,60000,1000)); // retry / pause deadline
        check(UiWorkPolicy.heartbeatDue(false,60000,60000,1000));
        check(UiWorkPolicy.heartbeatDue(true,0,60000,-1));
        check(!UiWorkPolicy.heartbeatDue(true,3999,60000,1000));
        check(UiWorkPolicy.heartbeatDue(true,4000,60000,1000));
        check(UiWorkPolicy.controlTimeout("GET","/v1/offers",30000)==5000);
        check(UiWorkPolicy.controlTimeout("GET","/v1/ping",30000)==5000);
        check(UiWorkPolicy.controlTimeout("GET","/v1/ping?heartbeat=1&phonePaused=0",30000)==5000);
        check(UiWorkPolicy.controlTimeout("GET","/v1/downloads/abc",30000)==30000);
        check(UiWorkPolicy.controlTimeout("PUT","/v1/uploads/abc",30000)==30000);
        check(UiWorkPolicy.controlTimeout("POST","/v1/uploads/abc/finish",120000)==120000);
        check(UiWorkPolicy.controlTimeout("POST","/v1/offers",30000)==30000);
        check(UiWorkPolicy.uiDelay(false,false,false)==3000L);
        check(UiWorkPolicy.uiDelay(true,true,false)==3000L);
        check(UiWorkPolicy.uiDelay(true,false,false)==1500L);
        check(UiWorkPolicy.uiDelay(false,true,true)==1500L);
        System.out.println("UI lifecycle and idle cadence checks passed");
    }
}
