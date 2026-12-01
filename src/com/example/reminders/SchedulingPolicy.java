package com.example.reminders;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Context-aware scheduling policy (v0.8, brief §9–§10). Pure Java —
 * no Android imports, host-testable (test/SchedulingPolicyTest.java).
 *
 * One deterministic function: given a mission, the current time, the
 * owner's mode/context snapshot and the known commitments, decide the
 * next reminder (or a waiting condition) and WHY. Every decision
 * carries a reason code and, when the time moved, the previous time
 * so the UI can offer undo. Automatic deferrals are bounded, never
 * move a hard deadline, never count as a user snooze/failure, and
 * never postpone forever: when no safe slot exists the policy
 * surfaces a conflict instead of silently moving past the deadline.
 *
 * Modes:
 *  - fixed: never silently move. The preferred time stands even when
 *    context disagrees; the owner moves it by hand.
 *  - flexible: may move within approved bounds (preferred slots,
 *    latest safe start, max auto-deferrals). The default for new
 *    missions without a hard deadline.
 *  - context: triggered — e.g. "when I get home". Produces a
 *    WAITING condition with a fallback review time; the reminder
 *    fires after arrival dwell + delay, or at the fallback.
 *
 * Context snapshot: the caller supplies what it knows (current mode,
 * home/work state, busy intervals, freshness). Stale or missing
 * context is treated as UNKNOWN — the policy then keeps the preferred
 * time and says so, never guessing availability (§9).
 */
public final class SchedulingPolicy {
    private SchedulingPolicy() {}

    public static final String MODE_FIXED = "fixed";
    public static final String MODE_FLEXIBLE = "flexible";
    public static final String MODE_CONTEXT = "context";

    /** Reason codes for a decision (shown in history + UI). */
    public static final String REASON_FIXED = "fixed";
    public static final String REASON_PREFERRED_OK = "preferred-ok";
    public static final String REASON_AT_WORK = "at-work";
    public static final String REASON_BUSY = "busy-conflict";
    public static final String REASON_WRONG_CONTEXT = "wrong-context";
    public static final String REASON_WAITING_ARRIVAL = "waiting-arrival";
    public static final String REASON_NO_SAFE_SLOT = "no-safe-slot";
    public static final String REASON_DEADLINE_SOON = "deadline-soon";
    public static final String REASON_UNKNOWN_CONTEXT = "unknown-context";
    public static final String REASON_MAX_DEFERS = "max-defers-reached";

    /** Default bounds (configurable by the owner in Profile). */
    public static final int DEFAULT_MAX_AUTO_DEFERS = 3;
    /** Latest safe start: at least this long before the hard deadline. */
    public static final long DEFAULT_DEADLINE_BUFFER_MILLIS = 60L * 60L * 1000L;
    /** Arrival-triggered fallback: review at this time if arrival
     * is never detected (next morning 9 AM local, computed by caller). */
    public static final long ARRIVAL_FALLBACK_HOURS = 24L;

    /** One known commitment window (from Muse/Gmail context). */
    public static final class BusyInterval {
        public final long startMillis;
        public final long endMillis;
        public final String label;

        public BusyInterval(long startMillis, long endMillis, String label) {
            this.startMillis = startMillis;
            this.endMillis = endMillis;
            this.label = label == null ? "" : label;
        }

        public boolean contains(long t) {
            return t >= startMillis && t < endMillis;
        }
    }

    /** What the app knows about the owner's situation right now.
     * Any field may be unknown (null/0/false) — unknown is a real
     * input, not an error. */
    public static final class ContextSnapshot {
        /** Current manual mode: "home" | "work" | "focus" | "rest" | null. */
        public String mode;
        /** True when the owner is known to be at home (geofence). */
        public boolean atHome;
        /** True when the owner is known to be at work (geofence). */
        public boolean atWork;
        /** True when the location/mode data is fresh; false = stale. */
        public boolean fresh;
        /** Known busy intervals (meetings, appointments). */
        public List<BusyInterval> busy = new ArrayList<BusyInterval>();

        public ContextSnapshot() {}
    }

