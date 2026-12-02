# Missions v0.5 M3 — verification audit (screenshot vs shipped source)

- **Date:** Nov 30, 2026 (audit of the Nov 29/30 M3 build)
- **Screenshot audited:** `~/workspace/user/files/203066_0_dxrp.jpg` (Sun Nov 29, 4:52 PM; user confirms the latest file, `missions-v0.5-m3.apk`, is installed)
- **APK audited:** `dist/missions-v0.5-m3.apk` — versionCode 7, versionName `0.5-m3`, sha256 `fa13f566d51d77556c52cb82aa78ce23d8472c9d780962745c1bc7641c627876`
- **Source audited:** `~/workspace/projects/missions-android/src/` as shipped
- **Method:** read-only. No source, build, or APK was modified. Each claimed M3 fix was traced to the exact code that renders the pixels in the screenshot, and the screenshot was measured in pixels where a claim was quantitative.

## Verdict first: NOT a stale APK

The user is genuinely on M3, and the shipped APK matches the source. Proof:

- `aapt2 dump badging`: `versionCode='7' versionName='0.5-m3'`.
- `dexdump` on the shipped `classes.dex` lists all new M3 classes — `MissionDbHelper`, `MissionEvent`, `MissionStore`, `Outbox`, `OutboxPolicy`, `StrokeTextView`, `LegacyJson` — and no stale classes (`PendingPopup` absent).
- Font asset present in the APK: `assets/fonts/Anton-Regular.ttf` (170,812 bytes).
- sha256 of the APK on disk matches the M3 build report (`fa13f566…627876`).
- All source mtimes are older than the APK build time (2026-11-30 00:42:34 UTC); the newest source edit is `MainActivity.java` 00:42:22. `build.sh` also wipes `build/classes` and `build/dex` before every build (the M2 hygiene lesson held).
- The screenshot itself proves M3 is installed: the "MISSION PASSED!" banner is in the condensed Anton display font (M2 used bold system type), the sheet drag handle is visible just below the banner, and the Doing button is pale blue-grey (M2 was pale green).

So the defects below are real source bugs / scope overclaims in M3, not a bad install.

---

## Defect 1 — List-row meta is still noisy for overdue + Doing missions (M3 claim overstated)

**What the screenshot shows:** TODAY row reads
`Overdue · delayed 0 times · 5:38 PM · Doing — check 4:57 PM · Test`
under "Sync test — do something random (spin around three times)".

**What M3 claimed:** "List rows trimmed to time + list tag only (today shows time only; the '· Sheet' text, details line, and duplicated 'MISSION FAILED · ' prefix are gone)."

**Root cause — `MainActivity.java:697-721`, `metaLine()`:**

```java
private String metaLine(Mission m, boolean showDate) {
    StringBuilder sb = new StringBuilder();
    if (m.hasNoDeadline()) {
        sb.append(getString(R.string.no_due_time));
    } else if (!m.done && m.dueMillis < System.currentTimeMillis()) {
        if (m.delayCount == 1) sb.append(getString(R.string.overdue_once));
        else sb.append(getString(R.string.overdue_delayed, m.delayCount));   // line 703
        sb.append(" · ").append(DateFormat.format(
                showDate ? "EEE h:mm a" : "h:mm a", m.dueMillis));
    } else {
        sb.append(DateFormat.format(
                showDate ? "EEE MMM d, h:mm a" : "h:mm a", m.dueMillis));
    }
    if (!m.done && Doing.isInDoingMode(m.doingUntilMillis)) {
        sb.append(" · ");
        if (Doing.isDoing(m.doingUntilMillis, System.currentTimeMillis())) {
            sb.append("Doing — check ")                                        // line 713
                    .append(DateFormat.format("h:mm a", m.doingUntilMillis));
        } else {
            sb.append("Doing — check overdue");
        }
    }
    String disp = displayList(m.list);
    if (disp != null) sb.append(" · ").append(disp);
    return sb.toString();
}
```

