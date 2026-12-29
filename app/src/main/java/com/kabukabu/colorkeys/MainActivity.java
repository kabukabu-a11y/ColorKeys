package com.kabukabu.colorkeys;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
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
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import com.qmdeve.liquidglass.widget.LiquidGlassView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

/**
 * ColorOS 15/16 Aquamorphic-inspired UI + LiquidGlass floating pill bar.
 */
public class MainActivity extends Activity {

    private SharedPreferences prefs;
    private Palette pal;
    private boolean lastNight;
    private TextView heroTitle, heroSub, heroDot, heroStatusChip, diagView,
            eventView,
            setupStatus, defaultAppLabel, learnedCodesLabel, excludedAppsLabel,
            hapticStyleLabel, keepAwakeStatusLabel;
    private Button islandOverlayBtn;
    private LinearLayout activeShortcutsBox;
    private LinearLayout appOverridesBox, contextOverridesBox;
    private TextView mediaTargetLabel;
    private Button toggleBtn, pauseBtn;
    private Button timeRangeButton;
    // OriginOS background / task-kill section (v0.6.0)
    private ColorSwitch originMaxCachedSwitch, originStandbySwitch;
    private TextView originMaxCachedValue, originStandbyValue;
    private boolean originBgBusy = false;
    private int originBgGen = 0;
    private int currentTab = 0;
    private View navIndicator;
    private List<TextView> navLabels = new ArrayList<>();
    private float navPos = 0f, navVel = 0f, navTarget = 0f;
    private float navPress = 1f, navPressVel = 0f, navPressTarget = 1f;
    private boolean navSpringRunning = false, navDragging = false, navInit = false;
    private ScrollView mainScroll;
    private ViewGroup rootContent;
    private TextView osBadge;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean startAfterGrant = false;
    private boolean eventRefreshScheduled = false;

    private final Shizuku.OnBinderReceivedListener binderReceived = () -> handler.post(this::render);
    private final Shizuku.OnBinderDeadListener binderDead = () -> handler.post(this::render);
    private final Shizuku.OnRequestPermissionResultListener permissionResult =
            (requestCode, grantResult) -> handler.post(() -> {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    toast(I18n.t("Shizuku許可済み"));
                    if (startAfterGrant && !WatchService.running) {
                        WatchService.send(this, WatchService.ACTION_START);
                    }
                } else {
                    toast(I18n.t("Shizukuの許可が拒否された"));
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

    // ---- ColorOS Aquamorphic Palette ----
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
        if (dark) {
            return new Palette(
                    0xFF0B0E14, // deep obsidian bg
                    0xFF151A23, // elevated ColorOS dark card
                    0xFF1E2532, // inner pill/row card
                    0xFF4D94FF, // ColorOS Azure Blue
                    0xFF061A3A,
                    0xFF162C52, // deep sapphire container
                    0xFFD6E6FF,
                    0xFFF1F5F9,
                    0xFF94A3B8,
                    0xFF283244,
                    0xFFFF6B6B,
                    0xFF25C98E);
        }
        return new Palette(
                0xFFF4F6FA, // ColorOS soft mist gray-blue bg
                0xFFFFFFFF, // crisp white card
                0xFFF0F3F9, // soft inner row card
                0xFF0066FF, // ColorOS signature Azure Blue
                0xFFFFFFFF,
                0xFFE6F0FF, // ice-blue container
                0xFF003E9C,
                0xFF111827,
                0xFF64748B,
                0xFFDCE3EE,
                0xFFFA5151,
                0xFF00B578);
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

    // ---- ColorOS Custom Capsule Switch ----
    interface ColorSwitchListener {
        void onCheckedChanged(ColorSwitch view, boolean isChecked);
    }

    private final class ColorSwitch extends View {

        private boolean checked;
        private float progress;
        private ValueAnimator anim;
        private ColorSwitchListener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();

        ColorSwitch(Context ctx, boolean initial) {
            super(ctx);
            this.checked = initial;
            this.progress = initial ? 1f : 0f;
            setClickable(true);
            setFocusable(true);
            setOnClickListener(v -> toggle());
        }

        void setOnCheckedChangeListener(ColorSwitchListener l) {
            this.listener = l;
        }

        void setChecked(boolean value) {
            if (this.checked == value) return;
            this.checked = value;
            animateTo(value ? 1f : 0f);
            if (listener != null) listener.onCheckedChanged(this, checked);
        }

        void toggle() {
            setChecked(!checked);
        }

        /** Sync from the device's actual value without firing the
         *  listener (which would re-run the shell command). */
        void setCheckedSilent(boolean value) {
            if (this.checked == value) return;
            this.checked = value;
            animateTo(value ? 1f : 0f);
        }

        private void animateTo(float target) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(progress, target);
            anim.setDuration(200);
            anim.setInterpolator(new DecelerateInterpolator(2f));
            anim.addUpdateListener(a -> {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
                // Snap to the settled state so a re-attach does not
                // show the switch frozen mid-animation.
                progress = checked ? 1f : 0f;
            }
            super.onDetachedFromWindow();
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(
                android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.Switch.class.getName());
            info.setCheckable(true);
            info.setChecked(checked);
        }

        @Override
        public void onInitializeAccessibilityEvent(
                android.view.accessibility.AccessibilityEvent event) {
            super.onInitializeAccessibilityEvent(event);
            event.setClassName(android.widget.Switch.class.getName());
            event.setChecked(checked);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(48), dp(28));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float pad = dp(1);
            trackRect.set(pad, pad, w - pad, h - pad);
            float r = (h - pad * 2f) / 2f;

            int offTrack = pal.outline;
            int onTrack = pal.primary;
            trackPaint.setColor(blend(offTrack, onTrack, progress));
            canvas.drawRoundRect(trackRect, r, r, trackPaint);

            float thumbMargin = dp(3);
            float thumbR = (h - thumbMargin * 2f) / 2f;
            float minCx = thumbMargin + thumbR;
            float maxCx = w - thumbMargin - thumbR;
            float cx = minCx + (maxCx - minCx) * progress;
            float cy = h / 2f;

            thumbPaint.setColor(0x22000000);
            canvas.drawCircle(cx, cy + dp(1), thumbR, thumbPaint);
            thumbPaint.setColor(0xFFFFFFFF);
            canvas.drawCircle(cx, cy, thumbR, thumbPaint);
        }
    }

    // ---- ColorOS UI components ----
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        // Glass-adapted card surface (v0.6.0): translucent tint +
        // hairline outline over the page; real refraction glass is
        // used on the nav pill, header, dialogs and wizard, where a
        // backdrop bind is cheap and stable while scrolling.
        c.setBackground(roundBg(alpha(pal.card, lastNight ? 214 : 228), 22,
                alpha(pal.outline, 130)));
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    /**
     * Liquid glass (v0.6.0): QmDeve AndroidLiquidGlassView 1.0.5
     * (MIT). Android 17+ (API 37) gets the full refraction /
     * dispersion treatment; API 33-36 the standard glass; below 33
     * callers fall back to translucent surfaces so nothing breaks.
     */
    private LiquidGlassView makeGlass(int radiusDp, int tint, float alpha) {
        if (Build.VERSION.SDK_INT < 33) return null;
        try {
            LiquidGlassView g = new LiquidGlassView(this);
            g.setCornerRadius(dp(radiusDp));
            g.setTintColorRed(((tint >> 16) & 0xFF) / 255f);
            g.setTintColorGreen(((tint >> 8) & 0xFF) / 255f);
            g.setTintColorBlue((tint & 0xFF) / 255f);
            g.setTintAlpha(alpha);
            boolean a17 = Build.VERSION.SDK_INT >= 37;
            g.setBlurRadius(a17 ? 28f : 20f);
            g.setRefractionHeight(dp(a17 ? 18 : 12));
            g.setRefractionOffset(-dp(a17 ? 24 : 16));
            g.setDispersion(a17 ? 0.35f : 0.18f);
            g.setClickable(false);
            g.setFocusable(false);
            return g;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Wraps content with a glass backdrop bound to the page. */
    private FrameLayout glassWrap(View content, int radiusDp) {
        FrameLayout wrap = new FrameLayout(this);
        LiquidGlassView g = makeGlass(radiusDp, pal.card, lastNight ? 0.5f : 0.6f);
        if (g != null) {
            wrap.addView(g, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            if (rootContent != null) {
                ViewGroup backdrop = rootContent;
                wrap.post(() -> { try { g.bind(backdrop); }
                        catch (Throwable ignored) {} });
            }
        } else {
            wrap.setBackground(roundBg(alpha(pal.card, 235), radiusDp,
                    alpha(pal.outline, 110)));
        }
        wrap.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private TextView sectionHeader(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(13f);
        v.setTextColor(pal.primary);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0, 0, 0, dp(6));
        return v;
    }

    private TextView label(String t, float size, boolean sub) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(size);
        v.setLineSpacing(dp(2), 1f);
        v.setTextColor(sub ? pal.textSub : pal.text);
        v.setPadding(0, dp(4), 0, 0);
        return v;
    }

    private TextView badge(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(11f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(pal.onPrimaryContainer);
        v.setBackground(roundBg(pal.primaryContainer, 24));
        v.setPadding(dp(9), dp(3), dp(9), dp(3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        v.setLayoutParams(lp);
        return v;
    }

    private Button baseBtn(String t, int bg, int fg, int stroke) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(fg);
        b.setBackground(roundBg(bg, 16, stroke));
        b.setMinHeight(dp(46));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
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

    private LinearLayout switchRow(String key, boolean def, String text, String subText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.setTextColor(pal.text);
        col.addView(tv);
        if (subText != null && !subText.isEmpty()) {
            TextView sub = new TextView(this);
            sub.setText(subText);
            sub.setTextSize(12f);
            sub.setTextColor(pal.textSub);
            sub.setPadding(0, dp(2), 0, 0);
            col.addView(sub);
        }
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ColorSwitch sw = new ColorSwitch(this, prefs.getBoolean(key, def));
        sw.setContentDescription(text);
        sw.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean(key, checked).apply();
            WatchService.push(this);
            render();
        });
        row.setMinimumHeight(dp(48));
        row.setClickable(true);
        row.setOnClickListener(v -> sw.toggle());
        row.addView(sw);
        return row;
    }

    private LinearLayout sliderRow(String key, int def, int min, int max,
                                   String text, String unit) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(4), 0, dp(4));
        TextView tv = label("", 14f, false);
        int cur = clampInt(prefs.getInt(key, def), min, max);
        tv.setText(text + "：" + cur + unit);
        box.addView(tv);
        SeekBar sb = new SeekBar(this);
        sb.setContentDescription(text);
        sb.setMax(max - min);
        sb.setProgress(cur - min);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                int v = min + p;
                tv.setText(text + "：" + v + unit);
                // Keyboard / accessibility changes never enter tracking;
                // save and push those immediately or they are lost.
                if (fromUser && !tracking) {
                    prefs.edit().putInt(key, v).apply();
                    WatchService.push(MainActivity.this);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { tracking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                tracking = false;
                int v = min + s.getProgress();
                prefs.edit().putInt(key, v).apply();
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
        I18n.init(this);
        pal = palette();
        lastNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(pal.bg);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pal.bg);

        // ColorOS Top Header Bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(18), dp(16), dp(18), dp(10));
        TextView title = new TextView(this);
        title.setText("ColorKeys");
        title.setTextSize(24f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(pal.text);
        bar.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        heroStatusChip = new TextView(this);
        heroStatusChip.setTextSize(11f);
        heroStatusChip.setTypeface(Typeface.DEFAULT_BOLD);
        heroStatusChip.setPadding(dp(10), dp(4), dp(10), dp(4));
        bar.addView(heroStatusChip);
        osBadge = badge(OsProfile.label(OsProfile.current(this)) + " ▾");
        osBadge.setContentDescription(I18n.t("OSプロファイルを切り替える"));
        osBadge.setOnClickListener(v -> pickOsProfile());
        bar.addView(osBadge);
        content.addView(bar);

        List<LinearLayout> pages = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setPadding(dp(16), dp(6), dp(16), dp(140));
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

        rootContent = content;
        setContentView(root);
        applySystemBarColors();
        if (!prefs.getBoolean("setupDone", false)) {
            handler.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) showSetupWizard();
            }, 600);
        }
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

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean night = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (night != lastNight) recreate();
    }

    /** The stock Material theme paints the status bar black; match
     *  it (and the nav bar) to the page background instead, with
     *  icon brightness following light/dark. */
    private void applySystemBarColors() {
        try {
            android.view.Window w = getWindow();
            w.setStatusBarColor(pal.bg);
            w.setNavigationBarColor(pal.bg);
            int flags = w.getDecorView().getSystemUiVisibility();
            if (lastNight) {
                flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c =
                        w.getInsetsController();
                if (c != null) {
                    int mask = android.view.WindowInsetsController
                            .APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController
                            .APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(lastNight ? 0 : mask, mask);
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refreshTick);
        WatchService.keyEventListener = line -> {
            if (eventRefreshScheduled) return;
            eventRefreshScheduled = true;
            handler.postDelayed(() -> {
                eventRefreshScheduled = false;
                refreshEventView();
            }, 100);
        };
        refreshEventView();
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshTick);
        WatchService.keyEventListener = null;
    }

    @Override protected void onDestroy() {
        removeBarOverlay();
        handler.removeCallbacksAndMessages(null);
        try {
            Shizuku.removeBinderReceivedListener(binderReceived);
            Shizuku.removeBinderDeadListener(binderDead);
            Shizuku.removeRequestPermissionResultListener(permissionResult);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ---- floating glass pill nav ----

    private void buildNav(FrameLayout root, LinearLayout content, List<LinearLayout> pages) {
        String[] tabLabels = {I18n.t("● ホーム"), I18n.t("⌘ トリガー"), I18n.t("≡ 診断"), I18n.t("⚙ 設定")};
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        boolean glassOn = Build.VERSION.SDK_INT >= 33;

        LiquidGlassView barGlass = null;
        if (glassOn) {
            try {
                barGlass = new LiquidGlassView(this);
                barGlass.setCornerRadius(dp(31));
                barGlass.setTintColorRed(((pal.card >> 16) & 0xFF) / 255f);
                barGlass.setTintColorGreen(((pal.card >> 8) & 0xFF) / 255f);
                barGlass.setTintColorBlue((pal.card & 0xFF) / 255f);
                barGlass.setTintAlpha(dark ? 0.56f : 0.66f);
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
        // Above the glass body (elevation 8dp) or the labels are
        // drawn under it and blurred out.
        nav.setElevation(dp(9));
        if (!glassOn) {
            nav.setBackground(roundBg(
                    alpha(blend(pal.card, pal.primary, 0.06f), 232), 31,
                    alpha(pal.outline, 150)));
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
                g.setTintAlpha(dark ? 0.12f : 0.16f);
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
                        alpha(blend(pal.card, pal.primary, 0.06f), 232), 31,
                        alpha(pal.outline, 150)));
                nav.setElevation(dp(8));
            }
        }
        if (indicator == null) {
            indicator = new View(this);
            indicator.setBackground(roundBg(pal.primaryContainer, 27));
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
            tv.setTextSize(12.5f);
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
                    v.performClick();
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
                    if (bg != null) bg.setVisibility(View.GONE);
                    if (ind != null) ind.setBackground(roundBg(pal.primaryContainer, 27));
                }
            });
        }
        navView = nav;
        pagesRef = pages;
    }

