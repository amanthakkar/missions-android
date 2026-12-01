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
    private static final int TAB_CALENDAR = 1;
    private static final int TAB_PROFILE = 2;
    private static final int TAB_POTENTIAL = 3;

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
    private int currentTab = TAB_LISTS;
    private String filter = "All";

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
                voiceTimerText.setText(VoiceNotes.formatDuration(
                        (SystemClock.elapsedRealtime()
                                - voiceCaptureStartMillis) / 1000));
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
        addTabButton(tabBar, R.string.tab_lists, TAB_LISTS, GlyphView.LIST);
        addTabButton(tabBar, R.string.tab_calendar, TAB_CALENDAR, GlyphView.CALENDAR);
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

        showTab(TAB_LISTS);
        runSync(true); // auto-sync from the Sheet on open (quiet on success)

        // v0.7: register the FCM push token on app start (background
        // thread, never blocks). Delivers it to the Worker so Anton
        // can push new/updated missions later; a failed fetch is
        // retried on the next start and shown in Diagnostics.
        Fcm.registerToken(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        reopenPendingPopup();
    }

    /**
     * A popup fired but was never answered (e.g. Home swipe, app
     * killed): bring the oldest one straight back (FIFO order). The
     * pending flag is cleared by the popup's action.
     */
    private boolean reopenPendingPopup() {
        for (int tries = 0; tries < 5; tries++) {
            PendingQueue.Entry e = PendingQueue.peek(this);
            if (e == null) return false;
            Mission m = store.loadById(e.missionId);
            if (m == null || m.done
                    || (e.doingCheck && !Doing.isInDoingMode(m.doingUntilMillis))) {
                PendingQueue.remove(this, e.missionId);
                continue;
            }
            Intent i = new Intent(this, OverlayActivity.class);
            i.putExtra(AlarmScheduler.EXTRA_MISSION_ID, m.id);
            if (e.doingCheck) {
                i.putExtra(AlarmScheduler.EXTRA_DOING_CHECK, true);
            }
            startActivity(i);
            return true;
        }
        return false;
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
        if (currentTab == TAB_LISTS) {
            buildHeader();
            buildListsContent();
        } else if (currentTab == TAB_CALENDAR) {
            headerArea.removeAllViews();
            buildCalendarContent();
        } else if (currentTab == TAB_POTENTIAL) {
            headerArea.removeAllViews();
            buildPotentialContent();
        } else {
            headerArea.removeAllViews();
            buildProfileContent();
        }
        if (tabBar != null) updateTabStyles(tabBar);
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
            if (!potentialShowDismissed && !p.isPending()) continue;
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
                getString(R.string.failed_threshold_note));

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
                        this, m, "user", null);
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
            store.save(m, "done", "user", null);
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
            store.save(m, "reopened", "user", null);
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
        store.save(m, "reopened", "user", null);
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
                                store.delete(m.id, "cancelled", "user", null);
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
                    store.save(m, "created", "user", null);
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
                        "cancelled", "user", null);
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
                store.save(m, "created", "user", null);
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
        Outbox.record(this, missionId, "voice_note", "user",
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
            store.save(m, "created", "user", null);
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
        long durationSec = (SystemClock.elapsedRealtime()
                - voiceCaptureStartMillis) / 1000;
        try { voiceRecorder.stop(); } catch (Exception ignored) {}
        releaseVoiceRecorder();
        dismissVoiceRecordingSheet();
        voiceCaptureMode = VOICE_IDLE;
        final Mission m = voiceRecordingMission;
        final String path = voiceRecordingPath;
        voiceRecordingMission = null;
        voiceRecordingPath = null;
        if (m != null && path != null) {
            showVoiceAudioConfirmSheet(m, path, durationSec);
        }
        refreshContent();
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
                // on send alone.
                Outbox.record(MainActivity.this, m.id, "voice_note", "user",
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
                store.delete(m.id, "cancelled", "user", null);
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
                store.delete(m.id, "cancelled", "user", null);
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
                                        store.save(m, "created", "user", null);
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
                        store.save(m, "created", "sheet-edit", null);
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
                store.save(m, "created", "sheet-edit", null);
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
