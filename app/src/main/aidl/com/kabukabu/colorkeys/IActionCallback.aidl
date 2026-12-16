package com.kabukabu.colorkeys;
// oneway: the shell service must never wait on the app (it calls this
// from its trigger thread right before launching the camera).
oneway interface IActionCallback {
    // actionId is the action resolved shell-side (per-app / per-context
    // overrides already applied), so the app executes exactly that.
    void onTrigger(String triggerId, String actionId, boolean handledInShell);
    void onLearned(String target, int code);
}