    /** Inputs to one policy decision. */
    public static final class Input {
        /** Scheduling mode (fixed/flexible/context). */
        public String mode;
        /** Preferred reminder time (the owner's default). */
        public long preferredMillis;
        /** Hard deadline (0 = none). Never moved, never crossed. */
        public long hardDeadlineMillis;
        /** Earliest start (0 = none). */
        public long earliestStartMillis;
        /** Latest safe start (0 = derived: deadline - buffer). */
        public long latestSafeStartMillis;
        /** Estimated duration in minutes (0 = unknown). */
        public int estimatedMinutes;
        /** Allowed contexts, comma-separated ("home,work"). Empty = any. */
        public String contexts;
        /** Preferred slots as "HH:MM" local times, e.g. {"09:00","12:00","18:00"}.
         * Empty = any time of day is acceptable. */
        public List<String> preferredSlots = new ArrayList<String>();
        /** Maximum automatic deferrals for this occurrence. */
        public int maxAutoDefers = DEFAULT_MAX_AUTO_DEFERS;
        /** Automatic deferrals already used on this occurrence. */
        public int autoDeferCount;
        /** Current time. */
        public long nowMillis;
        /** Context snapshot (may be stale/unknown). */
        public ContextSnapshot context;
        /** Fallback review time for context-triggered waits. */
        public long arrivalFallbackMillis;
        /** Deadline buffer (0 = default 1 h). */
        public long deadlineBufferMillis;
    }

    /** One policy decision. */
    public static final class Decision {
        /** The next reminder time, or 0 when WAITING (context mode). */
        public long nextReminderMillis;
        /** True when the mission waits for a context trigger. */
        public boolean waiting;
        /** Human-readable waiting condition, e.g. "when home". */
        public String waitingCondition;
        /** Fallback review time when waiting (0 = none). */
        public long fallbackMillis;
        /** Reason code (REASON_*). */
        public String reason;
        /** Plain-words explanation for history/UI. */
        public String explanation;
        /** True when the owner should confirm before applying. */
        public boolean needsConfirmation;
        /** The previous reminder time (for undo), 0 when unchanged. */
        public long previousMillis;
        /** True when this decision moved the time automatically. */
        public boolean moved;

        public Decision() {}
    }

