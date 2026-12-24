# iPhone Workflows: see, control, review — UX design (42 parity rows)

Status: design for Kedar's approval. Ethan builds from it only after Kedar approves. No app code is in this change.
Scope: 42 rows of the Android and iPhone parity table (task `03c9de6f`): rows 332 to 349, 355 to 375, 385, 386 and
388. They are the Workflows list, the workflow page (tasks, route, graph, review rounds, activity), the workflow
task sheet, every control action (start, pause, resume, cancel, hide, restore, and the task actions), and the
review and decide sheets (plan approval, finished work review, owner decision, review outcome, finish checklist,
acceptance).
Source of the behaviour and the words: the Android app (`android/app/src/main/java/io/openorcha/mobile/`:
`ui/screens/WorkflowsTab.kt`, `WorkflowDetailScreen.kt`, `WorkflowGraph.kt`, `WorkflowTaskSheet.kt`,
`WorkflowSheets.kt`, `WorkflowMenuSheet.kt`, `WorkflowTaskActionSheet.kt`, `domain/WorkflowLogic.kt`), read at
`a468bada`. Texts that the server sends (task state labels, blockers, warnings, refusal reasons) are copied from
the server code (`portal_backend/workflow_scheduling.py`, `workflow_service.py`, `workflow_evidence_service.py`).
Not in this change: making and editing a workflow (the build "Workflows: edit them", task `80ba9c5b`).

Pictures: [`ios-workflows.html`](ios-workflows.html) (open in a browser; add `?board=<id>` to see one board) and
one image per board in [`renders/`](renders/). The rows of an image are the states, the columns are **iPhone
light, iPhone dark, light at the largest text, dark at the largest text** (the largest accessibility text size).
Every state is drawn in all four.

How to read a frame:

- A frame may be scrolled to its subject, so the top of the screen can be out of the picture. The note of the
  state names the subject.
- In a long action sheet the two normal-size frames show the start of the sheet. The two largest-text frames show
  its end, with the Check row and the main button.
- A notice pill floats over the content. When a sheet is open, the notice is drawn in the sheet.
- The Actions part of a task sheet follows the server's action list for that state (`portal_backend/workflow_service.py:659-812`):
  a frame never draws an action as on when the server turns it off, and each reason under "Not available now" is
  one the server sends for that action in that state. The lines under "Not available now" are a sample, not the
  full list, and they keep the server's order. The buttons of other design pages are left out: Withdraw from scope (row 383), outside result and
  Replace missing evidence (row 384). "Edit prerequisites…" (row 382) is named under More; its sheet is on the
  edit and create page.
- A frame that draws a hidden workflow, or the Hide sheet with a passed check, draws a completed or cancelled
  workflow with no open worker turn: the server allows Hide for no other
  (`portal_backend/workflow_service.py:965-972`, `:3736-3750`).

Design language: the app's default **Linear** skin and the parts the iPhone app has today (`LSegmented`, `LChip`,
`LSearchField`, `LCard`, `LButton`, `Banner`, `LEmptyState`, sheets with a navigation bar). No new colours.

## 1. Screen list

