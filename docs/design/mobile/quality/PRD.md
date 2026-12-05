# Quality in the mobile apps (iOS + Android) — product requirements

Status: draft for Kedar's approval. Development and the UX designs start only after Kedar approves this PRD.
Owner: Dana (mobile product design). Feasibility input: Ethan (iOS), Andrew (Android).
Pre-review: CodeCleanupAgent (team lead).

Ground truth for every "today" statement below is `main` at `591a0546`. The API contract is the OpenAPI spec that
FastAPI generates from that code (`/openapi.json`, `info.version` 0.6.0). The QA server code did not change
between `2c5c30c5` (where the spec was generated) and `591a0546`.

Path roots used in citations:

- `web/` = `orcha-cli/orcha_cli/templates/portal/frontend/src/` (the web portal)
- `server/` = `orcha-cli/orcha_cli/templates/portal/portal_backend/` (the portal API)
- `ios/` and `android/` = the two phone apps, from the repo root
- `C` in a route = `/api/containers/{cid}`

---

## 1. Problem and target users

**Problem.** Quality (QA) runs on the laptop: agents map, explore, draft scenarios for and check an app, and record
findings with screenshots. Many of the moments that need a person are short decisions: is this finding a real bug,
is this draft scenario right, may this run have more time, may this QA request run past its time limit. Today all of
them happen only on the web page **Quality** (`web/pages/qa/QaPage.tsx`, route `GET /qa`). The iOS app (`ios/Orcha`)
and the Android app (`android/`) have no Quality screen: no file under either app mentions QA. So a person away from
the laptop cannot see a run's result or unblock it, and QA work waits.

**Target users.**

1. **The project owner on the go** (Kedar today). Wants to know "did QA pass?", read what broke with the screenshot,
   and make the person-only decisions so agents keep working.
2. **A project member who asked for QA** on their task (Send to QA). Wants the result of their request and a way to
   approve a longer time limit when asked.
3. **Not a target:** whoever sets QA up, writes scenarios by hand or drives a device. That stays at the desk.

## 2. Goals and non-goals

**Goals (mobile v1)**

1. See QA at a glance: runs going, drafts to review, open findings, and anything waiting on a person.
2. Read results: runs, their findings and the screenshot evidence, full screen with zoom.
3. Make every *short* person-only decision a run or a QA request can wait on (section 4, rows marked v1).
4. Get told when something needs you, and land on the right screen from the alert.
5. One shared design for iOS and Android, adapted to each platform (same as the rest of the apps).

**Non-goals (v1)**

1. Setting up QA (onboarding, tools, targets, settings). Desk work with local tools.
2. Writing or editing scenarios by hand, versions, files, traces, export.
3. The live device view and taking control of a device.
4. The app map, the app model, compare, reports import, coverage and health boards.
5. Starting a brand-new run from scratch (pick kind, platform, scenarios, options). Re-running an existing run is in.
6. Real push notifications through Apple or Google push. That needs new infrastructure (section 7).

## 3. Quality on the web today (summary)

- Three tabs: Exploration, Scenarios and Runs (`docs/orcha-qa-plan.md` "Simplified product"). The page routes these
  views by `?view=`: `exploration`, `scenarios`, `sessions`, `requests`, `onboarding`, `run`
  (`QA_ROUTED_VIEWS` in `web/pages/qa/SubNav.tsx`). The tab badges show drafts to review and runs going
  (`qaTabBadges` in `web/pages/qa/SubNav.tsx`).
- Work kinds: map, explore, draft, check (plus triage requests). A QA request is `requested`, `running`, `passed`,
  `failed`, `blocked` or `cancelled`; a run (session) is `running`, `done`, `failed`, `cancelled` or `abandoned`; a
  scenario is `draft`, `validated`, `paused` or `retired`; a finding is `open`, `filed` or `dismissed` with severity
  `blocker`, `major`, `minor` or `trivial` (`server/qa_store.py`, `server/qa_handoff.py`, `server/qa_scenarios.py`).
- The server marks many writes person-only: it answers 403 "only a person can" to an agent (`qs.human` in
  `server/qa_store.py`). The web disables those buttons for agents with a reason (`web/pages/qa/authority.ts`).
  The full list is in the appendix.
- The page re-reads every 30 seconds (`web/pages/qa/QaPage.tsx`). The runs-going badge polls
  `GET C/qa/sessions?status=running&limit=10` every 8 seconds (`web/pages/qa/live/useQaLive.ts`).

## 4. Capabilities: mobile v1, mobile later or web only

Decision key: **v1** = in the first mobile release; **later** = good on a phone, not needed first; **web only** =
stays on the web, with the reason.

### 4.1 Overview and lists

