package com.kabukabu.colorkeys;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.qmdeve.liquidglass.widget.LiquidGlassView;
import java.util.ArrayList;
import java.util.List;
import rikka.shizuku.Shizuku;

/**
 * UI follows OriginOS-MEMC: Dynamic Color palette, cards, hero status,
 * 4 tabs and a floating liquid-glass pill navigation bar (spring-driven
 * indicator, drag to follow the finger).
 */
public class MainActivity extends Activity {

    private SharedPreferences prefs;
    private Palette pal;
    private TextView heroTitle, heroSub, diagView;
    private Button toggleBtn;
    private int currentTab = 0;
    private View navIndicator;
    private List<TextView> navLabels = new ArrayList<>();
    private float navPos = 0f, navVel = 0f, navTarget = 0f;
    private float navPress = 1f, navPressVel = 0f, navPressTarget = 1f;
    private boolean navSpringRunning = false, navDragging = false, navInit = false;
    private ScrollView mainScroll;
    private final Handler handler = new Handler(Looper.getMainLooper());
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
        bar.addView(badge("v0.1.1"));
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
        setup.addView(tonalButton("Shizuku権限を与える", this::grantShizuku));
        setup.addView(tonalButton("電池最適化を無効にする", this::requestBatteryExemption));
        page.addView(setup);
    }

    private void buildTriggers(LinearLayout page) {
        LinearLayout card = card();
        card.addView(sectionHeader("トリガー → アクション"));
        card.addView(label("各トリガーで何を開くか選べる。「なし」で無効。", 14f, true));
        for (String[] t : Config.TRIGGERS) {
            String id = t[0];
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView name = new TextView(this);
            name.setText(t[1]);
            name.setTextSize(15f);
            name.setTextColor(pal.text);
            row.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button pick = new Button(this);
            pick.setAllCaps(false);
            pick.setTextSize(14f);
            pick.setTextColor(pal.onPrimaryContainer);
            pick.setBackground(roundBg(pal.primaryContainer, 14));
            pick.setText(Config.actionLabel(Config.action(this, id)));
            pick.setOnClickListener(v -> pickAction(id, pick));
            row.addView(pick);
            card.addView(row);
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

    private void pickAction(String triggerId, Button pick) {
        String[] labels = new String[Config.ACTIONS.length];
        int checked = 0;
        String cur = Config.action(this, triggerId);
        for (int i = 0; i < Config.ACTIONS.length; i++) {
            labels[i] = Config.ACTIONS[i][1];
            if (Config.ACTIONS[i][0].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("アクションを選ぶ")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    String action = Config.ACTIONS[which][0];
                    prefs.edit().putString("action_" + triggerId, action).apply();
                    pick.setText(Config.actionLabel(action));
                    WatchService.push(this);
                    d.dismiss();
                })
                .show();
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
        card.addView(switchRow("autoStart", false, "再起動後に自動開始（Shizuku再起動後）"));
        card.addView(sliderRow("navHoldMs", 350, 200, 800, "ナビバー長押し判定", "ms"));
        card.addView(sliderRow("longMs", 500, 300, 1000, "ボタン長押し判定", "ms"));
        card.addView(sliderRow("doubleMs", 350, 200, 600, "2回押しの間隔", "ms"));
        page.addView(card);

        LinearLayout appCard = card();
        appCard.addView(sectionHeader("指定アプリ"));
        String label = prefs.getString("customAppLabel", "");
        appCard.addView(label(label == null || label.isEmpty()
                ? "未選択（アクション「指定アプリを開く」で使う）"
                : "現在：" + label, 14f, true));
        appCard.addView(tonalButton("アプリを選ぶ", this::pickApp));
        page.addView(appCard);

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

    private void pickApp() {
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<android.content.pm.ResolveInfo> infos =
                    pm.queryIntentActivities(main, 0);
            List<String> labels = new ArrayList<>();
            List<String> pkgs = new ArrayList<>();
            for (android.content.pm.ResolveInfo ri : infos) {
                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                labels.add(String.valueOf(ai.loadLabel(pm)));
                pkgs.add(ai.packageName);
            }
            handler.post(() -> new AlertDialog.Builder(this)
                    .setTitle("アプリを選ぶ")
                    .setItems(labels.toArray(new String[0]), (d, which) -> {
                        prefs.edit()
                                .putString("customAppPkg", pkgs.get(which))
                                .putString("customAppLabel", labels.get(which))
                                .apply();
                        toast(labels.get(which) + " を指定した");
                    })
                    .show());
        }).start();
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
        } else {
            if (!shizukuUp()) {
                toast("Shizukuが起動してない。先にShizukuを起動してね");
                return;
            }
            if (!shizukuGranted()) {
                Shizuku.requestPermission(1);
                toast("Shizukuの許可を出したら、もう一度「開始」を押してね");
                return;
            }
            WatchService.send(this, WatchService.ACTION_START);
        }
        handler.postDelayed(this::render, 400);
    }

    private void grantShizuku() {
        if (!shizukuUp()) {
            toast("Shizukuが起動してない。先にShizukuを起動してね");
        } else if (!shizukuGranted()) {
            Shizuku.requestPermission(1);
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
        String shizuku = shizukuUp() ? "Shizuku: 起動中" : "Shizuku: 停止";
        String last = WatchService.lastTrigger.isEmpty()
                ? "" : "\n最後のトリガー: " + WatchService.lastTrigger;
        heroSub.setText(WatchService.message + "\n" + shizuku + last);
        toggleBtn.setText(running ? "停止" : "開始");
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