<!-- TABLE-1 -->
| Board (image) | Parity rows | What it shows | Android source | States |
|---|---|---|---|---|
| [`list`](renders/list.png) | 332, 335, 336, 337 | Workflows tab: the list, filters, search and owner filter | `ui/screens/WorkflowsTab.kt:137-169` (tab), `:225-272` (filters, search, count line), `:317-368` (card); `domain/WorkflowLogic.kt:23-50` (filters), `:66-107` (labels, mode, round, decision); `ui/screens/WorkspaceScreen.kt:130-140` (bottom bar). iPhone place: `ios/Orcha/Screens/WorkspaceScreen.swift:85-131`. | 7 |
| [`list-states`](renders/list-states.png) | 333, 334, 338 | Workflows tab: loading, empty, no match, stale, older server, no access, offline | `ui/screens/WorkflowsTab.kt:179-212` (support states), `:273-312` (stale, loading, empty, no match, load more); `data/ApiWorkflow.kt:54-107` (error texts); `ui/WorkflowsController.kt:149-174` (which state). | 10 |
| [`hidden`](renders/hidden.png) | 339 | Hidden workflows and Restore | `ui/screens/WorkflowsTab.kt:371-408`; reasons in `domain/WorkflowLogic.kt:181-199`; notices in `ui/WorkflowsController.kt:472, 524`. | 8 |
| [`page`](renders/page.png) | 340, 341 | Workflow page: header, loading, load error, stale, read-only | `ui/screens/WorkflowDetailScreen.kt:109-141` (states), `:203-278` (top row and header), `:168-179` (the four parts); labels in `domain/WorkflowLogic.kt:66-126`. | 7 |
| [`page-tasks`](renders/page-tasks.png) | 342 | Workflow page: Tasks part with the repeat group | `ui/screens/WorkflowDetailScreen.kt:299-409`; bracket rule in `domain/WorkflowLogic.kt:341-365`; status words from the server (`workflow_scheduling.py`, `task_display`). | 5 |
| [`route`](renders/route.png) | 343 | Workflow page: Route part as a list | `ui/screens/WorkflowDetailScreen.kt:416-451`; sentences in `domain/WorkflowLogic.kt:380-398`. | 3 |
| [`review`](renders/review.png) | 345 | Workflow page: Review part (round history) | `ui/screens/WorkflowDetailScreen.kt:458-511`. | 6 |
| [`activity`](renders/activity.png) | 346 | Workflow page: Activity part | `ui/screens/WorkflowDetailScreen.kt:515-563`; paging in `ui/WorkflowsController.kt:370-403`. | 7 |
| [`graph`](renders/graph.png) | 344 | Workflow page: Route part as a read-only graph | `ui/screens/WorkflowGraph.kt:41-154`. | 5 |
| [`task-sheet`](renders/task-sheet.png) | 347 | Workflow task sheet: state, round, actions, prerequisites, acceptance, authority | `ui/screens/WorkflowTaskSheet.kt:67-231`, labels in `domain/WorkflowLogic.kt:287-298` (actions), `:380-388` (route sentences), `:441-446` (owner decision headings). | 12 |
| [`task-evidence`](renders/task-evidence.png) | 348 | Workflow task sheet: saved evidence | `ui/screens/WorkflowTaskSheet.kt:197-221`, card `:262-279`. | 7 |
| [`task-discussion`](renders/task-discussion.png) | 349 | Workflow task sheet: discussion | `ui/screens/WorkflowTaskSheet.kt:282-311`; read and send in `ui/WorkflowsController.kt:478-481`, `:501-505`. | 8 |
| [`task-page`](renders/task-page.png) | 385 | Task page: which workflow the task belongs to | `ui/screens/TaskScreens.kt:326-382` (crumb and section), `:232-276` (menu), `:404-426` (cards that hide); membership line `ui/screens/WorkflowSmallSheets.kt:100-114`; states `ui/WorkflowsController.kt:40-45`. | 12 |
| [`task-controls`](renders/task-controls.png) | 386 | Task page: Open task controls | `ui/screens/TaskScreens.kt:378` (button), `:326-333`, `:346-349` (same action on the crumb and the name); `MainActivity.kt:275-283`, `ui/WorkflowsController.kt:257-261`, `ui/screens/WorkflowDetailScreen.kt:96-99`. | 5 |
| [`workflow-link`](renders/workflow-link.png) | 388 | Workflow link in a message | Today: `domain/InboxLogic.kt:85-91` ("workflows" is not a known section), `:145`, `:183`; chip `ui/components/LinkifiedText.kt:104-108`. iPhone today: `Orcha/Domain/PortalLinks.swift:82-94`, `:161-165`, `Orcha/Domain/ChatPortalLinks.swift:99-121`. | 6 |
| [`action-sheet`](renders/action-sheet.png) | 355 | Action sheet: check, then confirm | `ui/screens/WorkflowSheets.kt:91-195` (layout `:147-186`, second question `:187-195`, hints `:179-184`), sample strings `ui/screens/WorkflowMenuSheet.kt:46`, `:48`, `:205`, `:209`. | 14 |
| [`unclear-save`](renders/unclear-save.png) | 356 | Save notice: saving, unclear, refused | `ui/screens/WorkflowDetailScreen.kt:282-295` (the notice), `:119-120`, `:142` (place on the page and what is frozen), `ui/WorkflowsController.kt:439-461` (the two buttons and Dismiss), `data/WorkflowsRepository.kt:65-82`. | 10 |
| [`action-menu`](renders/action-menu.png) | 361 | Main button and the Workflow actions list | `ui/screens/WorkflowDetailScreen.kt:248-276` (main button, menu, reason line), `domain/WorkflowLogic.kt:231-282` (labels, order, which action is the main button), `:181-197` and `:128-176` (reasons). | 11 |
| [`start`](renders/start.png) | 357 | Review start: choose the prepared tasks to release | `ui/screens/WorkflowMenuSheet.kt:238-265` (content), `:402-412` (tick row), `:45` (description), `:124`, `:207` (messages); impact card `ui/screens/WorkflowImpactCard.kt:23-54`; sheet `ui/screens/WorkflowSheets.kt:91-195`. | 13 |
| [`pause-resume`](renders/pause-resume.png) | 358 | Pause new starts and Resume workflow | `ui/screens/WorkflowMenuSheet.kt:221-222`, `:380` (content), `:46-47` (descriptions), `:116-119` (check); labels `domain/WorkflowLogic.kt:233-234`; sheet `ui/screens/WorkflowSheets.kt:91-195`. | 11 |
| [`cancel`](renders/cancel.png) | 359 | Cancel workflow: reason, what it will do, second question | `ui/screens/WorkflowMenuSheet.kt:267-269` (content), `:48` (description), `:127` (check), `:176`, `:206-209` (confirm rule, hint); second question `ui/screens/WorkflowSheets.kt:187-195`; impact card `ui/screens/WorkflowImpactCard.kt:23-54`; label `domain/WorkflowLogic.kt:242`. | 10 |
| [`hide-restore`](renders/hide-restore.png) | 360 | Hide workflow and Restore workflow | `ui/screens/WorkflowMenuSheet.kt:272-275` (content), `:50`, `:191` (descriptions), `:136-139` (check), `:211-215` (after the save); `ui/WorkflowsController.kt:468-475`, `:519-530` (notice and its Restore); `ui/screens/WorkflowsTab.kt:88-99` (notice), `:380-405` (hidden list); reasons `domain/WorkflowLogic.kt:197`, `:258-262`. | 12 |
| [`task-prepare`](renders/task-prepare.png) | 362 | Task action: Prepare task | `ui/screens/WorkflowTaskActionSheet.kt:41` (description), `:156-159` (fields), `:203-221` (agent list), shared sheet `ui/screens/WorkflowSheets.kt:91`, label `domain/WorkflowLogic.kt:287`. | 10 |
| [`task-hold`](renders/task-hold.png) | 363 | Task actions: Put on hold and Release holds | `ui/screens/WorkflowTaskActionSheet.kt:42-43` (descriptions), `:164-174` (Release holds), `:198` (Reason), `:80-81, :101, :116-117` (holds, check, button rule); impact card `ui/screens/WorkflowImpactCard.kt:23-54`; labels `domain/WorkflowLogic.kt:289-290`. | 17 |
| [`task-stop`](renders/task-stop.png) | 364 | Task actions: Stop this task, Send stop again, Release lost worker | `ui/screens/WorkflowTaskActionSheet.kt:45, :47, :52` (descriptions), `:184-197` (Release lost worker), `:198` (Reason), `:115, :124` (button rules); second question `ui/screens/WorkflowSheets.kt:187-195`; labels `domain/WorkflowLogic.kt:291-293`. | 20 |
| [`task-retry`](renders/task-retry.png) | 365 | Task action: Retry task (or Let worker start) | `ui/screens/WorkflowTaskActionSheet.kt:46` (description), `:160-163` (fields), `:203-221` (agent list), `:123` (button rule); labels `domain/WorkflowLogic.kt:288, :310-311`. | 13 |
| [`home-decision`](renders/home-decision.png) | 371 | Home: the Needs you row for an owner decision | `ui/screens/WorkspaceHomeTab.kt:158-184` (row at `:178`), text in `domain/WorkflowLogic.kt:458-475`, order in `domain/NeedsYouRows.kt:52-61`, who gets a row in `ui/screens/WorkspaceScreen.kt:82-85`. | 5 |
| [`review-outcome`](renders/review-outcome.png) | 372 | Record review outcome, with correction and follow-up tasks | `ui/screens/WorkflowReviewRoundSheet.kt:47-168`; shared sheet `ui/screens/WorkflowSheets.kt:91`; entry button `ui/screens/WorkflowDetailScreen.kt:471-473`. | 11 |
| [`resolve-findings`](renders/resolve-findings.png) | 373 | Resolve findings by owner decision | `ui/screens/WorkflowSmallSheets.kt:56-80`; round card button and saved line `ui/screens/WorkflowDetailScreen.kt:500-507`. | 10 |
| [`finish`](renders/finish.png) | 374 | Finish checklist and finish | `ui/screens/WorkflowMenuSheet.kt:544-584` (checklist), `:113-214` (the sheet), check result `:131`; main button `ui/screens/WorkflowDetailScreen.kt:251`. | 9 |
| [`accept`](renders/accept.png) | 375 | Accept objective and accept goal | `ui/screens/WorkflowAcceptanceSheet.kt:45-151`; opened from `ui/screens/WorkflowMenuSheet.kt:72-73`. | 11 |
| [`input-strip`](renders/input-strip.png) | 366 | Workflow page: owner bar and the "need your input" strip | `ui/screens/WorkflowInputStrip.kt:28-100`; placed by `ui/screens/WorkflowDetailScreen.kt:143-167` (owner bar `:143-154`, strip `:155-167`); owner bar text in `domain/WorkflowLogic.kt:458-475`. | 7 |
| [`plan-approval`](renders/plan-approval.png) | 367 | Plan approval, opened from a workflow | `ui/screens/WorkflowSmallSheets.kt:27-53` opens `PlanApprovalSheet` (`ui/screens/WorkspaceApprovalSheets.kt:66-116`); notices in `ui/WorkflowsController.kt:507-514`. iPhone sheet today: `ios/Orcha/Screens/ApprovalSheets.swift:5-88`. | 9 |
| [`result-review`](renders/result-review.png) | 368, 369 | Review result: accept, request changes, or report a step outcome | `ui/screens/WorkflowResultReviewSheet.kt:46-198` (decision rules `:85-105`, outcome part `:152-174`, preview `:189-197`) in the shared sheet `ui/screens/WorkflowSheets.kt:91-195`; set card `ui/screens/WorkflowTaskSheet.kt:262-279`; route sentences `domain/WorkflowLogic.kt:380-388`. | 19 |
| [`owner-decision`](renders/owner-decision.png) | 370 | Owner decision when a loop stops | `ui/screens/WorkflowDecisionSheet.kt:44-191` in the shared sheet `ui/screens/WorkflowSheets.kt:91-195`; titles, options and checks in `domain/WorkflowLogic.kt:434-453`, `:478-494`; agent list `ui/screens/WorkflowTaskActionSheet.kt:204-221`. | 13 |
<!-- /TABLE-1 -->

