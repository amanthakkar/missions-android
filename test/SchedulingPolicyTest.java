import com.example.reminders.SchedulingPolicy;
import com.example.reminders.SchedulingPolicy.ContextSnapshot;
import com.example.reminders.SchedulingPolicy.Decision;
import com.example.reminders.SchedulingPolicy.Input;

import java.util.Arrays;

/**
 * Host tests for the deterministic scheduling policy engine (v0.8,
 * brief §9–§10). Covers: fixed never moves; context mode waits with
 * a fallback; deadline-soon keeps + warns; max auto-defers surfaces;
 * unknown context keeps the preferred time; wrong context moves to
 * the next eligible slot; busy conflicts move; preferred-ok stays.
 * Usage: javac -d /tmp/schedulingtest <src>/SchedulingPolicy.java
 *        SchedulingPolicyTest.java && java -cp /tmp/schedulingtest
 *        SchedulingPolicyTest
 */
public class SchedulingPolicyTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    // A fixed "now": 2026-12-01 10:00 UTC.
    private static final long NOW = 1796119200000L;
    private static final long HOUR = 60L * 60L * 1000L;

    private static Input base() {
        Input in = new Input();
        in.mode = SchedulingPolicy.MODE_FLEXIBLE;
        in.preferredMillis = NOW + 2 * HOUR;
        in.nowMillis = NOW;
        in.preferredSlots = Arrays.asList("09:00", "12:00", "18:00");
        ContextSnapshot ctx = new ContextSnapshot();
        ctx.fresh = true;
        ctx.atHome = true;
        in.context = ctx;
        return in;
    }

    public static void main(String[] args) {
        // 1. Fixed mode never moves, whatever the context.
        Input fixed = base();
        fixed.mode = SchedulingPolicy.MODE_FIXED;
        fixed.context.atWork = true;
        fixed.context.atHome = false;
        fixed.contexts = "home";
        Decision d = SchedulingPolicy.decide(fixed);
        check("fixed: time stands", d.nextReminderMillis == fixed.preferredMillis);
        check("fixed: reason fixed",
                SchedulingPolicy.REASON_FIXED.equals(d.reason));
        check("fixed: never moved", !d.moved);

        // 2. Context mode waits with a fallback, never a clock time.
        Input ctxMode = base();
        ctxMode.mode = SchedulingPolicy.MODE_CONTEXT;
        Decision dc = SchedulingPolicy.decide(ctxMode);
        check("context: waiting", dc.waiting);
        check("context: no clock time", dc.nextReminderMillis == 0);
        check("context: fallback is +24h",
                dc.fallbackMillis == NOW + 24 * HOUR);
        check("context: reason waiting-arrival",
                SchedulingPolicy.REASON_WAITING_ARRIVAL.equals(dc.reason));

        // 3. Deadline within the 1h buffer: keep + warn, never move.
        Input soon = base();
        soon.hardDeadlineMillis = NOW + 30 * 60L * 1000L;
        soon.preferredMillis = NOW + 15 * 60L * 1000L;
        Decision ds = SchedulingPolicy.decide(soon);
        check("deadline-soon: keeps preferred",
                ds.nextReminderMillis == soon.preferredMillis);
        check("deadline-soon: reason",
                SchedulingPolicy.REASON_DEADLINE_SOON.equals(ds.reason));
        check("deadline-soon: not moved", !ds.moved);

        // 4. Max auto-defers reached: surface, needs confirmation.
        Input maxed = base();
        maxed.autoDeferCount = 3;
        Decision dm = SchedulingPolicy.decide(maxed);
        check("max-defers: keeps preferred",
                dm.nextReminderMillis == maxed.preferredMillis);
        check("max-defers: needs confirmation", dm.needsConfirmation);
        check("max-defers: reason",
                SchedulingPolicy.REASON_MAX_DEFERS.equals(dm.reason));

        // 5. Unknown/stale context: keep preferred, say so.
        Input unknown = base();
        unknown.context.fresh = false;
        Decision du = SchedulingPolicy.decide(unknown);
        check("unknown context: keeps preferred",
                du.nextReminderMillis == unknown.preferredMillis);
        check("unknown context: reason",
                SchedulingPolicy.REASON_UNKNOWN_CONTEXT.equals(du.reason));

        // 6. Wrong context (home-only mission, owner at work): moves
        // to the next eligible preferred slot, with undo info.
        Input wrong = base();
        wrong.contexts = "home";
        wrong.context.atHome = false;
        wrong.context.atWork = true;
        wrong.preferredMillis = NOW + 30 * 60L * 1000L; // 10:30
        Decision dw = SchedulingPolicy.decide(wrong);
        check("wrong context: moved", dw.moved);
        check("wrong context: reason",
                SchedulingPolicy.REASON_WRONG_CONTEXT.equals(dw.reason));
        check("wrong context: moved later than preferred",
                dw.nextReminderMillis > wrong.preferredMillis);
        check("wrong context: previous recorded for undo",
                dw.previousMillis == wrong.preferredMillis);

        // 7. Busy conflict at the preferred time: moves.
        Input busy = base();
        busy.estimatedMinutes = 30;
        busy.context.busy.add(new SchedulingPolicy.BusyInterval(
                NOW + 2 * HOUR - 15 * 60L * 1000L,
                NOW + 3 * HOUR, "Meeting"));
        Decision db = SchedulingPolicy.decide(busy);
        check("busy: moved", db.moved);
        check("busy: reason",
                SchedulingPolicy.REASON_BUSY.equals(db.reason));

        // 8. Preferred time fine: stays, no confirmation.
        Decision ok = SchedulingPolicy.decide(base());
        check("preferred-ok: stays",
                ok.nextReminderMillis == base().preferredMillis);
        check("preferred-ok: reason",
                SchedulingPolicy.REASON_PREFERRED_OK.equals(ok.reason));
        check("preferred-ok: no confirmation", !ok.needsConfirmation);

        // 9. Never schedules past the latest safe start
        // (deadline - buffer).
        Input late = base();
        late.hardDeadlineMillis = NOW + 2 * HOUR;
        late.preferredMillis = NOW + 5 * HOUR; // past the deadline
        Decision dl = SchedulingPolicy.decide(late);
        check("never past latest safe start",
                dl.nextReminderMillis <= late.hardDeadlineMillis - HOUR);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
