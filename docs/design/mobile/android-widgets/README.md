# Android Home Screen widgets — UX design (parity rows 7, 8 and 10)

Status: design for Kedar's check. Andrew builds from it after the merge. No app code is in this change.
Scope: rows 7, 8 and 10 of the Android and iPhone parity table (task `03c9de6f`): the small "Needs you" widget, the
"Workspace glance" widget in two sizes, and the tap that opens the widget's project. Row 9 (Lock Screen widgets) stays
iPhone only: Kedar agreed to this exception in the parity table.
Source of the behaviour and the words: `ios/Widgets/OrchaWidgets.swift`, `ios/Shared/WidgetShared.swift`,
`ios/Orcha/App/WidgetPublisher.swift` and `ios/Orcha/App/NotificationManager.swift`, read at `26377504`.

Pictures: [`android-widgets.html`](android-widgets.html) (open in a browser; add `?board=<id>` to see one board) and
one image per board in [`renders/`](renders/). The rows of an image are the states. The columns are **Android light,
Android dark, light at the largest text, dark at the largest text** (Android font scale 2.0). Every state is drawn in
all four.

Design language: the iPhone widget colours, sizes and glyphs. The widget follows the light or dark setting of the
phone, not the skin that the person selected in the app. The home screen and the widget picker are Android system
screens: the phone draws them.

## 1. Screen list

| Board (image) | Parity row | What it shows | iPhone source | Android place |
|---|---|---|---|---|
| [`needs`](renders/needs.png) | 7 | "Needs you" widget, 2 × 2 cells: count and breakdown | `OrchaWidgets.swift:243-377` | new widget |
| [`glance`](renders/glance.png) | 8 | "Workspace glance" widget, 4 × 2 cells: three rows and the last update | `OrchaWidgets.swift:381-606` | new widget |
| [`glance-large`](renders/glance-large.png) | 8 | The same widget after a resize to 4 × 4 cells: also the agents and the headline | `OrchaWidgets.swift:491-538` | same widget |
| [`open`](renders/open.png) | 10 | The tap: Home of the widget's project | `OrchaWidgets.swift:67-70`, `OrchaApp.swift:57-63`, `AppModel.swift:557` | existing screens; the link `orcha://needs/<project id>` is new |
| [`picker`](renders/picker.png) | 7, 8 | The two entries in the Android widget picker | `OrchaWidgets.swift:250-252, 388-390` | names, descriptions and previews are new |

## 2. Flows

```
Home screen ─ hold ─► Widgets ─► Embodent ─► "Needs you" (2 × 2)  or  "Workspace glance" (4 × 2, resizes to 4 × 4)

App open on a project ─► the project loads ─► numbers, agents and time are saved ─► widgets draw again
Background check (only with "Needs-you alerts" on, about every 15 minutes) ─► the same, for every project that answers

Tap on a widget
 ├─ project on this phone ─► the app opens Home of that project (it changes project when another one is open)
 ├─ project not on this phone ─► the app opens where it was, nothing else changes
 └─ no project paired ─► the app opens on "Add your Embodent"
```

## 3. Rules (the same as the iPhone unless section 6 lists a difference)

1. **What counts.** Tasks that wait for verification + plans that wait for approval + open requests aimed at the
   paired person or at nobody (`WidgetPublisher.swift:15-19`). The QA and workflow rows of Home → Needs you do not
   count, as on the iPhone.
2. **Which project.** The project that the person opened last and that has saved numbers. A project whose first load
   failed has none, so the widget shows the one opened before it. When no project has saved numbers, the widget shows
   the state "no project" with the same words, as on the iPhone. "Other workspaces" is the sum of the other paired
   projects, from the 8 projects opened last.
3. **When it changes.** Each time the open project loads, and at each background check. The background check runs
   only while the "Needs-you alerts" switch is on, as on the iPhone (`NotificationManager.swift:72`). It still reads the
   projects and saves the numbers when Android blocks the alerts of the app: only the alerts stop then. With the switch
   off, the widget changes only while the app is open.
