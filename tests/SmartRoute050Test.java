package com.boski.dropshelf.share;
public class SmartRoute050Test {
    static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        check(RouteRanking.prefer(1,0,"b","a"));check(!RouteRanking.prefer(0,1,"a","b"));check(RouteRanking.prefer(1,1,"a","b"));check(!RouteRanking.prefer(1,1,"b","a"));check(RouteRanking.prefer(0,Long.MIN_VALUE,"a",null));
        check(RouteRanking.score(false,false,100,100,false)>RouteRanking.score(false,true,100000,100000,true));
        System.out.println("PASS deterministic route ranking and failure penalty");
    }
}
