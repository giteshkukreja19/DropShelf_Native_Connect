package com.boski.dropshelf.share;
/** Read-only presentation; never authorizes traffic or changes pairing. */
enum WorkspaceConnection {
 NOT_PAIRED("Not paired"), REJECTED("Verify pairing"), LOCAL_PAUSED("Paused by you"), MAC_PAUSED("Paused on Mac"), STANDBY("Standby"), CONNECTED("Connected"), RECONNECTING("Reconnecting");
 final String title;
 WorkspaceConnection(String title){this.title=title;}
 static WorkspaceConnection resolve(boolean paired,boolean rejected,boolean local,boolean remote,boolean standby,boolean online){
  if(!paired)return NOT_PAIRED;
  if(local)return LOCAL_PAUSED;
  if(rejected)return REJECTED;
  if(remote)return MAC_PAUSED;
  if(standby)return STANDBY;
  return online?CONNECTED:RECONNECTING;
 }
 String action(){switch(this){case LOCAL_PAUSED:case STANDBY:return "Resume connection";case MAC_PAUSED:return "Check Mac connection";case CONNECTED:case RECONNECTING:return "Disconnect";default:return "";}}
 String route(String route){return this==CONNECTED?(route==null||route.isEmpty()?"Authenticated connection":route):this==NOT_PAIRED?"No trusted device":"Pairing saved";}
 String detail(boolean permanent){switch(this){case NOT_PAIRED:return "Pair once to share securely.";case REJECTED:return "Saved pairing could not be verified.";case LOCAL_PAUSED:return "Pairing kept. Resume when ready.";case MAC_PAUSED:return "Resume sharing on Mac first.";case STANDBY:return "Battery standby. Resume to check the connection now.";case CONNECTED:return permanent?"Trusted device · ready to share":"Temporary pairing · ready to share";default:return "Looking for a working Wi-Fi or Bluetooth route.";}}
}