    /** The single decision function. Never throws on bad input:
     * unparseable slots are skipped, unknown modes behave as fixed. */
    public static Decision decide(Input in) {
        Decision d = new Decision();
        long now = in.nowMillis;
        long buffer = in.deadlineBufferMillis > 0
                ? in.deadlineBufferMillis : DEFAULT_DEADLINE_BUFFER_MILLIS;
        long latestSafe = in.latestSafeStartMillis > 0
                ? in.latestSafeStartMillis
                : (in.hardDeadlineMillis > 0
                        ? in.hardDeadlineMillis - buffer : Long.MAX_VALUE);

        // Context-triggered missions wait; they never get a clock time
        // from the policy. The fallback keeps them from being lost.
        if (MODE_CONTEXT.equals(in.mode)) {
            d.waiting = true;
            d.waitingCondition = "when home";
            d.fallbackMillis = in.arrivalFallbackMillis > 0
                    ? in.arrivalFallbackMillis
                    : now + ARRIVAL_FALLBACK_HOURS * 60L * 60L * 1000L;
            d.reason = REASON_WAITING_ARRIVAL;
            d.explanation = "Waiting for arrival home; reviews at the "
                    + "fallback time if arrival is never detected.";
            d.needsConfirmation = false;
            d.previousMillis = in.preferredMillis;
            d.nextReminderMillis = 0;
            return d;
        }

        // Fixed mode: the preferred time stands, whatever the context.
        if (!MODE_FLEXIBLE.equals(in.mode)) {
            d.nextReminderMillis = clampToSafe(in.preferredMillis, latestSafe, in);
            d.reason = REASON_FIXED;
            d.explanation = "Fixed time — never moved automatically.";
            d.needsConfirmation = false;
            d.previousMillis = 0;
            d.moved = false;
            return d;
        }

        // Flexible mode below.
        long preferred = in.preferredMillis;

        // A deadline within the buffer is "soon": do not move, warn.
        if (in.hardDeadlineMillis > 0
                && in.hardDeadlineMillis - now <= buffer
                && preferred <= in.hardDeadlineMillis) {
            d.nextReminderMillis = preferred;
            d.reason = REASON_DEADLINE_SOON;
            d.explanation = "Deadline is near — keeping the reminder "
                    + "and warning instead of moving it.";
            d.needsConfirmation = false;
            d.previousMillis = 0;
            d.moved = false;
            return d;
        }

        // Out of automatic deferrals: surface, don't postpone forever.
        if (in.autoDeferCount >= in.maxAutoDefers) {
            d.nextReminderMillis = preferred;
            d.reason = REASON_MAX_DEFERS;
            d.explanation = "Already moved automatically "
                    + in.autoDeferCount + " times — needs your call now.";
            d.needsConfirmation = true;
            d.previousMillis = 0;
            d.moved = false;
            return d;
        }

        // Stale or missing context: keep the preferred time, say so.
        ContextSnapshot ctx = in.context;
        boolean contextKnown = ctx != null && ctx.fresh;
        if (!contextKnown) {
            d.nextReminderMillis = clampToSafe(preferred, latestSafe, in);
            d.reason = REASON_UNKNOWN_CONTEXT;
            d.explanation = "Context is unknown or stale — keeping the "
                    + "preferred time rather than guessing.";
            d.needsConfirmation = false;
            d.previousMillis = 0;
            d.moved = false;
            return d;
        }

        // Wrong context: a home-only mission while at work (or vice versa).
        String need = requiredContext(in.contexts, ctx);
        if (need != null) {
            long moved = nextEligibleSlot(in, now, latestSafe);
            if (moved > 0) {
                return movedDecision(d, in, moved, REASON_WRONG_CONTEXT,
                        "Moved from the preferred time: needs " + need
                        + " context, and you are not there now.");
            }
            return conflictDecision(d, in, REASON_WRONG_CONTEXT,
                    "Needs " + need + " context but no safe slot exists "
                    + "before the deadline — needs your call.");
        }

        // Busy at the preferred time: move to the next free slot.
        if (isBusy(ctx, preferred, in.estimatedMinutes)) {
            long moved = nextEligibleSlot(in, now, latestSafe);
            if (moved > 0) {
                return movedDecision(d, in, moved, REASON_BUSY,
                        "Moved from the preferred time: it conflicts "
                        + "with a known commitment.");
            }
            return conflictDecision(d, in, REASON_BUSY,
                    "The preferred time conflicts and no safe slot "
                    + "exists before the deadline — needs your call.");
        }

        // Preferred time is fine.
        d.nextReminderMillis = clampToSafe(preferred, latestSafe, in);
        d.reason = REASON_PREFERRED_OK;
        d.explanation = "Preferred time works — no conflict, right context.";
        d.needsConfirmation = false;
        d.previousMillis = 0;
        d.moved = false;
        return d;
    }

    /** Which context the mission needs that the owner is not in, or
     * null when the current context satisfies the mission. */
    static String requiredContext(String contexts, ContextSnapshot ctx) {
        if (contexts == null || contexts.trim().isEmpty()) return null;
        String[] parts = contexts.split(",");
        boolean needsHome = false;
        boolean needsWork = false;
        for (String p : parts) {
            String t = p.trim().toLowerCase();
            if ("home".equals(t)) needsHome = true;
            if ("work".equals(t)) needsWork = true;
        }
        if (needsHome && !ctx.atHome) return "home";
        if (needsWork && !ctx.atWork) return "work";
        return null;
    }

    /** True when the preferred time overlaps a known busy interval
     * (mission duration counts: a 30-min mission starting 15 min
     * before a meeting conflicts). */
    static boolean isBusy(ContextSnapshot ctx, long preferred, int estMinutes) {
        if (ctx == null || ctx.busy == null) return false;
        long dur = estMinutes > 0 ? estMinutes * 60L * 1000L : 0L;
        long end = preferred + dur;
        for (BusyInterval b : ctx.busy) {
            if (preferred < b.endMillis && end > b.startMillis) return true;
        }
        return false;
    }

