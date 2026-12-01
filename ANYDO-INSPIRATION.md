# Any.do inspiration for the Missions app UI overhaul

Reference only — distilled patterns from older Any.do screenshots and reviews
(roughly 2012–2023 era Android app). No redesign here; borrow what maps onto
Missions (mission list rows, the popup card with Done/Doing/Snooze/Edit, snooze
options, swipes/gestures, the planning view).

## 1. List rows

- **One circle, one line, one time.** Every row is a hollow circle on the left,
  the task title in one line, and at most a small time badge (e.g. "3:30 PM") on
  the right. Nothing else on the row. ([official Android promo shot](https://www.any.do/v4/images/android/android-to-do@2x.png))
- **Rows are grouped by when, not by list.** Section headers are Today /
  Tomorrow / Upcoming / Someday (blue, small caps), each with a small "+" on
  the right to add straight into that bucket. A completed task stays in place,
  greyed out with a strikethrough and a small grey × to delete it.
  ([2019 screenshot](https://fossbytes.com/wp-content/uploads/2019/06/anydo.jpg))
- **Meta lives in tiny icons, not words.** Repeat, subtask count, attachment,
  link, and list are shown as small grey icons after the title — never a
  sentence of metadata. ([official Android promo shot](https://www.any.do/v4/images/android/android-to-do@2x.png))
- **Overdue is a count, not a red row.** A single line above the list —
  "You have 4 overdue tasks" — instead of colouring every late row red.
  ([DroidViews 2018 guide](https://www.droidviews.com/any-do-a-beginners-guide/))
- **A greeting + count sets the tone.** "Good Morning, Alex — What's your
  focus for today?" with the date, then the list. Missions already does this;
  Any.do pairs it with one focus question rather than a status line.
  ([daily planner shot](https://www.virtosoftware.com/edu/best-calendars-for-college/))
- **Lists as a grid, not a drawer.** A "My Lists" view shows All Tasks /
  Today / Tomorrow / Future tasks as large tiles with item counts
  ("Today · 1 ITEM"), plus a "+" tile. ([DroidViews 2018 guide](https://www.droidviews.com/any-do-a-beginners-guide/))

## 2. Task detail card

- **Card floats over a dimmed list, title first.** A white rounded card
  overlays the list: bold title, then a sub-line "Today, 22:00, Alert" and an
  Edit link. No header bar, no chrome — the card is the whole surface.
  ([2012 promo, detail card on right phone](http://lh5.ggpht.com/-kqByW9ibKqs/UJtzOpLvrUI/AAAAAAAAEVk/qejQ8DvA6qQ/unnamed%252520%2525281%252529-horz_thumb%25255B2%25255D.jpg?imgmax=800))
- **Actions are a labelled icon row, not buttons.** Five icons with a word
  under each: Priority (!!), Folder, Time (bell), Notes, Share. Tapping one
  opens its editor; the card itself stays put. (Same source as above.)
- **Detail rows are one line each with a toggle where it fits.** Breadcrumb
  "My lists > Personal" at top, then rows: "Add to My Day" (target icon),
  reminder "Tomorrow at 14:45 PM" with a bell and a red on/off toggle,
  category "Personal", "Add tags" (#). Subtasks get a "0%" progress line and
  an add placeholder; Notes get a placeholder, not a wall of text.
  ([detail card](https://www.any.do/_next/static/media/reminder.26870310.webp))
- **Everything is a row you can tap; nothing is a form.** No save button, no
  field labels above inputs — each row is its own control.

## 3. Reminder popup / notification card

- **Four round icon buttons in one row.** The reminder that appears over other
  apps is a small white card: task title, then four circular buttons —
  Dismiss (red ×), Snooze (yellow bell), Focus (green stack), Done! (blue
  check). One row, no grid, no text labels — the colour + icon carries it.
  ([Any.do support: how notifications work](https://support.any.do/en/articles/8610107-how-notifications-work-permissions-sounds-daily-push-snooze))
- **Same four actions in the Play listing shot.** A bottom reminder card over
  the calendar shows Ignore (×), Snooze (bell), Focus (tree), Complete (✓) as
  four circles. Consistent across years — this is the stable pattern.
  ([Japanese Play listing](https://ja.okayparks.com/detail/com.anydo))
- **Watch version is even stricter.** Header "ANY.DO", a blue "RIGHT NOW"
  banner, the task in large type, one grey sub-line "Scheduled for 10:15 AM",
  one grey SNOOZE button. Hierarchy: what, when, one action.
  ([Apple Watch reminder](https://www.any.do/v4/images/apple-watch/apple-watch-reminder@2x.png))
- **"Focus" is a first-class action.** Not Done, not Snooze — a mode that
  brings the task front and centre. Maps directly onto Missions' Doing.
  ([Any.do support](https://support.any.do/en/articles/8610107-how-notifications-work-permissions-sounds-daily-push-snooze))

## 4. Snooze sheet

- **Snooze is one tap, then gone.** From the reminder card, tapping Snooze
  offers a short row of durations — no separate screen, no clock picker
  unless you ask for Custom. Any.do's Moment flow uses the same ladder:
  tomorrow, in 2 days, in a week, someday.
  ([Moment write-up](https://hesam.pages.dev/2013/2/20/4008370/any-do-moment-manage-your-to-do-list))
- **Time-of-day is a bubble row, not a picker.** In Moment, choosing "today"
  shows Morning / Noon / Afternoon / Evening / Night as large bubbles, each
  with the hour it means; custom time is the escape hatch, not the default.
  ([Moment write-up](https://hesam.pages.dev/2013/2/20/4008370/any-do-moment-manage-your-to-do-list))
- **Snoozing from a notification re-arms visibly.** The reminder banner
  ("ANY.DO — Reminder — Book tickets to Italy, 1h ago") stays attached to
  the task so a snoozed item is findable again.
  ([detail card](https://www.any.do/_next/static/media/reminder.26870310.webp))

## 5. Gestures

- **Swipe across a row = complete.** A horizontal swipe strikes the task
  through and marks it done — the signature Any.do gesture, described in
  nearly every review. Fast, one-handed, satisfying.
  ([Gizmodo](https://gizmodo.com/download/any-do), [ProdApps review](https://productivity-apps.com/apps/any-do))
- **Swipe left/right in Moment = decide.** In the planning flow, swiping a
  task left or right moves it between buckets instead of opening anything.
  ([SoftwareAdvice reviews](https://www.softwareadvice.co.uk/software/77796/any-do?industry_type[]=69))
- **Drag to reorder and reschedule.** Long-press drag moves a task within a
  list and onto another day; no edit sheet needed for the common moves.
  ([Gizmodo](https://gizmodo.com/download/any-do))
- **Shake to clear finished tasks.** A physical gesture for bulk cleanup —
  completed items vanish with a shake. (Cute; optional.)
  ([ProdApps review](https://productivity-apps.com/apps/any-do))
- **The failure mode to design around:** users report accidentally swiping
  tasks away and then not finding them again. Any undo affordance (or a
  visible "recently cleared" spot) matters as much as the gesture.
  ([Capterra reviews](https://www.capterra.co.uk/software/173614/any-do?countries[]=us))

## 6. Moment — the planning view

- **One task at a time, four buttons.** Moment walks the day's tasks one by
  one; each card has exactly four choices: Today, Later, Done, Delete. No
  list is visible while you decide — one decision, then the next card.
  ([Todoist vs Any.do](https://activity-tracker.io/blog/todoist-vs-any-do), [Zapier](https://zapier.com/blog/anydo-features/))
- **"Later" is a ladder, not a date picker.** Tomorrow, in 2 days, next week,
  someday. The buckets match the list's own sections, so triage and browsing
  use the same mental model. ([PhoneArena, 2013](https://www.phonearena.com/news/Any.DO-updates-its-to-do-app-with-Moment-to-help-you-plan-your-day_id40018))
- **It runs on a schedule you pick.** A daily push at a chosen hour opens
  Moment with one tap; finishing the queue plays a congratulatory line
  ("Like a Boss!", "Today is the day!").
  ([Moment write-up](https://hesam.pages.dev/2013/2/20/4008370/any-do-moment-manage-your-to-do-list), [Fresh Squeezed Mom](https://freshsqueezedmom.com/category/organizing/))
- **"Someday" is a real bucket.** Parked items leave the daily flow and don't
  pop up repeatedly — but they resurface in the next Moment, which users
  called repetitive. Worth copying the bucket, not the resurfacing.
  ([ProdApps review](https://productivity-apps.com/apps/any-do))
- **My Day is a separate, smaller list.** Only the tasks you chose for today;
  removing one from My Day leaves it safe in its home list. A task can exist
  without being on today's plate. ([Todoist vs Any.do](https://activity-tracker.io/blog/todoist-vs-any-do))

## 7. Capture (quick add + voice)

- **A permanent "I want to..." bar sits at the bottom** of the list, with a
  blue circular "+" beside it. Typing there is the whole add flow — no
  separate create screen for the common case. Bottom tabs: Tasks / Calendar /
  Moment. ([official Android promo shot](https://www.any.do/v4/images/android/android-to-do@2x.png))
- **Type or speak, dates understood.** "Call Alex tomorrow at 2 PM" typed or
  spoken becomes a scheduled task — Smart Type parses the date/time out of
  the sentence. ([ProdApps review](https://productivity-apps.com/apps/any-do))
- **Voice Mode exists as a first-class entry point.** Speak a stray thought,
  it lands as a task with a reminder. Directly relevant to the voice-button
  idea for Missions. ([ProdApps review](https://productivity-apps.com/apps/any-do))

## 8. Visual style (cross-cutting)

- **White space + one calm blue accent.** Clean, restrained, lots of breathing
  room; blue is the only strong colour (buttons, badges, "RIGHT NOW" banner).
  ([ProdApps review](https://productivity-apps.com/apps/any-do))
- **Small blue section headers, grey everything else.** Section labels in
  small blue caps; meta text grey and small; titles black and the only large
  type on screen. ([2019 screenshot](https://fossbytes.com/wp-content/uploads/2019/06/anydo.jpg))
- **Rounded cards, soft shadows, no hard borders.** Cards float on white or a
  soft gradient/photo background; dividers are hairlines or absent.
  ([daily planner shot](https://www.virtosoftware.com/edu/best-calendars-for-college/))
- **Bottom tab bar is three items, text + icon.** Tasks / Calendar / Moment
  (older: Tasks / Calendar / Settings). Nothing more. ([2019 screenshot](https://fossbytes.com/wp-content/uploads/2019/06/anydo.jpg))
- **Current Play screenshots are the same language, 2026 edition.**
  ([AppBrain, 9 screenshots from the Play listing](https://www.appbrain.com/app/any-do-to-do-list-calendar/com.anydo))