    private FrameLayout navView;
    private List<LinearLayout> pagesRef;

    private FrameLayout.LayoutParams barParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(62), Gravity.BOTTOM);
        lp.leftMargin = dp(18);
        lp.rightMargin = dp(18);
        lp.bottomMargin = dp(18);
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
        if (i == 0) rebuildActiveShortcuts();
        if (i == 2) refreshDiag();
    }

    private void styleNavLabels(int selected) {
        for (int j = 0; j < navLabels.size(); j++) {
            TextView tv = navLabels.get(j);
            tv.setSelected(j == selected);
            if (j == selected) {
                tv.setTextColor(pal.primary);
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
        ViewGroup.LayoutParams rawLp = navIndicator.getLayoutParams();
        if (rawLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rawLp;
            if (lp.width != w) {
                lp.width = w;
                navIndicator.setLayoutParams(lp);
            }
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
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);

        heroDot = new TextView(this);
        heroDot.setText("● ");
        heroDot.setTextSize(20f);
        heroDot.setTextColor(pal.textSub);
        heroTop.addView(heroDot);

        heroTitle = new TextView(this);
        heroTitle.setText(I18n.t("停止中"));
        heroTitle.setTextSize(28f);
        heroTitle.setTypeface(Typeface.DEFAULT_BOLD);
        heroTitle.setTextColor(pal.text);
        heroTop.addView(heroTitle);
        hero.addView(heroTop);

        heroSub = label("", 13.5f, true);
        hero.addView(heroSub);
        toggleBtn = filledButton(I18n.t("開始"), this::toggleRunning);
        hero.addView(toggleBtn);
        pauseBtn = tonalButton(I18n.t("一時停止"), () -> {
            boolean paused = prefs.getBoolean("pausedAll", false);
            WatchService.send(this, paused
                    ? WatchService.ACTION_RESUME : WatchService.ACTION_PAUSE);
            handler.postDelayed(this::render, 400);
        });
        hero.addView(pauseBtn);
        hero.addView(tonalButton(I18n.t("かこって検索をテスト"), () -> {
            if (!WatchService.running) {
                toast(I18n.t("先に開始してShizukuに接続してね"));
                return;
            }
            WatchService.send(this, WatchService.ACTION_TEST_CTS);
        }));
        page.addView(hero);

        // Active Shortcuts Overview Card (ColorOS quick summary)
        LinearLayout activeCard = card();
        activeCard.addView(sectionHeader(I18n.t("有効なショートカット一覧")));
        activeShortcutsBox = new LinearLayout(this);
        activeShortcutsBox.setOrientation(LinearLayout.VERTICAL);
        activeCard.addView(activeShortcutsBox);
        page.addView(activeCard);

        LinearLayout setup = card();
        setup.addView(sectionHeader(OsProfile.label(OsProfile.current(this))
                + I18n.t(" セットアップ")));
        setupStatus = label("", 13.5f, true);
        setup.addView(setupStatus);
        setup.addView(tonalButton(I18n.t("Shizuku権限を与える"), this::grantShizuku));
        setup.addView(tonalButton(I18n.t("電池最適化を無効にする"), this::requestBatteryExemption));
        setup.addView(tonalButton(I18n.t("自動起動の設定を開く"),
                this::openAutoStartSettings));
        setup.addView(tonalButton(I18n.t("初期セットアップをやり直す"),
                this::showSetupWizard));
        setup.addView(label(OsProfile.autostartHint(OsProfile.current(this)),
                12.5f, true));
        setup.addView(tonalButton(I18n.t("カメラアプリを開く（クイックボタン設定用）"),
                this::openCameraApp));
        setup.addView(label(
                I18n.t("カメラコントロールの元動作（2回押しでカメラ起動・シャッター・")
                + I18n.t("スワイプズーム）は、割り当て中はColorKeysが入力を排他取得して")
                + I18n.t("止めるよ（電源・音量等は転送するのでそのまま使える）。")
                + I18n.t("診断タブの「camera button grab」が不可／失敗のときは、")
                + I18n.t("カメラアプリの設定でクイックボタンをOFFにしてね。")
                + I18n.t("排他取得中はカメラアプリ側のシャッター／ズームも効かなくなるよ。")
                + I18n.t("電源2回押し／3回押しにアクションを設定しているときは、")
                + I18n.t("ウォレットアプリの「双击电源键打开刷卡（電源2回押しで開く）」は")
                + I18n.t("ONのままにしてね（OFFにすると2回目で画面オフになるよ）。")
                + I18n.t("割り当てたアクションの上にウォレットが出たら、ColorKeys側で")
                + I18n.t("閉じて元の起動先を前に戻すよ。"),
                12.5f, true));
        setup.addView(label(
                I18n.t("コントロールセンター（クイック設定）に「ColorKeys」タイルを追加すると、")
                + I18n.t("通知シェードからワンタップで稼働→一時停止→停止と切り替えられるよ。")
                + I18n.t("明るさのアクションは自動明るさOFFのときだけ効くよ。"), 12.5f, true));
        page.addView(setup);
    }

    private void rebuildActiveShortcuts() {
        if (activeShortcutsBox == null) return;
        activeShortcutsBox.removeAllViews();
        int count = 0;
        for (String[] t : Config.TRIGGERS) {
            String id = t[0];
            if (!Config.enabled(this, id)) continue;
            String act = Config.action(this, id);
            if ("none".equals(act)) continue;
            count++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundBg(pal.cardAlt, 12));
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            row.setLayoutParams(lp);

            TextView left = new TextView(this);
            left.setText(Config.triggerLabel(t[0]));
            left.setTextSize(13.5f);
            left.setTypeface(Typeface.DEFAULT_BOLD);
            left.setTextColor(pal.text);
            row.addView(left, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView right = new TextView(this);
            right.setText(actionButtonText(id));
            right.setTextSize(12.5f);
            right.setTextColor(pal.primary);
            right.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(right);

            row.setOnClickListener(v -> {
                if (pagesRef != null) selectTab(1, pagesRef);
            });
            activeShortcutsBox.addView(row);
        }
        if (count == 0) {
            activeShortcutsBox.addView(label(
                    I18n.t("有効なショートカットはまだないよ。トリガータブで割り当ててね。"), 13.5f, true));
        }
    }

    private String actionButtonText(String triggerId) {
        String action = Config.action(this, triggerId);
        if ("app".equals(action) || "app_split".equals(action)
                || "app_freeform".equals(action)) {
            String label = Config.appLabel(this, triggerId);
            String prefix = "app_split".equals(action) ? I18n.t("分割：")
                    : "app_freeform".equals(action) ? I18n.t("フローティング：")
                    : I18n.t("アプリ：");
            return label.isEmpty() ? I18n.t("指定アプリ（未選択）") : prefix + label;
        }
        if ("macro".equals(action)) {
            String[][] steps = Config.macroSteps(this, triggerId);
            if (steps.length == 0) return I18n.t("マクロ（未設定）");
            StringBuilder sb = new StringBuilder(I18n.t("マクロ："));
            for (int i = 0; i < steps.length; i++) {
                if (i > 0) sb.append(" → ");
                sb.append(Config.actionLabel(steps[i][0]));
            }
            return sb.toString();
        }
        if ("url".equals(action)) {
            String u = Config.triggerUrl(this, triggerId);
            return u.isEmpty() ? I18n.t("URL（未入力）") : "URL：" + u;
        }
        if ("shell_cmd".equals(action) || "intent".equals(action)
                || "shortcut".equals(action)) {
            String kind = "shell_cmd".equals(action) ? "shell" : action;
            String v = Config.triggerString(this, kind, triggerId);
            String name = "shell_cmd".equals(action) ? I18n.t("シェル")
                    : "intent".equals(action) ? "Intent" : I18n.t("ショートカット");
            return v.isEmpty() ? name + I18n.t("（未入力）") : name + "：" + v;
        }
        return Config.actionLabel(action);
    }

    private void buildTriggers(LinearLayout page) {
        String[][] categories = {
            {"nav", I18n.t("ナビゲーションバー（縦・横画面自動対応）")},
            {"snap", I18n.t("アクションボタン（Snap Key）")},
            {"camera", I18n.t("カメラコントロール（Quick Button）")},
            {"power", I18n.t("電源ボタン")},
            {"volume", I18n.t("音量ボタン（長押し・2回押し）")},
            {"chord", I18n.t("同時押し（2つ目を押した時点で発火）")},
        };

        String os = OsProfile.current(this);
        for (String[] cat : categories) {
            String catKey = cat[0];
            String catTitle = cat[1];
            if (!OsProfile.triggerVisible(os, catKey)
                    && !"chord".equals(catKey)) continue;
            LinearLayout groupCard = card();
            groupCard.addView(sectionHeader(catTitle));
            for (String[] t : Config.TRIGGERS) {
                if (!catKey.equals(t[2])) continue;
                if (!OsProfile.triggerVisible(os, t[0], t[2])) continue;
                groupCard.addView(buildTriggerRow(t[0], Config.triggerLabel(t[0])));
            }
            if ("chord".equals(catKey)) {
                groupCard.addView(label(
                        I18n.t("おすすめ：電源＋音量＋に「電源メニューを表示」を割り当てると、")
                        + I18n.t("電源長押しが小布等に取られている端末でも電源メニューを出せる。")
                        + I18n.t("ただし電源キーの画面オン／オフや音量変化自体は止められない。"),
                        12.5f, true));
            }
            page.addView(groupCard);
        }

        LinearLayout learn = card();
        learn.addView(sectionHeader(I18n.t("ハードキー学習（コード自動取得）")));
        learn.addView(label(
                I18n.t("機種によってボタンコードが異なる場合、「学習」を押してから実機ボタンを1回押すと自動登録される。"),
                13.5f, true));
        learnedCodesLabel = label("", 13.5f, false);
        learn.addView(learnedCodesLabel);
        learn.addView(tonalButton(I18n.t("アクションボタン（Snap Key）を学習"), () -> learn("snap")));
        if (OsProfile.cameraControl(OsProfile.current(this))) {
            learn.addView(tonalButton(I18n.t("カメラコントロールを学習"), () -> learn("camera")));
        } else {
            learn.addView(label(I18n.t("このOSではカメラコントロールは無いので、端末固有キーは上の学習でコードを記録してね（アクションキーのコードは実機で確認）。"),
                    12.5f, true));
        }
        page.addView(learn);
    }

    private LinearLayout buildTriggerRow(String id, String triggerName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(pal.cardAlt, 16));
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
        name.setText(triggerName);
        name.setTextSize(15f);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(pal.text);
        top.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ColorSwitch sw = new ColorSwitch(this, Config.enabled(this, id));
        sw.setContentDescription(triggerName);
        top.addView(sw);
        box.addView(top);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        Button pick = new Button(this);
        pick.setAllCaps(false);
        pick.setTextSize(13.5f);
        pick.setTypeface(Typeface.DEFAULT_BOLD);
        pick.setTextColor(pal.onPrimaryContainer);
        pick.setBackground(roundBg(pal.primaryContainer, 14));
        pick.setMinHeight(dp(44));
        pick.setText(actionButtonText(id));
        pick.setContentDescription(triggerName + " — " + I18n.t("長押しで詳細設定を編集"));
        pick.setOnClickListener(v -> pickAction(id, pick));
        pick.setOnLongClickListener(v -> {
            String curAct = Config.action(this, id);
            if ("app".equals(curAct) || "app_split".equals(curAct)
                    || "app_freeform".equals(curAct)) {
                pickAppForTrigger(id, pick, curAct);
                return true;
            }
            if ("macro".equals(curAct)) {
                editMacro(id, pick);
                return true;
            }
            if ("url".equals(curAct)) {
                pickUrlForTrigger(id, pick);
                return true;
            }
            if ("shell_cmd".equals(curAct) || "intent".equals(curAct)
                    || "shortcut".equals(curAct)) {
                pickStringForTrigger(id, curAct, pick);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pickLp.topMargin = dp(8);
        bottom.addView(pick, pickLp);

        Button test = new Button(this);
        test.setAllCaps(false);
        test.setTextSize(13.5f);
        test.setText(I18n.t("テスト"));
        test.setTextColor(pal.primary);
        test.setBackground(roundBg(Color.TRANSPARENT, 14, pal.outline));
        test.setMinHeight(dp(44));
        test.setOnClickListener(v -> testTrigger(id));
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        testLp.leftMargin = dp(8);
        testLp.topMargin = dp(8);
        bottom.addView(test, testLp);
        box.addView(bottom);

        Runnable applyEnabled = () -> {
            boolean on = Config.enabled(this, id);
            box.setAlpha(on ? 1f : 0.52f);
            pick.setEnabled(on);
            test.setEnabled(on);
        };
        sw.setOnCheckedChangeListener((v, checked) -> {
            prefs.edit().putBoolean("enabled_" + id, checked).apply();
            applyEnabled.run();
            rebuildActiveShortcuts();
            WatchService.push(this);
        });
        applyEnabled.run();
        return box;
    }

    private void testTrigger(String triggerId) {
        String action = Config.action(this, triggerId);
        boolean needsShell = "cts".equals(action) || "gemini".equals(action)
                || "screenshot".equals(action) || "home".equals(action)
                || "recents".equals(action) || "notifications".equals(action)
                || "qs".equals(action) || "lock".equals(action)
                || "dnd_toggle".equals(action) || "rotate_toggle".equals(action)
                || "last_app".equals(action) || "screen_record".equals(action)
                || "wifi_toggle".equals(action)
                || "bluetooth_toggle".equals(action)
                || "shell_cmd".equals(action) || "zoom_in".equals(action)
                || "zoom_out".equals(action)
                || "brightness_up".equals(action)
                || "brightness_down".equals(action)
                || "keep_awake".equals(action) || "nfc_toggle".equals(action)
                || "hotspot_toggle".equals(action)
                || "paste_clipboard".equals(action)
                || "camera_video".equals(action)
                || "camera_selfie".equals(action);
        if ("macro".equals(action)) {
            for (String[] step : Config.macroSteps(this, triggerId)) {
                String a = step[0];
                if ("cts".equals(a) || "gemini".equals(a) || "shell_cmd".equals(a)
                        || "screenshot".equals(a) || "home".equals(a)
                        || "recents".equals(a) || "notifications".equals(a)
                        || "qs".equals(a) || "lock".equals(a)
                        || "keep_awake".equals(a) || "nfc_toggle".equals(a)
                        || "hotspot_toggle".equals(a)
                        || "paste_clipboard".equals(a)) {
                    needsShell = true;
                }
            }
        }
        if (needsShell && WatchService.service == null) {
            toast(I18n.t("このアクションのテストは、先に開始してShizukuに接続してね"));
            return;
        }
        if ("none".equals(action)) {
            toast(I18n.t("アクションが「なし」だよ"));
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

    // ---- shared searchable picker dialog (actions / apps) ----

    private interface ActionPicked { void onPicked(String actionOrNull); }

    private static final class ActionEntry {
        final String id;      // null = inherit (override picker only)
        final String labelJa;
        final String label;
        ActionEntry(String id, String labelJa) {
            this.id = id;
            this.labelJa = labelJa;
            this.label = I18n.t(labelJa);
        }
    }

    private TextView pickerTitle(String title) {
        TextView v = new TextView(this);
        v.setText(title);
        v.setTextSize(17f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(pal.text);
        v.setPadding(dp(20), dp(18), dp(20), dp(2));
        return v;
    }

    private LinearLayout pickerBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(4));
        return box;
    }

    private EditText pickerSearch(String hint) {
        EditText search = new EditText(this);
        search.setHint(hint);
        search.setSingleLine(true);
        search.setTextSize(14.5f);
        search.setTextColor(pal.text);
        search.setHintTextColor(pal.textSub);
        search.setBackground(roundBg(pal.cardAlt, 14, alpha(pal.outline, 110)));
        search.setPadding(dp(14), dp(11), dp(14), dp(11));
        return search;
    }

    private ListView pickerList() {
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(6));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setPadding(0, dp(10), 0, dp(6));
        list.setClipToPadding(false);
        return list;
    }

    private TextView pickerNote(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(13.5f);
        v.setTextColor(pal.textSub);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(8), dp(18), dp(8), dp(18));
        return v;
    }

    private void stylePickerDialog(AlertDialog dialog) {
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    roundBg(pal.card, 22, alpha(pal.outline, 110)));
        }
    }

    /** Card row shared by the action/app pickers; the selected row
     *  gets the primary-container fill, bold label and a check. */
    private LinearLayout pickerRow(boolean selected) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        row.setPadding(dp(14), dp(10), dp(10), dp(10));
        row.setBackground(roundBg(
                selected ? pal.primaryContainer : pal.cardAlt, 14,
                selected ? alpha(pal.primary, 90) : 0));
        return row;
    }

    private TextView pickerCheck(boolean selected) {
        TextView v = new TextView(this);
        v.setText("✓");
        v.setTextSize(17f);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(pal.primary);
        v.setGravity(Gravity.CENTER);
        v.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(30),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return v;
    }

    /**
     * Searchable action picker used by trigger assignment, macro
     * steps and per-app/context overrides. "なし" comes first
     * (after the inherit entry on overrides), then
     * "指定アプリを開く", then the rest in Config.ACTIONS order.
     */
    private void showActionPicker(String title, String current,
                                  boolean includeInherit,
                                  boolean excludeMacro, ActionPicked cb) {
        List<ActionEntry> all = new ArrayList<>();
        if (includeInherit) all.add(new ActionEntry(null, "既定に従う（上書き解除）"));
        for (String want : new String[]{"none", "app"}) {
            for (String[] a : Config.ACTIONS) {
                if (want.equals(a[0])) all.add(new ActionEntry(a[0], a[1]));
            }
        }
        for (String[] a : Config.ACTIONS) {
            if ("app".equals(a[0]) || "none".equals(a[0])) continue;
            if (excludeMacro && "macro".equals(a[0])) continue;
            all.add(new ActionEntry(a[0], a[1]));
        }

        LinearLayout box = pickerBox();
        EditText search = pickerSearch(I18n.t("アクション名で検索"));
        box.addView(search);
        ListView list = pickerList();
        List<ActionEntry> filtered = new ArrayList<>(all);
        TextView empty = pickerNote(I18n.t("見つからない"));
        empty.setVisibility(View.GONE);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public Object getItem(int i) { return filtered.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                ActionEntry e = filtered.get(i);
                boolean selected = current == null
                        ? e.id == null : current.equals(e.id);
                LinearLayout row = pickerRow(selected);
                TextView labelView = new TextView(MainActivity.this);
                labelView.setText(e.label);
                labelView.setTextSize(14.5f);
                labelView.setTextColor(selected
                        ? pal.onPrimaryContainer : pal.text);
                labelView.setTypeface(selected
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                row.addView(labelView, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(pickerCheck(selected));
                return row;
            }
        };
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
        box.addView(empty);

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {
                String q = c.toString().trim().toLowerCase(java.util.Locale.ROOT);
                filtered.clear();
                for (ActionEntry e : all) {
                    if (q.isEmpty()
                            || e.label.toLowerCase(java.util.Locale.ROOT).contains(q)
                            || e.labelJa.toLowerCase(java.util.Locale.ROOT).contains(q)
                            || (e.id != null && e.id.contains(q))) {
                        filtered.add(e);
                    }
                }
                empty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
                list.setVisibility(filtered.isEmpty() ? View.GONE : View.VISIBLE);
                adapter.notifyDataSetChanged();
            }
            @Override public void afterTextChanged(Editable e) {}
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(pickerTitle(title))
                .setView(box)
                .setNegativeButton(I18n.t("キャンセル"), null)
                .create();
        list.setOnItemClickListener((parent, view, pos, id) -> {
            ActionEntry e = filtered.get(pos);
            dialog.dismiss();
            cb.onPicked(e.id);
        });
        dialog.show();
        stylePickerDialog(dialog);
        // Start scrolled to the current selection
        for (int i = 0; i < all.size(); i++) {
            ActionEntry e = all.get(i);
            if (current == null ? e.id == null : current.equals(e.id)) {
                final int pos = i;
                list.post(() -> list.setSelection(pos));
                break;
            }
        }
    }

    private void pickAction(String triggerId, Button pick) {
        String cur = Config.action(this, triggerId);
        showActionPicker(Config.triggerLabel(triggerId) + I18n.t(" のアクション"),
                cur, false, false, picked -> {
                    String action = picked;
                    if (action == null) return;
                    if ("app".equals(action) || "app_split".equals(action)
                            || "app_freeform".equals(action)) {
                        pickAppForTrigger(triggerId, pick, action);
                        return;
                    }
                    if ("macro".equals(action)) {
                        editMacro(triggerId, pick);
                        return;
                    }
                    if ("url".equals(action)) {
                        pickUrlForTrigger(triggerId, pick);
                        return;
                    }
                    if ("shell_cmd".equals(action) || "intent".equals(action)
                            || "shortcut".equals(action)) {
                        pickStringForTrigger(triggerId, action, pick);
                        return;
                    }
                    prefs.edit().putString("action_" + triggerId, action).apply();
                    pick.setText(actionButtonText(triggerId));
                    rebuildActiveShortcuts();
                    WatchService.push(this);
                });
    }

    private void pickAppForTrigger(String triggerId, Button pick, String action) {
        pickAppDialog(Config.triggerLabel(triggerId) + I18n.t(" で開くアプリ"),
                Config.appPkg(this, triggerId), (pkg, label) -> {
                    prefs.edit()
                            .putString("action_" + triggerId, action)
                            .putString("appPkg_" + triggerId, pkg)
                            .putString("appLabel_" + triggerId, label)
                            .apply();
                    pick.setText(actionButtonText(triggerId));
                    rebuildActiveShortcuts();
                    WatchService.push(this);
                    toast(label + I18n.t(" を指定した"));
                });
    }

    private void pickUrlForTrigger(String triggerId, Button pick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        EditText input = new EditText(this);
        input.setHint(I18n.t("https://example.com や intent://..."));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(Config.triggerUrl(this, triggerId));
        box.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(Config.triggerLabel(triggerId) + I18n.t(" で開くURL"))
                .setView(box)
                .setPositiveButton(I18n.t("保存"), (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (url.isEmpty()) {
                        toast(I18n.t("URLが空だよ"));
                        return;
                    }
                    if (!url.contains("://")) url = "https://" + url;
                    prefs.edit()
                            .putString("action_" + triggerId, "url")
                            .putString("url_" + triggerId, url)
                            .apply();
                    pick.setText(actionButtonText(triggerId));
                    rebuildActiveShortcuts();
                    WatchService.push(this);
                    toast(I18n.t("URLを設定した"));
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void pickStringForTrigger(String triggerId, String action, Button pick) {
        String kind = "shell_cmd".equals(action) ? "shell" : action;
        String title;
        String hint;
        if ("shell_cmd".equals(action)) {
            title = Config.triggerLabel(triggerId) + I18n.t(" で実行するシェルコマンド");
            hint = I18n.t("例: input keyevent 27");
        } else if ("intent".equals(action)) {
            title = Config.triggerLabel(triggerId) + I18n.t(" で開くIntent URI");
            hint = I18n.t("例: intent:#Intent;action=android.intent.action.VIEW;end");
        } else {
            title = Config.triggerLabel(triggerId) + I18n.t(" で開くショートカット");
            hint = I18n.t("パッケージ名/ショートカットID");
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(Config.triggerString(this, kind, triggerId));
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(I18n.t("保存"), (d, w) -> {
                    String v = input.getText().toString().trim();
                    if (v.isEmpty()) {
                        toast(I18n.t("空だよ"));
                        return;
                    }
                    if ("shortcut".equals(action)) {
                        int slash = v.indexOf('/');
                        if (slash <= 0 || slash == v.length() - 1) {
                            toast(I18n.t("形式が違うよ（パッケージ名/ショートカットID）"));
                            return;
                        }
                    }
                    prefs.edit()
                            .putString("action_" + triggerId, action)
                            .putString(kind + "_" + triggerId, v)
                            .apply();
                    pick.setText(actionButtonText(triggerId));
                    rebuildActiveShortcuts();
                    WatchService.push(this);
                    toast(I18n.t("設定した"));
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }


    private String timeRangeLabel() {
        int start = Config.timeStartMin(this);
        int end = Config.timeEndMin(this);
        return I18n.t("時刻帯を設定（")
                + String.format(java.util.Locale.US, "%02d:%02d", start / 60, start % 60)
                + "–"
                + String.format(java.util.Locale.US, "%02d:%02d", end / 60, end % 60)
                + I18n.t("）");
    }

    private void pickTimeRange() {
        int start = Config.timeStartMin(this);
        new TimePickerDialog(this, (view, hour, minute) -> {
            prefs.edit().putInt("contextTimeStartMin", hour * 60 + minute).apply();
            int end = Config.timeEndMin(this);
            new TimePickerDialog(this, (view2, hour2, minute2) -> {
                prefs.edit().putInt("contextTimeEndMin", hour2 * 60 + minute2).apply();
                if (timeRangeButton != null) {
                    timeRangeButton.setText(timeRangeLabel());
                }
                WatchService.push(this);
                toast(I18n.t("時刻帯を設定した"));
            }, end / 60, end % 60, true).show();
        }, start / 60, start % 60, true).show();
    }

    /** Macro editor: up to 3 steps, each with a delay after it
     *  (0 / 300 / 1000 ms). Step actions cannot themselves be macros. */
    private void editMacro(String triggerId, Button pick) {
        String[][] cur = Config.macroSteps(this, triggerId);
        final String[] stepAction = {"none", "none", "none"};
        final int[] stepDelay = {0, 0, 0};
        for (int i = 0; i < cur.length && i < 3; i++) {
            stepAction[i] = cur[i][0];
            try { stepDelay[i] = Integer.parseInt(cur[i][1]); }
            catch (Exception ignored) {}
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        box.addView(label(
                I18n.t("最大3アクションを順に実行する。指定アプリ・URL・シェル等のパラメータはこのトリガーの設定を共用するよ。"),
                12.5f, true));
        final Button[] stepBtns = new Button[3];
        final Button[] delayBtns = new Button[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Button step = new Button(this);
            step.setAllCaps(false);
            step.setTextSize(13.5f);
            step.setText((idx + 1) + ". " + Config.actionLabel(stepAction[idx]));
            step.setOnClickListener(v -> showActionPicker(
                    I18n.t("マクロのステップ") + (idx + 1),
                    stepAction[idx], false, true, picked -> {
                        if (picked == null) return;
                        stepAction[idx] = picked;
                        step.setText((idx + 1) + ". "
                                + Config.actionLabel(stepAction[idx]));
                    }));
            row.addView(step, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button delay = new Button(this);
            delay.setAllCaps(false);
            delay.setTextSize(13f);
            delay.setText(stepDelay[idx] + "ms");
            delay.setOnClickListener(v -> {
                int[] opts = Config.MACRO_DELAYS;
                int next = opts[0];
                for (int j = 0; j < opts.length; j++) {
                    if (opts[j] == stepDelay[idx]) {
                        next = opts[(j + 1) % opts.length];
                        break;
                    }
                }
                stepDelay[idx] = next;
                delay.setText(next + "ms");
            });
            row.addView(delay);
            stepBtns[i] = step;
            delayBtns[i] = delay;
            box.addView(row);
        }
        new AlertDialog.Builder(this)
                .setTitle(Config.triggerLabel(triggerId) + I18n.t(" のマクロ"))
                .setView(box)
                .setPositiveButton(I18n.t("保存"), (d, w) -> {
                    java.util.List<String[]> steps = new ArrayList<>();
                    for (int i = 0; i < 3; i++) {
                        if (!"none".equals(stepAction[i])) {
                            steps.add(new String[]{stepAction[i],
                                    String.valueOf(stepDelay[i])});
                        }
                    }
                    if (steps.isEmpty()) {
                        toast(I18n.t("マクロが空だよ"));
                        return;
                    }
                    Config.setMacroSteps(this, triggerId,
                            steps.toArray(new String[0][]));
                    prefs.edit().putString("action_" + triggerId, "macro").apply();
                    pick.setText(actionButtonText(triggerId));
                    rebuildActiveShortcuts();
                    WatchService.push(this);
                    toast(I18n.t("マクロを設定した"));
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void learn(String target) {
        if (WatchService.service == null) {
            toast(I18n.t("先に開始してShizukuに接続してね"));
            return;
        }
        Intent i = new Intent(this, WatchService.class)
                .setAction(WatchService.ACTION_LEARN)
                .putExtra(WatchService.EXTRA_TARGET, target);
        startService(i);
        toast(I18n.t("対象ボタンを1回押してね"));
    }

    private void refreshEventView() {
        if (eventView == null || isFinishing() || isDestroyed()) return;
        StringBuilder sb = new StringBuilder();
        synchronized (WatchService.keyEvents) {
            for (String line : WatchService.keyEvents) {
                sb.append(line).append('\n');
            }
        }
        eventView.setText(sb.length() == 0
                ? I18n.t("まだイベントなし（開始してボタンを押すとここに出る）")
                : sb.toString().trim());
    }

    private void buildDiag(LinearLayout page) {
        // Realtime key-event viewer (v0.5.0)
        LinearLayout evCard = card();
        evCard.addView(sectionHeader(I18n.t("リアルタイムイベント")));
        evCard.addView(label(I18n.t("押されたキーコード・デバイス名・判定結果をその場で表示。")
                + I18n.t("未対応端末や新機種のコード調査・バグ報告用。"), 12.5f, true));
        eventView = label("", 12f, true);
        eventView.setTypeface(Typeface.MONOSPACE);
        eventView.setTextIsSelectable(true);
        evCard.addView(eventView);
        evCard.addView(outlinedButton(I18n.t("イベントをコピー"), () -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(
                        "colorkeys-events", eventView.getText()));
                toast(I18n.t("コピーした"));
            }
        }));
        page.addView(evCard);
        refreshEventView();

        LinearLayout card = card();
        card.addView(sectionHeader(I18n.t("診断ログ")));
        diagView = label("", 12f, true);
        diagView.setTypeface(Typeface.MONOSPACE);
        diagView.setTextIsSelectable(true);
        card.addView(diagView);
        card.addView(tonalButton(I18n.t("更新"), this::refreshDiag));
        card.addView(outlinedButton(I18n.t("診断をコピー"), () -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("colorkeys", diagView.getText()));
                toast(I18n.t("コピーした"));
            }
        }));
        page.addView(card);
    }

    private void refreshDiag() {
        IKeyService s = WatchService.service;
        if (s == null) {
            if (diagView != null) diagView.setText(I18n.t("未接続（開始してね）"));
            return;
        }
        new Thread(() -> {
            try {
                String st = s.status();
                handler.post(() -> {
                    if (isFinishing() || isDestroyed() || diagView == null) return;
                    diagView.setText(st);
                });
            } catch (Exception e) {
                handler.post(() -> {
                    if (isFinishing() || isDestroyed() || diagView == null) return;
                    diagView.setText(I18n.t("取得失敗: ") + e.getMessage());
                });
            }
        }).start();
    }

    private void pickLanguage() {
        String[] labels = {I18n.t("システムに従う"), I18n.t("日本語"), "English"};
        String[] values = {"system", "ja", "en"};
        String cur = prefs.getString("language", "system");
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("言語"))
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    prefs.edit().putString("language", values[which]).apply();
                    I18n.init(this);
                    recreate();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void buildSettings(LinearLayout page) {
        // Connection mode + OS profile (v0.6.0)
        LinearLayout connCard = card();
        connCard.addView(sectionHeader(I18n.t("接続方式・OS")));
        connCard.addView(label(I18n.t("OSプロファイル：")
                + OsProfile.label(OsProfile.current(this))
                + (OsProfile.isManual(this) ? I18n.t("（手動）")
                        : I18n.t("（自動判定）")), 13.5f, false));
        connCard.addView(tonalButton(I18n.t("OSプロファイルを切り替える"),
                this::pickOsProfile));
        connCard.addView(label(I18n.t("接続方式：")
                + connectionModeLabel(Config.connectionMode(this)), 13.5f, false));
        connCard.addView(tonalButton(I18n.t("接続方式を選ぶ（Shizuku / root / ワイヤレス）"),
                this::pickConnectionMode));
        connCard.addView(tonalButton(I18n.t("ワイヤレスデバッグでペアリング"),
                this::showWirelessPairing));
        connCard.addView(label(I18n.t("rootは再起動後もShizukuなしで戻る。ワイヤレスは端末自身のadbdへペアリングして接続する（PC不要）。"),
                12.5f, true));
        page.addView(connCard);

        // Language
        LinearLayout langCard = card();
        langCard.addView(sectionHeader(I18n.t("言語")));
        String langPref = prefs.getString("language", "system");
        String langLabel = "en".equals(langPref) ? "English"
                : "ja".equals(langPref) ? I18n.t("日本語")
                : I18n.t("システムに従う");
        langCard.addView(label(langLabel, 13.5f, false));
        langCard.addView(tonalButton(I18n.t("言語"), this::pickLanguage));
        page.addView(langCard);

        // Smart Protection & Exclusions
        LinearLayout smartCard = card();
        smartCard.addView(sectionHeader(I18n.t("誤動作防止・スマート制御")));
        smartCard.addView(switchRow("pocketGuard", true,
                I18n.t("ポケット誤動作防止（近接センサー）"),
                I18n.t("ポケットやバッグの中で遮蔽されている間は物理キーを無効化")));
        smartCard.addView(switchRow("screenOffKeys", true,
                I18n.t("画面消灯中も物理キーを有効化"),
                I18n.t("OFFにするとスリープ中のアクションボタン・カメラボタン誤爆を防ぐ")));

        keepAwakeStatusLabel = label(
                I18n.t("画面常時点灯：")
                        + (prefs.getBoolean("keepAwakeOn", false) ? "ON" : "OFF"),
                13.5f, false);
        smartCard.addView(keepAwakeStatusLabel);
        excludedAppsLabel = label("", 13.5f, false);
        updateExcludedAppsLabel();
        smartCard.addView(excludedAppsLabel);
        smartCard.addView(tonalButton(I18n.t("除外アプリを選択（ゲーム・カメラ等）"),
                this::pickExcludedAppsDialog));
        page.addView(smartCard);

        // CN wallet hard disable (opt-in, default off; shown for
        // every profile that has wallet candidates)
        LinearLayout walletCard = card();
        String walletOs = OsProfile.current(this);
        if (!OsProfile.walletGuard(walletOs)) {
            walletCard.setVisibility(View.GONE);
        }
        walletCard.addView(sectionHeader(I18n.t("電源2回押しと中華ウォレット")));
        walletCard.addView(label(
                I18n.t("電源2回押し／3回押しにアクションを設定していると、発火と同時に")
                + I18n.t("中華ウォレット（")
                + String.join(", ", OsProfile.walletPkgs(walletOs))
                + I18n.t("）を強制終了して、")
                + I18n.t("約2.5秒見張って再起動したらまた止めるよ。")
                + I18n.t("ウォレットを開く割り当てのときは除去しない。"),
                12.5f, true));
        walletCard.addView(switchRow("disableCnWallet", false,
                I18n.t("中華ウォレットを完全に無効化"),
                I18n.t("ONにするとウォレットアプリ自体が使えなくなる")
                + I18n.t("（NFC決済等に影響する可能性）。")
                + I18n.t("サービスを止めても無効化は戻らないけど、")
                + I18n.t("このトグルをOFFにすればいつでも戻せる。")
                + I18n.t("ONの間はウォレットを開く割り当てでも開けない。")
                + I18n.t("反映にはサービスの稼働が必要。")));
        page.addView(walletCard);

        // Background / task-kill tweaks for OriginOS (v0.6.0).
        // Command specs adapted from cameleonnbss/originos-toolkit
        // (MIT License, Copyright (c) 2026 cameleonnbss); no code
        // copied, commands re-implemented here. Fixed command
        // strings only -- nothing user-supplied reaches the shell,
        // and these prefs are deliberately kept out of the
        // export/import JSON and the configure push, so importing
        // settings can never trigger them (TM-002). Execution goes
        // through the existing IKeyService.shell() route shared by
        // Shizuku / root / wireless; when not connected nothing runs.
        LinearLayout originBgCard = card();
        LinearLayout originBgHead = new LinearLayout(this);
        originBgHead.setOrientation(LinearLayout.HORIZONTAL);
        originBgHead.setGravity(Gravity.CENTER_VERTICAL);
        originBgHead.addView(sectionHeader(
                I18n.t("バックグラウンド／タスクキル（OriginOS）")));
        originBgHead.addView(badge(I18n.t("OriginOS専用")));
        originBgCard.addView(originBgHead);
        originBgCard.addView(label(
                I18n.t("OriginOS専用の節だよ（cameleonnbss/originos-toolkit由来）。")
                + I18n.t("他OSでもコマンド自体は送れるけど、効果はOriginOS前提で未検証。")
                + I18n.t("実行にはサービスの稼働（Shizuku / root / ワイヤレス接続）が必要で、")
                + I18n.t("未接続時は実行しない。"),
                12.5f, true));
        originMaxCachedSwitch = new ColorSwitch(this,
                prefs.getBoolean("originMaxCached64", false));
        originBgCard.addView(originSwitchRow(originMaxCachedSwitch,
                I18n.t("キャッシュプロセス上限を64にする"),
                I18n.t("OriginOSのメモリキラー対策（max_cached_processes=64）。")
                + I18n.t("反映には再起動が必要。OFFで設定を削除して既定に戻す。")));
        originMaxCachedValue = label("", 12.5f, true);
        originBgCard.addView(originMaxCachedValue);
        originMaxCachedSwitch.setOnCheckedChangeListener((v, checked) ->
                applyOriginToggle(originMaxCachedSwitch, "originMaxCached64",
                        checked,
                        "device_config put activity_manager max_cached_processes 64",
                        "device_config delete activity_manager max_cached_processes",
                        I18n.t("上限を64にしたよ。再起動で反映される"),
                        I18n.t("設定を削除して既定に戻したよ。再起動で反映される")));
        originStandbySwitch = new ColorSwitch(this,
                prefs.getBoolean("originAppStandby", false));
        originBgCard.addView(originSwitchRow(originStandbySwitch,
                I18n.t("アプリスタンバイを有効化"),
                I18n.t("app_standby_enabled=1 にする。OFFで0に戻す。")));
        originStandbyValue = label("", 12.5f, true);
        originBgCard.addView(originStandbyValue);
        originStandbySwitch.setOnCheckedChangeListener((v, checked) ->
                applyOriginToggle(originStandbySwitch, "originAppStandby",
                        checked,
                        "settings put global app_standby_enabled 1",
                        "settings put global app_standby_enabled 0",
                        I18n.t("アプリスタンバイを有効化したよ"),
                        I18n.t("アプリスタンバイを無効化したよ")));
        originBgCard.addView(outlinedButton(I18n.t("現在値を更新"),
                this::refreshOriginBgValues));
        originBgCard.addView(tonalButton(
                I18n.t("バックグラウンドアプリをすべて終了（am kill-all）"),
                () -> confirmOriginOneShot(
                        I18n.t("バックグラウンドアプリをすべて終了"),
                        I18n.t("バックグラウンドのアプリをすべて終了するよ（am kill-all）。")
                        + I18n.t("未保存のデータが失われたり、音楽再生・通知・")
                        + I18n.t("ColorKeys自体のサービスが止まったりする可能性がある。")
                        + I18n.t("元に戻せない一回限りの操作だよ。"),
                        "am kill-all",
                        I18n.t("バックグラウンドアプリを終了したよ"))));
        originBgCard.addView(tonalButton(
                I18n.t("Dozeへ強制移行（実験的）"),
                () -> confirmOriginOneShot(
                        I18n.t("Dozeへ強制移行（実験的）"),
                        I18n.t("端末を強制的にDoze（省電力アイドル）へ入れる")
                        + I18n.t("実験的な操作だよ（dumpsys deviceidle force-idle）。")
                        + I18n.t("通知や同期が遅れる可能性がある。")
                        + I18n.t("画面点灯や充電で解除される場合があるけど、保証はないよ。"),
                        "dumpsys deviceidle force-idle",
                        I18n.t("Dozeへ強制移行したよ"))));
        page.addView(originBgCard);
        refreshOriginBgValues();

        // Nav-bar detection band + CTS fullscreen rule (v0.5.0)
        LinearLayout navCard = card();
        navCard.addView(sectionHeader(I18n.t("ナビバー検知位置")));
        navCard.addView(label(
                I18n.t("ナビバー長押し／2回押しの検知帯。既定（奥行き100%・幅60%・")
                + I18n.t("位置ずれ0%）が従来の固定帯。横向きでも追随する。")
                + I18n.t("診断タブのリアルタイムイベントで触れた位置を確認できる。"),
                12.5f, true));
        navCard.addView(sliderRow("navBandDepthScale", 100, 50, 250,
                I18n.t("検知帯の奥行き"), "%"));
        navCard.addView(sliderRow("navBandWidthPct", 60, 20, 100,
                I18n.t("検知帯の幅"), "%"));
        navCard.addView(sliderRow("navBandOffsetPct", 0, -30, 30,
                I18n.t("検知帯の位置ずれ（左右）"), "%"));
        navCard.addView(filledButton(I18n.t("バー位置を重ねて調整（特別UI）"),
                this::showBarAdjustUi));
        navCard.addView(switchRow("ctsNavBarOnly", true,
                I18n.t("全画面ではかこって検索を起動しない"),
                I18n.t("ON（既定）だと全画面（ナビバー非表示）ではジェスチャー長押し／")
                + I18n.t("2回押しでかこって検索が起動しない。電源2回押し等は対象外。")));
        page.addView(navCard);

        // Haptics & Timing
        LinearLayout card = card();
        card.addView(sectionHeader(I18n.t("触覚フィードバック・判定タイミング")));
        card.addView(switchRow("vibrate", true, I18n.t("発動時にバイブレーション"), null));
        card.addView(switchRow("feedbackToast", false,
                I18n.t("発動時にトースト表示"), I18n.t("「トリガー → アクション」を短く表示する")));
        card.addView(switchRow("islandFeedback", true,
                I18n.t("発動時に島表示"),
                I18n.t("画面上部に小さな島型ポップアップを約1秒表示（オーバーレイ許可が必要）")));
        islandOverlayBtn = tonalButton(I18n.t("島表示のオーバーレイを許可"), () -> {
            try {
                startActivity(new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                toast(I18n.t("設定を開けなかった"));
            }
        });
        islandOverlayBtn.setVisibility(
                Settings.canDrawOverlays(this) ? View.GONE : View.VISIBLE);
        card.addView(islandOverlayBtn);

        hapticStyleLabel = label("", 13.5f, false);
        updateHapticStyleLabel();
        card.addView(hapticStyleLabel);
        card.addView(tonalButton(I18n.t("振動パターンを選択"), this::pickHapticStyle));

        card.addView(sliderRow("vibrateMs", 28, 10, 150, I18n.t("振動の長さ"), "ms"));
        card.addView(sliderRow("navHoldMs", 350, 200, 800, I18n.t("ナビバー長押し判定"), "ms"));
        card.addView(sliderRow("navHoldRampDelayMs", 180, 0, 500,
                I18n.t("ナビバー長押しの振動開始までの猶予"), "ms"));
        card.addView(label(
                I18n.t("短いタッチやダブルタップの1回目では振動せず、猶予後に強くなる"),
                12f, true));
        card.addView(sliderRow("longMs", 500, 300, 1000, I18n.t("ボタン長押し判定"), "ms"));
        card.addView(sliderRow("doubleMs", 350, 200, 600, I18n.t("2回押しの間隔"), "ms"));
        card.addView(sliderRow("navDoubleMs", 350, 200, 800,
                I18n.t("ナビバー2回押しの間隔"), "ms"));
        card.addView(sliderRow("cooldownMs", 0, 0, 1500,
                I18n.t("連続発動クールダウン（0で無効）"), "ms"));
        card.addView(switchRow("autoStart", false,
                I18n.t("再起動後に自動開始（Shizuku再起動後）"), null));
        page.addView(card);

        // Default App
        LinearLayout appCard = card();
        appCard.addView(sectionHeader(I18n.t("指定アプリ（既定）")));
        appCard.addView(label(
                I18n.t("トリガー側で個別アプリが未選択のときに使う既定のアプリ。"), 13.5f, true));
        String label = prefs.getString("customAppLabel", "");
        defaultAppLabel = label(label == null || label.isEmpty()
                ? I18n.t("既定：未選択") : I18n.t("既定：") + label, 13.5f, false);
        appCard.addView(defaultAppLabel);
        appCard.addView(tonalButton(I18n.t("既定のアプリを選ぶ"), () ->
                pickAppDialog(I18n.t("既定で開くアプリ"),
                        prefs.getString("customAppPkg", ""), (pkg, appLabel) -> {
                            prefs.edit()
                                    .putString("customAppPkg", pkg)
                                    .putString("customAppLabel", appLabel)
                                    .apply();
                            if (defaultAppLabel != null) {
                                defaultAppLabel.setText(I18n.t("既定：") + appLabel);
                            }
                            rebuildActiveShortcuts();
                            toast(appLabel + I18n.t(" を既定にした"));
                        })));
        page.addView(appCard);

        // Per-app / per-context overrides (v0.4.0)
        LinearLayout ovCard = card();
        ovCard.addView(sectionHeader(I18n.t("アプリ別・状況別の割り当て")));
        ovCard.addView(label(
                I18n.t("優先順位は アプリ別 ＞ 画面OFF ＞ 横向き ＞ 時刻帯 ＞ Bluetooth接続中 ＞ Wi-Fi接続中 ＞ 充電中 ＞ 既定。")
                + I18n.t("「なし」を選ぶとそのアプリ／状況では発火しない。")
                + I18n.t("アプリ別割り当ては除外アプリより優先される。")
                + I18n.t("指定アプリ・URL・シェル等のパラメータはトリガー側の設定を共用する。"),
                12.5f, true));
        ovCard.addView(label(I18n.t("アプリ別"), 14f, false));
        appOverridesBox = new LinearLayout(this);
        appOverridesBox.setOrientation(LinearLayout.VERTICAL);
        ovCard.addView(appOverridesBox);
        ovCard.addView(tonalButton(I18n.t("アプリ別割り当てを追加"), () ->
                pickAppDialog(I18n.t("割り当てを変えるアプリ"), "", (pkg, appLabel) ->
                        pickTriggerDialog(appLabel + I18n.t(" での割り当て"), trig ->
                                pickOverrideAction(
                                        appLabel + " / " + Config.triggerLabel(trig),
                                        null, act -> {
                                            Config.setOverride(this, "appOverrides",
                                                    pkg, trig, act);
                                            rebuildOverrides();
                                            WatchService.push(this);
                                        })))));
        ovCard.addView(label(I18n.t("状況別"), 14f, false));
        contextOverridesBox = new LinearLayout(this);
        contextOverridesBox.setOrientation(LinearLayout.VERTICAL);
        ovCard.addView(contextOverridesBox);
        for (String[] ctx : Config.CONTEXTS) {
            String ctxKey = ctx[0];
            String ctxLabel = I18n.t(ctx[1]);
            ovCard.addView(tonalButton(ctxLabel + I18n.t("の割り当てを追加"), () ->
                    pickTriggerDialog(ctxLabel + I18n.t("の割り当て"), trig ->
                            pickOverrideAction(
                                    ctxLabel + " / " + Config.triggerLabel(trig),
                                    null, act -> {
                                        Config.setOverride(this, "contextOverrides",
                                                ctxKey, trig, act);
                                        rebuildOverrides();
                                        WatchService.push(this);
                                    }))));
        }
        Button timeBtn = tonalButton(timeRangeLabel(), () -> pickTimeRange());
        timeRangeButton = timeBtn;
        ovCard.addView(timeBtn);
        rebuildOverrides();
        page.addView(ovCard);

        // Media target app
        LinearLayout mediaCard = card();
        mediaCard.addView(sectionHeader(I18n.t("メディア操作の対象アプリ")));
        mediaCard.addView(label(
                I18n.t("再生・曲送り・10秒送り等を送るアプリを指定できる。")
                + I18n.t("未指定なら従来通り前面のメディアセッションへ送る。")
                + I18n.t("指定アプリのセッションが無いときは従来方式にフォールバックする。"),
                12.5f, true));
        mediaTargetLabel = label("", 13.5f, false);
        updateMediaTargetLabel();
        mediaCard.addView(mediaTargetLabel);
        mediaCard.addView(tonalButton(I18n.t("対象アプリを選ぶ"), () ->
                pickAppDialog(I18n.t("メディア操作の対象アプリ"),
                        prefs.getString("mediaTargetPkg", ""), (pkg, appLabel) -> {
                            prefs.edit().putString("mediaTargetPkg", pkg)
                                    .putString("mediaTargetLabel", appLabel).apply();
                            updateMediaTargetLabel();
                            toast(appLabel + I18n.t(" を対象にした"));
                        })));
        mediaCard.addView(outlinedButton(I18n.t("対象指定を解除（従来通り）"), () -> {
            prefs.edit().remove("mediaTargetPkg").remove("mediaTargetLabel").apply();
            updateMediaTargetLabel();
            toast(I18n.t("対象指定を解除した"));
        }));
        page.addView(mediaCard);

        // Backup
        LinearLayout backup = card();
        backup.addView(sectionHeader(I18n.t("設定の書き出し / 読み込み")));
        backup.addView(label(
                I18n.t("設定をJSONでクリップボードへ書き出す／クリップボードから読み込む。"), 13.5f, true));
        backup.addView(tonalButton(I18n.t("設定を書き出す（コピー）"), this::exportSettings));
        backup.addView(tonalButton(I18n.t("設定を読み込む（貼り付け）"), this::importSettings));
        backup.addView(outlinedButton(I18n.t("設定を初期状態に戻す"), this::resetSettings));
        page.addView(backup);

        LinearLayout credits = card();
        credits.addView(sectionHeader(I18n.t("クレジット")));
        credits.addView(label(
                "Shizuku（RikkaApps）— Apache License 2.0\n"
                + "AndroidLiquidGlassView 1.0.5（Donny Yang）— MIT License\n"
                + "libsu（topjohnwu）— Apache License 2.0\n"
                + "libadb-android / spake2-android（Muntashir Akon）— Apache License 2.0\n"
                + "Bouncy Castle — MIT-style License\n"
                + I18n.t("かこって検索の呼び出し方式は MiCTS（parallelcc、GPL-3.0）の公開情報を参照\n")
                + I18n.t("Snap Keyのログ検知は SnapKey Mapper（Damien-llado、MIT）の公開情報を参照\n")
                + I18n.t("originos-toolkit（cameleonnbss）— MIT License（バックグラウンド／タスクキル節のコマンド仕様を参照、コードは含まない）"),
                12.5f, true));
        page.addView(credits);

        LinearLayout support = card();
        support.addView(sectionHeader(I18n.t("サポート")));
        support.addView(label(
                I18n.t("バグ報告や要望はGitHub Issueへ。診断タブの「診断をコピー」で")
                + I18n.t("コピーした内容を貼ってもらえると助かる。個人情報は書かないでね。"),
                12.5f, true));
        support.addView(tonalButton(I18n.t("バグ報告・要望（GitHub Issue）"), () ->
                openLink("https://github.com/kabukabu-a11y/ColorKeys/issues")));
        support.addView(outlinedButton(I18n.t("GitHubでスターを押す"), () ->
                openLink("https://github.com/kabukabu-a11y/ColorKeys")));
        page.addView(support);
    }

    // ---- OriginOS background / task-kill section helpers ----

    private LinearLayout originSwitchRow(ColorSwitch sw, String text,
                                         String subText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.setTextColor(pal.text);
        col.addView(tv);
        TextView sub = new TextView(this);
        sub.setText(subText);
        sub.setTextSize(12f);
        sub.setTextColor(pal.textSub);
        sub.setPadding(0, dp(2), 0, 0);
        col.addView(sub);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sw.setContentDescription(text);
        row.setMinimumHeight(dp(48));
        row.setClickable(true);
        row.setOnClickListener(v -> sw.toggle());
        row.addView(sw);
        return row;
    }

    /** Read the two toggle values back from the device and show
     *  them; also syncs the switches (silently) to reality. */
    private void refreshOriginBgValues() {
        if (originMaxCachedValue == null || originStandbyValue == null) return;
        IKeyService svc = WatchService.service;
        if (svc == null) {
            String un = I18n.t("現在値：未接続（開始して接続すると読める）");
            originMaxCachedValue.setText(un);
            originStandbyValue.setText(un);
            return;
        }
        final int gen = ++originBgGen;
        new Thread(() -> {
            String max, standby;
            try {
                max = svc.shell("device_config get activity_manager"
                        + " max_cached_processes");
                standby = svc.shell("settings get global app_standby_enabled");
            } catch (Exception e) {
                max = standby = "error: " + e;
            }
            final String fMax = max == null ? "" : max.trim();
            final String fStandby = standby == null ? "" : standby.trim();
            handler.post(() -> {
                if (gen != originBgGen || isFinishing() || isDestroyed()
                        || originMaxCachedValue == null) return;
                originMaxCachedValue.setText(I18n.t("現在値：")
                        + originValueText(fMax));
                originStandbyValue.setText(I18n.t("現在値：")
                        + originValueText(fStandby));
                // Reflect the device, not just our pref: the value
                // may have been set outside ColorKeys.
                if (!isShellFailure(fMax)) {
                    boolean on = "64".equals(fMax);
                    if (originMaxCachedSwitch != null) {
                        originMaxCachedSwitch.setCheckedSilent(on);
                    }
                    prefs.edit().putBoolean("originMaxCached64", on).apply();
                }
                if (!isShellFailure(fStandby)) {
                    boolean on = "1".equals(fStandby);
                    if (originStandbySwitch != null) {
                        originStandbySwitch.setCheckedSilent(on);
                    }
                    prefs.edit().putBoolean("originAppStandby", on).apply();
                }
            });
        }).start();
    }

    private static boolean isShellFailure(String out) {
        if (out == null || out.isEmpty()) return false;
        String low = out.toLowerCase(java.util.Locale.US);
        return low.startsWith("error")
                || low.contains("exception")
                || low.contains("permission denied")
                || low.contains("not found")
                || low.contains("unknown command");
    }

    private String originValueText(String v) {
        if (v == null || v.isEmpty() || "null".equals(v)) {
            return I18n.t("未設定（既定）");
        }
        if (isShellFailure(v)) return I18n.t("取得失敗");
        return v;
    }

    private void applyOriginToggle(ColorSwitch sw, String prefKey,
                                   boolean checked, String onCmd,
                                   String offCmd, String onMsg,
                                   String offMsg) {
        IKeyService svc = WatchService.service;
        if (svc == null || originBgBusy) {
            sw.setCheckedSilent(!checked);
            toast(svc == null
                    ? I18n.t("未接続だよ。先に開始して接続してね（実行していない）")
                    : I18n.t("実行中だよ。少し待ってね"));
            return;
        }
        originBgBusy = true;
        final String cmd = checked ? onCmd : offCmd;
        new Thread(() -> {
            String out;
            try {
                out = svc.shell(cmd);
            } catch (Exception e) {
                out = "error: " + e;
            }
            final String fOut = out == null ? "" : out.trim();
            handler.post(() -> {
                originBgBusy = false;
                if (isFinishing() || isDestroyed()) return;
                if (isShellFailure(fOut)) {
                    sw.setCheckedSilent(!checked);
                    toast(I18n.t("実行に失敗した: ") + fOut);
                } else {
                    prefs.edit().putBoolean(prefKey, checked).apply();
                    toast(checked ? onMsg : offMsg);
                }
                refreshOriginBgValues();
            });
        }).start();
    }

    private void confirmOriginOneShot(String title, String warning,
                                      String cmd, String okMsg) {
        if (WatchService.service == null) {
            toast(I18n.t("未接続だよ。先に開始して接続してね（実行していない）"));
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(warning)
                .setPositiveButton(I18n.t("実行する"), (d, which) -> {
                    IKeyService svc = WatchService.service;
                    if (svc == null || originBgBusy) {
                        toast(svc == null
                                ? I18n.t("未接続だよ。先に開始して接続してね（実行していない）")
                                : I18n.t("実行中だよ。少し待ってね"));
                        return;
                    }
                    originBgBusy = true;
                    new Thread(() -> {
                        String out;
                        try {
                            out = svc.shell(cmd);
                        } catch (Exception e) {
                            out = "error: " + e;
                        }
                        final String fOut = out == null ? "" : out.trim();
                        handler.post(() -> {
                            originBgBusy = false;
                            if (isFinishing() || isDestroyed()) return;
                            toast(isShellFailure(fOut)
                                    ? I18n.t("実行に失敗した: ") + fOut
                                    : okMsg);
                        });
                    }).start();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void openLink(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast(I18n.t("リンクを開けなかった"));
        }
    }

    private interface TriggerPicked { void onPicked(String triggerId); }
    private interface OverridePicked { void onPicked(String actionOrNull); }

    private void pickTriggerDialog(String title, TriggerPicked cb) {
        String os = OsProfile.current(this);
        List<String> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (String[] t : Config.TRIGGERS) {
            if (!OsProfile.triggerVisible(os, t[0], t[2])) continue;
            ids.add(t[0]);
            labels.add(I18n.t(t[1]));
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels.toArray(new String[0]),
                        (d, which) -> cb.onPicked(ids.get(which)))
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    /** Action picker for overrides; first entry = inherit (null). */
    private void pickOverrideAction(String title, String current, OverridePicked cb) {
        showActionPicker(title, current, true, false, cb::onPicked);
    }

    private String appLabelForPkg(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return String.valueOf(pm.getApplicationLabel(
                    pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) {
            return pkg;
        }
    }

    private void rebuildOverrides() {
        rebuildOverrideBox(appOverridesBox, "appOverrides", true);
        rebuildOverrideBox(contextOverridesBox, "contextOverrides", false);
    }

    private void rebuildOverrideBox(LinearLayout box, String prefKey, boolean appKind) {
        if (box == null) return;
        box.removeAllViews();
        JSONObject root = Config.overridesJson(this, prefKey);
        int count = 0;
        java.util.Iterator<String> outer = root.keys();
        while (outer.hasNext()) {
            String outerKey = outer.next();
            JSONObject inner = root.optJSONObject(outerKey);
            if (inner == null) continue;
            String outerLabel = appKind ? appLabelForPkg(outerKey) : outerKey;
            if (!appKind) {
                for (String[] ctx : Config.CONTEXTS) {
                    if (ctx[0].equals(outerKey)) outerLabel = I18n.t(ctx[1]);
                }
            }
            java.util.Iterator<String> it = inner.keys();
            while (it.hasNext()) {
                String trig = it.next();
                String act = inner.optString(trig, "none");
                count++;
                Button row = new Button(this);
                row.setAllCaps(false);
                row.setTextSize(13f);
                row.setTextColor(pal.text);
                row.setBackground(roundBg(pal.cardAlt, 12));
                row.setText(outerLabel + " / " + Config.triggerLabel(trig)
                        + " → " + Config.actionLabel(act));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(6);
                row.setLayoutParams(lp);
                String fOuter = outerKey;
                String fLabel = outerLabel;
                row.setOnClickListener(v -> pickOverrideAction(
                        fLabel + " / " + Config.triggerLabel(trig), act, picked -> {
                            Config.setOverride(this, prefKey, fOuter, trig, picked);
                            rebuildOverrides();
                            WatchService.push(this);
                        }));
                box.addView(row);
            }
        }
        if (count == 0) {
            box.addView(label(I18n.t("まだ無いよ。"), 12.5f, true));
        }
    }

    private void updateMediaTargetLabel() {
        if (mediaTargetLabel == null) return;
        String pkg = prefs.getString("mediaTargetPkg", "");
        String label = prefs.getString("mediaTargetLabel", "");
        mediaTargetLabel.setText(pkg == null || pkg.isEmpty()
                ? I18n.t("対象：未指定（従来通り）")
                : I18n.t("対象：") + (label == null || label.isEmpty() ? pkg : label));
    }

    private void updateExcludedAppsLabel() {
        if (excludedAppsLabel == null) return;
        Set<String> set = Config.excludedPackages(this);
        excludedAppsLabel.setText(set.isEmpty()
                ? I18n.t("除外アプリ：なし（全アプリで動作）")
                : I18n.t("除外アプリ：") + set.size() + I18n.t("件のアプリ起動中はトリガーを自動停止"));
    }

    private void updateHapticStyleLabel() {
        if (hapticStyleLabel == null) return;
        int idx = clampInt(prefs.getInt("hapticStyle", 0), 0, Config.HAPTIC_STYLES.length - 1);
        hapticStyleLabel.setText(I18n.t("振動パターン：") + I18n.t(Config.HAPTIC_STYLES[idx]));
    }

    private void pickHapticStyle() {
        int cur = clampInt(prefs.getInt("hapticStyle", 0), 0, Config.HAPTIC_STYLES.length - 1);
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("触覚フィードバックのパターン"))
                .setSingleChoiceItems(Config.hapticStyleLabels(), cur, (d, which) -> {
                    prefs.edit().putInt("hapticStyle", which).apply();
                    updateHapticStyleLabel();
                    d.dismiss();
                })
                .show();
    }

    private void pickExcludedAppsDialog() {
        // Show the dialog immediately with an in-dialog loading note
        // (a toast used to cover the bottom of the list); the list
        // fills in when loading finishes and the note disappears.
        Set<String> selected = new LinkedHashSet<>(Config.excludedPackages(this));
        LinearLayout box = pickerBox();
        EditText search = pickerSearch(I18n.t("除外するアプリ名で検索"));
        box.addView(search);
        TextView loading = pickerNote(I18n.t("アプリ一覧を読み込み中…"));
        box.addView(loading);
        TextView empty = pickerNote(I18n.t("見つからない"));
        empty.setVisibility(View.GONE);
        box.addView(empty);

        ListView list = pickerList();
        list.setVisibility(View.GONE);
        List<AppEntry> all = new ArrayList<>();
        List<AppEntry> filtered = new ArrayList<>();
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public Object getItem(int i) { return filtered.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                AppEntry e = filtered.get(i);
                boolean checked = selected.contains(e.pkg);
                LinearLayout row = pickerRow(checked);
                ImageView iconView = new ImageView(MainActivity.this);
                iconView.setImageDrawable(e.icon);
                row.addView(iconView, new LinearLayout.LayoutParams(dp(38), dp(38)));
                TextView labelView = new TextView(MainActivity.this);
                labelView.setText(e.label);
                labelView.setTextSize(14.5f);
                labelView.setTextColor(checked
                        ? pal.onPrimaryContainer : pal.text);
                labelView.setTypeface(checked
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                labelView.setPadding(dp(12), 0, dp(8), 0);
                labelView.setMaxLines(1);
                row.addView(labelView, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                CheckBox cb = new CheckBox(MainActivity.this);
                cb.setClickable(false);
                cb.setFocusable(false);
                cb.setChecked(checked);
                row.addView(cb);
                return row;
            }
        };
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(400)));

        Runnable refilter = () -> {
            String q = search.getText().toString().trim()
                    .toLowerCase(java.util.Locale.ROOT);
            filtered.clear();
            for (AppEntry e : all) {
                if (q.isEmpty()
                        || e.label.toLowerCase(java.util.Locale.ROOT).contains(q)
                        || e.pkg.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                    filtered.add(e);
                }
            }
            boolean loaded = loading.getVisibility() != View.VISIBLE;
            empty.setVisibility(loaded && filtered.isEmpty()
                    ? View.VISIBLE : View.GONE);
            list.setVisibility(loaded && !filtered.isEmpty()
                    ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {
                refilter.run();
            }
            @Override public void afterTextChanged(Editable e) {}
        });
        list.setOnItemClickListener((parent, view, pos, id) -> {
            AppEntry e = filtered.get(pos);
            if (selected.contains(e.pkg)) selected.remove(e.pkg);
            else selected.add(e.pkg);
            adapter.notifyDataSetChanged();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(pickerTitle(I18n.t("除外アプリの選択")))
                .setView(box)
                .setPositiveButton(I18n.t("保存"), (d, w) -> {
                    Config.setExcludedPackages(this, selected);
                    updateExcludedAppsLabel();
                    WatchService.push(this);
                    toast(I18n.t("除外アプリを保存した（") + selected.size() + I18n.t("件）"));
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .create();
        dialog.show();
        stylePickerDialog(dialog);

        new Thread(() -> {
            List<AppEntry> loadedApps = loadApps();
            handler.post(() -> {
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                all.clear();
                all.addAll(loadedApps);
                loading.setVisibility(View.GONE);
                refilter.run();
            });
        }).start();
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

    private volatile List<AppEntry> appCache;
    private final Object appCacheLock = new Object();

    private List<AppEntry> loadApps() {
        List<AppEntry> cached = appCache;
        if (cached != null) return cached;
        synchronized (appCacheLock) {
            if (appCache != null) return appCache;
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> infos = pm.queryIntentActivities(main, 0);
            List<AppEntry> apps = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (ResolveInfo ri : infos) {
                if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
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
            appCache = Collections.unmodifiableList(apps);
            return appCache;
        }
    }

    private void pickAppDialog(String title, String currentPkg, AppPicked cb) {
        // Show the dialog immediately with an in-dialog loading note
        // (a toast used to cover the bottom of the list); the list
        // fills in when loading finishes and the note disappears.
        LinearLayout box = pickerBox();
        EditText search = pickerSearch(I18n.t("アプリ名・パッケージ名で検索"));
        box.addView(search);
        TextView loading = pickerNote(I18n.t("アプリ一覧を読み込み中…"));
        box.addView(loading);
        TextView empty = pickerNote(I18n.t("見つからない"));
        empty.setVisibility(View.GONE);
        box.addView(empty);

        ListView list = pickerList();
        list.setVisibility(View.GONE);
        List<AppEntry> all = new ArrayList<>();
        List<AppEntry> filtered = new ArrayList<>();
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public Object getItem(int i) { return filtered.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                AppEntry e = filtered.get(i);
                boolean current = e.pkg.equals(currentPkg);
                LinearLayout row = pickerRow(current);
                ImageView iconView = new ImageView(MainActivity.this);
                iconView.setImageDrawable(e.icon);
                row.addView(iconView, new LinearLayout.LayoutParams(dp(40), dp(40)));
                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(dp(12), 0, dp(4), 0);
                TextView labelView = new TextView(MainActivity.this);
                labelView.setText(e.label);
                labelView.setTextSize(15f);
                labelView.setTextColor(current
                        ? pal.onPrimaryContainer : pal.text);
                labelView.setTypeface(current
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                labelView.setMaxLines(1);
                texts.addView(labelView);
                TextView pkgView = new TextView(MainActivity.this);
                pkgView.setText(e.pkg);
                pkgView.setTextSize(11f);
                pkgView.setTextColor(pal.textSub);
                pkgView.setMaxLines(1);
                texts.addView(pkgView);
                row.addView(texts, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(pickerCheck(current));
                return row;
            }
        };
        list.setAdapter(adapter);
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));

        Runnable refilter = () -> {
            String q = search.getText().toString().trim()
                    .toLowerCase(java.util.Locale.ROOT);
            filtered.clear();
            for (AppEntry e : all) {
                if (q.isEmpty()
                        || e.label.toLowerCase(java.util.Locale.ROOT).contains(q)
                        || e.pkg.toLowerCase(java.util.Locale.ROOT).contains(q)) {
                    filtered.add(e);
                }
            }
            boolean loaded = loading.getVisibility() != View.VISIBLE;
            empty.setVisibility(loaded && filtered.isEmpty()
                    ? View.VISIBLE : View.GONE);
            list.setVisibility(loaded && !filtered.isEmpty()
                    ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) {
                refilter.run();
            }
            @Override public void afterTextChanged(Editable e) {}
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setCustomTitle(pickerTitle(title))
                .setView(box)
                .setNegativeButton(I18n.t("キャンセル"), null)
                .create();
        list.setOnItemClickListener((parent, view, pos, id) -> {
            AppEntry e = filtered.get(pos);
            dialog.dismiss();
            cb.onPicked(e.pkg, e.label);
        });
        dialog.show();
        stylePickerDialog(dialog);

        new Thread(() -> {
            List<AppEntry> loadedApps = loadApps();
            handler.post(() -> {
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                all.clear();
                all.addAll(loadedApps);
                loading.setVisibility(View.GONE);
                refilter.run();
                // Start scrolled to the current selection
                for (int i = 0; i < filtered.size(); i++) {
                    if (filtered.get(i).pkg.equals(currentPkg)) {
                        final int pos = i;
                        list.post(() -> list.setSelection(pos));
                        break;
                    }
                }
            });
        }).start();
    }

    // ---- settings export / import / reset ----

    private static final String[] RUNTIME_KEYS = {
            "currentTab", "desiredRunning", "manualStop",
            // Keep wireless-ADB pairing credentials device-local so they
            // are never exported to clipboard JSON or wiped on reset.
            "adbPrivateKey", "adbCertificate", "adbPaired",
            "setupDone",
    };

    private boolean isRuntimeKey(String key) {
        for (String k : RUNTIME_KEYS) if (k.equals(key)) return true;
        return false;
    }

    private static boolean isExportExcludedKey(String key) {
        return "keepAwakeOn".equals(key) || "keepAwakeOrigTimeout".equals(key);
    }

    private void exportSettings() {
        try {
            JSONObject root = new JSONObject();
            root.put("app", "ColorKeys");
            root.put("version", 2);
            JSONObject values = new JSONObject();
            for (java.util.Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
                String k = e.getKey();
                if (!isRuntimeKey(k) && !isExportExcludedKey(k)) {
                    values.put(k, e.getValue());
                }
            }
            root.put("prefs", values);
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(
                        "colorkeys-settings", root.toString(2)));
                toast(I18n.t("設定をコピーした（") + values.length() + I18n.t("件）"));
            }
        } catch (Exception e) {
            toast(I18n.t("書き出しに失敗: ") + e.getMessage());
        }
    }

    // TM-002: an imported settings JSON is effectively code when it
    // assigns shell_cmd / intent / url / shortcut actions (directly,
    // inside a macro, or via per-app / per-context overrides; macro
    // and override steps share the trigger's parameter strings), and
    // disableCnWallet=true disables the wallet packages. List those
    // items in the import confirmation so a shared settings file
    // cannot smuggle them in behind a bare item count. Returns ""
    // when nothing dangerous is present (dialog unchanged).
    private static boolean isDangerousAction(String action) {
        return "shell_cmd".equals(action) || "intent".equals(action)
                || "url".equals(action) || "shortcut".equals(action);
    }

    private static String dangerParam(JSONObject clean, String action,
                                      String trigger) {
        String kind = "shell_cmd".equals(action) ? "shell" : action;
        String v = clean.optString(kind + "_" + trigger, "");
        if (v == null || v.isEmpty()) return I18n.t("（文字列未設定）");
        return v.length() > 200 ? v.substring(0, 200) + "…" : v;
    }

    private static String dangerLine(JSONObject clean, String prefix,
                                     String trigger, String action) {
        return "・" + prefix + Config.triggerLabel(trigger) + " → "
                + Config.actionLabel(action) + ": "
                + dangerParam(clean, action, trigger);
    }

    private static void collectOverrideDangers(JSONObject clean,
                                               String prefKey,
                                               String prefix,
                                               List<String> lines) {
        String raw = clean.optString(prefKey, "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(raw);
            java.util.Iterator<String> outer = root.keys();
            while (outer.hasNext()) {
                String outerKey = outer.next();
                JSONObject inner = root.optJSONObject(outerKey);
                if (inner == null) continue;
                String outerLabel = "appOverrides".equals(prefKey)
                        ? outerKey : Config.contextLabel(outerKey);
                java.util.Iterator<String> it = inner.keys();
                while (it.hasNext()) {
                    String trigger = it.next();
                    String action = inner.optString(trigger, "");
                    if (Config.isTrigger(trigger)
                            && isDangerousAction(action)) {
                        lines.add(dangerLine(clean,
                                prefix + outerLabel + " / ",
                                trigger, action));
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private static String importDangerWarning(JSONObject clean) {
        List<String> lines = new ArrayList<>();
        for (String[] t : Config.TRIGGERS) {
            String trigger = t[0];
            String action = clean.optString("action_" + trigger, "");
            if (isDangerousAction(action)) {
                lines.add(dangerLine(clean, "", trigger, action));
            }
            for (String[] step : Config.parseMacro(
                    clean.optString("macro_" + trigger, ""))) {
                if (isDangerousAction(step[0])) {
                    lines.add(dangerLine(clean,
                            I18n.t("（マクロ内）"), trigger, step[0]));
                }
            }
        }
        collectOverrideDangers(clean, "appOverrides",
                I18n.t("アプリ別上書き "), lines);
        collectOverrideDangers(clean, "contextOverrides",
                I18n.t("状況別上書き "), lines);
        if (clean.optBoolean("disableCnWallet", false)) {
            lines.add("・" + I18n.t("中華ウォレットを完全に無効化") + ": ON");
        }
        if (lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n\n");
        sb.append(I18n.t("注意: この設定にはキー操作で実行される危険な項目が含まれているよ:"));
        int shown = Math.min(lines.size(), 50);
        for (int i = 0; i < shown; i++) sb.append("\n").append(lines.get(i));
        if (lines.size() > shown) {
            sb.append("\n・").append(I18n.t("他"))
                    .append(lines.size() - shown).append(I18n.t("件"));
        }
        return sb.toString();
    }

    private void importSettings() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        CharSequence text = null;
        ClipData clip = (cm != null && cm.hasPrimaryClip()) ? cm.getPrimaryClip() : null;
        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0) != null) {
            text = clip.getItemAt(0).coerceToText(this);
        }
        if (text == null || text.toString().trim().isEmpty()) {
            toast(I18n.t("クリップボードに設定JSONが無いよ"));
            return;
        }
        final JSONObject values;
        try {
            JSONObject root = new JSONObject(text.toString());
            if (!"ColorKeys".equals(root.optString("app"))) {
                toast(I18n.t("ColorKeysの設定JSONじゃないみたい"));
                return;
            }
            values = root.getJSONObject("prefs");
        } catch (Exception e) {
            toast(I18n.t("読み込みに失敗: JSONとして読めない"));
            return;
        }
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
            toast(I18n.t("読み込める設定が無かった"));
            return;
        }
        String dangerWarning = importDangerWarning(clean);
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("設定を読み込む"))
                .setMessage(clean.length() + I18n.t("件の設定で上書きする。")
                        + (skipped > 0 ? I18n.t("（読めない項目") + skipped + I18n.t("件は無視）") : "")
                        + dangerWarning
                        + (dangerWarning.isEmpty() ? "" : "\n\n")
                        + I18n.t("いい？"))
                .setPositiveButton(I18n.t("読み込む"), (d, w) -> applyImported(clean))
                .setNegativeButton(I18n.t("キャンセル"), null)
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
        if (!values.has("disableCnWallet")) {
            // Old exports predate the toggle; treat as off explicitly
            // so a previously disabled wallet comes back.
            ed.putBoolean("disableCnWallet", false);
        }
        ed.apply();
        synchronized (appCacheLock) { appCache = null; }
        WatchService.push(this);
        toast(I18n.t("設定を読み込んだ"));
        recreate();
    }

    private void resetSettings() {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("設定を初期状態に戻す"))
                .setMessage(I18n.t("トリガー割り当てや指定アプリも全部初期値に戻る。いい？"))
                .setPositiveButton(I18n.t("戻す"), (d, w) -> {
                    SharedPreferences.Editor ed = prefs.edit();
                    for (String key : new ArrayList<>(prefs.getAll().keySet())) {
                        if (!isRuntimeKey(key)) ed.remove(key);
                    }
                    // Explicit false (not absent) so a wallet disabled
                    // by the toggle is re-enabled on the next sync.
                    ed.putBoolean("disableCnWallet", false);
                    ed.apply();
                    synchronized (appCacheLock) { appCache = null; }
                    WatchService.push(this);
                    toast(I18n.t("初期状態に戻した"));
                    recreate();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void openCameraApp() {
        try {
            Intent i = new Intent(
                    android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast(I18n.t("カメラの設定でクイックボタンをOFFにできるよ"));
        } catch (Exception e) {
            toast(I18n.t("カメラを開けなかった"));
        }
    }

    // ---- v0.6.0: OS profile / connection / setup / bar adjust ----

    private String connectionModeLabel(String mode) {
        switch (mode) {
            case "root": return I18n.t("root（libsu）");
            case "wireless": return I18n.t("ワイヤレスデバッグ（自己接続）");
            default: return "Shizuku";
        }
    }

    private void pickOsProfile() {
        String[] ids = {"auto", OsProfile.COLOROS, OsProfile.ORIGINOS,
                OsProfile.HYPEROS, OsProfile.GENERIC};
        String[] labels = new String[ids.length];
        labels[0] = I18n.t("自動判定（現在：")
                + OsProfile.label(OsProfile.detect()) + "）";
        for (int i = 1; i < ids.length; i++) labels[i] = OsProfile.label(ids[i]);
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("OSプロファイル"))
                .setItems(labels, (d, which) -> {
                    prefs.edit().putString("osProfile", ids[which]).apply();
                    WatchService.push(this);
                    toast(OsProfile.label(OsProfile.current(this)));
                    recreate();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void pickConnectionMode() {
        String[] ids = {"shizuku", "root", "wireless"};
        String[] labels = new String[ids.length];
        for (int i = 0; i < ids.length; i++) {
            labels[i] = connectionModeLabel(ids[i]);
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("接続方式"))
                .setItems(labels, (d, which) -> {
                    prefs.edit().putString("connectionMode", ids[which]).apply();
                    if (WatchService.running || WatchService.waiting) {
                        WatchService.restart(this);
                    }
                    toast(connectionModeLabel(ids[which]));
                    recreate();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    private void showWirelessPairing() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(label(I18n.t("開発者オプション → ワイヤレスデバッグ →「ペア設定コードによるデバイスのペア設定」を開いて、表示されたポートと6桁コードを入れてね。画面は開いたままにしてね。"),
                13f, true));
        EditText port = new EditText(this);
        port.setHint(I18n.t("ペアリング用ポート"));
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(port);
        EditText code = new EditText(this);
        code.setHint(I18n.t("6桁コード"));
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(code);
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("ワイヤレスデバッグでペアリング"))
                .setView(box)
                .setPositiveButton(I18n.t("ペアリング"), (d, w) -> {
                    int p;
                    try { p = Integer.parseInt(port.getText().toString().trim()); }
                    catch (Exception e) { toast(I18n.t("ポートを入れてね")); return; }
                    if (p < 1 || p > 65535) {
                        toast(I18n.t("ポート番号が不正だよ（1〜65535）"));
                        return;
                    }
                    String cd = code.getText().toString().trim();
                    if (!cd.matches("[0-9]{6}")) {
                        toast(I18n.t("6桁のペアリングコードを入れてね"));
                        return;
                    }
                    toast(I18n.t("ペアリング中…"));
                    new Thread(() -> {
                        try {
                            boolean ok = WirelessAdb.pair(this, p, cd);
                            handler.post(() -> {
                                if (ok) {
                                    WirelessAdb.markPaired(this);
                                    prefs.edit().putString(
                                            "connectionMode", "wireless").apply();
                                    if (WatchService.running || WatchService.waiting) {
                                        WatchService.restart(this);
                                    }
                                    toast(I18n.t("ペアリングできた。接続方式をワイヤレスにしたよ"));
                                    if (!isFinishing() && !isDestroyed()) recreate();
                                } else {
                                    toast(I18n.t("ペアリングできなかった（コードとポートを確認）"));
                                }
                            });
                        } catch (Throwable t) {
                            handler.post(() -> toast(
                                    I18n.t("ペアリング失敗: ") + t.getMessage()));
                        }
                    }).start();
                })
                .setNegativeButton(I18n.t("キャンセル"), null)
                .show();
    }

    /** Initial setup wizard (first launch + re-runnable). */
    private void showSetupWizard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(12));
        TextView head = label("ColorKeys", 20f, false);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(head);
        box.addView(label(I18n.t("検出されたOS：")
                + OsProfile.label(OsProfile.detect())
                + "（" + Build.MANUFACTURER + " " + Build.MODEL + "）", 13.5f, true));
        box.addView(label(I18n.t("接続方式：")
                + connectionModeLabel(Config.connectionMode(this)), 13.5f, true));
        box.addView(tonalButton(I18n.t("OSプロファイルを確認・変更"),
                this::pickOsProfile));
        box.addView(tonalButton(I18n.t("接続方式を選ぶ（Shizuku / root / ワイヤレス）"),
                this::pickConnectionMode));
        box.addView(tonalButton(I18n.t("Shizuku権限を与える"), this::grantShizuku));
        box.addView(tonalButton(I18n.t("ワイヤレスデバッグでペアリング"),
                this::showWirelessPairing));
        box.addView(tonalButton(I18n.t("電池最適化を無効にする"),
                this::requestBatteryExemption));
        box.addView(tonalButton(I18n.t("自動起動の設定を開く"),
                this::openAutoStartSettings));
        box.addView(label(OsProfile.autostartHint(OsProfile.current(this)),
                12.5f, true));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(glassWrap(box, 24))
                .setPositiveButton(I18n.t("完了"), (d, w) -> {
                    prefs.edit().putBoolean("setupDone", true).apply();
                    render();
                })
                .setNegativeButton(I18n.t("あとで"), (d, w) ->
                        prefs.edit().putBoolean("setupDone", true).apply())
                .create();
        dialog.show();
        stylePickerDialog(dialog);
    }

    /**
     * Bar-position special UI (v0.6.0): draws the detection band over
     * a phone-outline preview at the real bottom edge (and, when the
     * overlay permission is granted, as a translucent overlay on the
     * actual navigation bar) while the three sliders move.
     */
    private void showBarAdjustUi() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(12));
        box.addView(label(I18n.t("下の帯が検知範囲。実際のナビバーに重ねて確認したいときは「実画面に重ねる」を押してね（オーバーレイ許可が必要）。"),
                13f, true));
        final int[] vals = {
            prefs.getInt("navBandDepthScale", 100),
            prefs.getInt("navBandWidthPct", 60),
            prefs.getInt("navBandOffsetPct", 0),
        };
        View preview = new View(this) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                int w = getWidth(), h = getHeight();
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                // phone outline
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(alpha(pal.outline, 200));
                canvas.drawRoundRect(new RectF(dp(6), dp(6), w - dp(6), h - dp(6)),
                        dp(18), dp(18), paint);
                // nav bar strip (bottom ~7% like a gesture bar area)
                float barH = h * 0.07f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(alpha(pal.cardAlt, 255));
                canvas.drawRect(dp(6), h - dp(6) - barH, w - dp(6), h - dp(6), paint);
                // gesture pill
                paint.setColor(alpha(pal.textSub, 180));
                float pillW = w * 0.32f;
                canvas.drawRoundRect(new RectF((w - pillW) / 2f,
                        h - dp(6) - barH / 2f - dp(2),
                        (w + pillW) / 2f, h - dp(6) - barH / 2f + dp(2)),
                        dp(2), dp(2), paint);
                // detection band
                float depth = barH * (vals[0] / 100f);
                float halfW = (vals[1] / 200f) * w;
                float centre = w * (0.50f + vals[2] / 100f);
                paint.setColor(alpha(pal.primary, 110));
                canvas.drawRect(centre - halfW, h - dp(6) - depth,
                        centre + halfW, h - dp(6), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(pal.primary);
                canvas.drawRect(centre - halfW, h - dp(6) - depth,
                        centre + halfW, h - dp(6), paint);
            }
        };
        preview.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));
        box.addView(preview);
        String[] names = {I18n.t("検知帯の奥行き"), I18n.t("検知帯の幅"),
                I18n.t("検知帯の位置ずれ（左右）")};
        String[] keys = {"navBandDepthScale", "navBandWidthPct", "navBandOffsetPct"};
        int[][] ranges = {{50, 250}, {20, 100}, {-30, 30}};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = label(names[i] + "：" + vals[i] + "%", 14f, false);
            box.addView(tv);
            SeekBar sb = new SeekBar(this);
            sb.setMax(ranges[i][1] - ranges[i][0]);
            sb.setProgress(vals[i] - ranges[i][0]);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                private boolean tracking;
                @Override public void onProgressChanged(SeekBar s, int p,
                                                        boolean fromUser) {
                    vals[idx] = ranges[idx][0] + p;
                    tv.setText(names[idx] + "：" + vals[idx] + "%");
                    preview.invalidate();
                    updateBarOverlay(vals);
                    if (fromUser && !tracking) {
                        prefs.edit().putInt(keys[idx], vals[idx]).apply();
                        WatchService.push(MainActivity.this);
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) { tracking = true; }
                @Override public void onStopTrackingTouch(SeekBar s) {
                    tracking = false;
                    prefs.edit().putInt(keys[idx], vals[idx]).apply();
                    WatchService.push(MainActivity.this);
                }
            });
            box.addView(sb);
        }
        box.addView(tonalButton(I18n.t("実画面に重ねる（オーバーレイ）"), () -> {
            if (!Settings.canDrawOverlays(this)) {
                try {
                    startActivity(new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                    toast(I18n.t("オーバーレイを許可してからもう一度押してね"));
                } catch (Exception e) {
                    toast(I18n.t("設定を開けなかった"));
                }
                return;
            }
            toggleBarOverlay(vals);
        }));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(I18n.t("バー位置調整"))
                .setView(new ScrollView(this) {{ addView(glassWrap(box, 24)); }})
                .setPositiveButton(I18n.t("完了"), (d, w) -> {
                    for (int i = 0; i < 3; i++) {
                        prefs.edit().putInt(keys[i], vals[i]).apply();
                    }
                    WatchService.push(this);
                    removeBarOverlay();
                    recreate();
                })
                .setOnDismissListener(d -> removeBarOverlay())
                .create();
        dialog.show();
        stylePickerDialog(dialog);
    }

    private View barOverlay;
    private int[] barOverlayVals;

    private void toggleBarOverlay(int[] vals) {
        if (barOverlay != null) { removeBarOverlay(); return; }
        barOverlayVals = vals.clone();
        final int screenH = getResources().getDisplayMetrics().heightPixels;
        // Match KeyService.TouchState.isPointOnGestureBar portrait math:
        // depthP = min(0.30, 0.04 * scale).
        final int overlayH = Math.max(dp(64), Math.round(screenH * 0.30f));
        View v = new View(this) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                int w = getWidth(), h = getHeight();
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                float depth = Math.min(h, Math.min(screenH * 0.30f,
                        screenH * 0.04f * (barOverlayVals[0] / 100f)));
                float halfW = (barOverlayVals[1] / 200f) * w;
                float centre = w * (0.50f + barOverlayVals[2] / 100f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(alpha(pal.primary, 90));
                canvas.drawRect(centre - halfW, h - depth,
                        centre + halfW, h, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(pal.primary);
                canvas.drawRect(centre - halfW, h - depth,
                        centre + halfW, h, paint);
            }
        };
        android.view.WindowManager wm = getSystemService(
                android.view.WindowManager.class);
        if (wm == null) return;
        android.view.WindowManager.LayoutParams lp =
                new android.view.WindowManager.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, overlayH,
                        android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM;
        try {
            wm.addView(v, lp);
            barOverlay = v;
            toast(I18n.t("検知帯を実画面の下端に重ねたよ（もう一度押すと消える）"));
        } catch (Throwable t) {
            toast(I18n.t("オーバーレイを出せなかった: ") + t.getMessage());
        }
    }

    private void updateBarOverlay(int[] vals) {
        if (barOverlay == null) return;
        barOverlayVals = vals.clone();
        barOverlay.invalidate();
    }

    private void removeBarOverlay() {
        if (barOverlay == null) return;
        try {
            android.view.WindowManager wm = getSystemService(
                    android.view.WindowManager.class);
            if (wm != null) wm.removeView(barOverlay);
        } catch (Throwable ignored) {}
        barOverlay = null;
    }

    // ---- autostart guidance (per OS profile) ----

    private void openAutoStartSettings() {
        boolean opened = OsProfile.openAutostart(this,
                OsProfile.current(this));
        toast(opened ? I18n.t("ColorKeysの自動起動を許可してね")
                : I18n.t("アプリ情報から自動起動／電池の設定を確認してね"));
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
        if (WatchService.running || WatchService.waiting) {
            WatchService.send(this, WatchService.ACTION_STOP);
        } else if ("shizuku".equals(Config.connectionMode(this))
                && shizukuUp() && !shizukuGranted()) {
            startAfterGrant = true;
            try { Shizuku.requestPermission(1); } catch (Throwable t) {
                startAfterGrant = false;
                toast(I18n.t("Shizukuの許可を出せなかった: ") + t.getMessage());
            }
        } else {
            WatchService.send(this, WatchService.ACTION_START);
            if ("shizuku".equals(Config.connectionMode(this)) && !shizukuUp()) {
                toast(I18n.t("Shizukuの検知を待っている…（起動してなければ先に起動してね）"));
            }
        }
        handler.postDelayed(this::render, 400);
    }

    private void grantShizuku() {
        if (!shizukuUp()) {
            toast(I18n.t("Shizukuを検知できていない。Shizukuを起動してからもう一度押してね"));
        } else if (!shizukuGranted()) {
            try { Shizuku.requestPermission(1); } catch (Throwable t) {
                toast(I18n.t("Shizukuの許可を出せなかった: ") + t.getMessage());
            }
        } else {
            toast(I18n.t("許可済み"));
        }
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            toast(I18n.t("除外済み"));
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
        boolean paused = running && prefs.getBoolean("pausedAll", false);
        heroTitle.setText(paused ? I18n.t("一時停止中") : running ? I18n.t("稼働中") : I18n.t("停止中"));
        if (pauseBtn != null) {
            pauseBtn.setVisibility(running ? View.VISIBLE : View.GONE);
            pauseBtn.setText(paused ? I18n.t("再開する") : I18n.t("一時停止"));
        }
        if (heroDot != null) {
            heroDot.setTextColor(running ? pal.ok : pal.textSub);
        }
        if (heroStatusChip != null) {
            String chipText = paused ? "● PAUSED" : running ? "● LIVE" : "● OFF";
            if (!chipText.contentEquals(heroStatusChip.getText())
                    || heroStatusChip.getBackground() == null) {
                heroStatusChip.setText(chipText);
                heroStatusChip.setTextColor(running ? pal.ok : pal.textSub);
                heroStatusChip.setBackground(roundBg(
                        running ? alpha(pal.ok, 34) : pal.cardAlt, 24));
            }
        }
        String mode = Config.connectionMode(this);
        String connLine;
        if ("root".equals(mode)) {
            connLine = I18n.t("接続方式：root（libsu）");
        } else if ("wireless".equals(mode)) {
            connLine = WirelessAdb.isPaired(this)
                    ? I18n.t("接続方式：ワイヤレス（ペアリング済み）")
                    : I18n.t("接続方式：ワイヤレス（未ペアリング）");
        } else if (shizukuUp()) {
            String extra = "";
            try {
                extra = "（v" + Shizuku.getVersion() + " uid=" + Shizuku.getUid() + "）";
            } catch (Throwable ignored) {}
            connLine = I18n.t("Shizuku: 検知済み") + extra;
        } else {
            connLine = I18n.t("Shizuku: 未検知");
        }
        String last = (WatchService.lastTrigger == null || WatchService.lastTrigger.isEmpty())
                ? "" : I18n.t("\n最後のトリガー: ") + WatchService.lastTrigger;
        heroSub.setText(I18n.t(WatchService.message) + "\n" + connLine + last);
        toggleBtn.setText(running ? I18n.t("停止") : I18n.t("開始"));
        if (keepAwakeStatusLabel != null) {
            keepAwakeStatusLabel.setText(I18n.t("画面常時点灯：")
                    + (prefs.getBoolean("keepAwakeOn", false) ? "ON" : "OFF"));
        }
        if (islandOverlayBtn != null) {
            islandOverlayBtn.setVisibility(
                    Settings.canDrawOverlays(this) ? View.GONE : View.VISIBLE);
        }
        if (learnedCodesLabel != null) {
            learnedCodesLabel.setText(I18n.t("現在のキーコード：アクション=")
                    + prefs.getInt("codeSnap", 735)
                    + I18n.t(" / カメラ=") + Config.codeCamera(this));
        }
        if (setupStatus != null) {
            PowerManager pm = getSystemService(PowerManager.class);
            boolean batteryOk = pm != null
                    && pm.isIgnoringBatteryOptimizations(getPackageName());
            setupStatus.setText(
                    I18n.t("Shizuku許可：") + (shizukuGranted() ? I18n.t("済み") : I18n.t("未許可"))
                    + I18n.t("\n電池最適化の除外：") + (batteryOk ? I18n.t("済み") : I18n.t("未除外"))
                    + I18n.t("\n再起動後に自動開始：")
                    + (prefs.getBoolean("autoStart", false) ? "ON" : "OFF"));
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
}
