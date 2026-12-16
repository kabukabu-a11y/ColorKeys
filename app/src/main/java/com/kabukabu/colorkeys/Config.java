package com.kabukabu.colorkeys;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared settings + trigger/action catalogue. */
final class Config {
    private Config() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("colorkeys", Context.MODE_PRIVATE);
    }

    static final int DEFAULT_CODE_SNAP = 735;
    // Quick Button / camera-control key code on the target device
    // (verified on device; the old placeholder 212 never fired).
    static final int DEFAULT_CODE_CAMERA = 722;

    static int codeCamera(Context c) {
        SharedPreferences p = prefs(c);
        int v = p.getInt("codeCamera", DEFAULT_CODE_CAMERA);
        if (v == 212 || v == 720 || v == 725 || v == 726 || v == 727) {
            // 212 was an unverified placeholder shipped up to v0.3.2.
            // 720/725/726/727 are the camera control's touch / light-touch
            // / slide codes, which learning could record before the press
            // code (they fire the trigger on a mere touch or swipe).
            // Migrate stored copies to the real press code.
            v = DEFAULT_CODE_CAMERA;
            p.edit().putInt("codeCamera", v).apply();
        }
        return v;
    }

    // Trigger ids, in UI order. Each entry: {id, label, category}
    static final String[][] TRIGGERS = {
        {"nav_hold", "ナビバー長押し", "nav"},
        {"nav_double", "ナビバー 2回押し", "nav"},
        {"snap_single", "アクションボタン 1回押し", "snap"},
        {"snap_double", "アクションボタン 2回押し", "snap"},
        {"snap_long", "アクションボタン 長押し", "snap"},
        {"camera_single", "カメラコントロール 1回押し", "camera"},
        {"camera_double", "カメラコントロール 2回押し", "camera"},
        {"camera_long", "カメラコントロール 長押し", "camera"},
        {"power_single", "電源 1回押し", "power"},
        {"power_double", "電源 2回押し", "power"},
        {"power_long", "電源 長押し", "power"},
        {"vol_up_long", "音量＋ 長押し", "volume"},
        {"vol_up_double", "音量＋ 2回押し", "volume"},
        {"vol_down_long", "音量− 長押し", "volume"},
        {"vol_down_double", "音量− 2回押し", "volume"},
    };

    static final String[][] ACTIONS = {
        {"none", "なし"},
        {"cts", "かこって検索"},
        {"gemini", "Gemini"},
        {"sound_cycle", "マナーモード切替（通常/バイブ/サイレント）"},
        {"dnd_toggle", "おやすみモード切替"},
        {"flashlight", "ライト切替"},
        {"camera", "カメラを開く"},
        {"screenshot", "スクリーンショット"},
        {"volume_panel", "音量パネルを表示"},
        {"rotate_toggle", "画面回転ロック切替"},
        {"last_app", "直前のアプリに切替"},
        {"notifications", "通知を開く"},
        {"qs", "クイック設定を開く"},
        {"home", "ホーム"},
        {"recents", "最近のアプリ"},
        {"media", "再生 / 一時停止"},
        {"next", "次の曲"},
        {"prev", "前の曲"},
        {"media_stop", "メディア停止"},
        {"lock", "画面ロック"},
        {"app", "指定アプリを開く"},
        {"url", "URL / ディープリンクを開く"},
    };

    static final String[] HAPTIC_STYLES = {
        "標準（シングル）",
        "軽快クリック（シャープ）",
        "ダブルパルス（2回振動）",
        "強め（ロング）",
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
            case "snap_single": return "sound_cycle";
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

    static String triggerUrl(Context c, String trigger) {
        String u = prefs(c).getString("url_" + trigger, "");
        return u == null ? "" : u;
    }

    static Set<String> excludedPackages(Context c) {
        String raw = prefs(c).getString("excludedPkgs", "[]");
        if (raw == null || raw.isEmpty()) return Collections.emptySet();
        try {
            JSONArray arr = new JSONArray(raw);
            Set<String> set = new LinkedHashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "");
                if (!p.isEmpty()) set.add(p);
            }
            return set;
        } catch (Exception e) {
            return Collections.emptySet();
        }
    }

    static void setExcludedPackages(Context c, Set<String> pkgs) {
        JSONArray arr = new JSONArray();
        for (String p : pkgs) if (p != null && !p.isEmpty()) arr.put(p);
        prefs(c).edit().putString("excludedPkgs", arr.toString()).apply();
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
            case "hapticStyle": return clampNum(v, 0, HAPTIC_STYLES.length - 1);
            case "vibrate":
            case "autoStart":
            case "pocketGuard":
            case "screenOffKeys": return v instanceof Boolean ? v : null;
            case "customAppPkg":
            case "customAppLabel": return v instanceof String ? v : null;
            case "excludedPkgs": {
                if (!(v instanceof String)) return null;
                try {
                    JSONArray in = new JSONArray((String) v);
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < in.length(); i++) {
                        Object e = in.opt(i);
                        if (e instanceof String && !((String) e).isEmpty()) out.put(e);
                    }
                    return out.toString();
                } catch (Exception e) {
                    return null;
                }
            }
            default: break;
        }
        for (String[] t : TRIGGERS) {
            if (key.equals("enabled_" + t[0])) return v instanceof Boolean ? v : null;
            if (key.equals("action_" + t[0])) {
                return (v instanceof String && isAction((String) v)) ? v : null;
            }
            if (key.equals("appPkg_" + t[0])
                    || key.equals("appLabel_" + t[0])
                    || key.equals("url_" + t[0])) {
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
            o.put("codeSnap", p.getInt("codeSnap", DEFAULT_CODE_SNAP));
            o.put("codeCamera", codeCamera(c));
            o.put("navHoldMs", p.getInt("navHoldMs", 350));
            o.put("longMs", p.getInt("longMs", 500));
            o.put("doubleMs", p.getInt("doubleMs", 350));
            o.put("cooldownMs", p.getInt("cooldownMs", 0));
            o.put("screenOffKeys", p.getBoolean("screenOffKeys", true));
            try {
                o.put("excludedPkgs", new JSONArray(p.getString("excludedPkgs", "[]")));
            } catch (Exception e) {
                o.put("excludedPkgs", new JSONArray());
            }
            JSONObject acts = new JSONObject();
            for (String[] t : TRIGGERS) {
                acts.put(t[0], enabled(c, t[0]) ? action(c, t[0]) : "none");
            }
            o.put("actions", acts);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
