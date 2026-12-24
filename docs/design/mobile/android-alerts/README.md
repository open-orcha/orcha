# Android alerts and alert settings — UX design (parity rows 1 to 6)

Status: design for Kedar's approval. Andrew builds from it only after Kedar approves. No app code is in this change.
Scope: rows 1 to 6 of the Android and iPhone parity table (task `03c9de6f`): alerts on the phone, the tap on an
alert, the on/off switch with the permission request, the test alert, the app icon badge, and alerts that are
cleared once seen in the app.
Source of the behaviour and the words: the iPhone app (`ios/Orcha/App/NotificationManager.swift`,
`ios/Orcha/Screens/SettingsScreen.swift`, `ios/Orcha/App/AppModel.swift`), read at `af2bf639`.

Pictures: [`android-alerts.html`](android-alerts.html) (open in a browser; add `?board=<id>` to see one board) and
one image per board in [`renders/`](renders/). Each image is one parity row: the rows of the image are the states,
the columns are **Android light, Android dark, light at the largest text, dark at the largest text** (Android font
scale 2.0). Every state is drawn in all four.

Design language: the apps' default **Linear** skin, the existing Settings rows, buttons and banners. No new
colours. Notifications, the permission question and the home screen are Android system screens: the phone draws
them, the app only gives the words.

## 1. Screen list

| Board (image) | Parity row | What it shows | iPhone source | Android place |
|---|---|---|---|---|
| [`settings`](renders/settings.png) | 3 | The "Needs-you alerts" switch, the Android permission question, permission refused | `SettingsScreen.swift:376-438` | `ui/screens/SettingsScreen.kt:393`, section Notifications |
| [`test`](renders/test.png) | 4 | "Send test alert" and each result | `SettingsScreen.swift:394`, `NotificationManager.swift:198-228` | same section |
| [`alert`](renders/alert.png) | 1 | The alert on the lock screen and in the notification list; the three kinds; a group | `NotificationManager.swift:71`, `:133-162` | new (the app posts no notification today) |
| [`open`](renders/open.png) | 2 | The tap: the exact task or request opens | `AppModel.swift:281` | the existing task and request screens, plus four landing states on the way in (drawn, not built: difference 17); the QA link route in `MainActivity.kt` is the model |
| [`badge`](renders/badge.png) | 5 | The app icon badge: Pixel dot, Samsung number | `NotificationManager.swift:109` | drawn by the home screen |
| [`seen`](renders/seen.png) | 6 | Alerts seen in the app leave the list and do not come again | `NotificationManager.swift:114`, `AppModel.swift:643` | new |

## 2. Flows

```
Settings ─ Notifications
 ├─ Needs-you alerts (switch, off after install)
 │    turn on ─► Android asks "Allow Embodent to send you notifications?" (the switch stays off until the answer)
 │                 ├─ Allow ───────► switch on ─► Send test alert + status line show
 │                 └─ Don't allow, or question dismissed ─► switch stays off + message under the switch (Settings)
 │    turn off ─► checks stop; the app's alerts leave the notification list; the badge goes
 ├─ Send test alert ─► alert 3 seconds later (also while the app is open) ─► tap opens the item
 ├─ Notification settings          (existing row, only with a project open)
 └─ System notification settings   (existing row)

Background check (about every 15 minutes at best; Android decides the time)
 └─ one alert for each NEW waiting item ─► lock screen, notification list, icon badge
      tap ─► open that project ─► Home ─► the task or the request        (Back: Home)

App open on a project ─► every waiting item of that project counts as seen
 └─ its alert leaves the list; it does not alert again for the same wait
```

## 3. Rules (the same as the iPhone unless section 6 lists a difference)

1. **What alerts.** Only three kinds: a plan that waits for approval, a task that waits for verification, and an
   open request aimed at the paired person or at nobody. The other rows of Home → Needs you (QA time limits, QA
   drafts, workflow decisions) do not alert.
2. **One alert for each new item**, with the default sound. An item alerts once for one wait.
3. **Every paired project is checked**, the home address first, then the remote address. A project that does not
   answer is skipped without an alert and without an error. **A project that did not answer keeps its seen items
   and its alerts**: its alerts stay in the list, and nothing alerts a second time when the laptop is back
   (difference 14).
4. **Timing.** The check runs in the background, at the earliest every 15 minutes. Android decides the exact time
   (battery saver and Doze make it later). The help text says "expect 15 minutes to an hour, not instant. Battery
   Saver can make it longer."
