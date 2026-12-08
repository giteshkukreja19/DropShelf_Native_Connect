package com.boski.dropshelf.share;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** System-bound, user-added Quick Settings tile. Never reads the clipboard itself. */
public final class ClipboardTileService extends TileService {
    @Override public void onStartListening(){super.onStartListening();Tile tile=getQsTile();if(tile!=null){tile.setState(Tile.STATE_INACTIVE);tile.updateTile();}}
    @Override public void onClick(){super.onClick();if(isLocked()){unlockAndRun(this::launch);return;}launch();}
    private void launch(){Intent i=new Intent(this,ClipboardSendActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if(Build.VERSION.SDK_INT>=34){startActivityAndCollapse(PendingIntent.getActivity(this,27,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT));}
        else startActivityAndCollapse(i);
    }
}
