package com.majkeylab.seliacam;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.hardware.camera2.*;
import android.net.Uri;
import android.os.*;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.util.Range;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;

import static android.hardware.camera2.CameraCharacteristics.*;
import static android.view.ViewGroup.LayoutParams.*;

public final class MainActivity extends Activity {
    // Added to a trigger's ordinal, so the pending trigger survives activity recreation.
    private static final int GIF_REQUEST = 100;
    // Main thread only. An import can outlive the activity that started it.
    private static final Set<Motion.Trigger> importing = EnumSet.noneOf(Motion.Trigger.class);
    private int background, panelColor, muted, accent, selected, foreground, error, stopFill;
    private boolean lightTheme;
    private SharedPreferences prefs;
    private final Map<String,CameraCharacteristics> cameras = new LinkedHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status, info, action, helper, pair, lens, light, mirror, mic, rotate;
    private TextureView preview;
    private View idleArt;
    private final Matrix transform = new Matrix();
    private final Matrix previousTransform = new Matrix();
    private Capture.Preview surface;
    private enum Screen {
        HOME(R.string.app_name), SETTINGS(R.string.settings), PICTURE(R.string.picture), REACTIONS(R.string.motion);
        final int title;
        Screen(int title) { this.title = title; }
    }
    private Screen screen = Screen.HOME;
    private int toneGroup;
    private boolean lightAdjustments;
    private ReactionControls reactions;
    private final Runnable ticker = new Runnable() {
        public void run() { refresh(); main.postDelayed(this, 500); }
    };

