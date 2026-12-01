package com.example.reminders;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * One-time setup screen (mockup Screen 8, v0.3).
 * Four permission cards. Three are actionable in v0.3:
 *   1. Display over other apps (required — deep-links to Settings)
 *   2. Notifications (runtime permission, Android 13+)
 *   3. Battery · Unrestricted (deep-links to the battery-optimisation list;
 *      no extra permission is declared for this — it only opens Settings)
 * The Location card is shown but NOT actionable in v0.3: location
 * missions (geofences) are a later version and no location permission
 * is declared. Tapping it explains that.
 * When cards 1, 2 and 4 are granted, the "All set" line appears.
 */
public class SetupActivity extends Activity {

    private static final int REQ_NOTIFY = 1;
    private static final String PREFS = "setup";
    private static final String KEY_DONE = "setup_done";
    /** User-confirmed: Missions was added to Samsung's "Never sleeping
     * apps". Samsung offers no API to check this, so the flag is the
     * user's own confirmation (v0.5 M1). */
    private static final String KEY_SAMSUNG = "samsung_never_sleeping_confirmed";

    /** True when the user confirmed adding Missions to Samsung's
     * "Never sleeping apps" (or the phone is not a Samsung). */
    public static boolean isSamsungConfirmed(Context ctx) {
        if (!"samsung".equalsIgnoreCase(Build.MANUFACTURER)) return true;
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SAMSUNG, false);
    }

    public static void setSamsungConfirmed(Context ctx, boolean confirmed) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SAMSUNG, confirmed).apply();
    }

    /** Deep-link to the exact-alarm grant (API 31+). Falls back to
     * the app's own Settings page. Never crashes. */
    public static void openExactAlarmSettings(Activity activity) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                Intent i = new Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
                return;
            } catch (Exception e) {
                // fall through to the app's Settings page
            }
        }
        try {
            Intent i = new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(activity,
                    "Open Settings → Apps → Missions → Alarms & reminders, "
                            + "and allow exact alarms",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Deep-link straight to Samsung's "Never sleeping apps" list
     * (Samsung's documented deep-link API, developer.samsung.com).
     * Falls back to the Device Care battery screen, then to the app's
     * own Settings page. Never crashes when the deep link is missing. */
    public static void openSamsungNeverSleeping(Activity activity) {
        try {
            Intent i = new Intent();
            i.setAction("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY");
            i.setPackage("com.samsung.android.lool");
            i.putExtra("activity_type", 2); // 2 = never sleeping apps
            activity.startActivity(i);
            return;
        } catch (Exception e) {
            // fall through to the next option
        }
        try {
            Intent i = new Intent();
            i.setComponent(new android.content.ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.ui.battery.BatteryActivity"));
            activity.startActivity(i);
            return;
        } catch (Exception e) {
            // fall through to the app's Settings page
        }
        try {
            Intent i = new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(activity,
                    "Open Settings → Battery → Background usage limits → "
                            + "Never sleeping apps, and add Missions",
                    Toast.LENGTH_LONG).show();
        }
    }

    private LinearLayout cards;
    private TextView allSet;
    private Button doneBtn;

    public static boolean isSetupDone(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_DONE, false);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        root.setPadding(dp(20), dp(28), dp(20), dp(28));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("One-time setup");
        title.setTextColor(UiKit.INK);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("A few switches, once. After this, missions just work — "
                + "flip them all to finish.");
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(15);
        sub.setPadding(0, dp(6), 0, dp(20));
        root.addView(sub);

        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        root.addView(cards);

        allSet = new TextView(this);
        allSet.setText("All set — missions will pop up and snooze on this "
                + "phone. Taps are saved on this phone only — nothing is "
                + "sent to Anton yet.");
        allSet.setTextColor(UiKit.GREEN);
        allSet.setTextSize(15);
        allSet.setTypeface(null, Typeface.BOLD);
        allSet.setPadding(0, dp(20), 0, dp(12));
        allSet.setVisibility(View.GONE);
        root.addView(allSet);

        doneBtn = UiKit.primaryButton(this, "Done — start using Missions");
        doneBtn.setVisibility(View.GONE);
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_DONE, true).apply();
                finish();
            }
        });
        root.addView(doneBtn);

        setContentView(scroll);
        refreshCards();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshCards();
    }

    private void refreshCards() {
        cards.removeAllViews();
        boolean overlay = Settings.canDrawOverlays(this);
        boolean notify = notificationsGranted();
        boolean battery = batteryUnrestricted();

        addCard("Display over other apps",
                "Lets the mission draw its half-screen popup on top of "
                        + "whatever you're using.",
                overlay, "Granted", "Not granted — tap to open Settings",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Intent i = new Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    }
                });

        addCard("Notifications",
                "The push channel that wakes the app when a mission fires.",
                notify, "Granted", "Not granted — tap to allow",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(new String[]{
                                    android.Manifest.permission.POST_NOTIFICATIONS},
                                    REQ_NOTIFY);
                        }
                    }
                });

        addCard("Location · Allow all the time",
                "Only used for geofences you set — 'when I arrive home', "
                        + "'at Walgreens'.",
                false, null, "Not in this version",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Toast.makeText(SetupActivity.this,
                                "Location missions come in a later version — "
                                        + "no location permission is requested yet",
                                Toast.LENGTH_LONG).show();
                    }
                });

        addCard("Battery · Unrestricted",
                "Stops Android from putting the app to sleep and eating "
                        + "a mission.",
                battery, "Granted", "Not set yet — tap to open Settings",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Intent i = new Intent(
                                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                        startActivity(i);
                    }
                });

        // v0.5 M2: exact alarms. Below API 31 no grant exists, so the
        // card is not shown there — canScheduleExact() is true by
        // definition on those versions.
        final boolean exact = AlarmScheduler.canScheduleExact(this);
        if (Build.VERSION.SDK_INT >= 31) {
            addCard("Exact alarms",
                    "Lets reminders fire at the exact minute, even when "
                            + "the phone is asleep. Without it, Android may "
                            + "delay popups by minutes.",
                    exact, "Granted",
                    "Not granted — tap to open Settings",
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            openExactAlarmSettings(SetupActivity.this);
                        }
                    });
        }

        // v0.5 M1: Samsung's sleeping-apps lists ignore the Battery ·
        // Unrestricted grant above — an unused app is put to sleep
        // after ~3 days, deep sleep after ~16 days. There is no API to
        // check the list, so the status below is the user's own
        // confirmation. Only shown on Samsung phones.
        final boolean samsungConfirmed = isSamsungConfirmed(this);
        if ("samsung".equalsIgnoreCase(Build.MANUFACTURER)) {
            addSamsungCard(samsungConfirmed);
        }

        boolean ready = overlay && notify && battery && samsungConfirmed && exact;
        allSet.setVisibility(ready ? View.VISIBLE : View.GONE);
        doneBtn.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (ready && !isSetupDone(this)) {
            // First time reaching all-set: remember it, but still let the
            // user tap Done to leave.
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_DONE, true).apply();
        }
    }

    /** One setup card (v0.5 M3, audit gap 13): the mockup's cards read
     * as a status line ("Granted · ON" / "Not set yet — tap the
     * switch") with an implied toggle — not a status line PLUS a
     * full-width button. The whole card is the tap target now; the
     * status line already says what tapping does. */
    private void addCard(String title, String desc, boolean granted,
                         String grantedText, String notGrantedText,
                         View.OnClickListener action) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedBg(UiKit.SURFACE, 12, this));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        card.setClickable(true);
        card.setOnClickListener(action);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(UiKit.INK);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        card.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(UiKit.MUTED);
        d.setTextSize(14);
        d.setPadding(0, dp(4), 0, dp(8));
        card.addView(d);

        TextView status = new TextView(this);
        if (granted) {
            status.setText("● " + grantedText);
            status.setTextColor(UiKit.GREEN);
        } else {
            status.setText("● " + notGrantedText);
            status.setTextColor(UiKit.AMBER);
        }
        status.setTextSize(14);
        status.setTypeface(null, Typeface.BOLD);
        card.addView(status);

        cards.addView(card);
    }

    /** Samsung "Never sleeping apps" card: a deep-link button plus a
     * "I've added it" confirmation (no API exists to verify the list).
     * The card is only shown on Samsung phones. */
    private void addSamsungCard(final boolean confirmed) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedBg(UiKit.SURFACE, 12, this));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText("Never sleeping apps (Samsung)");
        t.setTextColor(UiKit.INK);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        card.addView(t);

        TextView d = new TextView(this);
        d.setText("Samsung still puts unused apps to sleep even with "
                + "Battery · Unrestricted — after ~3 days, alarms stop. "
                + "Add Missions to Never sleeping apps: the button opens "
                + "the list, tap + and pick Missions.");
        d.setTextColor(UiKit.MUTED);
        d.setTextSize(14);
        d.setPadding(0, dp(4), 0, dp(8));
        card.addView(d);

        TextView status = new TextView(this);
        if (confirmed) {
            status.setText("● Added — you confirmed");
            status.setTextColor(UiKit.GREEN);
        } else {
            status.setText("● Not confirmed yet");
            status.setTextColor(UiKit.AMBER);
        }
        status.setTextSize(14);
        status.setTypeface(null, Typeface.BOLD);
        card.addView(status);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);
        btnRow.setLayoutParams(brLp);

        Button open = new Button(this);
        open.setText("Open");
        open.setAllCaps(false);
        open.setTextSize(14);
        open.setTypeface(null, Typeface.BOLD);
        open.setTextColor(UiKit.ACCENT);
        open.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 8, this));
        open.setPadding(dp(12), dp(8), dp(12), dp(8));
        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openSamsungNeverSleeping(SetupActivity.this);
            }
        });
        btnRow.addView(open);

        Button confirmBtn = new Button(this);
        confirmBtn.setText(confirmed ? "Added ✓" : "I've added it");
        confirmBtn.setAllCaps(false);
        confirmBtn.setTextSize(14);
        confirmBtn.setTypeface(null, Typeface.BOLD);
        confirmBtn.setTextColor(confirmed ? UiKit.GREEN : UiKit.INK);
        confirmBtn.setBackground(UiKit.roundedBg(
                confirmed ? UiKit.PALE_GREEN : UiKit.SURFACE, 8, this));
        confirmBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = dp(8);
        confirmBtn.setLayoutParams(cbLp);
        confirmBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setSamsungConfirmed(SetupActivity.this, true);
                refreshCards();
            }
        });
        btnRow.addView(confirmBtn);

        card.addView(btnRow);
        cards.addView(card);
    }

    private boolean notificationsGranted() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean batteryUnrestricted() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private int dp(int v) {
        return UiKit.dp(this, v);
    }
}
