package com.boski.dropshelf.share;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

/** Private activity invoked by the user's tile, notification or settings shortcut. */
public final class ClipboardSendActivity extends Activity {
    private boolean started;
    private int attempts;
    @Override protected void onCreate(Bundle state){super.onCreate(state);ClipboardSync.sendingFromNotification=true;TextView text=new TextView(this);text.setText("Sending clipboard to your trusted Mac…");text.setPadding(32,32,32,32);setContentView(text);}
    @Override protected void onDestroy(){ClipboardSync.sendingFromNotification=false;super.onDestroy();}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(focused&&!started)getWindow().getDecorView().postDelayed(this::readAndSend,200);}
    private void readAndSend(){
        if(started||isFinishing()||isDestroyed()||!hasWindowFocus())return;
        String value;try{value=ClipboardSync.readFocused(this);}catch(RuntimeException e){value=null;}
        if(value==null&&++attempts<8){getWindow().getDecorView().postDelayed(this::readAndSend,150);return;}
        started=true;
        if(value==null){Toast.makeText(this,"No shareable text in clipboard",Toast.LENGTH_SHORT).show();finish();return;}
        ConnectionService.sendFromShortcut(this,value,error->{if(isFinishing()||isDestroyed())return;Toast.makeText(this,error==null?"Queued on Mac · paste when received":error,Toast.LENGTH_LONG).show();finish();});
        getWindow().getDecorView().postDelayed(()->{if(!isFinishing()&&!isDestroyed()){Toast.makeText(this,"Clipboard response timed out",Toast.LENGTH_SHORT).show();finish();}},22000);
    }
}
