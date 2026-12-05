package com.example.reminders;

import java.util.Map;

/**
 * Experimental features panel (v0.9, brief "Experiments and
 * daily-use iteration"). Pure registry — host-testable; the
 * Android side persists per-experiment overrides in Prefs
 * (key "exp_<id>") and wires each flag to a real behaviour.
 *
 * Rules of the panel:
 * - Every experiment defaults to the current behaviour, so
 *   turning the panel on changes nothing until the owner flips
 *   a switch. Defaults are stable.
 * - Core reliability (alarms, the FIFO queue, sync, the
 *   deadline sweep) is NEVER gated behind a flag.
 * - Every flag is reversible from the panel itself — no
 *   experiment can strand the app in a state that needs a
 *   reinstall or a settings dive to escape.
 */
public final class Experiments {
    private Experiments() {}

    /** Heavy vibration when a popup fires. Default on (v0.3). */
    public static final String POPUP_VIBRATE = "popup_vibrate";
    /** Snooze sheet opens with the extra slots already expanded.
     * Default off (collapsed behind "Show more", v0.5). */
    public static final String SNOOZE_SHOW_MORE = "snooze_show_more";
    /** "What should I do now?" on-device picks lanes on Home.
     * Default on (v0.8). */
    public static final String HOME_PICKS = "home_picks";
    /** GTA "Mission Passed" overlay after Done / Doing Yes.
     * Default on (v0.5). */
    public static final String SUCCESS_ANIMATION = "success_animation";

    /** One experiment: stable id, panel copy, shipped default. */
    public static final class Experiment {
        public final String id;
        public final String title;
        public final String blurb;
        public final boolean defaultOn;

        public Experiment(String id, String title, String blurb,
                          boolean defaultOn) {
            this.id = id;
            this.title = title;
            this.blurb = blurb;
            this.defaultOn = defaultOn;
        }
    }

    public static final Experiment[] ALL = {
        new Experiment(POPUP_VIBRATE, "Popup vibration",
                "Strong vibration when a popup fires", true),
        new Experiment(SNOOZE_SHOW_MORE, "Snooze: show all slots",
                "Snooze sheet opens with the extra times already "
                        + "expanded instead of behind \"Show more\"", false),
        new Experiment(HOME_PICKS, "Home picks lanes",
                "\"What should I do now?\" Quick wins / Low effort / "
                        + "Deep focus / 30 min on the Home tab", true),
        new Experiment(SUCCESS_ANIMATION, "\"Mission Passed\" animation",
                "GTA-style Passed overlay after Done or Doing Yes",
                true),
    };

    /** The experiment for an id, or null when unknown. */
    public static Experiment byId(String id) {
        if (id == null) return null;
        for (Experiment e : ALL) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    /** The shipped default for an id (false for unknown ids). */
    public static boolean defaultOn(String id) {
        Experiment e = byId(id);
        return e != null && e.defaultOn;
    }

    /** Effective value: a stored override wins, otherwise the
     * stable shipped default. A null overrides map means "no
     * overrides". */
    public static boolean isOn(String id, Map<String, Boolean> overrides) {
        if (overrides != null && overrides.containsKey(id)) {
            Boolean v = overrides.get(id);
            if (v != null) return v.booleanValue();
        }
        return defaultOn(id);
    }
}