    /** Earliest preferred slot at/after `now` that is free, in the
     * right context and before the latest safe start. Returns 0 when
     * no slot qualifies. Preferred slots are "HH:MM" local times;
     * when none are configured, the next whole hour is the candidate. */
    static long nextEligibleSlot(Input in, long now, long latestSafe) {
        List<Long> candidates = new ArrayList<Long>();
        if (in.preferredSlots == null || in.preferredSlots.isEmpty()) {
            candidates.add(nextWholeHour(now));
        } else {
            for (String slot : in.preferredSlots) {
                Long t = slotTodayOrTomorrow(slot, now);
                if (t != null) candidates.add(t);
            }
            // Also consider tomorrow's slots (a late-evening conflict
            // may push to the morning).
            for (String slot : in.preferredSlots) {
                Long t = slotTomorrow(slot, now);
                if (t != null) candidates.add(t);
            }
        }
        java.util.Collections.sort(candidates);
        for (Long t : candidates) {
            if (t <= now) continue;
            if (t > latestSafe) continue;
            if (in.earliestStartMillis > 0 && t < in.earliestStartMillis) continue;
            if (isBusy(in.context, t, in.estimatedMinutes)) continue;
            return t;
        }
        return 0;
    }

    /** Next whole hour after `now` (e.g. 10:37 -> 11:00). */
    static long nextWholeHour(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.HOUR_OF_DAY, 1);
        return c.getTimeInMillis();
    }

    /** "HH:MM" today if still in the future, else tomorrow. Null when
     * unparseable. */
    static Long slotTodayOrTomorrow(String slot, long now) {
        Long today = slotOnDay(slot, now, 0);
        if (today == null) return null;
        if (today > now) return today;
        return slotOnDay(slot, now, 1);
    }

    static Long slotTomorrow(String slot, long now) {
        return slotOnDay(slot, now, 1);
    }

    static Long slotOnDay(String slot, long now, int dayOffset) {
        if (slot == null) return null;
        String[] parts = slot.trim().split(":");
        if (parts.length != 2) return null;
        try {
            int h = Integer.parseInt(parts[0]);
            int m = Integer.parseInt(parts[1]);
            if (h < 0 || h > 23 || m < 0 || m > 59) return null;
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(now);
            c.set(Calendar.HOUR_OF_DAY, h);
            c.set(Calendar.MINUTE, m);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            c.add(Calendar.DAY_OF_YEAR, dayOffset);
            return c.getTimeInMillis();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Clamp a time to the latest safe start: never schedule past it.
     * Returns the time unchanged when it is already safe. */
    static long clampToSafe(long t, long latestSafe, Input in) {
        if (t > latestSafe) return latestSafe == Long.MAX_VALUE ? t : latestSafe;
        return t;
    }

    private static Decision movedDecision(Decision d, Input in, long moved,
                                          String reason, String explanation) {
        d.nextReminderMillis = moved;
        d.reason = reason;
        d.explanation = explanation;
        d.needsConfirmation = false;
        d.previousMillis = in.preferredMillis;
        d.moved = true;
        d.waiting = false;
        d.fallbackMillis = 0;
        return d;
    }

    private static Decision conflictDecision(Decision d, Input in,
                                             String reason, String explanation) {
        d.nextReminderMillis = in.preferredMillis;
        d.reason = reason;
        d.explanation = explanation;
        d.needsConfirmation = true;
        d.previousMillis = 0;
        d.moved = false;
        d.waiting = false;
        d.fallbackMillis = 0;
        return d;
    }

    /** Plain-words label for a reason code (history + UI). */
    public static String reasonLabel(String reason) {
        if (REASON_FIXED.equals(reason)) return "Fixed time";
        if (REASON_PREFERRED_OK.equals(reason)) return "Preferred time works";
        if (REASON_AT_WORK.equals(reason)) return "At work";
        if (REASON_BUSY.equals(reason)) return "Busy at that time";
        if (REASON_WRONG_CONTEXT.equals(reason)) return "Wrong place";
        if (REASON_WAITING_ARRIVAL.equals(reason)) return "Waiting for arrival";
        if (REASON_NO_SAFE_SLOT.equals(reason)) return "No safe slot";
        if (REASON_DEADLINE_SOON.equals(reason)) return "Deadline near";
        if (REASON_UNKNOWN_CONTEXT.equals(reason)) return "Context unknown";
        if (REASON_MAX_DEFERS.equals(reason)) return "Moved enough already";
        return reason == null ? "" : reason;
    }
}
