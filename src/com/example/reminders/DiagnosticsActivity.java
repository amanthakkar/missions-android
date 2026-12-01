package com.example.reminders;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Diagnostics screen v1 (v0.5 M1): the health numbers for the app.
 * Overlay / notification / battery / Samsung sleeping-list status,
 * next scheduled alarm, last sync + result, app version, pending
 * events (0 until the outbox lands in M3), and a test-mission button
 * that fires a popup in ~1 minute.
 *
 * Honest limits, stated on screen: the Samsung list cannot be checked
 * by the app (the status is the user's own confirmation), and the
 * test popup uses the current inexact alarm — it may arrive a few
 * minutes late until exact alarms land in M2.
 */
public class DiagnosticsActivity extends Activity {

    private LinearLayout content;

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
        title.setText("Diagnostics");
        title.setTextColor(UiKit.INK);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Is the app healthy? Everything below is read live "
                + "from the phone — nothing here is guessed.");
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(15);
        sub.setPadding(0, dp(6), 0, dp(20));
        root.addView(sub);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        content.removeAllViews();

        addRow("Display over other apps",
                Settings.canDrawOverlays(this) ? "Granted" : "Not granted");
        addRow("Notifications",
                notificationsGranted() ? "Granted" : "Not granted");
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean battery = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        addRow("Battery · Unrestricted",
                battery ? "Unrestricted" : "Optimised by Android");

        // v0.5 M2: exact alarms. On Android 14+ the grant starts
        // DENIED for newly installed apps — without it, popups may
        // arrive minutes late.
        addRow("Exact alarms", Diagnostics.exactAlarmText(this));
        if (!Diagnostics.exactAlarmsGranted(this)) {
            addExactAlarmActions();
        }

        // v0.5 M2: missions waiting for an answer (FIFO queue) and
        // missions missed while the phone was off.
        int waiting = PendingQueue.size(this);
        String waitingText = waiting == 0
                ? "None waiting"
                : waiting + " waiting — tap the notification or open the app";
        addRow("Missions waiting for an answer", waitingText);
        java.util.List<Mission> missed = MissedMissions.activeMissed(this);
        String missedText = missed.isEmpty()
                ? "None"
                : missed.size() + " missed while the phone was off";
        addRow("Missed while the phone was off", missedText);

        // Samsung list: no API exists to verify it — the status is the
        // user's own confirmation, labelled as such.
        boolean samsung = SetupActivity.isSamsungConfirmed(this);
        addRow("Never sleeping apps (Samsung)",
                "samsung".equalsIgnoreCase(Build.MANUFACTURER)
                        ? (samsung ? "Added — you confirmed"
                                   : "Not confirmed yet")
                        : "Not a Samsung phone — not needed");
        if ("samsung".equalsIgnoreCase(Build.MANUFACTURER) && !samsung) {
            addSamsungActions();
        }

        addRow("Next scheduled alarm", Diagnostics.nextAlarmText(this));
        addRow("Last sheet sync", Diagnostics.lastSyncText(this));
        addRow("App version", versionText());
        addRow("Pending events",
                Diagnostics.pendingEventsCount(this)
                        + " — waiting for sync (v0.5 M4)");
        addRow("Failed events",
                String.valueOf(Diagnostics.failedEventsCount(this)));
        addRow("Local store", Diagnostics.storeText(this));

        // v0.5 M4: Worker sync state + device token. The token is
        // generated once on first run and shown here so User can
        // allow-list it in the Worker's APP_TOKENS secret. Until a
        // Worker URL is set, the app uses the legacy sheet read.
        addRow("Worker sync", WorkerSyncClient.syncStateText(this));
        addRow("Worker URL",
                WorkerSyncClient.isConfigured(this)
                        ? WorkerSyncClient.getWorkerUrl(this)
                        : "Not configured");
        addRow("Device token (allow-list this in the Worker)",
                WorkerSyncClient.getOrCreateDeviceToken(this));

        // v0.7: FCM push registration state. The token is fetched on
        // app start and delivered to the Worker (POST /fcm-token);
        // a failure here is retried on the next start, never silent.
        addRow("Push notifications (FCM)", Fcm.statusText(this));

        TextView note = new TextView(this);
        note.setText(Diagnostics.exactAlarmsGranted(this)
                ? "Exact alarms are on — the test popup should fire on time."
                : "Exact alarms are off — the test popup may arrive late. "
                        + "Grant them in Setup (Alarms & reminders).");
        note.setTextColor(UiKit.MUTED);
        note.setTextSize(13);
        note.setPadding(0, dp(16), 0, dp(8));
        content.addView(note);

        Button test = UiKit.primaryButton(this,
                "Fire a test popup in ~1 minute");
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fireTestMission(); }
        });
        content.addView(test);

        Button worker = UiKit.secondaryButton(this, "Set Worker URL");
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(8);
        worker.setLayoutParams(wlp);
        worker.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showWorkerUrlDialog(); }
        });
        content.addView(worker);

        Button setup = UiKit.secondaryButton(this, "Open setup");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        setup.setLayoutParams(lp);
        setup.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(DiagnosticsActivity.this,
                        SetupActivity.class));
            }
        });
        content.addView(setup);
    }

    private void addSamsungActions() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        row.setLayoutParams(lp);

        Button open = new Button(this);
        open.setText("Open the Samsung list");
        open.setAllCaps(false);
        open.setTextSize(14);
        open.setTypeface(null, Typeface.BOLD);
        open.setTextColor(UiKit.ACCENT);
        open.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 8, this));
        open.setPadding(dp(12), dp(8), dp(12), dp(8));
        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SetupActivity.openSamsungNeverSleeping(DiagnosticsActivity.this);
            }
        });
        row.addView(open);

        Button confirmBtn = new Button(this);
        confirmBtn.setText("I've added it");
        confirmBtn.setAllCaps(false);
        confirmBtn.setTextSize(14);
        confirmBtn.setTypeface(null, Typeface.BOLD);
        confirmBtn.setTextColor(UiKit.INK);
        confirmBtn.setBackground(UiKit.roundedBg(UiKit.SURFACE, 8, this));
        confirmBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.leftMargin = dp(8);
        confirmBtn.setLayoutParams(cbLp);
        confirmBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SetupActivity.setSamsungConfirmed(DiagnosticsActivity.this, true);
                refresh();
            }
        });
        row.addView(confirmBtn);

        content.addView(row);
    }

    /** Deep-link to the exact-alarm grant (API 31+), with the app's
     * Settings page as the fallback. */
    private void addExactAlarmActions() {
        Button open = new Button(this);
        open.setText("Open Alarms settings");
        open.setAllCaps(false);
        open.setTextSize(14);
        open.setTypeface(null, Typeface.BOLD);
        open.setTextColor(UiKit.ACCENT);
        open.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 8, this));
        open.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        open.setLayoutParams(lp);
        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SetupActivity.openExactAlarmSettings(DiagnosticsActivity.this);
            }
        });
        content.addView(open);
    }

    /** Create a mission due in ~1 minute and schedule its popup. */
    private void fireTestMission() {
        MissionStore store = new MissionStore(this);
        Mission m = new Mission(store.nextId(), "Test mission — diagnostics",
                System.currentTimeMillis() + 60 * 1000L);
        m.list = "Personal";
        m.details = "Diagnostics test — tap Done when it pops up.";
        store.save(m);
        AlarmScheduler.schedule(this, m);
        ActivityLog.log(this, "Diagnostics test mission set — popup in ~1 min");
        Toast.makeText(this,
                "Test popup in about a minute — leave the app open or "
                        + "in the background",
                Toast.LENGTH_LONG).show();
    }

    /** Set (or clear) the Worker URL. Empty clears it. Setting a
     * URL does not by itself retire the CSV path — that happens
     * only after the first successful Worker sync. */
    private void showWorkerUrlDialog() {
        final android.widget.EditText input =
                new android.widget.EditText(this);
        input.setText(WorkerSyncClient.getWorkerUrl(this));
        input.setTextColor(UiKit.INK);
        input.setHint("https://missions-sync.<subdomain>.workers.dev");
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new android.app.AlertDialog.Builder(this)
                .setTitle("Worker URL")
                .setMessage("The Cloudflare Worker relay for two-way "
                        + "sync. Leave empty to keep the legacy sheet read.")
                .setView(input)
                .setPositiveButton("Save",
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d, int w) {
                                String url = input.getText().toString().trim();
                                if (!url.isEmpty()
                                        && !WorkerSync.isValidWorkerUrl(url)) {
                                    Toast.makeText(DiagnosticsActivity.this,
                                            "That does not look like an https URL",
                                            Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                WorkerSyncClient.setWorkerUrl(
                                        DiagnosticsActivity.this, url);
                                Toast.makeText(DiagnosticsActivity.this,
                                        url.isEmpty()
                                                ? "Worker URL cleared — legacy sheet read"
                                                : "Worker URL saved — syncs on next app open",
                                        Toast.LENGTH_LONG).show();
                                refresh();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addRow(String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(UiKit.MUTED);
        l.setTextSize(12);
        l.setTypeface(null, Typeface.BOLD);
        row.addView(l);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(UiKit.INK);
        v.setTextSize(15);
        row.addView(v);
        content.addView(row);
        View div = new View(this);
        div.setBackgroundColor(Color.parseColor("#E0E3E8"));
        content.addView(div, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
    }

    private boolean notificationsGranted() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private String versionText() {
        try {
            PackageInfo info = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            return "v" + info.versionName + " (code " + info.versionCode + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return getString(R.string.version_label);
        }
    }

    private int dp(int v) {
        return UiKit.dp(this, v);
    }
}
