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
        {"prev", "前の曲"},
        {"media_stop", "メディア停止"},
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

    static boolean enabled(Context c, String trigger) {
        return prefs(c).getBoolean("enabled_" + trigger, true);
    }

    /** Per-trigger app for the "app" action, falling back to the old
     *  single global choice (customAppPkg) from v0.1.x. */
    static String appPkg(Context c, String trigger) {
        String pkg = prefs(c).getString("appPkg_" + trigger, "");
        if (pkg == null || pkg.isEmpty()) {
            pkg = prefs(c).getString("customAppPkg", "");
        }
        return pkg == null ? "" : pkg;
    }

    static String appLabel(Context c, String trigger) {
        String label = prefs(c).getString("appLabel_" + trigger, "");
        if (label == null || label.isEmpty()) {
            label = prefs(c).getString("customAppLabel", "");
        }
        return label == null ? "" : label;
    }

    static boolean isAction(String id) {
        for (String[] a : ACTIONS) if (a[0].equals(id)) return true;
        return false;
    }

    /**
     * Validates one imported setting. Returns the value to store (numbers
     * clamped to the UI ranges, as Integer) or null to drop the key.
     */
    static Object sanitizeImported(String key, Object v) {
        switch (key) {
            case "codeSnap":
            case "codeCamera": return clampNum(v, 1, 0x2ff);
            case "navHoldMs": return clampNum(v, 200, 800);
            case "longMs": return clampNum(v, 300, 1000);
            case "doubleMs": return clampNum(v, 200, 600);
            case "cooldownMs": return clampNum(v, 0, 1500);
            case "vibrateMs": return clampNum(v, 10, 150);
            case "vibrate":
            case "autoStart": return v instanceof Boolean ? v : null;
            case "customAppPkg":
            case "customAppLabel": return v instanceof String ? v : null;
            default: break;
        }
        for (String[] t : TRIGGERS) {
            if (key.equals("enabled_" + t[0])) return v instanceof Boolean ? v : null;
            if (key.equals("action_" + t[0])) {
                return (v instanceof String && isAction((String) v)) ? v : null;
            }
            if (key.equals("appPkg_" + t[0]) || key.equals("appLabel_" + t[0])) {
                return v instanceof String ? v : null;
            }
        }
        return null;
    }

    private static Object clampNum(Object v, int lo, int hi) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d)) return null;
        return Integer.valueOf((int) Math.max(lo, Math.min(hi, d)));
    }

    static String triggerLabel(String trigger) {
        for (String[] t : TRIGGERS) if (t[0].equals(trigger)) return t[1];
        return trigger;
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
            o.put("cooldownMs", p.getInt("cooldownMs", 0));
            JSONObject acts = new JSONObject();
            for (String[] t : TRIGGERS) {
                // Disabled triggers are sent as "none" so the shell-side
                // double/single disambiguation stays correct too.
                acts.put(t[0], enabled(c, t[0]) ? action(c, t[0]) : "none");
            }
            o.put("actions", acts);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
