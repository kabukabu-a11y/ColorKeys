package com.kabukabu.colorkeys;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        boolean auto = Config.prefs(context).getBoolean("autoStart", false);
        boolean desired = Config.prefs(context).getBoolean("desiredRunning", false);
        boolean manualStop = Config.prefs(context).getBoolean("manualStop", false);
        if (auto && desired && !manualStop) {
            // Shizuku itself must be running again after a reboot; if it
            // is not, WatchService reports that and stops.
            WatchService.send(context, WatchService.ACTION_START);
        }
    }
}
