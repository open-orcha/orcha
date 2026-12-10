# Quality in the mobile apps (iOS + Android) — UX designs, mobile v1

Status: designs for Kedar's approval. Development tasks start only after Kedar approves these designs.
Scope: the "mobile v1" rows and stories S1–S10 of the approved PRD ([`PRD.md`](PRD.md)).
Pictures: [`quality.html`](quality.html) (open in a browser; add `?board=<id>` to see one board) and one image per
screen in [`renders/`](renders/). Each image is one board: rows are the states, columns are **iOS light, iOS dark,
Android light, Android dark**. The last row of every board is the content state at the largest text size.

Design language: the apps' default **Linear** skin (light, dark and Auto), Inter type, the existing components. No new
colours. Words come from the web Quality page so the phone and the web say the same thing.

## 1. Where Quality lives

No new tab (both tab bars are full). Quality is one pushed screen with three ways in.

```
Home tab
 ├─ Quality card ───────────────► Quality screen   [ Runs | Findings | Drafts | Requests ]  (pill row)
 │    a count row ──────────────►   same screen, that section selected and filtered
 └─ Needs you: QA rows ─────────►   the item itself (QA request, draft, run)

Quality screen
 ├─ Runs ─────► Run detail (explore / check) ─► Finding detail ─► Screenshot viewer (full screen)
 │                    └─ "waiting for an answer" ─► Requests tab: that Orcha request (existing screen)
 ├─ Findings ─► Finding detail ─► Screenshot viewer
 ├─ Drafts ───► Draft review (one at a time; Validate opens the next draft)
 └─ Requests ─► QA request detail ─► its runs ─► Run detail

Task page (Tasks tab on iOS, task screens on Android)
 └─ Quality section (after Deliverables) ─► QA request detail or Run detail

Alert / /qa link / orcha://qa/<cid>?… ─► the item (Back: Quality, then Home)
```

- **iOS:** card in `HomeTabView` after the Workspace brief, directly above Needs you. Quality and its detail
  screens push on the Home tab's `NavigationStack` (`model.homePath`); the tab bar stays.
- **Android:** card in the Home header block under the Plan usage slot, above Needs you. Quality screens are new
  `AppRoute` entries; system Back pops Finding → Run → Quality → Home.
- The section switch is the apps' `LSegmented` pill row (there is no Material `SegmentedButton` in the Android app).
  Order: Runs, Findings, Drafts, Requests. All four pills fit on the screen at the default text size; at larger
  text the row scrolls and the selected pill always scrolls into view (deep links, large text).
- A Home count opens its section with the filter set: Runs going → Runs, Status Running; Drafts to review →
  Drafts; Open findings → Findings, Status Open; Waiting on you → the item when there is one, or the section of the
  oldest waiting item (see section 7).

## 2. Screen list

