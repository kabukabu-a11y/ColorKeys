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
            boolean charging, boolean keyguardLocked) = 8;
    void log(String msg) = 9;
    void destroy() = 16777114;
}
