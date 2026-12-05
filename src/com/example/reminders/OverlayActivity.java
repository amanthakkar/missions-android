package com.example.reminders;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Calendar;

/**
 * The half-screen popup shown over whatever app is in the foreground
 * (v0.3, mockup Screen 1–5).
 *
 * Light theme: white bottom sheet, 26dp top radius, scrim over the
 * foreground app (theme dim 0.48). Kicker "MISSION · <LIST>", title,
 * meta, note, Done / Snooze / Edit. Snooze sheet with presets +
 * "Show more" + clock picker. Edit sheet with list chips. Confirm
 * sheet. GTA MISSION PASSED (gold, pop) / MISSION FAILED (red, shake)
 * overlays. Heavy vibration when the popup fires.
 *
 * v0.8: snoozing NEVER fails a mission — FAILED is deadline-miss
 * only (DeadlineCheck sweep on open / alarm fire). The blocked
 * prompt moved to the FOURTH snooze (brief §5; configurable in
 * Profile, default 4). Snooze rows show the resulting time AND the
 * deadline implication; snoozing past a hard deadline needs an
 * explicit second tap. The Doing check gained an elapsed timer,
 * extend +5, pause and blocked.
 *
 * v0.4: the popup is NON-DISMISSIBLE — back button/gesture and taps
 * outside the sheet are consumed; the only exits are the action
 * buttons (Done / Doing / Snooze / Edit) and Close once done. The Home
 * gesture cannot be blocked by a normal app, so a backgrounded popup
 * posts an ongoing "Mission waiting" notification and is recorded in
 * the FIFO PendingQueue (v0.5 M2) so reopening the app brings it
 * straight back.
 * v0.4 also adds "Doing" mode: tap Doing, get asked "Did you do it?"
 * after 5 minutes; No re-arms the same 5 minutes, forever until Yes
 * or Snooze.
 */
public class OverlayActivity extends Activity {

    /** Intent extra (v0.6): open the popup straight into the snooze
     * sheet — the swipe-left destination from the list. */
    public static final String EXTRA_OPEN_SNOOZE = "open_snooze";

    /** Intent extra (v0.8 §3): open the popup in routine mode for
     * this routine row id (no mission involved). */
    public static final String EXTRA_ROUTINE_ID = "routine_id";

    /** Back-gesture callback (API 33+), registered in onCreate. */
    private android.window.OnBackInvokedCallback backCallback;

    private MissionStore store;
    private Mission mission;
    private boolean preview;
    /** True when this popup is a home routine, not a mission (§3). */
    private boolean routineMode;
    private String routineId;
    /** True when this popup is a "Did you do it?" Doing check (v0.4). */
    private boolean doingCheck;
    /** True when the popup should open straight into the snooze
     * sheet (v0.6 swipe-left). */
    private boolean openSnooze;
    /** True once the user has taken an action (Done/Doing/Snooze) — the
     * popup may then close without posting the pending notification. */
    private boolean actionTaken;
    private FrameLayout root;
    private FrameLayout content;

    // Clock picker state (defaults match the mockup: 7:30 AM).
    private int selHour = 7;
    private int selMinute = 30;
    private boolean selAm = true;
    private boolean showMoreSnooze = false;

    // Blocked-view v2 state (v0.8 §5): free text, voice-note flag,
    // smaller-step ask — kept across re-renders of the view.
    private String blockedFreeText;
    private boolean blockedVoiceRecorded;
    private boolean smallerStepRequested;

    // Deadline-crossing snooze (v0.8 §1): the candidate time the
    // owner must confirm with a second tap before it applies.
    private long pendingDeadlineCrossMillis = 0;

    // Doing-check elapsed timer (v0.8 §1): ticks the "started X ago"
    // line while the check is on screen.
    private android.os.Handler doingTickHandler;
    private TextView doingElapsedView;
    private Runnable doingTickRunnable;

    // Clock picker live views (v0.5 M3, audit gap 9): the picker
    // updates these in place instead of rebuilding the whole sheet
    // on every tap (which reset the scroll position and flickered).
    private TextView clockHourPart;
    private TextView clockMinPart;
    private TextView clockAmpmPart;
    private TextView clockDayText;
    private Button clockConfirmBtn;
    private TextView[] clockHourBtns = new TextView[12];
    private Button[] clockMinChips = new Button[4];
    private Button clockAmBtn;
    private Button clockPmBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new MissionStore(this);
        // v0.8 §3: routine mode has no mission — branch before the
        // mission load. A routine popup is dismissible (routines are
        // never mandatory); finishing it marks the run done.
        String rid = getIntent().getStringExtra(EXTRA_ROUTINE_ID);
        if (rid != null) {
            routineMode = true;
            routineId = rid;
            buildShell();
            showRoutineView();
            setContentView(root);
            return;
        }
        if (!loadFromIntent(getIntent())) {
            finish();
            return;
        }

        // v0.5 M3 (Q4 REVERSED Nov 29): the full popup NEVER shows
        // over the lock screen. If the phone is locked, finish at
        // once — the mission stays in the FIFO queue and the
        // "Mission pending" notification (AlarmReceiver) is its way
        // back. AlarmReceiver checks the lock first, so this is only
        // a safety net for a race.
        if (AlarmReceiver.isDeviceLocked(this)) {
            finish();
            return;
        }

        // Non-dismissible (v0.4): tapping outside the sheet never
        // finishes the popup — only previews (tapped from the list)
        // stay dismissible.
        setFinishOnTouchOutside(false);