4. **A read that fails changes no number.** The last numbers stay. Never show 0 because a read failed.
5. **Signed out.** When the server answers "sign in", the widget says "Signed out", the dot and the count go grey, and
   the old numbers stay. These words show in every size: they never leave. The first load that works removes this state.
6. **Dot.** Grey: no project or signed out. Red: at least one open request. Amber: something waits. Green: nothing waits.
7. **Agents (4 × 4).** AI agents only. Blocked or stopped first, then waiting or in review, then working, then idle.
   4 agents at most. The number next to "Active work" counts the agents that work, wait or are in review, from all
   agents of the project. With no agents, the block is absent.
8. **Headline.** Without a saved headline the block is absent and there is no gap: this is the normal state on most
   phones. 4 × 2: only when nothing waits, 2 lines. 4 × 4: in every state that has a headline, 3 lines. A later
   load with the same three numbers (to verify, plans, requests) keeps the saved one. When one of them changes, the
   headline leaves until the phone makes the next one, 30 minutes after the last at the earliest: an old headline can say
   the opposite of the numbers. In 4 × 4 the caption has the time of the headline, in the form of the footer:
   "Headline · 9:02 AM".
9. **Tap.** The whole widget is one target. It opens Home of the widget's project; a page that was open over Home closes. There are no other tap parts.
10. **Project removed from the phone.** Its saved numbers go with it. The widget shows the project opened before it,
    or the state "no project".

**What leaves when there is less room.** The pictures use 184 × 184, 380 × 184 and 380 × 388 dp. Phones have other
cell sizes. Measure the real size and take lines out in this order, never cut a line in the middle:

| Widget | Order in which parts leave | Smallest size drawn |
|---|---|---|
| 2 × 2 | "+N in other workspaces" → padding 16 to 12 dp and count 48 to 36 dp (30 dp at the largest text) → "Needs you" | 130 × 130 dp |
| 4 × 2 | Padding 16 to 12 dp and count 22 to 18 sp → tags at the right → footer (then "Signed out" takes the place of "need you" in the header) | 276 × 130 dp |
| 4 × 4 | Agents 4 and 3 → headline → the rest as 4 × 2. At the largest text, when something waits: headline → agents 4 and 3 | the 4 × 2 layout |

Inside the footer, "+N elsewhere" leaves first, then the time. "Signed out" never leaves.

Breakdown of the 2 × 2 widget: keep each number and its word together ("2 plans") only when the text then fits on
2 lines. If it does not fit, use normal spaces, so that a line can end between the number and the word. At
130 × 130 dp and the largest text, "1 verify · 2 plans · 2 req" needs this. With
every count under 100 nothing is cut; from 100 up the second line can end with "…".

## 4. Words

All words are the iPhone words, except the two marked in the table, with "workspace" and "Embodent" as they are there.

| Place | Words | iPhone source |
|---|---|---|
| Picker | "Needs you" / "How much waits on your decision, at a glance." | `:250-251` |
| Picker | "Workspace glance" / "What waits on you, and your agents." | `:388-389` (shorter: difference 19) |
| 2 × 2 | "Needs you"; the project name, or "Embodent" with no project | `:316-357` |
| 2 × 2, breakdown | "Open the app to pair"; "All clear"; "2 verify · 1 plan · 1 req" ("plans" above 1; "verify" and "req" never change) | `:359-367` |
| 2 × 2 | "+2 in other workspaces" | `:347` |
| 4 × 2 and 4 × 4, header | the project name, the count, "need you" | `:419-442` |
| Rows | "1 task to verify" / "2 tasks to verify"; "1 plan to approve" / "2 plans to approve"; "1 open request" / "2 open requests"; tags "Verify", "Plan", "Request" | `:220-232` |
| Rows at 0 | "No verifys waiting", "No plans waiting", "No requests waiting" | `:477` |
| Nothing waits | "Nothing waits on you" | `:450` |
| 4 × 4 | "Active work", "Headline"; "Working", "Waiting on you", "In review", "Blocked", "Stopped", "Idle" | `:491-538`, `:596-606` |
| Footer | "+2 elsewhere", "Updated 14:05" | `:556-567` (the time is difference 3) |
| No project | "No workspace yet" / "Open Embodent and pair a workspace" | `:568-581` |
| Signed out (**new on the widget**) | "Signed out": the word of the Android project list | `HomeScreens.kt:190` |

