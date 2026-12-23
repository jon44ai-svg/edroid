package com.jon.edroid.logger;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tiles (R30): swipe down, tap, consent, done — bug
 *  capture from inside any app in seconds. Record tile toggles stop. */
abstract class BaseTile extends TileService {
    abstract boolean record();

    @Override public void onStartListening() {
        super.onStartListening();
        Tile t = getQsTile();
        if (t == null) return;
        boolean active = record() && CaptureService.recording;
        t.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel(active ? "Stop & report"
                : (record() ? "Bug record" : "Bug screenshot"));
        t.updateTile();
    }

    @Override public void onClick() {
        super.onClick();
        Intent i = new Intent(this, CaptureActivity.class);
        i.setAction(record() ? CaptureActivity.ACTION_RECORD
                : CaptureActivity.ACTION_SCREENSHOT);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(this,
                    record() ? 21 : 20, i,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(i);
        }
    }
}

public class ScreenshotTileService extends BaseTile {
    @Override boolean record() { return false; }
}