| Board (image) | Screen | PRD story | API route behind it |
|---|---|---|---|
| [`home`](renders/home.png) | Home: Quality card + QA rows in Needs you | S1, S10 AC1 | `GET C/qa/setup/readiness`, `GET C/qa/overview`, `GET C/qa/sessions?status=running&limit=10`; **G1** `GET C/qa/needs-you` (new) |
| [`runs`](renders/runs.png) | Quality: Runs | S2, S1 AC2 | `GET C/qa/sessions` (`kind`, `status`, `platform`, `limit`; **G3** paging), `GET C/qa/targets`, `GET C/qa/session-digests` |
| [`findings`](renders/findings.png) | Quality: Findings | S1 AC2, S4 (way in), S5 (way in) | `GET C/qa/triage` (Untriaged: the newest 100; Needs a person and Decided share the next newest 100); **G4** paged findings list (optional) |
| [`drafts`](renders/drafts.png) | Quality: Drafts | S1 AC2, S7 AC1, AC4 | `GET C/qa/scenarios?status=draft&platform=` (**G3** limit + cursor) |
| [`requests`](renders/requests.png) | Quality: Requests | S1 AC2, S8 AC1 | `GET C/qa/requests?status=&limit=` (**G3** paging) |
| [`run`](renders/run.png) | Run detail: exploration | S3 AC1, AC3, AC4 | `GET /api/qa/sessions/{sid}`, `GET C/requests?status=open` |
| [`check`](renders/check.png) | Run detail: check run | S3 AC2 | `GET /api/qa/sessions/{sid}/run` |
| [`run-actions`](renders/run-actions.png) | Stop, Continue, Run again | S6 | `PATCH /api/qa/sessions/{sid}` `{status:"cancelled"}`, `POST …/continue` `{minutes}`, `POST …/again` |
| [`finding`](renders/finding.png) | Finding detail | S4 AC1, AC3, AC4 | `GET /api/qa/sessions/{sid}` (+ `/run` for steps), `GET /api/qa/frames/{fid}`; **G4** `GET /api/qa/findings/{fid}` from links; **G5** thumbnails |
| [`viewer`](renders/viewer.png) | Full-screen screenshot viewer | S4 AC2 | `GET /api/qa/frames/{fid}` |
| [`finding-actions`](renders/finding-actions.png) | File as task, Dismiss, Reopen, Mark as not a bug | S5 | `PATCH /api/qa/findings/{fid}` `{action, title, assignee_agent_id}`, `POST /api/qa/findings/{fid}/not-a-bug` `{reason}` |
| [`draft`](renders/draft.png) | Draft review: Validate / Retire | S7 | `GET /api/qa/scenarios/{scid}`, `POST C/qa/scenarios/status` `{ids, status, reason}` |
| [`request`](renders/request.png) | QA request detail: Approve time limit, Cancel | S8 AC2–AC4 | `GET /api/qa/requests/{rid}`, `PUT /api/qa/requests/{rid}/time-limit` `{minutes}`, `POST /api/qa/requests/{rid}/cancel` |
| [`task-qa`](renders/task-qa.png) | QA section on the task page | S9 | `GET /api/tasks/{tid}/qa` |
| [`alerts`](renders/alerts.png) | Alerts, grouped alert, link landings, alert settings | S10 | **G2** notification + link kinds; today `GET /api/agents/{aid}/notifications` (`qa_result`) |

`C` = `/api/containers/{cid}`. G1–G5 and W1 are the PRD's backend and web gaps (PRD section 6.2); a screen that
needs one works without it as noted in section 5.

## 3. Flows, one per story

**S1 — Quality at a glance.** Open Home → the Quality card shows Waiting on you, Runs going, Drafts to review and
Open findings, with "Updated just now". Tap the card header → Quality. Tap a count row → its section, filtered.
If readiness says not available → the card reads "Set up Quality on the web" with no counts and no button. QA items
waiting on the person also appear in Needs you with a violet **QA** tag (Approve time limit, Review N draft
scenarios, Run stopped at its time limit, new Blocker / Major finding).

**S2 — Runs list.** Quality → Runs (default section). Rows newest first: name, kind, platform, status word + glyph,
result line, finding count, start time. Chips: Platform, Status, Kind; the choice survives leaving and coming
back. The last row loads the next page. A Running row refreshes itself every 8 s while on screen.

**S3 — Run detail.** Tap a run → header (kind, platform, status), "waiting for an answer" banner when the run's
agent has an open Orcha request to a person → "Open the request" opens it in the Requests tab. Facts (result, goal, time
used, device), then findings grouped by severity. A check run adds the pass / fail / blocked tally and every
scenario with a verdict word per criterion, failed first. Back returns to the list at the same scroll position.

**S4 — Finding with screenshots.** Tap a finding → severity, status, platform, title, thumbnails, Expected /
Actual, steps. Tap a thumbnail → full-screen viewer at that picture: pinch or double-tap to zoom, swipe for the
next one, Share, Close. A picture that fails is a "Couldn't load picture · Try again" tile; the rest shows.

**S5 — Decide on a finding.** On a finding: **File as task** → sheet with Title (prefilled) and Assignee
(optional) → Create task → the finding shows Filed as task and a link to the new task, toast "Task created from the
finding.". **Dismiss** → one tap, toast "Finding dismissed.", the button becomes **Reopen** (one tap back).
**More → Mark as not a bug** → sheet with a required reason; the button stays off until the trimmed reason has
text → toast "Marked as not a bug. QA won't report it again." Counts on the run and Home update after each action.

