package com.kabukabu.colorkeys;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.qmdeve.liquidglass.widget.LiquidGlassView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

/**
 * UI follows OriginOS-MEMC: Dynamic Color palette, cards, hero status,
 * 4 tabs and a floating liquid-glass pill navigation bar (spring-driven
 * indicator, drag to follow the finger).
 */
public class MainActivity extends Activity {

    private SharedPreferences prefs;
    private Palette pal;
    private TextView heroTitle, heroSub, diagView, setupStatus, defaultAppLabel;
    private Button toggleBtn;
    private int currentTab = 0;
    private View navIndicator;
    private List<TextView> navLabels = new ArrayList<>();
    private float navPos = 0f, navVel = 0f, navTarget = 0f;
    private float navPress = 1f, navPressVel = 0f, navPressTarget = 1f;
    private boolean navSpringRunning = false, navDragging = false, navInit = false;
    private ScrollView mainScroll;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean startAfterGrant = false;
    // The Shizuku binder arrives asynchronously via ShizukuProvider; without
    // these listeners the UI kept saying "停止" even after it arrived, and a
    // granted permission never led anywhere until "開始" was pressed again.
    private final Shizuku.OnBinderReceivedListener binderReceived = () -> {
        handler.post(this::render);
    };
    private final Shizuku.OnBinderDeadListener binderDead = () -> {
        handler.post(this::render);
    };
    private final Shizuku.OnRequestPermissionResultListener permissionResult =
            (requestCode, grantResult) -> handler.post(() -> {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    toast("Shizuku許可済み");
                    if (startAfterGrant && !WatchService.running) {
                        WatchService.send(this, WatchService.ACTION_START);
                    }
                } else {
                    toast("Shizukuの許可が拒否された");
                }
                startAfterGrant = false;
                render();
            });
    private final Runnable refreshTick = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    // ---- palette (Dynamic Color on SDK 31+, fallback otherwise) ----
    private static final class Palette {
        final int bg, card, cardAlt, primary, onPrimary, primaryContainer,
                onPrimaryContainer, text, textSub, outline, danger, ok;
        Palette(int bg, int card, int cardAlt, int primary, int onPrimary,
                int pc, int opc, int text, int textSub, int outline, int danger, int ok) {
            this.bg = bg; this.card = card; this.cardAlt = cardAlt;
            this.primary = primary; this.onPrimary = onPrimary;
            this.primaryContainer = pc; this.onPrimaryContainer = opc;
            this.text = text; this.textSub = textSub; this.outline = outline;
            this.danger = danger; this.ok = ok;
        }
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private Palette palette() {
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 31) {
            if (dark) return new Palette(
                    getColor(android.R.color.system_neutral1_900),
                    getColor(android.R.color.system_neutral1_800),
                    getColor(android.R.color.system_neutral2_800),
                    getColor(android.R.color.system_accent1_200),
                    getColor(android.R.color.system_accent1_800),
                    getColor(android.R.color.system_accent1_700),
                    getColor(android.R.color.system_accent1_100),
                    getColor(android.R.color.system_neutral1_50),
                    getColor(android.R.color.system_neutral2_200),
                    getColor(android.R.color.system_neutral2_600),
                    0xFFF2B8B5, 0xFF9BD8A8);
            return new Palette(
                    getColor(android.R.color.system_neutral1_50), 0xFFFFFFFF,
                    getColor(android.R.color.system_neutral2_100),
                    getColor(android.R.color.system_accent1_600), 0xFFFFFFFF,
                    getColor(android.R.color.system_accent1_100),
                    getColor(android.R.color.system_accent1_900),
                    getColor(android.R.color.system_neutral1_900),
                    getColor(android.R.color.system_neutral2_700),
                    getColor(android.R.color.system_neutral2_300),
                    0xFFB3261E, 0xFF1E7A34);
        }
        if (dark) return new Palette(0xFF121212, 0xFF1E1E1E, 0xFF2A2A2A, 0xFFA8C7FA,
                0xFF062E6F, 0xFF0842A0, 0xFFD3E3FD, 0xFFE3E3E3, 0xFFB0B0B0,
                0xFF5A5A5A, 0xFFF2B8B5, 0xFF9BD8A8);
        return new Palette(0xFFF7F7F7, 0xFFFFFFFF, 0xFFEFF1F5, 0xFF0B57D0, 0xFFFFFFFF,
                0xFFD3E3FD, 0xFF041E49, 0xFF1B1B1B, 0xFF5F6368, 0xFFC4C7C5,
                0xFFB3261E, 0xFF1E7A34);
    }

    private int blend(int a, int b, float t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private int alpha(int color, int a) { return (a << 24) | (color & 0x00FFFFFF); }

    private GradientDrawable roundBg(int color, int radiusDp) {
        return roundBg(color, radiusDp, 0);
    }

    private GradientDrawable roundBg(int color, int radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(radiusDp));
        d.setColor(color);
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    // ---- common components (MEMC style) ----
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundBg(pal.card, 20));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView sectionHeader(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(13f);
        v.setTextColor(pal.primary);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0, 0, 0, dp(8));
        return v;
    }

    private TextView label(String t, float size, boolean sub) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(size);
        v.setTextColor(sub ? pal.textSub : pal.text);
        v.setPadding(0, dp(6), 0, 0);
        return v;
    }

    private TextView badge(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(11f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(pal.onPrimaryContainer);
        v.setBackground(roundBg(pal.primaryContainer, 24));
        v.setPadding(dp(8), dp(2), dp(8), dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        lp.topMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private Button baseBtn(String t, int bg, int fg, int stroke) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(15f);
        b.setTextColor(fg);
        b.setBackground(roundBg(bg, 14, stroke));
        b.setMinHeight(dp(48));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private Button filledButton(String t, Runnable click) {
        Button b = baseBtn(t, pal.primary, pal.onPrimary, 0);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private Button tonalButton(String t, Runnable click) {
        Button b = baseBtn(t, pal.primaryContainer, pal.onPrimaryContainer, 0);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private Button outlinedButton(String t, Runnable click) {
        Button b = baseBtn(t, Color.TRANSPARENT, pal.primary, pal.outline);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private LinearLayout switchRow(String key, boolean def, String text) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.setTextColor(pal.text);
        row.addView(tv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(prefs.getBoolean(key, def));
        sw.setOnCheckedChangeListener((v, checked) ->
                prefs.edit().putBoolean(key, checked).apply());
        row.addView(sw);
        return row;
    }

    private LinearLayout sliderRow(String key, int def, int min, int max,
                                   String text, String unit) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView tv = label("", 15f, false);
        int cur = prefs.getInt(key, def);
        tv.setText(text + "：" + cur + unit);
        box.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setProgress(cur - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                int v = min + p;
                tv.setText(text + "：" + v + unit);
                prefs.edit().putInt(key, v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {
                WatchService.push(MainActivity.this);
            }
        });
        box.addView(sb);
        return box;
    }

    // ---- lifecycle ----

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceived);
            Shizuku.addBinderDeadListener(binderDead);
            Shizuku.addRequestPermissionResultListener(permissionResult);
        } catch (Throwable ignored) {}
        prefs = Config.prefs(this);
        pal = palette();

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(pal.bg);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pal.bg);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(16), dp(16), dp(8));
        TextView title = new TextView(this);
        title.setText("ColorKeys");
        title.setTextSize(22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(pal.text);
        bar.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(badge("v0.2.1"));
        bar.addView(badge("ColorOS"));
        content.addView(bar);

        List<LinearLayout> pages = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setPadding(dp(16), dp(8), dp(16), dp(140));
            page.setVisibility(View.GONE);
            pages.add(page);
        }
        ScrollView scroll = new ScrollView(this);
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        for (LinearLayout p : pages) holder.addView(p);
        scroll.addView(holder);
        mainScroll = scroll;
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildNav(root, content, pages);
        buildHome(pages.get(0));
        buildTriggers(pages.get(1));
        buildDiag(pages.get(2));
        buildSettings(pages.get(3));

        setContentView(root);
        selectTab(clampInt(prefs.getInt("currentTab", 0), 0, pages.size() - 1), pages);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
        if (prefs.getBoolean("desiredRunning", false)
                && !prefs.getBoolean("manualStop", false) && !WatchService.running) {
            WatchService.send(this, WatchService.ACTION_START);
        }
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refreshTick);
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshTick);
    }

    @Override protected void onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
            Shizuku.removeRequestPermissionResultListener(permissionResult);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ---- floating glass pill nav (MEMC / Hiraku mechanics) ----

    private void buildNav(FrameLayout root, LinearLayout content, List<LinearLayout> pages) {
        String[] tabLabels = {"ホーム", "トリガー", "診断", "設定"};
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        boolean glassOn = Build.VERSION.SDK_INT >= 33;

        // Glass must never take the whole app down: any failure while
        // creating/binding it falls back to the plain pill below.
        LiquidGlassView barGlass = null;
        if (glassOn) {
            try {
                barGlass = new LiquidGlassView(this);
                barGlass.setCornerRadius(dp(31));
                barGlass.setTintColorRed(((pal.card >> 16) & 0xFF) / 255f);
                barGlass.setTintColorGreen(((pal.card >> 8) & 0xFF) / 255f);
                barGlass.setTintColorBlue((pal.card & 0xFF) / 255f);
                barGlass.setTintAlpha(dark ? 0.54f : 0.62f);
                barGlass.setBlurRadius(24f);
                barGlass.setElevation(dp(8));
                root.addView(barGlass, barParams());
            } catch (Throwable t) {
                glassOn = false;
                if (barGlass != null) root.removeView(barGlass);
                barGlass = null;
            }
        }
        FrameLayout nav = new FrameLayout(this);
        if (!glassOn) {
            nav.setBackground(roundBg(
                    alpha(blend(pal.card, pal.primary, 0.08f), 222), 31,
                    alpha(pal.outline, 140)));
            nav.setElevation(dp(8));
        }
        View indicator = null;
        if (glassOn) {
            try {
                LiquidGlassView g = new LiquidGlassView(this);
                g.setCornerRadius(dp(27));
                int tint = dark ? 0xFFFFFFFF : pal.primary;
                g.setTintColorRed(((tint >> 16) & 0xFF) / 255f);
                g.setTintColorGreen(((tint >> 8) & 0xFF) / 255f);
                g.setTintColorBlue((tint & 0xFF) / 255f);
                g.setTintAlpha(dark ? 0.10f : 0.16f);
                g.setBlurRadius(12f);
                g.setRefractionHeight(dp(14));
                g.setRefractionOffset(-dp(20));
                g.setDispersion(0.2f);
                g.setClickable(false);
                g.setFocusable(false);
                indicator = g;
            } catch (Throwable t) {
                glassOn = false;
                if (barGlass != null) root.removeView(barGlass);
                barGlass = null;
                nav.setBackground(roundBg(
                        alpha(blend(pal.card, pal.primary, 0.08f), 222), 31,
                        alpha(pal.outline, 140)));
                nav.setElevation(dp(8));
            }
        }
        if (indicator == null) {
            indicator = new View(this);
            indicator.setBackground(roundBg(
                    blend(pal.primaryContainer, 0xFF00BFA5, 0.18f), 27));
        }
        navIndicator = indicator;
        FrameLayout.LayoutParams indLp = new FrameLayout.LayoutParams(0, dp(54));
        indLp.topMargin = dp(4);
        nav.addView(indicator, indLp);

        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navLabels = new ArrayList<>();
        for (String labelText : tabLabels) {
            TextView tv = new TextView(this);
            tv.setText(labelText);
            tv.setTextSize(13f);
            tv.setGravity(Gravity.CENTER);
            tv.setMaxLines(1);
            navLabels.add(tv);
            navRow.addView(tv, new LinearLayout.LayoutParams(0, dp(62), 1f));
        }
        nav.addView(navRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] downX = {0f}, lastX = {0f};
        nav.setOnTouchListener((v, e) -> {
            float tabW = navLabels.isEmpty() ? 0f : (float) v.getWidth() / navLabels.size();
            if (tabW <= 0f) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX[0] = e.getX(); lastX[0] = e.getX(); navDragging = false;
                    navPressTarget = 1.06f;
                    startNavSpring(nav);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lastX[0] = e.getX();
                    if (!navDragging && Math.abs(e.getX() - downX[0]) > touchSlop) {
                        navDragging = true;
                    }
                    if (navDragging) {
                        navTarget = clamp(e.getX() / tabW - 0.5f, 0f, navLabels.size() - 1f);
                        startNavSpring(nav);
                    }
                    return true;
                case MotionEvent.ACTION_UP: {
                    navPressTarget = 1f;
                    int idx;
                    if (!navDragging) {
                        idx = clampInt((int) (downX[0] / tabW), 0, navLabels.size() - 1);
                    } else {
                        navDragging = false;
                        idx = clampInt(Math.round(lastX[0] / tabW - 0.5f),
                                0, navLabels.size() - 1);
                    }
                    if (idx != currentTab) selectTab(idx, pages);
                    else { navTarget = currentTab; startNavSpring(nav); }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    navPressTarget = 1f;
                    navDragging = false;
                    navTarget = currentTab;
                    startNavSpring(nav);
                    return true;
                default:
                    return false;
            }
        });
        nav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            if (r - l != orr - ol) layoutNavIndicator(nav);
        });
        root.addView(nav, barParams());
        if (glassOn) {
            LiquidGlassView bg = barGlass;
            View ind = indicator;
            root.post(() -> {
                try {
                    if (bg != null) bg.bind(content);
                    if (ind instanceof LiquidGlassView) {
                        ((LiquidGlassView) ind).bind(content);
                    }
                } catch (Throwable ignored) {
                    // Shader/bind failure: hide glass, keep plain nav usable.
                    if (bg != null) bg.setVisibility(View.GONE);
                    if (ind != null) ind.setBackground(roundBg(
                            blend(pal.primaryContainer, 0xFF00BFA5, 0.18f), 27));
                }
            });
        }
        // Keep a reference for selectTab spring calls.
        navView = nav;
        pagesRef = pages;
    }

    private FrameLayout navView;
    private List<LinearLayout> pagesRef;

    private FrameLayout.LayoutParams barParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(62), Gravity.BOTTOM);
        lp.leftMargin = dp(20);
        lp.rightMargin = dp(20);
        lp.bottomMargin = dp(20);
        return lp;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void selectTab(int i, List<LinearLayout> pages) {
        currentTab = i;
        prefs.edit().putInt("currentTab", i).apply();
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
        for (int j = 0; j < pages.size(); j++) {
            pages.get(j).setVisibility(j == i ? View.VISIBLE : View.GONE);
        }
        styleNavLabels(i);
        navTarget = i;
        if (!navInit) {
            navInit = true;
            navPos = navTarget;
            navVel = 0f;
            if (navView != null) navView.post(() -> layoutNavIndicator(navView));
        } else if (navView != null) {
            startNavSpring(navView);
        }
        if (i == 2) refreshDiag();
    }

    private void styleNavLabels(int selected) {
        for (int j = 0; j < navLabels.size(); j++) {
            TextView tv = navLabels.get(j);
            if (j == selected) {
                tv.setTextColor(pal.onPrimaryContainer);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                tv.setTextColor(pal.textSub);
                tv.setTypeface(Typeface.DEFAULT);
            }
        }
    }

    private void layoutNavIndicator(FrameLayout nav) {
        if (navIndicator == null || nav.getWidth() <= 0 || navLabels.isEmpty()) return;
        float tabW = (float) nav.getWidth() / navLabels.size();
        int w = Math.max(0, (int) (tabW - dp(8)));
        FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) navIndicator.getLayoutParams();
        if (lp.width != w) {
            lp.width = w;
            navIndicator.setLayoutParams(lp);
        }
        navIndicator.setTranslationX(tabW * navPos + dp(4));
        float vNorm = Math.abs(navVel * tabW) / 8000f;
        float termX = Math.min(vNorm * 0.75f, 0.2f);
        float termY = Math.min(vNorm * 0.25f, 0.2f);
        navIndicator.setScaleX(navPress / (1f - termX));
        navIndicator.setScaleY(navPress * (1f - termY));
    }

    private void startNavSpring(FrameLayout nav) {
        if (navSpringRunning) return;
        navSpringRunning = true;
        final long[] lastNs = {0L};
        Choreographer.FrameCallback frame = new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNs) {
                float dt = lastNs[0] == 0L ? 1f / 60f
                        : clamp((frameTimeNs - lastNs[0]) / 1e9f, 0.001f, 1f / 30f);
                lastNs[0] = frameTimeNs;
                float h = dt / 4f;
                for (int s = 0; s < 4; s++) {
                    float accel = 1000f * (navTarget - navPos) - 63.25f * navVel;
                    navVel += accel * h;
                    navPos += navVel * h;
                    float pAccel = 250f * (navPressTarget - navPress) - 20.5f * navPressVel;
                    navPressVel += pAccel * h;
                    navPress += navPressVel * h;
                }
                navPos = clamp(navPos, -0.25f, navLabels.size() - 1f + 0.25f);
                layoutNavIndicator(nav);
                styleNavLabels(clampInt(Math.round(navPos), 0, navLabels.size() - 1));
                boolean settled = Math.abs(navTarget - navPos) < 0.001f
                        && Math.abs(navVel) < 0.01f
                        && Math.abs(navPressTarget - navPress) < 0.001f
                        && Math.abs(navPressVel) < 0.01f;
                if (settled && !navDragging) {
                    navPos = navTarget; navVel = 0f;
                    navPress = navPressTarget; navPressVel = 0f;
                    layoutNavIndicator(nav);
                    styleNavLabels(currentTab);
                    navSpringRunning = false;
                } else {
                    Choreographer.getInstance().postFrameCallback(this);
                }
            }
        };
        Choreographer.getInstance().postFrameCallback(frame);
    }

    // ---- pages ----

    private void buildHome(LinearLayout page) {
        LinearLayout hero = card();
        heroTitle = new TextView(this);
        heroTitle.setText("停止中");
        heroTitle.setTextSize(30f);
        heroTitle.setTypeface(Typeface.DEFAULT_BOLD);
        heroTitle.setTextColor(pal.text);
        hero.addView(heroTitle);
        heroSub = label("", 14f, true);
        hero.addView(heroSub);
        toggleBtn = filledButton("開始", this::toggleRunning);
        hero.addView(toggleBtn);
        hero.addView(tonalButton("かこって検索をテスト", () -> {
            if (!WatchService.running) {
                toast("先に開始してShizukuに接続してね");
                return;
            }
            WatchService.send(this, WatchService.ACTION_TEST_CTS);
        }));
        page.addView(hero);

        LinearLayout guide = card();
        guide.addView(sectionHeader("使い方"));
        guide.addView(label(
                "ナビバー長押し・2回押し、電源、アクションボタン（Snap Key）、"
                + "カメラコントロールに、好きなアクションを割り当てるアプリ。"
                + "Shizuku経由で動く。トリガータブで各ボタンに何を開くか選べる。", 14f, true));
        guide.addView(label(
                "入力は観測だけなので、ナビバーの通常タップやスワイプ"
                + "（ホーム・戻る・アプリ切替）は今まで通り反応する。"
                + "長押し・2回押しの時だけ追加でアクションが走る。", 14f, true));
        guide.addView(label(
                "アクションボタンは設定で「なし」にしておくと競合しない。"
                + "電源はシステムの動作（画面オン/オフ、小布）を止められないので、"
                + "2回押し・長押しはそれと並行して発動する。", 14f, true));
        page.addView(guide);

        LinearLayout setup = card();
        setup.addView(sectionHeader("セットアップ"));
        setupStatus = label("", 14f, true);
        setup.addView(setupStatus);
        setup.addView(tonalButton("Shizuku権限を与える", this::grantShizuku));
        setup.addView(tonalButton("電池最適化を無効にする", this::requestBatteryExemption));
        setup.addView(tonalButton("自動起動の設定を開く（ColorOS）",
                this::openAutoStartSettings));
        setup.addView(label(
                "再起動後に自動で戻したい場合は、設定タブの「再起動後に自動開始」を"
                + "入れたうえで、ColorOS側でもColorKeysの自動起動を許可してね。"
                + "Shizuku自体の再起動も必要。", 13f, true));
        page.addView(setup);
    }

    private String actionButtonText(String triggerId) {
        String action = Config.action(this, triggerId);
        if ("app".equals(action)) {
            String label = Config.appLabel(this, triggerId);
            return label.isEmpty() ? "指定アプリ（未選択）" : "アプリ：" + label;
        }
        return Config.actionLabel(action);
    }

    private void buildTriggers(LinearLayout page) {
        LinearLayout card = card();
        card.addView(sectionHeader("トリガー → アクション"));
        card.addView(label(
                "各トリガーで何を開くか選べる。右のスイッチでトリガーごとに"
                + "有効／無効も切り替えられる。「指定アプリを開く」を選ぶと"
                + "検索付きのアプリ一覧が出る（ボタン長押しでもアプリを変更できる）。"
                + "「テスト」でその場でアクションを試せる。", 14f, true));
        for (String[] t : Config.TRIGGERS) {
            String id = t[0];
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(roundBg(pal.cardAlt, 14));
            box.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            boxLp.topMargin = dp(8);
            box.setLayoutParams(boxLp);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = new TextView(this);
            name.setText(t[1]);
            name.setTextSize(15f);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextColor(pal.text);
            top.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Switch sw = new Switch(this);
            sw.setChecked(Config.enabled(this, id));
            top.addView(sw);
            box.addView(top);

            LinearLayout bottom = new LinearLayout(this);
            bottom.setOrientation(LinearLayout.HORIZONTAL);
            bottom.setGravity(Gravity.CENTER_VERTICAL);
            Button pick = new Button(this);
            pick.setAllCaps(false);
            pick.setTextSize(14f);
            pick.setTextColor(pal.onPrimaryContainer);
            pick.setBackground(roundBg(pal.primaryContainer, 14));
            pick.setText(actionButtonText(id));
            pick.setOnClickListener(v -> pickAction(id, pick));
            pick.setOnLongClickListener(v -> {
                if ("app".equals(Config.action(this, id))) {
                    pickAppForTrigger(id, pick);
                    return true;
                }
                return false;
            });
            LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            pickLp.topMargin = dp(6);
            bottom.addView(pick, pickLp);
            Button test = new Button(this);
            test.setAllCaps(false);
            test.setTextSize(14f);
            test.setText("テスト");
            test.setTextColor(pal.primary);
            test.setBackground(roundBg(Color.TRANSPARENT, 14, pal.outline));
            test.setOnClickListener(v -> testTrigger(id));
            LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            testLp.leftMargin = dp(8);
            testLp.topMargin = dp(6);
            bottom.addView(test, testLp);
            box.addView(bottom);

            Runnable applyEnabled = () -> {
                boolean on = Config.enabled(this, id);
                box.setAlpha(on ? 1f : 0.55f);
                pick.setEnabled(on);
                test.setEnabled(on);
            };
            sw.setOnCheckedChangeListener((v, checked) -> {
                prefs.edit().putBoolean("enabled_" + id, checked).apply();
                applyEnabled.run();
                WatchService.push(this);
            });
            applyEnabled.run();
            card.addView(box);
        }
        page.addView(card);

        LinearLayout learn = card();
        learn.addView(sectionHeader("ボタン学習"));
        learn.addView(label(
                "カメラコントロールは機種でコードが違うことがある。"
                + "学習を押してからボタンを押すと、そのコードを記録する。"
                + "アクションボタンも同じ。", 14f, true));
        learn.addView(label("現在のコード：アクション="
                + prefs.getInt("codeSnap", 735)
                + " / カメラ=" + prefs.getInt("codeCamera", 212), 14f, true));
        learn.addView(tonalButton("カメラコントロールを学習", () -> learn("camera")));
        learn.addView(tonalButton("アクションボタンを学習", () -> learn("snap")));
        page.addView(learn);
    }

    private void testTrigger(String triggerId) {
        String action = Config.action(this, triggerId);
        boolean needsShell = "cts".equals(action) || "gemini".equals(action)
                || "screenshot".equals(action) || "home".equals(action)
                || "recents".equals(action) || "notifications".equals(action)
                || "qs".equals(action) || "lock".equals(action);
        if (needsShell && !WatchService.running) {
            toast("このアクションのテストは、先に開始してShizukuに接続してね");
            return;
        }
        if ("none".equals(action)) {
            toast("アクションが「なし」だよ");
            return;
        }
        Intent i = new Intent(this, WatchService.class)
                .setAction(WatchService.ACTION_TEST_TRIGGER)
                .putExtra(WatchService.EXTRA_TRIGGER, triggerId);
        try {
            if (WatchService.running) startService(i);
            else startForegroundService(i);
        } catch (Throwable t) {
            try { startService(i); } catch (Throwable ignored) {}
        }
    }

    private void pickAction(String triggerId, Button pick) {
        String[] labels = new String[Config.ACTIONS.length];
        int checked = 0;
        String cur = Config.action(this, triggerId);
        for (int i = 0; i < Config.ACTIONS.length; i++) {
            labels[i] = Config.ACTIONS[i][1];
            if (Config.ACTIONS[i][0].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(Config.triggerLabel(triggerId) + " のアクション")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    String action = Config.ACTIONS[which][0];
                    d.dismiss();
                    if ("app".equals(action)) {
                        // Only switch to "app" once an app is actually
                        // picked, so cancelling keeps the old action.
                        pickAppForTrigger(triggerId, pick);
                        return;
                    }
                    prefs.edit().putString("action_" + triggerId, action).apply();
                    pick.setText(actionButtonText(triggerId));
                    WatchService.push(this);
                })
                .show();
    }

    private void pickAppForTrigger(String triggerId, Button pick) {
        pickAppDialog(Config.triggerLabel(triggerId) + " で開くアプリ",
                Config.appPkg(this, triggerId), (pkg, label) -> {
                    prefs.edit()
                            .putString("action_" + triggerId, "app")
                            .putString("appPkg_" + triggerId, pkg)
                            .putString("appLabel_" + triggerId, label)
                            .apply();
                    pick.setText(actionButtonText(triggerId));
                    WatchService.push(this);
                    toast(label + " を指定した");
                });
    }

    private void learn(String target) {
        if (!WatchService.running) {
            toast("先に開始してShizukuに接続してね");
            return;
        }
        Intent i = new Intent(this, WatchService.class)
                .setAction(WatchService.ACTION_LEARN)
                .putExtra(WatchService.EXTRA_TARGET, target);
        startService(i);
        toast("ボタンを1回押してね");
    }

    private void buildDiag(LinearLayout page) {
        LinearLayout card = card();
        card.addView(sectionHeader("診断"));
        diagView = label("", 12f, true);
        diagView.setTypeface(Typeface.MONOSPACE);
        card.addView(diagView);
        card.addView(tonalButton("更新", this::refreshDiag));
        card.addView(outlinedButton("診断をコピー", () -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("colorkeys", diagView.getText()));
                toast("コピーした");
            }
        }));
        page.addView(card);
    }

    private void refreshDiag() {
        IKeyService s = WatchService.service;
        if (s == null) {
            if (diagView != null) diagView.setText("未接続（開始してね）");
            return;
        }
        new Thread(() -> {
            try {
                String st = s.status();
                handler.post(() -> { if (diagView != null) diagView.setText(st); });
            } catch (Exception e) {
                handler.post(() -> {
                    if (diagView != null) diagView.setText("取得失敗: " + e.getMessage());
                });
            }
        }).start();
    }

    private void buildSettings(LinearLayout page) {
        LinearLayout card = card();
        card.addView(sectionHeader("設定"));
        card.addView(switchRow("vibrate", true, "発動時に振動"));
        card.addView(sliderRow("vibrateMs", 30, 10, 150, "振動の長さ", "ms"));
        card.addView(switchRow("autoStart", false, "再起動後に自動開始（Shizuku再起動後）"));
        card.addView(sliderRow("navHoldMs", 350, 200, 800, "ナビバー長押し判定", "ms"));
        card.addView(sliderRow("longMs", 500, 300, 1000, "ボタン長押し判定", "ms"));
        card.addView(sliderRow("doubleMs", 350, 200, 600, "2回押しの間隔", "ms"));
        card.addView(sliderRow("cooldownMs", 0, 0, 1500,
                "誤爆防止クールダウン（0で無効）", "ms"));
        page.addView(card);

        LinearLayout appCard = card();
        appCard.addView(sectionHeader("指定アプリ（既定）"));
        appCard.addView(label(
                "開くアプリはトリガーごとに選べる（トリガータブで"
                + "「指定アプリを開く」を選ぶ）。ここは、トリガー側で"
                + "未選択のときに使う既定のアプリ。", 14f, true));
        String label = prefs.getString("customAppLabel", "");
        defaultAppLabel = label(label == null || label.isEmpty()
                ? "既定：未選択" : "既定：" + label, 14f, true);
        appCard.addView(defaultAppLabel);
        appCard.addView(tonalButton("既定のアプリを選ぶ", () ->
                pickAppDialog("既定で開くアプリ",
                        prefs.getString("customAppPkg", ""), (pkg, appLabel) -> {
                            prefs.edit()
                                    .putString("customAppPkg", pkg)
                                    .putString("customAppLabel", appLabel)
                                    .apply();
                            if (defaultAppLabel != null) {
                                defaultAppLabel.setText("既定：" + appLabel);
                            }
                            toast(appLabel + " を既定にした");
                        })));
        page.addView(appCard);

        LinearLayout backup = card();
        backup.addView(sectionHeader("設定の書き出し / 読み込み"));
        backup.addView(label(
                "設定をJSONでクリップボードへ書き出す／クリップボードから"
                + "読み込む。機種変更や初期化の前にどうぞ。", 14f, true));
        backup.addView(tonalButton("設定を書き出す（コピー）", this::exportSettings));
        backup.addView(tonalButton("設定を読み込む（貼り付け）", this::importSettings));
        backup.addView(outlinedButton("設定を初期状態に戻す", this::resetSettings));
        page.addView(backup);

        LinearLayout about = card();
        about.addView(sectionHeader("注意"));
        about.addView(label(
                "・かこって検索はGoogleアプリ側の有効化状態に依存する。"
                + "開かない場合は診断タブの結果を見てね。\n"
                + "・電源長押しは小布と競合する。ColorOS設定で電源長押しを"
                + "変えられる場合はそちらも確認。\n"
                + "・カメラコントロールのスライド（ズーム）は対象外、押しだけ。", 14f, true));
        page.addView(about);

        LinearLayout credits = card();
        credits.addView(sectionHeader("クレジット"));
        credits.addView(label(
                "Shizuku（RikkaApps）— Apache License 2.0\n"
                + "AndroidLiquidGlassView（Donny Yang）— MIT License\n"
                + "かこって検索の呼び出し方式は MiCTS（parallelcc、GPL-3.0）の"
                + "公開情報を参照（コードは含まない）\n"
                + "Snap Keyのログ検知は SnapKey Mapper（Damien-llado、MIT）の"
                + "公開情報を参照\n"
                + "UIは OriginOS-MEMC（自作）から移植", 13f, true));
        page.addView(credits);
    }

    // ---- searchable app picker ----

    private interface AppPicked {
        void onPicked(String pkg, String label);
    }

    private static final class AppEntry {
        final String pkg;
        final String label;
        final Drawable icon;
        AppEntry(String pkg, String label, Drawable icon) {
            this.pkg = pkg; this.label = label; this.icon = icon;
        }
    }

    private List<AppEntry> appCache;

    private List<AppEntry> loadApps() {
        if (appCache != null) return appCache;
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(main, 0);
        List<AppEntry> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : infos) {
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            if (!seen.add(ai.packageName)) continue;
            if (ai.packageName.equals(getPackageName())) continue;
            Drawable icon = null;
            try { icon = ai.loadIcon(pm); } catch (Throwable ignored) {}
            apps.add(new AppEntry(ai.packageName,
                    String.valueOf(ai.loadLabel(pm)), icon));
        }
        Collections.sort(apps, Comparator.comparing(
                (AppEntry a) -> a.label.toLowerCase(java.util.Locale.ROOT)));
        appCache = apps;
        return apps;
    }

    private void pickAppDialog(String title, String currentPkg, AppPicked cb) {
        toast("アプリ一覧を読み込み中…");
        new Thread(() -> {
            List<AppEntry> all = loadApps();
            handler.post(() -> {
                // The list loads in the background; the activity may be gone
                // by then and showing a dialog would crash (BadToken).
                if (isFinishing() || isDestroyed()) return;
                showAppDialog(title, currentPkg, all, cb);
            });
        }).start();
    }

    private void showAppDialog(String title, String currentPkg,
                               List<AppEntry> all, AppPicked cb) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText search = new EditText(this);
        search.setHint("アプリ名・パッケージ名で検索");
        search.setSingleLine(true);
        box.addView(search);
        ListView list = new ListView(this);
        List<AppEntry> filtered = new ArrayList<>(all);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public Object getItem(int i) { return filtered.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                LinearLayout row;
                ImageView iconView;
                TextView labelView, pkgView;
                if (convert instanceof LinearLayout) {
                    row = (LinearLayout) convert;
                    iconView = (ImageView) row.getChildAt(0);
                    LinearLayout texts = (LinearLayout) row.getChildAt(1);
                    labelView = (TextView) texts.getChildAt(0);
                    pkgView = (TextView) texts.getChildAt(1);
                } else {
                    row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(4), dp(8), dp(4), dp(8));
                    iconView = new ImageView(MainActivity.this);
                    row.addView(iconView, new LinearLayout.LayoutParams(dp(40), dp(40)));
                    LinearLayout texts = new LinearLayout(MainActivity.this);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    texts.setPadding(dp(12), 0, 0, 0);
                    labelView = new TextView(MainActivity.this);
                    labelView.setTextSize(15f);
                    labelView.setTextColor(pal.text);
                    labelView.setMaxLines(1);
                    texts.addView(labelView);
                    pkgView = new TextView(MainActivity.this);
                    pkgView.setTextSize(11f);
                    pkgView.setTextColor(pal.textSub);
                    pkgView.setMaxLines(1);
                    texts.addView(pkgView);
                    row.addView(texts, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                AppEntry e = filtered.get(i);
                iconView.setImageDrawable(e.icon);
                boolean current = e.pkg.equals(currentPkg);
                labelView.setText(current ? e.label + "（現在）" : e.label);
                labelView.setTypeface(current
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                pkgView.setText(e.pkg);
                return row;
            }
        };
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {
                String q = c.toString().trim().toLowerCase(java.util.Locale.ROOT);
                filtered.clear();
                for (AppEntry e : all) {
                    if (q.isEmpty()
                            || e.label.toLowerCase(java.util.Locale.ROOT).contains(q)
                            || e.pkg.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                        filtered.add(e);
                    }
                }
                adapter.notifyDataSetChanged();
            }
            @Override public void afterTextChanged(Editable e) {}
        });
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setNegativeButton("キャンセル", null)
                .create();
        list.setOnItemClickListener((parent, view, pos, id) -> {
            AppEntry e = filtered.get(pos);
            dialog.dismiss();
            cb.onPicked(e.pkg, e.label);
        });
        dialog.show();
    }

    // ---- settings export / import / reset ----

    private static final String[] RUNTIME_KEYS =
            {"currentTab", "desiredRunning", "manualStop"};

    private boolean isRuntimeKey(String key) {
        for (String k : RUNTIME_KEYS) if (k.equals(key)) return true;
        return false;
    }

    private void exportSettings() {
        try {
            JSONObject root = new JSONObject();
            root.put("app", "ColorKeys");
            root.put("version", 1);
            JSONObject values = new JSONObject();
            for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                if (!isRuntimeKey(e.getKey())) values.put(e.getKey(), e.getValue());
            }
            root.put("prefs", values);
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(
                        "colorkeys-settings", root.toString(2)));
                toast("設定をコピーした（" + values.length() + "件）");
            }
        } catch (Exception e) {
            toast("書き出しに失敗: " + e.getMessage());
        }
    }

    private void importSettings() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        CharSequence text = null;
        if (cm != null && cm.hasPrimaryClip()
                && cm.getPrimaryClip().getItemCount() > 0) {
            text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
        }
        if (text == null || text.toString().trim().isEmpty()) {
            toast("クリップボードに設定JSONが無いよ");
            return;
        }
        final JSONObject values;
        try {
            JSONObject root = new JSONObject(text.toString());
            if (!"ColorKeys".equals(root.optString("app"))) {
                toast("ColorKeysの設定JSONじゃないみたい");
                return;
            }
            values = root.getJSONObject("prefs");
        } catch (Exception e) {
            toast("読み込みに失敗: JSONとして読めない");
            return;
        }
        // Keep only known keys with the right type (numbers clamped to the
        // slider ranges). A wrong type used to be stored as-is and made the
        // app crash on every launch (ClassCastException in getBoolean etc.).
        final JSONObject clean = new JSONObject();
        java.util.Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (isRuntimeKey(key)) continue;
            Object v = Config.sanitizeImported(key, values.opt(key));
            if (v == null) continue;
            try { clean.put(key, v); } catch (Exception ignored) {}
        }
        int skipped = values.length() - clean.length();
        if (clean.length() == 0) {
            toast("読み込める設定が無かった");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("設定を読み込む")
                .setMessage(clean.length() + "件の設定で上書きする。"
                        + (skipped > 0 ? "（読めない項目" + skipped + "件は無視）" : "")
                        + "いい？")
                .setPositiveButton("読み込む", (d, w) -> applyImported(clean))
                .setNegativeButton("キャンセル", null)
                .show();
    }

    private void applyImported(JSONObject values) {
        SharedPreferences.Editor ed = prefs.edit();
        for (String key : new ArrayList<>(prefs.getAll().keySet())) {
            if (!isRuntimeKey(key)) ed.remove(key);
        }
        java.util.Iterator<String> it = values.keys();
        while (it.hasNext()) {
            String key = it.next();
            if (isRuntimeKey(key)) continue;
            Object v = values.opt(key);
            if (v instanceof Boolean) ed.putBoolean(key, (Boolean) v);
            else if (v instanceof Number) ed.putInt(key, ((Number) v).intValue());
            else if (v instanceof String) ed.putString(key, (String) v);
        }
        ed.apply();
        appCache = null;
        WatchService.push(this);
        toast("設定を読み込んだ");
        recreate();
    }

    private void resetSettings() {
        new AlertDialog.Builder(this)
                .setTitle("設定を初期状態に戻す")
                .setMessage("トリガー割り当てや指定アプリも全部初期値に戻る。いい？")
                .setPositiveButton("戻す", (d, w) -> {
                    SharedPreferences.Editor ed = prefs.edit();
                    for (String key : new ArrayList<>(prefs.getAll().keySet())) {
                        if (!isRuntimeKey(key)) ed.remove(key);
                    }
                    ed.apply();
                    WatchService.push(this);
                    toast("初期状態に戻した");
                    recreate();
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    // ---- ColorOS autostart guidance ----

    private void openAutoStartSettings() {
        String[][] candidates = {
            {"com.coloros.safecenter",
             "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.coloros.safecenter",
             "com.coloros.safecenter.startupapp.StartupAppListActivity"},
            {"com.oppo.safe",
             "com.oppo.safe.permission.startup.StartupAppListActivity"},
            {"com.coloros.privacypermissionsentry",
             "com.coloros.privacypermissionsentry.PermissionTopActivity"},
        };
        for (String[] c : candidates) {
            try {
                Intent i = new Intent();
                i.setClassName(c[0], c[1]);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                toast("ColorKeysの自動起動を許可してね");
                return;
            } catch (Exception ignored) {}
        }
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            toast("アプリ情報から自動起動／電池の設定を確認してね");
        } catch (Exception ignored) {}
    }

    // ---- actions ----

    private static boolean shizukuUp() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    private static boolean shizukuGranted() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void toggleRunning() {
        if (WatchService.running) {
            WatchService.send(this, WatchService.ACTION_STOP);
        } else if (shizukuUp() && !shizukuGranted()) {
            // Permission dialog only works while the binder is up; the
            // result listener starts the service once granted.
            startAfterGrant = true;
            try { Shizuku.requestPermission(1); } catch (Throwable t) {
                startAfterGrant = false;
                toast("Shizukuの許可を出せなかった: " + t.getMessage());
            }
        } else {
            // Binder not received yet is not proof Shizuku is stopped: it
            // arrives asynchronously. Start anyway; WatchService waits up
            // to 60s for it and reports if it never comes.
            WatchService.send(this, WatchService.ACTION_START);
            if (!shizukuUp()) toast("Shizukuの検知を待っている…（起動してなければ先に起動してね）");
        }
        handler.postDelayed(this::render, 400);
    }

    private void grantShizuku() {
        if (!shizukuUp()) {
            toast("Shizukuを検知できていない。Shizukuを起動してからもう一度押してね");
        } else if (!shizukuGranted()) {
            try { Shizuku.requestPermission(1); } catch (Throwable t) {
                toast("Shizukuの許可を出せなかった: " + t.getMessage());
            }
        } else {
            toast("許可済み");
        }
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast("除外済み");
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {}
        }
    }

    private void render() {
        if (heroTitle == null) return;
        boolean running = WatchService.running;
        heroTitle.setText(running ? "稼働中" : "停止中");
        String shizuku;
        if (shizukuUp()) {
            String extra = "";
            try {
                extra = "（v" + Shizuku.getVersion() + " uid=" + Shizuku.getUid() + "）";
            } catch (Throwable ignored) {}
            shizuku = "Shizuku: 検知済み" + extra;
        } else {
            shizuku = "Shizuku: 未検知";
        }
        String last = WatchService.lastTrigger.isEmpty()
                ? "" : "\n最後のトリガー: " + WatchService.lastTrigger;
        heroSub.setText(WatchService.message + "\n" + shizuku + last);
        toggleBtn.setText(running ? "停止" : "開始");
        if (setupStatus != null) {
            PowerManager pm = getSystemService(PowerManager.class);
            boolean batteryOk = pm != null
                    && pm.isIgnoringBatteryOptimizations(getPackageName());
            setupStatus.setText(
                    "Shizuku許可：" + (shizukuGranted() ? "済み" : "未許可")
                    + "\n電池最適化の除外：" + (batteryOk ? "済み" : "未除外")
                    + "\n再起動後に自動開始："
                    + (prefs.getBoolean("autoStart", false) ? "ON" : "OFF"));
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
