# Missions app — UI cards audit (mockups vs shipped code)

- **Date:** Nov 29, 2026
- **Audit type:** read-only. No source, build, or APK was modified.
- **Current build audited:** v0.5 M2 (versionCode 6, `missions-v0.5-m2.apk`)
- **Sources:**
  1. `~/workspace/your_files/reminders-app-spec-for-chatgpt.md` — the spec; §4 describes all 8 mockup screens in full text.
  2. `~/workspace/your_files/reminders-app-spec/reminders-app-spec.pdf` — Revised Review Edition (18 pp.). Rebuilds the same screens as phone-frame visuals and adds v0.4 screens.
  3. App source in `~/workspace/projects/missions-android/src/com/example/reminders/` — `OverlayActivity.java`, `MainActivity.java`, `UiKit.java`, `SetupActivity.java`, `AlarmReceiver.java`, plus `res/values/{colors,strings,styles}.xml` and `res/drawable/sheet_top_rounded.xml`.
- **Method:** each card surface was compared line-by-line: what the mockup text specifies (quoted) vs what the code renders. Gaps are ranked by how visible they are to the user on the phone.

## What the ChatGPT PDF adds beyond the spec mockups

Two screens only — no other new card designs:

- **Screen 9 — Locked popup (v0.4):** "Four buttons in two rows: Done + Doing, then Snooze + Edit. Back button and back gesture are consumed, tap-outside is disabled." Also: heavy vibration pattern, and the **"Mission waiting"** notification (ongoing, non-swipeable, reopens the popup) — described, not pictured.
- **Screen 10 — Doing check (v0.4):** kicker "DOING CHECK · TRAVEL LIST", title "Did you do it?", meta "Pack bags for tomorrow's flight · started 5 min ago", buttons "Yes, did it" / "Not yet".
- The opinion brief (B1–B7, A1–A5, E1–E4) contains **no card designs** — behaviour/architecture questions only.

## Out of scope for this audit (noted, not ranked)

- **Lock-screen reversal (Nov 29):** M2 shows the full popup over the lock screen (`setShowWhenLocked(true)`, `OverlayActivity.java:95`). User reversed this on Nov 29: no full popup on the lock screen — instead a "mission pending" notification, card shown after unlock. That is a behaviour change to implement, not a polish gap. The existing vehicle for it is the "Mission waiting" notification (`AlarmReceiver.java:169-171`: title "Mission waiting", text "Tap to answer: <title>"), which currently uses a generic `ic_dialog_info` icon.
- **Deliberate honesty copy (v0.5 M1):** the snooze/edit/confirm subs say "saved on this phone — Anton hasn't received it yet" instead of the mockup's "Anton reschedules it / Anton has the new time". Intentional until M4 write-back lands; not a polish gap.
- **Post-mockup additions with no mockup styling to match:** "Need a moment" defer link, "Next mission (N waiting)" button, missed-while-off banner, "Shared" (not "Shared with Partner") chip. These have no mockup reference; their current styling is code-assumed.

## Shared tokens — small drift everywhere

Mockup (spec §4): "light theme: background `#eef0f3`, surface `#ffffff`, ink `#171a20`, muted `#5b6370`, accent blue `#2f6bff`, green `#17995a`".

Code (`UiKit.java`): `BG = 0xFFF4F5F8`, `INK = 0xFF191C22`. Accent, muted, green, gold `#ffc21f`, red `#e2483a`, pale blue `#e8efff`, pale green `#e2f5ea`, pink card `#fff8f7`, border `#c9ced6` all match exactly. The two drifts are tiny (background is a touch lighter/warmer, ink a touch lighter) but they sit behind every surface, so a polish pass should set `BG = #EEF0F3` and `INK = #171A20` to match the token table. `colors.xml` also still carries unused legacy dark values (`sheet_bg #111111`, `text_primary #FFFFFF`, `gold #FFC800`, `red_failed #E53935`) — dead, no user-visible effect, hygiene only.

---

## 1. Popup card (mockup Screen 1 / PDF Screen 9)