## 5. States on every board

| Board | Loading | Empty | Error | Offline (stale) | Read-only |
|---|---|---|---|---|---|
| `needs` | Grey shapes, less than a second | No project: "Open the app to pair". Nothing waits: "All clear" | Signed out: grey dot and count, "Signed out" | The last numbers stay, no sign (as on the iPhone) | A paused project shows its numbers in the same way. The widget has no controls |
| `glance` | Same | No project: "No workspace yet". Nothing waits: with and without the headline | Signed out: grey dot and count, footer "Signed out · Updated 22 Dec, 14:05" | The last numbers stay; the footer shows when they were read, with the date when it was not today | Same |
| `glance-large` | Same | Same, and "no agents" | Same | Same | Same |
| `open` | Home loads in its existing way | No project: "Add your Embodent". Project not found: the app stays where it was | Signed out: the existing "Can't reach this project" screen | The existing "Can't reach this project" screen with Try again | Home with its existing banner |
| `picker` | System screen | Shows the sample numbers also with no project | None | None | None |

Also drawn: other projects wait, open request, one of each kind, no tasks to verify, a long name with large numbers,
and the smallest size (also signed out).

## 6. Differences between Android and iPhone

| # | Topic | iPhone | Android (this design) | Why |
|---|---|---|---|---|
| 1 | Lock Screen widgets | Circle, rectangle and line (`:252`, `:265-314`) | None | Agreed exception (row 9). Alerts do this job on Android |
| 2 | Signed out | No sign: the old numbers stay as if they were good | The words "Signed out", grey dot, grey count | In the approved plan. Old numbers that look good are misleading |
| 3 | Time in the footer | "Updated 3 min, 20 sec ago", counts live (`:562`). The time is saved only when something in the widget changes: a number, an agent, the name or the headline (`WidgetPublisher.swift:33-41`), so a laptop that is off and a quiet laptop look the same | "Updated 14:05", in the 12 or 24 hour form of the phone; an earlier day "Updated 22 Dec, 14:05". It is the time of the last read that worked, also when no number changed | An Android widget does not count live for this text. In the approved plan. The person can see that the numbers are old |
| 4 | Sizes | Two fixed families, medium and large, picked one by one (`:390`) | One widget, 4 × 2, that the person resizes to 4 × 4 | Android pattern. In the approved plan |
| 5 | Text size | Fixed. It does not follow the text size setting | Follows the text size setting, up to 1.5 times. The count of the 2 × 2 widget stays 48 dp (smaller only in a small cell, section 3) | Android pattern. Above 1.5 the lines do not fit |
| 6 | At the largest text | No change (row 5) | 2 × 2: the breakdown takes 2 lines and "+N in other workspaces" is left out. 4 × 4: the headline shows only when nothing waits, and then with 2 agents | Follows from 5 |
| 7 | Small text and marks | Tags 9.5 pt; footer and "other workspaces" 10 pt; number next to "Active work" at 80% strength (`:195`, `:348`, `:549`, `:564`); lines 0.5 pt | 11 sp for the smallest text; the number at full strength; lines 1 dp | Easier to read; Android has no half dp line on every screen |
| 8 | Sizes smaller than the picture | The system gives fixed sizes per phone | Parts leave in the order of section 3. Smallest size drawn | Android launchers have many cell sizes |
| 9 | Which project | The project at the front of the store. A background check puts each project with a change at the front (`WidgetShared.swift:46-50`), so the widget can change project by itself. Opening a project with no change does not put it at the front (`WidgetPublisher.swift:36`). "Other workspaces" are the 8 projects with the newest change | The project that the person opened last. A background check never changes it. "Other workspaces" are from the 8 projects opened last | The iPhone comment says "Most-recently-viewed workspace first": the change is not wanted there either (section 9) |
| 10 | Project removed from the phone | Its numbers stay in the widget (`forgetContainer`, `AppModel.swift:336`, does not touch the widget store) | Its numbers go with it | A widget for a project that is gone opens nothing |
| 11 | Headline, when it is made | Also at a background check, for the first project (`NotificationManager.swift:81-88`) | Only while the app is open, on phones with Gemini Nano. It can be older than the numbers | Android rule for the on-phone model. It comes with the later task `6cc880e1` |
| 12 | Loading | The system greys out a sample (`:30-32`) | Grey shapes with no words | Android has no such system drawing |
| 13 | Picker | The gallery shows the person's own numbers, or the sample "Acme EHR" before pairing (`:34-38`) | Always the sample "Acme EHR": 2 tasks to verify, 1 plan | A preview is a fixed drawing on most Android versions |
| 14 | Number change | The digits of the small widget roll (`contentTransition`, `:337`) | The new number shows at once | Android widgets have no such animation |
| 15 | Tinted home screen | The count and the glyphs take the tint of the home screen (`widgetAccentable`, `:170`, `:340`, `:435`) | The widget keeps its colours | An iOS feature |
| 16 | Corners and margins | iOS sets them | The system corner radius (28 dp drawn; 16 dp before Android 12) and 16 dp padding | System values |
| 17 | Count that is too wide | The 48 pt count shrinks to 60% at the least (`:338`) | It does not shrink; 4 digits fit in the 2 × 2 widget | Not needed at this width |
| 18 | Breakdown at the normal text size | 1 line, cut with "…" (`:342-345`) | Up to 2 lines | The words are the content; cutting them hides an item |
| 19 | Text of "Workspace glance" in the picker | "What waits on you, your agents, and the on-device headline." (`:389`) | "What waits on you, and your agents." | The headline needs Gemini Nano, which most phones do not have. One picker text serves all phones |
| 20 | Tap while a page is open over Home | The page stays in front (`openContainer`, `AppModel.swift:557`, does not close it; read in the code, not run) | The page closes and Home shows | The person taps the count to see the list |
| 21 | Screen reader, "Active work" and "Headline" | Headings (`:553`) | Plain text | Android widgets have no heading mark that works on every version |