Each row of the table, and the boards that draw it:

<!-- TABLE-COVER -->
| Row | Boards |
|---|---|
| 332 | `list` |
| 333 | `list-states` |
| 334 | `list-states` |
| 335 | `list` |
| 336 | `list` |
| 337 | `list` |
| 338 | `list-states` |
| 339 | `hidden` |
| 340 | `page` |
| 341 | `page` |
| 342 | `page-tasks` |
| 343 | `route` |
| 344 | `graph` |
| 345 | `review` |
| 346 | `activity` |
| 347 | `task-sheet` |
| 348 | `task-evidence` |
| 349 | `task-discussion` |
| 355 | `action-sheet` |
| 356 | `unclear-save` |
| 357 | `start` |
| 358 | `pause-resume` |
| 359 | `cancel` |
| 360 | `hide-restore` |
| 361 | `action-menu` |
| 362 | `task-prepare` |
| 363 | `task-hold` |
| 364 | `task-stop` |
| 365 | `task-retry` |
| 366 | `input-strip` |
| 367 | `plan-approval` |
| 368 | `result-review` |
| 369 | `result-review` |
| 370 | `owner-decision` |
| 371 | `home-decision` |
| 372 | `review-outcome` |
| 373 | `resolve-findings` |
| 374 | `finish` |
| 375 | `accept` |
| 385 | `task-page` |
| 386 | `task-controls` |
| 388 | `workflow-link` |
<!-- /TABLE-COVER -->

## 2. Flows