**Mockup specifies** (spec §4, Screen 1): "Bottom half-screen sheet over the dimmed foreground app (48% black scrim). Kicker 'MISSION · TRAVEL LIST' (blue, pulsing dot). Title 'Pack bags for tomorrow's flight'. Meta 'Today · 9:07 PM · set by Anton'. Note line with the flight details. Hidden-until-failed red badge 'Mission Failed — delayed too long · still on your list'. Buttons left to right: **Done** (solid blue `#2f6bff`), **Snooze** (pale blue `#e8efff`), **Edit** (transparent, grey border)."

PDF p.8 updates the buttons for v0.4: "Four buttons (v0.4 layout): Done (solid blue) + Doing (pale blue) on row 1; Snooze (pale blue) + Edit (bordered) on row 2."

**Code does** (`OverlayActivity.showMainView`): half-screen sheet (`heightPixels / 2`), white sheet with 26dp top radius, 0.48 window dim (`styles.xml` — matches the 48% scrim), pulsing "●" dot + blue kicker, 24sp bold title, 14sp muted meta (`Today · 9:07 PM · set by Anton` / `set by you`), 15sp details line, full-width red badge when failed, two button rows (Done 1.25-weight solid blue + Doing / Snooze pale blue + Edit bordered), plus a "Need a moment" text link underneath.

**Gaps, most visible first:**

1. **Doing button is the wrong colour.** Code renders Doing as pale-green background (`PALE_GREEN`) with green text (`UiKit.GREEN`). The PDF specifies "Doing (pale blue)" — same pale-blue treatment as Snooze. The green makes Doing read as a second "done" action and breaks the mockup's button language (blue = act, pale blue = defer, bordered = edit). Fix: `PALE_BLUE` bg + `ACCENT` text, same as Snooze.
2. **Failed badge placement is code-assumed.** The mockup says a red badge appears on the popup but never says where. Code puts it full-width between the note and the buttons, 13sp bold white on red, 8dp radius. It reads fine, but its position is not mockup-defined — confirm or leave.
3. **No drag handle.** The mockup text never mentions one, and the code has none. Every sheet in the app (popup, snooze, edit, confirm) opens with a flat top edge. Undefined by the mockups; a polish pass should decide handle-or-no-handle once, for all sheets.
4. **Sheet top radius 26dp is code-assumed.** The mockup's "46 px corner radius" is the phone frame, not the sheet. 26dp is a reasonable choice, but it is not from the mockup.
5. **Done-mission popup state is mockup-undefined.** When the popup opens for an already-done mission, code shows a green "✓ Completed" line plus a full-width Close button. The mockups never define this state. Fine as-is, but not mockup-derived.
6. **Kicker/title/meta/note match.** Pulsing dot (alpha 0.3↔1.0, 700ms), kicker 13sp bold blue with 0.12 letter spacing, title 24sp bold, meta 14sp muted, note 15sp ink — all consistent with the mockup text. Spacing values (20/16/20/20 padding, 8dp kicker→title, 6dp title→meta, 10dp meta→note, 20dp before buttons) are code-assumed; the mockup gives no spacing numbers.

## 2. List row (mockup Screen 6)

**Mockup specifies** (spec §4, Screen 6): "'Good evening, User', 'Tuesday, Nov 24 · 3 missions left today'. Filter chips: All (selected, black) / Personal / Home / Travel / Shared. TODAY section with the rows listed in §3.6 (the toothpaste row is a pink card `#fff8f7` with a red MISSION FAILED stamp; the laundry row has a blue location pin). TOMORROW section. 23 px circle per row; blue '+' FAB; tab bar Lists (selected) / Calendar / Profile. Circle tap toggles done (green `#17995a` fill, white check, strike-through) and flashes Passed (~1.9 s); re-tap un-toggles." And §3.6: "each row: mission title, due time, list tag; overdue rows show 'Overdue · delayed N times'".

