package com.kabukabu.colorkeys;
// oneway: the shell service must never wait on the app (it calls this
// from its trigger thread right before launching the camera).
oneway interface IActionCallback {
    void onTrigger(String triggerId, boolean handledInShell);
    void onLearned(String target, int code);
}