```
Tab bar: Home · Workflows · Requests · Agents · Search      (Workflows takes the place of Tasks)
Workflows tab ─ two parts: Workflows | Tasks                (Tasks = the task list of today)
 ├─ Workflows list: filter chips, search, owner filter, pull to refresh
 │    ├─ card ─► workflow page
 │    ├─ Hidden workflows ─► hidden list ─► Restore
 │    └─ plus button ─► New workflow (task 80ba9c5b)
 └─ workflow page: header, main button, More ─► Workflow actions (sheet with the server's reasons)
      ├─ banners: stale + Retry · read-only reason · save notice · owner decision · needs your input
      ├─ Tasks ─► task row ─► workflow task sheet
      │     State · Actions · Prerequisites · Acceptance record · Saved evidence · Discussion
      │     └─ a task action ─► check-then-confirm sheet ─► back on the task sheet + notice
      ├─ Route ─► List | Graph (read-only) ─► a card or a node opens the task sheet
      ├─ Review ─► rounds ─► Record review outcome · Resolve findings by owner decision
      └─ Activity
Every action: sheet ─► Check ─► confirm (a danger action asks a second time) ─► Saving ─► notice
      no reply ─► "Check saved result" or "Retry same request" (the sheet stays open until it is clear)
Needs your input (strip on the workflow page) ─► plan approval · finished work review · owner decision
Home ─► Needs you ─► owner decision row ─► workflow page (not the decision sheet)
Task page of a workflow task ─► section Workflow ─► Open task controls ─► workflow page + task sheet
Workflow link in a message ─► chip ─► workflow page (new on both apps, row 388)
```

## 3. Rules (the same as Android unless section 6 lists a difference)

1. **The server decides what is allowed.** Each action is on only when the server lists it as allowed for this
   person now. An action that is off shows the server's reason in words. The app never hides the reason.
2. **State words come from the server.** Task state labels, blockers, warnings and refusal reasons are shown as
   the server sends them. The frames use real texts from the server code; names, ids and titles are samples.
3. **Check, then confirm.** An action sheet first checks the action against the newest workflow data. The confirm
   button is on only after a check that passed for the values now in the sheet.
4. **A danger action asks a second time** (Cancel workflow, Stop this task, Release lost worker).
5. **One save at a time.** While a save runs or is unclear, every other change is off, with the reason "Wait for
   the current save to finish." An unclear save never sends a second, different request: "Retry same request"
   sends the same one again.
6. **Stale data is said.** When the laptop cannot be reached after data was shown, the data stays, a warn banner
   says so with Retry, and every button that changes something is off. Reading still works.
7. **Not the owner, hidden workflow, paused project:** the screens show the same data; the actions are off with
   the server's reason. The main button Finish checklist stays on and has no reason line (section 7, fault 7).
8. **The same for iPhone and Android:** states, wording, order of the parts of each screen, and what each tap does.

## 4. Words

Every word in the frames is the Android word, with these exceptions:

| Where | iPhone word | Why |
|---|---|---|
| Bar of a sheet | "Done" (task sheet, Workflow actions), "Close" (action sheets) | Android has a Close icon or a Close button. "Close" is the Android word; "Done" is the iPhone word for a sheet that only shows data |
| Workflow link chip (row 388) | "Open workflow · {title}", "Open workflow {first 8 characters of the id}", "Open Workflows" | New on both apps. Follows the task chip "Open task · {title}". Android must use the same words |
| Task page, verification card | "See full review", "Reject…", "Accept" | The card the iPhone app has today. It only shows for a task that is in no workflow |

## 5. States on every board

"see board notes" = the board has no such state; the Notes line over the board says why.

