package com.kabukabu.colorkeys;
import com.kabukabu.colorkeys.IActionCallback;
interface IKeyService {
    void configure(String json) = 1;
    String status() = 2;
    void setCallback(IActionCallback cb) = 3;
    void learn(String target) = 4;
    boolean triggerCts() = 5;
    boolean triggerGemini() = 6;
    String shell(String cmd) = 7;
    void setDisplayState(int rotation, boolean screenOn, boolean pocketNear,
            boolean charging, boolean keyguardLocked,
            boolean bluetoothConnected, boolean wifiConnected) = 8;
    void log(String msg) = 9;
    // Send a media key to the named package's media session (shell side).
    // Returns "ok:session" / "ok:cmd" when delivered shell-side, otherwise
    // a reason ("no-session", "error:...") and the app falls back to
    // AudioManager.dispatchMediaKeyEvent.
    String mediaKey(String pkg, int keyCode) = 10;
    void destroy() = 16777114;
}