The M3 trim only removed three things the audit named (date on TODAY rows via `showDate=false` at the `addSection(TODAY, …, false)` call, `MainActivity.java:403`; the "· Sheet" tag; the details second line; the "MISSION FAILED · " prefix — all verified gone: no `Sheet` reference remains in `metaLine`, `buildRow` adds title + meta only, no FAILED prefix). It never touched the **overdue branch** (lines 702-706) or the **Doing branch** (lines 710-718). The screenshot line is the exact concatenation of those surviving segments: `overdue_delayed` with `delayCount=0` (`res/values/strings.xml:37`, `"Overdue · delayed %1$d times"`) + `" · 5:38 PM"` + `" · Doing — check 4:57 PM"` + `" · Test"`.

Nuance: the overdue prefix is actually mockup-mandated (audit §2, spec §3.6: "overdue rows show 'Overdue · delayed N times'"), so it is not a bug against the mockup — but it does make the M3 report's headline "time + list tag only" false for exactly the rows the user looks at most (overdue, in-Doing). The Doing suffix is a v0.4 addition with no mockup reference at all.

**Fix:** decide once, then implement in `metaLine()`: either (a) trim to time + list tag only and move status out of the text — overdue stays signalled by the already-red meta colour (`MainActivity.java:655-661`), Doing-check by a small clock icon next to the time — or (b) keep the segments and correct the M3 claim. If (a), delete the `overdue_delayed`/`overdue_once` append (keep the red colour) and the whole `Doing.isInDoingMode` block (lines 710-718), and re-verify against the screenshot mission (overdue, `delayCount=0`, `doingUntilMillis` set).

## Defect 2 — "MISSION PASSED!" banner overlaps the card and garbles the kicker

**What the screenshot shows:** the gold "MISSION PASSED!" banner straddles the sheet's top edge, and the white text underneath it sits directly on top of the kicker `• MISSION · TEST LIST`, making both unreadable. Pixel measurement (image 945×2048): gold banner rows ≈972-1072; white text rows ≈1132-1176, i.e. exactly the kicker band.

**Root cause — `OverlayActivity.java:1502-1566`, `showPassedOverlay()`:**

```java
private void showPassedOverlay(final Runnable after) {
    final FrameLayout overlay = new FrameLayout(this);
    overlay.setBackgroundColor(Color.parseColor("#A6080810"));
    overlay.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setGravity(Gravity.CENTER);                       // <-- centred on the FULL screen
    box.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
    StrokeTextView big = new StrokeTextView(this);        // "MISSION PASSED!", 44sp
    ...
    StrokeTextView respect = new StrokeTextView(this);    // "+ Respect", 20sp, white
    ...
    overlay.addView(box);
    root.addView(overlay);                                // line 1539, added AFTER the sheet
```

The sheet occupies the bottom half of the screen (`OverlayActivity.java:148-159`: `half = heightPixels / 2`, `Gravity.BOTTOM`). The overlay text box is `Gravity.CENTER` in a `MATCH_PARENT` layout, so the two-line block is centred at 50% of screen height — the same y as the sheet's top edge. The block (~44sp + 20sp ≈ 86dp tall) straddles that boundary: "MISSION PASSED!" ends just below the sheet edge and "+ Respect" lands ~20-40dp inside the sheet, on the kicker. This is a **vertical-positioning collision, not a z-order bug** — the overlay is correctly on top (added after the sheet, line 1539 vs 159).

The white "garbled blob" is the `"+ Respect"` view (`OverlayActivity.java:1529-1537`: white, 20sp, Anton font, 2dp black stroke) drawn over the blue kicker text. `StrokeTextView` itself is correct (draws stroke pass then fill pass, `StrokeTextView.java:32-48`) — the garbling is two texts sharing the same pixels, not a font/rendering defect. The screenshot was taken during the 2.15s overlay window after tapping Done (the card with live Done/Doing/Snooze/Edit buttons is still underneath, as the code intends).

Note: `MainActivity.flashPassed()` (`MainActivity.java:~755-815`) uses the same centred two-line layout, but over the plain list with no sheet beneath, so it cannot collide — no fix needed there.

**Fix:** keep the overlay text out of the sheet's half. Simplest precise fix in `showPassedOverlay()` (and mirror in `showFailedOverlay()`, `OverlayActivity.java:1575-1645`, same pattern): give the `box` a bottom margin of `half + 16dp` (or set the box gravity to `TOP` with a top margin of ~15% of screen height) so both lines sit in the dimmed area above the sheet. Alternative: hide the sheet content (`content.setVisibility(GONE)`) for the 2.15s the overlay is up. Either way, re-test with the exact screenshot scenario (popup open, tap Done, screenshot mid-overlay) and confirm neither line touches the kicker.