<!-- TABLE-5 -->
| Board | Loading | Empty | Error | Offline | Read-only | Other states |
|---|---|---|---|---|---|---|
| `list` | see board notes | see board notes | see board notes | see board notes | see board notes | content; owner decision tag: three texts; all: group headers; search; owner filter; more pages; tasks part |
| `list-states` | loading: support check; loading: first page | empty | error: older server; error: no access | stale: refresh failed; stale: tap on New workflow; offline: cannot reach | read-only: paused project | no match |
| `hidden` | loading | empty | see board notes | offline | read-only: restore refused | content; restore is sent; restored; after a hide |
| `page` | loading | see board notes | error: cannot load | offline and stale | read-only: not the owner; read-only: no paired person | content; goal open |
| `page-tasks` | see board notes | empty | see board notes | offline and stale | see board notes | content; before the first round; warning, withdrawn, not selected |
| `route` | see board notes | empty: no tasks | see board notes | offline and stale | see board notes | content |
| `review` | see board notes | empty | see board notes | offline and stale | read-only | content; open findings; limit reached |
| `activity` | loading: the earlier page; loading | empty | error: nothing loaded | offline: rows kept | read-only | content |
| `graph` | see board notes | empty: no tasks | see board notes | offline and stale | see board notes | content; zoomed out; node selected |
| `task-sheet` | see board notes | empty: no actions | error: task removed | offline and stale: buttons off | read-only: hidden workflow | content; more actions; prerequisites and acceptance; waiting and on hold; stop not confirmed; warning: worker released; owner decision: owner; owner decision: not the owner |
| `task-evidence` | loading | empty | error and offline | error and offline | see board notes | content; missing set; pending set; more sets |
| `task-discussion` | loading | empty | error: send failed; error and offline: thread not read | error and offline: thread not read | read-only: no paired person | content; draft typed; sending |
| `task-page` | loading: checking | empty: task in no workflow | error: check failed | offline and stale | see board notes | content; waiting, with blockers; warning and release time; accepted; accepted an earlier revision; task not found in the workflow; menu: task in a workflow; menu: task in no workflow |
| `task-controls` | loading and error: on the workflow page | see board notes | loading and error: on the workflow page | offline and stale: still on | see board notes | content; after the tap; not drawn: workflow not known |
| `workflow-link` | loading | empty: older Orcha on the laptop | error and offline | error and offline | see board notes | content; after the tap; link to a task of the workflow |
| `action-sheet` | loading: checking | see board notes | error: check refused; error: save refused | offline: check cannot reach the laptop; stale: workflow data is old | read-only: the action is off in the list | not checked yet; check passed; required field missing; saving; saved; unclear save; danger: second question; still saving notice |
| `unclear-save` | loading: saving, in the sheet | see board notes | error: refused, in the sheet; error: no person chosen; error: refused, on the workflow page | offline: stale page with an unclear save | see board notes | unclear: in the sheet; checking the saved result; no saved result yet; saved; unclear: on the workflow page |
| `action-menu` | see board notes | see board notes | error: reason not known | offline and stale | read-only: not the owner; read-only: no person chosen; read-only: hidden workflow | main button on the page; content: active workflow, owner; content: end of the list; main button is Review start; main button is Resume workflow; frozen: a save is in progress |
| `start` | loading: the check runs | see board notes | error: no task can start; error: no task can start, the banner; error: check failed; error: save refused | offline and stale | read-only: not allowed | content; checked: some tasks cannot start; what this action will do; selection changed; checked: ready to confirm; saved |
| `pause-resume` | loading: the check runs | see board notes | error: no longer possible; error: check failed; error: save refused | offline and stale | read-only: not the owner | content: pause; content: resume; checked: ready to confirm; saved: paused; saved: resumed |
| `cancel` | loading: the check runs | see board notes | error: check failed; error: save refused | offline and stale | read-only: not the owner | content; checked: reason missing; checked: ready to confirm; second question; saved |
| `hide-restore` | loading: the check runs | see board notes | error: cannot hide now; error: check failed; error: save refused | offline and stale | read-only: server cannot hide | content: hide; checked: ready to confirm; saved: hidden; restored from the notice; content: restore; saved: restored |
| `task-prepare` | loading: check runs | see board notes | error: check refused; error: save refused | offline: stale data | read-only: not allowed | opens from; content; check passed; field missing; saved |
| `task-hold` | put on hold: loading; release holds: loading | empty: no hold to release | put on hold: error; error: save refused | offline: stale data | read-only: not allowed | opens from; put on hold: content; put on hold: check passed; put on hold: reason missing; put on hold: saved; release holds: content; release holds: check passed; release holds: refused in the card; release holds: ticks changed; release holds: saved |
| `task-stop` | stop: loading | see board notes | stop: error; send stop again: error; error: save refused | offline: stale data | read-only: not allowed | stop: content; stop: check passed; stop: second question; stop: reason missing; stop: saved; send stop again: content; send stop again: saved; release lost worker: opens from; release lost worker: content; release lost worker: ready; release lost worker: second question; release lost worker: not yet, with a time; release lost worker: not yet, no time; release lost worker: saved |
| `task-retry` | loading: check runs | see board notes | error: check refused; error: save refused | offline: stale data | read-only: not allowed | opens from; content; check passed; reassigned; no assignee; reason missing; let worker start; saved |
| `home-decision` | see board notes | empty | see board notes | see board notes | read-only: not the owner | content; other reasons; after a tap |
| `review-outcome` | loading: saved evidence | empty: no saved evidence | error: check refused | offline | read-only | content; evidence and outcome; new review sequence; with two new tasks; new tasks not complete; saved |
| `resolve-findings` | loading: checking | see board notes | error: check refused; error: save refused | offline | read-only | entry: round card; content; reason missing; ready; saved |
| `finish` | loading: checking | empty | error: can not finish; error: check not read | offline | read-only: can not accept | content; can finish; saved |
| `accept` | see board notes | empty | error: evidence missing or changed; error: check refused | offline | read-only | content; ready; accept goal; fields missing; evidence unavailable; saved |
| `input-strip` | see board notes | empty; empty: last item done while open | see board notes | offline and stale | read-only: not the owner | content; list open; list open: one item |
| `plan-approval` | see board notes | empty: no plan text | error: not sent; error: task not loaded | see board notes | read-only: viewer | content; request changes: nothing written; request changes: written; sending; saved |
| `result-review` | 368 loading | 368 empty: no saved evidence | 368 error: evidence not read; error: check failed | offline and stale | read-only: may not accept; 369 read-only: cannot report | 368 content: not checked; 368 checked: tick missing; 368 ready to accept; 368 request changes: note missing; 368 request changes: second question; 368 evidence still saving; 368 evidence missing; 369 outcome: nothing chosen; 369 outcome and findings: not reviewed; 369 preview: ready to report; 369 preview: round limit; saved |
| `owner-decision` | loading: reading the round | see board notes | error: save refused | offline and stale | read-only: not the owner | limit reached: allow more rounds; limit reached: more rounds control; limit reached: reassign, nobody chosen; stalled: two rounds; stalled: note needed; no outcome: choose the outcome; step asks the owner; stop the loop: second question; saved |
<!-- /TABLE-5 -->

## 6. Differences between iPhone and Android

Behaviour and wording are the same. These are the places where the iPhone looks or moves in another way.