5. **App open.** Real alerts do not show while the app is open. The test alert does. On Android a check can run
   while the app is open (the first one starts just after turn-on). Such a check posts no alert and does not
   store the items of the other projects as seen: they alert at the first check after the app leaves the
   foreground. The items of the open project are seen by rule 7 (difference 19).
6. **Tap.** The project of the alert opens (the app switches project when another one is open), Home is selected,
   the task or request is pushed. Back goes to Home. If the project is no longer on this phone, the app opens
   where it was and nothing else happens (rule 11 removes the alerts of a removed project, so this is only for
   a tap at the same moment).
7. **Seen.** Each time the open project loads, all its waiting items count as seen: their alerts leave the list.
   Alerts of other projects stay.
8. **Again.** An item that was resolved and later waits again (a new plan, a reopened request) alerts again.
9. **Switch.** Off after install. While Android asks for the permission, the switch stays off and the test row
   does not show; the switch turns on only after Allow, as on the iPhone (`SettingsScreen.swift:391`,
   `:424-428`). The setting is kept on the phone. Off stops the checks and the alerts, and
   removes the app's alerts from the notification list, so the icon badge goes too (difference 15). The list of
   seen items is kept: after off and on, an item that alerted before does not alert again.
10. **Blocked.** Android drops an alert without an error when notifications are off for the app or for the
    "Needs you" channel. The app checks both before each test alert and at each turn-on of the switch. If either
    is off: a test shows the blocked message (the switch stays on), and at a turn-on the switch stays off, with
    the refused message (differences 1 and 16).
11. **Project removed.** When a project is removed from the phone, its alerts and its seen items go with it
    (difference 18).

## 4. Words

The words are the iPhone words. Only the system name changes ("iOS" reads "Android").