**Code does** (`MainActivity.buildRow`): white (or pink `#fff8f7` when failed) rounded-12dp card, 12dp padding, 8dp bottom margin; 26dp circle (green fill + white ✓ when done, 2dp grey outline when not); 16sp title (struck-through + muted when done); 13sp meta line; red rotated (-5°) bordered "MISSION FAILED" stamp chip when failed; row tap opens the popup preview; long-press deletes.

**Gaps, most visible first:**

1. **The meta line is noisy — three deviations in one line.** Mockup rows show just "9:07 PM · Travel" (time + list tag). Code's `metaLine()` renders:
   - Full date on every row: "Sat Nov 28, 9:07 PM · Travel" instead of time-only "9:07 PM" — the date is redundant inside a TODAY section whose header already says TODAY.
   - A "· Sheet" provenance tag appended to every sheet mission — sync plumbing leaking into the row.
   - The mission's details/note text appended on a second line — the mockup puts details only on the popup, not in the list. This makes rows taller and visually heavier than the mockup.
   Fix: TODAY rows show time-only + list tag; move date to TOMORROW/LATER rows only; drop "· Sheet"; drop details from the row.
2. **"MISSION FAILED" appears twice on a failed row.** Code prepends "MISSION FAILED · " to the red meta line *and* renders the rotated stamp chip on the right. The mockup has the stamp only. Drop the meta prefix (the meta should read "Overdue · delayed 3 times · 9:07 PM · Travel").
3. **Chips are taller than the mockup's compact pills.** `UiKit.chip()` builds chips from `android.widget.Button`, which carries the platform default minimum height (~48dp) and internal padding. The mockup chips are slim pills. Same defect affects the edit-sheet list chips, clock-picker minute chips, and the AM/PM toggle. Fix: set `setMinHeight(0)` / `setMinimumHeight(0)` and explicit padding on chip buttons (or use TextView-based chips).
4. **"+" FAB is a Button with a text glyph, not a real plus.** Code uses a `Button` with text "+" at 26sp in a 56dp circle, no elevation/shadow, and Button's default insets can push the glyph off-centre. The mockup shows a blue "+" FAB (presumably with shadow). Fix: ImageButton with a plus drawable, or at minimum zero the Button insets and add elevation.
5. **No blue location pin.** The mockup's laundry row "has a blue location pin". Code renders no location indicator at all — location missions are not built yet (planned, PDF p.13), so this is a missing feature rather than a polish gap; when location missions land, the row needs the pin.
6. **Tab bar is text-only.** Code renders Lists / Calendar / Profile as plain text buttons (selected = blue bold, unselected = muted). The mockup text does not say whether the tabs have icons — undefined. If the original mockup Space had icons, the code is missing them; if not, text-only is correct.
7. **Circle is 26dp, mockup says 23 px.** Negligible at a glance, but the token is explicit; set 23dp if the polish pass wants exactness.
8. **Long-press delete exists; the mockup/spec says missions are never deleted.** Spec §9.11: "No mission is ever deleted by the app." Code's `confirmDelete()` (AlertDialog "Delete mission?") contradicts this. Behaviour, not visuals — but it lives on the row, so it is flagged here. (Also relevant to the Nov 29 Potential-missions design, where "Not doing this" is a deliberate, reversible state — not a delete.)
9. **Matches:** greeting is time-aware ("Good morning/afternoon/evening, User", 26sp bold) with a live count line; filter chips filter correctly and auto-add new categories; failed rows use the pink card; done rows strike through; the Passed flash on toggle is 38sp gold, ~1.9s, tap-to-skip. Sections TODAY / NO DEADLINE / TOMORROW / LATER are a documented v0.3 extension of the mockup's TODAY / TOMORROW, not a gap.

## 3. Snooze sheet (mockup Screen 2) + clock picker (Screen 3)

