package com.example.reminders;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * A potential mission (v0.5 M4, first-response §4.5): a candidate
 * mission Anton knows about that User has not yet accepted,
 * scheduled, or rejected. Inert by design — a potential never fires,
 * never pops up, never counts as overdue or failed, and has no
 * alarms. It becomes a mission only when User converts it.
 *
 * Pure Java (no Android imports) so the sort / slug / state logic
 * is host-testable (test/PotentialTest.java). Persistence lives in
 * PotentialStore (SQLite, MissionDbHelper schema v2).
 *
 * States: pending / converted / dismissed-done / dismissed-not-doing
 * / parked (v0.8 §2). Parked items are out of the triage list until
 * their parked_until passes, then they resurface to pending on app
 * open (never as a popup). Dismissed items stay viewable under a
 * filter and restorable (potential_restored). A dismissed sourceRef
 * is NEVER re-proposed on re-seed (R13) — PotentialStore.seed()
 * refuses to insert a row whose sourceRef already exists in ANY
 * state.
 */
public class Potential {
    public static final String STATE_PENDING = "pending";
    public static final String STATE_CONVERTED = "converted";
    public static final String STATE_DISMISSED_DONE = "dismissed-done";
    public static final String STATE_DISMISSED_NOT_DOING = "dismissed-not-doing";
    /** v0.8 §2: parked until parked_until, then resurfaces to
     * pending. Never a popup. */
    public static final String STATE_PARKED = "parked";

    /** Delete reasons (Q12): two explicit outcomes, never one
     * ambiguous button. Swipe right = already-done, left = not-doing. */
    public static final String REASON_ALREADY_DONE = "already-done";
    public static final String REASON_NOT_DOING = "not-doing";

    public static final String SOURCE_OPEN_ITEMS = "open-items-2026-11-28";
    public static final String SOURCE_USER = "user";
    public static final String SOURCE_ANTON = "anton-proposal";

    /** Local SQLite row id (0 = not stored yet). */
    public long id;
    /** Stable id: "pot-" + sourceRef slug. Worker-assigned canonical
     * ids replace this only if a Worker ever assigns one; the
     * sourceRef stays the dedup key either way. */
    public String potentialId;
    public String title;
    /** What Anton knows — source details + next step. */
    public String details;
    public String list;
    /** 0 = unknown (most open-items rows have no due date). */
    public long dueMillis;
    public String source;
    /** Dedup key: category+item slug (CSV) or tracked-item id. */
    public String sourceRef;
    public String state;
    public long revision;
    public long createdAt;
    /** v0.8 §2: park-until time (0 = not parked). When it passes,
     * the item resurfaces to pending on app open. */
    public long parkedUntilMillis;

    public Potential() {
        state = STATE_PENDING;
        revision = 1;
        createdAt = System.currentTimeMillis();
    }

    public boolean isPending() { return STATE_PENDING.equals(state); }
    public boolean isParked() { return STATE_PARKED.equals(state); }
    /** True when a parked item's time has come (resurface on open). */
    public boolean isParkDue(long nowMillis) {
        return STATE_PARKED.equals(state) && parkedUntilMillis > 0
                && parkedUntilMillis <= nowMillis;
    }
    public boolean isDismissed() {
        return STATE_DISMISSED_DONE.equals(state)
                || STATE_DISMISSED_NOT_DOING.equals(state);
    }

    /** Swipe right commits "Already done" (Q12). */
    public static String reasonForSwipeRight() { return REASON_ALREADY_DONE; }
    /** Swipe left commits "Not doing this" (Q12). */
    public static String reasonForSwipeLeft() { return REASON_NOT_DOING; }

    /** State for a delete reason code. */
    public static String stateForReason(String reason) {
        if (REASON_ALREADY_DONE.equals(reason)) return STATE_DISMISSED_DONE;
        return STATE_DISMISSED_NOT_DOING;
    }

    /** Apply a delete: returns the event type to record. */
    public String applyDelete(String reason) {
        state = stateForReason(reason);
        revision++;
        return "potential_deleted";
    }

    /** Apply a restore of a dismissed item: returns the event type. */
    public String applyRestore() {
        state = STATE_PENDING;
        revision++;
        return "potential_restored";
    }

    /** Apply a convert: returns the event type to record. */
    public String applyConvert() {
        state = STATE_CONVERTED;
        revision++;
        return "potential_converted";
    }

    /** Apply a park until `untilMillis`: returns the event type. */
    public String applyPark(long untilMillis) {
        state = STATE_PARKED;
        parkedUntilMillis = untilMillis;
        revision++;
        return "potential_parked";
    }

    /** Apply a resurface (park time passed): returns the event type. */
    public String applyResurface() {
        state = STATE_PENDING;
        parkedUntilMillis = 0;
        revision++;
        return "potential_resurfaced";
    }

    /**
     * Default triage sort (§4.5): due date ascending (dated first),
     * then age descending — the stale ones surface first, i.e.
     * oldest createdAt first among equal dues.
     */
    public static final Comparator<Potential> TRIAGE_SORT =
            new Comparator<Potential>() {
        @Override public int compare(Potential a, Potential b) {
            long da = a.dueMillis <= 0 ? Long.MAX_VALUE : a.dueMillis;
            long db = b.dueMillis <= 0 ? Long.MAX_VALUE : b.dueMillis;
            int c = Long.compare(da, db);
            if (c != 0) return c;
            return Long.compare(a.createdAt, b.createdAt);
        }
    };

    public static List<Potential> sorted(List<Potential> in) {
        List<Potential> out = new ArrayList<Potential>(in);
        Collections.sort(out, TRIAGE_SORT);
        return out;
    }

    /** URL-safe slug: lowercase, runs of non-alphanumerics become
     * one '-', trimmed, capped at 80 chars. */
    public static String slugify(String s) {
        if (s == null) return "";
        String lower = s.toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        boolean lastDash = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (ok) { sb.append(c); lastDash = false; }
            else if (!lastDash) { sb.append('-'); lastDash = true; }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        String out = sb.toString();
        return out.length() > 80 ? out.substring(0, 80) : out;
    }

    /** Stable CSV row key: "<category-slug>--<item-slug>". */
    public static String sourceRefFor(String category, String item) {
        return slugify(category) + "--" + slugify(item);
    }

    public static String potentialIdFor(String sourceRef) {
        return "pot-" + sourceRef;
    }
}
