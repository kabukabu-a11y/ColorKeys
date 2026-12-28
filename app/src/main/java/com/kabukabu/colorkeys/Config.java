package com.kabukabu.colorkeys;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared settings + trigger/action catalogue. */
final class Config {
    private Config() {}
    private static final Pattern PKG_PATTERN =
            Pattern.compile("^(?!.*\\.\\.)[A-Za-z0-9._]+$");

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
        {"snap_triple", "アクションボタン 3回押し", "snap"},
        {"snap_long", "アクションボタン 長押し", "snap"},
        {"camera_single", "カメラコントロール 1回押し", "camera"},
        {"camera_double", "カメラコントロール 2回押し", "camera"},
        {"camera_long", "カメラコントロール 長押し", "camera"},
        {"camera_slide_up", "カメラコントロール スライド上（725）", "camera"},
        {"camera_slide_down", "カメラコントロール スライド下（726）", "camera"},
        {"camera_half", "カメラコントロール 半押し（720）", "camera"},
        {"power_double", "電源 2回押し", "power"},
        {"power_triple", "電源 3回押し", "power"},
        {"power_long", "電源 長押し", "power"},
        {"vol_up_long", "音量＋ 長押し", "volume"},
        {"vol_up_double", "音量＋ 2回押し", "volume"},
        {"vol_down_long", "音量− 長押し", "volume"},
        {"vol_down_double", "音量− 2回押し", "volume"},
        {"chord_snap_vol_up", "同時押し アクションボタン＋音量＋", "chord"},
        {"chord_snap_vol_down", "同時押し アクションボタン＋音量−", "chord"},
        {"chord_vol_up_camera", "同時押し 音量＋＋カメラコントロール", "chord"},
        {"chord_vol_down_camera", "同時押し 音量−＋カメラコントロール", "chord"},
        {"chord_power_vol_up", "同時押し 電源＋音量＋", "chord"},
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
        {"seek_forward", "10秒送り（早送りキー）"},
        {"seek_back", "10秒戻し（巻き戻しキー）"},
        {"volume_up", "音量を上げる"},
        {"volume_down", "音量を下げる"},
        {"brightness_up", "明るさを上げる（自動明るさOFF時のみ）"},
        {"brightness_down", "明るさを下げる（自動明るさOFF時のみ）"},
        {"zoom_in", "ズームイン（キー送信）"},
        {"zoom_out", "ズームアウト（キー送信）"},
        {"screen_record", "画面録画 開始/停止"},
        {"wifi_toggle", "Wi-Fi オン/オフ"},
        {"bluetooth_toggle", "Bluetooth オン/オフ"},
        {"lock", "画面ロック"},
        {"power_menu", "電源メニューを表示"},
        {"app", "指定アプリを開く"},
        {"url", "URL / ディープリンクを開く"},
        {"shell_cmd", "シェルコマンドを実行"},
        {"intent", "Intent URIを開く"},
        {"shortcut", "アプリのショートカットを開く"},
        {"wallet", "Googleウォレットを開く"},
        {"app_split", "指定アプリを分割画面で開く"},
        {"app_freeform", "指定アプリをフローティングで開く"},
        {"keep_awake", "画面常時点灯 切替"},
        {"nfc_toggle", "NFC オン/オフ"},
        {"hotspot_toggle", "テザリング（Wi-Fiホットスポット）オン/オフ"},
        {"camera_video", "カメラを動画モードで開く"},
        {"camera_selfie", "カメラを自撮り（前面）で開く"},
        {"lens", "Googleレンズ / QRスキャナを開く"},
        {"paste_clipboard", "クリップボードを貼り付け"},
        {"torch_strength", "懐中電灯の明るさを切替"},
        {"macro", "マクロ（最大3アクション連続実行）"},
    };

    static final String[] HAPTIC_STYLES = {
        "標準（シングル）",
        "軽快クリック（シャープ）",
        "ダブルパルス（2回振動）",
        "強め（ロング）",
    };

    static String actionLabel(String id) {
        for (String[] a : ACTIONS) if (a[0].equals(id)) return I18n.t(a[1]);
        return id;
    }

    static String defaultAction(String trigger) {
        switch (trigger) {
            case "nav_hold": return "cts";
            case "power_double": return "cts";
            case "power_long": return "gemini";
            case "snap_single": return "sound_cycle";
            case "camera_single": return "camera";
            case "camera_slide_up": return "volume_up";
            case "camera_slide_down": return "volume_down";
            // v0.5.0: chord default is the power menu (the recommended
            // pairing). Only the default changes; a saved assignment
            // for this trigger is never overwritten.
            case "chord_power_vol_up": return "power_menu";
            default: return "none";
        }
    }

    static String action(Context c, String trigger) {
        return prefs(c).getString("action_" + trigger, defaultAction(c, trigger));
    }

    /** Per-OS default assignment (v0.6.0): triggers that do not exist
     *  on the profile (snap/camera off ColorOS) default to none;
     *  saved assignments are never overwritten. */
    static String defaultAction(Context c, String trigger) {
        String os = OsProfile.current(c);
        if ((trigger.startsWith("snap_") || trigger.startsWith("camera_")
                || trigger.startsWith("chord_snap")
                || trigger.contains("_camera"))
                && !OsProfile.cameraControl(os)) {
            return "none";
        }
        return defaultAction(trigger);
    }

    static String connectionMode(Context c) {
        String v = prefs(c).getString("connectionMode", "shizuku");
        return ("root".equals(v) || "wireless".equals(v)) ? v : "shizuku";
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

    /** Per-trigger free-text parameter for shell_cmd / intent /
     *  shortcut actions (keys shell_<trigger> etc.). */
    static String triggerString(Context c, String kind, String trigger) {
        String v = prefs(c).getString(kind + "_" + trigger, "");
        return v == null ? "" : v;
    }

    // ---- per-app / per-context action overrides (v0.4.0) ----
    // appOverrides:     {"<pkg>": {"<trigger>": "<action>"}}
    // contextOverrides: {"landscape"|"screen_off"|"charging"|
    //                    "time_range"|"bluetooth"|"wifi":
    //                    {"<trigger>": "<action>"}}
    // A missing entry means "follow the default"; an explicit "none"
    // disables the trigger in that app/context. Resolution order is
    // app > screen_off > landscape > time_range > bluetooth > wifi
    // > charging > default and happens shell-side in KeyService.doFire.
    static final String[][] CONTEXTS = {
        {"landscape", "横向きのとき"},
        {"screen_off", "画面OFFのとき"},
        {"charging", "充電中のとき"},
        {"time_range", "時刻帯のとき"},
        {"bluetooth", "Bluetooth接続中のとき"},
        {"wifi", "Wi-Fi接続中のとき"},
    };

    static boolean isTrigger(String id) {
        for (String[] t : TRIGGERS) if (t[0].equals(id)) return true;
        return false;
    }

    static boolean isContext(String id) {
        for (String[] t : CONTEXTS) if (t[0].equals(id)) return true;
        return false;
    }

    static JSONObject overridesJson(Context c, String key) {
        try {
            return new JSONObject(prefs(c).getString(key, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Sets (action != null) or removes (action == null = inherit)
     *  one override entry. */
    static void setOverride(Context c, String prefKey, String outerKey,
                            String trigger, String action) {
        JSONObject root = overridesJson(c, prefKey);
        try {
            JSONObject inner = root.optJSONObject(outerKey);
            if (inner == null) inner = new JSONObject();
            if (action == null) inner.remove(trigger);
            else inner.put(trigger, action);
            if (inner.length() == 0) root.remove(outerKey);
            else root.put(outerKey, inner);
        } catch (Exception ignored) {}
        prefs(c).edit().putString(prefKey, root.toString()).apply();
    }

    /** Validates an imported overrides JSON string; returns the
     *  cleaned JSON string or null to drop it. */
    private static String sanitizeOverrides(Object v, boolean appKind) {
        if (!(v instanceof String)) return null;
        try {
            JSONObject in = new JSONObject((String) v);
            JSONObject out = new JSONObject();
            java.util.Iterator<String> outer = in.keys();
            while (outer.hasNext()) {
                String ok = outer.next();
                if (appKind) {
                    if (!PKG_PATTERN.matcher(ok).matches()) continue;
                } else if (!isContext(ok)) {
                    continue;
                }
                JSONObject innerIn = in.optJSONObject(ok);
                if (innerIn == null) continue;
                JSONObject innerOut = new JSONObject();
                java.util.Iterator<String> inner = innerIn.keys();
                while (inner.hasNext()) {
                    String trig = inner.next();
                    String act = innerIn.optString(trig, "");
                    if (isTrigger(trig) && isAction(act)) {
                        innerOut.put(trig, act);
                    }
                }
                if (innerOut.length() > 0) out.put(ok, innerOut);
            }
            return out.toString();
        } catch (Exception e) {
            return null;
        }
    }

    // ---- macros (v0.4.4) ----
    // macro_<trigger>: {"steps":[{"a":"<action>","d":<delayMsAfter>}]}
    // Up to 3 steps; a step action is never "macro" itself. Parameter
    // actions (app/url/shell/...) share the trigger's own parameters.
    static final int[] MACRO_DELAYS = {0, 300, 1000};

    /** Returns up to 3 {action, delayMsAfter} pairs (possibly empty). */
    static String[][] macroSteps(Context c, String trigger) {
        return parseMacro(prefs(c).getString("macro_" + trigger, ""));
    }

    static String[][] parseMacro(String raw) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        if (raw == null || raw.isEmpty()) return new String[0][];
        try {
            JSONArray steps = new JSONObject(raw).optJSONArray("steps");
            if (steps == null) return new String[0][];
            for (int i = 0; i < steps.length() && out.size() < 3; i++) {
                JSONObject st = steps.optJSONObject(i);
                if (st == null) continue;
                String a = st.optString("a", "none");
                if (!isAction(a) || "macro".equals(a) || "none".equals(a)) continue;
                int d = st.optInt("d", 0);
                int best = 0;
                for (int cand : MACRO_DELAYS) {
                    if (Math.abs(cand - d) < Math.abs(best - d)) best = cand;
                }
                out.add(new String[]{a, String.valueOf(best)});
            }
        } catch (Exception ignored) {}
        return out.toArray(new String[0][]);
    }

    static void setMacroSteps(Context c, String trigger, String[][] steps) {
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (String[] st : steps) {
                if (st == null || st.length < 2) continue;
                JSONObject o = new JSONObject();
                o.put("a", st[0]);
                o.put("d", Integer.parseInt(st[1]));
                arr.put(o);
            }
            root.put("steps", arr);
            prefs(c).edit().putString("macro_" + trigger, root.toString()).apply();
        } catch (Exception ignored) {}
    }

    private static String sanitizeMacro(Object v) {
        if (!(v instanceof String)) return null;
        String[][] steps = parseMacro((String) v);
        try {
            JSONObject root = new JSONObject();
            JSONArray arr = new JSONArray();
            for (String[] st : steps) {
                JSONObject o = new JSONObject();
                o.put("a", st[0]);
                o.put("d", Integer.parseInt(st[1]));
                arr.put(o);
            }
            root.put("steps", arr);
            return root.toString();
        } catch (Exception e) {
            return null;
        }
    }

    static int timeStartMin(Context c) {
        return prefs(c).getInt("contextTimeStartMin", 22 * 60);
    }

    static int timeEndMin(Context c) {
        return prefs(c).getInt("contextTimeEndMin", 7 * 60);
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
            case "navHoldRampDelayMs": return clampNum(v, 0, 500);
            case "longMs": return clampNum(v, 300, 1000);
            case "doubleMs": return clampNum(v, 200, 600);
            case "navDoubleMs": return clampNum(v, 200, 800);
            case "cooldownMs": return clampNum(v, 0, 1500);
            case "vibrateMs": return clampNum(v, 10, 150);
            case "hapticStyle": return clampNum(v, 0, HAPTIC_STYLES.length - 1);
            case "vibrate":
            case "autoStart":
            case "pocketGuard":
            case "feedbackToast":
            case "islandFeedback":
            case "pausedAll":
            case "screenOffKeys": return v instanceof Boolean ? v : null;
            case "customAppPkg":
            case "customAppLabel": return v instanceof String ? v : null;
            case "osProfile":
                return ("auto".equals(v) || OsProfile.COLOROS.equals(v)
                        || OsProfile.ORIGINOS.equals(v)
                        || OsProfile.HYPEROS.equals(v)
                        || OsProfile.GENERIC.equals(v)) ? v : null;
            case "connectionMode":
                return ("shizuku".equals(v) || "root".equals(v)
                        || "wireless".equals(v)) ? v : null;
            case "setupDone":
                return v instanceof Boolean ? v : null;
            case "language":
                return ("system".equals(v) || "ja".equals(v) || "en".equals(v)) ? v : null;
            case "mediaTargetPkg":
            case "mediaTargetLabel": return v instanceof String ? v : null;
            case "contextTimeStartMin":
            case "contextTimeEndMin": return clampNum(v, 0, 1439);
            case "disableCnWallet":
            case "keepAwakeOn":
            case "ctsNavBarOnly": return v instanceof Boolean ? v : null;
            case "navBandDepthScale": return clampNum(v, 50, 250);
            case "navBandWidthPct": return clampNum(v, 20, 100);
            case "navBandOffsetPct": return clampNum(v, -30, 30);
            case "keepAwakeOrigTimeout": return clampNum(v, 0, Integer.MAX_VALUE);
            case "appOverrides": return sanitizeOverrides(v, true);
            case "contextOverrides": return sanitizeOverrides(v, false);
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
            if (key.equals("macro_" + t[0])) return sanitizeMacro(v);
            if (key.equals("appPkg_" + t[0])
                    || key.equals("appLabel_" + t[0])
                    || key.equals("url_" + t[0])
                    || key.equals("shell_" + t[0])
                    || key.equals("intent_" + t[0])
                    || key.equals("shortcut_" + t[0])) {
                return v instanceof String ? v : null;
            }
        }
        return null;
    }

    private static Object clampNum(Object v, int lo, int hi) {
        if (!(v instanceof Number)) return null;
        double d = ((Number) v).doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) return null;
        return Integer.valueOf((int) Math.max(lo, Math.min(hi, d)));
    }

    static String triggerLabel(String trigger) {
        for (String[] t : TRIGGERS) if (t[0].equals(trigger)) return I18n.t(t[1]);
        return trigger;
    }

    static String contextLabel(String context) {
        for (String[] t : CONTEXTS) if (t[0].equals(context)) return I18n.t(t[1]);
        return context;
    }

    static String[] hapticStyleLabels() {
        String[] out = new String[HAPTIC_STYLES.length];
        for (int i = 0; i < HAPTIC_STYLES.length; i++) out[i] = I18n.t(HAPTIC_STYLES[i]);
        return out;
    }

    private static JSONObject stripDisabled(Context c, String prefKey) {
        JSONObject root = overridesJson(c, prefKey);
        JSONObject out = new JSONObject();
        try {
            java.util.Iterator<String> outer = root.keys();
            while (outer.hasNext()) {
                String ok = outer.next();
                JSONObject inner = root.optJSONObject(ok);
                if (inner == null) continue;
                JSONObject kept = new JSONObject();
                java.util.Iterator<String> it = inner.keys();
                while (it.hasNext()) {
                    String trig = it.next();
                    // isTrigger drops leftovers of removed triggers
                    // (power_single, removed in v0.5.0) from old settings.
                    if (isTrigger(trig) && enabled(c, trig)) {
                        kept.put(trig, inner.optString(trig, "none"));
                    }
                }
                if (kept.length() > 0) out.put(ok, kept);
            }
        } catch (Exception ignored) {}
        return out;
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
            o.put("navDoubleMs", p.getInt("navDoubleMs", 350));
            o.put("pausedAll", p.getBoolean("pausedAll", false));
            // Nav-bar detection band adjustment (v0.5.0). Defaults
            // (100 / 60 / 0) reproduce the pre-v0.5.0 fixed band.
            o.put("navBandDepthScale", p.getInt("navBandDepthScale", 100));
            o.put("navBandWidthPct", p.getInt("navBandWidthPct", 60));
            o.put("navBandOffsetPct", p.getInt("navBandOffsetPct", 0));
            // Circle to Search from the nav bar only while the nav
            // bar is visible (default on since v0.5.0; see README).
            o.put("ctsNavBarOnly", p.getBoolean("ctsNavBarOnly", true));
            // OS profile (v0.6.0): shell side gates the CN wallet
            // guard / camera grab on this.
            o.put("osProfile", OsProfile.current(c));
            // Tri-state: only send a value once the user has touched
            // the toggle, so a fresh install never enables/disables
            // the CN wallet packages on its own.
            if (p.contains("disableCnWallet")) {
                o.put("disableCnWallet", p.getBoolean("disableCnWallet", false));
            } else {
                o.put("disableCnWallet", JSONObject.NULL);
            }
            I18n.init(c);
            o.put("english", I18n.isEnglish());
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
            // Overrides of a disabled trigger are dropped here so the
            // trigger's on/off switch always wins shell-side.
            o.put("appOverrides", stripDisabled(c, "appOverrides"));
            o.put("contextOverrides", stripDisabled(c, "contextOverrides"));
            o.put("timeStartMin", timeStartMin(c));
            o.put("timeEndMin", timeEndMin(c));
            // Macro step actions per trigger, so the shell side knows
            // e.g. that a macro contains "camera" (grab / wallet guard).
            JSONObject macros = new JSONObject();
            for (String[] t : TRIGGERS) {
                if (!enabled(c, t[0])) continue;
                String[][] steps = macroSteps(c, t[0]);
                if (steps.length == 0) continue;
                JSONArray arr = new JSONArray();
                for (String[] st : steps) arr.put(st[0]);
                macros.put(t[0], arr);
            }
            o.put("macros", macros);
            // Per-trigger target package for app / app_split /
            // app_freeform, so the shell side can tell a wallet target
            // apart and re-front the intended app if the ColorOS
            // wallet races in front of it (power double/triple press).
            JSONObject appPkgs = new JSONObject();
            JSONObject appComponents = new JSONObject();
            for (String[] t : TRIGGERS) {
                if (!enabled(c, t[0])) continue;
                String pkg = appPkg(c, t[0]);
                if (pkg.isEmpty()) continue;
                appPkgs.put(t[0], pkg);
                try {
                    android.content.Intent li = c.getPackageManager()
                            .getLaunchIntentForPackage(pkg);
                    if (li != null && li.getComponent() != null) {
                        appComponents.put(t[0],
                                li.getComponent().flattenToString());
                    }
                } catch (Exception ignored) {}
            }
            o.put("appPkgs", appPkgs);
            o.put("appComponents", appComponents);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