## 7. Notes for Andrew (Android build, task `57d89156`)

- Two widgets: "Needs you" (target 2 × 2, not resizable below 130 × 130 dp) and "Workspace glance" (target 4 × 2,
  resizable, 4 × 4 layout from a height of 340 dp). Category `home_screen` with `not_keyguard`, so that newer
  tablets and phones do not offer them on the lock screen. Put the file with `not_keyguard` in `res/xml-36`; older
  versions keep the normal file in `res/xml`.
- A 4 × 3 size keeps the 4 × 2 layout with more space above the footer.
- Save one record per project when it loads: id, name, three counts, AI agents (alias, status), headline, time of the
  last read that worked, signed out yes or no. Write from the project load and from `alerts/AlertCheckWorker.kt`. Do
  not start a second background job.
- The open project loads every few seconds. Draw the widgets again only when a value they show changed, and for the
  time at most once each minute.
- Link: `orcha://needs/<project id>`, and `orcha://open` with no project. The manifest accepts only
  `orcha://auth/callback` and `orcha://qa` today. Unknown id: open the app and change nothing. When the app is locked,
  the tap waits for the unlock, the same as the tap on an alert.
- Colours: `OrchaWidgets.swift:98-112`. The widget needs its own values. They are close to the Linear values in
  `ui/theme/OrchaPalette.kt`, but not the same: dark panel, surface, border, second text, accent, amber and red differ,
  and light green, amber and red differ. Do not use the wallpaper colours of the phone.
