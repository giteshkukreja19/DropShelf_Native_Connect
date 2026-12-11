package com.boski.dropshelf.share;
public final class BluetoothRouteLifecycleTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 public static void main(String[] args){BluetoothRouteLifecycle l=new BluetoothRouteLifecycle();check(l.begin(0,false,true,false,false)==0);check(l.begin(0,true,true,true,false)==0);check(l.begin(0,true,true,false,true)==0);long a=l.begin(0,true,true,false,false);check(a>0);check(l.begin(0,true,true,false,false)==0);l.failed(a,10);check(!l.authenticated(a));check(l.begin(100,true,true,false,false)==0);long b=l.begin(2010,true,true,false,false);check(b>0&&l.authenticated(b)&&l.usable());l.invalidate();check(!l.usable()&&!l.authenticated(b));}
}
