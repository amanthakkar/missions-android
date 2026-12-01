package com.example.reminders;

/**
 * Home-routine trigger logic (v0.8, brief §3). Pure Java — no
 * Android imports, host-testable (test/RoutineEngineTest.java).
 *
 * Two routines:
 *  - Arrival: when the owner returns home, wait 10–15 minutes after
 *    arrival, then present a household walkthrough mission. One
 *    occurrence per genuine arrival: GPS jitter, brief drive-bys
 *    and repeated geofence events must not fire it twice. Dwell
 *    (still home after the delay) + cooldown enforce that.
 *  - Nightly 9 PM: one popup with an editable reusable checklist
 *    (water bottles, dishwasher, sofa, toilet, clothes, washing
 *    machine, balcony, trash), per-item complete/skip/not-needed,
 *    history preserved.
 *
 * This class holds only the decision math. Android wiring (geofence
 * registration, alarms, receivers) lives in RoutineScheduler /
 * GeofenceReceiver / NightRoutineReceiver; persistence lives in
 * RoutineStore. Trigger history is a first-class record so the
 * owner can see why a routine fired — or why it did not.
 */
public final class RoutineEngine {
    private RoutineEngine() {}

    /** Default arrival delay: 10–15 min after arrival (brief §3).
     * Configurable in Profile; the midpoint is the default. */
    public static final long DEFAULT_ARRIVAL_DELAY_MILLIS = 12L * 60L * 1000L;
    public static final long MIN_ARRIVAL_DELAY_MILLIS = 10L * 60L * 1000L;
    public static final long MAX_ARRIVAL_DELAY_MILLIS = 15L * 60L * 1000L;
    /** Minimum gap between two arrival-routine occurrences. */
    public static final long DEFAULT_ARRIVAL_COOLDOWN_MILLIS = 4L * 60L * 60L * 1000L;
    /** A geofence exit within this window of entry is a drive-by /
     * jitter, not a genuine arrival. */
    public static final long MIN_DWELL_MILLIS = 5L * 60L * 1000L;
    /** Nightly routine local time: 9 PM. */
    public static final int NIGHT_HOUR = 21;
    public static final int NIGHT_MINUTE = 0;

    /** Default nightly checklist template (§3): the owner grows
     * this list over time; it is editable in Profile. */
    public static final String[] DEFAULT_NIGHT_CHECKLIST = {
            "Fill water bottles",
            "Check the dishwasher",
            "Check the sofa",
            "Check the toilet",
            "Clothes — put away / laundry",
            "Check the washing machine",
            "Check the balcony",
            "Take out the trash"
    };

    /** Per-item outcomes for one routine run. */
    public static final String OUTCOME_DONE = "done";
    public static final String OUTCOME_SKIP = "skip";
    public static final String OUTCOME_NOT_NEEDED = "not-needed";
    public static final String OUTCOME_PENDING = "pending";

    public static boolean isValidOutcome(String o) {
        return OUTCOME_DONE.equals(o) || OUTCOME_SKIP.equals(o)
                || OUTCOME_NOT_NEEDED.equals(o) || OUTCOME_PENDING.equals(o);
    }

    /** Arrival decision inputs. */
    public static final class ArrivalInput {
        /** When the geofence entry was observed. */
        public long entryMillis;
        /** When the owner was last seen still inside (dwell check). */
        public long lastSeenInsideMillis;
        /** When the last arrival routine fired (0 = never). */
        public long lastFiredMillis;
        /** Current time. */
        public long nowMillis;
        /** Configured delay after arrival (clamped to 10–15 min). */
        public long delayMillis = DEFAULT_ARRIVAL_DELAY_MILLIS;
        /** Configured cooldown between occurrences. */
        public long cooldownMillis = DEFAULT_ARRIVAL_COOLDOWN_MILLIS;
    }

    /** Arrival decision outputs. */
    public static final class ArrivalDecision {
        /** Fire the routine now. */
        public boolean fire;
        /** When it should fire (entry + delay), 0 when never. */
        public long fireAtMillis;
        /** Why not (plain words, for the trigger history). */
        public String suppressedReason;
    }

    /** Decide whether an arrival should produce a routine occurrence.
     * Rules, in order: cooldown (one per genuine arrival); dwell
     * (still home after the delay — a drive-by that left within
     * MIN_DWELL never counts); delay elapsed. */
    public static ArrivalDecision decideArrival(ArrivalInput in) {
        ArrivalDecision d = new ArrivalDecision();
        long delay = clamp(in.delayMillis,
                MIN_ARRIVAL_DELAY_MILLIS, MAX_ARRIVAL_DELAY_MILLIS);
        long fireAt = in.entryMillis + delay;
        d.fireAtMillis = fireAt;

        if (in.lastFiredMillis > 0
                && in.entryMillis - in.lastFiredMillis < in.cooldownMillis) {
            d.fire = false;
            d.suppressedReason = "Cooldown — a routine already fired "
                    + "recently for this arrival window.";
            return d;
        }
        // Dwell: the owner must still be inside at fire time. The
        // caller re-checks at fireAt; here we reject entries whose
        // last-seen-inside is already older than the dwell floor.
        if (in.lastSeenInsideMillis > 0
                && in.lastSeenInsideMillis - in.entryMillis < MIN_DWELL_MILLIS
                && in.nowMillis > in.entryMillis + MIN_DWELL_MILLIS) {
            d.fire = false;
            d.suppressedReason = "Left too quickly — looks like a "
                    + "drive-by, not a genuine arrival.";
            return d;
        }
        if (in.nowMillis < fireAt) {
            d.fire = false;
            d.suppressedReason = "Waiting — routine fires "
                    + ((fireAt - in.nowMillis) / 60000L) + " min after arrival.";
            return d;
        }
        d.fire = true;
        d.suppressedReason = null;
        return d;
    }

    /** Next 9 PM local run after `now` (today when still ahead). */
    public static long nextNightRun(long now) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(java.util.Calendar.HOUR_OF_DAY, NIGHT_HOUR);
        c.set(java.util.Calendar.MINUTE, NIGHT_MINUTE);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= now) c.add(java.util.Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }

    /** True when a night-run at `runMillis` is a duplicate of an
     * already-recorded run (same calendar day): one popup per night,
     * not one per alarm/reboot. */
    public static boolean isDuplicateNightRun(long runMillis, long lastRunMillis) {
        if (lastRunMillis <= 0) return false;
        java.util.Calendar a = java.util.Calendar.getInstance();
        a.setTimeInMillis(runMillis);
        java.util.Calendar b = java.util.Calendar.getInstance();
        b.setTimeInMillis(lastRunMillis);
        return a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)
                && a.get(java.util.Calendar.DAY_OF_YEAR)
                        == b.get(java.util.Calendar.DAY_OF_YEAR);
    }

    /** Clamp a delay into the brief's 10–15 minute band. */
    public static long clamp(long v, long min, long max) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }

    /** Serialise a checklist template (labels joined by \n). */
    public static String serializeTemplate(String[] labels) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < labels.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(labels[i]);
        }
        return sb.toString();
    }

    /** Parse a template back into labels (blank lines dropped). */
    public static String[] parseTemplate(String raw) {
        if (raw == null || raw.trim().isEmpty()) return DEFAULT_NIGHT_CHECKLIST.clone();
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        if (out.isEmpty()) return DEFAULT_NIGHT_CHECKLIST.clone();
        return out.toArray(new String[0]);
    }
}
