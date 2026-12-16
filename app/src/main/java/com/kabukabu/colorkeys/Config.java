package com.kabukabu.colorkeys;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

/** Shared settings + trigger/action catalogue. */
final class Config {
    private Config() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("colorkeys", Context.MODE_PRIVATE);
    }

    // Trigger ids, in UI order. Hardware keys get single/double/long.
    static final String[][] TRIGGERS = {
        {"nav_hold", "ナビバー長押し"},
        {"nav_double", "ナビバー 2回押し"},
        {"power_single", "電源 1回押し"},
        {"power_double", "電源 2回押し"},
        {"power_long", "電源 長押し"},
        {"snap_single", "アクションボタン 1回押し"},
        {"snap_double", "アクションボタン 2回押し"},
        {"snap_long", "アクションボタン 長押し"},
        {"camera_single", "カメラコントロール 1回押し"},
        {"camera_double", "カメラコントロール 2回押し"},
        {"camera_long", "カメラコントロール 長押し"},
    };

    static final String[][] ACTIONS = {
        {"none", "なし"},
        {"cts", "かこって検索"},
        {"gemini", "Gemini"},
        {"camera", "カメラを開く"},
        {"flashlight", "ライト切替"},
        {"screenshot", "スクリーンショット"},
        {"home", "ホーム"},
        {"recents", "最近のアプリ"},
        {"notifications", "通知を開く"},
        {"qs", "クイック設定を開く"},
        {"media", "再生 / 一時停止"},
        {"next", "次の曲"},
        {"lock", "画面ロック"},
        {"app", "指定アプリを開く"},
    };

    static String actionLabel(String id) {
        for (String[] a : ACTIONS) if (a[0].equals(id)) return a[1];
        return id;
    }

    static String defaultAction(String trigger) {
        switch (trigger) {
            case "nav_hold": return "cts";
            case "power_double": return "cts";
            case "power_long": return "gemini";
            case "snap_single": return "cts";
            case "camera_single": return "camera";
            default: return "none";
        }
    }

    static String action(Context c, String trigger) {
        return prefs(c).getString("action_" + trigger, defaultAction(trigger));
    }

    /** JSON pushed to the shell-side service. */
    static String toJson(Context c) {
        SharedPreferences p = prefs(c);
        try {
            JSONObject o = new JSONObject();
            o.put("codeSnap", p.getInt("codeSnap", 735));
            o.put("codeCamera", p.getInt("codeCamera", 212));
            o.put("navHoldMs", p.getInt("navHoldMs", 350));
            o.put("longMs", p.getInt("longMs", 500));
            o.put("doubleMs", p.getInt("doubleMs", 350));
            JSONObject acts = new JSONObject();
            for (String[] t : TRIGGERS) acts.put(t[0], action(c, t[0]));
            o.put("actions", acts);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
