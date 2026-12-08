package com.boski.dropshelf.share;
public class UiWorkPolicyTest {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        for(boolean destroyed:new boolean[]{false,true})for(boolean visible:new boolean[]{false,true})for(boolean working:new boolean[]{false,true}){
            check(UiWorkPolicy.heartbeatNeeded(destroyed,visible,working)==(!destroyed&&(visible||working)));
        }
        check(UiWorkPolicy.uiDelay(false,false,false)==3000L);
        check(UiWorkPolicy.uiDelay(true,true,false)==3000L);
        check(UiWorkPolicy.uiDelay(true,false,false)==1500L);
        check(UiWorkPolicy.uiDelay(false,true,true)==1500L);
        System.out.println("UI lifecycle and idle cadence checks passed");
    }
}