**Mockup specifies** (spec §4, Screen 2): "'‹ Back', heading 'Snooze this mission', sub 'Anton reschedules it — you just pick when.' Six preset rows, each with the computed clock time (e.g. '15 min · 9:22 PM', '30 min · 9:37 PM', '1 hour · 10:07 PM', '3 hours · 12:07 AM', 'Tomorrow morning · Wed 9:00 AM', 'Tomorrow evening · Wed 6:00 PM'). 'Show more' expands eight more ('5 min', '45 min', '2 hours', 'Tonight · 10:30 PM', 'Tomorrow afternoon · Wed 1:00 PM', 'This weekend · Sat 10:00 AM', 'Next week · Mon 9:00 AM', 'In 2 days · Fri 9:00 AM') and becomes 'Show less'. Black button 'Pick a specific time…' → Screen 3."

Screen 3: "'‹ Back', heading 'Snooze until…', big readout (e.g. '7:30 AM', minutes in blue), a ~196 px clock face with hour buttons 1–12, minute chips :00 / :15 / :30 / :45, AM/PM toggle, day line ('Tomorrow · Wednesday, Nov 25'), Cancel + 'Snooze to 7:30 AM' (label updates live)."

**Code does** (`OverlayActivity.showSnoozeView` / `showClockView`): back link, 22sp bold headings, preset rows as white rounded-10dp cards (label 16sp ink left, computed time 15sp muted right, 16/13 padding, 8dp gaps), "Show more"/"Show less" as a full-width pale-blue button, black "Pick a specific time…" button, all 14 presets with the exact mockup times. Clock picker: 40sp readout (hour ink, minutes blue, AM/PM ink), 196dp face on `#EEF0F3`, 34dp hour buttons positioned by angle with the selected hour as a white-on-blue circle, minute chips, AM/PM toggle, centred muted day line, Cancel (secondary, weight 1) + live-label confirm (primary, weight 1.5).

**Gaps:**

1. **Confirm-sheet heading for a snooze says "Snooze", not "Snoozed".** Mockup Screen 5: heading "Mission Passed!" (or "Snoozed" / "Snoozed to <time>"). Code passes `R.string.snooze` ("Snooze") as the heading. One-word fix: use "Snoozed" / "Snoozed to <time>".
2. **Chips too tall (same defect as §2.3).** Minute chips and the AM/PM toggle are Buttons with default min-height; they render taller than the mockup's compact chips.
3. **Clock picker rebuilds the whole view on every tap.** Each hour/minute/AM-PM tap calls `showClockView()` again, rebuilding the sheet from scratch (scroll position resets, visible flicker). The mockup implies live in-place updates ("label updates live", readout "updating live"). Rebuild only the changed views.
4. **Otherwise the closest match in the app.** Preset list, computed times, Show more/less, black custom-time button, 196dp face, readout colour split, day line — all match the mockup text.

## 4. Edit sheet (mockup Screen 4)

**Mockup specifies** (spec §4, Screen 4): "'‹ Back', heading 'Edit mission', sub 'Changes go back to Anton, who updates the mission everywhere.' Label 'MISSION TEXT' + multi-line text field pre-filled with the mission text. Label 'LIST' + chips Personal / Home / Travel (selected) / Shared with Partner. Cancel (discards) + 'Save changes' (updates the title everywhere, reports the edit, returns to Screen 1)."

