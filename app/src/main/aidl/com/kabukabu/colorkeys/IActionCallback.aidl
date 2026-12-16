package com.kabukabu.colorkeys;
interface IActionCallback {
    void onTrigger(String triggerId, boolean handledInShell);
    void onLearned(String target, int code);
}
