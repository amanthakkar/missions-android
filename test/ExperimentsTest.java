import com.example.reminders.Experiments;

import java.util.HashMap;
import java.util.Map;

/**
 * Host tests for the Experiments registry (v0.9, scope 4).
 * Covers: every experiment has a stable id and a default, the
 * defaults are the shipped behaviour (vibrate on, picks on,
 * Passed animation on, extra snooze slots off), overrides win
 * over defaults, and unknown ids resolve to off.
 * Usage: javac -d /tmp/exptest <src>/Experiments.java
 *        ExperimentsTest.java && java -cp /tmp/exptest
 *        ExperimentsTest
 */
public class ExperimentsTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        check("four experiments registered",
                Experiments.ALL.length == 4);
        for (Experiments.Experiment e : Experiments.ALL) {
            check("id present: " + e.id,
                    e.id != null && e.id.length() > 0);
            check("title present: " + e.id,
                    e.title != null && e.title.length() > 0);
            check("byId finds " + e.id,
                    Experiments.byId(e.id) == e);
        }

        // Defaults are the shipped behaviour.
        check("popup vibrate defaults on",
                Experiments.defaultOn(Experiments.POPUP_VIBRATE));
        check("home picks default on",
                Experiments.defaultOn(Experiments.HOME_PICKS));
        check("Passed animation defaults on",
                Experiments.defaultOn(Experiments.SUCCESS_ANIMATION));
        check("snooze show-more defaults off",
                !Experiments.defaultOn(Experiments.SNOOZE_SHOW_MORE));

        // No overrides: defaults apply.
        check("isOn with no overrides uses default",
                Experiments.isOn(Experiments.POPUP_VIBRATE, null));
        check("isOn with empty overrides uses default",
                !Experiments.isOn(Experiments.SNOOZE_SHOW_MORE,
                        new HashMap<String, Boolean>()));

        // Overrides win both ways.
        Map<String, Boolean> off = new HashMap<String, Boolean>();
        off.put(Experiments.POPUP_VIBRATE, Boolean.FALSE);
        check("override can turn a default-on experiment off",
                !Experiments.isOn(Experiments.POPUP_VIBRATE, off));
        Map<String, Boolean> on = new HashMap<String, Boolean>();
        on.put(Experiments.SNOOZE_SHOW_MORE, Boolean.TRUE);
        check("override can turn a default-off experiment on",
                Experiments.isOn(Experiments.SNOOZE_SHOW_MORE, on));

        // Unknown ids are inert.
        check("unknown id defaults off",
                !Experiments.defaultOn("no_such_experiment"));
        check("unknown id isOn off",
                !Experiments.isOn("no_such_experiment", null));
        check("byId unknown is null",
                Experiments.byId("no_such_experiment") == null);

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("ExperimentsTest PASS");
    }
}