## Defect 3 — Card meta still shows the full date ("Sat, Nov 28 · 5:38 PM · set by Anton")

**Finding: NOT a missed M3 fix — the card meta was never in M3's scope.**

**Root cause — `OverlayActivity.java:568-584`, `metaLine()`:**

```java
private String metaLine() {
    String setBy = mission.isFromSheet()
            ? getString(R.string.set_by_anton) : getString(R.string.set_by_you);
    if (mission.hasNoDeadline()) {
        return getString(R.string.no_due_time) + " · " + setBy;
    }
    String dayWord;
    ...
    if (sameDay(due, today)) dayWord = "Today";
    else if (sameDay(due, tomorrow)) dayWord = "Tomorrow";
    else dayWord = DateFormat.format("EEE, MMM d", due).toString();
    return dayWord + " · " + DateFormat.format("h:mm a", due) + " · " + setBy;
}
```

The mission was due Sat Nov 28, 5:38 PM; the screenshot was taken Sun Nov 29, 4:52 PM — a past date, so `dayWord` falls through to `"Sat, Nov 28"`. The audit (§1) explicitly said the card meta "matches" the mockup (`"Today · 9:07 PM · set by Anton"`), and audit gap #3 / the M3 trim covered **list rows only**. Nothing in M3 was supposed to change this line, and it follows the mockup's `day-word · time · set-by` format.

**Genuine minor gap (not a failed claim):** there is no `"Yesterday"` / `"Overdue"` day-word — a mission due yesterday renders as a bare past date, and the card carries no overdue signal at all (contrast the list row, which goes red + "Overdue · delayed N times").

**Fix (only if the user wants it):** in `metaLine()`, add `else if (sameDay(due, yesterday)) dayWord = "Yesterday"` and an overdue branch (`due < now` → `"Overdue · 5:38 PM · set by Anton"`), matching the list row's treatment.

## Spot-checks (claimed fixes that DID land)

- **Doing button colour — PASS.** `OverlayActivity.java:426-431`: `doing.setTextColor(UiKit.ACCENT)` + `doing.setBackground(UiKit.roundedBg(UiKit.PALE_BLUE, 10, this))`. The screenshot's Doing button is pale blue-grey, not M2's pale green.
- **Chips min-height — PASS.** `UiKit.chip()` (`UiKit.java:113-134`) calls `setMinHeight(0)` / `setMinimumHeight(0)` with 14/6dp padding, and all call sites use it (`MainActivity.java:317, 868`; `OverlayActivity.java:1378`). Measured in the screenshot, the black "All" chip is 75px tall in a 945×2048 image ≈ 31-33dp — the intended slim pill, not the old ~48dp (≈110px). The "still tall" impression is visual, not a code defect.
- **Dex / stale-class check — PASS** (see Verdict). All M3 classes present, font asset present, no stale classes, sha256 matches.
- **Also verified landed:** "· Sheet" tag gone from `metaLine`; details second line gone from `buildRow` (title + meta only); "MISSION FAILED · " prefix gone (stamp chip only, `MainActivity.java:665-675`); drag handle present in the screenshot (`OverlayActivity.java:164-177`); 23dp circle (`MainActivity.java:609-612`); BG/INK tokens exact (`UiKit.java:23-27`).

## Fix list for the next build (in priority order)

1. **Defect 2 (banner/kicker collision)** — reposition the Passed/Failed overlay text above the sheet in `OverlayActivity.showPassedOverlay()` / `showFailedOverlay()`; re-test mid-overlay with the popup open.
2. **Defect 1 (row meta)** — decide the row contract (time + list tag only vs status segments), then trim `MainActivity.metaLine()` (lines 702-718) accordingly; re-test with the exact screenshot mission (overdue, `delayCount=0`, Doing check pending).
3. **Defect 3 (card meta, optional)** — add "Yesterday"/"Overdue" day-words in `OverlayActivity.metaLine()` if the user wants the card to signal overdue missions.
4. **Process note** — the M3 report's "time + list tag only" headline overclaimed what `metaLine()` does; the next build report should verify the headline against an overdue + Doing row, not just a plain row (the M3 checklist item 9 used a plain row).
