package com.kabukabu.colorkeys;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** ColorOS Control Center / Quick Settings tile for toggling ColorKeys. */
public class ColorKeysTileService extends TileService {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean listening = false;
    private final Runnable resync = this::syncTile;

    @Override
    public void onStartListening() {
        super.onStartListening();
        I18n.init(this);
        listening = true;
        syncTile();
    }

    @Override
    public void onStopListening() {
        // A delayed refresh must not touch the tile after the panel
        // closed or the service was unbound.
        listening = false;
        handler.removeCallbacks(resync);
        super.onStopListening();
    }

    @Override
    public void onDestroy() {
        listening = false;
        handler.removeCallbacks(resync);
        super.onDestroy();
    }

    @Override
    public void onClick() {
        super.onClick();
        I18n.init(this);
        // 3-state cycle: running -> paused (service kept, triggers
        // suppressed) -> stopped -> running.
        boolean paused = Config.prefs(this).getBoolean("pausedAll", false);
        if ((WatchService.running || WatchService.waiting) && !paused) {
            WatchService.send(this, WatchService.ACTION_PAUSE);
        } else if (WatchService.running || WatchService.waiting) {
            WatchService.send(this, WatchService.ACTION_STOP);
        } else {
            Config.prefs(this).edit().putBoolean("pausedAll", false).apply();
            WatchService.send(this, WatchService.ACTION_START);
        }
        syncTile();
        handler.removeCallbacks(resync);
        handler.postDelayed(resync, 600);
    }

    private void syncTile() {
        if (!listening) return;
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = WatchService.running || WatchService.waiting;
        boolean paused = on && Config.prefs(this).getBoolean("pausedAll", false);
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(paused ? I18n.t("一時停止中")
                    : on ? I18n.t(WatchService.message) : I18n.t("停止中"));
        }
        try { tile.updateTile(); } catch (RuntimeException ignored) {}
    }
}
