package com.boski.dropshelf.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** Exported PROCESS_TEXT entry requires explicit confirmation, even for crafted intents. */
public final class SelectedTextActivity extends Activity {
    @Override protected void onCreate(Bundle state){super.onCreate(state);
        if(!Intent.ACTION_PROCESS_TEXT.equals(getIntent().getAction())||!ClipboardSync.unlocked(this)){finish();return;}
        CharSequence raw=getIntent().getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);String value=raw==null?null:raw.toString();
        if(!ClipboardSync.allowed(value)){Toast.makeText(this,"No shareable selected text",Toast.LENGTH_SHORT).show();finish();return;}
        new AlertDialog.Builder(this).setTitle("Send selected text to Mac?").setMessage("The selected text will replace the clipboard on your trusted Mac if receiving is enabled.")
            .setNegativeButton("Cancel",(dialog,which)->finish()).setOnCancelListener(dialog->finish())
            .setPositiveButton("Send",(dialog,which)->ConnectionService.sendFromShortcut(this,value,error->{if(isFinishing()||isDestroyed())return;Toast.makeText(this,error==null?"Queued on Mac · paste when received":error,Toast.LENGTH_LONG).show();finish();})).show();
    }
}