| # | Topic | Android | iPhone (this design) | Why |
|---|---|---|---|---|
| 1 | Place of Workflows | A tab "Workflows" with two parts, Workflows and Tasks | The same. It takes the place of the Tasks tab of today (Home, Workflows, Requests, Agents, Search) | Kedar approved the Android way |
| 2 | Workflows / Tasks switch | Material tab row | Pill row (`LSegmented`), as the other iPhone switches | iPhone part that exists |
| 3 | New workflow, new task | Floating button with a label | Plus button in the top bar ("New workflow" on Workflows, "Create task" on Tasks, as today) | iPhone has no floating button |
| 4 | Stale list and stale task rows | Cards at 60%, task rows at 55% | Not dimmed. The warn banner with Retry says it | Dimmed text is under 4.5:1 (about 2.9:1) |
| 5 | Lines of tags | One line that scrolls sideways | Tags wrap to more lines | Nothing is hidden at the largest text |
| 6 | Notices | Snackbar | Pill over the tab bar; the hide notice has Restore and a close button | iPhone has no snackbar. A VoiceOver user needs the close button |
| 7 | Owner filter | Dropdown menu | Pull-down menu, same items | iPhone control |
| 8 | Hidden workflows | The list changes in place, with its own back arrow "Back to workflows" | A pushed screen with the normal back button | iPhone navigation |
| 9 | Refresh of the workflow page | Refresh icon in the bar | Pull to refresh | iPhone pattern; the list does the same on both |
| 10 | More workflow actions | Dropdown menu next to the main button | Button in the navigation bar; it opens a sheet "Workflow actions" with a list. So the main button is full width | A system menu dims the reason of a row that is off under 4.5:1 and cuts it at the largest text |
| 11 | A row that is off in that list | Label in normal colour, reason muted, row dimmed by the system | Label muted, reason in second-level text (7.6:1) | The reason must be readable |
| 12 | Task sheet bar | Two icons in the title row: Open task page, Close | Open task page on the left, "Done" on the right; a swipe down also closes it | iPhone sheet |
| 13 | Action sheet | Title as a headline in the sheet; Close button left of the confirm button | Title and Close in the bar of the sheet; the confirm button is full width | iPhone sheet |
| 14 | Second question of a danger action | Material dialog | iPhone alert: Keep, then the action in red; one button per line at the largest text. Same words | System part |
| 15 | "Still saving — keep this sheet open." | Shows on the system Back button | Shows when the person tries to swipe the sheet down | iPhone has no Back button |
| 16 | After a task action is saved | Snackbar on the tab, under the task sheet | The notice shows over the task sheet | The task sheet covers the tab bar on iPhone |
| 17 | After Hide | The page closes in place | The page goes back to the list with the normal animation | iPhone navigation |
| 18 | Tick rows and radio rows in sheets | Material rows | Rows in a bordered list; the whole row is the tap target | iPhone list |
| 19 | Impact card at the largest text | Title and result tag on one line | The tag goes under the title | Nothing is cut |
| 20 | Route graph text | 11sp and 9sp, follows the font scale | 12 pt and 11 pt, does not follow the text size setting; pinch to zoom (0.4 to 3) makes it larger, and the List view has the same data as text | A graph that grows with the text no longer fits the panel |
| 21 | Task page menu of a workflow task | "Refresh", "Make recurring…" | "Open full thread", "Make recurring…" (pull to refresh, as today) | The iPhone menu of today has no Refresh |
| 22 | Open task controls | Closes the task page and shows the workflow | Shows the Workflows tab with the workflow and the task sheet; the task page stays in the tab where it was opened | Each iPhone tab keeps its own stack |
| 23 | Task page order | Workflow, then Task authority, before the description | Workflow under the header; the other sections keep the iPhone order of today | Not part of these rows |
| 24 | Selected task in the route graph | The tasks that are not linked to it are drawn at 35% | The selected task has a thick accent outline, its linked tasks a thin one, the other tasks lose their fill. No text is dimmed | Text at 35% is under 4.5:1 (same reason as difference 4) |
| 25 | Warning tag in a task row | One line, cut with "…" | The tag wraps; the whole warning shows | Same as difference 5 |
| 26 | Plan approval sheet (row 367) | Its own sheet: header "Plan approval", button "Send back with changes", line "… on the next wake — required.", a label over the field, buttons at the end of the content | The plan approval sheet the iPhone has today: bar title "Review plan" with "Done", header "Plan approval · {short id}", button "Send back", line "… on the next wake. Required.", the prompt "What should change?" inside the field, buttons pinned at the foot | The iPhone sheet exists and people use it (table: "Partly"). The workflow path opens the same sheet |
| 27 | Plan approval for a viewer | No read-only state | The line "Your role in this project is viewer — it's read-only." with the buttons off | The iPhone rule of today for every write |
| 28 | Review and decision sheets with a long title | Title in the sheet, Close at the foot | Close in the bar; the title is the heading in the sheet | The title does not fit the bar |
| 29 | Cards and strip rows | Surface fill, no border | The 1 px border of the iPhone card | iPhone card that exists |
| 30 | Notice after Accept objective and Accept goal (row 375) | Snackbar | A line at the top of the Finish checklist sheet | The sheet covers the page, so a pill over the tab bar is not visible |
| 31 | A button, link or tag that is off | The label is drawn at 45% (`ui/components/Linear.kt:353-360`) | Button: muted label on a second-level fill with a dashed border. Link: the same link in grey. Goal state tag: the neutral tag, without its warn colour. The text stays at 4.5:1 or more | A label at 45% is under 4.5:1 |
| 32 | Moving the route graph | The panel can become empty | One task box always stays in view | A person cannot lose the graph |
| 33 | Lost-worker time | The clock time of the server text, which is UTC, with no mark (`WorkflowDetailScreen.kt`, `shortTime`) | The time of the phone | The Android time is a fault (GitHub issue 512) |
| 34 | Withdrawn task row | Drawn at 55% (`WorkflowDetailScreen.kt`, `alpha`) | Not dimmed; the words "Withdrawn by" say it | Text at 55% is hard to read |
| 35 | Length of the texts in a task row | Title and status line: 2 lines each, at every text size (`WorkflowDetailScreen.kt:394`) | Title: 2 lines, no limit at the accessibility text sizes. Status line: never cut (`WorkflowPageView.swift:159-160`) | The title is the name of the row, and the end of the status line says why the task waits |
| 36 | The line "Only this workflow's owner can make these changes." | Does not show to a person who can write in the project (`WorkflowDetailScreen.kt:139`) | Shows to each person who is not the owner (`WorkflowUx+Page.swift:13`) | The missing line on Android is a fault (GitHub issue 512) |