- Glyphs: `OrchaWidgets.swift:136-187`, drawn at 13 dp (18 dp in the state "No workspace yet"). They grow
  with the text, up to 1.5 times.
- Build it without the headline first. The headline space needs no change later: the block is absent until a headline
  is saved.
- `NeedsYouAlerts.kt` returns early when the alerts are blocked. Move the read and the save of the widget numbers before
  that check (rule 3).
- API: no new request. The widget uses what the app loads today.

## 8. Accessibility

- One tap target on each widget, 130 dp or more in both directions. The 2 × 2 widget is one item for the screen reader.
  The other widget reads its texts one by one, as on the iPhone.
- 2 × 2 reads the iPhone sentence (`:369-376`): "openorcha, 3 need you: 2 verify · 1 plan. 2 more in other workspaces".
  Signed out adds ". Signed out". No project: "Embodent. Open the app to pair a workspace."
- 4 × 2 and 4 × 4 read the header as "openorcha, 3 need you" or "openorcha, all clear". When "Signed out" is in the
  header, the sentence is "openorcha, 3 need you. Signed out". Then each row, "Active work",
  each agent as "Andrew, Working", the headline and the footer. The glyphs and the tags are not read.
- Contrast on the widget, computed from the colour values: text 15.9:1 or more, `text2` 7.1:1 or more, `text3` 5.6:1 or
  more (5.2:1 on a tag), the accent count 5.6:1 or more. All text is above 4.5:1.
- The amber mark in light is 2.3:1 and the dim done mark is lower. They are decoration: the row words and the numbers
  say the same thing, so no meaning depends on a colour. They are the iPhone values.

## 9. Self-check before hand-off

- Frames: 5 boards, 47 states, 188 frames (47 in each of the four columns).
- Frame audit (every text node and tap target): tap targets under 48 dp: 0. Text under 4.5:1 (3:1 for large text): 0.
  Script errors: 0. Text cut: only the long project name that the state "long name" cuts on purpose (6 frames).
- Widgets with content taller than the widget: 0 of 164 drawn widgets.
- 6 largest-text app screens in board `open` are taller than the phone and scroll. In the board `picker` the system
  sheet scrolls at the largest text.
- Breakdown of the smallest 2 × 2 widget at the largest text: 2743 combinations of counts from 0 to 99 measured, 0 cut.
- Pictures: each `renders/*.png` is a 256-colour export. Compared pixel by pixel with its full-colour render, the
  largest difference is 8 of 255 in one colour channel.
- Words: 34 iPhone widget words were each found in `OrchaWidgets.swift` by an exact search. "Signed out" and the words
  of the existing app screens in board `open` (13) were each found in `HomeScreens.kt` or `WorkspaceScreen.kt`. The
  picker text of "Workspace glance" is the one new text (difference 19).
- Differences: every state was read against `OrchaWidgets.swift`, `WidgetShared.swift`, `WidgetPublisher.swift` and
  the sweep in `NotificationManager.swift:71-90`. Section 6 lists 21.
- Not measured: a real launcher. The build task checks the widgets on a Pixel and a Samsung phone or emulator, in
  light, dark and the largest text.

**iPhone points found while reading the source.** This design does not change the iPhone app. They are for a later step:

1. `OrchaWidgets.swift:477` makes "No verifys waiting" from the tag. The text is not correct English. Android copies it,
   because the words must match. A better text for both apps is "No tasks to verify"; it needs Kedar's word.
2. `AppModel.swift:336` (`forgetContainer`) leaves the numbers of a removed project in the widget (difference 10).
3. `WidgetShared.swift:46-50`: a background check can change the widget's project (difference 9).
4. `WidgetPublisher.swift:33-41`: the time does not show that a laptop stopped answering (difference 3).