**S6 — Stop, Continue, Run again.** Running run → **Stop run** → "Stop this run?" / "What it has found so far is
kept." → Stop run → the run shows Stopped. Run stopped at its time limit → **Continue** → sheet with the web's time
choices (20, 30, 45 min, 1, 2, 4, 8 h, No limit; default 20) → Continue → the new run opens. **Run again** → no
options → the new run opens. The server's hint ("Run again starts a new task for the same work.") sits under the
buttons.

**S7 — Review draft scenarios.** Quality → Drafts → tap a draft → name, platform, source, description, acceptance
criteria with the web's evidence words "verified on screen" / "unconfirmed" / "code only", evidence pictures. A scenario has
no steps list (see section 8). **Validate** → toast "Validated" and the next draft opens. **Retire** → sheet "Retire this scenario?" with a required
reason → Retire → the next draft opens. Each decision lowers "Drafts to review" on Home by one. After the last one: "All drafts reviewed". Validated, paused and retired scenarios open read-only
from the Status chip (drawn on the `draft` board: same content, its status, no buttons; a retired one shows its reason).

**S8 — QA requests.** Quality → Requests → chips All / Open / Passed / Failed → tap a request → status, kind,
platform, round, Result ("Nothing back yet. QA is still on it." until there is one), What was asked, Rounds, Runs.
When it is Waiting for a time limit and the viewer is a person: card "Approve this run" with the asked limit
preselected → **Approve time limit** → the run starts. **Cancel request** → "Cancel this request?" / "QA stops
working on it. The task it came from stays as it is." → Cancel request / Keep it → shows Cancelled.

**S9 — QA on a task page.** Open a task that has QA → section **Quality** after Deliverables: latest request row
(kind · platform · round, status, finding and pass / fail tally) and, if any, "N drafted scenarios · To review".
Tap → QA request detail or the run. A task without QA has no section.