## 7. Faults that both apps have today

The design keeps these the same as Android, as the task asks. Each one needs one fix on both apps.

| # | Where | Fault |
|---|---|---|
| 1 | Discussion in the task sheet (row 349) | A thread that cannot be read stays on "Loading the thread…". No error words, no retry |
| 2 | Discussion without a paired person (row 349) | The field and Send are not there, with no reason |
| 3 | Saved evidence (row 348) | The reason of a missing set is a server code (`required_evidence_unavailable`, `evidence_missing`), shown as it is |
| 4 | Saved evidence (row 348) | "Load earlier evidence" that fails shows nothing |
| 5 | Unclear save (row 356) | After "Saved" from Check saved result the action sheet stays open with its confirm button on (the same request cannot save twice) |
| 6 | Owner decision (row 370) | A round that cannot be read leaves "Reading the round…" with no error words |
| 7 | Main button of the workflow page (row 361) | The code has a reason line under the main button (`ui/screens/WorkflowDetailScreen.kt:248-251`), but it is dead code on Android (`domain/WorkflowLogic.kt:266-269`) and can never show: the main button is the first of Review start and Resume workflow that is on, else Finish checklist, and Finish checklist has no reason. The design does not draw the line. A person who cannot change the workflow sees Finish checklist on |
| 8 | Task row on the workflow page (row 342) | The line under the title has five parts (`ui/screens/WorkflowDetailScreen.kt:372-378`): the state label, the round, the first thing that blocks the task, the lost-worker time ("Release lost worker becomes available at 14:05", `:376`), and who withdrew the task. Two cases say the same thing twice. (a) The label and the blocker say the same thing (`:375`): "Waiting for Review the API · Waiting for Review the API." (b) A withdrawn task: the server label names the person and the reason (`portal_backend/workflow_scheduling.py:378-381`) and the row adds the person again (`:377`): "Withdrawn by Kedar: Not needed for this release · Withdrawn by Kedar" (board `page-tasks`, state "warning, withdrawn, not selected"). The design draws both as Android does |
| 9 | Workflow actions list with stale data (row 361) | With stale data and no save in progress, each row of the list is off with "Wait for the current save to finish." (`ui/screens/WorkflowDetailScreen.kt:120` and `:259`: stale data and a running save use the same sentence). The person waits for a save that does not exist; the true step is Retry on the stale banner. The design draws the Android sentence as it is (board `action-menu`, state "frozen: a save is in progress") |
| 10 | Lost-worker time in the task sheet (rows 347, 364) | The line "Release lost worker becomes available at 14:05." shows each time the server sends a time (`ui/screens/WorkflowTaskSheet.kt:129`); the server sends it for a task that is stopping and for a worker that ended with no confirmed stop, and still sends it after the time is over (`portal_backend/workflow_scheduling.py:60-69`, `:409`, `:449`). When the state is "Worker ended, stop not confirmed - release available" and the Release lost worker… button is on, the line still says "becomes available" with a time in the past. The design draws the line as Android does (board `task-stop`, state "release lost worker: opens from") |
| 11 | Workflow actions list: Hide workflow… on a workflow that has not ended (row 361) | The server allows Hide only for a completed or cancelled workflow (`portal_backend/workflow_service.py:481-483`, `:965-968`); for each other workflow its code is `workflow_not_finished`. The app has no sentence for this code (`domain/WorkflowLogic.kt:128-176`), so the row is off with the general sentence "This action is not available in the current state. Refresh to check for changes." (`domain/WorkflowLogic.kt:193`). A refresh does not help: the person must finish or cancel the workflow first. The design draws the Android sentence as it is (board `action-menu`, states "content: active workflow, owner" and "content: end of the list") |
| 12 | Workflow actions list: Pause new starts before the start (row 361) | For a workflow that has not started, the server turns Pause off with the code `workflow_not_started` (`portal_backend/workflow_service.py:928`). The app shows "Start the workflow before adding work as a participant." for this code (`domain/WorkflowLogic.kt:142`). The sentence is about adding work, not about a pause. The design draws the Android sentence as it is (board `action-menu`, state "main button is Review start") |
| 13 | Restore workflow sheet after the check (row 360) | The check of a hidden workflow always holds the line "This workflow is already hidden." (`portal_backend/workflow_service.py:3732-3735`), also when it says that Restore is possible (`:3760`). The app draws one bullet line for each line of the check, the same for Hide and for Restore (`ui/screens/WorkflowMenuSheet.kt:272-275`). The Restore sheet shows "• This workflow is already hidden." as a thing that blocks the action, while Restore workflow is on (`ui/screens/WorkflowMenuSheet.kt:178`). The design draws the line as Android does (board `hide-restore`, state "content: restore") |

## 8. New API asks

None. Every screen uses routes that exist in `/openapi.json` today. The routes are on each board, in the API line.
Row 388 (workflow link) needs no route: it is link handling in the two apps.

## 9. Notes for Ethan (iPhone build)

