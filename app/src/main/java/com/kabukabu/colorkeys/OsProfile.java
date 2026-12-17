package com.kabukabu.colorkeys;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * OS profile (v0.6.0): ColorOS / OriginOS / HyperOS differences in one
 * place -- wallet guard, camera-control / snap-key availability,
 * autostart guidance screens, and per-OS default assignments.
 *
 * Detection is best-effort from Build fields + ROM system properties;
 * the user can override from the header badge. Anything not verified
 * on a real device is a candidate list tried in order with an
 * app-details fallback, never a hard assumption.
 */
final class OsProfile {
    private OsProfile() {}

    static final String COLOROS = "coloros";
    static final String ORIGINOS = "originos";
    static final String HYPEROS = "hyperos";
    static final String GENERIC = "generic";

    static final String[] IDS = {COLOROS, ORIGINOS, HYPEROS, GENERIC};

    static String label(String id) {
        switch (id) {
            case COLOROS: return "ColorOS";
            case ORIGINOS: return "OriginOS";
            case HYPEROS: return "HyperOS";
            default: return I18n.t("その他");
        }
    }

    private static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object v = get.invoke(null, key, "");
            return v == null ? "" : v.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Best-effort ROM detection for the initial setup auto-select. */
    static String detect() {
        String mfr = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        // ROM version properties first (more specific than brand).
        if (!prop("ro.build.version.oplusrom").isEmpty()
                || !prop("ro.oplus.version").isEmpty()
                || !prop("ro.build.version.realmeui").isEmpty()) return COLOROS;
        if (!prop("ro.mi.os.version.name").isEmpty()
                || !prop("ro.miui.ui.version.name").isEmpty()) return HYPEROS;
        if (!prop("ro.vivo.os.version").isEmpty()
                || !prop("ro.vivo.rom.version").isEmpty()
                || !prop("ro.build.version.bbk").isEmpty()) return ORIGINOS;
        if (mfr.contains("oppo") || mfr.contains("oneplus")
                || mfr.contains("realme")) return COLOROS;
        if (mfr.contains("vivo") || mfr.contains("iqoo")) return ORIGINOS;
        if (mfr.contains("xiaomi") || mfr.contains("redmi")
                || mfr.contains("poco")) return HYPEROS;
        return GENERIC;
    }

    /** Effective profile: manual override wins, else detected. */
    static String current(Context c) {
        String v = Config.prefs(c).getString("osProfile", "auto");
        if (v == null || "auto".equals(v)) return detect();
        for (String id : IDS) if (id.equals(v)) return v;
        return detect();
    }

    static boolean isManual(Context c) {
        String v = Config.prefs(c).getString("osProfile", "auto");
        return v != null && !"auto".equals(v);
    }

    // ---- feature availability per profile ----

    /**
     * CN wallet packages that race power double/triple press, per OS.
     * All three ROMs open their wallet on power double press:
     * ColorOS com.finshell.wallet ("双击电源键打开刷卡" in the wallet
     * app, verified on the user's Find X9 Ultra); OriginOS
     * com.vivo.wallet (vivo钱包 "双击电源键快捷刷卡", wallet-app
     * setting, public sources 2026-12-17, not verified on-device);
     * HyperOS com.mipay.wallet (小米钱包/Mi Pay, system shortcut
     * "double_click_power_key=mi_pay") plus com.xiaomi.pass
     * (小米卡包, the card-pack UI on some builds; candidate only).
     * The NFC/eSE service packages (e.g. com.miui.tsmclient) are
     * deliberately NOT listed: force-stopping or disabling those
     * would break NFC payment itself, not just the wallet UI.
     */
    static String[] walletPkgs(String os) {
        switch (os) {
            case COLOROS: return new String[]{"com.finshell.wallet"};
            case ORIGINOS: return new String[]{"com.vivo.wallet"};
            case HYPEROS: return new String[]{
                    "com.mipay.wallet", "com.xiaomi.pass"};
            default: return new String[0];
        }
    }

