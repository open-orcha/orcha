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
| [`open`](renders/open.png) | 2 | The tap: the exact task or request opens | `AppModel.swift:281` | the existing task and request screens; the QA link route in `MainActivity.kt` is the model |
| [`badge`](renders/badge.png) | 5 | The app icon badge: Pixel dot, Samsung number | `NotificationManager.swift:109` | drawn by the home screen |
| [`seen`](renders/seen.png) | 6 | Alerts seen in the app leave the list and do not come again | `NotificationManager.swift:114`, `AppModel.swift:643` | new |

## 2. Flows

```
Settings ─ Notifications
 ├─ Needs-you alerts (switch, off after install)
 │    turn on ─► Android asks "Allow Embodent to send you notifications?"
 │                 ├─ Allow ───────► switch on ─► Send test alert + status line show
 │                 └─ Don't allow ─► switch back to off + message with a Settings action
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
   (battery saver and Doze make it later). The help text says "expect minutes to an hour, not instant".
5. **App open.** Real alerts do not show while the app is open. The test alert does.
6. **Tap.** The project of the alert opens (the app switches project when another one is open), Home is selected,
   the task or request is pushed. Back goes to Home. If the project is no longer on this phone, the app opens
   where it was and nothing else happens.
7. **Seen.** Each time the open project loads, all its waiting items count as seen: their alerts leave the list.
   Alerts of other projects stay.
8. **Again.** An item that was resolved and later waits again (a new plan, a reopened request) alerts again.
9. **Switch.** Off after install. The setting is kept on the phone. Off stops the checks and the alerts, and
   removes the app's alerts from the notification list, so the icon badge goes too (difference 15).
10. **Blocked.** Android drops an alert without an error when notifications are off for the app or for the
    "Needs you" channel. The app checks both before each test alert, and shows the blocked message if either is
    off (difference 16).

## 4. Words

The words are the iPhone words. Only the system name changes ("iOS" reads "Android").

| Where | Android words | iPhone words (if not the same) |
|---|---|---|
| Section title | Notifications | |
| Switch | Needs-you alerts | |
| Switch help | Background checks post an alert when a plan, verification, or request starts waiting on you — tapping opens that exact screen. Android times the checks: expect minutes to an hour, not instant. | …iOS times the checks… |
| Permission refused | Notifications are blocked for Embodent — enable them in Android Settings, then flip this back on. | …in iOS Settings… |
| Message action (Android only) | Settings. The message stays until the person swipes it away, taps Settings or leaves the screen | none |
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
reuses them as written.

| Where | Words | Status |
|---|---|---|
| While it opens | Opening | Existing, both apps |
| Item removed | **This item is no longer available** / It was removed from this project. | Existing, both apps |
| Item removed, button | Open Home | **New.** The Quality landing says "Open Quality"; an alert leads to Home |
| Sign-in ended | **Sign in again to open this** / Your sign-in for `<project>` ended. / Sign in | Existing, both apps |
| Laptop not reachable | **Can't reach this Embodent** / `<item>` opens when your laptop is back. / Try again | Existing, both apps |
| Home, laptop not reachable | Can't reach this Embodent. Showing what was last loaded. / Try again | Existing, both apps |
| Paused project | This project is paused or stopped on the server — controls are read-only until it resumes. | Existing, Android |
| Item already decided | No new words: the existing task or request screen, with its new status and no action button | Existing |

The system words are Android's own and are not ours to change: "Allow Embodent to send you notifications?",
"Allow", "Don't allow", "Sensitive content hidden", "Manage", "Clear all".

## 5. States on every board

| Board | Loading | Empty | Error | Offline | Read-only |
|---|---|---|---|---|---|
| `settings` | Permission question open; the switch waits, dimmed | No project open: no Notification settings row | Refused: switch back to off + message | No change: the switch is an on-phone setting | No change (paused project) |
| `test` | Spinner in the button | Nothing waits: plain test alert | Blocked: app notifications or the channel are off in Android settings. Failed: a real exception | Works; uses the last loaded waiting item | Works |
| `alert` | None to see: the check runs in the background | Nothing waits: no alert | A project that does not answer is skipped, no new alert; it keeps its seen items and its alerts (the earlier alert stays, drawn) | Same as error | Alerts still come |
| `open` | "Opening openorcha" + skeleton | Item removed; item already decided | Sign-in ended | "Can't reach this Embodent" + Try again | Item opens, the action is off with the reason |
| `badge` | None: the badge changes when a check ends | No dot, no number (also after the switch is turned off) | Stays as it was | Stays as it was | Stays as it was |
| `seen` | Alerts stay until the load ends | All seen: empty list, no badge | Load failed: alerts stay | Alerts stay | Items shown count as seen |

## 6. Differences between Android and iPhone

| # | Topic | iPhone | Android (this design) | Why |
|---|---|---|---|---|
| 1 | Permission question | iOS asks at the first turn-on | Android 13 and later asks at the first turn-on. After two refusals Android does not ask again. Android 12 and earlier has no question | Android rule |
| 2 | Refused message | Error banner, no button | Snackbar with a **Settings** action that opens the app's notification page. It stays until the person swipes it away, taps Settings or leaves the screen | The person cannot be asked again, so the message must lead to the fix |
| 3 | Channel | None | One channel, "Needs you". The person can change its sound, or turn it off, in Android settings | Android needs a channel for every notification |
| 4 | Test status place | Beside the button | Under the button | The Android Settings row puts support text under the title |
| 5 | Test alert while the app is open | Banner | Heads-up notification | Same thing, Android name |
| 6 | Several alerts | iOS stacks them by app | The app puts them in one group; the group opens to single alerts | Android pattern for several alerts of one app |
| 7 | Lock screen | Follows "Show Previews" | Follows "Sensitive notifications"; hidden text reads "Sensitive content hidden" | System settings, not ours |
| 8 | Icon badge | A number set by the app: all waiting items of all projects, updated at each background check | Drawn by the home screen from the alerts in the list. Pixel: a dot. Samsung: a number, the count of the app's alerts in the list (each alert counts as 1, the group summary is not counted) | Android has no app-set badge |
| 9 | Badge after "seen" | Stays until the next background check | Goes with the alerts, at once | Follows from 8 |
| 10 | Alert swiped away | Badge stays | Badge goes when the last alert is swiped away. The item does not alert again | Follows from 8 |
| 11 | Check timing | iOS background refresh | Android background work, at the earliest every 15 minutes; later with battery saver | Each system times its own checks. Same promise to the person |
| 12 | Existing settings rows | "Notification preferences" | "Notification settings" and "System notification settings" stay as they are today, under the new rows | Not part of rows 1 to 6 |
| 13 | On-device text | The widget headline can use on-device intelligence | Not on Android | Kedar: "iOS on device intelligence is not required" |
| 14 | A project that does not answer at a check | Its items leave the seen list and the badge count (`NotificationManager.swift:108-109` keeps only the items of the projects that answered). When the laptop is back, items that already alerted alert again | It keeps its seen items and its alerts. Nothing alerts a second time; the badge does not drop | The repeat on the iPhone is a fault, not a wanted behaviour. The lead tracks the matching iPhone fix |
| 15 | Switch turned off | The setting is saved (`AppModel.swift:273`); alerts already delivered stay in the list | The checks stop and the app's alerts leave the list, so the badge goes too | On Android the badge follows the alerts in the list (row 8). "Off" must not leave a badge behind |
| 16 | Notifications blocked after turn-on | iOS reports the blocked state to the app | Android drops the alert without an error. The app checks the app permission and the "Needs you" channel itself, before it says "Arriving", and shows the same blocked message for both | Android rule. Without the check the test would say "Arriving" and nothing would come |

## 7. Notes for Andrew (Android build, task `74784909`)

- Permission: `POST_NOTIFICATIONS`, asked only from the switch. Never at first launch.
- The switch row is one control (`toggleable` row, role Switch). The help text is its description.
- The test alert goes through the same channel and the same tap path as a real alert. It may show while the app is
  in the foreground; real alerts are not posted while the app is in the foreground.
- One alert id for each item (the iPhone key is project + kind + item id), so "seen" can remove exactly that alert.
- Badge number: each alert counts as 1 and the group summary is not counted (do not put the count of waiting
  items on each alert: a home screen that adds the numbers up would show 9 for 3 alerts). Prove the number on a
  Samsung phone or emulator in the build task; this page did not test it on a device.
- Before the test says "Arriving": check that notifications are on for the app and that the "Needs you" channel
  is not turned off. If either is off, show the blocked message and post nothing. Use "Couldn't schedule the
  alert: …" only for a thrown exception.
- A project that did not answer at a check: leave its seen items and its posted alerts as they are. Change the
  seen list only for the projects that answered.
- Switch turned off: stop the background work and remove every posted alert of the app.
- The tap follows the QA link route: project, then Home, then the item, with Back to Home.
- When a project is removed from the phone, remove its alerts.
- New words are in section 4 (one new landing word: "Open Home"). Use them as written.

## 8. Accessibility

Measured on the drawn frames with the frame audit script (tap size and contrast of every text node, all 4
columns of all 6 boards): the result is in section 9.

- Tap targets: 48 dp or more for every row, button and message action. System dialog buttons 56 dp.
- Contrast, measured for every shipped skin (Classic, Swiss, Minimal, Linear; light and dark) from
  `ui/theme/OrchaPalette.kt`: text on surface 15.2:1 to 18.0:1; help and status text (secondary text on surface)
  7.8:1 to 11.5:1.
- Error results of the test use the same secondary text colour, with a danger mark before the words. Do not colour
  the error text with the danger colour: on a surface it is 4.15:1 in Classic light and 3.78:1 in Swiss light,
  under the 4.5:1 bar. The mark only needs 3:1 and passes in every skin.
- Largest text (font scale 2.0): the switch stays on the title line; help text and status wrap; nothing is cut
  sideways. A screen taller than the phone scrolls; the test board is drawn scrolled to the test row.
- Screen reader: switch row = "Needs-you alerts, switch, off" + the help text. The test status is a live region.
  An alert reads app name, title, text, time.

## 9. Self-check before hand-off

- Frame audit of `android-alerts.html` (6 boards, 160 frames, every text node and tap target): tap targets under
  48 dp: 0. Text under 4.5:1 (3:1 for large text): 0. Text cut sideways: 0. Script errors: 0.
  36 largest-text frames are taller than the phone and scroll; that is expected. In the `alert` board the
  largest-text list of three alerts is drawn scrolled to the request alert.
- Words: the 16 iPhone phrases and the existing Android phrases this page quotes (settings rows and landing
  words) were each found in the source (`ios/Orcha`, `android/app/src/main`) by an exact search. "Open Home" is the
  one new landing word.
- Not measured: the real system screens (notification, permission question, home screen badge) on a device. They
  are drawn from the Android patterns; the build task checks them on a Pixel and a Samsung phone or emulator.
