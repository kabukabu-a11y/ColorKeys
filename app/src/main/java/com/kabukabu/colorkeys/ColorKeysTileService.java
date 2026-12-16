package com.kabukabu.colorkeys;

import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** ColorOS Control Center / Quick Settings tile for toggling ColorKeys. */
public class ColorKeysTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (WatchService.running || WatchService.waiting) {
            WatchService.send(this, WatchService.ACTION_STOP);
        } else {
            WatchService.send(this, WatchService.ACTION_START);
        }
        syncTile();
        new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(this::syncTile, 600);
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = WatchService.running || WatchService.waiting;
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(on ? WatchService.message : "停止中");
        }
        tile.updateTile();
    }
}
