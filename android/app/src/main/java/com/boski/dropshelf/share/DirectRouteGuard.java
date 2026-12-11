package com.boski.dropshelf.share;
import java.net.*;
import java.io.IOException;
import java.util.*;

/** Exact, unambiguous private subnet source selection; no DNS, router or VPN fallback. */
final class DirectRouteGuard {
    static boolean local(InetAddress address){return address instanceof Inet4Address && address.isSiteLocalAddress();}
    static boolean onLink(InetAddress source,InetAddress target,int prefix){
        if(!local(source)||!local(target)||source.equals(target)||prefix<16||prefix>30)return false;
        long a=number(source),b=number(target),mask=(0xffffffffL<<(32-prefix))&0xffffffffL,net=a&mask,end=net|(~mask&0xffffffffL);
        return (b&mask)==net&&a!=net&&a!=end&&b!=net&&b!=end;
    }
    private static long number(InetAddress a){long n=0;for(byte b:a.getAddress())n=(n<<8)|(b&255);return n;}
    static final class Candidate {
        final InetAddress address;final int prefix;final String iface;
        Candidate(InetAddress a,int p,String i){address=a;prefix=p;iface=i;}
    }
    static Candidate select(Collection<Candidate> candidates,InetAddress target)throws IOException{
        Candidate found=null;
        for(Candidate c:candidates)if(c.iface!=null&&!c.iface.isEmpty()&&onLink(c.address,target,c.prefix)){
            if(found!=null)throw new IOException("Ambiguous direct on-link route");found=c;
        }
        if(found==null)throw new IOException("No direct on-link route");return found;
    }
    static boolean same(Candidate a,Candidate b){return a!=null&&b!=null&&a.address.equals(b.address)&&a.prefix==b.prefix&&a.iface.equals(b.iface);}
}