| Where | Android words | iPhone words (if not the same) |
|---|---|---|
| Section title | Notifications | |
| Switch | Needs-you alerts | |
| Switch help | Background checks post an alert when a plan, verification, or request starts waiting on you — tapping opens that exact screen. Android times the checks: expect 15 minutes to an hour, not instant. Battery Saver can make it longer. | …iOS times the checks… |
| Permission refused | Notifications are blocked for Embodent — enable them in Android Settings, then flip this back on. | …in iOS Settings… |
| Message actions (Android only) | **Settings** (opens the app's notification page). Inline message under the switch, with a Settings action; no close button. The message has no timer. It goes when the switch is turned on again, or when the person leaves the screen | none |
| Test button | Send test alert | |
| Test status, before | Arrives in about 3 seconds | |
| Test status, an item waits | Arriving in 3 seconds — tap it to jump straight to that item. It shows even while the app is open. | |
| Test status, nothing waits | Arriving in 3 seconds — it shows even while the app is open. | |
| Test status, blocked (app notifications off, or the "Needs you" channel off) | Android has notifications blocked for Embodent — allow them in Settings → Apps → Embodent → Notifications, then retry. | iOS has notifications blocked… |
| Test status, failed (a real exception only) | Couldn't schedule the alert: `<the system's reason>` | |
| Test alert, nothing waits | **Embodent — test** / Notifications are working. Nothing needs you right now. | |
| Alert, plan | **Plan approval — `<project>`** / the task title | |
| Alert, verify | **Verify task — `<project>`** / the task title | |
| Alert, request | **Request for you — `<project>`** / the first 140 characters of the request | |
| Channel name (Android only) | Needs you | none |
| Channel description (Android only) | A plan, a task to verify or a request waits for you. | none |
| Existing rows, not changed | Notification settings · System notification settings | Notification preferences |

Words on the landing screens (board `open`) and on Home (board `seen`). All but one are in both apps today, on the
Quality link landing (`domain/QualityState.kt`, `ios/Orcha/Screens/Quality/QaComponents.swift`); the alert landing
reuses them as written. Four states of the table are drawn as new on the way in from an alert (difference 17): "While it
opens", "Item removed" (with its button), "Sign-in ended" and "Laptop not reachable". **They are not built, in either
app**: difference 17 says what the Android app does now.

| Where | Words | Status |
|---|---|---|
| While it opens | Opening | Existing, both apps |
| Item removed | **This item is no longer available** / It was removed from this project. | Existing, both apps |
| Item removed, button | Open Home | **New.** The Quality landing says "Open Quality"; an alert leads to Home |
| Sign-in ended | **Sign in again to open this** / Your sign-in for `<project>` ended. / Sign in | Existing, both apps |
| Laptop not reachable | **Can't reach this Embodent** / `<item>` opens when your laptop is back. / Try again | Existing, both apps |
| Home, laptop not reachable | Can't reach this Embodent. Showing what was last loaded. / Try again | Existing, both apps |
| Home, paused project | This project is paused or stopped on the laptop — resume it there to continue. | Existing Home banner, both apps (`WorkspaceScreen.kt:167`; the iPhone says "This Embodent is paused…", `WorkspaceScreen.swift:359`). Nothing is turned off for the person |
| Item found | No new words: the existing task or request screen with its normal action. The tag is the status the app shows today: "Blocked" for a task whose plan waits for the person (`TaskScreens.kt:618-622` draws `shownStatus`; `domain/TaskAttention.kt:32-33`; the iPhone rule is the same), "Needs verification" for a task to verify | Existing |
| Item already decided | No new words: the existing task or request screen, with its new status and no action button | Existing |

The system words are Android's own and are not ours to change: "Allow Embodent to send you notifications?",
"Allow", "Don't allow", "Sensitive content hidden", "Manage", "Clear all".

## 5. States on every board

| Board | Loading | Empty | Error | Offline | Read-only |
|---|---|---|---|---|---|
| `settings` | Permission question open; the switch stays off and the test row does not show until the answer (as on the iPhone) | No project open: no Notification settings row | Refused, question dismissed, or blocked in Android settings: switch stays off + inline message with Settings | No change: the switch is an on-phone setting | No change (paused project, view-only member) |
| `test` | None: the result comes in the same moment as the tap (difference 20) | Nothing waits: plain test alert | Blocked: app notifications or the channel are off in Android settings. Failed: a real exception. Both have a danger mark before the words (difference 21) | Works; uses the last loaded waiting item | Works |
| `alert` | None to see: the check runs in the background | Nothing waits: no alert | A project that does not answer is skipped, no new alert; it keeps its seen items and its alerts (the earlier alert stays, drawn) | Same as error | Alerts still come |
| `open` | "Opening" + skeleton (drawn, not built: difference 17) | Item removed; item already decided | Sign-in ended | "Can't reach this Embodent" + Try again | Paused project: the item opens with its normal action; nothing is off for the person. View-only member: the existing screen (parity row 150 owns that off state) |
| `badge` | None: the badge changes when a check ends | No dot, no number (also after the switch is turned off) | Stays as it was | Stays as it was | Stays as it was |
| `seen` | Alerts stay until the load ends | All seen: empty list, no badge | Load failed: alerts stay | Alerts stay | Paused project: Home shows its existing banner; items shown count as seen |

## 6. Differences between Android and iPhone

| # | Topic | iPhone | Android (this design) | Why |
|---|---|---|---|---|
| 1 | Permission question | iOS asks at the first turn-on. The switch stays off while iOS asks and turns on only when iOS says "allowed" (`SettingsScreen.swift:424-428`). Each time iOS says "not allowed" it stays off, with the refused message (`:429-431`) | Android 13 and later asks at the first turn-on. After two refusals Android does not ask again. While Android asks, the switch stays off and the test row does not show, as on the iPhone. A dismissed question (Back, or a tap outside) is not a refusal for Android, but the app gets the same answer, so the result is the same as "Don't allow": switch off + message; Android asks again at the next turn-on. Android 12 and earlier has no question. On every version the app runs the check of rule 10 at turn-on: the switch turns on only when an alert can show (app notifications on, channel on) | Android rule. Without the check the switch would turn on and no alert would come |
| 2 | Refused message | Error banner, no button. The Settings screen does not draw it: it shows on the next screen that draws the app's error line, such as Home (`HomeTabView.swift:165`) | Inline message under the switch, with a **Settings** action that opens the app's notification page; no close button. No timer: it goes when the switch is turned on again, or when the person leaves the screen | The person cannot be asked again, so the message must lead to the fix. Under the switch, it stays next to the control that it is about (the board `settings` draws the earlier snackbar, and the earlier help text "expect minutes to an hour"; section 4 has the words to use) |
| 3 | Channel | None | One channel, "Needs you", made with high importance (sound and heads-up). The person can change its sound, or turn it off, in Android settings. The app cannot raise the importance after the channel exists | Android needs a channel for every notification. A heads-up needs high importance |
| 4 | Row layout and icons | The switch row has no icon. The test button has the icon `bell.badge` (`SettingsScreen.swift:394`). The test status is beside the button (`SettingsScreen.swift:379-402`) | The switch row has a bell icon at the start. The test button has the same plain bell, not a bell with a badge. The test status is under the button | The existing Android Settings row has an icon at the start and its support text under the title (`ui/screens/SettingsScreen.kt:396-402`). The bell is a new icon for the Android app (`ui/icons/OrchaIcons.kt` has none today); one plain bell serves both rows |
| 5 | Test alert while the app is open | Banner | Heads-up notification (needs the high importance of row 3). A real alert also shows as a heads-up when the phone is in use and the app is not open, as the iPhone banner does | Same thing, Android name |
| 6 | Several alerts | iOS stacks them by app | The app makes one group for all its alerts, from all projects. From two alerts on, the list shows the group; it opens to single alerts. A tap on the closed group opens the app and keeps the alerts. The app removes the group summary with the last alert | Android pattern for several alerts of one app |
| 7 | Lock screen | Follows "Show Previews" | Follows "Sensitive notifications"; hidden text reads "Sensitive content hidden" | System settings, not ours |
| 8 | Icon badge | A number set by the app at each background check: every waiting item of the projects that answered, seen or not (`NotificationManager.swift:109`) | Drawn by the home screen from the app's alerts in the list, so it shows alerts not yet seen in the app and not swiped away. Pixel: a dot. Samsung: a number, the count of the app's alerts in the list (each alert counts as 1, the group summary is not counted) | Android has no app-set badge |
| 9 | Badge after "seen" | The number stays while items wait: `markSeen` (`NotificationManager.swift:114-121`) does not change it, and the next check sets the same count again | Goes with the alerts. After the open project loads, its alerts go, also when its items still wait. The badge goes when no alert of any project is left (rule 7: alerts of other projects stay) | Follows from 8. The iPhone number means "items that wait"; the Android badge means "alerts not yet seen" |
| 10 | Alert swiped away | Badge stays | Badge goes when the last alert is swiped away. The item does not alert again | Follows from 8 |
| 11 | Check timing | iOS background refresh | Android background work, at the earliest every 15 minutes; later with battery saver | Each system times its own checks. Same promise to the person |
| 12 | Existing settings rows | "Notification preferences" | "Notification settings" and "System notification settings" stay as they are today, under the new rows | Not part of rows 1 to 6 |
| 13 | On-device text | The widget headline can use on-device intelligence | Not on Android | Kedar: "iOS on device intelligence is not required" |
| 14 | A project that does not answer at a check | What was seen of it stays seen, so nothing alerts a second time (`NotificationManager.swift:120-126` at commit `26377504`, merged after the first version of this page). Its items leave the badge count until the laptop is back (`:105`) | It keeps its seen items and its alerts. Nothing alerts a second time; the badge does not drop | The seen rule is the same on both. The badge follows difference 8 |
| 15 | Switch turned off | The setting is saved (`AppModel.swift:273`); alerts already delivered stay in the list | The checks stop and the app's alerts leave the list, so the badge goes too | On Android the badge follows the alerts in the list (row 8). "Off" must not leave a badge behind |
| 16 | Notifications blocked after turn-on | iOS reports the blocked state to the app | Android drops the alert without an error. The app checks the app permission and the "Needs you" channel itself, before it says "Arriving", and shows the same blocked message for both | Android rule. Without the check the test would say "Arriving" and nothing would come |
| 17 | Tap on an alert when the item cannot show | The tap pushes the task or request screen directly (`AppModel.swift:281-288`). An item that is not in the loaded data (removed, or the project still loads after a switch) shows "Task not found / Pull to refresh the workspace." (`TaskScreens.swift:51-55`) or "Request not found / Refresh the workspace." (`RequestDetailScreen.swift:40`) | **Drawn, not built (in neither app).** Built: the app opens on Home with its usual loading and error states; the item opens when the project data has it; if the item is gone, Home shows "That item is no longer in this project." Drawn: four landing states, only on the way in from an alert or the test alert: "Opening" while the project and the item load; "This item is no longer available" + Open Home; "Sign in again to open this" + Sign in; "Can't reach this Embodent" + Try again. Words and layout of the Quality link landing. Inside the app, "Task not found" (`TaskScreens.kt:303-311`) and "Request not found" (`RequestScreens.kt:178-184`) do not change | "Not found" is wrong for an item that only loads, and it gives no way on when the sign-in ended or the laptop is not reachable. Better than the iPhone; the lead tracks the matching iPhone change |
| 18 | Project removed from the phone | Its alerts stay in the list; a tap on one does nothing (`AppModel.swift:283`) | Its alerts and its seen items are removed with the project | An alert that opens nothing is a dead end, and on Android it would keep the badge |
| 19 | A check that runs while the app is open | Does not happen: the check runs only from the background task (`NotificationManager.swift:47-53`). A real alert is hidden while the app is in front (`:186-191`) | Can happen: Android background work also runs while the app is open. It posts no alert and does not store the items of the other projects as seen; they alert at the first check after the app leaves the foreground | A line-by-line port of `NotificationManager.swift:91-108` would store every item as seen without an alert, and those items would never alert |
| 20 | Test button while the app works | No spinner, and the button is not turned off (`SettingsScreen.swift:394`; `LButton`, `Linear.swift:397`). The status line changes when the answer comes | The same: no spinner. The result is there in the same moment as the tap, so a spinner would never be seen. The board `test` still draws one in its state "loading": do not build it | Changed after the build check of PR #510 |
| 21 | Error result of the test | Plain `muted` text, the same look as a good result (`SettingsScreen.swift:397-399`) | The same `muted` text, with the app's outline warning triangle in the danger colour before the words of the two error results (blocked, failed) | An error must not look the same as a good result. Danger-coloured text is not used: it is under 4.5:1 in one skin (section 8) |
| 22 | Icon of an alert | iOS draws the app icon. The app gives nothing | The app must give a small one-colour icon and a colour: the app mark on the brand colour `#5E6AD2`. Android draws it with the app name and the time | Android rule: a notification without a small icon is not posted |
| 23 | Touch and hold on the app icon | Shows no alert | The home screen shows the newest alert of the app; a tap on it opens the item (board `badge`, "Touch and hold") | A feature of the Android home screen, tied to the badge (row 8). Not ours to change |

## 7. Notes for Andrew (Android build, task `74784909`)

- Permission: `POST_NOTIFICATIONS`, asked only from the switch. Never at first launch.
- Channel: make "Needs you" with high importance (`IMPORTANCE_HIGH`) before the first question. The test alert
  and the words "It shows even while the app is open" need a heads-up, and the app cannot raise the importance
  after the channel exists.
- The switch row is one control (`toggleable` row, role Switch). The help text is its description.
- The help text of the switch and the status line of the test show in full, on as many lines as they need (as
  on the iPhone). `LRow` limits its subtitle to one line (`ui/components/Linear.kt:219-227`), so these two rows
  need the full-text form: same `muted` colour and text style, no line limit, no "Show more".
- The test alert goes through the same channel and the same tap path as a real alert. It may show while the app is
  in the foreground; real alerts are not posted while the app is in the foreground.
- A check that runs while the app is in the foreground (the first run normally starts just after turn-on, with
  the person on Settings): post nothing and do not store the items of the other projects as seen. They alert at
  the first check after the app leaves the foreground. Do not port `NotificationManager.swift:91-108` line by
  line: line 108 stores every item as seen, and those items would never alert.
- One alert id for each item (the iPhone key is project + kind + item id), so "seen" can remove exactly that alert.
- One group for all projects, made by the app: set the same group on every alert and post the group summary.
  Remove the group summary when the app removes the last alert (seen, or switch off), or the dot or the number
  stays. Check on the device that a swipe of the last alert leaves no summary behind.
- Badge number: each alert counts as 1 and the group summary is not counted (do not put the count of waiting
  items on each alert: a home screen that adds the numbers up would show 9 for 3 alerts). Prove the number on a
  Samsung phone or emulator in the build task; this page did not test it on a device.
- Before the test says "Arriving": check that notifications are on for the app and that the "Needs you" channel
  is not turned off. If either is off, show the blocked message and post nothing. Use "Couldn't schedule the
  alert: …" only for a thrown exception.
- Run the same check at each turn-on of the switch, after the permission answer (on Android 12 and earlier there
  is no question). The switch turns on only when both are on; if not, it stays off, with the refused
  message. A dismissed question (Back, or a tap outside) gives the same result as "Don't allow".
- Bell icon: `ui/icons/OrchaIcons.kt` has no bell today. Add one plain bell and use it on the switch row and in
  the test button (difference 4).
- While Android asks, keep the switch off and do not show the test row. Store the setting as on only after the
  answer and the check, as the iPhone does (`SettingsScreen.swift:424-428`).
- Test button: no spinner and no off state (difference 20). The result line changes in the same moment as the tap.
  An error result has the warning triangle before the words; a good result has no mark (difference 21).
- Alert icon: give every alert a small one-colour icon made from the app mark (white on transparent;
  `drawable/ic_launcher_monochrome.xml` is the model) and the brand colour `#5E6AD2` (difference 22). Set
  auto-cancel, so that a tapped alert leaves the list, as on the iPhone.
- The refused message: an inline message under the switch, with no timer and the Settings action. Close it when
  the switch turns on.
- A project that did not answer at a check: leave its seen items and its posted alerts as they are. Change the
  seen list only for the projects that answered.
- Switch turned off: stop the background work and remove every posted alert of the app (the group summary too).
  Keep the seen list.
- The tap follows the QA link route: project, then Home, then the item, with Back to Home.
- When a project is removed from the phone, remove its alerts and its seen items. (The rule "change the seen
  list only for the projects that answered" removes nothing for a project that is gone.)
- New words are in section 4 (one new landing word: "Open Home"). Use them as written.

## 8. Accessibility

Measured on the drawn frames with the frame audit script (tap size and contrast of every text node, all 4
columns of all 6 boards): the result is in section 9.

- Tap targets: 48 dp or more for every row, button and message action. System dialog buttons 56 dp.
- Contrast on the surface, computed from `ui/theme/OrchaPalette.kt` for the three skins a person can select
  (Linear, Swiss, Minimalist; light and dark. `SkinMode.Classic` has the label "Linear" and the Linear colours,
  `OrchaPalette.kt:560-563`): text 15.2:1 to 17.4:1. Help and status text use the token of the existing row
  subtitle, `muted` (`LRow`, `ui/components/Linear.kt:223-225`; the iPhone help and status text use `muted`
  too): 4.7:1 to 7.1:1. The pictures draw `muted` (Linear: 5.8:1 light, 5.6:1 dark).
- Error results of the test use the same `muted` colour, with a danger mark before the words (difference 21;
  the iPhone has no mark). Do not colour the
  error text with the danger colour: on a surface it is 3.78:1 in Swiss light, under the 4.5:1 bar (3.78:1 to
  6.2:1 over the three skins). The mark only needs 3:1 and passes in every skin.
- Largest text (font scale 2.0): the switch stays on the title line; help text and status wrap; nothing is cut
  sideways. A screen taller than the phone scrolls; the test board is drawn scrolled to the test row.
- Screen reader: switch row = "Needs-you alerts, switch, off" + the help text. The test status is a live region.
  An alert reads app name, title, text, time. The refused message is read out when it appears.

## 9. Self-check before hand-off

- Frame audit of `android-alerts.html` (6 boards, 160 frames, every text node and tap target): tap targets under
  48 dp: 0. Text under 4.5:1 (3:1 for large text): 0. Text cut sideways: 0. Script errors: 0.
  38 largest-text frames are taller than the phone and scroll; that is expected: 34 app screens (counted by the
  audit) and 4 notification lists (`alert` "three kinds" and `seen` "content", light and dark; the audit does not
  count the system lists). In the `alert` board the largest-text list of three alerts is drawn scrolled to the
  request alert.
- Pictures: `renders/*.png` are 256-colour exports. Each one was compared pixel by pixel with its full-colour
  render: the largest difference is 10 of 255 in one colour channel (`seen`; the other five are 5 to 7), so
  small accent colours, such as the red dot of the "Blocked" tag, keep their colour.
- Contrast numbers of section 8: computed from the six palettes of the three skins in `OrchaPalette.kt`
  (surface against text, `text2`, `muted`, danger).
- Words: the 16 iPhone phrases and the existing Android phrases this page quotes (settings rows and landing
  words) were each found in the source (`ios/Orcha`, `android/app/src/main`) by an exact search. "Open Home" is the
  one new landing word.
  The Home banner of a paused project and "Task not found" / "Request not found" (difference 17) were searched
  the same way.
- Differences: after the first QA check found three drawn differences that section 6 did not list, every state
  of the six boards was read again against `SettingsScreen.swift:376-431`, `NotificationManager.swift` and
  `AppModel.swift:273-288`. One difference was removed (the switch now stays off while Android asks, as on
  the iPhone) and four were added to section 6 (20 to 23); rows 2 and 4 say more. Section 6 lists 23.
- Not measured: the real system screens (notification, permission question, home screen badge) on a device. They
  are drawn from the Android patterns; the build task checks them on a Pixel and a Samsung phone or emulator.