**Code does** (`OverlayActivity.showEditView`): back link, 22sp bold heading, 14sp muted sub (honesty variant — deliberate, see scope note), "MISSION TEXT" 12sp bold muted label, multi-line EditText pre-filled (minLines 2, `#F4F5F8` bg, 10dp radius, 12/10 padding), "LIST" label, chips Personal / Home / Travel / Shared (+ the mission's current list appended if it is a custom value), Cancel (secondary, weight 1) + "Save changes" (primary, weight 1.5, 20dp top margin).

**Gaps:**

1. **Chips row can overflow.** The chips sit in a plain horizontal LinearLayout with no horizontal scroll. With 4 chips it fits; if the mission's list is a custom value the code appends a 5th chip, which can run off the right edge. Wrap in a HorizontalScrollView (as the list-filter chips already do) or allow wrapping.
2. **Chips too tall (same Button min-height defect as §2.3).**
3. **No details/note editing.** The popup shows a details line, but the edit sheet offers no way to change it. The mockup does not define editing details either — undefined, needs a decision (add a NOTES field or leave details sheet-only).
4. **Otherwise matches.** Field, labels, chip selection (black bg / white text when selected, grey border otherwise), button weights, return-to-main on save — all as specified.

## 5. Passed / Failed overlays

**Mockup specifies** (spec §4, GTA overlays): "**MISSION PASSED:** display font ~47 px, yellow `#ffc21f` with black stroke/shadow, text 'MISSION PASSED!' + '+ Respect', pop-in, ~2.2 s, over a `rgba(8,8,10,.66)` scrim, auto-hides. **MISSION FAILED:** same treatment in red `#e2483a`, text 'MISSION FAILED' + 'Delayed too long — the mission stays on your list', shake effect, ~2.3 s, auto-hides. Mission is never deleted."

**Code does** (`OverlayActivity.showPassedOverlay` / `showFailedOverlay`, `MainActivity.flashPassed`): full-screen overlay on `rgba(8,8,16,.65)` scrim, centred text, pop scale 0.8→1.05 over 250ms (Passed) / ±10dp shake 80ms ×12 (Failed), auto-hide 2150ms / 2300ms, tap-to-skip, animations skipped when the user has animator scale off. List flash is 38sp gold, ~1.9s.

**Gaps, most visible first:**

1. **No GTA display font — the single most visible difference on this surface.** Code uses bold system type with a soft `shadowLayer`. The mockup's signature look is the GTA-style display face. The PDF (p.13, "Polish") already names this: "Bundle the GTA-style display font for the Passed / Failed overlays … The font is currently impossible in the manual pipeline without an asset step — a small pipeline change, or a reason to revisit Gradle." This is the known blocker; it is a font-asset/pipeline decision, not a code tweak.
2. **Black stroke missing — shadow only.** The mockup says "black stroke/shadow". Code applies `setShadowLayer(dp(6), dp(3), dp(3), BLACK)` — a soft drop shadow, not a hard outline stroke. On the light list background behind the scrim, gold text with a soft shadow is less punchy than the mockup's stroked letters. If the font cannot be bundled yet, a stroke (paint stroke + fill, or a stroke drawable) is the cheaper half of the look.
3. **Sizes are close enough.** Overlay text 44sp vs mockup ~47px; "+ Respect" 20sp vs unspecified; scrim `#A6080810` vs `rgba(8,8,10,.66)` — all within a hair. Timings (2.15s / 2.3s / 1.9s list flash) match the spec.
4. **Matches:** pop-in, shake, auto-hide, tap-to-skip, reduced-motion behaviour, "Delayed too long — the mission stays on your list" sub-line, failed stamp clearing on completion.

## 6. Setup cards (mockup Screen 8) — brief, not in the ranked surfaces

**Mockup specifies:** "'One-time setup', 'Four switches, once. After this, missions just work — flip the last one to finish.' Four cards as in §3.8: Display over other apps (Granted, ON, green), Notifications (Granted, ON), Location · Allow all the time (Granted, ON), Battery · Unrestricted ('Not set yet — tap the switch', OFF, grey, amber status). Flipping all four reveals 'All set — missions will pop up, snooze, and report back on their own.'"

**Code does** (`SetupActivity`): white rounded-12dp cards, 16/14 padding, 16sp title, 14sp description, 14sp status line, and a full-width action button per card (pale green when granted, pale blue when not). M1/M2 added two extra cards (Exact alarms, Samsung "Never sleeping apps") — documented extensions.

**Gap:** the mockup's cards read as a status line ("Granted · ON" / "Not set yet — tap the switch") with an implied toggle; code renders a status TextView *plus* a full-width button, which is heavier — each card is ~3 rows tall instead of the mockup's compact card. Minor; the setup screen is seen once. The Location card is explanatory-only (no location permission declared yet) — already documented in the PDF.

---

## Ranked gap list (by visibility to the user)

| # | Gap | Surface | Mockup quote |
|---|---|---|---|
| 1 | No GTA display font on Passed/Failed — bold system type + soft shadow instead of the display face with black stroke | Passed/Failed overlays | "display font ~47 px, yellow `#ffc21f` with black stroke/shadow" |
| 2 | Doing button is pale green with green text instead of pale blue | Popup card | "Done (solid blue) + Doing (pale blue) on row 1" (PDF p.8) |
| 3 | List-row meta line is noisy: full date on TODAY rows, "· Sheet" tag, details on a second line | List row | "each row: mission title, due time, list tag" (§3.6) |
| 4 | All chips render too tall — Buttons carry the ~48dp platform min-height (filter chips, edit chips, minute chips, AM/PM toggle); "+" FAB is a Button + text glyph with no elevation | List row, edit sheet, clock picker | Filter chips "All (selected, black) / Personal / Home / Travel / Shared" as slim pills; "blue '+' FAB" |
| 5 | Doing-check card wording/structure differs from PDF Screen 10: kicker "CHECK-IN · …" not "DOING CHECK · …"; no "started 5 min ago" elapsed line; title is a separate line instead of folded into the meta | Doing check (PDF Screen 10) | "DOING CHECK · TRAVEL LIST … Pack bags for tomorrow's flight · started 5 min ago" |
| 6 | "MISSION FAILED" appears twice on a failed row (meta prefix + stamp chip) | List row | "a red MISSION FAILED stamp" (stamp only) |
| 7 | Snooze confirm heading says "Snooze" instead of "Snoozed" | Confirm sheet | "heading 'Mission Passed!' (or 'Snoozed' / 'Snoozed to <time>')" |
| 8 | No black stroke on overlay text — shadow only | Passed/Failed overlays | "yellow `#ffc21f` with black stroke/shadow" |
| 9 | Clock picker rebuilds the whole sheet on every hour/minute tap (scroll reset, flicker) | Clock picker | "label updates live", readout "updating live" |
| 10 | Edit-sheet chips row can overflow with a 5th custom-list chip (no horizontal scroll) | Edit sheet | chips "Personal / Home / Travel (selected) / Shared with Partner" |
| 11 | No blue location pin on location rows | List row | "the laundry row has a blue location pin" |
| 12 | Token drift: BG `#F4F5F8` vs `#eef0f3`, ink `#191C22` vs `#171a20` | All surfaces | "background `#eef0f3`, surface `#ffffff`, ink `#171a20`" |
| 13 | Setup cards are heavier than the mockup (status line + full-width button per card) | Setup (Screen 8) | "Display over other apps … Granted, ON, green" |

## Things the mockups leave undefined (polish build must decide or ask)

- Sheet corner radius (code: 26dp top) and whether sheets have a drag handle (code: none).
- Exact spacing scale — all padding/margins in code are assumed values; the mockup text gives no numbers.
- Failed-badge placement on the popup (code: full-width between note and buttons).
- Tab bar: icons or text-only (code: text-only).
- Edit sheet: whether the details/note line is editable (code: not editable).
- Styling for post-mockup additions: "Need a moment" link, "Next mission (N waiting)" button, missed-while-off banner.
- Lock-screen presentation — now decided (Nov 29): notification saying "mission pending", card after unlock. Implementation pending; the existing "Mission waiting" notification is the vehicle.
- List-row tap behaviour (code: opens preview popup) and long-press delete (code: present; spec says missions are never deleted — see §2.8).

## What already matches well (no work needed)

- Popup structure: half-screen, 48% scrim, pulsing-dot kicker, title/meta/note hierarchy, failed badge copy, two-row v0.4 buttons (except Doing colour).
- Snooze sheet: all 14 presets with correct computed times, Show more/less, black custom-time button.
- Clock picker: 196dp face, readout colour split (minutes blue), hour/minute/AM-PM controls, day line, live confirm label.
- Edit sheet: labels, pre-filled field, chip selection style, Cancel/Save weights.
- Overlays: timings, pop/shake, auto-hide, tap-to-skip, reduced-motion, sub-lines.
- List: greeting + live count, filter chips (behaviour), pink failed cards, done strike-through, Passed flash timing, section grouping.