    /** CN wallet race guard applies wherever a wallet candidate exists. */
    static boolean walletGuard(String os) { return walletPkgs(os).length > 0; }

    static boolean isWalletCandidate(String os, String pkg) {
        for (String w : walletPkgs(os)) if (w.equals(pkg)) return true;
        return false;
    }

    /** Spruce camera-control codes 720-728: OPPO/OnePlus hardware. */
    static boolean cameraControl(String os) { return COLOROS.equals(os); }

    /** Snap / action button (735): ColorOS devices; other OSes get a
     *  learnable custom-key slot instead (code filled in by the user
     *  once they identify their device-specific key). */
    static boolean snapKey(String os) { return COLOROS.equals(os); }

    /** Whether a trigger category should be shown for this profile. */
    static boolean triggerVisible(String os, String category) {
        if ("camera".equals(category)) return cameraControl(os);
        if ("snap".equals(category) || "chord".equals(category)) {
            // Chords involving snap/camera hide with them; the
            // power+vol-up chord is handled by trigger id below.
            return snapKey(os);
        }
        return true;
    }

    static boolean triggerVisible(String os, String triggerId, String category) {
        if ("chord_power_vol_up".equals(triggerId)) return true;
        return triggerVisible(os, category);
    }

    // ---- autostart guidance ----

    /**
     * Candidate autostart-management screens per OS, tried in order.
     * None of the OriginOS/HyperOS entries is verified on-device yet
     * (2026-12-17, no device available); they are the widely reported
     * components, and openAutostart() falls back to app details.
     * vivo candidates: com.vivo.permissionmanager BgStartUpManagerActivity,
     * com.iqoo.secure AddWhiteListActivity / BgStartUpManager.
     * Xiaomi candidates: com.miui.securitycenter
     * AutoStartManagementActivity (MIUI/HyperOS), plus the newer
     * permission-manager path. State cannot be read or set
     * programmatically on any of these ROMs (no public API; MIUI's
     * OP_AUTO_START app-op is hidden and version-dependent), so this
     * is guidance only. Shell-side key candidates to probe later via
     * adb (read-only): vivo "oost_settings_force_app_auto_start"
     * (unverified), Xiaomi app-op OP_AUTO_START.
     */
    static ComponentName[] autostartCandidates(String os) {
        switch (os) {
            case ORIGINOS:
                return new ComponentName[]{
                    new ComponentName("com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    new ComponentName("com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    new ComponentName("com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                };
            case HYPEROS:
                return new ComponentName[]{
                    new ComponentName("com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                    new ComponentName("com.miui.securitycenter",
                        "com.miui.securitycenter.permission.autostart.AutoStartManagementActivity"),
                };
            case COLOROS:
                return new ComponentName[]{
                    new ComponentName("com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                    new ComponentName("com.coloros.safecenter",
                        "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                    new ComponentName("com.oppo.safe",
                        "com.oppo.safe.permission.startup.StartupAppListActivity"),
                };
            default:
                return new ComponentName[0];
        }
    }

    /** Opens the first resolvable autostart screen; false = fallback. */
    static boolean openAutostart(Context c, String os) {
        for (ComponentName cn : autostartCandidates(os)) {
            try {
                Intent i = new Intent().setComponent(cn)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (c.getPackageManager().resolveActivity(i, 0) != null) {
                    c.startActivity(i);
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", c.getPackageName(), null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable ignored) {}
        return false;
    }

    static String autostartHint(String os) {
        switch (os) {
            case ORIGINOS:
                return I18n.t("設定 → アプリ → 自動起動 で ColorKeys を許可してね（OriginOSは状態を読み取れないので手動確認）");
            case HYPEROS:
                return I18n.t("セキュリティ → 権限 → 自動起動 で ColorKeys を許可し、バッテリーセーバーは「制限なし」にしてね");
            case COLOROS:
                return I18n.t("設定 → アプリ → 自動起動 で ColorKeys を許可してね");
            default:
                return I18n.t("電池の最適化から ColorKeys を除外してね");
        }
    }
}
