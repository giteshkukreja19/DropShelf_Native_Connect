package com.boski.dropshelf.share;
public class ClientSafetyTest {
    static void check(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){
        for(String s:new String[]{"127.0.0.1","192.168.1.40","255.255.255.255","0.0.0.0"})check(ClientSafety.ipv4(s));
        for(String s:new String[]{null,"","192.168.1","192.168.1.256","192.168.01.1","1.2.3.4\r\n","localhost","1..2.3","1.2.3.4.","1.2.3.4.5"})check(!ClientSafety.ipv4(s));
        check(ClientSafety.pairing("192.168.1.40",43831,"a".repeat(64),"x".repeat(43),"DSConnect-abcdef012345"));
        check(!ClientSafety.pairing("192.168.1.40",43831,"a".repeat(64),"x".repeat(43),"unexpected"));
        check(ClientSafety.request("127.0.0.1",43831,"PUT","/v1/uploads/abc?offset=0","safe_token","Local Wi-Fi","application/octet-stream",true));
        check(ClientSafety.request("127.0.0.1",43831,"GET","/v1/ping?heartbeat=1&phonePaused=0","safe_token","Direct Wi-Fi",null,false));
        for(String path:new String[]{"/v1/ping\r\n","/v1/ping HTTP/1.1","/v1/\u0000","/v1/é","http://example.com","/v1/"+"a".repeat(4096)})check(!ClientSafety.request("127.0.0.1",43831,"GET",path,"safe_token","Direct Wi-Fi",null,false));
        check(!ClientSafety.request("127.0.0.1",43831,"GET","/v1/ping","a\r\n","Direct Wi-Fi",null,false));
        check(!ClientSafety.request("127.0.0.1",43831,"POST","/v1/pair","","Direct Wi-Fi","x\r\n",true));
        check(!ClientSafety.request("127.0.0.1",43831,"GET","/v1/ping","safe_token","Direct Wi-Fi","application/json",true));
        for(String text:new String[]{"123456","ABCD-EFGH-IJKL","abcdefghijkl","ABCD EFGH IJKL","prefix dropshelf://pair?host=x","ABCD-EFGH-IJKL-MNOP","ABCD—EFGH—IJKL"})check(ClientSafety.sensitiveClipboard(text));
        check(!ClientSafety.sensitiveClipboard("Meeting at 10:30 tomorrow."));check(!ClientSafety.sensitiveClipboard("https://example.com"));
        check(!ClientSafety.stalePresence(16000,1000,false,false));check(ClientSafety.stalePresence(16001,1000,false,false));check(!ClientSafety.stalePresence(35000,1000,false,true));check(ClientSafety.stalePresence(46001,1000,false,true));check(ClientSafety.stalePresence(500,1000,false,false));
        System.out.println("Client request validation, pairing, clipboard and presence tests passed");
    }
}