**S10 — Alerts and links.** While the app is open, QA items waiting on the person show in Needs you and add to
the Home tab badge (the Needs you count; drawn on the `home` board). An alert ("Quality: time limit waiting — Check scenarios on iOS asks for 60
minutes.") or a `/qa?…` link opens the item; Back goes to Quality, then Home. Three or more alerts group as
"3 Quality items need you". If the item is unknown or was removed: "This item is no longer available" + Open
Quality. An item that someone already decided opens as itself, with its new status and no buttons. If the laptop can't be reached or sign-in ended, the landing says so and offers Try again / Sign in.
Android 13+ asks for alert permission when the person first opens Quality (never at first launch); both apps show
an "Alerts are off for this app" row with a link to the phone's settings. Alert settings say "Alerts can be late,
often 15 minutes or more." (PRD K4).

Alert words, one per kind in PRD 7.1 (each once per item):

| Kind | Title | Text |
|---|---|---|
| QA request finished | "Quality: passed" / "Quality: failed" / "Quality: blocked" | "Check scenarios on iOS: 2 findings." |
| Drafts ready to review | "Quality: drafts to review" | "6 draft scenarios for iOS are ready." |
| Time limit waiting | "Quality: time limit waiting" | "Check scenarios on iOS asks for 60 minutes." |
| Run stopped, can continue | "Quality: run stopped at its time limit" | "Comments on tasks can continue with more time." |
| New blocker or major finding | "Quality: new blocker finding" / "Quality: new major finding" | The finding title |

Where each link shape lands (PRD 7.2):

| Link | Lands on |
|---|---|
| `/qa` (with `&platform=`) | Quality, Runs section, Platform chip set |
| `/qa?view=sessions&session=<sid>` | Run detail |
| `…&part=<tab>` | Run detail, scrolled to that part; an unknown part opens the top |
| `…&sub=run` | Check run detail at its scenario list |
| `…&sub=run&finding=<n>` | That finding, opened from the check run (needs no G4) |
| `/qa?view=scenarios&scenario=<scid>` | Draft review; a decided scenario opens read-only |
| `/qa?view=requests&request=<rid>` | QA request detail |

## 4. States on every screen (PRD rules R1–R5)

| State | Design |
|---|---|
| Loading | Skeleton rows/cards in the screen's own layout. Home draws the card only after its first answer (no jump). |
| Empty | One title + one line of help (web words), no button unless there is a next step. A filter with no match says "Nothing here". |
| Error | "Couldn't load …" + Retry / Try again. On Home and the task page the error stays inside the card; the rest of the screen works. |
| Offline (laptop can't be reached) | Warn banner "Can't reach this Embodent. Showing the last loaded …" + Try again; "Updated 12 min ago · may be out of date"; every action is off with "Reconnect to make changes." Rows keep full contrast — **no dimming**, because dimmed text would fail the 4.5:1 check. |
| Action sending | The tapped button shows a spinner and its verb ("Creating", "Approving", "Starting"); other actions are off. |
| Action failed (R3) | Danger banner with the server's message and "Nothing changed."; the old state stays. A 403 "only a person can" uses the same banner (R2). |
| Not for this viewer / older laptop (R2, R5) | Person-only buttons are not drawn for an agent viewer; an action whose route answers 404 is not drawn. If Quality itself is missing (404), Home hides the card and links land on "Update Orcha on your laptop" (runs board). |

Quality data loads only while a Quality screen, the Home card or the task page's Quality section is on screen
(R4). It does not join the apps' 30-second main poll.

## 5. Accessibility

The bars are the ones the Quality measurements check (`orcha-cli/orcha_cli/qa/audit/checks.py`, `color.py`,
`orcha_cli/qa/conditions.py`): tap targets **44 × 44 pt on iOS, 48 × 48 dp on Android**; contrast **4.5:1** for
text, **3:1** for text of 18 pt or more and for icons and glyphs; layout must hold at the **largest text size**
(iOS accessibility extra extra large, Android font scale 2.0), with no control off screen and no overlapping controls.

### 5.1 Per screen

| Board | Tap targets | Contrast (lowest pair on the screen) | Largest text |
|---|---|---|---|
| home | Card header row and each count row are buttons, 44 / 48 tall; Needs you rows ≥ 52 / 56; tab bar items 56 × 44 / 56 × 48 | Home tab badge 5.48 / 6.57 (lowest); tag 7.32 / 8.39; colour dot ≥ 4.99 / 5.76 (3:1 bar) | Count label wraps above its number; header wraps so the Connected tag stays on screen; card grows; Home scrolls |
| runs | Pills and filter chips 44 / 48, rows ≥ 52 / 56 | tag 7.32 / 8.39; muted meta 5.76 / 5.57 | Pill row and chips scroll sideways, selected pill kept in view; status tag moves under the title, titles break only between words |
| findings | Chips 44 / 48, rows ≥ 52 / 56 | tag 7.32 / 8.39 | Severity tag sits in the meta line under the title |
| drafts | Chips 44 / 48, rows ≥ 52 / 56 | tag 7.32 / 8.39 | Tags under the title, one line each; a long tag ends in "…" |
| requests | Chips 44 / 48 tall and never narrower than 44 / 48 (the short "All" chip), rows ≥ 52 / 56 | tag 7.32 / 8.39 | Chips scroll; status tag moves under the title |
| run | Open the request and Stop run 44 / 48 | tag 7.32 / 8.39; warn banner text 14.63 / 12.30 | Tags wrap; facts put label above value; scrolled-down row shows findings grouped by severity |
| check | Scenario rows ≥ 52 / 56 | tag 7.32 / 8.39; verdict words ≥ 5.35 | Verdict word drops under each criterion |
| run-actions | Buttons, time options and the iOS sheet's Cancel 44 / 48 | tag 7.32 / 8.39; iOS action sheet red at 20 pt 3.55 light (3:1 bar) / 5.31 dark | Option grid 2 columns; sheet opens full height, scrolls, buttons stack and stay pinned at the bottom (drawn: Continue sheet, Stop confirm) |
| finding | Thumbnails 88 × 168 pt (a failed picture: the whole tile is the Try again button), action bar 44 / 48 | tag 7.32 / 8.39; Expected/Actual labels 7.84 / 9.02 | Thumbnails stay one scrolling row; bar keeps all three buttons: File as task on its own line, Dismiss and More under it, so Dismiss stays one tap (S5 AC2) |
| viewer | Close, Share 48 × 48 on black | caption 16.86, icons white 21.0 | Only caption and counter grow; picture size fixed |
| finding-actions | Fields 44 pt / 56 dp, buttons and the iOS sheet's Cancel 44 / 48 | tag 7.32 / 8.39; off button 5.38 / 5.18 | Sheet opens full height and scrolls; buttons stack and stay pinned |
| draft | Validate / Retire and the iOS sheet's Cancel 44 / 48 | tag 7.32 / 8.39 | Criteria wrap; evidence tag under each criterion; Retire sheet full height (drawn) |
| request | Time options and buttons 44 / 48; the "Came from" row is one button, 44 / 48 tall | tag 7.32 / 8.39 | Options 2 columns; key-value rows stack |
| task-qa | Row ≥ 52 / 56 | tag 7.32 / 8.39 | Status tag moves under the title |
| alerts | Landing buttons 44 / 48 | tag 7.32 / 8.39; notification text is system UI | Text wraps; buttons stack |

Screen readers: each list row is one element that reads title, kind, platform, status and count; status and
severity are always a word next to a glyph or tag, never colour alone; section headers are headings; the viewer's
swipe has "Next picture" / "Previous picture" actions; sheets move focus to their title and return it on close.
Reduce Motion turns off the zoom and sheet animations.

### 5.2 Colour pairs used (Linear tokens; WCAG ratio, from a script)

| Pair | Light | Dark |
|---|---|---|
| Text on surface / background | 16.87 / 15.35 | 15.74 / 16.68 |
| Secondary text on surface / background | 7.84 / 7.13 | 9.02 / 9.55 |
| Muted on surface / surface 2 (chips, off buttons) | 5.76 / 5.38 | 5.57 / 5.18 |
| Accent link on surface / background | 5.76 / 5.24 | 6.59 / 6.99 |
| Selected pill (accent ink on accent) | 5.76 | 6.99 |
| White on primary fill (#5E6AD2) | 4.70 | 4.70 |
| Danger text on surface 2 (Stop run, Retire, Cancel request) | 5.12 | 5.76 |
| Text on warn / danger banner tint | 14.63 / 14.55 | 12.30 / 12.98 |
| Toast / snackbar | 14.66 | 14.66 |
| Tag text (reused `LTag` / `StatusPill`: secondary text on surface 2, border) | 7.32 | 8.39 |
| Tag colour dot on surface 2 (3:1 bar): ok, info, warn, danger, violet | 4.99, 5.25, 5.48, 5.12, 5.04 | 6.74, 6.62, 7.64, 5.76, 6.19 |
| Glyphs on surface (3:1 bar): ok, warn, info | 5.35, 5.87, 5.63 | 7.25, 8.21, 7.12 |
| iOS action sheet red, 20 pt (3:1 bar) | 3.55 | 5.31 |
| Home tab badge number (danger token; white ink in light, dark ink in dark) | 5.48 | 6.57 |

Tags are the apps' own `LTag` / `StatusPill` (no colour tint behind the words). Banner tints: 10% of the colour over surface in light, 14% in dark. One rule from this check: the
"faint" token on the light background is 4.51:1, too close to the bar, so the stale line uses the muted token.

## 6. Implementation notes for Ethan (iOS) and Andrew (Android)

### 6.1 Reused components

| Need | iOS (Ethan) | Android (Andrew) |
|---|---|---|
| Home card | Copy `PlanUsageCard` pattern: one `Button` around `LCard`, header + chevron, `SkeletonBlock`, freshness line, one VoiceOver element per row | Copy `PlanUsageCard.kt` pattern: `LCard`, whole-card tap, own error + stale line, one TalkBack sentence; rows, not `StatTile`s |
| Needs you QA rows | `NeedsYouRow` / `NeedsYouRequestRow` with a "QA" kind tag (violet) | `NeedsYouTaskRow`-style `LRow` + trailing tag; new kind "QA" in `NeedsYou` (`OrchaSelectors.kt`) |
| Section switch | `LSegmented` (scrolling pill row, counts in labels) | `LSegmented` (`Linear.kt`) |
| Filters | `LChip` row + `Menu` | `LChip` row + `DropdownMenu` |
| Rows, sections, buttons | `LRow`, `LSection`, `LCard`, `LButton`, `LTag`, `LBadgeCount` | `LinearListRow`, `LoadMoreRow`, `LCard`, `LButton`, `LTag` |
| Status | `StatusPill` + new `StatusDomain` case for QA, `LStatusGlyph` | `LStatusGlyph` + `LTag`, `lStatusStyle` words (passed, failed, running, stopped, waiting, cancelled, blocked, draft) |
| Sheets with a reason | `PlanApprovalSheet` / `VerifySheet` parts (`ApprovalHeader`, `FeedbackField`, `ApprovalActionBar` → make internal); trim the reason | `ModalBottomSheet(skipPartiallyExpanded)` + `OrchaField`; `TextSheet` (`RequestTextSheet.kt`) for one-field sheets |
| Confirms | `.confirmationDialog(titleVisibility: .visible)` like "Stop this run?" in `TaskScreens.swift` | M3 `AlertDialog` like "Stop this run?" in `RunDetailScreen.kt` (Danger + Ghost `LButton`) |
| Loading / empty / error | `SkeletonBlock`, `StateLayout`, `LEmptyState` (+ "Try again"), `Banner(.danger)` | `Skeleton`, `StateLayout`, `LEmptyState`, `Banner` Danger + Retry |
| Offline | `UnreachableState`, `ConnChip`, freshness line | Workflows stale pattern (`WorkflowsTab.kt`): warn `Banner` + Retry, writes off — **without** dimming rows |
| Picture loading | `AttachmentViewer` shell + `CommentAttachmentImages.downsample` | `AttachmentViewer` + `RawImagePreview` (2048 px) |

### 6.2 New components (build once, both apps the same behaviour)

1. **Quality screen shell**: pushed screen with `LSegmented` + per-section filter state that survives leaving.
   Scroll the selected pill into view (iOS `ScrollViewReader`; Android `LazyRow` state) — new on both.
2. **QA status mapping**: session (Running, Finished, Failed, Stopped, Stopped responding), finding (Open, Filed as task,
   Dismissed), scenario (Draft, Approved, Paused, Retired; plus the web's **Quarantined** marker, a flag on a
   scenario rather than a status: a warn tag "Quarantined" next to the status), request (Waiting, Running, Passed, Failed, Blocked,
   Cancelled), verdict (Pass, Fail, Blocked, Inconclusive), severity tag (Blocker danger, Major warn, Minor info,
   Trivial muted). All drawn with the reused `LTag` / `StatusPill` (colour dot + word), no new tag style.
3. **Full-screen screenshot viewer**: iOS `fullScreenCover`, Android full-screen `Dialog`; pinch and double-tap
   zoom, swipe between pictures (pan while zoomed), counter "2 of 3", caption, Share, Close, retry, 404 text.
   Images through the signed-in client only (LAN or remote address), decoded off the main thread, cached by frame id.
4. **Thumbnail strip** with per-tile loading and retry tile.
5. **Time-limit option grid** (8 options, 4 columns, 2 at large text) for Continue and Approve time limit.
6. **Stale banner + writes-off rule** shared by all Quality screens.
7. **QA section on the task page** (own section after Deliverables).
8. **Link routing** for `/qa?view=…` shapes (PRD 7.2) and `orcha://qa/<cid>?…`; Android also needs the alert
   base (PRD L3: permission ask, channels, tap routing).
9. **Home tab badge colours**: the count badge on the Home tab uses the danger token with white ink in light and
   dark ink in dark (iOS: tab bar badge colours on `UITabBarAppearance`, today the system red `.badge`; Android:
   `NavCountBadge`). System red with white is 3.55:1, under the 4.5:1 bar the Quality contrast check uses.

### 6.3 Behaviour rules

- Person-only actions (Continue, Run again, Mark as not a bug, Validate / Retire, Approve time limit) are shown only
  to a person; the server answers 403 to anyone else. Stop, File, Dismiss, Reopen and Cancel request are also shown
  only to a person, as the web screen does. For these the server does not refuse an agent (Cancel: a person or the
  agent that asked), so the apps must hold this rule themselves.
- Every action re-reads the item after success (R3) and refreshes the counts on Home.
- Poll Quality only while on screen; Runs polls every 8 s only while a visible row is Running.
- Hide, never disable, an action whose route answers 404 on this laptop (R5).

## 7. Changes from the PRD wording

| PRD said | Design uses | Why |
|---|---|---|
| Approve / Reject a draft | **Validate / Retire** (status word "Approved") | The web's words; the phone must say the same thing. |
| Android "segmented buttons" | `LSegmented` pill row | The app has no Material `SegmentedButton`; one control on both apps (Andrew). |
| Stale rows dimmed (Android precedent) | Full contrast + banner + age line | Dimmed text fails the 4.5:1 contrast check. |
| Findings list source | `GET C/qa/triage` groups now; G4 later | The only project-wide findings list on main today. |
| "Tapping a count opens that list pre-filtered" (S1 AC2), for Waiting on you | Opens the one waiting item, or the section of the oldest one | Waiting items are of four kinds (time limits, drafts, stopped runs, findings). No one Quality list holds them all; Needs you on Home is that list. |
| A stopped run "shows as cancelled" (S6 AC1) | Status word **Stopped** | The web shows the cancelled status with the word "Stopped". |

### 7.1 Words new on the phone (the web has no such screen or line)

| Phone words | Where | Why new |
|---|---|---|
| "Retire this scenario?" | Retire sheet title | The web asks for the reason inline on the card; a phone sheet needs a title. Button stays "Retire". |
| "Continue this run" | Continue sheet title | Same: the web picks the time inline. Button stays "Continue". |
| "No findings yet" / "When a QA run finds a problem, it shows here with its screenshots." | Findings section, empty | The web Triage view has only per-group lines. The run's own empty line uses the web's "None yet. They appear here as the agent reports them." |
| "20 min", "30 min", "45 min", "1 h", "2 h", "4 h", "8 h" | Time options (Continue, Approve time limit) | The web lists "20 minutes" to "480 minutes" in a drop-down; a 4-column phone grid needs short labels. Same values, same default (20), same "No limit". |
| "No drafts to review" / "All drafts reviewed" | Drafts section empty; after the last decision | The web reviews drafts in a list, so it never runs out mid-review. |

## 8. v1 items not fully designed, with the reason

Every v1 row and story S1–S10 has a screen. These parts are drawn only in part:

| Item | What is missing | Reason |
|---|---|---|
| S10 OS alert delivery (PRD L2, L3) | Background refresh timing and Android channel setup screens | Not visible design; the PRD makes the Android alert base its own task (K6). The alert text, grouping, landings, permission ask and the "alerts are off" row are drawn. |
| S1 AC4 / S10 rows "Waiting on you" | Live data | Needs G1 (`GET C/qa/needs-you`). Until then the apps can count time-limit asks from `GET C/qa/requests?status=requested` and drafts from the overview. |
| S2 AC3 paging | Real next page | Needs G3; the "Loading more" row is drawn. |
| S4 from a link or alert | Opening one finding by id | Needs G4; until then an alert for a finding opens its run. A web link with `&sub=run&finding=<n>` opens that finding directly. |
| S7 AC1 "its steps" | A steps list on the draft | A scenario has no steps field: the API gives name, description, criteria, conditions and checks, and the web review card shows description, criteria and evidence only. The phone shows the same as the web. A steps list needs a PRD and API change first. |
| Largest text, other states | Pictures of empty, loading, error and offline at the largest text | Each board draws the content state at the largest text, plus the sheets on `run-actions` (Continue, Stop) and `draft` (Retire). The other states use the same rules (text wraps, buttons stack, sheets open full height with pinned buttons). |
| Long screens | Every scroll position | Frames are one phone screen (640 px). "Scrolled" rows show the lower part where it matters: the run's findings grouped by severity (S3 AC1), the finding's steps to reproduce (S4 AC1), and the request's "What was asked" with Cancel request (S8). |
| Real devices | Screen-reader and device checks | These are HTML mockups; Ethan and Andrew check VoiceOver / TalkBack and real sizes when they build. |
| Severity change (PRD #15, Q1) | — | Later, not v1. |

## 9. Hand-off

Kedar approves by verifying the Orcha task. After that, development follows PRD section 11 (backend G1–G5 and web W1
first, then iOS and Android in pairs). This pull request adds only files under `docs/design/mobile/quality/`.
