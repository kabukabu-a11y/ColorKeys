package com.kabukabu.colorkeys;

import android.content.Intent;
import android.os.IBinder;
import com.topjohnwu.superuser.ipc.RootService;

/**
 * Root mode (v0.6.0, same pattern as OriginOS-MEMC): KeyService in a
 * root process via libsu, so Shizuku does not need restarting after
 * every reboot. Same AIDL as the Shizuku UserService.
 */
public class RootKeyService extends RootService {
    @Override public IBinder onBind(Intent intent) {
        return new KeyService();
    }
}
