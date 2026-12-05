package com.example.reminders;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.ScaleAnimation;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mission list screen (v0.3, mockup Screen 6).
 * Light theme, greeting header, filter chips, TODAY / NO DEADLINE /
 * TOMORROW / LATER sections, circle-toggle rows, blue + FAB, and a
 * bottom tab bar: Lists / Calendar / Profile.
 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFY = 1;
    private static final int REQ_RECORD_AUDIO = 2;
    private static final String SYNC_PREFS = "sheet_sync";
    private static final String KEY_SPREADSHEET_ID = "spreadsheet_id";
    private static final String KEY_REMOVED = "removed_sheet_ids";

    private static final int TAB_LISTS = 0;
    private static final int TAB_RADAR = 1;
    private static final int TAB_PROFILE = 2;
    private static final int TAB_POTENTIAL = 3;
    /** v0.8: Mission Control is the default tab. */
    private static final int TAB_HOME = 4;

    /** Intent extra (v0.8 §4): the mic widget opens the composer
     * straight into voice capture. */
    public static final String EXTRA_START_VOICE = "start_voice";

    private static final String[] STANDARD_LISTS = {
            "Personal", "Home", "Travel", "Shared"};

    private MissionStore store;
    private PotentialStore potentialStore;
    // Potential tab (v0.5 M4): list filter, title search, and whether
    // dismissed items are shown. Potentials never fire or pop.
    private String potentialFilter = "All";
    private String potentialQuery = "";
    private boolean potentialShowDismissed = false;
    // The potential being converted: set before the composer opens,
    // consumed when the mission is created (potential_converted).
    private Potential convertingPotential;
    private FrameLayout root;
    private LinearLayout headerArea;
    private ScrollView contentScroll;
    private LinearLayout content;
    private TextView syncStatus;
    private LinearLayout tabBar;
    private int currentTab = TAB_HOME;
    private String filter = "All";
    /** v0.8 Home: the selected "What should I do now?" lane. */
    private String homePick = "Quick wins";

    // Swipe-undo bar (v0.6): shown after a swipe-right Done, with the
    // mission to reopen if the user taps UNDO. One bar at a time.
    private View undoBar;
    private Mission undoMission;
    private final Handler undoHandler = new Handler();
    private final Runnable hideUndo = new Runnable() {
        @Override public void run() { hideUndoBar(); }
    };

    // Voice capture (v0.6): SpeechRecognizer first, MediaRecorder
    // fallback. Only one capture runs at a time.
    private SpeechRecognizer speechRecognizer;
    private MediaRecorder voiceRecorder;
    private Mission voiceRecordingMission;
    private String voiceRecordingPath;
    private boolean voiceFallbackTried;

    // Voice capture UI (v0.6.1): the recording sheet (pulsing mic,
    // timer, "Tap to stop") and playback state. One capture and one
    // playback run at a time.
    private static final int VOICE_IDLE = 0;
    private static final int VOICE_LISTENING = 1;
    private static final int VOICE_RECORDING = 2;
    private int voiceCaptureMode = VOICE_IDLE;
    private long voiceCaptureStartMillis;
    /** v0.8 long-form: accumulated seconds across pauses, and
     * whether the recorder is currently paused. The timer uses
     * VoiceSession.elapsedSeconds so pauses never count. */
    private long voiceAccumulatedSec;
    private boolean voicePaused;
    private Sheet voiceSheet;
    private TextView voiceTimerText;
    private TextView voiceStatusText;
    private TextView voicePartialText;
    private View voicePulseView;
    private ObjectAnimator voicePulse;
    private final Handler voiceTimerHandler = new Handler();
    private final Runnable voiceTimerTick = new Runnable() {
        @Override public void run() {
            if (voiceTimerText != null) {
                long elapsed = VoiceSession.elapsedSeconds(
                        voiceAccumulatedSec, voiceCaptureStartMillis,
                        SystemClock.elapsedRealtime());
                voiceTimerText.setText(VoiceNotes.formatDuration(elapsed));
                // 10-minute cap (v0.8 §5): stop cleanly, never cut
                // off mid-word without telling the owner.
                if (VoiceSession.hitCap(elapsed)) {
                    stopAudioRecording();
                    Toast.makeText(MainActivity.this,
                            "10-minute limit — recording stopped",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                voiceTimerHandler.postDelayed(this, 500);
            }
        }
    };
    private MediaPlayer voicePlayer;
    private long playingMissionId = -1;
    private GlyphView playingGlyph;
    private TextView playingLabel;
    private String playingLabelText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new MissionStore(this);
        potentialStore = new PotentialStore(this);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.BG);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        root.addView(main, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        headerArea = new LinearLayout(this);
        headerArea.setOrientation(LinearLayout.VERTICAL);
        headerArea.setPadding(dp(20), dp(28), dp(20), 0);
        main.addView(headerArea);

        syncStatus = new TextView(this);
        syncStatus.setTextColor(UiKit.MUTED);
        syncStatus.setTextSize(13);
        syncStatus.setVisibility(View.GONE);
        syncStatus.setPadding(dp(20), dp(8), dp(20), 0);
        main.addView(syncStatus);

        contentScroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        contentScroll.setLayoutParams(scrollLp);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), 0, dp(20), dp(16));
        contentScroll.addView(content);
        main.addView(contentScroll);

        View divider = new View(this);
        divider.setBackgroundColor(Color.parseColor("#E0E3E8"));
        main.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(UiKit.SURFACE);
        tabBar.setPadding(0, dp(8), 0, dp(8));
        main.addView(tabBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        this.tabBar = tabBar;
        addTabButton(tabBar, R.string.tab_home, TAB_HOME, GlyphView.TARGET);
        addTabButton(tabBar, R.string.tab_lists, TAB_LISTS, GlyphView.LIST);
        addTabButton(tabBar, R.string.tab_radar, TAB_RADAR, GlyphView.CALENDAR);
        addTabButton(tabBar, R.string.tab_potential, TAB_POTENTIAL, GlyphView.INBOX);
        addTabButton(tabBar, R.string.tab_profile, TAB_PROFILE, GlyphView.PROFILE);

        // v0.5 M3 (audit gap 4): a real FAB — ImageButton with a plus
        // drawable and elevation, centred by construction. The old
        // Button + "+" glyph had platform insets that pushed the glyph
        // off-centre and no shadow.
        ImageButton fab = new ImageButton(this);
        fab.setImageResource(R.drawable.plus);
        fab.setContentDescription("Add mission");
        fab.setBackground(UiKit.circleBg(UiKit.ACCENT));
        fab.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        fab.setPadding(dp(14), dp(14), dp(14), dp(14));
        fab.setElevation(dp(6));
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(
                dp(56), dp(56), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(16);
        fabLp.bottomMargin = dp(72);
        fab.setLayoutParams(fabLp);
        fab.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showComposer(); }
        });
        root.addView(fab);

        // v0.6: voice button — a 48dp white circle with the MIC glyph,
        // directly ABOVE the + FAB in the bottom-right column.
        FrameLayout micBtn = new FrameLayout(this);
        micBtn.setBackground(UiKit.circleBg(UiKit.SURFACE));
        micBtn.setElevation(dp(4));
        micBtn.setContentDescription("Add mission by voice");
        GlyphView micGlyph = new GlyphView(this);
        micGlyph.setGlyph(GlyphView.MIC);
        micGlyph.setColor(UiKit.INK);
        FrameLayout.LayoutParams micGlyphLp = new FrameLayout.LayoutParams(
                dp(24), dp(24), Gravity.CENTER);
        micGlyph.setLayoutParams(micGlyphLp);
        micBtn.addView(micGlyph);
        FrameLayout.LayoutParams micLp = new FrameLayout.LayoutParams(
                dp(48), dp(48), Gravity.BOTTOM | Gravity.END);
        micLp.rightMargin = dp(20);
        micLp.bottomMargin = dp(140); // 72 (FAB zone) + 56 (FAB) + 12 gap
        micBtn.setLayoutParams(micLp);
        micBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onMicTapped(); }
        });
        root.addView(micBtn);

        setContentView(root);

        if (!SetupActivity.isSetupDone(this)) {
            startActivity(new Intent(this, SetupActivity.class));
        }

        showTab(TAB_HOME);
        runSync(true); // auto-sync from the Sheet on open (quiet on success)

        // v0.8 §4: the mic widget opens straight into long-form
        // recording (no dictation step, no pause cutoff). The
        // recording creates its own mission; no composer needed.
        if (getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_START_VOICE, false)) {
            startLongFormRecording();
        }

        // v0.7: register the FCM push token on app start (background
        // thread, never blocks). Delivers it to the Worker so Anton
        // can push new/updated missions later; a failed fetch is
        // retried on the next start and shown in Diagnostics.
        Fcm.registerToken(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v0.8 §1/§2: open-time sweeps — missed hard deadlines fail
        // here (never by snoozing), parked potentials resurface.
        AlarmReceiver.runDeadlineSweep(this);
        potentialStore.resurfaceDue();
        refreshContent();
        // v0.5 M2: re-schedule every alarm on open (reboot / force-stop
        // recovery — alarms do not survive either), then bring back
        // the oldest unanswered popup.
        AlarmRescheduler.rescheduleAll(this, false);
        // v0.5 M3: retry the offline outbox on open. No endpoint
        // exists yet (Worker = M4), so this is a no-op that reports
        // the pending count — the call site stays the same when M4
        // plugs the sender in here.
        Outbox.flush(this);
        // v0.8 §2: pull Anton's monitors in the background (Watching
        // view). Never on the UI thread; failure just leaves the
        // last known rows in place.
        refreshMonitorsInBackground();
        reopenPendingPopup();
    }

    /** Pull GET /monitors on a background thread and store the rows
     * (MonitorStore). The Watching card re-renders on the next
     * refresh; a failed pull keeps the previous rows. */
    private void refreshMonitorsInBackground() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.util.List<MonitorStore.Monitor> monitors =
                            WorkerSyncClient.pullMonitors(MainActivity.this);
                    if (!monitors.isEmpty()) {
                        new MonitorStore(MainActivity.this).upsertAll(monitors);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (currentTab == TAB_HOME) refreshContent();
                            }
                        });
                    }
                } catch (Exception e) {
                    android.util.Log.w("MainActivity",
                            "monitor pull failed: " + e);
                }
            }
        }).start();
    }

    /**
     * A popup fired but was never answered (e.g. Home swipe, app
     * killed, phone locked): bring the oldest one straight back
     * (FIFO order). Delegates to AlarmReceiver.launchHeadPopup,
     * which also handles queued routines (v0.9) and never launches
     * over a lock screen. The pending entry is cleared by the
     * popup's action.
     */
    private boolean reopenPendingPopup() {
        if (PendingQueue.peek(this) == null) return false;
        if (AlarmReceiver.isDeviceLocked(this)) return false;
        return AlarmReceiver.launchHeadPopup(this);
    }

    // ---------------- tabs ----------------

    /** A tab is a vertical icon + label (v0.6, Any.do style): glyph
     * above the text, selected = blue bold, unselected = muted. */
    private void addTabButton(LinearLayout tabBar, int labelRes,
                              final int tab, int glyph) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setTag(tab);
        cell.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTab(tab); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cell.setLayoutParams(lp);

        GlyphView icon = new GlyphView(this);
        icon.setGlyph(glyph);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                dp(22), dp(22));
        iconLp.gravity = Gravity.CENTER_HORIZONTAL;
        icon.setLayoutParams(iconLp);
        icon.setTag("tab_icon");
        cell.addView(icon);

        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(13);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(2), 0, 0);
        label.setTag("tab_label");
        cell.addView(label);

        tabBar.addView(cell);
        updateTabStyles(tabBar);
    }

    private void updateTabStyles(LinearLayout tabBar) {
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            View v = tabBar.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout cell = (LinearLayout) v;
            int tab = (Integer) cell.getTag();
            boolean sel = tab == currentTab;
            GlyphView icon = (GlyphView) cell.findViewWithTag("tab_icon");
            TextView label = (TextView) cell.findViewWithTag("tab_label");
            if (icon != null) icon.setColor(sel ? UiKit.ACCENT : UiKit.MUTED);
            if (label != null) {
                // v0.5 M4: the Potential tab carries a pending-count
                // badge in its label ("Potential (12)").
                if (tab == TAB_POTENTIAL && potentialStore != null) {
                    int n = potentialStore.countPending();
                    label.setText(n > 0 ? "Potential (" + n + ")" : "Potential");
                }
                label.setTextColor(sel ? UiKit.ACCENT : UiKit.MUTED);
                label.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
    }

    private void showTab(int tab) {
        currentTab = tab;
        headerArea.setVisibility(tab == TAB_LISTS ? View.VISIBLE : View.GONE);
        if (tabBar != null) updateTabStyles(tabBar);
        refreshContent();
    }

    // ---------------- content ----------------

    private void refreshContent() {
        if (currentTab == TAB_HOME) {
            headerArea.removeAllViews();
            buildHomeContent();
        } else if (currentTab == TAB_LISTS) {
            buildHeader();
            buildListsContent();
        } else if (currentTab == TAB_RADAR) {
            headerArea.removeAllViews();
            buildRadarContent();
        } else if (currentTab == TAB_POTENTIAL) {
            headerArea.removeAllViews();
            buildPotentialContent();
        } else {
            headerArea.removeAllViews();
            buildProfileContent();
        }
        if (tabBar != null) updateTabStyles(tabBar);
        // v0.8 §4: keep the next-mission widget in step.
        NextMissionWidgetProvider.refresh(this);
    }

    private void buildHeader() {
        headerArea.removeAllViews();
        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        int greetRes = hour < 12 ? R.string.greeting_morning
                : hour < 18 ? R.string.greeting_afternoon
                : R.string.greeting_evening;
        TextView greet = new TextView(this);
        greet.setText(greetRes);
        greet.setTextColor(UiKit.INK);
        greet.setTextSize(26);
        greet.setTypeface(null, Typeface.BOLD);
        headerArea.addView(greet);

        int leftToday = 0;
        for (Mission m : store.loadAll()) {
            if (!m.done && !m.hasNoDeadline() && isToday(m.dueMillis)) leftToday++;
        }
        TextView date = new TextView(this);
        String dateStr = DateFormat.format("EEEE, MMM d", now).toString();
        // v0.6: "1 missions left today" was wrong — singular when 1.
        date.setText(leftToday == 1
                ? getString(R.string.missions_left_today_one, dateStr)
                : getString(R.string.missions_left_today, dateStr, leftToday));
        date.setTextColor(UiKit.MUTED);
        date.setTextSize(15);
        date.setPadding(0, dp(4), 0, dp(14));
        headerArea.addView(date);

        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chipsScroll.addView(chips);
        headerArea.addView(chipsScroll);

        List<String> chipLabels = new ArrayList<String>();
        chipLabels.add("All");
        for (String s : STANDARD_LISTS) chipLabels.add(s);
        // Any other distinct list values (e.g. "Test", "Reading") get a chip.
        Set<String> seen = new LinkedHashSet<String>();
        for (String s : chipLabels) seen.add(s.toLowerCase());
        for (Mission m : store.loadAll()) {
            String disp = displayList(m.list);
            if (disp != null && !seen.contains(disp.toLowerCase())) {
                seen.add(disp.toLowerCase());
                chipLabels.add(disp);
            }
        }
        for (final String label : chipLabels) {
            Button chip = UiKit.chip(this, label, label.equalsIgnoreCase(filter));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    filter = label;
                    refreshContent();
                }
            });
            chips.addView(chip);
        }
    }

    /** Missions matching the current filter, in store order. */
    private List<Mission> filtered() {
        List<Mission> out = new ArrayList<Mission>();
        for (Mission m : store.loadAll()) {
            if (filter.equalsIgnoreCase("All")) { out.add(m); continue; }
            String disp = displayList(m.list);
            if (disp != null && disp.equalsIgnoreCase(filter)) out.add(m);
            else if ("Shared".equalsIgnoreCase(filter)
                    && "Shared with Partner".equalsIgnoreCase(m.list)) out.add(m);
        }
        return out;
    }

    private void buildListsContent() {
        content.removeAllViews();
        List<Mission> all = filtered();
        List<Mission> today = new ArrayList<Mission>();
        List<Mission> noDeadline = new ArrayList<Mission>();
        List<Mission> tomorrow = new ArrayList<Mission>();
        List<Mission> later = new ArrayList<Mission>();
        for (Mission m : all) {
            if (m.hasNoDeadline()) noDeadline.add(m);
            else if (isToday(m.dueMillis) || m.dueMillis < startOfToday()) today.add(m);
            else if (isTomorrow(m.dueMillis)) tomorrow.add(m);
            else later.add(m);
        }
        // v0.5 M2: missions whose due time passed while the phone was
        // off. They were NOT fired all at once — they surface here as
        // overdue, and this banner says why.
        final List<Mission> missed = MissedMissions.activeMissed(this);
        if (!missed.isEmpty()) {
            LinearLayout banner = new LinearLayout(this);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackground(UiKit.roundedBg(
                    Color.parseColor("#FFF7E6"), 12, this));
            banner.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.bottomMargin = dp(8);
            banner.setLayoutParams(blp);
            TextView text = new TextView(this);
            text.setText(getString(R.string.missed_banner, missed.size()));
            text.setTextColor(UiKit.AMBER);
            text.setTextSize(14);
            text.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            text.setLayoutParams(tlp);
            banner.addView(text);
            Button clear = new Button(this);
            clear.setText(R.string.missed_clear);
            clear.setAllCaps(false);
            clear.setTextSize(14);
            clear.setTypeface(null, Typeface.BOLD);
            clear.setTextColor(UiKit.AMBER);
            clear.setBackground(UiKit.borderedBg(UiKit.AMBER, 8, this));
            clear.setMinHeight(0);
            clear.setMinimumHeight(0);
            clear.setPadding(dp(12), dp(6), dp(12), dp(6));
            clear.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    MissedMissions.clearAll(MainActivity.this);
                    refreshContent();
                }
            });
            banner.addView(clear);
            content.addView(banner);
        }
        addSection(R.string.section_today, today, false);
        addSection(R.string.section_no_deadline, noDeadline, false);
        addSection(R.string.section_tomorrow, tomorrow, true);
        addSection(R.string.section_later, later, true);
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.no_missions);
            empty.setTextColor(UiKit.MUTED);
            empty.setTextSize(15);
            empty.setPadding(0, dp(24), 0, 0);
            content.addView(empty);
        }
    }

    // ---------------- Mission Control home (v0.8 §2) ----------------

    /** The default tab: calm, premium, one-handed. A greeting, the
     * "What should I do now?" strip (transparent local filtering,
     * labelled "On-device picks"), the next immediate mission and
     * the active Doing session as LARGE cards, later commitments as
     * smaller rows, and compact counts (Anton attention, Watching,
     * Potential) — plus the search box and tonight's routine. */
    private void buildHomeContent() {
        content.removeAllViews();
        long now = System.currentTimeMillis();
        List<Mission> all = store.loadAll();

        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int greetRes = hour < 12 ? R.string.greeting_morning
                : hour < 18 ? R.string.greeting_afternoon
                        : R.string.greeting_evening;
        TextView greet = new TextView(this);
        greet.setText(greetRes);
        greet.setTextColor(UiKit.ink(this));
        greet.setTextSize(26);
        greet.setTypeface(null, Typeface.BOLD);
        greet.setPadding(0, dp(12), 0, dp(2));
        content.addView(greet);

        TextView date = new TextView(this);
        date.setText(DateFormat.format("EEEE, MMM d", cal).toString());
        date.setTextColor(UiKit.muted(this));
        date.setTextSize(15);
        date.setPadding(0, 0, 0, dp(12));
        content.addView(date);

        // Search box → the local search view.
        final EditText search = new EditText(this);
        search.setHint("Search missions, notes, history…");
        search.setTextColor(UiKit.ink(this));
        search.setHintTextColor(UiKit.muted(this));
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        search.setBackground(UiKit.borderedBg(UiKit.border(this), 10, this));
        search.setFocusable(false);
        search.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSearchView(); }
        });
        content.addView(search);

        // "What should I do now?" — on-device picks only (no backend
        // ranking exists yet; the label says so). v0.9 experiment:
        // the lanes hide when the owner turns Home picks off.
        if (Prefs.expEnabled(this, Experiments.HOME_PICKS,
                Experiments.defaultOn(Experiments.HOME_PICKS))) {
        content.addView(UiKit.sectionHeader(this,
                "WHAT SHOULD I DO NOW? · ON-DEVICE PICKS"));
        final String[] pickLabels = {"Quick wins", "Low effort",
                "Deep focus", "30 min"};
        HorizontalScrollView pickScroll = new HorizontalScrollView(this);
        pickScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout picks = new LinearLayout(this);
        picks.setOrientation(LinearLayout.HORIZONTAL);
        pickScroll.addView(picks);
        for (final String label : pickLabels) {
            Button chip = UiKit.chip(this, label,
                    label.equals(homePick));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    homePick = label;
                    refreshContent();
                }
            });
            picks.addView(chip);
        }
        content.addView(pickScroll);
        List<Mission> pickList = pickMissions(all, homePick, now);
        if (pickList.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("Nothing in this lane right now.");
            none.setTextColor(UiKit.muted(this));
            none.setTextSize(14);
            none.setPadding(0, dp(8), 0, dp(4));
            content.addView(none);
        } else {
            for (Mission m : pickList) {
                content.addView(buildRow(m, false));
            }
        }
        } // Home picks experiment

        // Next immediate mission + active Doing session, LARGE.
        Mission next = nextImmediate(all, now);
        Mission doing = activeDoing(all);
        if (next != null || doing != null) {
            content.addView(UiKit.sectionHeader(this, "UP NEXT"));
            if (doing != null) {
                content.addView(buildLargeCard(doing,
                        "DOING NOW · " + Doing.startedAgoText(
                                doing.doingUntilMillis, now)));
            }
            if (next != null && (doing == null || next.id != doing.id)) {
                content.addView(buildLargeCard(next, "NEXT"));
            }
        }

        // Later commitments, smaller rows.
        List<Mission> later = laterCommitments(all, now);
        if (!later.isEmpty()) {
            content.addView(UiKit.sectionHeader(this, "LATER"));
            for (Mission m : later) content.addView(buildRow(m, false));
        }

        // Compact counts.
        content.addView(UiKit.sectionHeader(this, "COUNTS"));
        int attention = antonAttentionCount();
        int watching = new MonitorStore(this).count();
        int potential = potentialStore.countPending();
        content.addView(countRow("Anton attention", attention,
                "Blocked missions + events waiting for Anton"));
        content.addView(countRow("Watching", watching,
                "Things Muse is monitoring for you"));
        content.addView(countRow("Potential", potential,
                "Ideas waiting for your call"));

        // Watching card (never implies a monitor is running unless
        // Anton published it).
        buildWatchingCard();

        // Tonight's routine, when enabled.
        if (Prefs.nightEnabled(this)) {
            content.addView(UiKit.sectionHeader(this, "TONIGHT"));
            TextView routine = new TextView(this);
            routine.setText("Nightly pass · 9 PM · "
                    + Prefs.nightChecklist(this).length + " items");
            routine.setTextColor(UiKit.muted(this));
            routine.setTextSize(14);
            routine.setPadding(0, dp(4), 0, dp(4));
            content.addView(routine);
        }
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.no_missions);
            empty.setTextColor(UiKit.muted(this));
            empty.setTextSize(15);
            empty.setPadding(0, dp(24), 0, 0);
            content.addView(empty);
        }
    }

    /** Transparent local picks: Quick wins = ≤15 min, Low effort =
     * effort low, Deep focus = effort deep / ≥30 min, 30 min = fits
     * in half an hour. Due-first ordering, max 3. */
    private List<Mission> pickMissions(List<Mission> all, String pick,
                                       long now) {
        List<Mission> out = new ArrayList<Mission>();
        for (Mission m : all) {
            if (m.done || m.failed) continue;
            if ("Quick wins".equals(pick)) {
                if (m.estimatedMinutes > 0 && m.estimatedMinutes <= 15) {
                    out.add(m);
                }
            } else if ("Low effort".equals(pick)) {
                if ("low".equals(m.effort)) out.add(m);
            } else if ("Deep focus".equals(pick)) {
                if ("deep".equals(m.effort)
                        || m.estimatedMinutes >= 30) out.add(m);
            } else if ("30 min".equals(pick)) {
                if (m.estimatedMinutes > 0 && m.estimatedMinutes <= 30) {
                    out.add(m);
                }
            }
        }
        Collections.sort(out, new Comparator<Mission>() {
            @Override public int compare(Mission a, Mission b) {
                long da = a.effectiveReminderMillis() == 0 ? Long.MAX_VALUE
                        : a.effectiveReminderMillis();
                long db = b.effectiveReminderMillis() == 0 ? Long.MAX_VALUE
                        : b.effectiveReminderMillis();
                return Long.compare(da, db);
            }
        });
        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    /** The next immediate mission: the soonest un-done, un-failed
     * timed mission. */
    private Mission nextImmediate(List<Mission> all, long now) {
        Mission best = null;
        for (Mission m : all) {
            if (m.done || m.failed) continue;
            long t = m.effectiveReminderMillis();
            if (t <= 0) continue;
            if (best == null
                    || t < best.effectiveReminderMillis()) best = m;
        }
        return best;
    }

    /** The mission currently in a Doing session, if any. */
    private Mission activeDoing(List<Mission> all) {
        for (Mission m : all) {
            if (!m.done && Doing.isInDoingMode(m.doingUntilMillis)) {
                return m;
            }
        }
        return null;
    }

    /** Open the bottom half-screen preview for a mission (the same
     * preview the v0.7 list rows open: OverlayActivity with the
     * mission id + "preview"). Radar rows, search hits and Home
     * cards all funnel through here. */
    private void openMissionPreview(Mission m) {
        if (m == null) return;
        Intent i = new Intent(this, OverlayActivity.class);
        i.putExtra(AlarmScheduler.EXTRA_MISSION_ID, m.id);
        i.putExtra("preview", true);
        startActivity(i);
    }

    /** Later commitments: timed missions after the next one, max 5. */
    private List<Mission> laterCommitments(List<Mission> all, long now) {
        List<Mission> timed = new ArrayList<Mission>();
        Mission next = nextImmediate(all, now);
        for (Mission m : all) {
            if (m.done || m.failed) continue;
            if (m.effectiveReminderMillis() <= 0) continue;
            if (next != null && m.id == next.id) continue;
            timed.add(m);
        }
        Collections.sort(timed, new Comparator<Mission>() {
            @Override public int compare(Mission a, Mission b) {
                return Long.compare(a.effectiveReminderMillis(),
                        b.effectiveReminderMillis());
            }
        });
        return timed.size() > 5 ? timed.subList(0, 5) : timed;
    }

    /** Anton attention items: blocked missions + outbox events
     * sent but not yet acknowledged. */
    private int antonAttentionCount() {
        int n = 0;
        for (Mission m : store.loadAll()) {
            if (!m.done && m.blockedReason != null) n++;
        }
        n += Outbox.pendingCount(this);
        return n;
    }

    private View countRow(String label, int count, String hint) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundedBg(UiKit.surface(this), 10, this));
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(UiKit.ink(this));
        l.setTextSize(15);
        l.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        l.setLayoutParams(llp);
        row.addView(l);
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextColor(UiKit.muted(this));
        h.setTextSize(12);
        h.setPadding(dp(8), 0, dp(8), 0);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        h.setLayoutParams(hlp);
        row.addView(h);
        TextView c = new TextView(this);
        c.setText(String.valueOf(count));
        c.setTextColor(UiKit.ACCENT);
        c.setTextSize(18);
        c.setTypeface(null, Typeface.BOLD);
        row.addView(c);
        return row;
    }

    /** A large card for the next mission / Doing session. Tapping
     * opens the popup preview. */
    private View buildLargeCard(final Mission m, String kicker) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedBg(UiKit.surface(this), 14, this));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        TextView k = UiKit.kicker(this, kicker);
        card.addView(k);
        TextView t = new TextView(this);
        t.setText(m.title);
        t.setTextColor(UiKit.ink(this));
        t.setTextSize(20);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(6), 0, 0);
        card.addView(t);
        TextView meta = new TextView(this);
        String when = m.effectiveReminderMillis() > 0
                ? DateFormat.format("EEE h:mm a",
                        m.effectiveReminderMillis()).toString()
                : "No time set";
        String dl = m.hardDeadlineMillis > 0
                ? " · " + DeadlineCheck.deadlineLine(m,
                        System.currentTimeMillis())
                : "";
        meta.setText(when + dl);
        meta.setTextColor(UiKit.muted(this));
        meta.setTextSize(14);
        meta.setPadding(0, dp(4), 0, 0);
        card.addView(meta);
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openMissionPreview(m);
            }
        });
        return card;
    }

    /** Watching card: monitors Anton published, with expected
     * outcome, next check, external deadline and last verified
     * status. Empty state says plainly that no monitor is
     * confirmed — never implying one is running. */
    private void buildWatchingCard() {
        content.addView(UiKit.sectionHeader(this, "WATCHING"));
        List<MonitorStore.Monitor> monitors =
                new MonitorStore(this).loadAll();
        if (monitors.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No monitors confirmed — when Muse starts "
                    + "watching something for you, it shows up here.");
            empty.setTextColor(UiKit.muted(this));
            empty.setTextSize(14);
            empty.setPadding(0, dp(4), 0, dp(4));
            content.addView(empty);
            return;
        }
        for (MonitorStore.Monitor mon : monitors) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundedBg(UiKit.surface(this), 12, this));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);
            TextView t = new TextView(this);
            t.setText(mon.title);
            t.setTextColor(UiKit.ink(this));
            t.setTextSize(16);
            t.setTypeface(null, Typeface.BOLD);
            row.addView(t);
            StringBuilder sb = new StringBuilder();
            if (mon.expectedOutcome != null) {
                sb.append("Expect: ").append(mon.expectedOutcome);
            }
            if (mon.nextCheckMillis > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("Next check: ").append(DateFormat.format(
                        "EEE MMM d, h:mm a", mon.nextCheckMillis));
            }
            if (mon.externalDeadlineMillis > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("External deadline: ").append(DateFormat.format(
                        "EEE MMM d", mon.externalDeadlineMillis));
            }
            if (mon.lastStatus != null) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("Last verified: ").append(mon.lastStatus);
                if (mon.lastVerifiedMillis > 0) {
                    sb.append(" · ").append(DateFormat.format(
                            "MMM d, h:mm a", mon.lastVerifiedMillis));
                }
            }
            TextView meta = new TextView(this);
            meta.setText(sb.toString());
            meta.setTextColor(UiKit.muted(this));
            meta.setTextSize(13);
            meta.setPadding(0, dp(4), 0, 0);
            row.addView(meta);
            content.addView(row);
        }
    }

    // ---------------- local search (v0.8 §2) ----------------

    /** Full search view over missions + potentials + activity
     * history, ranked by SearchIndex (title > body). No semantic
     * search is claimed — substring tokens only. */
    private void showSearchView() {
        content.removeAllViews();
        TextView title = new TextView(this);
        title.setText("Search");
        title.setTextColor(UiKit.ink(this));
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, dp(12), 0, dp(4));
        content.addView(title);
        final EditText search = new EditText(this);
        search.setHint("Search missions, notes, history…");
        search.setTextColor(UiKit.ink(this));
        search.setHintTextColor(UiKit.muted(this));
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        search.setBackground(UiKit.borderedBg(UiKit.border(this), 10, this));
        content.addView(search);
        final LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setPadding(0, dp(12), 0, 0);
        content.addView(results);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st,
                    int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st,
                    int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                renderSearchResults(results, s.toString());
            }
        });
        search.requestFocus();
        renderSearchResults(results, "");
    }

    private void renderSearchResults(LinearLayout results, String query) {
        results.removeAllViews();
        if (query.trim().isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("Type to search missions, Potential and history.");
            hint.setTextColor(UiKit.muted(this));
            hint.setTextSize(14);
            results.addView(hint);
            return;
        }
        List<SearchIndex.Doc> docs = new ArrayList<SearchIndex.Doc>();
        for (Mission m : store.loadAll()) {
            docs.add(new SearchIndex.Doc("mission",
                    String.valueOf(m.id), m.title,
                    (m.details == null ? "" : m.details + " ")
                            + (m.list == null ? "" : m.list)));
        }
        for (Potential p : potentialStore.loadAll()) {
            docs.add(new SearchIndex.Doc("potential", p.potentialId,
                    p.title, p.details == null ? "" : p.details));
        }
        for (String line : ActivityLog.recentLines(this, 50)) {
            docs.add(new SearchIndex.Doc("history", line, line, ""));
        }
        List<SearchIndex.Hit> hits = SearchIndex.search(docs, query);
        if (hits.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No matches for \"" + query.trim() + "\".");
            none.setTextColor(UiKit.muted(this));
            none.setTextSize(14);
            results.addView(none);
            return;
        }
        for (final SearchIndex.Hit hit : hits) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(UiKit.roundedBg(UiKit.surface(this), 10, this));
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);
            TextView kind = UiKit.kicker(this,
                    hit.kind.toUpperCase(Locale.US));
            row.addView(kind);
            TextView t = new TextView(this);
            t.setText(hit.title);
            t.setTextColor(UiKit.ink(this));
            t.setTextSize(15);
            t.setTypeface(null, Typeface.BOLD);
            row.addView(t);
            if (hit.kind.equals("mission")) {
                try {
                    final long mid = Long.parseLong(hit.refId);
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            Mission m = store.loadById(mid);
                            if (m != null) openMissionPreview(m);
                        }
                    });
                } catch (NumberFormatException ignored) {
                }
            } else if (hit.kind.equals("potential")) {
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showTab(TAB_POTENTIAL);
                    }
                });
            }
            results.addView(row);
        }
    }

    // ---------------- Radar (v0.8 §2) ----------------

    /** 7-day timeline/agenda: hard deadlines are marked distinctly
     * from reminder times, overloaded days are flagged, and tapping
     * a row opens the mission to inspect/reschedule. */
    private void buildRadarContent() {
        content.removeAllViews();
        TextView title = new TextView(this);
        title.setText("Radar — next 7 days");
        title.setTextColor(UiKit.ink(this));
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, dp(12), 0, dp(4));
        content.addView(title);
        TextView sub = new TextView(this);
        sub.setText("Deadlines in red, reminders in blue. "
                + "Tap a mission to inspect or reschedule it.");
        sub.setTextColor(UiKit.muted(this));
        sub.setTextSize(14);
        sub.setPadding(0, 0, 0, dp(12));
        content.addView(sub);

        long now = System.currentTimeMillis();
        long dayStart = startOfToday();
        List<Mission> all = filtered();
        boolean any = false;
        for (int d = 0; d < 7; d++) {
            long from = dayStart + d * 24L * 60L * 60L * 1000L;
            long to = from + 24L * 60L * 60L * 1000L;
            List<Mission> day = new ArrayList<Mission>();
            List<Mission> deadlines = new ArrayList<Mission>();
            for (Mission m : all) {
                if (m.done) continue;
                long rem = m.effectiveReminderMillis();
                if (rem >= from && rem < to) day.add(m);
                if (m.hardDeadlineMillis >= from
                        && m.hardDeadlineMillis < to) deadlines.add(m);
            }
            if (day.isEmpty() && deadlines.isEmpty()) continue;
            any = true;
            String label = d == 0 ? "TODAY · "
                    + DateFormat.format("EEEE, MMM d", from)
                    : d == 1 ? "TOMORROW · "
                    + DateFormat.format("EEEE, MMM d", from)
                    : DateFormat.format("EEEE, MMM d", from)
                            .toString().toUpperCase();
            content.addView(UiKit.sectionHeader(this, label));
            // Overload: 4+ timed items in one day.
            if (day.size() + deadlines.size() >= 4) {
                TextView overload = new TextView(this);
                overload.setText("Busy day — "
                        + (day.size() + deadlines.size())
                        + " timed items. Consider moving one.");
                overload.setTextColor(UiKit.AMBER);
                overload.setTextSize(13);
                overload.setTypeface(null, Typeface.BOLD);
                overload.setPadding(0, 0, 0, dp(6));
                content.addView(overload);
            }
            for (Mission m : deadlines) {
                content.addView(buildRadarRow(m, true));
            }
            for (Mission m : day) {
                if (deadlines.contains(m)) continue;
                content.addView(buildRadarRow(m, false));
            }
        }
        // Undated missions still belong somewhere.
        List<Mission> nd = new ArrayList<Mission>();
        for (Mission m : all) {
            if (!m.done && m.effectiveReminderMillis() <= 0) nd.add(m);
        }
        addSection(R.string.section_no_deadline, nd, false);
        if (!any && nd.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Nothing on the radar for the next 7 days.");
            empty.setTextColor(UiKit.muted(this));
            empty.setTextSize(15);
            empty.setPadding(0, dp(24), 0, 0);
            content.addView(empty);
        }
    }

    /** One Radar row: red "DEADLINE" chip for hard deadlines, blue
     * time for reminders. Tap opens the preview (reschedule from
     * there). */
    private View buildRadarRow(final Mission m, boolean isDeadline) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundedBg(UiKit.surface(this), 10, this));
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        TextView chip = new TextView(this);
        long when = isDeadline ? m.hardDeadlineMillis
                : m.effectiveReminderMillis();
        chip.setText(isDeadline ? "DEADLINE" : DateFormat.format(
                "h:mm a", when).toString());
        chip.setTextColor(isDeadline ? UiKit.RED : UiKit.ACCENT);
        chip.setTextSize(12);
        chip.setTypeface(null, Typeface.BOLD);
        chip.setPadding(0, 0, dp(10), 0);
        row.addView(chip);
        TextView t = new TextView(this);
        t.setText(m.title);
        t.setTextColor(UiKit.ink(this));
        t.setTextSize(15);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t.setLayoutParams(tp);
        row.addView(t);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openMissionPreview(m);
            }
        });
        return row;
    }

    private void buildCalendarContent() {
        content.removeAllViews();
        List<Mission> all = filtered();
        // Group timed missions by calendar day, earliest first.
        List<String> dayKeys = new ArrayList<String>();
        List<List<Mission>> dayGroups = new ArrayList<List<Mission>>();
        for (Mission m : all) {
            if (m.hasNoDeadline()) continue;
            String key = DateFormat.format("yyyy-MM-dd", m.dueMillis).toString();
            int idx = dayKeys.indexOf(key);
            if (idx < 0) {
                dayKeys.add(key);
                dayGroups.add(new ArrayList<Mission>());
                idx = dayKeys.size() - 1;
            }
            dayGroups.get(idx).add(m);
        }
        for (int i = 0; i < dayKeys.size(); i++) {
            List<Mission> group = dayGroups.get(i);
            long when = group.get(0).dueMillis;
            String label = isToday(when) ? "TODAY · "
                    + DateFormat.format("EEEE, MMM d", when)
                    : isTomorrow(when) ? "TOMORROW · "
                    + DateFormat.format("EEEE, MMM d", when)
                    : DateFormat.format("EEEE, MMM d", when).toString().toUpperCase();
            content.addView(UiKit.sectionHeader(this, label));
            for (Mission m : group) content.addView(buildRow(m, false));
        }
        List<Mission> nd = new ArrayList<Mission>();
        for (Mission m : all) if (m.hasNoDeadline()) nd.add(m);
        addSection(R.string.section_no_deadline, nd, false);
        if (all.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.no_missions);
            empty.setTextColor(UiKit.MUTED);
            empty.setTextSize(15);
            empty.setPadding(0, dp(24), 0, 0);
            content.addView(empty);
        }
    }

    // ---------------- Potential tab (v0.5 M4, §4.5) ----------------

    /** The inbox: pending potentials with title, due info, source,
     * and what Anton knows. Default sort is the triage sort (due
     * asc, then oldest first). Filter by list/source, search by
     * title. Potentials never fire, never pop, never count as
     * overdue/failed, and have no alarms. */
    private void buildPotentialContent() {
        content.removeAllViews();
        TextView title = new TextView(this);
        title.setText(R.string.potential_title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, dp(12), 0, dp(4));
        content.addView(title);
        TextView sub = new TextView(this);
        sub.setText(R.string.potential_sub);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(14);
        sub.setPadding(0, 0, 0, dp(12));
        content.addView(sub);

        // Search box (title search).
        final EditText search = new EditText(this);
        search.setHint(R.string.potential_search_hint);
        search.setTextColor(UiKit.INK);
        search.setText(potentialQuery);
        search.setPadding(dp(12), dp(10), dp(12), dp(10));
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                potentialQuery = s.toString();
                refreshPotentialListOnly();
            }
        });
        content.addView(search);

        // List filter chips: All + every distinct list value.
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chipsScroll.addView(chips);
        List<String> chipLabels = new ArrayList<String>();
        chipLabels.add("All");
        Set<String> seen = new LinkedHashSet<String>();
        seen.add("all");
        for (Potential p : potentialStore.loadAll()) {
            String disp = displayList(p.list);
            if (disp != null && !seen.contains(disp.toLowerCase())) {
                seen.add(disp.toLowerCase());
                chipLabels.add(disp);
            }
        }
        for (final String label : chipLabels) {
            Button chip = UiKit.chip(this, label,
                    label.equalsIgnoreCase(potentialFilter));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            lp.topMargin = dp(12);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    potentialFilter = label;
                    refreshContent();
                }
            });
            chips.addView(chip);
        }
        content.addView(chipsScroll);

        // Dismissed toggle + manual add.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(12), 0, dp(4));
        final Button dismissedBtn = UiKit.secondaryButton(this,
                potentialShowDismissed
                        ? getString(R.string.potential_hide_dismissed)
                        : getString(R.string.potential_show_dismissed));
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dbLp.rightMargin = dp(8);
        dismissedBtn.setLayoutParams(dbLp);
        dismissedBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                potentialShowDismissed = !potentialShowDismissed;
                refreshContent();
            }
        });
        actions.addView(dismissedBtn);
        Button addBtn = UiKit.secondaryButton(this,
                getString(R.string.potential_add));
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        addBtn.setLayoutParams(abLp);
        addBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAddPotential(); }
        });
        actions.addView(addBtn);
        content.addView(actions);

        refreshPotentialListOnly();
    }

    /** Rebuilds just the potential rows (search typing calls this,
     * so the search box keeps focus). */
    private void refreshPotentialListOnly() {
        // Rows live after the first 5 children (title, sub, search,
        // chips, actions). Remove everything past them, then re-add.
        while (content.getChildCount() > 5) {
            content.removeViewAt(5);
        }
        List<Potential> all = potentialShowDismissed
                ? potentialStore.loadAll()
                : potentialStore.loadPending();
        List<Potential> shown = new ArrayList<Potential>();
        String q = potentialQuery.trim().toLowerCase(Locale.US);
        for (Potential p : all) {
            if (potentialShowDismissed && !p.isDismissed()) continue;
            if (!potentialShowDismissed && !p.isPending()
                    && !p.isParked()) continue;
            if (!"All".equalsIgnoreCase(potentialFilter)) {
                String disp = displayList(p.list);
                if (disp == null || !disp.equalsIgnoreCase(potentialFilter)) continue;
            }
            if (!q.isEmpty() && (p.title == null
                    || !p.title.toLowerCase(Locale.US).contains(q))) continue;
            shown.add(p);
        }
        if (shown.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(potentialShowDismissed
                    ? getString(R.string.potential_empty_dismissed)
                    : getString(R.string.potential_empty));
            empty.setTextColor(UiKit.MUTED);
            empty.setTextSize(15);
            empty.setPadding(0, dp(24), 0, 0);
            content.addView(empty);
            return;
        }
        for (Potential p : shown) content.addView(buildPotentialRow(p));
    }

    private View buildPotentialRow(final Potential p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        row.setBackground(UiKit.roundedBg(UiKit.SURFACE, 12, this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(p.title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        row.addView(title);

        TextView meta = new TextView(this);
        StringBuilder sb = new StringBuilder();
        if (p.dueMillis > 0) {
            sb.append(DateFormat.format("EEE MMM d, yyyy", p.dueMillis));
        } else {
            sb.append(getString(R.string.potential_no_due));
        }
        String disp = displayList(p.list);
        if (disp != null) sb.append(" · ").append(disp);
        sb.append(" · ").append(p.source);
        meta.setText(sb.toString());
        meta.setTextColor(UiKit.MUTED);
        meta.setTextSize(13);
        meta.setPadding(0, dp(2), 0, 0);
        row.addView(meta);

        if (p.details != null && !p.details.trim().isEmpty()) {
            TextView details = new TextView(this);
            details.setText(p.details);
            details.setTextColor(UiKit.MUTED);
            details.setTextSize(13);
            details.setPadding(0, dp(6), 0, 0);
            row.addView(details);
        }

        if (p.isPending()) {
            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setPadding(0, dp(10), 0, 0);
            Button done = UiKit.secondaryButton(this,
                    getString(R.string.potential_already_done));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            dlp.rightMargin = dp(8);
            done.setLayoutParams(dlp);
            done.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dismissPotential(p, Potential.REASON_ALREADY_DONE);
                }
            });
            btnRow.addView(done);
            Button notDoing = UiKit.secondaryButton(this,
                    getString(R.string.potential_not_doing));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            notDoing.setLayoutParams(nlp);
            notDoing.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dismissPotential(p, Potential.REASON_NOT_DOING);
                }
            });
            btnRow.addView(notDoing);
            row.addView(btnRow);

            // v0.8 §2: parking — "Remind me later" (+7 days) and
            // "Park until Monday" (next Monday 9 AM). Parked items
            // resurface to pending on open, never as popups.
            LinearLayout parkRow = new LinearLayout(this);
            parkRow.setOrientation(LinearLayout.HORIZONTAL);
            parkRow.setPadding(0, dp(8), 0, 0);
            Button later = UiKit.secondaryButton(this, "Remind me later");
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            llp.rightMargin = dp(8);
            later.setLayoutParams(llp);
            later.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    parkPotential(p, System.currentTimeMillis()
                            + 7L * 24L * 60L * 60L * 1000L);
                }
            });
            parkRow.addView(later);
            Button monday = UiKit.secondaryButton(this, "Park until Monday");
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            monday.setLayoutParams(mlp);
            monday.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    parkPotential(p, nextMondayAt9());
                }
            });
            parkRow.addView(monday);
            row.addView(parkRow);
        } else if (p.isParked()) {
            TextView parked = new TextView(this);
            parked.setText("Parked until "
                    + DateFormat.format("EEE MMM d, h:mm a",
                            p.parkedUntilMillis)
                    + " — it will come back for triage then.");
            parked.setTextColor(UiKit.MUTED);
            parked.setTextSize(13);
            parked.setPadding(0, dp(6), 0, 0);
            row.addView(parked);
            Button unpark = UiKit.secondaryButton(this, "Bring back now");
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            ulp.topMargin = dp(10);
            unpark.setLayoutParams(ulp);
            unpark.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    unparkPotential(p);
                }
            });
            row.addView(unpark);
        } else if (p.isDismissed()) {
            Button restore = UiKit.secondaryButton(this,
                    getString(R.string.potential_restore));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(10);
            restore.setLayoutParams(rlp);
            restore.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    restorePotential(p);
                }
            });
            row.addView(restore);
        }

        // Tap = convert: opens the composer pre-filled (title, list,
        // due, details). The new mission carries origin anton +
        // sourceRef potential:<id>.
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (p.isPending()) convertPotential(p);
            }
        });

        // Swipe: right = Already done, left = Not doing this (Q12).
        // The emoji + label are visible during a partial swipe.
        final SwipeRowLayout wrap = new SwipeRowLayout(this);
        FrameLayout reveal = new FrameLayout(this);
        reveal.setBackgroundColor(UiKit.BG);
        LinearLayout revealInner = new LinearLayout(this);
        revealInner.setOrientation(LinearLayout.HORIZONTAL);
        revealInner.setGravity(Gravity.CENTER_VERTICAL);
        revealInner.setPadding(dp(20), 0, dp(20), 0);
        TextView leftLabel = new TextView(this);
        leftLabel.setText(R.string.potential_already_done);
        leftLabel.setTextColor(Color.WHITE);
        leftLabel.setTextSize(14);
        leftLabel.setTypeface(null, Typeface.BOLD);
        revealInner.addView(leftLabel);
        View spacer = new View(this);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        spacer.setLayoutParams(spLp);
        revealInner.addView(spacer);
        TextView rightLabel = new TextView(this);
        rightLabel.setText(R.string.potential_not_doing);
        rightLabel.setTextColor(Color.WHITE);
        rightLabel.setTextSize(14);
        rightLabel.setTypeface(null, Typeface.BOLD);
        revealInner.addView(rightLabel);
        reveal.addView(revealInner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.setRevealLayer(reveal);
        wrap.addView(reveal, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.addView(row, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        wrap.setOnSwipeListener(new SwipeRowLayout.OnSwipeListener() {
            @Override public void onSwipeRight() {
                if (p.isPending()) {
                    dismissPotential(p, Potential.reasonForSwipeRight());
                }
            }
            @Override public void onSwipeLeft() {
                if (p.isPending()) {
                    dismissPotential(p, Potential.reasonForSwipeLeft());
                }
            }
        });
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(8);
        wrap.setLayoutParams(wlp);
        return wrap;
    }

    /** Dismiss a potential with an explicit reason. The event goes
     * to the outbox (Anton closes/suppresses the linked tracked
     * item when it syncs). Deletion never deletes the underlying
     * fact — it only stops surfacing it; the row stays restorable. */
    private void dismissPotential(Potential p, String reason) {
        String eventType = p.applyDelete(reason);
        potentialStore.save(p);
        Outbox.recordPotential(this, p.potentialId, eventType,
                OutboxPolicy.obj(OutboxPolicy.pair("reason", reason)));
        ActivityLog.log(this, "Potential dismissed (" + reason + "): '"
                + p.title + "' — saved locally");
        refreshContent();
        Toast.makeText(this,
                Potential.REASON_ALREADY_DONE.equals(reason)
                        ? getString(R.string.potential_done_toast)
                        : getString(R.string.potential_not_doing_toast),
                Toast.LENGTH_SHORT).show();
    }

    private void restorePotential(Potential p) {
        String eventType = p.applyRestore();
        potentialStore.save(p);
        Outbox.recordPotential(this, p.potentialId, eventType, null);
        ActivityLog.log(this, "Potential restored: '" + p.title + "'");
        refreshContent();
    }

    /** Park a potential until `untilMillis` (v0.8 §2). It leaves
     * the triage list and resurfaces to pending on open when the
     * time passes — never as a popup. */
    private void parkPotential(Potential p, long untilMillis) {
        String eventType = p.applyPark(untilMillis);
        potentialStore.save(p);
        Outbox.recordPotential(this, p.potentialId, eventType,
                OutboxPolicy.obj(
                        OutboxPolicy.pairLong("parked_until", untilMillis)));
        ActivityLog.log(this, "Potential parked until "
                + DateFormat.format("EEE MMM d, h:mm a", untilMillis)
                + ": '" + p.title + "'");
        refreshContent();
        Toast.makeText(this, "Parked — it'll come back for triage",
                Toast.LENGTH_SHORT).show();
    }

    /** Bring a parked potential back to pending immediately. */
    private void unparkPotential(Potential p) {
        String eventType = p.applyResurface();
        potentialStore.save(p);
        Outbox.recordPotential(this, p.potentialId, eventType, null);
        ActivityLog.log(this, "Potential unparked: '" + p.title + "'");
        refreshContent();
    }

    /** Next Monday 9 AM local (the "Park until Monday" target). */
    private long nextMondayAt9() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 9);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        int dow = c.get(Calendar.DAY_OF_WEEK);
        int add = (Calendar.MONDAY - dow + 7) % 7;
        if (add == 0 && c.getTimeInMillis() <= System.currentTimeMillis()) {
            add = 7;
        }
        c.add(Calendar.DAY_OF_YEAR, add);
        return c.getTimeInMillis();
    }

    /** Tap a potential: convert it. The composer opens pre-filled;
     * creating the mission marks the potential converted and records
     * potential_converted with the new missionId in the payload. */
    private void convertPotential(Potential p) {
        convertingPotential = p;
        showComposer(p.title, p.list, p.details,
                p.dueMillis > 0 ? p.dueMillis : null);
    }

    /** A mission was just created from the converting potential:
     * mark the potential converted and record potential_converted
     * with the new missionId in the payload. Completing that
     * mission later closes the linked tracked item Anton-side via
     * this event chain (§4.5). No-op when no convert is in flight
     * (plain composer / voice paths). */
    private void completePotentialConversion(Mission m) {
        Potential p = convertingPotential;
        convertingPotential = null;
        if (p == null) return;
        String eventType = p.applyConvert();
        potentialStore.save(p);
        Outbox.recordPotential(this, p.potentialId, eventType,
                OutboxPolicy.obj(OutboxPolicy.pairLong("mission_id", m.id)));
        ActivityLog.log(this, "Potential converted to mission '"
                + m.title + "' — saved locally");
        Toast.makeText(this, R.string.potential_converted_toast,
                Toast.LENGTH_SHORT).show();
    }

    /** Manual potential (source "user", Q14). */
    private void showAddPotential() {
        final EditText input = new EditText(this);
        input.setHint(R.string.potential_add_hint);
        input.setTextColor(UiKit.INK);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new AlertDialog.Builder(this)
                .setTitle(R.string.potential_add)
                .setView(input)
                .setPositiveButton(R.string.add_mission,
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                String title = input.getText().toString().trim();
                                if (title.isEmpty()) return;
                                Potential p = new Potential();
                                String ref = Potential.sourceRefFor(
                                        "user", title);
                                p.potentialId = Potential.potentialIdFor(ref);
                                p.title = title;
                                p.details = "";
                                p.list = "Personal";
                                p.dueMillis = 0;
                                p.source = Potential.SOURCE_USER;
                                p.sourceRef = ref;
                                p.createdAt = System.currentTimeMillis();
                                potentialStore.addManual(p);
                                Outbox.recordPotential(MainActivity.this,
                                        p.potentialId, "potential_created",
                                        OutboxPolicy.obj(
                                                OutboxPolicy.pair("source", "user")));
                                refreshContent();
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void buildProfileContent() {
        content.removeAllViews();
        TextView title = new TextView(this);
        title.setText(R.string.profile_title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, dp(12), 0, dp(8));
        content.addView(title);

        addProfileRow("Display over other apps",
                Settings.canDrawOverlays(this) ? "Granted" : "Not granted");
        addProfileRow("Notifications",
                notificationsGranted() ? "Granted" : "Not granted");
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean battery = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        addProfileRow("Battery · Unrestricted",
                battery ? "Unrestricted" : "Optimised by Android");
        addProfileRow("Sheet", currentSpreadsheetId());
        addProfileRow("Mission Failed rule",
                "FAILED only when a hard deadline passes uncompleted — "
                + "snoozing never fails a mission (v0.8).");
        addProfileRow("Location (geofence)",
                GeofenceHelper.hasFineLocation(this)
                        ? (GeofenceHelper.hasBackgroundLocation(this)
                                ? "Fine + background granted"
                                : "Fine granted — background missing "
                                        + "(arrival needs it)")
                        : "Not granted — arrival routine uses manual mode");
        addProfileRow("Home location",
                Prefs.hasHomeLocation(this)
                        ? String.format(Locale.US, "%.5f, %.5f",
                                Prefs.homeLat(this), Prefs.homeLng(this))
                        : "Not set — arrival routine can't geofence yet");
        addProfileRow("Mode (for rescheduling)",
                Prefs.mode(this));

        Button setupBtn = UiKit.secondaryButton(this, getString(R.string.open_setup));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        setupBtn.setLayoutParams(blp);
        setupBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SetupActivity.class));
            }
        });
        content.addView(setupBtn);

        Button diagBtn = UiKit.secondaryButton(this, "Open diagnostics");
        diagBtn.setLayoutParams(blp);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this,
                        DiagnosticsActivity.class));
            }
        });
        content.addView(diagBtn);

        Button sheetBtn = UiKit.secondaryButton(this, getString(R.string.sheet_settings));
        sheetBtn.setLayoutParams(blp);
        sheetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSheetSettings(); }
        });
        content.addView(sheetBtn);

        // v0.8 settings (§3, §5, §9): routines, scheduling, DND.
        buildV08Settings();

        // v0.9: experiments panel + automation rules + undo.
        buildExperimentsPanel();

        content.addView(UiKit.sectionHeader(this, getString(R.string.activity_log_title)));
        LinearLayout logPanel = new LinearLayout(this);
        logPanel.setOrientation(LinearLayout.VERTICAL);
        logPanel.setBackgroundColor(Color.parseColor("#14171D"));
        logPanel.setPadding(dp(12), dp(12), dp(12), dp(12));
        List<String> entries = ActivityLog.load(this);
        if (entries.isEmpty()) {
            TextView e = new TextView(this);
            e.setText(R.string.activity_log_empty);
            e.setTextColor(Color.parseColor("#8A93A6"));
            e.setTextSize(13);
            e.setTypeface(Typeface.MONOSPACE);
            logPanel.addView(e);
        } else {
            for (String entry : entries) {
                TextView e = new TextView(this);
                e.setText(entry);
                e.setTextColor(Color.parseColor("#D7DEE8"));
                e.setTextSize(12);
                e.setTypeface(Typeface.MONOSPACE);
                e.setPadding(0, 0, 0, dp(4));
                logPanel.addView(e);
            }
        }
        content.addView(logPanel);

        TextView version = new TextView(this);
        version.setText(R.string.version_label);
        version.setTextColor(UiKit.MUTED);
        version.setTextSize(13);
        version.setPadding(0, dp(16), 0, 0);
        content.addView(version);
    }

    // ---------------- v0.8 settings (§3, §5, §9) ----------------

    /** Routines, scheduling policy and DND controls. Every control
     * re-renders on tap; text fields save on their Save button. */
    private void buildV08Settings() {
        content.addView(UiKit.sectionHeader(this, "ROUTINES & SCHEDULING"));

        // Mode switch: Home / Work / Auto.
        content.addView(settingsLabel("I'm currently…"));
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        for (final String mode : new String[]{Prefs.MODE_HOME,
                Prefs.MODE_WORK, Prefs.MODE_AUTO}) {
            Button b = UiKit.chip(this,
                    Prefs.MODE_HOME.equals(mode) ? "Home"
                            : Prefs.MODE_WORK.equals(mode) ? "Work" : "Auto",
                    mode.equals(Prefs.mode(this)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Prefs.setMode(MainActivity.this, mode);
                    refreshContent();
                }
            });
            modeRow.addView(b);
        }
        content.addView(modeRow);

        // Home location capture (last known location; needs the
        // fine-location grant — otherwise Setup is the route).
        Button homeBtn = UiKit.secondaryButton(this,
                Prefs.hasHomeLocation(this)
                        ? "Update home from current location"
                        : "Set home from current location");
        LinearLayout.LayoutParams hblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        hblp.topMargin = dp(12);
        homeBtn.setLayoutParams(hblp);
        homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                captureHomeLocation();
            }
        });
        content.addView(homeBtn);
        Button imHomeBtn = UiKit.secondaryButton(this,
                "I'm home — run the walkthrough now");
        imHomeBtn.setLayoutParams(hblp);
        imHomeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                runArrivalRoutineNow();
            }
        });
        content.addView(imHomeBtn);

        // Arrival routine toggle + delay stepper (10–15 min).
        addToggleRow("Arrival walkthrough",
                "Pops 10–15 min after you get home",
                Prefs.arrivalEnabled(this),
                new Runnable() {
                    @Override public void run() {
                        boolean on = !Prefs.arrivalEnabled(MainActivity.this);
                        Prefs.setArrivalEnabled(MainActivity.this, on);
                        if (on) GeofenceHelper.registerHomeGeofence(
                                MainActivity.this);
                        else GeofenceHelper.removeHomeGeofence(
                                MainActivity.this);
                        refreshContent();
                    }
                });
        addStepperRow("Arrival delay (min)",
                Prefs.arrivalDelayMin(this),
                (int) (RoutineEngine.MIN_ARRIVAL_DELAY_MILLIS / 60000L),
                (int) (RoutineEngine.MAX_ARRIVAL_DELAY_MILLIS / 60000L),
                new StepperCallback() {
                    @Override public void onChanged(int value) {
                        Prefs.setArrivalDelayMin(MainActivity.this, value);
                    }
                });

        // Nightly routine toggle.
        addToggleRow("Nightly pass (9 PM)",
                "One popup with the home checklist",
                Prefs.nightEnabled(this),
                new Runnable() {
                    @Override public void run() {
                        boolean on = !Prefs.nightEnabled(MainActivity.this);
                        Prefs.setNightEnabled(MainActivity.this, on);
                        if (on) {
                            AlarmScheduler.scheduleNightRoutine(
                                    MainActivity.this,
                                    AlarmScheduler.nextNightRunMillis(
                                            System.currentTimeMillis()));
                        } else {
                            AlarmScheduler.cancelNightRoutine(
                                    MainActivity.this);
                        }
                        refreshContent();
                    }
                });

        // Nightly checklist template (one item per line).
        content.addView(settingsLabel("Nightly checklist (one per line)"));
        final EditText checklistEdit = new EditText(this);
        checklistEdit.setText(joinLines(Prefs.nightChecklist(this)));
        checklistEdit.setTextColor(UiKit.INK);
        checklistEdit.setTextSize(14);
        checklistEdit.setBackground(
                UiKit.borderedBg(UiKit.BORDER, 10, this));
        checklistEdit.setPadding(dp(12), dp(10), dp(12), dp(10));
        checklistEdit.setMinLines(4);
        content.addView(checklistEdit);
        Button saveChecklist = UiKit.secondaryButton(this,
                "Save checklist");
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        sclp.topMargin = dp(8);
        saveChecklist.setLayoutParams(sclp);
        saveChecklist.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String[] items = splitLines(
                        checklistEdit.getText().toString());
                if (items.length == 0) {
                    Toast.makeText(MainActivity.this,
                            "Checklist needs at least one item",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Prefs.setNightChecklist(MainActivity.this,
                        RoutineEngine.serializeTemplate(items));
                Toast.makeText(MainActivity.this, "Checklist saved",
                        Toast.LENGTH_SHORT).show();
            }
        });
        content.addView(saveChecklist);

        // Preferred slots (comma list HH:MM).
        content.addView(settingsLabel(
                "Preferred times (comma list, HH:MM)"));
        final EditText slotsEdit = new EditText(this);
        slotsEdit.setText(Prefs.preferredSlotsRaw(this));
        slotsEdit.setTextColor(UiKit.INK);
        slotsEdit.setTextSize(14);
        slotsEdit.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        slotsEdit.setPadding(dp(12), dp(10), dp(12), dp(10));
        content.addView(slotsEdit);
        Button saveSlots = UiKit.secondaryButton(this, "Save times");
        saveSlots.setLayoutParams(sclp);
        saveSlots.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String raw = slotsEdit.getText().toString().trim();
                java.util.List<String> parsed =
                        SnoozeSlots.parsePreferredSlots(raw);
                if (parsed.isEmpty()) {
                    Toast.makeText(MainActivity.this,
                            "Use HH:MM times, e.g. 08:00, 12:00",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Prefs.setPreferredSlots(MainActivity.this,
                        SnoozeSlots.serializePreferredSlots(parsed));
                Toast.makeText(MainActivity.this, "Times saved",
                        Toast.LENGTH_SHORT).show();
                refreshContent();
            }
        });
        content.addView(saveSlots);

        // Blocker threshold stepper.
        addStepperRow("Blocked prompt after N snoozes",
                Prefs.blockerThreshold(this), 1, 10,
                new StepperCallback() {
                    @Override public void onChanged(int value) {
                        Prefs.setBlockerThreshold(MainActivity.this, value);
                    }
                });

        // DND respect toggle.
        addToggleRow("Respect Do Not Disturb",
                "Flexible popups become notifications under DND; "
                        + "hard deadlines still pop up",
                Prefs.respectDnd(this),
                new Runnable() {
                    @Override public void run() {
                        Prefs.setRespectDnd(MainActivity.this,
                                !Prefs.respectDnd(MainActivity.this));
                        refreshContent();
                    }
                });

        // Routine history (trigger log).
        content.addView(UiKit.sectionHeader(this, "ROUTINE HISTORY"));
        List<RoutineStore.Routine> history =
                new RoutineStore(this).recentHistory(5);
        if (history.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No routine runs yet.");
            none.setTextColor(UiKit.MUTED);
            none.setTextSize(14);
            content.addView(none);
        } else {
            for (RoutineStore.Routine r : history) {
                TextView line = new TextView(this);
                line.setText(DateFormat.format("EEE MMM d, h:mm a",
                        r.createdAt) + " · " + r.title + " · " + r.state
                        + (r.suppressedReason != null
                                ? " (" + r.suppressedReason + ")" : ""));
                line.setTextColor(UiKit.MUTED);
                line.setTextSize(13);
                line.setPadding(0, 0, 0, dp(4));
                content.addView(line);
            }
        }

        // Statistics.
        content.addView(UiKit.sectionHeader(this, "THIS WEEK"));
        int done = 0, snoozed = 0, blocked = 0, failed = 0;
        long weekAgo = System.currentTimeMillis()
                - 7L * 24L * 60L * 60L * 1000L;
        for (Mission m : store.loadAll()) {
            if (m.done && m.lastDoneMillis >= weekAgo) done++;
            if (m.delayCount > 0) snoozed += m.delayCount;
            if (m.blockedReason != null) blocked++;
            if (m.failed) failed++;
        }
        addProfileRow("Completed (7 days)", String.valueOf(done));
        addProfileRow("Snoozes (all time)", String.valueOf(snoozed));
        addProfileRow("Blocked right now", String.valueOf(blocked));
        addProfileRow("Failed (deadline missed)", String.valueOf(failed));

        // Experiments — honest labels, never claimed live.
        content.addView(UiKit.sectionHeader(this, "EXPERIMENTS"));
        addProfileRow("Voice transcription",
                "Blocked — no verified backend route. Voice notes "
                        + "send as audio; Anton listens.");
        addProfileRow("Galaxy Watch companion",
                "Not built — mirrored notifications with Done / "
                        + "Snooze actions are the Watch story.");
        addProfileRow("Tesla arrival signal",
                "Not wired — geofence + manual \"I'm home\" only.");
        addProfileRow("Weekly review (Sat 10 AM)",
                "Not scheduled from here — ask in chat to set it up.");
    }

    // ---------------- v0.9 experiments panel ----------------

    /** Reversible UI/behaviour variations, the automation rules
     * in force, and the recent automatic changes with undo
     * (brief "Experiments and daily-use iteration"). Every switch
     * defaults to how the app already behaves; core reliability
     * (alarms, queue, sync, deadline sweep) is never gated here. */
    private void buildExperimentsPanel() {
        content.addView(UiKit.sectionHeader(this, "EXPERIMENTS"));
        TextView note = new TextView(this);
        note.setText("Reversible variations — every switch defaults to "
                + "how the app already behaves. Reminders, alarms "
                + "and sync never depend on these.");
        note.setTextColor(UiKit.MUTED);
        note.setTextSize(13);
        note.setPadding(0, 0, 0, dp(4));
        content.addView(note);

        for (final Experiments.Experiment e : Experiments.ALL) {
            final boolean on = Prefs.expEnabled(this, e.id, e.defaultOn);
            addToggleRow(e.title, e.blurb, on, new Runnable() {
                @Override public void run() {
                    Prefs.setExpEnabled(MainActivity.this, e.id, !on);
                    refreshContent();
                }
            });
        }

        content.addView(UiKit.sectionHeader(this, "AUTOMATION RULES"));
        addProfileRow("Blocked prompt",
                Prefs.blockerThreshold(this)
                        + " snoozes → blocker question "
                        + "(change it in Routines & Scheduling above)");
        addProfileRow("Snoozing never fails",
                "FAILED is deadline-miss only — postponing a mission "
                        + "never fails it.");
        addProfileRow("Automatic moves",
                "Never past a hard deadline (1 h buffer); max 3 "
                        + "auto-moves, then a human call.");
        addProfileRow("Waiting for arrival",
                "\"When I get home\" reviews after 24 h so nothing "
                        + "is ever lost.");

        content.addView(UiKit.sectionHeader(this,
                "RECENT AUTOMATIC CHANGES"));
        final List<AutoChangeLog.Change> changes =
                AutoChangeLog.decode(Prefs.autoChangeLogRaw(this));
        if (changes.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No automatic changes yet.");
            none.setTextColor(UiKit.MUTED);
            none.setTextSize(14);
            content.addView(none);
        } else {
            for (int i = 0; i < changes.size(); i++) {
                final int index = i;
                final AutoChangeLog.Change c = changes.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                LinearLayout texts = new LinearLayout(this);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams tp =
                        new LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                texts.setLayoutParams(tp);
                TextView l = new TextView(this);
                l.setText(c.title);
                l.setTextColor(UiKit.INK);
                l.setTextSize(15);
                l.setTypeface(null, Typeface.BOLD);
                texts.addView(l);
                TextView h = new TextView(this);
                String when = c.toMillis > 0
                        ? "moved to " + DateFormat.format(
                                "EEE h:mm a", c.toMillis)
                        : "waiting for arrival";
                h.setText((c.undone ? "Undone · " : "")
                        + when + " — "
                        + SchedulingPolicy.reasonLabel(c.reason));
                h.setTextColor(UiKit.MUTED);
                h.setTextSize(12);
                texts.addView(h);
                row.addView(texts);
                if (!c.undone) {
                    Button undo = UiKit.secondaryButton(this, "Undo");
                    undo.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            undoAutoChange(index);
                        }
                    });
                    row.addView(undo);
                }
                content.addView(row);
                View div = new View(this);
                div.setBackgroundColor(Color.parseColor("#E0E3E8"));
                content.addView(div, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
            }
        }
    }

    /** Undo one automatic change: restore the previous reminder
     * time (and flexible mode when the change was a wait), then
     * re-schedule the alarm and mark the entry undone. */
    private void undoAutoChange(int index) {
        List<AutoChangeLog.Change> changes =
                AutoChangeLog.decode(Prefs.autoChangeLogRaw(this));
        if (index < 0 || index >= changes.size()) return;
        AutoChangeLog.Change c = changes.get(index);
        if (c.undone) return;
        Mission m = store.loadById(c.missionId);
        if (m == null || m.done) {
            Toast.makeText(this, "That mission is gone or done",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        m.nextReminderMillis = c.fromMillis;
        if (c.toMillis == 0) {
            // The change was a wait, not a time: restore the
            // flexible schedule and clear the home context.
            m.scheduleMode = SchedulingPolicy.MODE_FLEXIBLE;
            m.contexts = "";
        }
        store.save(m, "reminder_rescheduled", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pair("reason", "undo-auto-change"),
                        OutboxPolicy.pairLong("previous", c.fromMillis)));
        AlarmScheduler.schedule(this, m);
        Prefs.setAutoChangeLogRaw(this,
                AutoChangeLog.encode(
                        AutoChangeLog.markUndone(changes, index)));
        ActivityLog.log(this, "Undid auto-change: '" + m.title
                + "' back to " + DateFormat.format(
                        "EEE h:mm a", c.fromMillis));
        Toast.makeText(this, "Undid: '" + m.title + "'",
                Toast.LENGTH_SHORT).show();
        refreshContent();
    }

    private interface StepperCallback {
        void onChanged(int value);
    }

    private TextView settingsLabel(String text) {
        TextView l = new TextView(this);
        l.setText(text);
        l.setTextColor(UiKit.MUTED);
        l.setTextSize(12);
        l.setTypeface(null, Typeface.BOLD);
        l.setPadding(0, dp(14), 0, dp(6));
        return l;
    }

    private String joinLines(String[] items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.length; i++) {
            if (i > 0) sb.append("\n");
            sb.append(items[i]);
        }
        return sb.toString();
    }

    private String[] splitLines(String raw) {
        List<String> out = new ArrayList<String>();
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out.toArray(new String[0]);
    }

    /** A toggle row: label + hint + an On/Off button. */
    private void addToggleRow(String label, String hint, boolean on,
                              final Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(tp);
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(UiKit.INK);
        l.setTextSize(15);
        l.setTypeface(null, Typeface.BOLD);
        texts.addView(l);
        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextColor(UiKit.MUTED);
        h.setTextSize(12);
        texts.addView(h);
        row.addView(texts);
        Button b = UiKit.secondaryButton(this, on ? "On" : "Off");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onToggle.run(); }
        });
        row.addView(b);
        content.addView(row);
        View div = new View(this);
        div.setBackgroundColor(Color.parseColor("#E0E3E8"));
        content.addView(div, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
    }

    /** A stepper row: label + value with − / + buttons. */
    private void addStepperRow(String label, final int value, final int min,
                               final int max, final StepperCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(UiKit.INK);
        l.setTextSize(15);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        l.setLayoutParams(llp);
        row.addView(l);
        Button minus = UiKit.secondaryButton(this, "−");
        minus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (value > min) {
                    cb.onChanged(value - 1);
                    refreshContent();
                }
            }
        });
        row.addView(minus);
        TextView val = new TextView(this);
        val.setText(String.valueOf(value));
        val.setTextColor(UiKit.INK);
        val.setTextSize(16);
        val.setTypeface(null, Typeface.BOLD);
        val.setPadding(dp(12), 0, dp(12), 0);
        row.addView(val);
        Button plus = UiKit.secondaryButton(this, "+");
        plus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (value < max) {
                    cb.onChanged(value + 1);
                    refreshContent();
                }
            }
        });
        row.addView(plus);
        content.addView(row);
        View div = new View(this);
        div.setBackgroundColor(Color.parseColor("#E0E3E8"));
        content.addView(div, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
    }

    /** Capture home from the last known location (Play services).
     * Needs fine location; without it, Setup is the route. */
    private void captureHomeLocation() {
        if (!GeofenceHelper.hasFineLocation(this)) {
            Toast.makeText(this,
                    "Grant location first (Setup → permissions)",
                    Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SetupActivity.class));
            return;
        }
        try {
            com.google.android.gms.location.FusedLocationProviderClient
                    client = com.google.android.gms.location
                            .LocationServices
                            .getFusedLocationProviderClient(this);
            client.getLastLocation().addOnSuccessListener(
                    new com.google.android.gms.tasks.OnSuccessListener<
                            android.location.Location>() {
                        @Override public void onSuccess(
                                android.location.Location loc) {
                            if (loc == null) {
                                Toast.makeText(MainActivity.this,
                                        "No location fix yet — try again "
                                                + "outside, or type it in",
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            Prefs.setHomeLocation(MainActivity.this,
                                    loc.getLatitude(), loc.getLongitude());
                            GeofenceHelper.registerHomeGeofence(
                                    MainActivity.this);
                            Toast.makeText(MainActivity.this,
                                    "Home set — geofence registered",
                                    Toast.LENGTH_SHORT).show();
                            refreshContent();
                        }
                    });
        } catch (Exception e) {
            Toast.makeText(this, "Location failed: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    /** Manual "I'm home": runs the arrival walkthrough now (the
     * fallback when location is off or the geofence missed). */
    private void runArrivalRoutineNow() {
        RoutineStore rs = new RoutineStore(this);
        String id = rs.create(RoutineStore.KIND_ARRIVAL,
                "Arrival walkthrough", "manual: I'm home",
                Prefs.nightChecklist(this));
        if (id == null) return;
        rs.markFired(id);
        Intent popup = new Intent(this, OverlayActivity.class);
        popup.putExtra(OverlayActivity.EXTRA_ROUTINE_ID, id);
        startActivity(popup);
    }

    private void addProfileRow(String label, String value) {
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

    private void addSection(int titleRes, List<Mission> missions,
                            boolean showDate) {
        if (missions.isEmpty()) return;
        content.addView(UiKit.sectionHeader(this, getString(titleRes)));
        for (Mission m : missions) content.addView(buildRow(m, showDate));
    }

    // ---------------- mission rows ----------------

    /** showDate: TOMORROW/LATER rows carry the date ("Sat Nov 29,
     * 9:07 PM"); TODAY rows show the time only — the section header
     * already says TODAY (audit gap 3). */
    private View buildRow(final Mission m, final boolean showDate) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        row.setLayoutParams(lp);
        if (m.failed && !m.done) {
            row.setBackground(UiKit.roundedBg(UiKit.PINK_CARD, 12, this));
        } else {
            row.setBackground(UiKit.roundedBg(UiKit.SURFACE, 12, this));
        }

        final TextView circle = new TextView(this);
        circle.setText(m.done ? "✓" : "");
        circle.setGravity(Gravity.CENTER);
        circle.setTextColor(Color.WHITE);
        circle.setTextSize(14);
        circle.setTypeface(null, Typeface.BOLD);
        circle.setBackground(m.done
                ? UiKit.circleBg(UiKit.GREEN)
                : UiKit.circleOutline(UiKit.BORDER, this));
        // v0.5 M3 (audit gap 2.7): the mockup's circle is 23 px.
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(23), dp(23));
        clp.rightMargin = dp(12);
        circle.setLayoutParams(clp);
        circle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDone(m); }
        });
        row.addView(circle);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        text.setLayoutParams(tlp);

        // Title line: blue location pin first when the mission
        // carries a location (v0.5 M3, audit gap 11). No mission has
        // a location yet — the pin appears when location missions land.
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        if (m.location != null && !m.location.isEmpty()) {
            ImageView pin = new ImageView(this);
            pin.setImageResource(R.drawable.pin);
            LinearLayout.LayoutParams pinLp = new LinearLayout.LayoutParams(
                    dp(16), dp(16));
            pinLp.rightMargin = dp(4);
            pin.setLayoutParams(pinLp);
            titleRow.addView(pin);
        }
        TextView title = new TextView(this);
        title.setText(m.title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(16);
        if (m.done) {
            title.setPaintFlags(title.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
            title.setTextColor(UiKit.MUTED);
        }
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(titleLp);
        titleRow.addView(title);
        text.addView(titleRow);

        TextView meta = new TextView(this);
        meta.setText(metaLine(m, showDate));
        meta.setTextSize(13);
        if (!m.done && m.failed) {
            meta.setTextColor(UiKit.RED);
        } else if (!m.done && !m.hasNoDeadline()
                && m.dueMillis < System.currentTimeMillis()) {
            meta.setTextColor(UiKit.RED);
        } else {
            meta.setTextColor(UiKit.MUTED);
        }
        // v0.5 M3.1 (verification-audit defect 1): a pending Doing
        // check is a small clock icon on the meta line, not words —
        // the row stays time + list tag only.
        if (!m.done && Doing.isInDoingMode(m.doingUntilMillis)) {
            Drawable clock = getDrawable(android.R.drawable.ic_lock_idle_alarm);
            if (clock != null) {
                clock.setTint(UiKit.MUTED);
                meta.setCompoundDrawablesWithIntrinsicBounds(
                        clock, null, null, null);
                meta.setCompoundDrawablePadding(dp(4));
            }
        }
        text.addView(meta);
        row.addView(text);

        // v0.6.1: a voice-note row shows a mic icon + duration, and
        // tapping it plays the audio back in-app. The rest of the row
        // keeps working as before (tap = open the card, circle =
        // toggle done). No audio file = no chip.
        final File voiceFile = voiceAudioFile(m.id);
        if (voiceFile.exists()) {
            final long voiceDurationSec = audioDurationSec(
                    voiceFile.getAbsolutePath());
            LinearLayout playChip = new LinearLayout(this);
            playChip.setOrientation(LinearLayout.HORIZONTAL);
            playChip.setGravity(Gravity.CENTER_VERTICAL);
            playChip.setPadding(dp(8), dp(8), dp(8), dp(8));
            final GlyphView playGlyph = new GlyphView(this);
            playGlyph.setGlyph(GlyphView.PLAY);
            playGlyph.setColor(UiKit.ACCENT);
            LinearLayout.LayoutParams pgLp =
                    new LinearLayout.LayoutParams(dp(20), dp(20));
            playGlyph.setLayoutParams(pgLp);
            playChip.addView(playGlyph);
            final TextView playLabel = new TextView(this);
            playLabel.setText(VoiceNotes.formatDuration(voiceDurationSec));
            playLabel.setTextColor(UiKit.MUTED);
            playLabel.setTextSize(13);
            LinearLayout.LayoutParams plLp =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            plLp.leftMargin = dp(4);
            playLabel.setLayoutParams(plLp);
            playChip.addView(playLabel);
            playChip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    toggleVoicePlayback(m,
                            voiceFile.getAbsolutePath(),
                            playGlyph, playLabel);
                }
            });
            row.addView(playChip);
        }

        if (m.failed && !m.done) {
            TextView stamp = new TextView(this);
            stamp.setText(R.string.failed_stamp);
            stamp.setTextColor(UiKit.RED);
            stamp.setTextSize(10);
            stamp.setTypeface(null, Typeface.BOLD);
            stamp.setRotation(-5f);
            stamp.setPadding(dp(4), dp(2), dp(4), dp(2));
            stamp.setBackground(UiKit.borderedBg(UiKit.RED, 4, this));
            row.addView(stamp);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(MainActivity.this, OverlayActivity.class);
                i.putExtra(AlarmScheduler.EXTRA_MISSION_ID, m.id);
                i.putExtra("preview", true);
                startActivity(i);
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                confirmDelete(m);
                return true;
            }
        });

        // v0.6: swipe gestures. The row sits on a reveal layer inside
        // a SwipeRowLayout: swipe right reveals green Done, swipe
        // left reveals blue Snooze. The 8dp bottom margin moves to
        // the wrapper so the reveal layer spans the full row height.
        final SwipeRowLayout wrap = new SwipeRowLayout(this);
        FrameLayout reveal = new FrameLayout(this);
        reveal.setBackgroundColor(UiKit.BG);
        LinearLayout revealInner = new LinearLayout(this);
        revealInner.setOrientation(LinearLayout.HORIZONTAL);
        revealInner.setGravity(Gravity.CENTER_VERTICAL);
        revealInner.setPadding(dp(20), 0, dp(20), 0);
        revealInner.addView(revealAction(GlyphView.CHECK, "Done", true));
        View spacer = new View(this);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        spacer.setLayoutParams(spLp);
        revealInner.addView(spacer);
        revealInner.addView(revealAction(GlyphView.CLOCK, "Snooze", false));
        reveal.addView(revealInner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.setRevealLayer(reveal);
        wrap.addView(reveal, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.addView(row, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        wrap.setOnSwipeListener(new SwipeRowLayout.OnSwipeListener() {
            @Override public void onSwipeRight() {
                boolean advanced = toggleDone(m);
                // A recurring occurrence that advanced is not done —
                // no undo bar (there is nothing to undo).
                if (!advanced) showUndoBar(m);
            }
            @Override public void onSwipeLeft() {
                Intent i = new Intent(MainActivity.this, OverlayActivity.class);
                i.putExtra(AlarmScheduler.EXTRA_MISSION_ID, m.id);
                i.putExtra("preview", true);
                i.putExtra(OverlayActivity.EXTRA_OPEN_SNOOZE, true);
                startActivity(i);
            }
        });
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(8);
        wrap.setLayoutParams(wlp);
        return wrap;
    }

    /** One side of the swipe reveal layer: a white glyph + label.
     * iconFirst puts the glyph before the label (left side, Done);
     * otherwise the label comes first (right side, Snooze). */
    private LinearLayout revealAction(int glyph, String label, boolean iconFirst) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.HORIZONTAL);
        g.setGravity(Gravity.CENTER_VERTICAL);
        GlyphView icon = new GlyphView(this);
        icon.setGlyph(glyph);
        icon.setColor(Color.WHITE);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                dp(20), dp(20));
        icon.setLayoutParams(iconLp);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.WHITE);
        t.setTextSize(14);
        t.setTypeface(null, Typeface.BOLD);
        if (iconFirst) {
            iconLp.rightMargin = dp(6);
            g.addView(icon);
            g.addView(t);
        } else {
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            tLp.rightMargin = dp(6);
            t.setLayoutParams(tLp);
            g.addView(t);
            g.addView(icon);
        }
        return g;
    }

    /** Row meta, mockup §3.6: "mission title, due time, list tag".
     * v0.5 M3 (audit gaps 3 + 6): TODAY rows show time-only + list
     * tag (the section header already says TODAY); the date moves to
     * TOMORROW/LATER rows. The "· Sheet" provenance tag, the
     * details second line, and the duplicated "MISSION FAILED · "
     * prefix (the stamp chip already says it) are all dropped.
     * v0.5 M3.1 (verification-audit defect 1): the overdue and Doing
     * word-segments are gone too — the row is time + list tag only.
     * Overdue is still signalled by the red meta colour in buildRow;
     * a pending Doing check is a small clock icon on the meta line. */
    private String metaLine(Mission m, boolean showDate) {
        StringBuilder sb = new StringBuilder();
        if (m.hasNoDeadline()) {
            sb.append(getString(R.string.no_due_time));
        } else {
            sb.append(DateFormat.format(
                    showDate ? "EEE MMM d, h:mm a" : "h:mm a", m.dueMillis));
        }
        String disp = displayList(m.list);
        if (disp != null) sb.append(" · ").append(disp);
        return sb.toString();
    }

    /** Returns true when a recurring occurrence advanced (the
     * mission stays active) — the swipe caller skips the undo bar
     * then, since the mission is not done. */
    private boolean toggleDone(final Mission m) {
        if (!m.done) {
            if (m.isRecurring()) {
                boolean advanced = OccurrenceFlow.completeOccurrence(
                        this, m, "aman", null);
                MissedMissions.clear(this, m.id);
                ActivityLog.log(this, "Done (list): '" + m.title + "'"
                        + (advanced ? " — next occurrence scheduled"
                                    : " — series complete"));
                refreshContent();
                if (!advanced) flashPassed();
                return advanced;
            }
            m.done = true;
            m.failed = false;
            m.delayCount = 0;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancel(this, m.id);
            AlarmScheduler.cancelDoingCheck(this, m.id);
            AlarmScheduler.cancelDefer(this, m.id);
            MissedMissions.clear(this, m.id);
            ActivityLog.log(this, "Done (list): '" + m.title + "' — saved locally");
            store.save(m, "done", "aman", null);
            refreshContent();
            flashPassed();
            return false;
        } else {
            // Reopening clears any stale Doing timer and any pending
            // defer — the mission is live again at its due time.
            // A completed series reopens at its next future
            // occurrence; a finished series stays done.
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancelDefer(this, m.id);
            if (m.isRecurring()) {
                if (OccurrenceFlow.reopenSeries(this, m)) {
                    ActivityLog.log(this, "Reopened series: '" + m.title + "'");
                    refreshContent();
                    return false;
                }
                ActivityLog.log(this, "Reopen ignored (series complete): '"
                        + m.title + "'");
                refreshContent();
                return false;
            }
            m.done = false;
            ActivityLog.log(this, "Reopened: '" + m.title + "'");
            store.save(m, "reopened", "aman", null);
            AlarmScheduler.schedule(this, m);
            refreshContent();
            return false;
        }
    }

    /** v0.6 (Any.do failure mode): a swipe can be accidental, so a
     * swipe-right Done always offers UNDO. Dark pill above the tab
     * bar, auto-dismisses after ~5 s. UNDO reopens the mission. */
    private void showUndoBar(final Mission m) {
        hideUndoBar();
        undoMission = m;
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(UiKit.roundedBg(UiKit.INK, 20, this));
        bar.setPadding(dp(16), dp(10), dp(8), dp(10));
        TextView text = new TextView(this);
        text.setText(R.string.mission_done);
        text.setTextColor(Color.WHITE);
        text.setTextSize(14);
        bar.addView(text);
        TextView undo = new TextView(this);
        undo.setText(R.string.undo);
        undo.setTextColor(UiKit.GOLD);
        undo.setTextSize(14);
        undo.setTypeface(null, Typeface.BOLD);
        undo.setPadding(dp(16), dp(4), dp(8), dp(4));
        undo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { undoDone(); }
        });
        bar.addView(undo);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(72);
        bar.setLayoutParams(lp);
        bar.setElevation(dp(6));
        undoBar = bar;
        root.addView(bar);
        undoHandler.postDelayed(hideUndo, 5000);
    }

    private void hideUndoBar() {
        undoHandler.removeCallbacks(hideUndo);
        if (undoBar != null) {
            root.removeView(undoBar);
            undoBar = null;
        }
        undoMission = null;
    }

    /** Reopen the mission a swipe just completed (the UNDO action).
     * Mirrors the reopen branch of toggleDone(). */
    private void undoDone() {
        Mission m = undoMission;
        hideUndoBar();
        if (m == null) return;
        // A recurring mission reopens at its next future occurrence;
        // a finished series stays done (nothing to undo into).
        if (m.isRecurring()) {
            if (OccurrenceFlow.reopenSeries(this, m)) {
                ActivityLog.log(this, "Reopened series (undo): '" + m.title + "'");
                refreshContent();
            } else {
                ActivityLog.log(this, "Undo ignored (series complete): '"
                        + m.title + "'");
                refreshContent();
            }
            return;
        }
        m.done = false;
        m.doingUntilMillis = 0;
        m.deferredUntilMillis = 0;
        AlarmScheduler.cancelDefer(this, m.id);
        store.save(m, "reopened", "aman", null);
        AlarmScheduler.schedule(this, m);
        ActivityLog.log(this, "Reopened (undo): '" + m.title + "'");
        refreshContent();
    }

    /** GTA-style MISSION PASSED flash over the list (~1.9 s, mockup). */
    private void flashPassed() {
        final FrameLayout flash = new FrameLayout(this);
        flash.setBackgroundColor(Color.parseColor("#A6080810"));
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        flash.setLayoutParams(flp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        box.setLayoutParams(blp);

        StrokeTextView big = new StrokeTextView(this);
        big.setText(R.string.mission_passed);
        big.setTextColor(UiKit.GOLD);
        big.setTextSize(38);
        big.setTypeface(UiKit.displayTypeface(this));
        big.setGravity(Gravity.CENTER);
        big.setStroke(dp(2), Color.BLACK);
        box.addView(big);

        StrokeTextView respect = new StrokeTextView(this);
        respect.setText("+ Respect");
        respect.setTextColor(Color.WHITE);
        respect.setTextSize(18);
        respect.setTypeface(UiKit.displayTypeface(this));
        respect.setGravity(Gravity.CENTER);
        respect.setStroke(dp(2), Color.BLACK);
        box.addView(respect);

        flash.addView(box);
        root.addView(flash);

        // v0.5 M1: tap anywhere to skip the flash, and no pop/fade
        // animations when the user has animations turned off.
        final boolean[] dismissed = new boolean[]{false};
        final Runnable dismiss = new Runnable() {
            @Override public void run() {
                if (dismissed[0]) return;
                dismissed[0] = true;
                root.removeView(flash);
            }
        };
        flash.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismiss.run(); }
        });

        if (!UiKit.animationsDisabled(this)) {
            ScaleAnimation pop = new ScaleAnimation(0.8f, 1.05f, 0.8f, 1.05f,
                    Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f);
            pop.setDuration(250);
            pop.setFillAfter(true);
            big.startAnimation(pop);
            AlphaAnimation fadeIn = new AlphaAnimation(0f, 1f);
            fadeIn.setDuration(200);
            flash.startAnimation(fadeIn);
        }

        new Handler().postDelayed(dismiss, 1900);
    }

    private void confirmDelete(final Mission m) {
        new AlertDialog.Builder(this)
                .setTitle("Delete mission?")
                .setMessage(m.title)
                .setPositiveButton(R.string.delete,
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                AlarmScheduler.cancel(MainActivity.this, m.id);
                                AlarmScheduler.cancelDoingCheck(MainActivity.this, m.id);
                                AlarmScheduler.cancelDefer(MainActivity.this, m.id);
                                MissedMissions.clear(MainActivity.this, m.id);
                                PendingQueue.remove(MainActivity.this, m.id);
                                AlarmReceiver.cancelPendingNotification(
                                        MainActivity.this, m.id);
                                if (m.isFromSheet()) {
                                    rememberRemovedSheetId(m.sheetId);
                                }
                                store.delete(m.id, "cancelled", "aman", null);
                                // v0.6.1: a voice note's audio file goes
                                // away with its mission — unless Anton
                                // hasn't acknowledged it yet (delete-on-
                                // ack: the file stays until the ack lands).
                                deleteVoiceAudioIfSafe(m.id);
                                refreshContent();
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------- new-mission composer ----------------

    /** Small holder for a light bottom sheet: the Dialog + its body.
     *
     * v0.6.1 fix — the v0.6 composer rendered as a narrow strip
     * because newLightSheet set the window size BEFORE show().
     * On this phone that pre-show setLayout is silently ignored and
     * the window falls back to WRAP_CONTENT. The size is set in
     * show(), AFTER dialog.show(), which is the placement Android
     * actually honours. Every caller must use sheet.show(), never
     * sheet.dialog.show(). */
    private static class Sheet {
        Dialog dialog;
        LinearLayout body;

        void show() {
            dialog.show();
            Window w = dialog.getWindow();
            if (w != null) {
                w.setGravity(Gravity.BOTTOM);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        }
    }

    /** A light bottom sheet (v0.6): white, rounded top corners, drag
     * handle, gravity BOTTOM. A Dialog with an explicit LIGHT theme —
     * the old AlertDialog followed the system theme and rendered
     * dark grey on this phone, with a huge empty gap between the
     * LIST chips and the custom-list field. Spacing here is tight
     * and consistent (12–16dp). The content view gets explicit
     * MATCH_PARENT width so the sheet can never collapse to a
     * narrow strip even if the window size is ever reset. */
    private Sheet newLightSheet() {
        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundResource(R.drawable.sheet_top_rounded);
        body.setPadding(dp(20), dp(12), dp(20), dp(20));
        View handle = UiKit.dragHandle(this);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                dp(36), dp(4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(12);
        handle.setLayoutParams(hLp);
        body.addView(handle);
        dialog.setContentView(body,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        Sheet s = new Sheet();
        s.dialog = dialog;
        s.body = body;
        return s;
    }

    /** A "LIST" label + chips in a HorizontalScrollView, so a 5th /
     * custom chip never runs off-screen. chosenList[0] holds the
     * selection; returns the scroll view to add to the sheet. */
    private HorizontalScrollView listChipsRow(final String[] chosenList) {
        final LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (final String listName : STANDARD_LISTS) {
            final Button chip = UiKit.chip(this, listName,
                    listName.equals(chosenList[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    chosenList[0] = listName;
                    for (int i = 0; i < chipsRow.getChildCount(); i++) {
                        Button c = (Button) chipsRow.getChildAt(i);
                        boolean sel = c.getText().toString().equals(listName);
                        c.setTextColor(sel ? Color.WHITE : UiKit.INK);
                        c.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        c.setBackground(sel
                                ? UiKit.roundedBg(UiKit.BLACK, 16, MainActivity.this)
                                : UiKit.borderedBg(UiKit.BORDER, 16, MainActivity.this));
                    }
                }
            });
            chipsRow.addView(chip);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(chipsRow);
        // v0.6.1: explicit full width — a WRAP_CONTENT scroll view
        // inside the sheet measured narrow on the v0.6 composer.
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** A row of single-select chips (v0.7 recurrence picker).
     * `options` are the labels shown; `values` are the values stored
     * in `selected[0]` (parallel to options). Tapping a chip selects
     * it and runs `onChange`. The row is rebuilt by the caller when
     * the options themselves change (interval/end rows). */
    private HorizontalScrollView choiceChipsRow(final String[] options,
                                                final String[] values,
                                                final String[] selected,
                                                final Runnable onChange) {
        final LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < options.length; i++) {
            final String value = values[i];
            final Button chip = UiKit.chip(this, options[i],
                    value.equals(selected[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selected[0] = value;
                    for (int j = 0; j < chipsRow.getChildCount(); j++) {
                        Button c = (Button) chipsRow.getChildAt(j);
                        boolean sel = c.getText().toString()
                                .equals(((Button) v).getText().toString());
                        c.setTextColor(sel ? Color.WHITE : UiKit.INK);
                        c.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        c.setBackground(sel
                                ? UiKit.roundedBg(UiKit.BLACK, 16, MainActivity.this)
                                : UiKit.borderedBg(UiKit.BORDER, 16, MainActivity.this));
                    }
                    if (onChange != null) onChange.run();
                }
            });
            chipsRow.addView(chip);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(chipsRow);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private TextView smallLabel(String text) {
        TextView l = new TextView(this);
        l.setText(text);
        l.setTextColor(UiKit.MUTED);
        l.setTextSize(12);
        l.setTypeface(null, Typeface.BOLD);
        return l;
    }

    private void showComposer() {
        showComposer(null, null, null, null);
    }

    /** Composer, optionally pre-filled from a potential being
     * converted (title, list, due, details — §4.5). The due date
     * is shown as a line under the title; the exact time is still
     * picked in the time/date step, as for any new mission. */
    private void showComposer(String preTitle, String preList,
                              String preNote, Long preDueMillis) {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;

        TextView title = new TextView(this);
        title.setText(R.string.new_mission);
        title.setTextColor(UiKit.INK);
        title.setTextSize(22);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);

        if (preDueMillis != null) {
            TextView dueLine = new TextView(this);
            dueLine.setText(getString(R.string.potential_due_line,
                    DateFormat.format("EEE MMM d, yyyy", preDueMillis)));
            dueLine.setTextColor(UiKit.MUTED);
            dueLine.setTextSize(14);
            dueLine.setPadding(0, dp(4), 0, 0);
            form.addView(dueLine);
        }

        final EditText titleInput = new EditText(this);
        titleInput.setHint(R.string.mission_title_hint);
        titleInput.setTextColor(UiKit.INK);
        if (preTitle != null) titleInput.setText(preTitle);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(12);
        titleInput.setLayoutParams(titleLp);
        form.addView(titleInput);

        TextView listLabel = smallLabel(getString(R.string.list_label));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = dp(14);
        listLp.bottomMargin = dp(6);
        listLabel.setLayoutParams(listLp);
        form.addView(listLabel);

        final String[] chosenList = new String[]{"Personal"};
        if (preList != null && !preList.trim().isEmpty()) {
            String pl = preList.trim();
            boolean standard = false;
            for (String s : STANDARD_LISTS) {
                if (s.equalsIgnoreCase(pl)) {
                    chosenList[0] = s;
                    standard = true;
                    break;
                }
            }
            if (!standard) chosenList[0] = pl;
        }
        form.addView(listChipsRow(chosenList));

        final EditText customList = new EditText(this);
        customList.setHint(R.string.custom_list_hint);
        customList.setTextColor(UiKit.INK);
        if (preList != null && !preList.trim().isEmpty()) {
            boolean standard = false;
            for (String s : STANDARD_LISTS) {
                if (s.equalsIgnoreCase(preList.trim())) { standard = true; break; }
            }
            if (!standard) customList.setText(preList.trim());
        }
        LinearLayout.LayoutParams customLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        customLp.topMargin = dp(12);
        customList.setLayoutParams(customLp);
        form.addView(customList);

        final EditText noteInput = new EditText(this);
        noteInput.setHint(R.string.note_hint);
        noteInput.setTextColor(UiKit.INK);
        if (preNote != null && !preNote.trim().isEmpty()) {
            noteInput.setText(preNote);
        }
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = dp(12);
        noteInput.setLayoutParams(noteLp);
        form.addView(noteInput);

        // v0.7 (§4.6): recurrence picker. Type chips first; the
        // interval row appears for every-N types, the ENDS row for
        // any repeat. A repeat needs a first due time, so the whole
        // section hides when "no due time" is checked. Defaults
        // (Q13): none on a converted potential, min interval 1 hour,
        // end conditions offered, neglected threshold 3.
        final String[] recType = {Recurrence.TYPE_NONE};
        final String[] recIntervalStr = {"1"};
        final String[] recEnd = {Recurrence.END_NEVER};
        final String[] recEndCountStr = {"10"};
        final String[] recEndMonthsStr = {"3"};
        final LinearLayout repeatSection = new LinearLayout(this);
        repeatSection.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        repLp.topMargin = dp(14);
        repeatSection.setLayoutParams(repLp);
        TextView repeatLabel = smallLabel(getString(R.string.repeat_label));
        repeatSection.addView(repeatLabel);
        final LinearLayout intervalBox = new LinearLayout(this);
        intervalBox.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout endBox = new LinearLayout(this);
        endBox.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout endValueBox = new LinearLayout(this);
        endValueBox.setOrientation(LinearLayout.VERTICAL);
        // Rebuilds the interval / ends / ends-value rows from the
        // current type + end choices. Called on every chip tap.
        // (The holder array exists because the Runnable references
        // itself as the ENDS row's onChange — a local cannot name
        // itself in its own initializer.)
        final Runnable[] refreshRepeatRef = new Runnable[1];
        final Runnable refreshRepeat = new Runnable() {
            @Override public void run() {
                intervalBox.removeAllViews();
                endBox.removeAllViews();
                endValueBox.removeAllViews();
                String type = recType[0];
                if (Recurrence.TYPE_NONE.equals(type)) return;
                // Interval row (every-N types only).
                if (Recurrence.TYPE_HOURLY.equals(type)
                        || Recurrence.TYPE_DAYS.equals(type)
                        || Recurrence.TYPE_WEEKS.equals(type)) {
                    String unit = Recurrence.TYPE_HOURLY.equals(type)
                            ? "hours" : Recurrence.TYPE_DAYS.equals(type)
                            ? "days" : "weeks";
                    String[] opts;
                    if (Recurrence.TYPE_HOURLY.equals(type)) {
                        opts = new String[]{"2", "3", "4", "6", "8", "12"};
                    } else if (Recurrence.TYPE_DAYS.equals(type)) {
                        opts = new String[]{"2", "3", "4", "5", "6", "7"};
                    } else {
                        opts = new String[]{"2", "3", "4"};
                    }
                    TextView l = smallLabel("EVERY ___ " + unit.toUpperCase());
                    LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    llp.topMargin = dp(8);
                    l.setLayoutParams(llp);
                    intervalBox.addView(l);
                    intervalBox.addView(choiceChipsRow(opts, opts,
                            recIntervalStr, null));
                } else {
                    recIntervalStr[0] = "1";
                }
                // ENDS row.
                TextView el = smallLabel(getString(R.string.repeat_end_label));
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                elp.topMargin = dp(10);
                el.setLayoutParams(elp);
                endBox.addView(el);
                endBox.addView(choiceChipsRow(
                        new String[]{"Never ends", "After N times", "Ends by date"},
                        new String[]{Recurrence.END_NEVER, Recurrence.END_AFTER,
                                Recurrence.END_BY},
                        recEnd, refreshRepeatRef[0]));
                // ENDS value row.
                if (Recurrence.END_AFTER.equals(recEnd[0])) {
                    TextView cl = smallLabel("AFTER ___ TIMES");
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    clp.topMargin = dp(8);
                    cl.setLayoutParams(clp);
                    endValueBox.addView(cl);
                    endValueBox.addView(choiceChipsRow(
                            new String[]{"3", "5", "10", "20"},
                            new String[]{"3", "5", "10", "20"},
                            recEndCountStr, null));
                } else if (Recurrence.END_BY.equals(recEnd[0])) {
                    TextView ml = smallLabel("ENDS IN");
                    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    mlp.topMargin = dp(8);
                    ml.setLayoutParams(mlp);
                    endValueBox.addView(ml);
                    endValueBox.addView(choiceChipsRow(
                            new String[]{"1 month", "3 months", "6 months"},
                            new String[]{"1", "3", "6"},
                            recEndMonthsStr, null));
                }
            }
        };
        refreshRepeatRef[0] = refreshRepeat;
        // Switching type resets the interval to the first valid
        // option for the new type (hours offer 2–12, days 2–7,
        // weeks 2–4) — a stale value must never survive the switch.
        final Runnable onTypeChange = new Runnable() {
            @Override public void run() {
                if (Recurrence.TYPE_HOURLY.equals(recType[0])
                        || Recurrence.TYPE_DAYS.equals(recType[0])
                        || Recurrence.TYPE_WEEKS.equals(recType[0])) {
                    recIntervalStr[0] = "2";
                } else {
                    recIntervalStr[0] = "1";
                }
                refreshRepeat.run();
            }
        };
        repeatSection.addView(choiceChipsRow(
                new String[]{"Doesn't repeat", "Daily", "Weekly", "Monthly",
                        "Every few hours", "Every N days", "Every N weeks"},
                new String[]{Recurrence.TYPE_NONE, Recurrence.TYPE_DAILY,
                        Recurrence.TYPE_WEEKLY, Recurrence.TYPE_MONTHLY,
                        Recurrence.TYPE_HOURLY, Recurrence.TYPE_DAYS,
                        Recurrence.TYPE_WEEKS},
                recType, onTypeChange));
        repeatSection.addView(intervalBox);
        repeatSection.addView(endBox);
        repeatSection.addView(endValueBox);
        form.addView(repeatSection);

        final CheckBox noDeadline = new CheckBox(this);
        noDeadline.setText(R.string.no_deadline_check);
        noDeadline.setTextColor(UiKit.INK);
        LinearLayout.LayoutParams ndLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ndLp.topMargin = dp(12);
        noDeadline.setLayoutParams(ndLp);
        // A repeat needs a first due time — the picker hides when
        // "no due time" is checked, and the rule is dropped.
        noDeadline.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(
                            android.widget.CompoundButton b, boolean checked) {
                        repeatSection.setVisibility(checked
                                ? View.GONE : View.VISIBLE);
                    }
                });
        form.addView(noDeadline);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(16);
        btnRow.setLayoutParams(brLp);
        Button cancel = UiKit.secondaryButton(this, getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cxlp.rightMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sheet.dialog.dismiss(); }
        });
        btnRow.addView(cancel);
        Button add = UiKit.primaryButton(this, getString(R.string.add_mission));
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f);
        add.setLayoutParams(addLp);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String title = titleInput.getText().toString().trim();
                if (title.isEmpty()) {
                    Toast.makeText(MainActivity.this,
                            "Name the mission first",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                String list = customList.getText().toString().trim();
                if (list.isEmpty()) list = chosenList[0];
                String note = noteInput.getText().toString().trim();
                sheet.dialog.dismiss();
                if (noDeadline.isChecked()) {
                    Mission m = new Mission(store.nextId(), title, 0);
                    m.list = list;
                    if (!note.isEmpty()) m.details = note;
                    store.save(m, "created", "aman", null);
                    completePotentialConversion(m);
                    ActivityLog.log(MainActivity.this,
                            "Added (no deadline): '" + title + "'");
                    refreshContent();
                    Toast.makeText(MainActivity.this,
                            "Mission added to " + list,
                            Toast.LENGTH_SHORT).show();
                } else {
                    // Build the recurrence rule from the picker
                    // (anchor = the due time, set in
                    // pickTimeThenDate). None -> null.
                    Recurrence.Rule recRule = null;
                    if (!Recurrence.TYPE_NONE.equals(recType[0])) {
                        int interval = 1;
                        try {
                            interval = Integer.parseInt(recIntervalStr[0]);
                        } catch (NumberFormatException ignored) {
                        }
                        String end = recEnd[0];
                        long endValue = 0;
                        if (Recurrence.END_AFTER.equals(end)) {
                            try {
                                endValue = Integer.parseInt(recEndCountStr[0]);
                            } catch (NumberFormatException ignored) {
                                endValue = 10;
                            }
                        } else if (Recurrence.END_BY.equals(end)) {
                            int months = 3;
                            try {
                                months = Integer.parseInt(recEndMonthsStr[0]);
                            } catch (NumberFormatException ignored) {
                            }
                            Calendar c = Calendar.getInstance();
                            c.add(Calendar.MONTH, months);
                            endValue = c.getTimeInMillis();
                        }
                        recRule = new Recurrence.Rule(recType[0], interval,
                                0, end, endValue);
                    }
                    pickTimeThenDate(title, list, note, recRule);
                }
            }
        });
        btnRow.addView(add);
        form.addView(btnRow);

        sheet.show();
    }

    // ---------------- voice capture (v0.6) ----------------

    /** Transcript waiting to be attached to the mission that
     * pickTimeThenDate creates (voice "Add with time" path), plus
     * how long the listen took (v0.6.1, recorded on the event). */
    private String pendingVoiceTranscript;
    private long pendingVoiceDurationSec;

    private void onMicTapped() {
        // Tap again while a capture runs stops it (recording sheet
        // has its own Stop button too — this covers the mic button
        // while the sheet is somehow not in front).
        if (voiceCaptureMode == VOICE_RECORDING) {
            stopAudioRecording();
            return;
        }
        if (voiceCaptureMode == VOICE_LISTENING) {
            stopVoiceCapture();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.RECORD_AUDIO},
                    REQ_RECORD_AUDIO);
            return;
        }
        startVoiceCapture();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startVoiceCapture();
            } else {
                // v0.6.1: a plain sheet, not a Toast — it says what
                // is missing and offers the Settings path.
                showMicDeniedSheet();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopVoicePlayback();
        dismissVoiceRecordingSheet();
        destroySpeechRecognizer();
        releaseVoiceRecorder();
        undoHandler.removeCallbacks(hideUndo);
    }

    /** SpeechRecognizer first (free-form); MediaRecorder fallback if
     * recognition is unavailable or errors. v0.6.1: either path shows
     * the recording sheet (pulsing mic + timer + Tap to stop) — the
     * user can always see the app is listening and how to stop it.
     * No more bare Toasts as the only feedback. */
    private void startVoiceCapture() {
        voiceFallbackTried = false;
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            try {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                speechRecognizer.setRecognitionListener(new VoiceListener());
                Intent intent = new Intent(
                        RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                        Locale.getDefault());
                intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                voiceCaptureMode = VOICE_LISTENING;
                voiceCaptureStartMillis = SystemClock.elapsedRealtime();
                showVoiceRecordingSheet(
                        getString(R.string.voice_listening_status));
                speechRecognizer.startListening(intent);
                return;
            } catch (Exception e) {
                destroySpeechRecognizer();
            }
        }
        startAudioFallbackRecording(null);
    }

    private void destroySpeechRecognizer() {
        if (speechRecognizer != null) {
            try { speechRecognizer.destroy(); } catch (Exception ignored) {}
            speechRecognizer = null;
        }
    }

    private void releaseVoiceRecorder() {
        if (voiceRecorder != null) {
            try { voiceRecorder.release(); } catch (Exception ignored) {}
            voiceRecorder = null;
        }
    }

    /** Recognition callbacks (v0.6.1): results go to the confirm
     * sheet; "heard nothing" gets a plain retry sheet; other errors
     * fall back to audio recording WITH the recording sheet (the
     * status line says so in plain words); a denied mic gets the
     * Settings sheet. */
    private class VoiceListener implements RecognitionListener {
        private boolean handled;

        @Override public void onReadyForSpeech(Bundle params) {}
        @Override public void onBeginningOfSpeech() {}

        @Override public void onRmsChanged(float rmsdB) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}

        @Override public void onPartialResults(Bundle partialResults) {
            // Live transcript line in the recording sheet, so the
            // user sees the app is hearing them.
            if (voicePartialText != null && partialResults != null) {
                ArrayList<String> matches = partialResults.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()
                        && matches.get(0) != null) {
                    voicePartialText.setText(matches.get(0).trim());
                }
            }
        }

        @Override public void onEvent(int eventType, Bundle params) {}

        @Override public void onResults(Bundle results) {
            if (handled) return;
            handled = true;
            long elapsedSec = (SystemClock.elapsedRealtime()
                    - voiceCaptureStartMillis) / 1000;
            destroySpeechRecognizer();
            dismissVoiceRecordingSheet();
            voiceCaptureMode = VOICE_IDLE;
            ArrayList<String> matches = results.getStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION);
            String transcript = null;
            if (matches != null) {
                for (String s : matches) {
                    if (s != null && !s.trim().isEmpty()) {
                        transcript = s.trim();
                        break;
                    }
                }
            }
            if (transcript != null) {
                showVoiceConfirmSheet(transcript, elapsedSec);
            } else {
                showVoiceNoMatchSheet();
            }
        }

        @Override public void onError(int error) {
            if (handled) return;
            handled = true;
            destroySpeechRecognizer();
            if (error == SpeechRecognizer.ERROR_NO_MATCH
                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                dismissVoiceRecordingSheet();
                voiceCaptureMode = VOICE_IDLE;
                showVoiceNoMatchSheet();
            } else if (error
                    == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                dismissVoiceRecordingSheet();
                voiceCaptureMode = VOICE_IDLE;
                showMicDeniedSheet();
            } else if (!voiceFallbackTried) {
                // Plain words in the recording sheet's status line:
                // speech didn't work, audio recording instead.
                startAudioFallbackRecording(
                        getString(R.string.voice_speech_failed));
            } else {
                dismissVoiceRecordingSheet();
                voiceCaptureMode = VOICE_IDLE;
                showVoiceErrorSheet(getString(R.string.voice_record_failed));
            }
        }
    }

    // ---------------- voice feedback UI (v0.6.1) ----------------

    /** The recording sheet: pulsing mic, red dot while recording
     * audio, live elapsed timer, partial transcript while listening,
     * and a big "Tap to stop" button. One sheet for both capture
     * modes — the status line says which one is running. */
    private void showVoiceRecordingSheet(String status) {
        dismissVoiceRecordingSheet();
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        top.setLayoutParams(topLp);

        FrameLayout micWrap = new FrameLayout(this);
        micWrap.setBackground(UiKit.circleBg(
                voiceCaptureMode == VOICE_RECORDING
                        ? UiKit.RED : UiKit.ACCENT));
        GlyphView mic = new GlyphView(this);
        mic.setGlyph(GlyphView.MIC);
        mic.setColor(Color.WHITE);
        FrameLayout.LayoutParams micLp = new FrameLayout.LayoutParams(
                dp(28), dp(28), Gravity.CENTER);
        mic.setLayoutParams(micLp);
        micWrap.addView(mic);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                dp(56), dp(56));
        wrapLp.rightMargin = dp(16);
        micWrap.setLayoutParams(wrapLp);
        top.addView(micWrap);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(textsLp);
        voiceStatusText = new TextView(this);
        voiceStatusText.setText(status);
        voiceStatusText.setTextColor(UiKit.INK);
        voiceStatusText.setTextSize(18);
        voiceStatusText.setTypeface(null, Typeface.BOLD);
        texts.addView(voiceStatusText);
        TextView hint = new TextView(this);
        hint.setText(R.string.voice_stop_recording);
        hint.setTextColor(UiKit.MUTED);
        hint.setTextSize(14);
        texts.addView(hint);
        top.addView(texts);
        form.addView(top);

        voiceTimerText = new TextView(this);
        voiceTimerText.setText("0:00");
        voiceTimerText.setTextColor(UiKit.INK);
        voiceTimerText.setTextSize(34);
        voiceTimerText.setTypeface(null, Typeface.BOLD);
        voiceTimerText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(16);
        voiceTimerText.setLayoutParams(tLp);
        form.addView(voiceTimerText);

        voicePartialText = new TextView(this);
        voicePartialText.setTextColor(UiKit.MUTED);
        voicePartialText.setTextSize(15);
        voicePartialText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(8);
        voicePartialText.setLayoutParams(pLp);
        form.addView(voicePartialText);

        Button stop = UiKit.primaryButton(this,
                getString(R.string.voice_stop_recording));
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        stopLp.topMargin = dp(20);
        stop.setLayoutParams(stopLp);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopVoiceCapture(); }
        });
        form.addView(stop);

        // v0.8 §5 long-form: pause/resume while recording (the
        // recorder never ends on a speech pause), and a switch from
        // short dictation to a long recording.
        if (voiceCaptureMode == VOICE_RECORDING) {
            final Button pauseBtn = UiKit.secondaryButton(this,
                    voicePaused ? "Resume" : "Pause");
            LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            pauseLp.topMargin = dp(8);
            pauseBtn.setLayoutParams(pauseLp);
            pauseBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (voicePaused) resumeVoiceRecording();
                    else pauseVoiceRecording();
                    pauseBtn.setText(voicePaused ? "Resume" : "Pause");
                    if (voiceStatusText != null) {
                        voiceStatusText.setText(voicePaused
                                ? "Paused — tap Resume to keep going"
                                : getString(R.string.voice_recording_status));
                    }
                }
            });
            form.addView(pauseBtn);
        } else if (voiceCaptureMode == VOICE_LISTENING) {
            Button longForm = UiKit.secondaryButton(this,
                    "Switch to long recording");
            LinearLayout.LayoutParams lfLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lfLp.topMargin = dp(8);
            longForm.setLayoutParams(lfLp);
            longForm.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    stopVoiceCapture();
                    startLongFormRecording();
                }
            });
            form.addView(longForm);
            TextView longHint = new TextView(this);
            longHint.setText("Dictation stops when you pause speaking. "
                    + "Long recording keeps going until you tap Stop.");
            longHint.setTextColor(UiKit.MUTED);
            longHint.setTextSize(13);
            longHint.setGravity(Gravity.CENTER);
            longHint.setPadding(0, dp(8), 0, 0);
            form.addView(longHint);
        }

        Button cancel = UiKit.secondaryButton(this,
                getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cxlp.topMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancelVoiceCapture(); }
        });
        form.addView(cancel);

        voiceSheet = sheet;
        voicePulseView = micWrap;
        if (!UiKit.animationsDisabled(this)) {
            voicePulse = ObjectAnimator.ofFloat(micWrap, "alpha", 1f, 0.35f);
            voicePulse.setDuration(700);
            voicePulse.setRepeatMode(ValueAnimator.REVERSE);
            voicePulse.setRepeatCount(ValueAnimator.INFINITE);
            voicePulse.start();
        }
        voiceTimerHandler.post(voiceTimerTick);
        sheet.show();
    }

    /** Hide the recording sheet and stop its timer + pulse. Safe to
     * call when no sheet is showing. */
    private void dismissVoiceRecordingSheet() {
        voiceTimerHandler.removeCallbacks(voiceTimerTick);
        if (voicePulse != null) {
            voicePulse.cancel();
            voicePulse = null;
        }
        if (voicePulseView != null) {
            voicePulseView.setAlpha(1f);
            voicePulseView = null;
        }
        if (voiceSheet != null) {
            try { voiceSheet.dialog.dismiss(); } catch (Exception ignored) {}
            voiceSheet = null;
        }
        voiceTimerText = null;
        voiceStatusText = null;
        voicePartialText = null;
    }

    /** "Tap to stop" on the recording sheet. Listening: finalise the
     * recogniser so onResults fires with what was heard. Recording:
     * stop the recorder and show the confirm sheet. */
    private void stopVoiceCapture() {
        if (voiceCaptureMode == VOICE_LISTENING) {
            if (speechRecognizer != null) {
                try { speechRecognizer.stopListening(); }
                catch (Exception e) { destroySpeechRecognizer(); }
            } else {
                dismissVoiceRecordingSheet();
                voiceCaptureMode = VOICE_IDLE;
            }
        } else if (voiceCaptureMode == VOICE_RECORDING) {
            stopAudioRecording();
        }
    }

    /** Cancel on the recording sheet: abort the capture and throw the
     * partial recording away (mission + audio file both go). */
    private void cancelVoiceCapture() {
        if (voiceCaptureMode == VOICE_LISTENING) {
            destroySpeechRecognizer();
            dismissVoiceRecordingSheet();
            voiceCaptureMode = VOICE_IDLE;
        } else if (voiceCaptureMode == VOICE_RECORDING) {
            try { voiceRecorder.stop(); } catch (Exception ignored) {}
            releaseVoiceRecorder();
            dismissVoiceRecordingSheet();
            voiceCaptureMode = VOICE_IDLE;
            if (voiceRecordingMission != null) {
                store.delete(voiceRecordingMission.id,
                        "cancelled", "aman", null);
                deleteVoiceAudioFile(voiceRecordingMission.id);
                voiceRecordingMission = null;
                voiceRecordingPath = null;
                refreshContent();
            }
        }
    }

    /** "Didn't catch that" sheet: plain words + a retry button. */
    private void showVoiceNoMatchSheet() {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;
        TextView title = new TextView(this);
        title.setText(R.string.voice_no_match);
        title.setTextColor(UiKit.INK);
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);
        Button retry = UiKit.primaryButton(this,
                getString(R.string.voice_try_again));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(20);
        retry.setLayoutParams(rLp);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sheet.dialog.dismiss();
                startVoiceCapture();
            }
        });
        form.addView(retry);
        Button cancel = UiKit.secondaryButton(this,
                getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cxlp.topMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sheet.dialog.dismiss(); }
        });
        form.addView(cancel);
        sheet.show();
    }

    /** Generic voice-failure sheet: plain message + Try again. */
    private void showVoiceErrorSheet(String message) {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;
        TextView title = new TextView(this);
        title.setText(message);
        title.setTextColor(UiKit.INK);
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);
        Button retry = UiKit.primaryButton(this,
                getString(R.string.voice_try_again));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(20);
        retry.setLayoutParams(rLp);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sheet.dialog.dismiss();
                startVoiceCapture();
            }
        });
        form.addView(retry);
        Button cancel = UiKit.secondaryButton(this,
                getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cxlp.topMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sheet.dialog.dismiss(); }
        });
        form.addView(cancel);
        sheet.show();
    }

    /** Mic permission denied: plain sheet saying what is missing,
     * with a button straight to the app's Settings page. */
    private void showMicDeniedSheet() {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;
        TextView title = new TextView(this);
        title.setText(R.string.voice_mic_denied_title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);
        TextView msg = new TextView(this);
        msg.setText(R.string.voice_mic_denied_msg);
        msg.setTextColor(UiKit.MUTED);
        msg.setTextSize(15);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = dp(12);
        msg.setLayoutParams(mLp);
        form.addView(msg);
        Button settings = UiKit.primaryButton(this,
                getString(R.string.voice_open_settings));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(20);
        settings.setLayoutParams(sLp);
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sheet.dialog.dismiss();
                Intent i = new Intent(
                        android.provider.Settings
                                .ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.parse("package:" + getPackageName()));
                try { startActivity(i); } catch (Exception ignored) {}
            }
        });
        form.addView(settings);
        Button notNow = UiKit.secondaryButton(this,
                getString(R.string.voice_not_now));
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(8);
        notNow.setLayoutParams(nLp);
        notNow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sheet.dialog.dismiss(); }
        });
        form.addView(notNow);
        sheet.show();
    }

    /** Confirm sheet for a recognised transcript: editable text,
     * list chips (default Personal), "Add (no due time)" /
     * "Add with time" (reuses pickTimeThenDate). */
    private void showVoiceConfirmSheet(final String transcript,
                                       final long elapsedSec) {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;

        TextView title = new TextView(this);
        title.setText(R.string.voice_confirm_title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(22);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);

        // v0.6.1: how long the listen took — part of the confirmation.
        TextView heard = new TextView(this);
        heard.setText(getString(R.string.voice_heard_in,
                VoiceNotes.formatDuration(elapsedSec)));
        heard.setTextColor(UiKit.MUTED);
        heard.setTextSize(13);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(4);
        heard.setLayoutParams(hLp);
        form.addView(heard);

        final EditText input = new EditText(this);
        input.setText(transcript);
        input.setHint(R.string.voice_transcript_hint);
        input.setTextColor(UiKit.INK);
        input.setMinLines(2);
        input.setBackground(UiKit.roundedBg(
                Color.parseColor("#F4F5F8"), 10, this));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = dp(12);
        input.setLayoutParams(inLp);
        form.addView(input);

        TextView listLabel = smallLabel(getString(R.string.list_label));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        listLp.topMargin = dp(14);
        listLp.bottomMargin = dp(6);
        listLabel.setLayoutParams(listLp);
        form.addView(listLabel);

        final String[] chosenList = new String[]{"Personal"};
        form.addView(listChipsRow(chosenList));

        Button addNoTime = UiKit.primaryButton(this,
                getString(R.string.voice_add_no_time));
        LinearLayout.LayoutParams noLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        noLp.topMargin = dp(16);
        addNoTime.setLayoutParams(noLp);
        addNoTime.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String text = input.getText().toString().trim();
                if (text.isEmpty()) {
                    Toast.makeText(MainActivity.this,
                            "Name the mission first",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Mission m = new Mission(store.nextId(), text, 0);
                m.list = chosenList[0];
                store.save(m, "created", "aman", null);
                recordVoiceNoteEvent(m.id, text, elapsedSec);
                ActivityLog.log(MainActivity.this,
                        "Added by voice (no deadline): '" + text + "'");
                sheet.dialog.dismiss();
                refreshContent();
                Toast.makeText(MainActivity.this,
                        "Mission added to " + chosenList[0],
                        Toast.LENGTH_SHORT).show();
            }
        });
        form.addView(addNoTime);

        Button addWithTime = UiKit.secondaryButton(this,
                getString(R.string.voice_add_with_time));
        LinearLayout.LayoutParams wtLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        wtLp.topMargin = dp(8);
        addWithTime.setLayoutParams(wtLp);
        addWithTime.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String text = input.getText().toString().trim();
                if (text.isEmpty()) {
                    Toast.makeText(MainActivity.this,
                            "Name the mission first",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                pendingVoiceTranscript = text;
                pendingVoiceDurationSec = elapsedSec;
                sheet.dialog.dismiss();
                pickTimeThenDate(text, chosenList[0], "", null);
            }
        });
        form.addView(addWithTime);

        // v0.6.1: Re-record — throw this transcript away and listen again.
        Button rerecord = UiKit.secondaryButton(this,
                getString(R.string.voice_rerecord));
        LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rrLp.topMargin = dp(8);
        rerecord.setLayoutParams(rrLp);
        rerecord.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sheet.dialog.dismiss();
                startVoiceCapture();
            }
        });
        form.addView(rerecord);

        sheet.show();
    }

    /** Outbox event for a voice-captured mission: the transcript is
     * the payload; the mission itself is created via MissionStore. */
    private void recordVoiceNoteEvent(long missionId, String transcript,
                                      long durationSec) {
        Outbox.record(this, missionId, "voice_note", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pair(VoiceNotes.PAYLOAD_TRANSCRIPT,
                                transcript),
                        OutboxPolicy.pair(VoiceNotes.PAYLOAD_SOURCE, "voice"),
                        OutboxPolicy.pairLong(
                                VoiceNotes.PAYLOAD_DURATION_SEC, durationSec)));
    }

    /** MediaRecorder fallback: the mission is created first (title
     * "Voice note", no deadline) so the audio file is named after
     * its id; the recording sheet (timer + Tap to stop) is the
     * feedback while it runs. statusNote overrides the status line
     * — used when speech recognition failed, so the user is told in
     * plain words why audio is recording instead. */
    private void startAudioFallbackRecording(String statusNote) {
        voiceFallbackTried = true;
        try {
            Mission m = new Mission(store.nextId(),
                    getString(R.string.voice_note_title), 0);
            m.list = "Personal";
            store.save(m, "created", "aman", null);
            File dir = new File(getFilesDir(), VoiceNotes.VOICE_DIR);
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, VoiceNotes.audioFileName(m.id));
            voiceRecordingPath = out.getAbsolutePath();
            voiceRecordingMission = m;
            MediaRecorder rec = new MediaRecorder();
            rec.setAudioSource(MediaRecorder.AudioSource.MIC);
            rec.setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP);
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB);
            rec.setOutputFile(voiceRecordingPath);
            rec.prepare();
            rec.start();
            voiceRecorder = rec;
            voiceCaptureMode = VOICE_RECORDING;
            voiceCaptureStartMillis = SystemClock.elapsedRealtime();
            voiceAccumulatedSec = 0;
            voicePaused = false;
            showVoiceRecordingSheet(statusNote != null ? statusNote
                    : getString(R.string.voice_recording_status));
            ActivityLog.log(this,
                    "Voice note recording: mission " + m.id);
            refreshContent();
        } catch (Exception e) {
            releaseVoiceRecorder();
            voiceRecordingMission = null;
            voiceRecordingPath = null;
            voiceCaptureMode = VOICE_IDLE;
            showVoiceErrorSheet(getString(R.string.voice_record_failed));
        }
    }

    /** Stop the audio recording and show the confirm sheet: duration
     * + Play back + Re-record / Delete / Save. Nothing is queued
     * until the user taps Save — the vague "saved, Anton will listen
     * when sync lands" toast is gone (v0.6.1). */
    private void stopAudioRecording() {
        if (voiceRecorder == null) return;
        long durationSec = VoiceSession.elapsedSeconds(
                voiceAccumulatedSec, voiceCaptureStartMillis,
                SystemClock.elapsedRealtime());
        try { voiceRecorder.stop(); } catch (Exception ignored) {}
        releaseVoiceRecorder();
        dismissVoiceRecordingSheet();
        voiceCaptureMode = VOICE_IDLE;
        voicePaused = false;
        voiceAccumulatedSec = 0;
        final Mission m = voiceRecordingMission;
        final String path = voiceRecordingPath;
        voiceRecordingMission = null;
        voiceRecordingPath = null;
        if (m != null && path != null) {
            showVoiceAudioConfirmSheet(m, path, durationSec);
        }
        refreshContent();
    }

    /** Long-form recording (v0.8 §5): straight to MediaRecorder,
     * no SpeechRecognizer — it never ends on a speech pause. Tap
     * to start, explicit stop, pause/resume, 10-minute cap. */
    private void startLongFormRecording() {
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.RECORD_AUDIO},
                    REQ_RECORD_AUDIO);
            return;
        }
        startAudioFallbackRecording(
                "Long recording — speak as long as you need, tap Stop when done");
    }

    /** Pause the MediaRecorder (API 24+, minSdk 26). The elapsed
     * time freezes — pauses never count toward the recording. */
    private void pauseVoiceRecording() {
        if (voiceRecorder == null || voiceCaptureMode != VOICE_RECORDING
                || voicePaused) return;
        try {
            voiceRecorder.pause();
            voiceAccumulatedSec = VoiceSession.elapsedSeconds(
                    voiceAccumulatedSec, voiceCaptureStartMillis,
                    SystemClock.elapsedRealtime());
            voiceCaptureStartMillis = 0;
            voicePaused = true;
            voiceTimerHandler.removeCallbacks(voiceTimerTick);
            if (voicePulse != null) voicePulse.pause();
        } catch (Exception e) {
            Toast.makeText(this, "Pause failed: " + e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Resume after a pause. */
    private void resumeVoiceRecording() {
        if (voiceRecorder == null || voiceCaptureMode != VOICE_RECORDING
                || !voicePaused) return;
        try {
            voiceRecorder.resume();
            voiceCaptureStartMillis = SystemClock.elapsedRealtime();
            voicePaused = false;
            voiceTimerHandler.post(voiceTimerTick);
            if (voicePulse != null) voicePulse.resume();
        } catch (Exception e) {
            Toast.makeText(this, "Resume failed: " + e.getMessage(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Upload the recorded bytes to POST /voice (v0.8 §5) on a
     * background thread. The local file is kept until Anton's ack
     * arrives via /sync (delete-on-ack) — send alone never deletes
     * it. Returns nothing; the result is logged + toasted. */
    private void uploadVoiceBytes(final String eventId, final long missionId,
                                  final String audioPath,
                                  final long durationSec) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.io.File f = new java.io.File(audioPath);
                    byte[] bytes = new byte[(int) f.length()];
                    java.io.FileInputStream in =
                            new java.io.FileInputStream(f);
                    try {
                        int read = 0;
                        int n;
                        while (read < bytes.length
                                && (n = in.read(bytes, read,
                                        bytes.length - read)) > 0) {
                            read += n;
                        }
                    } finally {
                        in.close();
                    }
                    final boolean ok = WorkerSyncClient.uploadVoice(
                            MainActivity.this, eventId, missionId,
                            durationSec, bytes);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this,
                                    ok ? "Voice note uploaded — waiting for Anton"
                                            : "Voice note saved locally — will upload when sync lands",
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                    ActivityLog.log(MainActivity.this,
                            "Voice upload " + (ok ? "ok" : "queued")
                                    + ": " + eventId);
                } catch (Exception e) {
                    android.util.Log.w("MainActivity",
                            "voice upload failed: " + e);
                }
            }
        }).start();
    }

    /** Confirm sheet for a recorded audio note: duration, Play back,
     * Save (queues the voice_note event), Re-record, Delete. */
    private void showVoiceAudioConfirmSheet(final Mission m,
                                            final String audioPath,
                                            final long durationSec) {
        final Sheet sheet = newLightSheet();
        LinearLayout form = sheet.body;

        TextView title = new TextView(this);
        title.setText(R.string.voice_confirm_title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(22);
        title.setTypeface(null, Typeface.BOLD);
        form.addView(title);

        TextView meta = new TextView(this);
        meta.setText(VoiceNotes.formatDuration(durationSec)
                + " · " + getString(R.string.voice_audio_only));
        meta.setTextColor(UiKit.MUTED);
        meta.setTextSize(14);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(6);
        meta.setLayoutParams(metaLp);
        form.addView(meta);

        final GlyphView playGlyph = new GlyphView(this);
        playGlyph.setGlyph(GlyphView.PLAY);
        playGlyph.setColor(UiKit.ACCENT);
        final TextView playLabel = new TextView(this);
        playLabel.setText(R.string.voice_play);
        playLabel.setTextColor(UiKit.INK);
        playLabel.setTextSize(16);
        // A Button cannot hold child views, so the play control is a
        // bordered row (same look as a secondary button) with the
        // glyph + label inside.
        LinearLayout play = new LinearLayout(this);
        play.setOrientation(LinearLayout.HORIZONTAL);
        play.setGravity(Gravity.CENTER);
        play.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        play.setPadding(dp(12), dp(12), dp(12), dp(12));
        play.addView(playGlyph, new LinearLayout.LayoutParams(
                dp(22), dp(22)));
        LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        plLp.leftMargin = dp(8);
        playLabel.setLayoutParams(plLp);
        play.addView(playLabel);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        playLp.topMargin = dp(16);
        play.setLayoutParams(playLp);
        play.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleVoicePlayback(m, audioPath, playGlyph, playLabel);
            }
        });
        form.addView(play);

        Button save = UiKit.primaryButton(this,
                getString(R.string.voice_save_note));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        saveLp.topMargin = dp(12);
        save.setLayoutParams(saveLp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopVoicePlayback();
                // v0.6.1 delete-on-ack: the event carries the file
                // path + duration + delete_on_ack=true. The file is
                // deleted ONLY when Anton's ack lands (M4) — never
                // on send alone. v0.8: the bytes are ALSO uploaded
                // to POST /voice with the event id (idempotency key)
                // — the file is the local copy, not the delivery.
                String eventId = Outbox.record(MainActivity.this, m.id,
                        "voice_note", "aman",
                        OutboxPolicy.obj(
                                OutboxPolicy.pair(
                                        VoiceNotes.PAYLOAD_AUDIO_FILE,
                                        audioPath),
                                OutboxPolicy.pair(
                                        VoiceNotes.PAYLOAD_TRANSCRIPT, ""),
                                OutboxPolicy.pairLong(
                                        VoiceNotes.PAYLOAD_DURATION_SEC,
                                        durationSec),
                                OutboxPolicy.pairBool(
                                        VoiceNotes.PAYLOAD_DELETE_ON_ACK,
                                        true)));
                uploadVoiceBytes(eventId, m.id, audioPath, durationSec);
                ActivityLog.log(MainActivity.this,
                        "Voice note saved: mission " + m.id
                                + " (" + durationSec + "s)");
                sheet.dialog.dismiss();
                refreshContent();
                Toast.makeText(MainActivity.this,
                        R.string.voice_saved_short,
                        Toast.LENGTH_SHORT).show();
            }
        });
        form.addView(save);

        Button rerecord = UiKit.secondaryButton(this,
                getString(R.string.voice_rerecord));
        LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rrLp.topMargin = dp(8);
        rerecord.setLayoutParams(rrLp);
        rerecord.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopVoicePlayback();
                deleteVoiceAudioFile(m.id);
                store.delete(m.id, "cancelled", "aman", null);
                sheet.dialog.dismiss();
                refreshContent();
                startVoiceCapture();
            }
        });
        form.addView(rerecord);

        Button delete = UiKit.secondaryButton(this,
                getString(R.string.voice_delete_note));
        delete.setTextColor(UiKit.RED);
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        delLp.topMargin = dp(8);
        delete.setLayoutParams(delLp);
        delete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stopVoicePlayback();
                deleteVoiceAudioFile(m.id);
                store.delete(m.id, "cancelled", "aman", null);
                sheet.dialog.dismiss();
                refreshContent();
            }
        });
        form.addView(delete);

        sheet.dialog.setOnDismissListener(
                new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        stopVoicePlayback();
                    }
                });
        sheet.show();
    }

    // ---------------- voice playback + files (v0.6.1) ----------------

    /** The app-private audio file for a mission's recording. */
    private File voiceAudioFile(long missionId) {
        return new File(new File(getFilesDir(), VoiceNotes.VOICE_DIR),
                VoiceNotes.audioFileName(missionId));
    }

    /** Delete a mission's audio file, unconditionally (caller has
     * already decided it is safe: re-record, discard, or a mission
     * delete whose event is acknowledged / absent). */
    private void deleteVoiceAudioFile(long missionId) {
        try {
            File f = voiceAudioFile(missionId);
            if (f.exists()) f.delete();
        } catch (Exception ignored) {}
    }

    /** Delete a mission's audio file ONLY when it is safe: no
     * unacknowledged voice_note event references it. If Anton
     * hasn't acknowledged it yet, the file stays — it is deleted
     * when the ack lands (Outbox.deleteAcknowledgedVoiceFiles). */
    private void deleteVoiceAudioIfSafe(long missionId) {
        if (Outbox.hasUnacknowledgedVoiceNote(this, missionId)) return;
        deleteVoiceAudioFile(missionId);
    }

    /** Duration of a recording in seconds (0 when unreadable). */
    private static long audioDurationSec(String path) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(path);
            String ms = r.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) return Long.parseLong(ms) / 1000;
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
        return 0;
    }

    /** Play a voice note in-app; tap again (or tap another note's
     * play control) to stop. The glyph + label flip to STOP /
     * "Playing…" while it runs and restore on stop / completion /
     * error. One note plays at a time. */
    private void toggleVoicePlayback(final Mission m, final String path,
                                     final GlyphView glyph,
                                     final TextView label) {
        if (playingMissionId == m.id) {
            stopVoicePlayback();
            return;
        }
        stopVoicePlayback();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(path);
            mp.prepare();
            mp.setOnCompletionListener(
                    new MediaPlayer.OnCompletionListener() {
                        @Override public void onCompletion(MediaPlayer p) {
                            stopVoicePlayback();
                        }
                    });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer p,
                                                 int what, int extra) {
                    stopVoicePlayback();
                    Toast.makeText(MainActivity.this,
                            R.string.voice_could_not_play,
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
            });
            mp.start();
            voicePlayer = mp;
            playingMissionId = m.id;
            playingGlyph = glyph;
            playingLabel = label;
            playingLabelText = label.getText().toString();
            glyph.setGlyph(GlyphView.STOP);
            label.setText(R.string.voice_playing);
        } catch (Exception e) {
            Toast.makeText(this, R.string.voice_could_not_play,
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Stop any playback and restore the play control's glyph +
     * label. Safe to call when nothing is playing. */
    private void stopVoicePlayback() {
        if (voicePlayer != null) {
            try { voicePlayer.stop(); } catch (Exception ignored) {}
            try { voicePlayer.release(); } catch (Exception ignored) {}
            voicePlayer = null;
        }
        if (playingGlyph != null) {
            playingGlyph.setGlyph(GlyphView.PLAY);
            playingGlyph = null;
        }
        if (playingLabel != null) {
            if (playingLabelText != null) {
                playingLabel.setText(playingLabelText);
            } else {
                playingLabel.setText(R.string.voice_play);
            }
            playingLabel = null;
            playingLabelText = null;
        }
        playingMissionId = -1;
    }

    /** Time picker first, then date picker, then create the mission. */
    private void pickTimeThenDate(final String title, final String list,
                                  final String note, final Recurrence.Rule recRule) {
        final Calendar now = Calendar.getInstance();
        TimePickerDialog tp = new TimePickerDialog(this,
                new TimePickerDialog.OnTimeSetListener() {
                    @Override public void onTimeSet(TimePicker view, int hour, int minute) {
                        final int h = hour;
                        final int min = minute;
                        Calendar today = Calendar.getInstance();
                        DatePickerDialog dp = new DatePickerDialog(MainActivity.this,
                                new DatePickerDialog.OnDateSetListener() {
                                    @Override public void onDateSet(DatePicker view,
                                            int year, int month, int day) {
                                        Calendar due = Calendar.getInstance();
                                        due.set(year, month, day, h, min, 0);
                                        due.set(Calendar.MILLISECOND, 0);
                                        if (due.getTimeInMillis()
                                                <= System.currentTimeMillis()) {
                                            due.add(Calendar.DAY_OF_YEAR, 1);
                                        }
                                        Mission m = new Mission(store.nextId(), title,
                                                due.getTimeInMillis());
                                        m.list = list;
                                        if (!note.isEmpty()) m.details = note;
                                        // v0.7 (§4.6): the due time is
                                        // the series anchor; the
                                        // first occurrence starts here.
                                        if (recRule != null) {
                                            recRule.anchorMillis =
                                                    due.getTimeInMillis();
                                            m.recurrence =
                                                    Recurrence.serialize(recRule);
                                            m.occurrenceStartMillis =
                                                    due.getTimeInMillis();
                                            m.occurrenceIndex = 1;
                                        }
                                        store.save(m, "created", "aman", null);
                                        completePotentialConversion(m);
                                        // v0.6: a voice "Add with time"
                                        // mission carries its transcript
                                        // as a voice_note outbox event.
                                        if (pendingVoiceTranscript != null) {
                                            recordVoiceNoteEvent(m.id,
                                                    pendingVoiceTranscript,
                                                    pendingVoiceDurationSec);
                                            pendingVoiceTranscript = null;
                                            pendingVoiceDurationSec = 0;
                                        }
                                        AlarmScheduler.schedule(MainActivity.this, m);
                                        ActivityLog.log(MainActivity.this,
                                                "Added: '" + title + "' — "
                                                        + DateFormat.format(
                                                        "EEE h:mm a", m.dueMillis));
                                        refreshContent();
                                        Toast.makeText(MainActivity.this,
                                                "Mission set", Toast.LENGTH_SHORT).show();
                                    }
                                },
                                today.get(Calendar.YEAR), today.get(Calendar.MONTH),
                                today.get(Calendar.DAY_OF_MONTH));
                        dp.show();
                    }
                },
                now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE),
                DateFormat.is24HourFormat(this));
        tp.show();
    }

    // ---------------- Google Sheet sync (v0.2, read-only) ----------------

    private SharedPreferences syncPrefs() {
        return getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE);
    }

    private String currentSpreadsheetId() {
        return syncPrefs().getString(KEY_SPREADSHEET_ID,
                SheetSync.DEFAULT_SPREADSHEET_ID);
    }

    /** Sheet ids the user deleted locally: never re-import them. */
    private Set<String> removedSheetIds() {
        return new HashSet<String>(
                syncPrefs().getStringSet(KEY_REMOVED, new HashSet<String>()));
    }

    private void rememberRemovedSheetId(String sheetId) {
        Set<String> removed = removedSheetIds();
        removed.add(sheetId);
        syncPrefs().edit().putStringSet(KEY_REMOVED, removed).apply();
    }

    /** Accepts a bare spreadsheet id or a full sheets URL; returns the id. */
    private static String parseSpreadsheetId(String input) {
        String s = input == null ? "" : input.trim();
        int d = s.indexOf("/d/");
        if (d >= 0) {
            s = s.substring(d + 3);
            int end = s.length();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '/' || c == '?' || c == '#') { end = i; break; }
            }
            s = s.substring(0, end);
        }
        return s.trim();
    }

    /** Fetch the Missions tab and import new active rows. Runs the network
     * on a background thread; never crashes, never wipes local missions.
     * v0.5 M4: when the Worker path is live (URL set + first sync
     * succeeded) the CSV path is permanently disabled — missions and
     * potentials come from the Worker instead. Until then the legacy
     * CSV read runs exactly as before, plus the Potential tab CSV
     * seeds the inbox (dedup by sourceRef). */
    private void runSync(final boolean silent) {
        // Worker-live path: no CSV at all, ever again.
        if (WorkerSyncClient.isLive(this)) {
            new Thread(new Runnable() {
                @Override public void run() {
                    int importedMissions = pullMissionsFromWorker();
                    int seeded = WorkerSyncClient.pullPotentials(MainActivity.this);
                    final int fM = importedMissions;
                    final int fS = seeded;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            refreshContent();
                            if (fM > 0 || fS > 0) {
                                Toast.makeText(MainActivity.this,
                                        "Worker sync: " + fM + " mission(s), "
                                                + fS + " potential(s)",
                                        Toast.LENGTH_SHORT).show();
                            }
                            Diagnostics.recordSync(MainActivity.this,
                                    "Worker: " + fM + " mission(s), "
                                            + fS + " potential(s)");
                        }
                    });
                }
            }).start();
            return;
        }
        final String sheetId = currentSpreadsheetId();
        new Thread(new Runnable() {
            @Override public void run() {
                String error = null;
                int imported = 0;
                int seededPotentials = 0;
                try {
                    String csv = SheetSync.fetchCsv(sheetId);
                    List<SheetSync.SheetMission> rows = SheetSync.parseCsv(csv);
                    Set<String> removed = removedSheetIds();
                    for (SheetSync.SheetMission sm : rows) {
                        if (store.loadBySheetId(sm.missionId) != null) continue;
                        if (removed.contains(sm.missionId)) continue;
                        Mission m = new Mission(store.nextId(), sm.title, sm.dueMillis);
                        m.sheetId = sm.missionId;
                        m.list = sm.list;
                        m.details = sm.details;
                        // v0.8.1: save with NO outbox event. The mission
                        // already exists at the source (sheet / Worker);
                        // recording a `created` echo here re-uploads a
                        // null-payload event that lands in the Worker's
                        // read model as an empty-title row, which the
                        // next pull then imports as a blank mission.
                        store.save(m);
                        // No-op for no-deadline missions (due == 0).
                        AlarmScheduler.schedule(MainActivity.this, m);
                        imported++;
                    }
                    // Potential tab CSV: seed the inbox (dedup by
                    // sourceRef — a dismissed potential is never
                    // re-created). A missing tab (pre-M4 sheet) is
                    // not an error.
                    try {
                        String potCsv = SheetSync.fetchCsvTab(sheetId,
                                SheetSync.POTENTIAL_TAB);
                        List<SheetSync.SheetPotential> pots =
                                SheetSync.parsePotentialCsv(potCsv);
                        List<Potential> toSeed = new ArrayList<Potential>();
                        for (SheetSync.SheetPotential sp : pots) {
                            toSeed.add(SheetSync.toPotential(sp));
                        }
                        seededPotentials = potentialStore.seedAll(toSeed);
                    } catch (Exception potEx) {
                        // No Potential tab yet (or fetch failed): the
                        // missions sync above still counts. Log only.
                        ActivityLog.log(MainActivity.this,
                                "Potential seed skipped: " + potEx.getMessage());
                    }
                } catch (Exception e) {
                    error = e.getMessage();
                }
                final int fImported = imported;
                final int fSeeded = seededPotentials;
                final String fError = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        refreshContent();
                        if (fError != null) {
                            syncStatus.setText(getString(R.string.sync_failed, fError));
                            syncStatus.setVisibility(View.VISIBLE);
                            Diagnostics.recordSync(MainActivity.this,
                                    "Failed: " + fError);
                            ActivityLog.log(MainActivity.this,
                                    "Sheet sync failed: " + fError);
                        } else if (fImported > 0) {
                            // v0.6: the import note is a transient Toast,
                            // not a persistent line — the syncStatus line
                            // is kept only for sync failures.
                            syncStatus.setVisibility(View.GONE);
                            String msg = getString(R.string.sync_imported, fImported);
                            if (fSeeded > 0) {
                                msg += " " + getString(
                                        R.string.sync_potentials_seeded, fSeeded);
                            }
                            Toast.makeText(MainActivity.this, msg,
                                    Toast.LENGTH_SHORT).show();
                            Diagnostics.recordSync(MainActivity.this,
                                    fImported + " new mission(s)"
                                            + (fSeeded > 0
                                                    ? ", " + fSeeded
                                                    + " potential(s) seeded" : ""));
                            ActivityLog.log(MainActivity.this,
                                    "Sheet sync: " + fImported + " new mission(s)"
                                            + (fSeeded > 0
                                                    ? ", " + fSeeded
                                                    + " potential(s) seeded" : ""));
                        } else {
                            syncStatus.setVisibility(View.GONE);
                            if (!silent) {
                                Toast.makeText(MainActivity.this,
                                        R.string.sync_uptodate,
                                        Toast.LENGTH_SHORT).show();
                            }
                            Diagnostics.recordSync(MainActivity.this,
                                    "Up to date — no new missions");
                        }
                    }
                });
            }
        }).start();
    }

    /** Worker-live mission pull: GET /missions returns the derived
     * read-model; new rows import exactly like the legacy CSV path
     * (dedup by sheet mission_id, alarms scheduled). Returns the
     * imported count, or 0 on failure (never throws). */
    private int pullMissionsFromWorker() {
        try {
            List<WorkerSyncClient.WorkerMission> rows =
                    WorkerSyncClient.pullMissions(this);
            int imported = 0;
            Set<String> removed = removedSheetIds();
            for (WorkerSyncClient.WorkerMission wm : rows) {
                if (store.loadBySheetId(wm.missionId) != null) continue;
                if (removed.contains(wm.missionId)) continue;
                Mission m = new Mission(store.nextId(), wm.title, wm.dueMillis);
                m.sheetId = wm.missionId;
                m.list = wm.list;
                m.details = wm.notes;
                // v0.8.1: save with NO outbox event (see the CSV import
                // above — an import is not a new fact to upload; the
                // `created` echo it used to record came back from the
                // Worker as an empty-title row and duplicated as a
                // blank mission on the next pull).
                store.save(m);
                AlarmScheduler.schedule(this, m);
                imported++;
            }
            return imported;
        } catch (Exception e) {
            ActivityLog.log(this, "Worker mission pull failed: " + e.getMessage());
            return 0;
        }
    }

    /** Dialog to point the app at a different spreadsheet (id or URL). */
    private void showSheetSettings() {
        final EditText input = new EditText(this);
        input.setText(currentSpreadsheetId());
        input.setTextColor(UiKit.INK);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new AlertDialog.Builder(this)
                .setTitle(R.string.sheet_settings)
                .setMessage(R.string.sheet_settings_hint)
                .setView(input)
                .setPositiveButton(R.string.save,
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                String id = parseSpreadsheetId(
                                        input.getText().toString());
                                if (id.isEmpty()) {
                                    Toast.makeText(MainActivity.this,
                                            "That does not look like a sheet id",
                                            Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                syncPrefs().edit()
                                        .putString(KEY_SPREADSHEET_ID, id).apply();
                                runSync(false);
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------- helpers ----------------

    private boolean notificationsGranted() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Display name for a list value: capitalised, "Shared" for the
     * "Shared with Partner" list. Null when there is no list. */
    private static String displayList(String list) {
        if (list == null || list.trim().isEmpty()) return null;
        String s = list.trim();
        if (s.equalsIgnoreCase("Shared with Partner")) return "Shared";
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }

    private static long startOfToday() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static boolean isToday(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        Calendar now = Calendar.getInstance();
        return c.get(Calendar.YEAR) == now.get(Calendar.YEAR)
                && c.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR);
    }

    private static boolean isTomorrow(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        return c.get(Calendar.YEAR) == tomorrow.get(Calendar.YEAR)
                && c.get(Calendar.DAY_OF_YEAR) == tomorrow.get(Calendar.DAY_OF_YEAR);
    }

    private int dp(int v) {
        return UiKit.dp(this, v);
    }
}