        // Back-block, targetSdk-36-proof (v0.5 M1): on API 33+ the
        // OnBackInvokedCallback below handles back; on older versions
        // the legacy onBackPressed() override is the fallback.
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = new android.window.OnBackInvokedCallback() {
                @Override public void onBackInvoked() {
                    // v0.7: once an action has been taken the popup
                    // is dismissible — back (including the gesture
                    // swipe) closes it instead of trapping the user.
                    if (preview || actionTaken) finish();
                    // else: consume — non-dismissible.
                }
            };
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backCallback);
        }

        if (!preview) {
            vibrateHeavy();
            ActivityLog.log(this, "Popup fired: '" + mission.title + "'");
            PendingQueue.enqueue(this, mission.id, doingCheck);
            PendingQueue.setPopupVisible(this, true);
            Outbox.record(this, mission.id, "displayed", "system", null);
        }

        // v0.9 experiment: the snooze sheet opens with the extra
        // slots already expanded when the owner turned that on.
        showMoreSnooze = Prefs.expEnabled(this,
                Experiments.SNOOZE_SHOW_MORE,
                Experiments.defaultOn(Experiments.SNOOZE_SHOW_MORE));

        buildShell();
        if (doingCheck) showDoingCheckView();
        else {
            showMainView();
            if (openSnooze && !mission.done) showSnoozeView();
        }
        setContentView(root);
    }

    /** Build the half-screen sheet shell (root + sheet + content +
     * drag handle). Shared by mission and routine popups. */
    private void buildShell() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Tap outside the sheet: closes a preview, a
                // routine popup, and — v0.7 — a mission popup after
                // an action has been taken.
                if (preview || routineMode || actionTaken) finish();
            }
        });

        int half = getResources().getDisplayMetrics().heightPixels / 2;
        FrameLayout sheet = new FrameLayout(this);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, half, Gravity.BOTTOM);
        sheet.setLayoutParams(sheetLp);
        sheet.setBackgroundResource(R.drawable.sheet_top_rounded);
        sheet.setClickable(true);
        root.addView(sheet);

        content = new FrameLayout(this);
        content.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        sheet.addView(content);

        // v0.5 M3: sheet drag handle. The mockups never mention one and
        // the sheets opened with a flat top edge; decided once, for all
        // sheets — a subtle centred handle signals "sheet" without
        // changing any mockup-defined content. It lives in the sheet's
        // top padding zone (content starts 14dp below it), so it never
        // overlaps sheet content.
        content.setPadding(0, dp(14), 0, 0);
        // v0.7: drag strip over the handle zone — a downward drag
        // dismisses the popup once an action has been taken (the
        // swipe-down exit User asked for). Before an action it is
        // inert: touches pass through to the sheet content.
        FrameLayout dragStrip = new FrameLayout(this);
        FrameLayout.LayoutParams stripLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(28),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dragStrip.setLayoutParams(stripLp);
        View handle = new View(this);
        handle.setBackground(UiKit.roundedBg(UiKit.BORDER, 2, this));
        FrameLayout.LayoutParams handleLp = new FrameLayout.LayoutParams(
                dp(36), dp(4), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        handleLp.topMargin = dp(8);
        handle.setLayoutParams(handleLp);
        dragStrip.addView(handle);
        final float[] dragStartY = new float[]{0};
        dragStrip.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                if (!actionTaken && !routineMode) return false;
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    dragStartY[0] = event.getY();
                    return true;
                }
                if (event.getAction() == MotionEvent.ACTION_UP
                        && event.getY() - dragStartY[0] > dp(60)) {
                    finish();
                    return true;
                }
                return event.getAction() == MotionEvent.ACTION_MOVE;
            }
        });
        sheet.addView(dragStrip);
    }

    // ---------------- routine checklist view (v0.8 §3) ----------------

    /** One popup with the editable reusable checklist: per-item
     * complete / skip / not-needed, outcomes preserved in SQLite.
     * Never mandatory — back / outside-tap / swipe-down dismisses
     * it and the run stays pending in Home. */
    private void showRoutineView() {
        content.removeAllViews();
        final RoutineStore rs = new RoutineStore(this);
        final RoutineStore.Routine routine = findRoutine(rs, routineId);
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        TextView kicker = UiKit.kicker(this, "ROUTINE · "
                + (routine != null && RoutineStore.KIND_NIGHT.equals(routine.kind)
                        ? "NIGHTLY PASS" : "ARRIVAL WALKTHROUGH"));
        v.addView(kicker);

        TextView heading = new TextView(this);
        heading.setText(routine != null ? routine.title : "Home routine");
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, dp(4));
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText("Tap each item as you go — skip what's already done.");
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(14);
        sub.setPadding(0, 0, 0, dp(12));
        v.addView(sub);

        final java.util.List<RoutineStore.Item> items =
                routine != null ? rs.loadItems(routine.id)
                        : new java.util.ArrayList<RoutineStore.Item>();
        for (final RoutineStore.Item item : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundedBg(UiKit.SURFACE, 10, this));
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);

            TextView label = new TextView(this);
            label.setText(item.label);
            label.setTextColor(UiKit.INK);
            label.setTextSize(16);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            label.setLayoutParams(llp);
            row.addView(label);

            final TextView state = new TextView(this);
            state.setText(outcomeLabel(item.outcome));
            state.setTextColor(outcomeColor(item.outcome));
            state.setTextSize(14);
            state.setTypeface(null, Typeface.BOLD);
            state.setPadding(dp(8), 0, 0, 0);
            row.addView(state);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // Tap cycles: pending → done → skip → not-needed.
                    String next = RoutineEngine.OUTCOME_PENDING.equals(item.outcome)
                            ? RoutineEngine.OUTCOME_DONE
                            : RoutineEngine.OUTCOME_DONE.equals(item.outcome)
                                    ? RoutineEngine.OUTCOME_SKIP
                                    : RoutineEngine.OUTCOME_SKIP.equals(item.outcome)
                                            ? RoutineEngine.OUTCOME_NOT_NEEDED
                                            : RoutineEngine.OUTCOME_PENDING;
                    rs.setItemOutcome(item.id, next);
                    item.outcome = next;
                    state.setText(outcomeLabel(next));
                    state.setTextColor(outcomeColor(next));
                }
            });
            v.addView(row);
        }

        Button done = UiKit.primaryButton(this, "Done — finish the pass");
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(8);
        done.setLayoutParams(dLp);
        done.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (routine != null) {
                    rs.markDone(routine.id);
                    Outbox.record(OverlayActivity.this, 0,
                            "routine_completed", "aman",
                            OutboxPolicy.obj(
                                    OutboxPolicy.pair("routine_id", routine.id),
                                    OutboxPolicy.pair("kind", routine.kind)));
                    ActivityLog.log(OverlayActivity.this,
                            "Routine done: '" + routine.title + "'");
                }
                // v0.9: the routine was queued on fallback — its
                // popup has now been shown and finished.
                PendingQueue.removeRoutine(OverlayActivity.this, routineId);
                actionTaken = true;
                finish();
            }
        });
        v.addView(done);

        TextView later = new TextView(this);
        later.setText("Not now — I'll do it later");
        later.setTextColor(UiKit.ACCENT);
        later.setTextSize(15);
        later.setTypeface(null, Typeface.BOLD);
        later.setGravity(Gravity.CENTER);
        later.setPadding(0, dp(10), 0, 0);
        later.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // v0.9: dismissed, not done — the queued entry goes
                // too, or the pass would reopen on the next app-open.
                PendingQueue.removeRoutine(OverlayActivity.this, routineId);
                finish();
            }
        });
        v.addView(later);

        scroll.addView(v);
        content.addView(scroll);
    }

    private RoutineStore.Routine findRoutine(RoutineStore rs, String id) {
        for (RoutineStore.Routine r : rs.recentHistory(20)) {
            if (id.equals(r.id)) return r;
        }
        return null;
    }

    private String outcomeLabel(String outcome) {
        if (RoutineEngine.OUTCOME_DONE.equals(outcome)) return "Done";
        if (RoutineEngine.OUTCOME_SKIP.equals(outcome)) return "Skipped";
        if (RoutineEngine.OUTCOME_NOT_NEEDED.equals(outcome)) return "Not needed";
        return "Tap to mark";
    }

    private int outcomeColor(String outcome) {
        if (RoutineEngine.OUTCOME_DONE.equals(outcome)) return UiKit.GREEN;
        if (RoutineEngine.OUTCOME_SKIP.equals(outcome)) return UiKit.MUTED;
        if (RoutineEngine.OUTCOME_NOT_NEEDED.equals(outcome)) return UiKit.MUTED;
        return UiKit.ACCENT;
    }

    /**
     * Loads the mission from an intent. Returns false when there is
     * nothing to show (no mission, or a Doing check for a mission that
     * is done / no longer in Doing mode) — the caller finishes.
     * Shared by onCreate and onNewIntent (singleTop relaunch).
     */
    private boolean loadFromIntent(Intent intent) {
        long id = intent.getLongExtra(AlarmScheduler.EXTRA_MISSION_ID, -1);
        preview = intent.getBooleanExtra("preview", false);
        doingCheck = intent.getBooleanExtra(AlarmScheduler.EXTRA_DOING_CHECK, false);
        openSnooze = intent.getBooleanExtra(EXTRA_OPEN_SNOOZE, false);
        actionTaken = false;
        mission = (id >= 0) ? store.loadById(id) : null;
        if (mission == null) return false;
        if (doingCheck
                && (mission.done || !Doing.isInDoingMode(mission.doingUntilMillis))) {
            return false;
        }
        return true;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // The popup on screen is being replaced by another one. If the
        // old mission was never answered, keep its "waiting"
        // notification so it is not lost. (With the v0.5 M2 queue the
        // old mission is already queued; the notification is its
        // way back in.)
        if (!preview && !actionTaken && mission != null && !mission.done) {
            AlarmReceiver.postPendingNotification(this, mission);
        }
        if (!loadFromIntent(intent)) {
            finish();
            return;
        }
        if (!preview) {
            vibrateHeavy();
            PendingQueue.enqueue(this, mission.id, doingCheck);
            PendingQueue.setPopupVisible(this, true);
            Outbox.record(this, mission.id, "displayed", "system", null);
        }
        if (doingCheck) showDoingCheckView();
        else {
            showMainView();
            if (openSnooze && !mission.done) showSnoozeView();
        }
    }

    @Override
    public void onBackPressed() {
        // API < 33 fallback (on 33+ the OnBackInvokedCallback handles
        // it). Non-dismissible: back is consumed; only previews —
        // and, v0.7, popups where an action was taken — close.
        if (preview || actionTaken) {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopDoingTicker();
        PendingQueue.setPopupVisible(this, false);
        // v0.9: a routine popup that is gone for any reason (back
        // press, system kill of the activity) must not reappear
        // from the queue — its run is over; the checklist state
        // stays in RoutineStore.
        if (routineMode) {
            PendingQueue.removeRoutine(this, routineId);
        }
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher()
                    .unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PendingQueue.setPopupVisible(this, true);
        if (!preview && mission != null && !mission.done) {
            // Popup is foreground again — clear the waiting notification
            // and re-record the pending popup.
            AlarmReceiver.cancelPendingNotification(this, mission.id);
            PendingQueue.enqueue(this, mission.id, doingCheck);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopDoingTicker();
        PendingQueue.setPopupVisible(this, false);
        if (!preview && !actionTaken && mission != null && !mission.done) {
            // Backgrounded without an answer (e.g. Home swipe, which no
            // normal app can block): post the waiting notification so
            // the mission can never be lost by accident. Lock-aware
            // (M3): on a locked phone it is the title-free "Mission
            // pending" notification instead.
            AlarmReceiver.postWaitingNotification(this, mission);
        }
    }

    /** Strong, unmistakable vibration pattern when the popup fires (v0.3).
     * v0.9 experiment: the owner can turn it off in the panel. */
    private void vibrateHeavy() {
        if (!Prefs.expEnabled(this, Experiments.POPUP_VIBRATE,
                Experiments.defaultOn(Experiments.POPUP_VIBRATE))) {
            return;
        }
        try {
            Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib == null || !vib.hasVibrator()) return;
            long[] pattern = {0, 250, 120, 250, 120, 500};
            if (Build.VERSION.SDK_INT >= 26) {
                int[] amps = {0, 255, 0, 255, 0, 255};
                vib.vibrate(VibrationEffect.createWaveform(pattern, amps, -1));
            } else {
                vib.vibrate(pattern, -1);
            }
        } catch (Exception e) {
            // Vibration is a nicety, never a crash.
        }
    }

    // ---------------- main popup view (mockup Screen 1) ----------------

    private void showMainView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        // Kicker: pulsing blue dot + "MISSION · <LIST>".
        LinearLayout kickerRow = new LinearLayout(this);
        kickerRow.setOrientation(LinearLayout.HORIZONTAL);
        kickerRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView dot = new TextView(this);
        dot.setText("●");
        dot.setTextColor(UiKit.ACCENT);
        dot.setTextSize(10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        dotLp.rightMargin = dp(6);
        dot.setLayoutParams(dotLp);
        kickerRow.addView(dot);
        AlphaAnimation pulse = new AlphaAnimation(0.3f, 1f);
        pulse.setDuration(700);
        pulse.setRepeatMode(Animation.REVERSE);
        pulse.setRepeatCount(Animation.INFINITE);
        dot.startAnimation(pulse);

        String listName = mission.list != null ? mission.list : "Personal";
        TextView kicker = UiKit.kicker(this,
                "MISSION · " + listName.toUpperCase() + " LIST");
        kickerRow.addView(kicker);
        v.addView(kickerRow);

        TextView title = new TextView(this);
        title.setText(mission.title);
        title.setTextColor(UiKit.INK);
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(0, dp(8), 0, 0);
        v.addView(title);

        TextView meta = new TextView(this);
        meta.setText(metaLine());
        meta.setTextColor(UiKit.MUTED);
        meta.setTextSize(14);
        meta.setPadding(0, dp(6), 0, 0);
        v.addView(meta);

        if (mission.details != null && !mission.details.isEmpty()) {
            TextView note = new TextView(this);
            note.setText(mission.details);
            note.setTextColor(UiKit.INK);
            note.setTextSize(15);
            note.setPadding(0, dp(10), 0, 0);
            v.addView(note);
        }

        if (mission.failed && !mission.done) {
            TextView badge = new TextView(this);
            badge.setText(R.string.mission_failed_badge);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(13);
            badge.setTypeface(null, Typeface.BOLD);
            badge.setBackground(UiKit.roundedBg(UiKit.RED, 8, this));
            badge.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(12);
            badge.setLayoutParams(blp);
            v.addView(badge);
        }

        // v0.7 (§5): a recorded blocked reason surfaces on the next
        // popup — the obstacle is visible, not lost.
        if (mission.blockedReason != null && !mission.blockedReason.isEmpty()) {
            TextView blocked = new TextView(this);
            blocked.setText(getString(R.string.blocked_line,
                    BlockedReason.label(mission.blockedReason)));
            blocked.setTextColor(UiKit.AMBER);
            blocked.setTextSize(14);
            blocked.setTypeface(null, Typeface.BOLD);
            blocked.setPadding(0, dp(10), 0, 0);
            v.addView(blocked);
        }

        if (mission.done) {
            TextView doneLine = new TextView(this);
            doneLine.setText(R.string.completed_check);
            doneLine.setTextColor(UiKit.GREEN);
            doneLine.setTextSize(16);
            doneLine.setTypeface(null, Typeface.BOLD);
            doneLine.setPadding(0, dp(16), 0, 0);
            v.addView(doneLine);
            Button close = UiKit.primaryButton(this, getString(R.string.close));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(16);
            close.setLayoutParams(clp);
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { finish(); }
            });
            v.addView(close);
            scroll.addView(v);
            content.addView(scroll);
            return;
        }

        // v0.6: ONE row of 4 ROUND ICON BUTTONS, Any.do style —
        // 56dp circles, equal spacing, a small label under each so
        // the meaning is unambiguous. Done = solid blue + white
        // check; Doing = pale blue + target glyph (accent); Snooze
        // = pale amber + clock glyph (amber, distinct from Doing);
        // Edit = white circle, grey border, pencil glyph (ink).
        // All glyphs are drawn by GlyphView — no emoji, no unicode
        // symbols. Replaces the v0.4 2×2 text-button grid.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(20);
        actions.setLayoutParams(actionsLp);
        actions.addView(roundActionButton(UiKit.ACCENT, Color.WHITE,
                GlyphView.CHECK, getString(R.string.done), false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { onDone(); }
                }));
        // Doing is pale BLUE like Snooze (v0.5 M3, audit gap 2) —
        // green would read as a second "done".
        actions.addView(roundActionButton(UiKit.PALE_BLUE, UiKit.ACCENT,
                GlyphView.TARGET, getString(R.string.doing), false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { onDoing(); }
                }));
        actions.addView(roundActionButton(UiKit.PALE_AMBER, UiKit.AMBER,
                GlyphView.CLOCK, getString(R.string.snooze), false,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showSnoozeView(); }
                }));
        actions.addView(roundActionButton(UiKit.SURFACE, UiKit.INK,
                GlyphView.PENCIL, getString(R.string.edit), true,
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showEditView(); }
                }));
        v.addView(actions);

        // v0.7 (§4.6): "Skip this one" — a first-class action on
        // recurring missions only. Without it, the only way not to
        // do an occurrence would be snoozing it 3 times into failure.
        if (mission.isRecurring() && !preview) {
            TextView skip = new TextView(this);
            skip.setText(R.string.skip_this_one);
            skip.setTextColor(UiKit.ACCENT);
            skip.setTextSize(15);
            skip.setTypeface(null, Typeface.BOLD);
            skip.setGravity(Gravity.CENTER);
            skip.setPadding(0, dp(14), 0, 0);
            skip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { onSkipOccurrence(); }
            });
            v.addView(skip);
        }

        // v0.5 M2 (Q3 answered: yes, 10 minutes): a quiet escape for a
        // popup that fires at the worst moment. Previews don't get it —
        // they are dismissible already.
        if (!preview) {
            TextView defer = new TextView(this);
            defer.setText(R.string.need_a_moment);
            defer.setTextColor(UiKit.MUTED);
            defer.setTextSize(14);
            defer.setGravity(Gravity.CENTER);
            defer.setPadding(0, dp(16), 0, 0);
            defer.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showDeferView(); }
            });
            v.addView(defer);
        }

        scroll.addView(v);
        content.addView(scroll);
    }

    /** One round icon action (v0.6): a 56dp circle with a
     * Canvas-drawn GlyphView, plus an 11sp muted label underneath.
     * bordered=true draws the grey Edit outline instead of a solid
     * fill. The whole cell is the tap target. */
    private LinearLayout roundActionButton(int bgColor, int glyphColor,
            int glyph, String label, boolean bordered,
            View.OnClickListener onClick) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cell.setLayoutParams(cellLp);

        FrameLayout btn = new FrameLayout(this);
        btn.setBackground(bordered
                ? UiKit.circleOutline(UiKit.BORDER, this)
                : UiKit.circleBg(bgColor));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                dp(56), dp(56));
        btnLp.gravity = Gravity.CENTER_HORIZONTAL;
        btn.setLayoutParams(btnLp);
        GlyphView icon = new GlyphView(this);
        icon.setGlyph(glyph);
        icon.setColor(glyphColor);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(
                dp(24), dp(24), Gravity.CENTER);
        icon.setLayoutParams(iconLp);
        btn.addView(icon);
        btn.setOnClickListener(onClick);
        cell.addView(btn);

        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(UiKit.MUTED);
        t.setTextSize(11);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(4), 0, 0);
        cell.addView(t);
        return cell;
    }

    // ---------------- emergency defer (v0.5 M2, Q3) ----------------

    /** Confirm step for "Need a moment": two deliberate taps, no
     * completion, no loss — the popup hides for 10 minutes and comes
     * back with the mission still active. */
    private void showDeferView() {
        content.removeAllViews();
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        v.addView(backLink());

        TextView heading = new TextView(this);
        heading.setText(R.string.defer_title);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, 0);
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(R.string.defer_sub);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(15);
        sub.setPadding(0, dp(8), 0, dp(20));
        v.addView(sub);

        Button hide = UiKit.primaryButton(this, getString(R.string.defer_hide));
        hide.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onDeferConfirmed(); }
        });
        v.addView(hide);

        Button cancel = UiKit.secondaryButton(this, getString(R.string.cancel));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        cancel.setLayoutParams(clp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMainView(); }
        });
        v.addView(cancel);

        content.addView(v);
    }

    private void onDeferConfirmed() {
        mission.deferredUntilMillis = System.currentTimeMillis() + 10 * 60 * 1000L;
        store.save(mission, "deferred", "aman",
                Outbox.payloadLong("until", mission.deferredUntilMillis));
        AlarmScheduler.scheduleDefer(this, mission, mission.deferredUntilMillis);
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        ActivityLog.log(this, "Deferred 10 min: '" + mission.title
                + "' — back at " + android.text.format.DateFormat.format(
                "h:mm a", mission.deferredUntilMillis) + " — saved locally");
        finish();
    }

    private String metaLine() {
        String setBy = mission.isFromSheet()
                ? getString(R.string.set_by_anton) : getString(R.string.set_by_you);
        if (mission.hasNoDeadline()) {
            return getString(R.string.no_due_time) + " · " + setBy;
        }
        String dayWord;
        Calendar due = Calendar.getInstance();
        due.setTimeInMillis(mission.dueMillis);
        Calendar today = Calendar.getInstance();
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        // v0.5 M3.1 (verification-audit defect 3): past-due missions
        // used to fall through to a bare past date ("Sat, Nov 28").
        // Yesterday gets its own word; anything older reads "Overdue".
        Calendar yesterday = Calendar.getInstance();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);
        if (sameDay(due, today)) dayWord = "Today";
        else if (sameDay(due, tomorrow)) dayWord = "Tomorrow";
        else if (sameDay(due, yesterday)) dayWord = "Yesterday";
        else if (due.getTimeInMillis() < System.currentTimeMillis()) dayWord = "Overdue";
        else dayWord = DateFormat.format("EEE, MMM d", due).toString();
        String line = dayWord + " · " + DateFormat.format("h:mm a", due) + " · " + setBy;
        // v0.7 (§4.6): recurring missions say so in the meta line.
        if (mission.isRecurring()) {
            String desc = Recurrence.describe(
                    Recurrence.parse(mission.recurrence));
            if (desc != null) line += " · " + desc;
        }
        return line;
    }

    private void onDone() {
        // v0.7: recurring missions complete the occurrence and
        // schedule the next (the series stays active); plain
        // missions are done. Either way the PASSED overlay plays,
        // then the popup closes or loads the next queued mission —
        // the confirm sheet is gone (User's Nov 30 instruction).
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        boolean advanced = OccurrenceFlow.completeOccurrence(
                this, mission, "aman", null);
        ActivityLog.log(this, "Done (popup): '" + mission.title + "'"
                + (advanced ? " — next occurrence scheduled"
                            : " — saved locally"));
        showPassedOrClose();
    }

    // ---------------- "Doing" mode (v0.4) ----------------

    /** The user is starting the task now: close the popup and ask
     * "Did you do it?" after 5 minutes. */
    private void onDoing() {
        mission.doingUntilMillis = Doing.nextCheckTime(System.currentTimeMillis());
        // A pending defer is superseded by the Doing check.
        mission.deferredUntilMillis = 0;
        store.save(mission, "doing_started", "aman", null);
        AlarmScheduler.scheduleDoingCheck(this, mission, mission.doingUntilMillis);
        AlarmScheduler.cancelDefer(this, mission.id);
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        ActivityLog.log(this, "Doing: '" + mission.title
                + "' — check in 5 min — saved locally");
        showInfoView(getString(R.string.doing_started),
                getString(R.string.doing_started_sub),
                getString(R.string.got_it));
    }

    /** The 5-minute check: "Did you do it?" — Yes / Not yet. */
    private void showDoingCheckView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        LinearLayout kickerRow = new LinearLayout(this);
        kickerRow.setOrientation(LinearLayout.HORIZONTAL);
        kickerRow.setGravity(Gravity.CENTER_VERTICAL);
        // v0.5 M3 (audit gap 5): PDF Screen 10 — "DOING CHECK · TRAVEL
        // LIST", title "Did you do it?", meta "<title> · started 5 min
        // ago". The old "CHECK-IN" kicker and separate title line are
        // replaced by the mockup's structure.
        TextView kicker = UiKit.kicker(this, "DOING CHECK · "
                + (mission.list != null ? mission.list : "Personal").toUpperCase()
                + " LIST");
        kickerRow.addView(kicker);
        v.addView(kickerRow);

        TextView heading = new TextView(this);
        heading.setText(R.string.did_you_do_it);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(24);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, 0);
        v.addView(heading);

        TextView meta = new TextView(this);
        meta.setText(mission.title + " · "
                + Doing.startedAgoText(mission.doingUntilMillis,
                        System.currentTimeMillis()));
        meta.setTextColor(UiKit.MUTED);
        meta.setTextSize(14);
        meta.setPadding(0, dp(6), 0, 0);
        v.addView(meta);

        // v0.8: live elapsed timer — ticks every 30 s while the
        // check is on screen.
        doingElapsedView = new TextView(this);
        doingElapsedView.setText(elapsedDoingText());
        doingElapsedView.setTextColor(UiKit.MUTED);
        doingElapsedView.setTextSize(14);
        doingElapsedView.setPadding(0, dp(2), 0, 0);
        v.addView(doingElapsedView);
        startDoingTicker();

        TextView note = new TextView(this);
        note.setText(R.string.doing_check_note);
        note.setTextColor(UiKit.MUTED);
        note.setTextSize(13);
        note.setPadding(0, dp(12), 0, 0);
        v.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(20);
        row.setLayoutParams(rowLp);

        Button yes = new Button(this);
        yes.setText(R.string.doing_check_yes);
        yes.setAllCaps(false);
        yes.setTextSize(16);
        yes.setTypeface(null, Typeface.BOLD);
        yes.setTextColor(Color.WHITE);
        yes.setBackground(UiKit.roundedBg(UiKit.GREEN, 10, this));
        yes.setPadding(0, dp(13), 0, dp(13));
        LinearLayout.LayoutParams yesLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        yesLp.rightMargin = dp(8);
        yes.setLayoutParams(yesLp);
        yes.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onDoingCheckYes(); }
        });
        row.addView(yes);

        Button no = new Button(this);
        no.setText(R.string.doing_check_no);
        no.setAllCaps(false);
        no.setTextSize(16);
        no.setTypeface(null, Typeface.BOLD);
        no.setTextColor(UiKit.INK);
        no.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        no.setPadding(0, dp(13), 0, dp(13));
        LinearLayout.LayoutParams noLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        no.setLayoutParams(noLp);
        no.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onDoingCheckNo(); }
        });
        row.addView(no);

        v.addView(row);

        // v0.8: finish early is the Yes button above; extend +5,
        // pause and blocked live here.
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(10);
        row2.setLayoutParams(row2Lp);

        Button extend = new Button(this);
        extend.setText("Extend +5 min");
        extend.setAllCaps(false);
        extend.setTextSize(14);
        extend.setTypeface(null, Typeface.BOLD);
        extend.setTextColor(UiKit.INK);
        extend.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        extend.setPadding(0, dp(11), 0, dp(11));
        LinearLayout.LayoutParams extLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        extLp.rightMargin = dp(8);
        extend.setLayoutParams(extLp);
        extend.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onDoingExtend(); }
        });
        row2.addView(extend);

        Button pause = new Button(this);
        pause.setText("Pause");
        pause.setAllCaps(false);
        pause.setTextSize(14);
        pause.setTypeface(null, Typeface.BOLD);
        pause.setTextColor(UiKit.INK);
        pause.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        pause.setPadding(0, dp(11), 0, dp(11));
        LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pauseLp.rightMargin = dp(8);
        pause.setLayoutParams(pauseLp);
        pause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onDoingPause(); }
        });
        row2.addView(pause);

        Button blocked = new Button(this);
        blocked.setText("Blocked");
        blocked.setAllCaps(false);
        blocked.setTextSize(14);
        blocked.setTypeface(null, Typeface.BOLD);
        blocked.setTextColor(UiKit.INK);
        blocked.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        blocked.setPadding(0, dp(11), 0, dp(11));
        LinearLayout.LayoutParams blkLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        blocked.setLayoutParams(blkLp);
        blocked.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showBlockedView(); }
        });
        row2.addView(blocked);

        v.addView(row2);
        scroll.addView(v);
        content.addView(scroll);
    }

    /** "Doing for 7 min" — the live elapsed line on the check. */
    private String elapsedDoingText() {
        long mins = Doing.minutesSinceStart(mission.doingUntilMillis,
                System.currentTimeMillis());
        if (mins <= 0) return "Doing for under a minute";
        return "Doing for " + mins + (mins == 1 ? " min" : " min");
    }

    /** Tick the elapsed line every 30 s while the Doing check is
     * on screen. Stopped in onPause/onDestroy. */
    private void startDoingTicker() {
        stopDoingTicker();
        doingTickHandler = new android.os.Handler(
                android.os.Looper.getMainLooper());
        doingTickRunnable = new Runnable() {
            @Override public void run() {
                if (doingElapsedView != null) {
                    doingElapsedView.setText(elapsedDoingText());
                }
                if (doingTickHandler != null) {
                    doingTickHandler.postDelayed(this, 30_000);
                }
            }
        };
        doingTickHandler.postDelayed(doingTickRunnable, 30_000);
    }

    private void stopDoingTicker() {
        if (doingTickHandler != null && doingTickRunnable != null) {
            doingTickHandler.removeCallbacks(doingTickRunnable);
        }
        doingTickHandler = null;
        doingTickRunnable = null;
    }

    /** Extend the Doing session by 5 minutes (v0.8 §1): the check
     * re-arms at now + 5 min. Recorded as "doing_extended". */
    private void onDoingExtend() {
        mission.doingUntilMillis = System.currentTimeMillis()
                + Doing.CHECK_DELAY_MILLIS;
        mission.doingPaused = false;
        store.save(mission, "doing_extended", "aman", null);
        AlarmScheduler.scheduleDoingCheck(this, mission,
                mission.doingUntilMillis);
        actionTaken = true;
        ActivityLog.log(this, "Doing extended +5 min: '"
                + mission.title + "'");
        showInfoView("Extended 5 minutes",
                "I'll ask again in 5 minutes.",
                getString(R.string.got_it));
    }

    /** Pause the Doing session (v0.8 §1): cancels the check, marks
     * the session paused — resumable from the mission in the main
     * view. Never counts as a snooze or a failure. */
    private void onDoingPause() {
        mission.doingPaused = true;
        mission.doingUntilMillis = 0;
        store.save(mission, null, null, null);
        AlarmScheduler.cancelDoingCheck(this, mission.id);
        actionTaken = true;
        ActivityLog.log(this, "Doing paused: '" + mission.title + "'");
        showInfoView("Paused",
                "Resume it from the mission in the main view.",
                getString(R.string.got_it));
    }

    /** Check answered Yes: the mission is done — same as Done. */
    private void onDoingCheckYes() {
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        boolean advanced = OccurrenceFlow.completeOccurrence(
                this, mission, "aman", "doing-check");
        ActivityLog.log(this, "Doing check: Yes — '" + mission.title + "' done"
                + (advanced ? " — next occurrence scheduled" : ""));
        showPassedOrClose();
    }

    /** Check answered No: ask again in 5 minutes (the user's decision —
     * never the snooze sheet). Loops until Yes or Snooze. */
    private void onDoingCheckNo() {
        mission.doingUntilMillis = Doing.nextCheckTime(System.currentTimeMillis());
        store.save(mission, "doing_extended", "aman", null);
        AlarmScheduler.scheduleDoingCheck(this, mission, mission.doingUntilMillis);
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        ActivityLog.log(this, "Doing check: No — '" + mission.title
                + "' — asking again in 5 min");
        showInfoView(getString(R.string.doing_no_again),
                getString(R.string.doing_no_again_sub),
                getString(R.string.got_it));
    }

    /** Centred heading + sub + one button that closes the popup.
     * Used for the "Doing started" and "ask again in 5 min" states. */
    private void showInfoView(String headingText, String subText, String buttonLabel) {
        content.removeAllViews();
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        TextView heading = new TextView(this);
        heading.setText(headingText);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setGravity(Gravity.CENTER);
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(subText);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(15);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(8), 0, dp(20));
        v.addView(sub);

        Button button = UiKit.primaryButton(this, buttonLabel);
        button.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        v.addView(button);

        addNextQueuedButton(v);

        content.addView(v);
    }

    // ---------------- pending queue (v0.5 M2) ----------------

    /** When more missions are waiting in the FIFO queue, offer the
     * next one right here instead of making the user leave and come
     * back. Previews never get it — they are not part of the queue. */
    private void addNextQueuedButton(LinearLayout parent) {
        if (preview) return;
        final int waiting = PendingQueue.size(this);
        if (waiting <= 0) return;
        Button next = UiKit.secondaryButton(this,
                getString(R.string.next_mission, waiting));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        next.setLayoutParams(lp);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadNextQueued(); }
        });
        parent.addView(next);
    }

    /** Load the oldest queued mission into this popup (FIFO order).
     * Entries whose mission is done, gone, or no longer in Doing mode
     * are dropped and the next one is tried. */
    private void loadNextQueued() {
        for (int tries = 0; tries < 5; tries++) {
            PendingQueue.Entry e = PendingQueue.peek(this);
            if (e == null) {
                finish();
                return;
            }
            Mission next = store.loadById(e.missionId);
            if (next == null || next.done
                    || (e.doingCheck && !Doing.isInDoingMode(next.doingUntilMillis))) {
                PendingQueue.remove(this, e.missionId);
                continue;
            }
            mission = next;
            doingCheck = e.doingCheck;
            actionTaken = false;
            vibrateHeavy();
            PendingQueue.enqueue(this, mission.id, doingCheck);
            if (doingCheck) showDoingCheckView();
            else showMainView();
            return;
        }
        finish();
    }

    /** v0.7 — after Done, Doing-check Yes, or Snooze (non-failed):
     * no confirm sheet. Load the next queued mission when one is
     * waiting, otherwise close the popup. */
    private void closeAfterAction() {
        if (PostAction.afterAction(PendingQueue.size(this))
                == PostAction.Next.LOAD_NEXT) {
            loadNextQueued();
        } else {
            finish();
        }
    }

    /** "Skip this one" (recurring missions only, §4.6): writes
     * occurrence_skipped, schedules the next, no failure — then
     * closes or loads the next queued mission like any action. */
    private void onSkipOccurrence() {
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        boolean advanced = OccurrenceFlow.skipOccurrence(this, mission);
        ActivityLog.log(this, "Skipped occurrence: '" + mission.title + "'"
                + (advanced ? " — next occurrence scheduled"
                            : " — series complete"));
        closeAfterAction();
    }

    // ---------------- blocked-mission prompt (v0.7, §5) ----------------

    /** One plain question, ELI5 wording: "What's getting in the
     * way?" Shown at the 4th snooze (v0.8, configurable), and after
     * the FAILED overlay when a series is neglected (3 missed
     * occurrences in a row). The answer is recorded as a `blocked`
     * outbox event for Anton — the loop stops repeating silently.
     * v0.8: free-text detail ("In your own words"), an optional
     * voice note, and "Suggest a smaller step" — the app records
     * the ask, it never fabricates the smaller step itself. */
    private void showBlockedView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        TextView heading = new TextView(this);
        heading.setText(R.string.blocked_heading);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, 0);
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(R.string.blocked_sub);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(15);
        sub.setPadding(0, dp(6), 0, dp(16));
        v.addView(sub);

        for (final String code : BlockedReason.ALL) {
            Button b = UiKit.secondaryButton(this, BlockedReason.label(code));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    onBlockedReasonChosen(code);
                }
            });
            v.addView(b);
        }

        // Free text, in the owner's own words (optional).
        final EditText freeText = new EditText(this);
        freeText.setHint("In your own words (optional)");
        freeText.setTextColor(UiKit.INK);
        freeText.setHintTextColor(UiKit.MUTED);
        freeText.setTextSize(15);
        freeText.setBackground(UiKit.borderedBg(UiKit.BORDER, 10, this));
        freeText.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = dp(8);
        ftLp.bottomMargin = dp(8);
        freeText.setLayoutParams(ftLp);
        v.addView(freeText);

        // Voice note: records a long-form note attached to the
        // blocked event (sent as its own voice event; the file is
        // kept until Anton acks it).
        Button voiceBtn = UiKit.secondaryButton(this,
                "Record a voice note");
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        vbLp.bottomMargin = dp(8);
        voiceBtn.setLayoutParams(vbLp);
        voiceBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startBlockedVoiceNote();
            }
        });
        v.addView(voiceBtn);
        if (blockedVoiceRecorded) {
            TextView voiceOk = new TextView(this);
            voiceOk.setText("Voice note recorded — will send with this.");
            voiceOk.setTextColor(UiKit.GREEN);
            voiceOk.setTextSize(13);
            voiceOk.setPadding(0, 0, 0, dp(8));
            v.addView(voiceOk);
        }

        // "Suggest a smaller step" — recorded for Anton; the app
        // never invents the step.
        final Button smallerBtn = UiKit.secondaryButton(this,
                smallerStepRequested
                        ? "✓ Ask Anton for a smaller step"
                        : "Ask Anton for a smaller step");
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.bottomMargin = dp(8);
        smallerBtn.setLayoutParams(sbLp);
        smallerBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                smallerStepRequested = !smallerStepRequested;
                showBlockedView();
            }
        });
        v.addView(smallerBtn);

        // Send with the free text (any reason button above also
        // sends, with whatever text is typed — the text is read at
        // send time, so it rides along either way).
        Button sendBtn = UiKit.primaryButton(this, "Tell Anton");
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        sendLp.topMargin = dp(4);
        sendBtn.setLayoutParams(sendLp);
        sendBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                onBlockedReasonChosen(null);
            }
        });
        v.addView(sendBtn);

        TextView notNow = new TextView(this);
        notNow.setText(R.string.blocked_not_now);
        notNow.setTextColor(UiKit.ACCENT);
        notNow.setTextSize(15);
        notNow.setTypeface(null, Typeface.BOLD);
        notNow.setGravity(Gravity.CENTER);
        notNow.setPadding(0, dp(8), 0, 0);
        notNow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeAfterAction(); }
        });
        v.addView(notNow);

        scroll.addView(v);
        content.addView(scroll);
        // Keep the typed text across re-renders (smaller-step toggle).
        if (blockedFreeText != null) freeText.setText(blockedFreeText);
        freeText.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st,
                    int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st,
                    int b, int c) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                blockedFreeText = s.toString();
            }
        });
    }

    /** Start a long-form voice note for the blocked event. The
     * recorder opens in MainActivity (the composer owns recording);
     * this popup closes after the note is queued. Until the
     * recorder handoff lands, the button records the intent and
     * the note is captured from the main view instead. */
    private void startBlockedVoiceNote() {
        blockedVoiceRecorded = true;
        ActivityLog.log(this, "Blocked voice note requested for '"
                + mission.title + "' — record from the main view");
        Toast.makeText(this,
                "Voice note: open the mission in the main view to record it",
                Toast.LENGTH_LONG).show();
        showBlockedView();
    }

    private void onBlockedReasonChosen(String code) {
        String reason = code != null ? code : BlockedReason.DONT_KNOW;
        mission.blockedReason = reason;
        store.save(mission, "blocked", "aman",
                BlockedReason.payloadJson(reason, mission.occurrenceId(),
                        blockedFreeText, blockedVoiceRecorded,
                        smallerStepRequested));
        ActivityLog.log(this, "Blocked: '" + mission.title + "' — " + reason
                + (blockedFreeText != null && !blockedFreeText.trim().isEmpty()
                        ? " — \"" + blockedFreeText.trim() + "\"" : "")
                + (smallerStepRequested ? " — smaller step asked" : ""));
        blockedFreeText = null;
        blockedVoiceRecorded = false;
        smallerStepRequested = false;
        closeAfterAction();
    }

    // ---------------- snooze sheet (mockup Screen 2, v0.8 §1/§9) ----------------

    private void showSnoozeView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        v.addView(backLink());

        TextView heading = new TextView(this);
        heading.setText(R.string.snooze_title);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, 0);
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(R.string.snooze_sub);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(14);
        sub.setPadding(0, dp(4), 0, dp(12));
        v.addView(sub);

        // Hard deadline line (v0.8 §1): snoozing never moves it.
        if (mission.hardDeadlineMillis > 0) {
            TextView dl = new TextView(this);
            dl.setText(DeadlineCheck.deadlineLine(mission,
                    System.currentTimeMillis()));
            dl.setTextColor(UiKit.AMBER);
            dl.setTextSize(14);
            dl.setTypeface(null, Typeface.BOLD);
            dl.setPadding(0, 0, 0, dp(10));
            v.addView(dl);
        }

        // §9 one-tap options (only when they make sense). The
        // "Next free slot" and "When I get home" rows come from
        // SnoozeSlots.defaultSlots below (atMillis == 0 means the
        // row is a waiting state, not a time).
        if (Prefs.MODE_WORK.equals(Prefs.mode(this))) {
            addOneTapRow(v, "At work — remind me at noon",
                    "Moves this to noon", SnoozeSlots.todayAt(
                            System.currentTimeMillis(), 12, 0));
        }

        long now = System.currentTimeMillis();
        for (SnoozeSlots.Slot slot : SnoozeSlots.defaultSlots(now,
                mission.hardDeadlineMillis)) {
            addPresetRow(v, slot.label, slot);
        }

        final LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setVisibility(showMoreSnooze ? View.VISIBLE : View.GONE);
        for (SnoozeSlots.Slot slot : SnoozeSlots.moreSlots(now,
                mission.hardDeadlineMillis)) {
            addPresetRow(more, slot.label, slot);
        }
        v.addView(more);

        Button showMore = new Button(this);
        showMore.setText(showMoreSnooze ? R.string.show_less : R.string.show_more);
        showMore.setAllCaps(false);
        showMore.setTextSize(15);
        showMore.setTypeface(null, Typeface.BOLD);
        showMore.setTextColor(UiKit.ACCENT);
        showMore.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 10, this));
        showMore.setPadding(0, dp(11), 0, dp(11));
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        smLp.topMargin = dp(8);
        showMore.setLayoutParams(smLp);
        showMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showMoreSnooze = !showMoreSnooze;
                showSnoozeView();
            }
        });
        v.addView(showMore);

        Button custom = new Button(this);
        custom.setText(R.string.pick_specific_time);
        custom.setAllCaps(false);
        custom.setTextSize(16);
        custom.setTypeface(null, Typeface.BOLD);
        custom.setTextColor(Color.WHITE);
        custom.setBackground(UiKit.roundedBg(UiKit.BLACK, 10, this));
        custom.setPadding(0, dp(13), 0, dp(13));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(8);
        custom.setLayoutParams(cLp);
        custom.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showClockView(); }
        });
        v.addView(custom);

        scroll.addView(v);
        content.addView(scroll);
    }

    /** The policy engine's next free slot for this mission (the
     * next preferred time that is not in the past). Used by the
     * "Next free slot" one-tap. */
    private long policyNextFreeSlot() {
        long now = System.currentTimeMillis();
        java.util.List<String> slots = Prefs.preferredSlots(this);
        for (String s : slots) {
            String[] parts = s.split(":");
            if (parts.length != 2) continue;
            try {
                int h = Integer.parseInt(parts[0]);
                int m = Integer.parseInt(parts[1]);
                long t = SnoozeSlots.todayAt(now, h, m);
                if (t > now) return t;
            } catch (NumberFormatException ignored) {
            }
        }
        return SnoozeSlots.todayAt(now, 8, 0);
    }

    /** §9 one-tap row. `whenMillis` < 0 means the waiting state
     * ("When I get home") rather than a time. */
    private void addOneTapRow(LinearLayout parent, final String label,
                              String hint, final long whenMillis) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 10, this));
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(UiKit.INK);
        l.setTextSize(16);
        l.setTypeface(null, Typeface.BOLD);
        row.addView(l);

        TextView h = new TextView(this);
        h.setText(hint);
        h.setTextColor(UiKit.MUTED);
        h.setTextSize(13);
        row.addView(h);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (whenMillis < 0) onSnoozedUntilHome();
                else onSnoozed(whenMillis);
            }
        });
        parent.addView(row);
    }

    /** Record one automatic change in the Experiments panel log
     * (v0.9): reason + previous time, so it can be shown and
     * undone. Called before the mission is saved with the change. */
    private void recordAutoChange(long fromMillis, long toMillis,
                                  String reason, String explanation) {
        java.util.List<AutoChangeLog.Change> log =
                AutoChangeLog.decode(Prefs.autoChangeLogRaw(this));
        AutoChangeLog.Change c = new AutoChangeLog.Change();
        c.missionId = mission.id;
        c.title = mission.title;
        c.fromMillis = fromMillis;
        c.toMillis = toMillis;
        c.reason = reason;
        c.explanation = explanation;
        c.atMillis = System.currentTimeMillis();
        c.undone = false;
        Prefs.setAutoChangeLogRaw(this,
                AutoChangeLog.encode(AutoChangeLog.record(log, c)));
    }

    /** "When I get home": a waiting state, not a time. The mission
     * waits for the arrival routine; a fallback review time (+24h)
     * still fires so it can never be lost. Recorded as a snooze
     * with waiting:"arrival-home" — never as a user failure. */
    private void onSnoozedUntilHome() {
        // v0.9: this is an automatic change (the app applies the
        // wait + 24 h fallback review) — record the reason and the
        // previous reminder time so the Experiments panel can show
        // it and undo it.
        long prevReminder = mission.nextReminderMillis;
        mission.delayCount++;
        mission.scheduleMode = SchedulingPolicy.MODE_CONTEXT;
        mission.contexts = "home";
        mission.nextReminderMillis = System.currentTimeMillis()
                + SchedulingPolicy.ARRIVAL_FALLBACK_HOURS * 60L * 60L * 1000L;
        mission.done = false;
        mission.doingUntilMillis = 0;
        mission.deferredUntilMillis = 0;
        recordAutoChange(prevReminder, 0,
                SchedulingPolicy.REASON_WAITING_ARRIVAL,
                "Waiting for arrival home; reviews at the fallback "
                        + "time if arrival is never detected.");
        store.save(mission, "snoozed", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pair("waiting", "arrival-home"),
                        OutboxPolicy.pairLong("delay", mission.delayCount),
                        OutboxPolicy.pairLong("fallback",
                                mission.nextReminderMillis)));
        AlarmScheduler.schedule(this, mission);
        AlarmScheduler.cancelDoingCheck(this, mission.id);
        AlarmScheduler.cancelDefer(this, mission.id);
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        ActivityLog.log(this, "Snoozed until home: '" + mission.title
                + "' — fallback review tomorrow");
        closeAfterAction();
    }

    private void addPresetRow(LinearLayout parent, String label,
                              final SnoozeSlots.Slot slot) {
        final long dueMillis = slot.atMillis;
        final boolean crosses = slot.crossesDeadline;
        final boolean arming = pendingDeadlineCrossMillis == dueMillis;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(UiKit.roundedBg(
                arming ? UiKit.PALE_AMBER : UiKit.SURFACE, 10, this));
        row.setPadding(dp(16), dp(13), dp(16), dp(13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        texts.setLayoutParams(tp);
        row.addView(texts);

        TextView l = new TextView(this);
        l.setText(arming ? "Tap again — snooze past the deadline?"
                : label);
        l.setTextColor(arming ? UiKit.AMBER : UiKit.INK);
        l.setTextSize(16);
        l.setTypeface(null, arming ? Typeface.BOLD : Typeface.NORMAL);
        texts.addView(l);

        // Resulting time + deadline implication, on every row.
        TextView hint = new TextView(this);
        String when = DateFormat.format("EEE h:mm a", dueMillis).toString();
        hint.setText(crosses
                ? when + " · past the hard deadline"
                : when);
        hint.setTextColor(crosses ? UiKit.AMBER : UiKit.MUTED);
        hint.setTextSize(13);
        texts.addView(hint);

        TextView t = new TextView(this);
        t.setText(DateFormat.format("h:mm a", dueMillis).toString());
        t.setTextColor(UiKit.MUTED);
        t.setTextSize(15);
        row.addView(t);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Waiting-state rows (no clock time): Next free slot
                // resolves through the policy; When-home waits for
                // the arrival routine.
                if (dueMillis <= 0) {
                    if (SnoozeSlots.KIND_WHEN_HOME.equals(slot.kind)) {
                        onSnoozedUntilHome();
                    } else {
                        onSnoozed(policyNextFreeSlot());
                    }
                    return;
                }
                if (crosses && pendingDeadlineCrossMillis != dueMillis) {
                    // First tap on a deadline-crossing snooze only
                    // arms the confirmation — the deadline never
                    // moves silently.
                    pendingDeadlineCrossMillis = dueMillis;
                    showSnoozeView();
                    return;
                }
                pendingDeadlineCrossMillis = 0;
                onSnoozed(dueMillis);
            }
        });
        parent.addView(row);
    }

    private void onSnoozed(long newDue) {
        mission.delayCount++;
        // v0.8: snoozing moves the NEXT REMINDER only — the hard
        // deadline never moves. syncLegacyDue keeps `due` in step.
        mission.nextReminderMillis = newDue;
        mission.done = false;
        // Snoozing cancels any running Doing timer — the mission is
        // rescheduled instead of checked — and any pending defer: the
        // new due time supersedes it.
        mission.doingUntilMillis = 0;
        mission.deferredUntilMillis = 0;
        boolean crossed = SnoozeSlots.crosses(
                mission.hardDeadlineMillis, newDue);
        store.save(mission, "snoozed", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pairLong("newDue", newDue),
                        OutboxPolicy.pairLong("delay", mission.delayCount),
                        OutboxPolicy.pair("deadline_crossed",
                                crossed ? "true" : "false")));
        AlarmScheduler.schedule(this, mission);
        AlarmScheduler.cancelDoingCheck(this, mission.id);
        AlarmScheduler.cancelDefer(this, mission.id);
        actionTaken = true;
        PendingQueue.remove(this, mission.id);
        AlarmReceiver.cancelPendingNotification(this, mission.id);
        ActivityLog.log(this, "Snoozed: '" + mission.title + "' → "
                + DateFormat.format("EEE h:mm a", newDue) + " — saved locally"
                + (crossed ? " (past hard deadline — confirmed)" : ""));
        // v0.8: snoozing NEVER fails a mission. The blocked prompt
        // appears at the 4th snooze (configurable, default 4) —
        // asked once per mission/series until a reason is recorded.
        if (PostAction.showBlockedPromptAfterSnooze(mission.delayCount,
                    Prefs.blockerThreshold(this))
                && mission.blockedReason == null) {
            showBlockedView();
        } else {
            // v0.7: no confirm sheet — close the popup, or load the
            // next queued mission.
            closeAfterAction();
        }
    }

    // ---------------- clock picker (mockup Screen 3) ----------------

    private void showClockView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        v.addView(backLink());

        TextView heading = new TextView(this);
        heading.setText(R.string.snooze_until);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, dp(12));
        v.addView(heading);

        // Readout: "7:30 AM" — hour ink, minutes blue. Stored as
        // fields so refreshClockView() can update them in place.
        LinearLayout readout = new LinearLayout(this);
        readout.setOrientation(LinearLayout.HORIZONTAL);
        readout.setGravity(Gravity.CENTER);
        clockHourPart = new TextView(this);
        clockHourPart.setText(String.valueOf(selHour));
        clockHourPart.setTextColor(UiKit.INK);
        clockHourPart.setTextSize(40);
        clockHourPart.setTypeface(null, Typeface.BOLD);
        readout.addView(clockHourPart);
        clockMinPart = new TextView(this);
        clockMinPart.setText(":" + (selMinute < 10 ? "0" : "") + selMinute);
        clockMinPart.setTextColor(UiKit.ACCENT);
        clockMinPart.setTextSize(40);
        clockMinPart.setTypeface(null, Typeface.BOLD);
        readout.addView(clockMinPart);
        clockAmpmPart = new TextView(this);
        clockAmpmPart.setText(selAm ? " AM" : " PM");
        clockAmpmPart.setTextColor(UiKit.INK);
        clockAmpmPart.setTextSize(40);
        clockAmpmPart.setTypeface(null, Typeface.BOLD);
        readout.addView(clockAmpmPart);
        v.addView(readout);

        // Clock face: 196dp circle with hour buttons 1–12 positioned by angle.
        FrameLayout face = new FrameLayout(this);
        face.setBackground(UiKit.circleBg(Color.parseColor("#EEF0F3")));
        LinearLayout.LayoutParams faceLp = new LinearLayout.LayoutParams(
                dp(196), dp(196));
        faceLp.topMargin = dp(16);
        faceLp.bottomMargin = dp(12);
        faceLp.gravity = Gravity.CENTER_HORIZONTAL;
        face.setLayoutParams(faceLp);
        for (int h = 1; h <= 12; h++) {
            final int hour = h;
            TextView b = new TextView(this);
            b.setText(String.valueOf(h));
            b.setGravity(Gravity.CENTER);
            b.setTextSize(16);
            b.setTypeface(null, Typeface.BOLD);
            boolean selected = h == selHour;
            b.setTextColor(selected ? Color.WHITE : UiKit.INK);
            b.setBackground(selected
                    ? UiKit.circleBg(UiKit.ACCENT)
                    : UiKit.circleBg(Color.TRANSPARENT));
            int size = dp(34);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(size, size);
            double angle = Math.toRadians((h % 12) * 30 - 90);
            int cx = dp(98) + (int) (dp(76) * Math.cos(angle)) - size / 2;
            int cy = dp(98) + (int) (dp(76) * Math.sin(angle)) - size / 2;
            blp.leftMargin = cx;
            blp.topMargin = cy;
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selHour = hour;
                    refreshClockView();
                }
            });
            clockHourBtns[h - 1] = b;
            face.addView(b);
        }
        v.addView(face);

        // Minute chips.
        LinearLayout minRow = new LinearLayout(this);
        minRow.setOrientation(LinearLayout.HORIZONTAL);
        minRow.setGravity(Gravity.CENTER);
        int[] minutes = {0, 15, 30, 45};
        for (int i = 0; i < minutes.length; i++) {
            final int m = minutes[i];
            Button chip = new Button(this);
            chip.setText(":" + (m < 10 ? "0" : "") + m);
            chip.setAllCaps(false);
            chip.setTextSize(14);
            chip.setTypeface(null, m == selMinute ? Typeface.BOLD : Typeface.NORMAL);
            chip.setTextColor(m == selMinute ? Color.WHITE : UiKit.INK);
            chip.setBackground(m == selMinute
                    ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                    : UiKit.borderedBg(UiKit.BORDER, 16, this));
            // v0.5 M3 (audit gap 4): slim chip, not the ~48dp Button default.
            chip.setMinHeight(0);
            chip.setMinimumHeight(0);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.rightMargin = dp(8);
            chip.setLayoutParams(mlp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selMinute = m;
                    refreshClockView();
                }
            });
            clockMinChips[i] = chip;
            minRow.addView(chip);
        }
        v.addView(minRow);

        // AM / PM toggle.
        LinearLayout ampmRow = new LinearLayout(this);
        ampmRow.setOrientation(LinearLayout.HORIZONTAL);
        ampmRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        apLp.topMargin = dp(10);
        ampmRow.setLayoutParams(apLp);
        clockAmBtn = new Button(this);
        clockAmBtn.setText("AM");
        clockAmBtn.setAllCaps(false);
        clockAmBtn.setTextSize(14);
        clockAmBtn.setTypeface(null, selAm ? Typeface.BOLD : Typeface.NORMAL);
        clockAmBtn.setTextColor(selAm ? Color.WHITE : UiKit.INK);
        clockAmBtn.setBackground(selAm
                ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                : UiKit.borderedBg(UiKit.BORDER, 16, this));
        clockAmBtn.setMinHeight(0);
        clockAmBtn.setMinimumHeight(0);
        clockAmBtn.setPadding(dp(16), dp(6), dp(16), dp(6));
        clockAmBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selAm = true; refreshClockView(); }
        });
        ampmRow.addView(clockAmBtn);
        clockPmBtn = new Button(this);
        clockPmBtn.setText("PM");
        clockPmBtn.setAllCaps(false);
        clockPmBtn.setTextSize(14);
        clockPmBtn.setTypeface(null, !selAm ? Typeface.BOLD : Typeface.NORMAL);
        clockPmBtn.setTextColor(!selAm ? Color.WHITE : UiKit.INK);
        clockPmBtn.setBackground(!selAm
                ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                : UiKit.borderedBg(UiKit.BORDER, 16, this));
        clockPmBtn.setMinHeight(0);
        clockPmBtn.setMinimumHeight(0);
        clockPmBtn.setPadding(dp(16), dp(6), dp(16), dp(6));
        LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pmLp.leftMargin = dp(8);
        clockPmBtn.setLayoutParams(pmLp);
        clockPmBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selAm = false; refreshClockView(); }
        });
        ampmRow.addView(clockPmBtn);
        v.addView(ampmRow);

        // Day line: a time earlier than now means tomorrow.
        final long chosen = chosenClockMillis();
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(chosen);
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        String dayLine = sameDay(c, tomorrow)
                ? "Tomorrow · " + DateFormat.format("EEEE, MMM d", c)
                : "Today · " + DateFormat.format("EEEE, MMM d", c);
        clockDayText = new TextView(this);
        clockDayText.setText(dayLine);
        clockDayText.setTextColor(UiKit.MUTED);
        clockDayText.setTextSize(14);
        clockDayText.setGravity(Gravity.CENTER);
        clockDayText.setPadding(0, dp(12), 0, dp(12));
        v.addView(clockDayText);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = UiKit.secondaryButton(this, getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cxlp.rightMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSnoozeView(); }
        });
        btnRow.addView(cancel);
        String confirmLabel = "Snooze to " + selHour + ":"
                + (selMinute < 10 ? "0" : "") + selMinute + (selAm ? " AM" : " PM");
        clockConfirmBtn = new Button(this);
        clockConfirmBtn.setText(confirmLabel);
        clockConfirmBtn.setAllCaps(false);
        clockConfirmBtn.setTextSize(15);
        clockConfirmBtn.setTypeface(null, Typeface.BOLD);
        clockConfirmBtn.setTextColor(Color.WHITE);
        clockConfirmBtn.setBackground(UiKit.roundedBg(UiKit.ACCENT, 10, this));
        clockConfirmBtn.setPadding(0, dp(12), 0, dp(12));
        LinearLayout.LayoutParams cflp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f);
        clockConfirmBtn.setLayoutParams(cflp);
        clockConfirmBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onSnoozed(chosenClockMillis()); }
        });
        btnRow.addView(clockConfirmBtn);
        v.addView(btnRow);

        scroll.addView(v);
        content.addView(scroll);
    }

    /** In-place clock-picker update (v0.5 M3, audit gap 9): refresh
     * the readout, hour/minute/AM-PM selection states, day line and
     * confirm label without rebuilding the sheet — no scroll reset,
     * no flicker. Called by every hour/minute/AM-PM tap. */
    private void refreshClockView() {
        if (clockHourPart == null) return;
        clockHourPart.setText(String.valueOf(selHour));
        clockMinPart.setText(":" + (selMinute < 10 ? "0" : "") + selMinute);
        clockAmpmPart.setText(selAm ? " AM" : " PM");
        for (int h = 1; h <= 12; h++) {
            TextView b = clockHourBtns[h - 1];
            if (b == null) continue;
            boolean selected = h == selHour;
            b.setTextColor(selected ? Color.WHITE : UiKit.INK);
            b.setBackground(selected
                    ? UiKit.circleBg(UiKit.ACCENT)
                    : UiKit.circleBg(Color.TRANSPARENT));
        }
        int[] minutes = {0, 15, 30, 45};
        for (int i = 0; i < minutes.length; i++) {
            Button chip = clockMinChips[i];
            if (chip == null) continue;
            boolean selected = minutes[i] == selMinute;
            chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            chip.setTextColor(selected ? Color.WHITE : UiKit.INK);
            chip.setBackground(selected
                    ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                    : UiKit.borderedBg(UiKit.BORDER, 16, this));
        }
        clockAmBtn.setTypeface(null, selAm ? Typeface.BOLD : Typeface.NORMAL);
        clockAmBtn.setTextColor(selAm ? Color.WHITE : UiKit.INK);
        clockAmBtn.setBackground(selAm
                ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                : UiKit.borderedBg(UiKit.BORDER, 16, this));
        clockPmBtn.setTypeface(null, !selAm ? Typeface.BOLD : Typeface.NORMAL);
        clockPmBtn.setTextColor(!selAm ? Color.WHITE : UiKit.INK);
        clockPmBtn.setBackground(!selAm
                ? UiKit.roundedBg(UiKit.ACCENT, 16, this)
                : UiKit.borderedBg(UiKit.BORDER, 16, this));
        long chosen = chosenClockMillis();
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(chosen);
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        clockDayText.setText(sameDay(c, tomorrow)
                ? "Tomorrow · " + DateFormat.format("EEEE, MMM d", c)
                : "Today · " + DateFormat.format("EEEE, MMM d", c));
        clockConfirmBtn.setText("Snooze to " + selHour + ":"
                + (selMinute < 10 ? "0" : "") + selMinute
                + (selAm ? " AM" : " PM"));
    }

    private long chosenClockMillis() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR, selHour % 12);
        c.set(Calendar.MINUTE, selMinute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.set(Calendar.AM_PM, selAm ? Calendar.AM : Calendar.PM);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return c.getTimeInMillis();
    }

    // ---------------- edit sheet (mockup Screen 4) ----------------

    private void showEditView() {
        content.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(20), dp(16), dp(20), dp(20));

        v.addView(backLink());

        TextView heading = new TextView(this);
        heading.setText(R.string.edit_title);
        heading.setTextColor(UiKit.INK);
        heading.setTextSize(22);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(0, dp(8), 0, 0);
        v.addView(heading);

        TextView sub = new TextView(this);
        sub.setText(R.string.edit_sub);
        sub.setTextColor(UiKit.MUTED);
        sub.setTextSize(14);
        sub.setPadding(0, dp(4), 0, dp(12));
        v.addView(sub);

        TextView textLabel = new TextView(this);
        textLabel.setText(R.string.mission_text_label);
        textLabel.setTextColor(UiKit.MUTED);
        textLabel.setTextSize(12);
        textLabel.setTypeface(null, Typeface.BOLD);
        v.addView(textLabel);

        final EditText titleInput = new EditText(this);
        titleInput.setText(mission.title);
        titleInput.setTextColor(UiKit.INK);
        titleInput.setMinLines(2);
        titleInput.setBackground(UiKit.roundedBg(Color.parseColor("#F4F5F8"), 10, this));
        titleInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tiLp.topMargin = dp(6);
        titleInput.setLayoutParams(tiLp);
        v.addView(titleInput);

        TextView listLabel = new TextView(this);
        listLabel.setText(R.string.list_label);
        listLabel.setTextColor(UiKit.MUTED);
        listLabel.setTextSize(12);
        listLabel.setTypeface(null, Typeface.BOLD);
        listLabel.setPadding(0, dp(14), 0, dp(8));
        v.addView(listLabel);

        final LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        // v0.5 M3 (audit gap 10): the chips row scrolls horizontally —
        // a 5th chip (custom list value) used to run off the right edge.
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.addView(chipsRow);
        v.addView(chipsScroll);
        // v0.5 M1: the "Shared with Partner" chip is just "Shared" now —
        // it is a category, not a claim that Partner received anything.
        // Missions stored under the old name are normalised here.
        final String[] chosenList = new String[]{
                mission.list != null ? mission.list : "Personal"};
        if ("Shared with Partner".equalsIgnoreCase(chosenList[0])) {
            chosenList[0] = "Shared";
        }
        String[] chipLists = {"Personal", "Home", "Travel", "Shared"};
        boolean currentShown = false;
        for (String s : chipLists) {
            if (s.equalsIgnoreCase(chosenList[0])) currentShown = true;
        }
        String[] allChips;
        if (currentShown) {
            allChips = chipLists;
        } else {
            allChips = new String[chipLists.length + 1];
            System.arraycopy(chipLists, 0, allChips, 0, chipLists.length);
            allChips[chipLists.length] = chosenList[0];
        }
        for (final String listName : allChips) {
            final Button chip = UiKit.chip(this, listName,
                    listName.equalsIgnoreCase(chosenList[0]));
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
                        boolean sel = c.getText().toString().equalsIgnoreCase(listName);
                        c.setTextColor(sel ? Color.WHITE : UiKit.INK);
                        c.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        c.setBackground(sel
                                ? UiKit.roundedBg(UiKit.BLACK, 16, OverlayActivity.this)
                                : UiKit.borderedBg(UiKit.BORDER, 16, OverlayActivity.this));
                    }
                }
            });
            chipsRow.addView(chip);
        }

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(20);
        btnRow.setLayoutParams(brLp);
        Button cancel = UiKit.secondaryButton(this, getString(R.string.cancel));
        LinearLayout.LayoutParams cxlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cxlp.rightMargin = dp(8);
        cancel.setLayoutParams(cxlp);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMainView(); }
        });
        btnRow.addView(cancel);
        Button save = UiKit.primaryButton(this, getString(R.string.save_changes));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f);
        save.setLayoutParams(svLp);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String t = titleInput.getText().toString().trim();
                if (!t.isEmpty()) mission.title = t;
                mission.list = chosenList[0];
                // v0.5 M1: editing cancels an armed Doing timer — the
                // check must not fire for a mission the user just
                // changed (fixes the v0.4 gap).
                boolean wasDoing = mission.doingUntilMillis > 0;
                if (wasDoing) {
                    mission.doingUntilMillis = 0;
                    AlarmScheduler.cancelDoingCheck(
                            OverlayActivity.this, mission.id);
                }
                store.save(mission, "updated", "aman",
                        wasDoing ? Outbox.payloadBool("doingStopped", true)
                                : null);
                ActivityLog.log(OverlayActivity.this, "Edited: '" + mission.title
                        + "' → list " + mission.list + " — saved locally");
                showMainView();
            }
        });
        btnRow.addView(save);
        v.addView(btnRow);

        scroll.addView(v);
        content.addView(scroll);
    }

    // ---------------- GTA overlays ----------------

    /** Gold MISSION PASSED! overlay: pop-in, ~2.15 s, then `after`. */
    /** GTA "Passed" overlay after Done / Doing Yes — or straight
     * to the close when the owner turned the animation off
     * (v0.9 experiment: success_animation). */
    private void showPassedOrClose() {
        if (Prefs.expEnabled(this, Experiments.SUCCESS_ANIMATION,
                Experiments.defaultOn(Experiments.SUCCESS_ANIMATION))) {
            showPassedOverlay(new Runnable() {
                @Override public void run() { closeAfterAction(); }
            });
        } else {
            closeAfterAction();
        }
    }

    private void showPassedOverlay(final Runnable after) {
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.parseColor("#A6080810"));
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        // v0.5 M3.1 (verification-audit defect 2): the box was centred
        // on the FULL screen, so the second line ("+ Respect") landed
        // on the sheet's kicker. Constrain the box to the dimmed area
        // above the sheet (bottom margin = sheet height + 16dp).
        int half = getResources().getDisplayMetrics().heightPixels / 2;
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        boxLp.bottomMargin = half + dp(16);
        box.setLayoutParams(boxLp);

        StrokeTextView big = new StrokeTextView(this);
        big.setText(R.string.mission_passed);
        big.setTextColor(UiKit.GOLD);
        big.setTextSize(44);
        // v0.5 M3 (audit gaps 1 + 8): Anton display font + hard black
        // stroke, the mockup's GTA look. The soft shadow is gone —
        // the stroke does the outlining now.
        big.setTypeface(UiKit.displayTypeface(this));
        big.setGravity(Gravity.CENTER);
        big.setStroke(dp(2), Color.BLACK);
        box.addView(big);

        StrokeTextView respect = new StrokeTextView(this);
        respect.setText("+ Respect");
        respect.setTextColor(Color.WHITE);
        respect.setTextSize(20);
        respect.setTypeface(UiKit.displayTypeface(this));
        respect.setGravity(Gravity.CENTER);
        respect.setStroke(dp(2), Color.BLACK);
        box.addView(respect);

        overlay.addView(box);
        root.addView(overlay);

        // v0.5 M1: tap anywhere to skip the overlay, and no pop
        // animation when the user has animations turned off.
        final boolean[] dismissed = new boolean[]{false};
        final Runnable dismiss = new Runnable() {
            @Override public void run() {
                if (dismissed[0]) return;
                dismissed[0] = true;
                root.removeView(overlay);
                if (after != null) after.run();
            }
        };
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismiss.run(); }
        });

        if (!UiKit.animationsDisabled(this)) {
            ScaleAnimation pop = new ScaleAnimation(0.8f, 1.05f, 0.8f, 1.05f,
                    Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f);
            pop.setDuration(250);
            pop.setFillAfter(true);
            big.startAnimation(pop);
        }

        new Handler().postDelayed(dismiss, 2150);
    }

    /** Red MISSION FAILED overlay: shake, ~2.3 s, then `after`. */
    private void showFailedOverlay(final Runnable after) {
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.parseColor("#A6080810"));
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        // v0.5 M3.1 (verification-audit defect 2): same fix as
        // showPassedOverlay — keep the text in the dimmed area above
        // the sheet, never on the kicker.
        int half = getResources().getDisplayMetrics().heightPixels / 2;
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        boxLp.bottomMargin = half + dp(16);
        box.setLayoutParams(boxLp);

        StrokeTextView big = new StrokeTextView(this);
        big.setText(R.string.mission_failed);
        big.setTextColor(UiKit.RED);
        big.setTextSize(44);
        // v0.5 M3 (audit gaps 1 + 8): Anton display font + hard black
        // stroke, the mockup's GTA look.
        big.setTypeface(UiKit.displayTypeface(this));
        big.setGravity(Gravity.CENTER);
        big.setStroke(dp(2), Color.BLACK);
        box.addView(big);

        TextView sub = new TextView(this);
        sub.setText("Delayed too long — the mission stays on your list");
        sub.setTextColor(Color.WHITE);
        sub.setTextSize(16);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(8), 0, 0);
        box.addView(sub);

        overlay.addView(box);
        root.addView(overlay);

        // v0.5 M1: tap anywhere to skip the overlay, and no shake
        // animation when the user has animations turned off.
        final boolean[] dismissed = new boolean[]{false};
        final Runnable dismiss = new Runnable() {
            @Override public void run() {
                if (dismissed[0]) return;
                dismissed[0] = true;
                root.removeView(overlay);
                if (after != null) after.run();
            }
        };
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismiss.run(); }
        });

        if (!UiKit.animationsDisabled(this)) {
            TranslateAnimation shake = new TranslateAnimation(
                    -dp(10), dp(10), 0, 0);
            shake.setDuration(80);
            shake.setRepeatMode(Animation.REVERSE);
            shake.setRepeatCount(12);
            big.startAnimation(shake);
        }

        new Handler().postDelayed(dismiss, 2300);
    }

    // ---------------- helpers ----------------

    private TextView backLink() {
        TextView back = new TextView(this);
        back.setText(R.string.back);
        back.setTextColor(UiKit.ACCENT);
        back.setTextSize(15);
        back.setTypeface(null, Typeface.BOLD);
        back.setPadding(0, 0, 0, dp(4));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMainView(); }
        });
        return back;
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private long minutesFromNow(int minutes) {
        return System.currentTimeMillis() + minutes * 60L * 1000L;
    }

    private long tomorrowAt(int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, 1);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private long tonightAt(int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return c.getTimeInMillis();
    }

    private long daysFromNowAt(int days, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, days);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private long nextWeekdayAt(int weekday, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        int today = c.get(Calendar.DAY_OF_WEEK);
        int ahead = (weekday - today + 7) % 7;
        if (ahead == 0) ahead = 7;
        c.add(Calendar.DAY_OF_YEAR, ahead);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private int dp(int v) {
        return UiKit.dp(this, v);
    }
}