    @Override public void onCreate(Bundle saved) {
        prefs = getSharedPreferences("settings", 0);
        Palette palette = Palette.get(prefs.getInt("theme", 1), getResources().getConfiguration());
        setTheme(palette.style);
        super.onCreate(saved);
        background = palette.background;
        panelColor = palette.panel;
        selected = palette.selected;
        accent = palette.accent;
        lightTheme = palette.light;
        foreground = lightTheme ? 0xff10181b : 0xfff4f9f8;
        muted = lightTheme ? 0xff52626a : 0xffadbbc1;
        error = lightTheme ? 0xffa52519 : 0xffffac99;
        stopFill = lightTheme ? 0xffffdfda : 0xff372421;
        int flags = 0;
        if (lightTheme && Build.VERSION.SDK_INT >= 23) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (lightTheme && Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        if (!lightTheme || Build.VERSION.SDK_INT >= 23) getWindow().setStatusBarColor(background);
        if (!lightTheme || Build.VERSION.SDK_INT >= 26) getWindow().setNavigationBarColor(background);
        if (saved != null) {
            screen = Screen.valueOf(saved.getString("screen", Screen.HOME.name()));
            toneGroup = saved.getInt("toneGroup");
            lightAdjustments = saved.getBoolean("lightAdjustments");
        }
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                    if (screen != Screen.HOME) open(Screen.HOME); else finish();
                });
        loadCameras();
        show();
    }

    private void loadCameras() {
        CameraManager manager = (CameraManager)getSystemService(CAMERA_SERVICE);
        try {
            for (String id : manager.getCameraIdList()) cameras.put(id, manager.getCameraCharacteristics(id));
        } catch (CameraAccessException | SecurityException ignored) { }
        if (!cameras.isEmpty() && !cameras.containsKey(prefs.getString("camera", ""))) {
            String best = cameras.keySet().iterator().next();
            for (String id : cameras.keySet()) {
                if (Integer.valueOf(LENS_FACING_BACK).equals(cameras.get(id).get(LENS_FACING))) {
                    best = id;
                    break;
                }
            }
            prefs.edit().putString("camera", best).apply();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen.name());
        state.putInt("toneGroup", toneGroup);
        state.putBoolean("lightAdjustments", lightAdjustments);
        super.onSaveInstanceState(state);
    }
    @Override protected void onStart() { super.onStart(); NameSocket.acquire(prefs); }
    @Override protected void onStop() { NameSocket.release(); super.onStop(); }
    @Override protected void onResume() { super.onResume(); main.post(ticker); }
    @Override protected void onPause() { main.removeCallbacks(ticker); super.onPause(); }
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation") // Legacy back for API 21 to 32.
    @Override public void onBackPressed() {
        if (screen != Screen.HOME) open(Screen.HOME); else super.onBackPressed();
    }

    private void open(Screen value) {
        screen = value;
        show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private GradientDrawable box(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }
    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setIncludeFontPadding(false);
        return t;
    }
    private void style(TextView t, int icon, int color, int bg, boolean vertical) {
        t.setTextColor(color);
        t.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(
                lightTheme ? 0x19000000 : 0x33ffffff), box(bg, t == action ? 28 : 14), null));
        Drawable d = getDrawable(icon).mutate();
        d.setTint(color);
        d.setBounds(0, 0, dp(22), dp(22));
        t.setCompoundDrawablePadding(dp(6));
        t.setCompoundDrawables(vertical ? null : d, vertical ? d : null, null, null);
    }

    private void centerIcon(TextView t) {
        int content = t.getCompoundDrawables()[0].getBounds().width() + t.getCompoundDrawablePadding()
                + (int)Math.ceil(t.getPaint().measureText(t.getText().toString()));
        int pad = Math.max(dp(2), (t.getWidth() - content) / 2);
        t.setPadding(pad,dp(4),pad,dp(4));
    }
    private TextView centeredButton(String title, int icon, Runnable click) {
        TextView t = button(title, icon, click);
        // TextView centers the text separately from its leading drawable.
        t.addOnLayoutChangeListener((v,l,top,r,b,ol,ot,or,ob) -> centerIcon(t));
        return t;
    }
    private TextView button(String title, int icon, Runnable click) {
        TextView t = text(title, 14, foreground);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setPadding(dp(3), dp(4), dp(3), dp(4));
        t.setOnClickListener(v -> click.run());
        style(t, icon, foreground, panelColor, false);
        return t;
    }
    private ImageButton iconButton(int icon, String description, Runnable click) {
        ImageButton b = new ImageButton(this);
        b.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(
                lightTheme ? 0x19000000 : 0x33ffffff), box(panelColor, 14), null));
        b.setImageResource(icon);
        b.setColorFilter(foreground);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset = dp(13);
        b.setPadding(inset, inset, inset, inset);
        b.setOnClickListener(v -> click.run());
        b.setContentDescription(description);
        return b;
    }
    private void mark(TextView view, int icon, boolean active) {
        view.setSelected(active);
        style(view, icon, active ? accent : foreground, active ? selected : panelColor, true);
        view.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        view.setPadding(0, dp(5), 0, dp(3));
        view.setCompoundDrawablePadding(dp(3));
    }
    private LinearLayout column(int top, int bottom) {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(16), dp(top), dp(16), dp(bottom));
        return column;
    }
    private LinearLayout row(int h, int margin) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        add(row, h, margin);
        return row;
    }
    private void add(View child, int h, int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, h < 0 ? h : dp(h));
        lp.topMargin = dp(margin);
        page.addView(child, lp);
    }
    private void cell(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
        if (row.getChildCount() > 0) lp.leftMargin = dp(6);
        row.addView(v, lp);
    }
    private void show() {
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(background);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(background);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        android.content.res.Configuration config = getResources().getConfiguration();
        int width = Math.min(520, config.screenWidthDp);
        // Keep the preview in view while trying reactions further down the list.
        boolean pinned = screen == Screen.REACTIONS && config.screenHeightDp >= 600;
        LinearLayout content = column(pinned ? 0 : 8, 12);
        scroll.addView(content, new FrameLayout.LayoutParams(dp(width), WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        page = pinned ? column(8, 6) : content;
        if (pinned) root.addView(page, 0, new LinearLayout.LayoutParams(dp(width), WRAP_CONTENT));
        LinearLayout header = row(48, 0);
        boolean home = screen == Screen.HOME;
        TextView title = text(getString(screen.title), 22, foreground);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (home) {
            Drawable mark = getDrawable(R.drawable.brand_legacy);
            mark.setBounds(0,0,dp(32),dp(32));
            title.setCompoundDrawables(mark, null, null, null);
            title.setCompoundDrawablePadding(dp(10));
        }
        header.addView(title, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        header.addView(iconButton(home ? R.drawable.ic_settings : R.drawable.ic_check,
                getString(home ? R.string.settings : R.string.close),
                () -> open(home ? Screen.SETTINGS : Screen.HOME)), dp(48), dp(48));
        if (screen == Screen.SETTINGS) settings();
        else {
            controls(width - 32, header, content);
            LinearLayout.LayoutParams dock = new LinearLayout.LayoutParams(dp(width - 32), dp(56));
            dock.setMargins(0, dp(8), 0, dp(14));
            root.addView(action, dock);
        }
        setContentView(root);
        updatePower();
        refresh();
    }

    private void connectionModes() {
        int mode = prefs.getInt("mode", 0);
        LinearLayout modes = row(50, 12);
        modes.setBackground(box(panelColor, 17));
        modes.setPadding(dp(3), dp(3), dp(3), dp(3));
        String[] names = {"USB", "Wi-Fi", getString(R.string.tether)};
        int[] icons = {R.drawable.ic_usb, R.drawable.ic_wifi, R.drawable.ic_tether};
        for (int i = 0; i < names.length; i++) {
            int value = i;
            TextView t = centeredButton(names[i], icons[i], () -> {
                if (value != mode) { put("mode", value); show(); }
            });
            if (mode == i) style(t, icons[i], accent, selected, false);
            else style(t, icons[i], muted, panelColor, false);
            t.setSelected(mode == i);
            cell(modes, t);
        }
    }

    private void controls(int width, LinearLayout header, LinearLayout content) {
        if (screen == Screen.HOME) connectionModes();
        FrameLayout panel = new FrameLayout(this);
        panel.setBackground(box(0xff14201f, 20));
        panel.setClipToOutline(true);
        add(panel, width * 9 / 16, 14);
        idleArt = new Viewfinder(this);
        panel.addView(idleArt, MATCH_PARENT, MATCH_PARENT);
        preview = new TextureView(this);
        preview.setOpaque(false);
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            Capture.Preview target;
            public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
                target = new Capture.Preview(texture, w, h);
                surface = target;
                if (prefs.getBoolean("preview", true)) CameraService.setPreview(target);
            }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                if (surface == target) {
                    CameraService.setPreview(null);
                    surface = null;
                }
                if (target != null) target.surface.release();
                return true;
            }
            public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h) {}
            public void onSurfaceTextureUpdated(SurfaceTexture t) {}
        });
        panel.addView(preview, MATCH_PARENT, MATCH_PARENT);
        status = text("", 13, accent);
        status.setPadding(dp(10),dp(5),dp(10),dp(5));
        status.setBackground(box(0xcc0c1114, 12));
        FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP | Gravity.START);
        badge.setMargins(dp(12), dp(12), 0, 0);
        panel.addView(status, badge);
        info = text("", 12, foreground);
        info.setPadding(dp(10),dp(5),dp(10),dp(5));
        info.setBackground(box(0xcc0c1114, 12));
        FrameLayout.LayoutParams stats = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        stats.setMargins(0,0,dp(12),dp(12));
        panel.addView(info, stats);

        page = content;
        helper = text("", 13, muted);
        helper.setLineSpacing(dp(2), 1);
        reactions = screen == Screen.REACTIONS ? new ReactionControls() : null;
        if (screen == Screen.PICTURE) new PictureControls(header);
        else if (screen == Screen.HOME) cameraControls();

        action = centeredButton("", R.drawable.ic_play, this::toggle);
        action.setTextSize(17);
        if (reactions == null) add(helper, WRAP_CONTENT, 13);
        pair = centeredButton(getString(R.string.pair_now), R.drawable.ic_lock, this::pair);
        add(pair, 48, 10);
    }

    private void cameraControls() {
        LinearLayout tools = row(66, 12);
        lens = button("", R.drawable.ic_switchcam, this::chooseLens);
        light = button("", R.drawable.ic_torch, this::chooseLight);
        rotate = button("", R.drawable.ic_rotate, () -> {
            put("rotation", (prefs.getInt("rotation", 0) + 90) % 360);
            updateButtons();
        });
        mirror = button(getString(R.string.mirror), R.drawable.ic_mirror, () -> {
            put("mirror", !prefs.getBoolean("mirror", false));
            updateButtons();
        });
        mic = button(getString(R.string.mic_short), R.drawable.ic_mic, this::toggleMic);
        mic.setContentDescription(getString(R.string.mic));
        for (TextView tool : new TextView[]{lens,light,rotate,mirror,mic}) {
            tool.setTextSize(11);
            tool.setSingleLine();
            tool.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tool.setPadding(dp(1),dp(9),dp(1),dp(9));
            cell(tools, tool);
        }
        updateButtons();
        link(Screen.PICTURE, R.drawable.ic_tune, lookTitle(new Look(prefs)));
        link(Screen.REACTIONS, R.drawable.ic_motion_palm,
                getString(Motion.enabled(prefs) ? R.string.motion_on : R.string.never));
        CameraCharacteristics c = cameras.get(new Settings(prefs).camera);
        Float maxZoom = c == null ? null : c.get(SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        Range<Integer> ev = c == null ? null : c.get(CONTROL_AE_COMPENSATION_RANGE);
        if (maxZoom != null && maxZoom > 1) slider("zoom", R.string.zoom, R.drawable.ic_zoom, 10, (int)(Math.min(10, maxZoom) * 10));
        if (ev != null && !ev.getLower().equals(ev.getUpper())) slider("ev", R.string.exposure, R.drawable.ic_sun, ev.getLower(), ev.getUpper());

    }

    private void link(Screen target, int symbol, String value) {
        LinearLayout line = row(52, 10);
        line.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(
                lightTheme ? 0x19000000 : 0x33ffffff), box(panelColor, 14), null));
        line.setPadding(dp(14), 0, dp(12), 0);
        line.setOnClickListener(v -> open(target));
        TextView title = text(getString(target.title), 15, foreground);
        Drawable icon = getDrawable(symbol).mutate();
        icon.setTint(accent);
        title.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
        title.setCompoundDrawablePadding(dp(10));
        cell(line, title);
        TextView current = text(value, 14, accent);
        Drawable arrow = getDrawable(R.drawable.ic_chevron).mutate();
        arrow.setTint(muted);
        current.setCompoundDrawablesWithIntrinsicBounds(null, null, arrow, null);
        current.setCompoundDrawablePadding(dp(6));
        line.addView(current, WRAP_CONTENT, MATCH_PARENT);
    }

    private String lookTitle(Look look) {
        String title = getString(look.preset.label);
        return look.strength == 100 ? title : getString(R.string.look_strength, title, look.strength);
    }

    private final class PictureControls {
        private final int[] names = {R.string.presets, R.string.effects, R.string.adjust};
        private final int[] icons = {R.drawable.ic_presets, R.drawable.ic_layers, R.drawable.ic_tune};
        private final TextView[] tabs = new TextView[names.length];
        private final List<List<View>> sections = Arrays.asList(new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>(), new ArrayList<>());
        private final Map<Look.Preset, TextView> choices = new EnumMap<>(Look.Preset.class);
        private final Map<Look.Tone, Control> controls = new EnumMap<>(Look.Tone.class);
        private final Control strength;
        private final TextView clear;
        private final TextView summary = text("", 14, accent);
        private final TextView colors = text(getString(R.string.colors), 14, foreground);
        private final TextView lightDetails = text(getString(R.string.tones), 14, foreground);
        private final LinearLayout adjustments;
        private Look look = new Look(prefs);

        PictureControls(LinearLayout header) {
            summary.setPadding(dp(8), 0, dp(14), 0);
            summary.setOnClickListener(v -> selectGroup(0));
            header.addView(summary, 1, new LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT));
            LinearLayout switcher = row(60, 12);
            switcher.setBackground(box(panelColor, 16));
            switcher.setPadding(dp(3), dp(3), dp(3), dp(3));
            for (int i = 0; i < tabs.length; i++) {
                int group = i;
                TextView tab = text(getString(names[i]), 13, muted);
                tab.setGravity(Gravity.CENTER);
                tab.setOnClickListener(v -> selectGroup(group));
                cell(switcher, tab);
                tabs[i] = tab;
            }

            LinearLayout line = null;
            for (Look.Preset preset : Look.Preset.values()) {
                if (preset.ordinal() % 3 == 0) {
                    line = row(56, line == null ? 10 : 6);
                    sections.get(0).add(line);
                }
                TextView choice = text(getString(preset.label), 13, foreground);
                choice.setGravity(Gravity.CENTER);
                choice.setOnClickListener(v -> {
                    if (look.preset == preset) return;
                    Look.select(prefs, preset);
                    sync();
                });
                choices.put(preset, choice);
                cell(line, choice);
            }
            strength = new Control(R.string.strength, R.drawable.ic_layers, 0, 100, look.strength, value -> {
                look.strength(prefs, value);
                sync();
            });
            sections.get(0).add(strength.line);
            for (Look.Tone tone : new Look.Tone[]{Look.Tone.RETRO, Look.Tone.GRAIN, Look.Tone.VHS,
                    Look.Tone.LEAK, Look.Tone.GLOW, Look.Tone.VIGNETTE}) addSlider(tone, 1);
            clear = text(getString(R.string.clear_effects), 14, accent);
            clear.setGravity(Gravity.CENTER);
            clear.setOnClickListener(v -> {
                look.clearEffects(prefs);
                sync();
            });
            add(clear, 48, 0);
            sections.get(1).add(clear);
            adjustments = row(48, 8);
            for (TextView tab : new TextView[]{colors, lightDetails}) {
                tab.setGravity(Gravity.CENTER);
                tab.setOnClickListener(v -> {
                    lightAdjustments = v == lightDetails;
                    selectGroup(2);
                });
                cell(adjustments, tab);
            }
            for (Look.Tone tone : new Look.Tone[]{Look.Tone.SATURATION, Look.Tone.YELLOW,
                    Look.Tone.TEMPERATURE, Look.Tone.TINT}) addSlider(tone, 2);
            for (Look.Tone tone : new Look.Tone[]{Look.Tone.BRIGHTNESS, Look.Tone.CONTRAST,
                    Look.Tone.HIGHLIGHTS, Look.Tone.SHADOWS, Look.Tone.SHARPNESS}) addSlider(tone, 3);
            selectGroup(toneGroup);
            highlightPreset();
            updateEffects();
        }

        private void selectGroup(int group) {
            toneGroup = group;
            for (int i = 0; i < tabs.length; i++) mark(tabs[i], icons[i], i == group);
            adjustments.setVisibility(group == 2 ? View.VISIBLE : View.GONE);
            colors.setSelected(!lightAdjustments);
            lightDetails.setSelected(lightAdjustments);
            for (TextView tab : new TextView[]{colors, lightDetails}) {
                tab.setTextColor(tab.isSelected() ? accent : muted);
                tab.setBackground(box(tab.isSelected() ? selected : panelColor, 14));
            }
            int visible = group == 2 && lightAdjustments ? 3 : group;
            for (int i = 0; i < sections.size(); i++)
                for (View line : sections.get(i)) line.setVisibility(i == visible ? View.VISIBLE : View.GONE);
        }

        private void highlightPreset() {
            for (Look.Preset p : choices.keySet()) mark(choices.get(p), p.icon, look.preset == p);
            TextView custom = choices.get(Look.Preset.CUSTOM);
            custom.setEnabled(Look.hasCustom(prefs));
            custom.setAlpha(custom.isEnabled() ? 1f : .45f);
            boolean enabled = look.preset != Look.Preset.NATURAL;
            strength.seek.setEnabled(enabled);
            strength.number.setEnabled(enabled);
            strength.line.setAlpha(enabled ? 1f : .45f);
        }

        private void updateEffects() {
            replace(summary, lookTitle(look));
            int count = look.effectCount();
            tabs[1].setText(count == 0 ? getString(R.string.effects) : getString(R.string.effect_count, count));
            clear.setEnabled(count > 0);
            clear.setAlpha(count > 0 ? 1f : .45f);
            for (Look.Tone tone : controls.keySet()) {
                if (!tone.isEffect()) continue;
                TextView label = controls.get(tone).label;
                boolean active = look.get(tone) > 0;
                if (active == label.isSelected()) continue;
                label.setSelected(active);
                label.setTextColor(active ? accent : foreground);
                label.getCompoundDrawables()[0].setTint(active ? accent : muted);
                label.setBackground(active ? new InsetDrawable(box(selected, 12), 0, dp(4), 0, dp(4)) : null);
                label.setPadding(dp(6), 0, dp(2), 0);
            }
        }

        private void sync() {
            Look.Preset previous = look.preset;
            look = new Look(prefs);
            if (previous != look.preset) highlightPreset();
            strength.set(look.strength);
            for (Look.Tone t : controls.keySet()) controls.get(t).set(look.get(t));
            updateEffects();
            changed(Look.KEY);
        }

        private void addSlider(Look.Tone tone, int group) {
            Control control = new Control(tone.label, tone.icon, tone.min, 0, look.get(tone),
                    value -> adjust(tone, value));
            if (tone.isEffect()) control.label.setOnClickListener(v ->
                    adjust(tone, look.get(tone) > 0 ? 0 : tone.quickLevel));
            controls.put(tone, control);
            sections.get(group).add(control.line);
        }

        private void adjust(Look.Tone tone, int value) {
            if (value == look.get(tone)) return;
            look.adjust(prefs, tone, value);
            sync();
        }

        private final class Control {
            final LinearLayout line = row(48, 1);
            final TextView label, number;
            final SeekBar seek = new SeekBar(MainActivity.this);
            final int min;

            Control(int title, int icon, int min, int reset, int initial, OnValue change) {
                this.min = min;
                String name = getString(title);
                label = text(name, 13, foreground);
                Drawable symbol = getDrawable(icon).mutate();
                symbol.setTint(muted);
                symbol.setBounds(0, 0, dp(19), dp(19));
                label.setCompoundDrawables(symbol, null, null, null);
                label.setCompoundDrawablePadding(dp(7));
                label.setPadding(dp(6), 0, dp(2), 0);
                line.addView(label, dp(114), MATCH_PARENT);
                seek.setContentDescription(name);
                seek.setMax((100 - min) / Look.STEP);
                cell(line, seek);
                number = text("", 14, accent);
                number.setGravity(Gravity.CENTER);
                number.setOnClickListener(v -> change.set(reset));
                line.addView(number, dp(48), MATCH_PARENT);
                seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                        if (user) change.set(min + progress * Look.STEP);
                    }
                    public void onStartTrackingTouch(SeekBar bar) {}
                    public void onStopTrackingTouch(SeekBar bar) {}
                });
                set(initial);
            }

            void set(int value) {
                seek.setProgress((value - min) / Look.STEP);
                String display = min == 0 ? getString(R.string.percent, value) : Integer.toString(value);
                if (display.contentEquals(number.getText())) return;
                number.setText(display);
                number.setContentDescription(getString(R.string.reset_value, label.getText(), display));
            }
        }
    }

    private interface OnValue { void set(int value); }

    /** Effects in Motion.Trigger order. Triggers left out stay off. */
    private enum ReactionPreset {
        SNAP(R.string.motion_snap_only, R.drawable.ic_motion_snap, Motion.Effect.BOTH),
        HANDS(R.string.motion_hands, R.drawable.ic_motion_palm, Motion.Effect.DUST, Motion.Effect.RETURN,
                Motion.Effect.PIXEL, Motion.Effect.CONFETTI, Motion.Effect.CONFETTI, Motion.Effect.PORTAL),
        PARTY(R.string.motion_party, R.drawable.ic_spark, Motion.Effect.RANDOM, Motion.Effect.CONFETTI,
                Motion.Effect.PIXEL, Motion.Effect.CONFETTI, Motion.Effect.PORTAL, Motion.Effect.PORTAL,
                Motion.Effect.CONFETTI, Motion.Effect.PIXEL, Motion.Effect.RANDOM);

        final int label, icon;
        private final Motion.Effect[] effects;
        ReactionPreset(int label, int icon, Motion.Effect... effects) {
            this.label = label;
            this.icon = icon;
            this.effects = effects;
        }

        Motion.Effect get(Motion.Trigger trigger) {
            return trigger.ordinal() < effects.length ? effects[trigger.ordinal()] : Motion.Effect.OFF;
        }

        boolean active(SharedPreferences prefs) {
            for (Motion.Trigger trigger : Motion.Trigger.values())
                if (get(trigger) != Motion.effect(prefs, trigger)) return false;
            return true;
        }
    }

    private static int label(Motion.Trigger trigger) {
        return switch (trigger) {
            case SNAP -> R.string.motion_snap;
            case PALM -> R.string.motion_palm;
            case FIST -> R.string.motion_fist;
            case VICTORY -> R.string.motion_victory;
            case THUMB -> R.string.motion_thumb;
            case HEART -> R.string.motion_love;
            case SMILE -> R.string.motion_smile;
            case WINK -> R.string.motion_wink;
            case SURPRISE -> R.string.motion_surprise;
        };
    }

    private static int icon(Motion.Trigger trigger) {
        return switch (trigger) {
            case SNAP -> R.drawable.ic_motion_snap;
            case PALM -> R.drawable.ic_motion_palm;
            case FIST -> R.drawable.ic_motion_fist;
            case VICTORY -> R.drawable.ic_motion_victory;
            case THUMB -> R.drawable.ic_motion_thumb;
            case HEART -> R.drawable.ic_motion_love;
            case SMILE -> R.drawable.ic_motion_smile;
            case WINK -> R.drawable.ic_motion_wink;
            case SURPRISE -> R.drawable.ic_motion_surprise;
        };
    }

    private static int label(Motion.Effect effect) {
        return switch (effect) {
            case OFF -> R.string.never;
            case DUST -> R.string.motion_dust;
            case RETURN -> R.string.motion_return;
            case BOTH -> R.string.motion_both;
            case PIXEL -> R.string.motion_pixel;
            case PORTAL -> R.string.motion_portal;
            case CONFETTI -> R.string.motion_confetti;
            case RANDOM -> R.string.motion_random;
            case GIF -> R.string.motion_gif;
        };
    }

    private final class ReactionControls {
        private final Map<Motion.Trigger, TextView> triggers = new EnumMap<>(Motion.Trigger.class);
        private final Map<Motion.Trigger, View> buttons = new EnumMap<>(Motion.Trigger.class);
        private final Map<ReactionPreset, TextView> presets = new EnumMap<>(ReactionPreset.class);

        ReactionControls() {
            Switch automatic = option(R.string.motion_automatic, R.drawable.ic_motion_palm, "motionEnabled", false);
            automatic.setEnabled(Motion.supported());
            automatic.setAlpha(Motion.supported() ? 1f : .45f);
            automatic.setOnCheckedChangeListener((v, on) -> {
                prefs.edit().putBoolean("motionEnabled", on).apply();
                apply();
            });
            add(helper, WRAP_CONTENT, 10);
            if (Motion.supported()) add(text(getString(R.string.motion_performance), 13, muted), WRAP_CONTENT, 6);

            LinearLayout quick = row(48, 12);
            cell(quick, centeredButton(getString(R.string.motion_vanish), R.drawable.ic_motion_dust,
                    () -> play(null, Motion.Effect.DUST)));
            cell(quick, centeredButton(getString(R.string.motion_back), R.drawable.ic_motion_return,
                    () -> play(null, Motion.Effect.RETURN)));
            cell(quick, centeredButton(getString(R.string.motion_clear), R.drawable.ic_motion_clear,
                    () -> play(null, Motion.Effect.OFF)));

            section(R.string.presets);
            LinearLayout line = row(56, 6);
            for (ReactionPreset preset : ReactionPreset.values()) {
                TextView choice = text(getString(preset.label), 13, foreground);
                choice.setGravity(Gravity.CENTER);
                choice.setOnClickListener(v -> confirmGifs(() -> {
                    for (Motion.Trigger trigger : Motion.Trigger.values())
                        Motion.set(MainActivity.this, prefs, trigger, preset.get(trigger));
                    apply();
                }));
                mark(choice, preset.icon, false);
                presets.put(preset, choice);
                cell(line, choice);
            }

            section(R.string.motion_hands);
            TextView guide = text(getString(R.string.motion_snap_help), 13, muted);
            guide.setLineSpacing(dp(2), 1);
            add(guide, WRAP_CONTENT, 4);
            for (Motion.Trigger trigger : Motion.Trigger.values()) {
                if (trigger == Motion.Trigger.SMILE) section(R.string.motion_face);
                addTrigger(trigger);
            }
            add(centeredButton(getString(R.string.reset), R.drawable.ic_rotate, () -> confirmGifs(() -> {
                Motion.reset(MainActivity.this, prefs);
                apply();
            })), 50, 16);
            add(text(getString(R.string.motion_privacy), 13, muted), WRAP_CONTENT, 14);
        }

        private void addTrigger(Motion.Trigger trigger) {
            // Two lines of text set the height, so large fonts are not clipped.
            LinearLayout line = row(WRAP_CONTENT, 6);
            line.setMinimumHeight(dp(56));
            TextView choice = button("", icon(trigger), () -> chooseEffect(trigger));
            choice.setGravity(Gravity.CENTER_VERTICAL);
            choice.setLineSpacing(dp(3), 1);
            highlight(choice, trigger, false);
            triggers.put(trigger, choice);
            cell(line, choice);
            View button = iconButton(R.drawable.ic_play, getString(R.string.motion_play, getString(label(trigger))),
                    () -> play(trigger, Motion.effect(prefs, trigger)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(52), MATCH_PARENT);
            lp.leftMargin = dp(6);
            line.addView(button, lp);
            buttons.put(trigger, button);
        }

        private void highlight(TextView choice, Motion.Trigger trigger, boolean on) {
            choice.setSelected(on);
            style(choice, icon(trigger), on ? accent : foreground, on ? selected : panelColor, false);
            choice.setPadding(dp(16), dp(8), dp(12), dp(8));
            choice.setCompoundDrawablePadding(dp(14));
        }

        private void apply() {
            changed("motion");
            refresh();
        }

        private void play(Motion.Trigger trigger, Motion.Effect effect) {
            Renderer renderer = CameraService.liveRenderer();
            Reaction active = renderer == null ? null : renderer.replacement();
            if (active != null && active.effect == Motion.Effect.DUST && effect != Motion.Effect.OFF
                    && Reaction.automatic(effect, true) == null) {
                toast(R.string.motion_dust_help);
                return;
            }
            if (!CameraService.play(trigger, effect)) toast(R.string.motion_live_only);
        }

        private void chooseEffect(Motion.Trigger trigger) {
            Motion.Effect[] effects = Motion.Effect.values();
            String[] labels = new String[effects.length];
            for (int i = 0; i < effects.length; i++) labels[i] = getString(label(effects[i]));
            labels[Motion.Effect.DUST.ordinal()] += "\n" + getString(R.string.motion_dust_help);
            labels[Motion.Effect.GIF.ordinal()] += "\n" + getString(R.string.motion_gif_help);
            new AlertDialog.Builder(MainActivity.this).setTitle(label(trigger))
                    .setSingleChoiceItems(labels, Motion.effect(prefs, trigger).ordinal(), (d, i) -> {
                        d.dismiss();
                        if (effects[i] == Motion.Effect.GIF) {
                            pickGif(trigger);
                            return;
                        }
                        Motion.set(MainActivity.this, prefs, trigger, effects[i]);
                        apply();
                    }).show();
        }

        /** Also shows finished imports and recognized triggers, which arrive between taps. */
        void update(boolean live, boolean rendered) {
            boolean on = Motion.enabled(prefs), unfiltered = live && !rendered;
            boolean failed = live && CameraService.motionError();
            Renderer renderer = CameraService.liveRenderer();
            boolean badGif = renderer != null && renderer.gifError();
            Motion.Trigger seen = live && on ? CameraService.lastTrigger() : null;
            helper.setTextColor(unfiltered || failed || badGif ? error : muted);
            replace(helper, unfiltered ? getString(R.string.effects_error)
                    : badGif ? getString(R.string.motion_gif_error)
                    : failed ? getString(R.string.motion_problem)
                    : !Motion.supported() ? getString(R.string.motion_unsupported)
                    : !on ? getString(R.string.motion_off)
                    : !live ? getString(R.string.motion_ready)
                    : seen == null ? getString(R.string.motion_watching)
                    : getString(R.string.motion_seen, getString(label(seen))));
            for (Motion.Trigger trigger : Motion.Trigger.values()) {
                TextView choice = triggers.get(trigger);
                if (choice.isSelected() != (trigger == seen)) highlight(choice, trigger, trigger == seen);
                boolean busy = importing.contains(trigger);
                Motion.Effect effect = Motion.effect(prefs, trigger);
                String name = getString(label(trigger));
                String value = name + "\n" + getString(busy ? R.string.motion_gif_adding : label(effect));
                if (!value.contentEquals(choice.getText())) {
                    SpannableString lines = new SpannableString(value);
                    lines.setSpan(new ForegroundColorSpan(!busy && effect == Motion.Effect.OFF ? muted : accent),
                            name.length() + 1, value.length(), 0);
                    choice.setText(lines);
                }
                choice.setEnabled(!busy);
                View button = buttons.get(trigger);
                button.setVisibility(effect == Motion.Effect.OFF ? View.GONE : View.VISIBLE);
                button.setAlpha(live && rendered ? 1f : .45f);
            }
            for (ReactionPreset preset : presets.keySet()) {
                TextView choice = presets.get(preset);
                boolean active = preset.active(prefs);
                if (choice.isSelected() != active) mark(choice, preset.icon, active);
            }
        }
    }

    /** Changing every trigger deletes imported GIFs, so ask first when there are any. */
    private void confirmGifs(Runnable change) {
        if (!importing.isEmpty()) { toast(R.string.motion_gif_adding); return; }
        boolean gifs = false;
        for (Motion.Trigger trigger : Motion.Trigger.values())
            gifs |= Motion.effect(prefs, trigger) == Motion.Effect.GIF;
        if (!gifs) { change.run(); return; }
        new AlertDialog.Builder(this).setMessage(R.string.motion_remove_gifs)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.motion_continue, (d, i) -> change.run()).show();
    }

    @SuppressWarnings("deprecation")
    private void pickGif(Motion.Trigger trigger) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/gif"), GIF_REQUEST + trigger.ordinal());
        } catch (ActivityNotFoundException missing) { toast(R.string.motion_no_picker); }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Motion.Trigger[] triggers = Motion.Trigger.values();
        int index = code - GIF_REQUEST;
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (index < 0 || index >= triggers.length || uri == null) return;
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
            importGif(getApplicationContext(), triggers[index], uri);
        else toast(R.string.motion_gif_error);
    }

    // Static, so a slow document provider cannot keep a closed activity in memory.
    private static void importGif(Context app, Motion.Trigger trigger, Uri uri) {
        if (!importing.isEmpty()) {
            Toast.makeText(app, R.string.motion_gif_adding, Toast.LENGTH_SHORT).show();
            return;
        }
        importing.add(trigger);
        Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                Motion.importGif(app, trigger, uri);
                ui.post(() -> imported(app, trigger, R.string.motion_gif_saved));
            } catch (IOException | RuntimeException rejected) {
                // Document providers can also throw unchecked exceptions, such as SecurityException.
                ui.post(() -> imported(app, trigger, R.string.motion_gif_error));
            }
        }, "gif-import").start();
    }

    private static void imported(Context app, Motion.Trigger trigger, int message) {
        importing.remove(trigger);
        if (message == R.string.motion_gif_saved) changed("motion");
        Toast.makeText(app, message, Toast.LENGTH_LONG).show();
    }

    private void updateButtons() {
        if (screen != Screen.HOME) return;
        Settings s = new Settings(prefs);
        lens.setText(cameraName(s.camera));
        style(lens, R.drawable.ic_switchcam, foreground, panelColor, true);
        replace(rotate, s.rotation + "°");
        rotate.setContentDescription(getString(R.string.rotate) + " " + s.rotation);
        style(rotate, R.drawable.ic_rotate, foreground, panelColor, true);
        light.setText(s.autoTorch ? "Auto" : getString(R.string.torch));
        CameraCharacteristics c = cameras.get(s.camera);
        boolean flash = c != null && Boolean.TRUE.equals(c.get(FLASH_INFO_AVAILABLE))
                && Integer.valueOf(LENS_FACING_BACK).equals(c.get(LENS_FACING));
        highlight(light, R.drawable.ic_torch, flash && s.torch);
        light.setAlpha(flash ? 1f : .45f);
        highlight(mirror, R.drawable.ic_mirror, s.mirror);
        highlight(mic, R.drawable.ic_mic, s.mic);
    }
    private void highlight(TextView t, int icon, boolean on) {
        style(t, icon, on ? accent : foreground, on ? selected : panelColor, true);
        t.setSelected(on);
    }

    private void refresh() {
        if (screen == Screen.SETTINGS) return;
        CameraService service = CameraService.instance;
        boolean running = service != null;
        int state = running ? service.state : CameraService.lastError == 0 ? R.string.off : CameraService.lastError;
        boolean live = state == R.string.live;
        Settings s = new Settings(prefs);
        boolean micError = live && s.mic && service.micError;
        String audio = screen != Screen.HOME && s.mic
                ? "  ·  " + getString(micError ? R.string.mic_error : R.string.mic_on) : "";
        replace(status, "●  " + getString(state) + audio);
        status.setTextColor(micError || state == R.string.camera_error ? 0xffffac99
                : live ? 0xff69e5b9 : Color.WHITE);
        boolean visible = live && prefs.getBoolean("preview", true);
        if (visible) fitPreview(s, service.width, service.height, service.effects);
        preview.setAlpha(visible ? 1 : 0);
        idleArt.setVisibility(visible ? View.INVISIBLE : View.VISIBLE);
        info.setTextColor(Color.WHITE);
        boolean measured = live && service.kbps > 0;
        String bitrate = measured ? String.format(Locale.getDefault(), "%.1f", service.kbps / 1000.0)
                : Integer.toString(s.bitrate / 1000000);
        replace(info, (live ? service.height : s.height) + "p   ·   " +
                (measured ? service.fps : s.fps) + " fps   ·   " + bitrate + " Mb/s");
        if (action.isSelected() != running || action.length() == 0) {
            action.setSelected(running);
            action.setText(running ? R.string.stop : R.string.start);
            style(action, running ? R.drawable.ic_stop : R.drawable.ic_play,
                    running ? error : background, running ? stopFill : accent, false);
            if (action.getWidth() > 0) centerIcon(action);
        }
        int mode = prefs.getInt("mode", 0);
        pair.setVisibility(screen == Screen.HOME && mode != 0 && state == R.string.waiting ? View.VISIBLE : View.GONE);
        if (reactions != null) {
            reactions.update(live, live && service.effects);
            return;
        }
        if (micError || live && !service.effects) {
            helper.setTextColor(error);
            String warning = micError ? getString(R.string.mic_error) : "";
            if (!service.effects) warning += (micError ? "\n" : "") + getString(R.string.effects_error);
            replace(helper, warning);
            return;
        }
        helper.setTextColor(muted);
        if (screen == Screen.PICTURE) {
            replace(helper, getString(toneGroup == 0 ? R.string.preset_help
                    : toneGroup == 1 ? R.string.effect_help : R.string.picture_help));
            return;
        }
        String hint = live ? getString(R.string.background)
                : getString(mode == 0 ? R.string.usb_help : mode == 1 ? R.string.wifi_help : R.string.tether_help);
        replace(helper, hint + (running && !service.address.isEmpty() ? "\n" + service.address : ""));
    }

    // Only the direct Camera2 path applies sensor rotation and selfie mirroring.
    // The renderer writes the same unrotated pixels to both surfaces.
    private void fitPreview(Settings s, int w, int h, boolean rendered) {
        float vw = preview.getWidth(), vh = preview.getHeight();
        if (vw == 0 || vh == 0 || w == 0 || h == 0) return;
        CameraCharacteristics camera = cameras.get(s.camera);
        if (camera == null) return;
        Integer angle = camera.get(SENSOR_ORIENTATION);
        int sensor = rendered || angle == null ? 0 : angle;
        boolean front = !rendered && Integer.valueOf(LENS_FACING_FRONT).equals(camera.get(LENS_FACING));
        boolean swap = sensor % 180 != 0;
        float scale = s.rotation % 180 == 0 ? Math.min(vw/w, vh/h) : Math.min(vw/h, vh/w);
        float x = vw / 2, y = vh / 2;
        transform.setScale((front ? -1 : 1) * (swap ? h : w) * scale / vw,
                (swap ? w : h) * scale / vh, x, y);
        transform.postRotate(s.rotation - sensor, x, y);
        if (s.mirror) transform.postScale(-1, 1, x, y);
        if (!transform.equals(preview.getTransform(previousTransform))) preview.setTransform(transform);
    }

    private static void replace(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private void slider(String key, int caption, int icon, int min, int max) {
        boolean zoom = key.equals("zoom");
        LinearLayout line = row(46, 4);
        ImageView symbol = new ImageView(this);
        symbol.setImageResource(icon);
        symbol.setColorFilter(muted);
        symbol.setContentDescription(getString(caption));
        line.addView(symbol, dp(24), dp(24));
        SeekBar seek = new SeekBar(this);
        seek.setContentDescription(getString(caption));
        seek.setMax(max-min);
        int value = zoom ? Math.round(prefs.getFloat(key, 1)*10) : prefs.getInt(key, 0);
        seek.setProgress(value-min);
        cell(line, seek);
        TextView number = text("", 14, foreground);
        number.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        line.addView(number, dp(48), MATCH_PARENT);
        number.setText(zoom ? (value/10f) + "×" : Integer.toString(value));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar,int progress,boolean user) {
                int n = progress + min;
                number.setText(zoom ? (n/10f) + "×" : Integer.toString(n));
                if (user) {
                    if (zoom) prefs.edit().putFloat(key, n/10f).apply();
                    else prefs.edit().putInt(key,n).apply();
                    changed(key);
                }
            }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
    }

    private String cameraName(String id) {
        CameraCharacteristics c = cameras.get(id);
        Integer facing = c == null ? null : c.get(LENS_FACING);
        return getString(facing == null || facing == LENS_FACING_BACK ? R.string.rear
                : facing == LENS_FACING_FRONT ? R.string.front : R.string.other);
    }
    private void chooseLens() {
        loadCameras();
        List<String> ids = new ArrayList<>(cameras.keySet());
        LensChoice[] presets = {LensChoice.best(cameras, false), LensChoice.best(cameras, true)};
        int extra = presets[0] == null || presets[1] == null ? 0 : 2;
        String[] labels = new String[ids.size()+extra];
        for (int i = 0; i < extra; i++) {
            LensChoice c = presets[i];
            labels[i] = getString(R.string.lens_preset, getString(i == 0 ? R.string.best_quality : R.string.highest_fps),
                    cameraName(c.id), c.id, c.height, c.fps);
        }
        for (int i = 0; i < ids.size(); i++) labels[i+extra] = cameraName(ids.get(i)) + "  ·  " + ids.get(i);
        int index = ids.indexOf(new Settings(prefs).camera);
        int current = index < 0 ? -1 : index + extra;
        if (extra > 0) current = prefs.getInt("preset",current);
        new AlertDialog.Builder(this).setTitle(R.string.choose)
                .setSingleChoiceItems(labels, current, (d, i) -> {
                    d.dismiss();
                    SharedPreferences.Editor edit = prefs.edit().remove("zoom").remove("ev");
                    if (i < extra) {
                        LensChoice c = presets[i];
                        edit.putString("camera", c.id).putInt("preset", i)
                                .putInt("width", c.width).putInt("height", c.height)
                                .putInt("fps", c.fps).putInt("mbps", c.mbps);
                    } else edit.putString("camera", ids.get(i-extra)).remove("preset");
                    edit.apply();
                    changed("camera");
                    show();
                }).show();
    }
    private void chooseLight() {
        if (light.getAlpha() < 1) { toast(R.string.no_flash); return; }
        Settings s = new Settings(prefs);
        String[] modes = {getString(R.string.always),getString(R.string.automatic),getString(R.string.never)};
        new AlertDialog.Builder(this).setTitle(R.string.light_mode)
                .setSingleChoiceItems(modes, !s.torch ? 2 : s.autoTorch ? 1 : 0, (d,i) -> {
                    d.dismiss();
                    prefs.edit().putBoolean("torch",i != 2).putBoolean("autoTorch",i == 1).apply();
                    changed("torch");
                    updateButtons();
                }).show();
    }

    private void chooseName() {
        String model = CameraLabel.model(Build.MANUFACTURER, Build.MODEL);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22), dp(12), dp(22), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint(R.string.camera_label);
        name.setText(Settings.cameraLabel(prefs));
        name.selectAll();
        form.addView(name);
        for (String value : new LinkedHashSet<>(Arrays.asList(model, CameraLabel.DEFAULT))) {
            TextView preset = centeredButton(value, R.drawable.ic_camera, () -> {
                name.setText(value);
                name.selectAll();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(48));
            lp.topMargin = dp(8);
            form.addView(preset, lp);
        }
        TextView help = text(getString(R.string.name_help), 13, muted);
        help.setPadding(0, dp(12), 0, dp(4));
        form.addView(help);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.camera_label)
                .setView(form).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.save_name, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            if (!CameraLabel.valid(value)) {
                name.setError(getString(R.string.name_error));
                return;
            }
            prefs.edit().putString(CameraLabel.KEY, value).apply();
            dialog.dismiss();
            show();
        });
    }

    private void settings() {
        TextView label = button(getString(R.string.camera_label) + "    " +
                Settings.cameraLabel(prefs), R.drawable.ic_camera, this::chooseName);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setPadding(dp(16), 0, dp(16), 0);
        add(label, 54, 16);
        section(R.string.theme);
        int theme = prefs.getInt("theme",1);
        TextView pick = button(getString(R.string.theme_select) + "    " + getString(Palette.LABELS[theme]),
                R.drawable.ic_color, () -> {
                    String[] labels = new String[Palette.LABELS.length];
                    for (int i=0;i<labels.length;i++) labels[i]=getString(Palette.LABELS[i]);
                    new AlertDialog.Builder(this).setTitle(R.string.theme_select)
                            .setSingleChoiceItems(labels, theme, (dialog,i) -> {
                                dialog.dismiss();
                                prefs.edit().putInt("theme",i).apply();
                                recreate();
                            }).show();
                });
        pick.setGravity(Gravity.CENTER_VERTICAL);
        pick.setPadding(dp(16),0,dp(16),0);
        add(pick,54,8);
        section(R.string.audio_video);
        options(R.string.quality,R.drawable.ic_quality,"width",new int[]{640,1280,1920},1280,"p");
        options(R.string.rate,R.drawable.ic_rate,"fps",new int[]{15,24,30},30," fps");
        options(R.string.bitrate,R.drawable.ic_chart,"mbps",new int[]{1,2,4,6,8,12,16},6," Mb/s");
        section(R.string.camera_controls);
        option(R.string.focus,R.drawable.ic_lock,"lockFocus",false);
        option(R.string.white,R.drawable.ic_sun,"lockWhiteBalance",false);
        option(R.string.stable,R.drawable.ic_stabilize,"stabilization",false);
        section(R.string.more);
        option(R.string.preview,R.drawable.ic_eye,"preview",true);
        option(R.string.power,R.drawable.ic_screen,"power",false);
        add(text(getString(R.string.privacy),14,muted),WRAP_CONTENT,18);
        add(centeredButton(getString(R.string.pair),R.drawable.ic_lock,() -> {
            getSharedPreferences("pairing",0).edit().clear().apply();
            changed("reset");
            toast(R.string.close);
        }),50,16);
        add(centeredButton(getString(R.string.reset),R.drawable.ic_rotate,() -> confirmGifs(() -> {
            Motion.reset(this, prefs);
            prefs.edit().clear().apply();
            loadCameras();
            changed("reset");
            recreate();
        })),50,8);
    }
    private void section(int label) {
        TextView heading = text(getString(label),14,accent);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        add(heading,24,16);
    }
    private void options(int title,int icon,String key,int[] values,int defaultValue,String unit) {
        String[] names = new String[values.length];
        int current = -1;
        for (int i=0;i<values.length;i++) {
            names[i] = (key.equals("width") ? values[i]*9/16 : values[i]) + unit;
            if (values[i] == prefs.getInt(key,defaultValue)) current = i;
        }
        int selected = current;
        String value = selected < 0 || (key.equals("width") && prefs.contains("height"))
                ? new Settings(prefs).height + "p" : names[selected];
        TextView item = button(getString(title) + "    " + value, icon, () ->
                new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(names,selected,(d,i) -> {
                    d.dismiss();
                    SharedPreferences.Editor edit = prefs.edit().remove("preset");
                    if (key.equals("width")) edit.remove("height");
                    edit.putInt(key,values[i]).apply();
                    changed(key);
                    show();
                }).show());
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16),0,dp(16),0);
        add(item,54,10);
    }
    private Switch option(int title,int icon,String key,boolean defaultValue) {
        Switch sw = new Switch(this);
        sw.setText(title);
        sw.setTextColor(foreground);
        sw.setTextSize(14);
        sw.setBackground(box(panelColor,16));
        Drawable symbol = getDrawable(icon).mutate();
        symbol.setTint(foreground);
        sw.setCompoundDrawablesWithIntrinsicBounds(symbol,null,null,null);
        sw.setCompoundDrawablePadding(dp(8));
        sw.setPadding(dp(16),0,dp(12),0);
        sw.setChecked(prefs.getBoolean(key,defaultValue));
        sw.setOnCheckedChangeListener((v,b) -> { put(key,b); updatePower(); });
        add(sw,54,10);
        return sw;
    }
    private void updatePower() {
        if (prefs.getBoolean("power",false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void put(String key, boolean value) { prefs.edit().putBoolean(key,value).apply(); changed(key); }
    private void put(String key, int value) { prefs.edit().putInt(key,value).apply(); changed(key); }
    private static void changed(String key) {
        CameraService current = CameraService.instance;
        if (current != null) current.update(key);
    }
    private void pair() {
        CameraService service = CameraService.instance;
        String code = service == null ? null : service.manualCode();
        if (code != null) new AlertDialog.Builder(this).setTitle(R.string.pair_now)
                .setMessage(getString(R.string.manual) + "\n\n" + code)
                .setPositiveButton(R.string.close,null).show();
    }
    private boolean allowed(String permission) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }
    private void toggleMic() {
        if (!allowed(Manifest.permission.RECORD_AUDIO)) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            return;
        }
        put("mic", !prefs.getBoolean("mic",false));
        updateButtons();
    }
    private void toggle() {
        Intent service = new Intent(this, CameraService.class);
        if (CameraService.instance != null) { stopService(service); return; }
        if (!allowed(Manifest.permission.CAMERA)) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !allowed(Manifest.permission.POST_NOTIFICATIONS)
                && !prefs.contains("asked")) {
            prefs.edit().putBoolean("asked",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
            return;
        }
        if (!allowed(Manifest.permission.RECORD_AUDIO)) {
            prefs.edit().remove("mic").apply();
            updateButtons();
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants) {
        super.onRequestPermissionsResult(code,permissions,grants);
        if (code == 3 || grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
            if (code == 2) toggleMic();
            else { loadCameras(); toggle(); }
        } else toast(code == 1 ? R.string.camera_access : R.string.no_access);
    }
    private void toast(int id) { Toast.makeText(this,id,Toast.LENGTH_LONG).show(); }
}
