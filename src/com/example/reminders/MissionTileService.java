package com.example.reminders;

import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile (v0.8 §4): one tap opens the app straight
 * into long-form voice recording — the fastest way to capture a
 * mission from anywhere. The tile is a shortcut only; it never
 * records by itself (the mic permission + recording sheet live in
 * the app, where the owner can see them).
 */
public class MissionTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile != null) {
            tile.setLabel("Missions mic");
            tile.setState(Tile.STATE_INACTIVE);
            tile.updateTile();
        }
    }

    @Override
    public void onClick() {
        super.onClick();
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra(MainActivity.EXTRA_START_VOICE, true);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 24) {
            startActivityAndCollapse(open);
        } else {
            startActivity(open);
        }
    }
}