1. Build order: the list and the page (read), the task sheet, the shared action sheet, then each action, then
   the review and decide sheets. The shared action sheet (board `action-sheet`) and the save notice (board
   `unclear-save`) are one component each: every action uses them.
2. Take every state label, blocker, warning and reason from the server answer. Do not write a table of them in the app.
3. The app's own sentences are in `domain/WorkflowLogic.kt` on Android: `:112-126` (`writeReason`: why a person
   cannot change workflows), `:128-176` (`ACTION_MESSAGES`), and `:178-199` (`GENERIC_UNAVAILABLE`, "Choose a
   current human member of this project to make this change." and "Restore this hidden workflow before making
   changes."). Use the same sentences, word for word.
4. One idempotency key for each open action sheet, used again for each retry (Android: `"android-" + UUID`; iPhone: `"ios-" + UUID`).
5. An action sheet must refuse to close while a save runs or is unclear (`interactiveDismissDisabled`), and show
   "Still saving — keep this sheet open." on a swipe-down try.
6. The task page hides Reassign…, Close task… and the verification card while the membership check runs, when it
   failed, and for a task in a workflow (board `task-page`).
7. The route graph is read-only: pan, pinch (0.4 to 3), tap on a node. No legend, as on Android.
8. Plan approval (board `plan-approval`) is the sheet of today (`ApprovalSheets.swift`), opened also from the
   workflow strip. Two changes to it, to match Android: while the answer is sent, both buttons are off (today
   "Request changes…" stays on); a send that fails shows a danger banner in the sheet (today the error shows on
   the screen behind the sheet).
9. A task that is in a workflow never opens the verify sheet of today: its finished work review is the sheet of
   board `result-review`.
10. A notice that comes while a sheet is open is drawn in the sheet, not behind it (differences 16 and 30).

## 10. Accessibility

- Every button, chip, row and link is 44 pt or more in both directions.
- Text contrast in the Linear skin: text 16.9:1 light and 15.7:1 dark; second-level text 7.6:1 and 8.9:1; muted
  text 5.3:1 and 5.6:1. No dimmed text (difference 4).
- A colour never stands alone: each status glyph, dot and tag has a word next to it.
- The largest text size: buttons go one per line, tags and chips wrap, lists scroll. A frame at the largest text
  shows the part of the screen that the state is about; the rest is reached by a scroll.
- VoiceOver: each card and row is one element with its state in words; a button that is off says "dimmed" and
  its reason is the next element; a notice is read when it shows.
- The route graph has a text twin: the List view has the same tasks, order and routes.
- The iPhone alert, the pull-down menu and the tab bar are drawn by iOS with the system's colours and sizes. The
  red of a danger button in an alert or a menu is the iOS red (3.55:1 on white at the normal text size, 6 frames);
  the app cannot change it. The setting Increase Contrast of iOS makes it darker. The tab bar labels are 10.5 pt,
  as in the app today.
- The route graph is a picture that pans and zooms: a task at the edge of the panel is cut until the person pans,
  and tasks are under 44 pt when zoomed out. The List view next to it has every task as a 44 pt row.
- The title in a navigation bar is cut with "…" when it is long (iOS does this); the full title is the first
  line of the page.

## 11. Self-check before hand-off

The page has 343 state rows on 35 boards. 340 of them were looked at picture by picture (8 helper passes); each
state was compared with its note. The 3 states added after that pass (`activity` "loading: the earlier page",
`task-evidence` "pending set", `list` "owner decision tag: three texts") and each state changed by a fix were
looked at again by Dana.

Fault kinds looked for: cut text, overlap, wrong layout, a note that differs from the picture, a wrong off or on
form, dark-mode faults, stub text. No stub text and no dark-mode fault was found.

The faults found were fixed:

- Main button rule: Finish checklist is on for a person who cannot change the workflow; no reason line is drawn.
- Accepted notice: "Objective accepted." is a line at the top of the Finish checklist sheet (difference 30).
- Counts of the sample story made equal: the workflow has 4 tasks, 1 accepted.
- Empty state: the tile has its icon.
- Chip counts read 0 while nothing is loaded.
- Alert buttons stack when a label is long.
- Largest-text frames of long sheets scroll to the main button.
- Pill row at the largest text: the selected pill is not cut.
- Notes made equal to the pictures.
- Round cards agree with the round count (board `review`); the off form of "Resolve findings by owner decision…"
  is the same link in grey.
- The filter chips count one fewer after a hide (board `hidden`).
- A hidden workflow in a frame is a completed or cancelled one with no open worker turn, as the server allows
  (boards `hidden`, `hide-restore`, `task-sheet`, `action-menu`); the list after a hide has the filter Completed.
- The Restore sheet after the check draws the server's line "This workflow is already hidden.", as Android
  does (board `hide-restore`; section 7, fault 13).
- A prepared task with no hold has the label "Waiting for …" that the server sends (boards `task-sheet`,
  `task-prepare`, `task-hold`).
- The card "What this action will do" lists only the ticked tasks of the last check (board `start`).
- An off control keeps readable text: no control is dimmed below 4.5:1.
- After the row check of the lead: the owner decision tag of a card is drawn with its three texts (board
  `list`); the loading picture of a workflow that opens from a task or from a link has the bar title only, as
  board `page` (boards `task-controls`, `workflow-link`).

Audit tool result at the final commit (`audit.py`, every frame of the 35 boards, no page error): 2914 notes, all of
kinds that section 10 accepts. tiny 2240: the five tab bar labels at 10.5 px (system tab bar). fold 288 and
scrollcut 74: lists and pill rows that scroll. ellipsis 232: bar titles cut with "…". textcut 50 and tap 24: the
route graph (pan and zoom). contrast 6: the red danger button of the system alert and menu in light mode
(3.55:1, system colour).