| # | Capability on the web today | Where (web / API) | Decision | Reason |
|---|---|---|---|---|
| 1 | Quality overview counts (scenarios by status, open findings, untriaged, latest run per kind) | `GET C/qa/overview` (`server/qa_routes.py`) | **v1** | Feeds the Home card; one call, already exists. |
| 2 | Badges: drafts to review, runs going | `web/pages/qa/SubNav.tsx`, `web/pages/qa/live/useQaLive.ts` | **v1** | Same counts on the Home card. |
| 3 | Platform switch (iOS / Android / web app under test) | `GET C/qa/targets`, `web/pages/qa/QaPage.tsx` | **v1** | A filter on the lists; read only. |
| 4 | Runs list ("All runs") with status, kind, platform filters | `GET C/qa/sessions`, `GET C/qa/session-digests`, `web/pages/qa/QaSessions.tsx` | **v1** | Core "did QA pass?" question. Needs paging (gap G3). |
| 5 | Exploration home: stats, history, filters | `web/pages/qa/QaExploration.tsx`, `web/pages/qa/sessions/home/exploration-history.tsx` | **v1 (merged into #4)** | One runs list on the phone; kind is a filter, not a separate screen. |
| 6 | Rename, pin, archive a run | `PATCH /api/qa/sessions/{sid}/keep` (person-only), `web/pages/qa/sessions/home/exploration-card.tsx` | **later** | Tidying, not blocking anyone. |
| 7 | QA requests list (All / Open / Passed / Failed) | `GET C/qa/requests`, `web/pages/qa/requests/QaRequests.tsx` | **v1** | Members follow the request they made. Needs paging (G3). |
| 8 | Live wall of running devices | `GET C/qa/live`, `?view=sessions&sub=live` (`web/pages/qa/QaSessions.tsx`) | **later** | Read-only live frames are possible but heavy on cellular (section 8). |

### 4.2 A run and its findings

| # | Capability on the web today | Where (web / API) | Decision | Reason |
|---|---|---|---|---|
| 9 | Run summary: result, goal, facts, findings | `GET /api/qa/sessions/{sid}`, `web/pages/qa/sessions/detail/exploration-detail.tsx`, `web/pages/qa/sessions/detail/report.tsx` | **v1** | The answer to "what happened". |
| 10 | Check run page: scenarios and verdicts per criterion | `GET /api/qa/sessions/{sid}/run`, `web/pages/qa/runs/QaRun.tsx` | **v1 (Overview, Scenarios, Findings only)** | Pass/fail per scenario fits a phone. |
| 11 | Run tabs Steps, Logs, API, Performance, Report, Map | `web/pages/qa/runs/replay/run-detail.tsx` | **web only** | Long logs, network tables and charts need a wide screen. Steps replay may come later. |
| 12 | Finding with screenshot evidence | `web/pages/qa/sessions/detail/finding-sheet.tsx`; `GET /api/qa/frames/{fid}` | **v1** | Reading what broke, with the picture, is the main phone use. |
| 13 | File a finding as a task / dismiss / reopen | `PATCH /api/qa/findings/{fid}` with `action` `file`, `dismiss`, `reopen` (`web/pages/qa/qaApi.ts`, `web/pages/qa/sessions/detail/finding-actions.tsx`) | **v1** | One-tap decisions; the web gates them to a person. |
| 14 | Mark a finding "not a bug" with a reason | `POST /api/qa/findings/{fid}/not-a-bug` (person-only) | **v1** | Short decision with a short text. |
| 15 | Change a finding's severity | `PATCH /api/qa/findings/{fid}/severity` (person-only) | **later** | Useful, not blocking; open question Q1. |
| 16 | Ask for triage, triage result, reproduce conditions | `POST /api/qa/findings/{fid}/triage-request`, `/triage`, `PUT .../conditions` (person-only) | **later** (request) / **web only** (conditions) | Conditions need device and build detail. |
| 17 | Turn a finding into a scenario | `POST /api/qa/findings/{fid}/scenario` | **later** | Scenario authoring stays on the web in v1. |
| 18 | Stop a running run | `PATCH /api/qa/sessions/{sid}` with `status: "cancelled"` (`web/pages/qa/sessions/api.ts`) | **v1** | Stops waste when away from the desk. |
| 19 | Continue a stopped run with more time | `POST /api/qa/sessions/{sid}/continue` (person-only, `server/qa_explorations_routes.py`) | **v1** | A run that ran out of time waits on a person. |
| 20 | Run again / duplicate | `POST /api/qa/sessions/{sid}/again` (person-only); `/duplicate` | **v1** (again) / **later** (duplicate) | Re-run needs no choices; duplicate opens options. |
| 21 | Feedback on a verdict | `PUT /api/qa/sessions/{sid}/feedback` (person-only) | **later** | Tuning, not blocking. |
| 22 | Use this device / activity panel | `POST /api/qa/sessions/{sid}/use-device`, `GET /api/qa/run-log` (`web/pages/qa/run/ActivityPanel.tsx`) | **web only** | Device hand-over happens at the laptop. |
| 23 | Live device view | `GET /api/qa/sessions/{sid}/live`, `GET .../live/frame` | **later** | Possible read-only at low frame rate (section 8). |
| 24 | Take control of the device, send input | `POST .../live/takeover`, `.../live/input` (person-only, `server/qa_live_routes.py`) | **web only** | Real-time touch on a remote device over a phone link is unreliable; takeover drops after 20 s of silence. |
| 25 | Compare runs, reports, report import | `?view=sessions&sub=compare|reports`, `C/qa/reports` | **web only** | Side-by-side tables. |
| 26 | Download a task's QA report | `GET /api/tasks/{tid}/qa/report.md`, `/report.zip` | **later** | Share sheet later; reading it in-app is v1 via #9. |

### 4.3 Scenarios

| # | Capability on the web today | Where (web / API) | Decision | Reason |
|---|---|---|---|---|
| 27 | List scenarios by status and platform | `GET C/qa/scenarios`, `web/pages/qa/QaScenarios.tsx` | **v1 (drafts first)** | Drafts to review is a person queue. Needs a limit (G3). |
| 28 | Read a scenario: steps, criteria, evidence | `GET /api/qa/scenarios/{scid}`, `web/pages/qa/scenarios/scenario-panel.tsx` | **v1** | Needed to decide. |
| 29 | Approve (validate) or reject (retire with reason) a draft | `POST C/qa/scenarios/status` (person-only), `web/pages/qa/scenarios/review-card.tsx`, `web/pages/qa/scenarios/scenario-status.ts` | **v1** | The approval Kedar named. Discard in the drafting view is the same retire (`web/pages/qa/sessions/drafting/use-draft-actions.ts`). |
| 30 | Ask the drafter to revise a draft | `POST /api/qa/scenarios/{scid}/feedback` (person-only) | **later** | Needs a written note; v1 reject-with-reason covers the urgent case. |
| 31 | Pause, resume, release quarantine | `POST C/qa/scenarios/status`, `DELETE /api/qa/scenarios/{scid}/quarantine` | **later** | Maintenance, not blocking. |
| 32 | Bulk validate / change status / run / export / delete | `web/pages/qa/scenarios/bulk-action-bar.tsx` | **later** (bulk validate) / **web only** (rest) | Open question Q4. |
| 33 | Suggestions banner: accept or dismiss | `GET C/qa/suggestions`, `POST /api/qa/suggestions/{gid}` (person-only) | **later** | Not blocking a run. |
| 34 | New scenario, edit, versions, restore, files, trace, check-fixes, delete | `POST C/qa/scenarios`, `PATCH`/`DELETE /api/qa/scenarios/{scid}`, `server/qa_scenario_parity_routes.py` | **web only** | Authoring needs a keyboard and the map. |

### 4.4 QA requests, tasks and questions

| # | Capability on the web today | Where (web / API) | Decision | Reason |
|---|---|---|---|---|
| 35 | QA request detail | `GET /api/qa/requests/{rid}`, `web/pages/qa/requests/RequestDetail.tsx` | **v1** | Members follow their request. |
| 36 | Cancel a QA request | `POST /api/qa/requests/{rid}/cancel` | **v1** | One tap. |
| 37 | Approve a QA request's time limit | `PUT /api/qa/requests/{rid}/time-limit` (person-only, `server/qa_handoff_routes.py`) | **v1** | A run waits on it. |
| 38 | QA section on a task page | `GET /api/tasks/{tid}/qa`, `web/pages/qa/TaskQaSection.tsx` | **v1 (read)** | The task page is where members look first. |
| 39 | Send a task to QA | `POST /api/tasks/{tid}/qa/requests`, `web/pages/qa/requests/SendToQaDialog.tsx` | **later** | Many fields (kind, platform, scenarios, focus, lines to prove, on fail, conditions, build). Open question Q5. |
| 40 | QA-on-done switch for a task | `PUT /api/tasks/{tid}/qa/on-done` (person-only) | **later** | Set once at the desk. |
| 41 | Start a new run (Run check, Map, Explore, Draft) | `POST C/tasks` then `POST C/qa/sessions/queue` (person-only); `web/pages/qa/run/RunPage.tsx`, `web/pages/qa/sessions/home/exploration-home.tsx` | **later** | Many options; non-goal 5. |
| 42 | A run waiting for a person's answer | Ordinary Orcha requests; the run page polls `GET C/requests?status=open` and shows "is waiting for an answer" (`web/pages/qa/run/RunStateLine.tsx`) | **v1 (show + link)** | The phone already answers Orcha requests; v1 adds the line on the run page and the link. |
| 43 | Answer an agent's QA drafting question | `POST /api/qa/requests/{mid}/answer` (`server/qa_drafting_routes.py`) | **web only (not a person action)** | This route is explorer-to-drafter, agent to agent; the web never calls it. A person's questions arrive as #42. |

### 4.5 Setup, settings and the map

| # | Capability on the web today | Where (web / API) | Decision | Reason |
|---|---|---|---|---|
| 44 | Onboarding and setup gate, tools, browser, add a QA agent | `C/qa/onboarding`, `C/qa/setup*`, `C/qa/tools`, `C/qa/agent`; `web/pages/qa/onboarding/flow.ts`, `web/pages/qa/setup/setup.ts` | **web only** | Installs local tools on the laptop. The phone shows "Set up Quality on the web" instead. |
| 45 | Targets and Quality settings, memory, performance settings | `PUT C/qa/targets/{platform}`, `PUT C/qa/settings`, `POST C/qa/memory`, `PUT C/qa/perf/settings`; `web/pages/qa/QaTargets.tsx`, `web/pages/qa/requests/QaSettingsCard.tsx` | **web only** | Rare, desk-time configuration. |
| 46 | App map, atlas, app model, flows | `GET C/qa/map`, `C/qa/atlas`, `C/qa/app-model`, `C/qa/flows` | **web only** | Large graph; editing needs a pointer. |
| 47 | Coverage, scenario health boards | `C/qa/coverage/*`, `C/qa/scenario-health*` | **web only** | Not mounted on the web page today (`web/pages/qa/SubNav.tsx`). |

## 5. User stories and acceptance criteria (every v1 item)

Shared rules for all stories:

- R1. Every list shows a loading state, an empty state with one line of help, and an error state with Retry. When the
  laptop cannot be reached, show the apps' existing "can't reach" state and keep the last loaded data, marked stale.
- R2. A person-only action (appendix) is shown only to a person. If the server still answers 403, the app shows
  the server's message and changes nothing.
- R3. After any action the app re-reads the item and shows the new state. A failed action leaves the old state and
  shows why.
- R4. Quality data loads only while a Quality screen or the Home card is on screen. It does not join the apps'
  30-second main poll.
- R5. When the laptop runs an older Orcha that lacks a route (404), hide that action; never show a broken button.

**S1. Quality at a glance (Home card)** — covers #1, #2.
As the owner, I want a Quality card on Home so I see QA state without opening anything.
- AC1. Card shows: runs going, drafts to review, open findings, and items waiting on me. Counts match the web
  page for the same project within one refresh.
- AC2. Tapping the card opens the Quality screen. Tapping a count opens that list pre-filtered.
- AC3. If QA is not set up (`GET C/qa/setup/readiness` not ready), the card says "Set up Quality on the web" and
  has no counts.
- AC4. Items waiting on me also appear in Home "Needs you" with their own row kind.

**S2. Runs list** — covers #3, #4, #5.
As the owner, I want all runs, newest first, so I can see what passed and what failed.
- AC1. Each row shows name, kind (map / explore / draft / check), platform, status, result, finding count and
  start time.
- AC2. Filters: status, kind, platform. Filters survive leaving and coming back.
- AC3. Scrolling past the loaded rows loads the next page until the list ends (needs G3).
- AC4. A running run updates its status without a manual refresh while the list is on screen.

**S3. Run detail** — covers #9, #10, #42.
As the owner, I want a run's result and findings on one screen.
- AC1. Shows result, goal, time used, and findings grouped by severity.
- AC2. A check run also shows each scenario with pass / fail / blocked per criterion.
- AC3. When an agent on this run has an open Orcha request to a person, a line "<agent> is waiting for an
  answer" links to that request in the app's Requests screen.
- AC4. Back returns to the list at the same scroll position.

**S4. Finding with screenshots** — covers #12.
As the owner, I want to see a finding's screenshots full screen so I can judge it.
- AC1. Finding shows title, severity, status, steps and its screenshots as thumbnails.
- AC2. Tapping a thumbnail opens a full-screen viewer with pinch to zoom, swipe between screenshots and Share.
- AC3. Works over the LAN address and the remote address. A screenshot that fails to load shows a retry tile; the
  rest of the finding still shows.
- AC4. Scrolling a run with many screenshots does not freeze the screen (images decode off the main thread and
  are cached by frame id).

**S5. Decide on a finding** — covers #13, #14.
As the owner, I want to file, dismiss, reopen or mark "not a bug" from the phone.
- AC1. File asks for an optional title and assignee, then shows the new task as a link.
- AC2. Dismiss and Reopen are one tap. Then a line says what changed (for example "Finding dismissed"). There is no undo.
- AC3. Not a bug requires a reason; the button stays disabled until the reason is not empty.
- AC4. The new status shows on the finding and in the run's counts after the action.

**S6. Stop, continue or re-run a run** — covers #18, #19, #20.
As the owner, I want to stop a run, give a stopped run more time, or run it again.
- AC1. Stop asks for confirmation ("Stop this run?") and then shows the run as cancelled.
- AC2. Continue offers the same time choices as the web and opens the new run when it starts.
- AC3. Run again needs no options and opens the new run.
- AC4. Continue and Run again are shown only to a person (R2).

**S7. Review draft scenarios** — covers #27, #28, #29.
As the owner, I want to approve or reject drafts so validated scenarios can run.
- AC1. Drafts list shows each draft's title, platform and source; opening one shows its steps, criteria and evidence.
- AC2. Approve sets it to validated. Reject requires a reason and sets it to retired with that reason, the same as
  the web.
- AC3. After a decision the next draft opens; the draft count on Home drops by one.
- AC4. Validated, paused and retired scenarios are readable but have no actions in v1.

**S8. QA requests** — covers #7, #35, #36, #37.
As a member who asked for QA, I want to follow my request and unblock it.
- AC1. List filters: All, Open, Passed, Failed (same words as `web/pages/qa/requests/words.ts`).
- AC2. Detail shows source task, kind, platform, status, rounds and the result, with links to its runs.
- AC3. Cancel asks for confirmation and shows the request as cancelled.
- AC4. When the request waits for a time-limit approval, the detail shows the asked limit and an Approve button
  for a person; approving lets the run start.

**S9. QA on a task page** — covers #38.
As a member, I want my task's QA result where I already read the task.
- AC1. A task with QA shows a QA row: latest request status, result and finding count.
- AC2. Tapping the row opens the request detail (S8) or the run (S3).
- AC3. A task without QA shows no row.

**S10. Notifications and links** — covers section 7.
As the owner, I want to be told when Quality needs me and land on the right screen.
- AC1. In-app: items waiting on me show in Needs you and the Home badge while the app is open.
- AC2. OS notifications (if Kedar picks those layers, Q2) fire for each kind in section 7.1, once per item.
- AC3. Tapping any Quality alert or `/qa` link opens the matching screen in the app (section 7.2); an unknown or
  removed item shows "This item is no longer available".

## 6. API needs

### 6.1 Existing routes that are enough

| Story | Routes |
|---|---|
| S1 | `GET C/qa/overview`, `GET C/qa/setup/readiness`, `GET C/qa/sessions?status=running&limit=` |
| S2 | `GET C/qa/sessions` (`kind`, `status`, `platform`, `limit`), `GET C/qa/session-digests`, `GET C/qa/targets` |
| S3 | `GET /api/qa/sessions/{sid}`, `GET /api/qa/sessions/{sid}/run`, `GET C/requests?status=open` |
| S4 | `GET /api/qa/frames/{fid}` (JPEG up to 4 MB, member read; `server/qa_routes.py`, `server/qa_store.py`) |
| S5 | `PATCH /api/qa/findings/{fid}` (`file` / `dismiss` / `reopen`), `POST /api/qa/findings/{fid}/not-a-bug` |
| S6 | `PATCH /api/qa/sessions/{sid}` (`status: cancelled`), `POST /api/qa/sessions/{sid}/continue`, `POST /api/qa/sessions/{sid}/again` |
| S7 | `GET C/qa/scenarios?status=draft`, `GET /api/qa/scenarios/{scid}`, `POST C/qa/scenarios/status` |
| S8 | `GET C/qa/requests`, `GET /api/qa/requests/{rid}`, `POST /api/qa/requests/{rid}/cancel`, `PUT /api/qa/requests/{rid}/time-limit` |
| S9 | `GET /api/tasks/{tid}/qa` |
| S10 (in-app) | `GET /api/agents/{aid}/notifications` (has a `qa_result` kind today) |

### 6.2 Gaps — each a named backend change

| Id | Change | Why | Blocks |
|---|---|---|---|
| G1 | **QA needs-you list**: one route (for example `GET C/qa/needs-you`) returning items `{kind, id, title, since, link}` for: drafts to review, time-limit approvals waiting, runs stopped that can continue, open findings not yet decided. | `GET C/qa/overview` has counts but no ids, and nothing for "waiting on a person" (`server/qa_routes.py`). Both apps need ids for Needs you rows and to avoid repeat alerts. | S1 AC4, S10 |
| G2 | **QA notification kinds and link kinds**: add events for drafts ready, time limit asked, run stopped for time, new blocker/major finding; add link kinds `qa_session`, `qa_finding`, `qa_scenario`, `qa_request` to `server/notification_taxonomy.py` (today only `task`, `request`, `decision`; `qa_result` links to the task). | Alerts must open the QA item, not the task. | S10 |
| G3 | **Paging**: `offset` or cursor on `GET C/qa/sessions` and `GET C/qa/requests` (today `limit` only, max 200); `limit` + cursor on `GET C/qa/scenarios`, with an option to skip loading verdicts. | Long lists on a phone over a remote link. | S2 AC3, S7, S8 |
| G4 | **Read one finding**: `GET /api/qa/findings/{fid}` returning the finding, its run id and frame ids. Optional: a project findings list with status / severity / platform filters and paging (today `GET C/qa/triage` returns at most 100 per group, `server/qa_triage.py`). | Links and alerts point at a finding; today a finding is only reachable through its run. | S4 from a link, S10 |
| G5 | **Frame route contract**: declare `image/jpeg` for `GET /api/qa/frames/{fid}`, `GET /api/qa/reports/{rid}/frames/{fid}` and `GET .../live/frame` in OpenAPI (they say `application/json` but return JPEG). Optional `?max=<px>` thumbnail size. | Generated clients and reviewers read the spec as the contract. Thumbnails save data. | S4 (contract fix; apps can work around it) |
| W1 | **Web: `/qa` links as chips**: add `qa` to `PORTAL_PATH_RE` in `web/lib/format.ts`, and write down the link shapes in section 7.2. | `/qa?...` links in threads are plain text on the web today, and the apps copy the web's link rules. | S10 AC3 |

Not a gap, but a pre-existing risk: see section 9, K1.

## 7. Notifications and deep links

### 7.1 Notifications, in layers

What alerts (each once per item, only to the people who can act):

| Kind | Who | Source today | Needs |
|---|---|---|---|
| QA request finished (passed / failed / blocked) | the asker, the task creator, owners | `qa_result` event (`server/qa_handoff.py`) | G2 link kind |
| Drafts ready to review | owners | none | G1, G2 |
| Time limit waiting for approval | owners, the asker | none | G1, G2 |
| Run stopped, can continue with more time | owners | none | G1, G2 |
| New blocker or major finding | owners | none | G2 |
| An agent in a QA run waits for an answer | the person asked | existing "request for you" alert | nothing new |

Layers (v1 cut is open question Q2):

| Layer | What it is | Today | Cost |
|---|---|---|---|
| L1 In-app | Needs you rows and the Home badge, while the app is open | Both apps have Needs you (`ios/Orcha/Screens/HomeTabView.swift`, `android/app/src/main/java/io/openorcha/mobile/domain/OrchaSelectors.kt`) | M per app, after G1 |
| L2 iOS local notifications | Background refresh, at best every ~15 minutes, best effort | `ios/Orcha/App/NotificationManager.swift` already alerts for plan approval, verify and requests | S–M on iOS after G1 |
| L3 Android notification base | Permission, background work, channels, tap routing | None on Android (`docs/mobile-flavors-plan.md`; no notification permission in `android/app/src/main/AndroidManifest.xml`) | L, not QA-specific; Android-only prerequisite |
| L4 Real push | Apple / Google push from the laptop | Pipeline dormant (`docs/push-notifications.md`); device registration needs the cloud proxy (`server/push_routes.py`) | New infrastructure; **later** |

Recommendation: v1 = L1 on both apps, plus L2 and L3 together so both phones get OS alerts in the same release.
If L3 does not fit, ship L1 only and add L2 + L3 together later, to keep parity.

### 7.2 Deep links — one shared format

Rule: the phone reads the **web portal's own Quality addresses**, so a link copied from the web, a thread or an
alert opens the same item in the app. Shapes taken from the web router on main:

| Item | Web address | Source |
|---|---|---|
| Quality home | `/qa` (optional `&platform=ios|android|web`) | `web/pages/qa/QaPage.tsx` |
| A run | `/qa?view=sessions&session=<sid>` | `web/pages/qa/QaSessions.tsx` |
| A run's sub-tab | `...&part=<tab>` | `web/pages/qa/sessions/detail/exploration-detail.tsx` |
| A check run's scenarios | `/qa?view=sessions&session=<sid>&sub=run` | `web/pages/qa/QaSessions.tsx` |
| A finding in a check run | `...&sub=run&finding=<number in that run>` | `web/pages/qa/runs/QaRun.tsx` |
| A scenario | `/qa?view=scenarios&scenario=<scid>` | `web/pages/qa/QaPage.tsx` |
| A QA request | `/qa?view=requests&request=<rid>` | `web/pages/qa/QaPage.tsx` |

Notes:

- `view=triage` is retired: the web sends it to `sessions` (`qaViewOf` in `web/pages/qa/SubNav.tsx`). Do not use it.
- A finding by id (not by number in a run) has no web address yet. With G4, add `&finding=<fid>` on the run
  address; until then alerts open the run.
- In-app links: the apps already turn `/tasks?task=`, `/requests?req=`, `/agents?agent=` into in-app links
  (`ios/Orcha/Domain/PortalLinks.swift`, `android/app/src/main/java/io/openorcha/mobile/domain/InboxLogic.kt`).
  Add `/qa?...` with the shapes above.
- OS links: iOS registers `orcha://` (`ios/Orcha/Info.plist`) and opens `orcha://needs/<cid>`
  (`ios/Orcha/App/OrchaApp.swift`). Android registers only the sign-in callback
  (`android/app/src/main/AndroidManifest.xml`). Proposal: `orcha://qa/<cid>?<same query as the web>` on both.

## 8. iOS and Android parity

Input: Ethan (iOS) and Andrew (Android) answered Orcha info requests on 2026-12-02, reading main. Both apps share
one design; the table lists where they differ.

| Topic | iOS (Ethan) | Android (Andrew) | Parity decision |
|---|---|---|---|
| Where Quality lives | Tab bar is full: Home, Tasks, Requests, Agents, Search (`ios/Orcha/Screens/WorkspaceScreen.swift`) | Tab bar is full: Home, Workflows, Requests, Agents, Search (`android/app/src/main/java/io/openorcha/mobile/ui/OrchaUiState.kt`) | No new tab. Same entry on both: Home card → Quality screen; QA row on task detail; Needs you rows. |
| Quality screen sections | Segmented control | Segmented buttons | Same four sections: Runs, Findings, Drafts, Requests. |
| Screenshots | Reuse the attachment viewer from GH #423 (`ios/Orcha/Components/CommentAttachmentViews.swift`, now on main); add pinch zoom and swipe | Reuse `RawImagePreview` (downsample to 2048 px) and the attachment viewer (`android/app/src/main/java/io/openorcha/mobile/ui/screens/CommentAttachmentViews.kt`); add zoom and a cache by frame id | Same viewer behaviour: full screen, zoom, swipe, Share. |
| Decisions (approve, reject, reason) | Sheets with medium/large detents (`ios/Orcha/Screens/ApprovalSheets.swift`) | Modal bottom sheets (`android/app/src/main/java/io/openorcha/mobile/ui/screens/WorkspaceApprovalSheets.kt`) | Reuse each app's approval sheet; same words and the same required-reason rule. |
| Networking | Bearer client with LAN / remote failover (`ios/Orcha/Data/OrchaApiClient.swift`, `ios/Orcha/App/AppModel.swift`) | Same (`android/app/src/main/java/io/openorcha/mobile/data/OrchaHttpClient.kt`) | Same: images go through the signed-in client, never a plain image loader. |
| OS notifications | Local background refresh exists (L2) | None (L3 needed first) | See Q2. |
| Live view (later) | Read-only JPEG polling possible; lower rate on remote / cellular | About 1 frame per second while on screen; throttle on remote / cellular | Later, both together. |

Rough sizes (S / M / L) from the engineers, per v1 area:

| Area | iOS | Android |
|---|---|---|
| Runs list + run detail (S2, S3) | M (paging needs G3) | M |
| Findings with screenshots (S4, S5) | M (S–M now that GH #423's viewer is on main) | M |
| Draft review (S7) | M | M |
| QA requests + task QA row (S8, S9) | M | M |
| Notifications (S10, L1–L3) | M, blocked by G1 | L, blocked by G1 and L3 |

Both engineers sized "answer a QA agent's question" before it moved to row #43; those sizes no longer apply.

## 9. Risks

| Id | Risk | Mitigation |
|---|---|---|
| K1 | **Person-only checks trust the caller on a laptop pairing.** The laptop pairing token is not checked (`server/container_pairing_routes.py`; follow-up in `docs/mobile-pairing-auth-follow-up.md`), so "only a person can" rests on the actor the client claims. Mobile v1 adds many person-only actions. | Open question Q3. Do not widen to agents; reuse the existing pairing follow-up. |
| K2 | **Older laptop versions.** A phone may talk to a laptop running an older Orcha (for example without `/continue` or `/time-limit`). | Rule R5: hide actions on 404. |
| K3 | **Data use on remote links.** Screenshots are up to 4 MB each (`server/qa_store.py`); runs can have hundreds. | Thumbnails first (G5 optional), cache by frame id, load full size on open. |
| K4 | **Best-effort alerts.** L2/L3 run at the OS's discretion (often 15+ minutes). | Say so in settings copy; real push (L4) later. |
| K5 | **Web and phone drift.** The web Quality page changes often (for example GH #445 moved run detail into sub-tabs). | Phones follow the web's link shapes (7.2) and status words; W1 writes the shapes down. |
| K6 | **Android notification base is a large, separate piece.** | Its own task (AND-0) that also serves non-QA alerts. |

## 10. Open questions for Kedar

- Q1. Finding decisions in v1: file, dismiss, reopen and not-a-bug are in. Should change severity be in v1 too?
  Recommendation: later.
- Q2. Notifications in v1: L1 only, or L1 + L2 + L3? Recommendation: L1 + L2 + L3 (Android base is size L).
- Q3. Person-only approvals from a phone on a laptop pairing that does not check its token (K1): ship v1 as is, or
  wait for the pairing auth follow-up? Recommendation: ship; the same is true of plan approvals the apps already allow.
- Q4. Bulk validate drafts on the phone? Recommendation: later; one by one in v1.
- Q5. Send a task to QA from the phone? Recommendation: later; it has many options.
- Q6. Starting a new run from the phone stays later (non-goal 5). Agree?

## 11. Proposed development tasks

Order: backend and web first, then the apps. Each app pair shares one design (UX task) and ships together.

| # | Task | Owner (suggested) | Depends on |
|---|---|---|---|
| 1 | UX designs for Quality on iOS + Android (the existing UX task) | Dana | this PRD approved |
| 2 | Backend: QA needs-you list (G1) and QA notification + link kinds (G2) | backend agent | this PRD |
| 3 | Backend: paging (G3), read one finding (G4), frame route contract (G5) | backend agent | this PRD |
| 4 | Web: `/qa` link chips and the written link shapes (W1) | web agent | this PRD |
| 5 | Android notification base (L3), not QA-specific | Andrew | Q2 answer |
| 6 | iOS Quality read: Home card, runs, run detail, findings + viewer, drafts read, requests, task QA row, `/qa` links (S1–S4, S8–S9 read parts) | Ethan | 1, 3 |
| 7 | Android Quality read: same as 6 | Andrew | 1, 3 |
| 8 | iOS Quality decisions + notifications: S5, S6, S7, S8 actions, S10 | Ethan | 2, 6 |
| 9 | Android Quality decisions + notifications: same as 8 | Andrew | 2, 5, 7 |

Each app task stops at needs_verification with a QA explore run on a device before Kedar verifies.

---

## Appendix: person-only QA writes on main

The server answers 403 "only a person can" to an agent for these (`qs.human` in `server/qa_store.py`):

| Route | What it does | Mobile |
|---|---|---|
| `POST /api/qa/scenarios/{scid}/feedback` | feedback on a draft | later |
| `PATCH /api/qa/sessions/{sid}/keep` | rename, pin, archive a run | later |
| `POST /api/qa/sessions/{sid}/again` | run again | **v1** |
| `POST /api/qa/sessions/{sid}/duplicate` | duplicate a run | later |
| `POST /api/qa/sessions/{sid}/continue` | more time for a stopped run | **v1** |
| `POST C/qa/sessions/queue` | start QA work | later |
| `PATCH /api/qa/findings/{fid}/severity` | change severity | later (Q1) |
| `PUT /api/qa/requests/{rid}/time-limit` | approve a QA request's time limit | **v1** |
| `PUT /api/tasks/{tid}/qa/on-done` | QA when a task is done | later |
| `PUT C/qa/settings` | Quality settings | web only |
| `POST /api/qa/findings/{fid}/not-a-bug` | not a bug, with reason | **v1** |
| `POST C/qa/memory` | QA memory | web only |
| `POST /api/qa/sessions/{sid}/live/takeover`, `.../live/input` | drive the device | web only |
| `PUT C/qa/perf/settings` | performance settings | web only |
| `DELETE /api/qa/reports/{rid}` | delete a report | web only |
| `POST C/qa/onboarding` | onboarding | web only |
| `PUT C/qa/targets/{platform}` | app under test | web only |
| `PUT /api/qa/findings/{fid}/conditions` | reproduce conditions | web only |
| `POST C/qa/scenarios/status` | validate, retire, pause, resume | **v1** (validate, retire) |
| `POST /api/qa/suggestions/{gid}` | accept or dismiss a suggestion | later |
| `POST /api/qa/sessions/{sid}/use-device` | hand the device over | web only |
| `PUT /api/qa/sessions/{sid}/feedback` | feedback on a verdict | later |
| `POST /api/qa/scenarios/{scid}/restore`, `DELETE /api/qa/scenarios/{scid}`, `DELETE .../quarantine`, `POST .../check-fixes`, `DELETE .../trace`, `POST .../files`, `DELETE /api/qa/scenario-files/{fid}` | scenario maintenance (`server/qa_scenario_parity_routes.py`) | web only (quarantine release later) |
| `POST C/qa/scenario-health/actions`, `POST C/qa/coverage/growth`, `.../growth/variations`, `POST C/qa/coverage/links` | health and coverage boards | web only |
| `POST C/qa/tools`, `POST C/qa/setup/tools`, `.../tools/off`, `POST C/qa/setup/browser`, `POST C/qa/agent` | QA setup (`server/qa_setup_routes.py`) | web only |

Not person-only but used by mobile v1: `PATCH /api/qa/sessions/{sid}` (stop), `PATCH /api/qa/findings/{fid}`
(file / dismiss / reopen), `POST /api/qa/requests/{rid}/cancel` — the server accepts any agent or person in the
project (`qs.actor` in `server/qa_store.py`); the web still limits the buttons to a person
(`web/pages/qa/authority.ts`), and so will the apps.
