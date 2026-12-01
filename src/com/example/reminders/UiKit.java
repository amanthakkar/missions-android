package com.example.reminders;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * Shared UI helpers for the mockup look (v0.3).
 * Light theme, blue accent #2f6bff — from the "Reminders App Mockups" Space.
 * All views are built in code (plain Java, no layout XML).
 */
public class UiKit {

    // ---- mockup palette ----
    // v0.5 M3 (audit gap 12): exact mockup tokens — BG was #F4F5F8,
    // ink was #191C22; the spec says #eef0f3 / #171a20.
    public static final int BG = 0xFFEEF0F3;          // phone screen background
    public static final int SURFACE = 0xFFFFFFFF;     // cards / sheets
    public static final int INK = 0xFF171A20;         // primary text
    public static final int MUTED = 0xFF5B6370;       // secondary text
    public static final int ACCENT = 0xFF2F6BFF;      // blue accent
    public static final int PALE_BLUE = 0xFFE8EFFF;   // snooze button bg
    public static final int GREEN = 0xFF17995A;
    public static final int PALE_GREEN = 0xFFE2F5EA;
    public static final int RED = 0xFFE2483A;         // failed red
    public static final int PINK_CARD = 0xFFFFF8F7;   // failed mission card
    public static final int AMBER = 0xFFB97A0C;
    public static final int PALE_AMBER = 0xFFFFF3D6; // snooze button bg (v0.6)
    public static final int GOLD = 0xFFFFC21F;        // GTA passed gold
    public static final int BORDER = 0xFFC9CED6;      // light grey border
    public static final int BLACK = 0xFF000000;

    // ---- dark palette (v0.8 §7) ----
    public static final int DARK_BG = 0xFF12141A;
    public static final int DARK_SURFACE = 0xFF1E212B;
    public static final int DARK_INK = 0xFFEDEFF3;
    public static final int DARK_MUTED = 0xFF9AA3B2;
    public static final int DARK_BORDER = 0xFF343945;
    public static final int DARK_PALE_BLUE = 0xFF22304D;

    /** True when the system is in dark mode. */
    public static boolean isDark(Context ctx) {
        int mode = ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** Context-aware tokens — new v0.8 views use these; legacy
     * views still use the light constants above (full migration is
     * tracked in the changelog as partial). */
    public static int bg(Context ctx) {
        return isDark(ctx) ? DARK_BG : BG;
    }

    public static int surface(Context ctx) {
        return isDark(ctx) ? DARK_SURFACE : SURFACE;
    }

    public static int ink(Context ctx) {
        return isDark(ctx) ? DARK_INK : INK;
    }

    public static int muted(Context ctx) {
        return isDark(ctx) ? DARK_MUTED : MUTED;
    }

    public static int border(Context ctx) {
        return isDark(ctx) ? DARK_BORDER : BORDER;
    }

    public static int paleBlue(Context ctx) {
        return isDark(ctx) ? DARK_PALE_BLUE : PALE_BLUE;
    }

    // ---- GTA display font (v0.5 M3, audit gap 1) ----
    // Anton (SIL OFL, Google Fonts) — a condensed heavy display face
    // close to the mockup's GTA-style lettering — bundled as an asset
    // (assets/fonts/Anton-Regular.ttf) so the manual pipeline can use
    // it without Gradle. Falls back to bold system type if the asset
    // is ever missing, so a bad asset can never crash an overlay.
    private static Typeface displayFace;

    public static Typeface displayTypeface(Context ctx) {
        if (displayFace != null) return displayFace;
        try {
            displayFace = Typeface.createFromAsset(
                    ctx.getAssets(), "fonts/Anton-Regular.ttf");
        } catch (Exception e) {
            displayFace = Typeface.DEFAULT_BOLD;
        }
        return displayFace;
    }

    public static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** True when the user (or system) has turned animations off
     * (animator duration scale 0 — the "reduce motion" signal). The
     * Passed/Failed overlays skip their pop/shake animations then;
     * tap-to-skip still dismisses them immediately. */
    public static boolean animationsDisabled(Context ctx) {
        try {
            return android.provider.Settings.Global.getFloat(
                    ctx.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f) == 0f;
        } catch (Exception e) {
            return false;
        }
    }

    /** Rounded-rectangle background, solid fill. */
    public static GradientDrawable roundedBg(int color, int radiusDp, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    /** Rounded-rectangle background with a stroke border, transparent fill. */
    public static GradientDrawable borderedBg(int strokeColor, int radiusDp, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(Color.TRANSPARENT);
        d.setStroke(dp(ctx, 1), strokeColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    /** Circular background (used for the done-toggle circles and check badge). */
    public static GradientDrawable circleBg(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    /** Circular outline (undone circle). */
    public static GradientDrawable circleOutline(int strokeColor, Context ctx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.TRANSPARENT);
        d.setStroke(dp(ctx, 2), strokeColor);
        return d;
    }

    /** A pill chip button. Selected = black bg, white text; otherwise
     * white bg, grey border, ink text. Returns the button so the caller
     * can wire its click listener.
     * v0.5 M3 (audit gap 4): a Button carries the platform default
     * minimum height (~48dp) and renders as a tall pill. Zeroing the
     * minimum height + explicit padding makes the slim mockup pill. */
    public static Button chip(Context ctx, String label, boolean selected) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        b.setTextColor(selected ? Color.WHITE : INK);
        b.setBackground(selected ? roundedBg(BLACK, 16, ctx)
                : borderedBg(BORDER, 16, ctx));
        if (!selected) b.getBackground().setColorFilter(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6));
        return b;
    }

    /** Section header, e.g. "TODAY" — small BLUE caps, Any.do style
     * (v0.6: was MUTED grey). */
    public static TextView sectionHeader(Context ctx, String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextColor(ACCENT);
        t.setTextSize(12);
        t.setTypeface(null, Typeface.BOLD);
        t.setLetterSpacing(0.15f);
        t.setPadding(0, dp(ctx, 18), 0, dp(ctx, 8));
        return t;
    }

    /** Small kicker line, e.g. "MISSION · TRAVEL LIST" (blue, bold). */
    public static TextView kicker(Context ctx, String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextColor(ACCENT);
        t.setTextSize(13);
        t.setTypeface(null, Typeface.BOLD);
        t.setLetterSpacing(0.12f);
        return t;
    }

    /** Subtle centred drag handle for a bottom sheet (v0.6): 36x4dp,
     * grey, rounded. The caller positions it at the sheet's top. */
    public static View dragHandle(Context ctx) {
        View h = new View(ctx);
        h.setBackground(roundedBg(BORDER, 2, ctx));
        return h;
    }

    /** A full-width action button (blue, white text, rounded corners). */
    public static Button primaryButton(Context ctx, String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackground(roundedBg(ACCENT, 10, ctx));
        b.setPadding(0, dp(ctx, 12), 0, dp(ctx, 12));
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** A full-width secondary button (white bg, grey border, ink text). */
    public static Button secondaryButton(Context ctx, String label) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(INK);
        b.setBackground(borderedBg(BORDER, 10, ctx));
        b.setPadding(0, dp(ctx, 12), 0, dp(ctx, 12));
        b.setGravity(Gravity.CENTER);
        return b;
    }
}
