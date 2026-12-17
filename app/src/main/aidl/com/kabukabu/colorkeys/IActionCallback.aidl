package com.kabukabu.colorkeys;
// oneway: the shell service must never wait on the app (it calls this
// from its trigger thread right before launching the camera).
oneway interface IActionCallback {
    // actionId is the action resolved shell-side (per-app / per-context
    // overrides already applied), so the app executes exactly that.
    void onTrigger(String triggerId, String actionId, boolean handledInShell);
    void onLearned(String target, int code);
    // Realtime diagnostics event viewer (v0.5.0): one formatted line
    // per raw key / nav-bar judgement, for code investigation on
    // unsupported devices.
    void onKeyEvent(String line);
    // Circle to Search hold ramp (v0.5.0): start=true when a hold
    // that will fire CTS begins (durationMs = time until it fires),
    // start=false when it fires or is cancelled.
    void onHoldRamp(String triggerId, boolean start, int durationMs);
}
