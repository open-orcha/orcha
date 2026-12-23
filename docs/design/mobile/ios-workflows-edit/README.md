# iPhone Workflows: create and edit — UX design (15 parity rows)

Status: design for Kedar's approval. Ethan builds from it only after Kedar approves. No app code is in this change.
Scope: 15 rows of the Android and iPhone parity table (task `03c9de6f`): rows 350 to 354 (make a workflow) and
376 to 384 and 387 (change a workflow and its tasks). They are the "New workflow" screen (goal, steps, repeat
group, review and save, keep or discard the draft), the workflow sheets Workflow settings, Edit objective,
Transfer ownership, Add new tasks, Add existing tasks and Move or remove tasks, the task sheets Edit
prerequisites, Withdraw from scope and outside result, and the sheet Workflow membership of a task that is in no
workflow.
Source of the behaviour and the words: the Android app (`android/app/src/main/java/io/openorcha/mobile/`:
`ui/screens/WorkflowCreateScreen.kt`, `ui/WorkflowCreateDraft.kt`, `ui/screens/WorkflowMenuSheet.kt`,
`WorkflowAddTasksSheet.kt`, `WorkflowTaskActionSheet.kt`, `WorkflowSmallSheets.kt`, `domain/WorkflowLogic.kt`,
`ui/WorkflowsController.kt`, `data/WorkflowsRepository.kt`). Texts that the server sends (refusal reasons,
blockers) are copied from the server code (`portal_backend/workflow_service.py`, `workflow_graph.py`,
`workflow_routes.py`).
The list, the workflow page, the task sheet, the shared action sheet and the save notice are on the page
[`../ios-workflows/`](../ios-workflows/README.md) (merged). This page uses them as they are.

Pictures: [`ios-workflows-edit.html`](ios-workflows-edit.html) (open in a browser; add `?board=<id>` to see one
board) and one image per board in [`renders/`](renders/). The rows of an image are the states, the columns are
**iPhone light, iPhone dark, light at the largest text, dark at the largest text** (the largest accessibility
text size). Every state is drawn in all four.

How to read a frame:

- A frame may be scrolled to its subject, so the top of the screen can be out of the picture. The note of the
  state names the subject.
- In a long sheet the two normal-size frames show the start of the sheet. The two largest-text frames show its
  end, with the Check row and the main button. A state about the answer of a check, or about a notice, is
  scrolled to that part in all four frames.
- Task sheet: a frame never draws an action as on when the server turns it off. Each reason under "Not available
  now" is one the server sends for that action in that state. The lines under "Not available now" are a sample,
  not the full list, and they keep the server's order. The other task actions are on the merged page (boards
  `task-sheet`, `task-controls`).
- Old workflow data: the rows of the Workflow actions list are off (merged page, board `action-menu`). A sheet
  that is open shows the hint "Refresh the workflow before making changes." and its main button is off (merged
  page, board `action-sheet`; on this page the state "stale: the workflow must be read again" of the four task
  boards).
- A notice pill floats over the content. On the New workflow screen it sits over the bottom bar.
- Each label, line, blocker and error text is the Android string or the server's sentence. A sample error is one
  that the server sends in a state the phone can reach.
- The sample draft is "Dark mode for the task page" with four steps. On the boards `create-steps` and
  `create-review` it has no repeat group; the board `create-repeat` adds one.

Design language: the app's default **Linear** skin and the parts the iPhone app has today (`LSegmented`, `LChip`,
`LSearchField`, `LCard`, `LButton`, `Banner`, `LEmptyState`, sheets with a navigation bar). No new colours.

## 1. Screen list

<!-- TABLE-1 -->
| Board (image) | Parity rows | What it shows | Android source | States |
|---|---|---|---|---|
| [`create-goal`](renders/create-goal.png) | 350 | New workflow, page 1: name, goal, how work runs, objectives | `ui/screens/WorkflowCreateScreen.kt:84-104` (back, page line, draft line), `:116-126` (bottom row), `:182-210` (goal page); `ui/WorkflowCreateDraft.kt:50-58` (start values), `:109` (when Next is on). | 5 |
| [`create-steps`](renders/create-steps.png) | 351 | New workflow, page 2: the steps | `ui/screens/WorkflowCreateScreen.kt:213-224` (page), `:227-300` (step card), `:303-333` (what happens next), `:55-63` (outcome and destination names), `:431-442` (cycle check); `ui/screens/WorkflowTaskActionSheet.kt:204-221` (assignee list); `ui/WorkflowCreateDraft.kt:28-37` (step), `:110` (when Next is on). | 13 |
| [`create-repeat`](renders/create-repeat.png) | 352 | New workflow, page 2: the repeat group | `ui/screens/WorkflowCreateScreen.kt:344-394`; `ui/WorkflowCreateDraft.kt:39-47` (start values), `:88-97` (what is sent). | 6 |
| [`create-review`](renders/create-review.png) | 353 | New workflow, page 3: review the draft and save | `ui/screens/WorkflowCreateScreen.kt:127-160` (Review draft, Save workflow), `:397-420` (page); `ui/WorkflowCreateDraft.kt:67-106` (what is sent), `:113-114` (when Save shows); `ui/WorkflowsController.kt:414-435` (send, saved); `ui/screens/WorkflowsTab.kt:128` (after the save). | 16 |
| [`create-draft`](renders/create-draft.png) | 354 | New workflow: the draft is kept; discard | `ui/screens/WorkflowCreateScreen.kt:84-90` (back), `:104` (draft line), `:123` (Discard draft…), `:168-177` (question); `ui/WorkflowsController.kt:131-138` (where the draft lives); `ui/screens/WorkflowsTab.kt:120-131`. | 4 |
| [`settings`](renders/settings.png) | 376 | Workflow settings: title, goal, how tasks run, limits | `ui/screens/WorkflowMenuSheet.kt:276-298` (fields, objectives list), `:51` (first line), `:153-159` (check), `:179`, `:199-209` (when the button is on, hint), `:385-400` (reason and number fields); `domain/WorkflowLogic.kt:212-227` (mode rule, field messages), `:239`, `:255-256` (menu row); `ui/screens/WorkflowSheets.kt:91-184` (shared sheet); `data/WorkflowWrites.kt:126-134` (what is sent). | 19 |
| [`objective`](renders/objective.png) | 377 | Edit objective: title, done when, reason | `ui/screens/WorkflowMenuSheet.kt:292-297` (the link in Workflow settings), `:70` (opens in place of the settings sheet, closes back to it), `:494-536` (sheet), `:513-515` (hint); `domain/WorkflowLogic.kt:206-209` (reason of the objective action); `ui/screens/WorkflowSheets.kt:141` (notice); `data/WorkflowWrites.kt:138-139` (what is sent). | 11 |
| [`transfer`](renders/transfer.png) | 378 | Transfer ownership: pick the new owner | `ui/screens/WorkflowMenuSheet.kt:299-307` (list, reason), `:52` (first line), `:95` (who is listed), `:180`, `:202-209` (when the button is on, hint); `domain/WorkflowLogic.kt:240` (menu row); `data/WorkflowWrites.kt:141-142` (what is sent). | 13 |
| [`move`](renders/move.png) | 381 | Move or remove tasks: pick tasks, pick where they go | `ui/screens/WorkflowMenuSheet.kt:359-377` (lists, reason), `:55` (first line), `:103-108` (start values, which workflows are listed), `:152` (check), `:183`, `:201-209` (when the button is on, hint), `:402-412` (tick row); `domain/WorkflowLogic.kt:237` (menu row); `data/WorkflowWrites.kt:112-113` (what is sent). | 17 |
| [`add-new`](renders/add-new.png) | 379 | Add new tasks | `ui/screens/WorkflowAddTasksSheet.kt:34-133` (sheet), `:56-58` (the two descriptions), `:87-114` (one draft), `:116-131` (Add task summary and the summary lines); `ui/screens/WorkflowTaskActionSheet.kt:204-221` (Assignee list); `domain/WorkflowLogic.kt:591-611` (reasons and problems), `:128-197` (server reasons); `ui/screens/WorkflowSheets.kt:91-207` (shared check sheet). | 21 |
| [`add-existing`](renders/add-existing.png) | 380 | Add existing tasks | `ui/screens/WorkflowMenuSheet.kt:310-357` (search, rows, links), `:417-461` (group review), `:466-489` (finished result), `:143-151` (check), `:205-209` (check line, reasons); `domain/WorkflowLogic.kt:534-569` (row notes, reasons). | 26 |
| [`membership`](renders/membership.png) | 387 | Task page: Workflow membership | `ui/screens/TaskScreens.kt:238-274` (task menu), `:335-339` (line under the header); `ui/screens/WorkflowSmallSheets.kt:100-111` (checking and failed line), `:123-147` (sheet); `ui/WorkflowsController.kt:266-270`, `:309-331`; `MainActivity.kt:249-270`. | 10 |
| [`task-entry`](renders/task-entry.png) | 382, 383, 384 | Task sheet: where the five edit actions are | `ui/screens/WorkflowTaskSheet.kt:160-174` (buttons, More, "Not available now"); `domain/WorkflowLogic.kt:294-298` (labels), `:128-204` (reason texts), `:316-319` (order); server `workflow_service.py:766-833`. | 9 |
| [`prerequisites`](renders/prerequisites.png) | 382 | Task: Edit prerequisites | `ui/screens/WorkflowTaskActionSheet.kt:225-247` (picker), `:44` (description), `:94-111` (check), `:119`, `:135-137`, `:175`; `domain/WorkflowLogic.kt:295`, `:402-430`; `ui/screens/WorkflowSheets.kt:91-195` (shared sheet). | 16 |
| [`withdraw`](renders/withdraw.png) | 383 | Task: Withdraw from scope | `ui/screens/WorkflowTaskActionSheet.kt:51` (description), `:124`, `:198` (Reason); `domain/WorkflowLogic.kt:294`; `ui/screens/WorkflowSheets.kt:187-195` (question). | 12 |
| [`outside-result`](renders/outside-result.png) | 384 | Task: outside result and missing evidence | `ui/screens/WorkflowTaskActionSheet.kt:48-50` (descriptions), `:118-122` (when the button is on), `:146-150` (saves), `:176-183` (fields); `domain/WorkflowLogic.kt:296-298`, `:310-311`. | 21 |
<!-- /TABLE-1 -->

Where each parity row is:

<!-- TABLE-COVER -->
| Row | Boards |
|---|---|
| 350 | `create-goal` |
| 351 | `create-steps` |
| 352 | `create-repeat` |
| 353 | `create-review` |
| 354 | `create-draft` |
| 376 | `settings` |
| 377 | `objective` |
| 378 | `transfer` |
| 379 | `add-new` |
| 380 | `add-existing` |
| 381 | `move` |
| 382 | `task-entry`, `prerequisites` |
| 383 | `task-entry`, `withdraw` |
| 384 | `task-entry`, `outside-result` |
| 387 | `membership` |
<!-- /TABLE-COVER -->

## 2. Flows

```
Workflows tab ─ plus button "New workflow"
  └─ New workflow (pushed screen, no tab bar)        back "‹ Workflows" = leave, the draft is kept
       1. Goal ── Next ──▶ 2. Steps ── Next ──▶ 3. Review
          Back ◀──────────    Back ◀──────────
       3. Review: Review draft ─▶ red banner (refused, not reached)  or  "Ready to save"
                  Save workflow ─▶ notice (sent, no reply, refused)  or  the new workflow's page + "Workflow saved"
       Discard draft… ─▶ "Discard this draft?"  Keep draft | Discard

Workflow page ─ ••• "Workflow actions"
  ├─ Workflow settings… ─▶ sheet ─ link "Edit objective: {title}" ─▶ Edit objective sheet ─▶ back to settings
  ├─ Transfer ownership… ─▶ sheet
  ├─ Add new tasks… ─▶ sheet (check, then "Confirm task addition")
  ├─ Add existing tasks… ─▶ sheet (search, check, whole group, confirm)
  └─ Move or remove tasks… ─▶ sheet

Workflow task sheet ─ Actions
  ├─ Edit prerequisites… ─▶ sheet
  ├─ Withdraw from scope ─▶ sheet
  └─ outside result (submit, withdraw, replace missing evidence) ─▶ sheet

Task page of a task in no workflow ─ menu "Workflow membership…" ─▶ sheet "Workflow membership"
  └─ "Add to {workflow}" ─▶ check ─▶ confirm ─▶ the workflow's page
```

## 3. Rules (the same as Android unless section 6 lists a difference)

Make a workflow (rows 350 to 354):

1. The draft lives in the app's memory. It belongs to one project and one person. It stays while the app stays
   open; closing the app loses it. Leaving the screen keeps it.
2. Page 1: Next is on when Name and Goal have text. Page 2: Next is on when each step has a title. No line gives
   the reason for an off button (fault 1).
3. A draft starts with one step. A step takes 3 prerequisites and 8 outcomes. A draft takes 200 steps, 50
   objectives and one repeat group of 2 to 10 steps.
4. Page 3: Review draft sends the draft to the server for a check; nothing is saved. The server answers with one
   fault at a time, as a red banner. A clean review shows "Ready to save" and the main button becomes Save
   workflow. A change to the draft after the review makes the review void.
5. Save workflow sends the draft with the request key of the draft and the digest of the review. Saving does not
   start work. After the save the screen closes, the new workflow's page opens, and the notice reads "Workflow
   saved".
6. While a save is sent or has no reply, Discard draft…, Back and the bar's back button are off. A try to leave
   gives the notice "Still saving — keep this screen open."
7. Discard draft… asks first: "Discard this draft?" with Keep draft and Discard.

Change a workflow (rows 376 to 378, 381):

8. Each sheet is the shared action sheet of the merged page: fill in, Check, then the main button. The check
   line reads "Checked against revision {n}." The main button is off until the check passes.
9. Workflow settings changes the title, the goal, how tasks run, the task limit, the round limit and the
   agent-turn allowance. An older workflow, made with no outcomes, next-step rules or repeat groups (the
   server's version 1), has no agent-turn allowance field (`domain/WorkflowLogic.kt:219`,
   `ui/screens/WorkflowMenuSheet.kt:288`). The link "Edit objective: {title}" opens the Edit
   objective sheet; that sheet closes back to Workflow settings.
10. Saving an objective clears the acceptance of that objective and of the goal.
11. Transfer ownership lists the other people of the project. A reason is optional. No second question is asked.
12. Move or remove tasks lists each task of the workflow and each open workflow as a destination, with "No
    workflow (standalone tasks)". The server takes only tasks that never started, and a connected group only as
    a whole.

Add tasks and membership (rows 379, 380, 387):

13. Add new tasks takes up to 200 drafts. Each draft has a title, Done when, an assignee, up to 3
    prerequisites and optional instructions. "Add task summary" adds one more draft. Under it are a count line
    and one line for each draft (`ui/screens/WorkflowAddTasksSheet.kt:116-131`). Check, then "Confirm task
    addition".
14. Add existing tasks finds tasks by search. The check is a preview by the server: it can ask for the whole
    connected group ("Include the whole group and review again"). It offers a start choice for each task
    ("Start this task when it is ready: {title}"). For a finished task the person reads the saved result, writes
    why it satisfies the task and ticks "I accept this saved result for {title}."
    (`ui/screens/WorkflowMenuSheet.kt:446-454`, `:476-488`).
15. "Workflow membership…" is in the task menu only for a task that is not the root task and is known to be in no
    workflow (`ui/screens/TaskScreens.kt:263`). The sheet
    lists the loaded open workflows as "Add to {workflow title}". After the save the workflow's page is open.

Change a task of a workflow (rows 382 to 384):

16. The task sheet lists the entries in the server's order. An entry that the server turns off is under "Not
    available now" as "{entry}: {reason}". The reason is the app's sentence for the server's reason code
    (`ui/screens/WorkflowTaskSheet.kt:171-175`; `domain/WorkflowLogic.kt:128-204`).
17. Edit prerequisites takes up to 3 tasks. A task that makes a loop, a fourth task and a withdrawn task are
    off rows with their reason. Check reads the workflow again.
18. Withdraw from scope and Withdraw outside result need a reason and ask a second question before the save.
19. Submit outside result takes Result, Evidence and an optional "Produced by". Saving does not accept the
    result. Replace missing evidence takes Evidence only.

## 4. Words

Each word on a board is the Android string. The table gives the source of each group.

| Where | Words | Source |
|---|---|---|
| New workflow, frame | "New workflow", "1. Goal", "2. Steps", "3. Review", "Draft kept while this app stays open. Nothing starts until you review Start.", "Discard draft…", "Next", "Review draft", "Reviewing…", "Save workflow", "Workflow saved", "Still saving — keep this screen open." | `ui/screens/WorkflowCreateScreen.kt:54`, `:86`, `:93-153` |
| Discard question | "Discard this draft?", "The steps, routes and repeat group you set here are removed. Nothing was saved to the server.", "Discard", "Keep draft" | `ui/screens/WorkflowCreateScreen.kt:168-177` |
| Goal page | "Name", "Owner: {name}", "Goal", "How work runs", "Serial", "Parallel", "One task runs at a time, in order.", "Ready tasks can run at the same time.", "Objectives (n/50)", "Title", "Done when", "Remove", "Add objective" | `ui/screens/WorkflowCreateScreen.kt:182-210` |
| Steps page | "Steps (n/200). The graph view is read-only on the phone; draw on the laptop.", "Add step", "Draft · Autonomy OFF", "Step n", "Done when", "Assignee", "Keep the current assignment", "The agent asks you to approve its plan and its finished work before anything counts.", "Depends on", "Untitled step", "At most 3 prerequisites", "Would create a cycle", "Instructions…", "Hide instructions", "Instructions", "Outcomes this step can report", "Pass", "Changes requested", "Blocked", "Other outcome", "Add", "What happens next", "Next step", "Go to: {step}", "A step…: {title}", "Back to the step under review", "Ask the owner", "Exit the repeat group", "End of route", "Remove step", "Change dependents first" | `ui/screens/WorkflowCreateScreen.kt:55-63`, `:213-333`; `ui/screens/WorkflowTaskActionSheet.kt:204-221` |
| Repeat group | "Add repeat group", "Repeat group", "Name", "Steps in the group (2–10)", "Review step", "Exit when the review step reports", "Give the review step an outcome first.", "Most rounds: n", "At the limit, the owner decides what happens next.", "Escalation owner", "Workflow owner", "Stop early when a round repeats the same findings and result", "Remove repeat group" | `ui/screens/WorkflowCreateScreen.kt:344-394` |
| Review page | "Review the draft to check it with the server before saving.", "{n} steps · {m} objectives · repeat group \"{name}\"", "Ready to save", "{title} · {n} steps", "Saving does not start work. Tasks start after you review Start.", "Each agent gets up to 40 turns by default." | `ui/screens/WorkflowCreateScreen.kt:397-420` |
| Save notice | "Saving… keep this screen open. (Save workflow)", "We did not get a reply. Check saved result, or retry the same request.", "Check saved result", "Retry same request", "Orcha has no saved result for this change yet. Retry the same request, or refresh.", "Saved", "Dismiss" | `data/WorkflowsRepository.kt:82`; `ui/WorkflowsController.kt:445-456`; `ui/screens/WorkflowDetailScreen.kt:289-293` |
| Server sentences on the create boards | "A repeat group's review step needs an outcome that sends work back.", "The task limit would be exceeded.", "The workflow draft or imported work changed. Review it again.", "Resume the project first.", "A current non-viewer project membership is required.", "Choose a current human member of this project. Hosted proxy deployments use the verified signed-in member." | `portal_backend/workflow_graph.py:280-286`; `workflow_service.py:1674-1687`, `:1869-1871`; `workflow_routes.py:63-81` |
| Workflow sheets, shared | "Check", "Checking…", "Checked against revision {n}.", "Run the check first.", "Fill in the fields above, then check again.", "Close", "{title} saved" | `ui/screens/WorkflowSheets.kt:98`, `:141`, `:161`, `:170`, `:181`; `ui/screens/WorkflowMenuSheet.kt:205`, `:209` |
| Workflow settings (row 376) | "Workflow settings…", "Title", "Goal", "Run tasks", "One task at a time", "Independent tasks together", "Task limit", "Round limit", "Agent-turn allowance", "Reason", "Objectives", "No objectives were added to this workflow.", "Edit objective: {title}", "Changes apply to future starts. Running work is not changed.", "Give the workflow a name, goal and reason for the change.", "Enter positive whole-number limits.", "The agent-turn allowance can be at most 1000.", "Pause new starts and wait for current turns before changing how work runs." | `domain/WorkflowLogic.kt:214`, `:221-224`, `:239`; `ui/screens/WorkflowMenuSheet.kt:51`, `:277-294`, `:389` |
| Edit objective (row 377) | "Edit objective", "Save objective", "Objective title", "Objective done when", "Reason for changing objective", "Current: …", "Proposed: …", "Changing this objective requires its acceptance and the goal acceptance to be reviewed again. Existing evidence stays in the history.", "Give the objective a title, completion criteria and reason for changing it." | `ui/screens/WorkflowMenuSheet.kt:514-536` |
| Transfer ownership (row 378) | "Transfer ownership…", "The new owner makes the owner decisions from now on. You keep read access.", "Reason (optional)", "No other human in this project can own it." | `domain/WorkflowLogic.kt:240`; `ui/screens/WorkflowMenuSheet.kt:52`, `:300`, `:389` |
| Move or remove tasks (row 381) | "Move or remove tasks…", "Moved tasks leave this workflow. Tasks moved nowhere become standalone tasks; their history stays.", "Tasks to move", "Move to", "No workflow (standalone tasks)" | `domain/WorkflowLogic.kt:237`; `ui/screens/WorkflowMenuSheet.kt:55`, `:360-369` |
| Menu row reasons | "Only this workflow’s owner can make this change.", "The workflow must be active before this action is available.", "This workflow has ended. Only permitted recovery actions remain available.", "Restore this hidden workflow before making changes." | `domain/WorkflowLogic.kt:134-141`, `:197` |
| Add new tasks, Add existing tasks, Workflow membership (rows 379, 380, 387) | Each label of the three boards is the Android string; the board's source line gives the file and lines (`ui/screens/WorkflowAddTasksSheet.kt:34-133`, `ui/screens/WorkflowMenuSheet.kt:310-489`, `ui/screens/WorkflowSmallSheets.kt:100-146`). App texts: "Could not reach Orcha. Check your connection and try again.", "Check the highlighted fields and review again. Nothing was saved.", "The workflow’s task limit has been reached.", "Choose a current human member of this project to make this change." | `data/ApiWorkflow.kt:65`, `:84`, `:107`; `domain/WorkflowLogic.kt:134-187` |
| Server sentences on the add-task boards | "The workflow changed. Refresh before continuing.", "The selected group changed. Review a fresh import preview.", "Confirm the complete connected group before importing.", "{title} cannot be imported in its current state.", "{title} has no saved result to review, so it cannot be imported.", "On hold before it joined this workflow" | `portal_backend/workflow_service.py:173-176`, `:223-228`, `:1492-1533`, `:1938-1942` |
| Task sheet entries (rows 382 to 384) | "Edit prerequisites", "Withdraw from scope", "Submit outside result", "Withdraw outside result", "Replace missing evidence"; a button is the label and "…"; an off line is "{label}: {reason}" | `domain/WorkflowLogic.kt:294-298`; `ui/screens/WorkflowTaskSheet.kt:162`, `:174` |
| Edit prerequisites (row 382) | "{n} of 3 prerequisites", "{task} will wait for {title} to be accepted.", "This would create a cycle.", "At most 3 prerequisites.", "Withdrawn tasks cannot be prerequisites." | `ui/screens/WorkflowTaskActionSheet.kt:232`, `:244`; `domain/WorkflowLogic.kt:407-409` |
| Withdraw and outside result (rows 383, 384) | "Reason", "Done when: {text}", "Result", "Evidence", "Produced by (optional)"; the question "This cannot be undone from the phone. {description}" with "Keep" | `ui/screens/WorkflowTaskActionSheet.kt:177-198`; `ui/screens/WorkflowSheets.kt:190-193` |
| Off reasons of the task entries | "There is no pending outside result to withdraw.", "Only missing evidence can be replaced here.", "Review or withdraw the pending outside result first.", "The current worker or review turn must end first.", "This task has already started.", "This task has ended.", "This task is not waiting. Stop its worker or wait for the current attempt.", "This task was withdrawn from scope.", "This task cannot be withdrawn in its current state.", "An outside result cannot be submitted in this task’s current state.", "Resolve this task’s remaining dependents first." | `domain/WorkflowLogic.kt:146-174` |
| Server sentences and labels on the task boards | "Only the current missing evidence can be replaced.", "Outside result waiting - {blocker or its turn}", "Outside result withdrawn · owner decides", "Withdrawn by {name}: {reason}", "Waiting for {title}" | `portal_backend/workflow_service.py:4152-4164`; `portal_backend/workflow_scheduling.py:350-408` |
| Lines under State on a task sheet | One "• …" line for each blocker that the server sends, with no condition and in the server's order. On this page: "The workflow is not active.", "This task is not waiting to take a turn.", "This task is waiting for the owner to decide.", "Waiting for {titles}.", "The previous turn has not been released.", "Choose an available assignee."; the state label "Cancelled" | `ui/screens/WorkflowTaskSheet.kt:127`; `portal_backend/workflow_scheduling.py:176`, `:187`, `:195`, `:222`, `:244`, `:361`; `portal_backend/workflow_integration.py:27` |

## 5. States on every board

"see board notes" = the board has no such state; the Notes line over the board says why.

<!-- TABLE-5 -->
| Board | Loading | Empty | Error | Offline | Read-only | Other states |
|---|---|---|---|---|---|---|
| `create-goal` | see board notes | empty: a new draft; goal is empty | see board notes | see board notes | see board notes | content: filled; objectives; limit: 50 objectives |
| `create-steps` | see board notes | empty: one step | see board notes | see board notes | see board notes | content: a step; depends on: a loop is refused; depends on: 3 is the most; instructions open; outcomes and what happens next; what happens next: choices; own outcome; limit: 8 outcomes; remove: other steps depend on it; a step has no title; limit: 200 steps; room for the step type |
| `create-repeat` | see board notes | see board notes | see board notes | see board notes | see board notes | no group yet; one step: off; new group; content: group set; rounds, owner, early stop; review step has no outcome |
| `create-review` | loading: reviewing | see board notes | error: the server refuses the draft; error: save refused, task limit; error: save refused, review is old; error: save refused, project is paused | offline: cannot reach | read-only: a viewer; read-only: no person chosen; read-only: person removed after the review | not reviewed; ready to save; save is sent; no reply; no reply: nothing saved yet; no reply: found saved; saved |
| `create-draft` | see board notes | see board notes | see board notes | see board notes | see board notes | left with back: the list; opened again; discard question; back while a save is sent |
| `settings` | loading: checking | empty: no objectives; confirm off: a limit is empty or 0 | error: the check refuses the run change; error: refused, limit under the task count; error: refused, turns still run | offline: cannot reach | read-only: not the owner; read-only: project owner, not the workflow owner | the sheet opens; content: limits, reason, objectives; content: no agent-turn allowance; check passed; confirm off: title, goal or reason is blank; confirm off: allowance over 1000; after a change: check again; save is sent; no reply; saved |
| `objective` | loading: checking | see board notes | error: refused by the server | offline: cannot reach | read-only: not the workflow owner | the sheet opens; content: current and proposed; check passed; confirm off: a field is blank; save is sent; no reply; saved: back on Workflow settings |
| `transfer` | loading: checking | empty: no other person | error: the check refuses; error: refused by the server | offline: cannot reach | read-only: not the owner | the sheet opens; a person is picked; check passed; confirm off: nobody is picked; save is sent; no reply; saved |
| `move` | loading: checking | empty: no other workflow; empty: no task | error: the check refuses; error: refused, a started task; error: refused, part of a linked group; error: refused, a paused workflow was chosen | offline: cannot reach | read-only: not the owner | the sheet opens; content: where the tasks go; a task is ticked, a workflow is chosen; check passed; confirm off: no task or no reason; save is sent; no reply; saved |
| `add-new` | loading: checking | opens: one empty draft; empty: no draft left | error: refused | offline: the check fails | read-only: not the owner | opens: the summary; filled: two tasks; depends on: a loop is off; depends on: 3 is the most; remove is off; summary: two tasks; limit: 200 drafts; check: a name is missing; check passed; after the check: a draft is changed; check refused: the limit is reached; save is sent; no reply; saved; workflow not started |
| `add-existing` | loading: checking | empty: no match | error: check with nothing picked; error: refused | offline: the check fails | read-only: not the owner | opens from the menu; results; one task picked; check passed; start choice ticked; start choice not available; check failed: the whole group is needed; after Include the whole group; check failed: a task cannot be added; finished task: read the result; finished task: accepted; finished task: the result changed; finished task: no saved result; start choice no longer available; save is sent; no reply; saved; from the task page; from the task page: loaded; workflow not started |
| `membership` | loading: checking; loading: the menu | empty: no open workflow loaded | see board notes | offline: the check failed | read-only: no person chosen | menu: Workflow membership…; sheet: open workflows; sheet: rows that are off; after the tap: Add existing tasks; after the save |
| `task-entry` | see board notes | see board notes | see board notes | stale: the workflow must be read again | read-only: no person chosen; read-only: hidden workflow | entries: a prepared task; entries: More is open; entries: an outside result waits; off: the task runs; off: not the workflow owner; off: the workflow is paused |
| `prerequisites` | loading: the check runs | empty: no other task | error: the check gets no answer; error: the check refuses; error: the server refuses | stale: the workflow must be read again | see board notes | as it opens; changed: not checked yet; checked: ready to save; checked: nothing changed; changed after the check; limit: 3 prerequisites; off rows: a loop and a withdrawn task; save is sent; no reply; saved |
| `withdraw` | loading: the check runs | see board notes | error: the check gets no answer; error: the check refuses; error: the server refuses | stale: the workflow must be read again | see board notes | as it opens; checked: no reason; checked: ready; the question; save is sent; no reply; saved |
| `outside-result` | submit: loading, the check runs | submit: checked, a field is empty | submit: error, the check gets no answer; submit: error, the check refuses; submit: error, the server refuses; replace evidence: error, the server refuses | stale: the workflow must be read again | see board notes | submit: as it opens; submit: checked, ready; submit: save is sent; submit: no reply; submit: saved; withdraw result: as it opens; withdraw result: checked, no reason; withdraw result: checked, ready; withdraw result: the question; withdraw result: saved; replace evidence: as it opens; replace evidence: checked, ready; replace evidence: checked, no text; replace evidence: no reply |
<!-- /TABLE-5 -->

## 6. Differences between iPhone and Android

Behaviour and wording are the same. These are the places where the iPhone looks or moves in another way.

| # | Topic | Android | iPhone (this design) | Why |
|---|---|---|---|---|
| 1 | New workflow screen and the tab bar | The screen takes the place of the tab content; the bottom navigation bar stays (`ui/screens/WorkflowsTab.kt:122-131`) | A pushed screen with no tab bar. The bottom bar holds the buttons | An iPhone form screen with a bottom bar hides the tab bar; two bars use too much of the screen at the largest text |
| 2 | Previous page | The system back button (`ui/screens/WorkflowCreateScreen.kt:84-90`) | A "Back" button in the bottom bar on pages 2 and 3. The bar's back button "‹ Workflows" leaves and keeps the draft, as the Android arrow (`:93`) | An iPhone has no system back button |
| 3 | Bottom bar | "Discard draft…" left, the main button right at its own width (`ui/screens/WorkflowCreateScreen.kt:116-131`) | The main button takes the free width. At the largest text it is on its own line, over "Discard draft…" and "Back" | Room for three buttons at the largest text |
| 4 | Outcome chips | One row with no wrap (`ui/screens/WorkflowCreateScreen.kt:266-278`) | The chips wrap to more lines | Eight chips do not fit one line; a chip is never cut |
| 5 | Page line "1. Goal 2. Steps 3. Review" | Text in one row (`ui/screens/WorkflowCreateScreen.kt:95-103`) | The same text; it wraps at the largest text | Large text |
| 6 | Discard question | A dialog with the text buttons "Keep draft" and "Discard" (`ui/screens/WorkflowCreateScreen.kt:168-177`) | A system alert; "Discard" is the destructive (red) button | iPhone alert |
| 7 | Notice "Still saving — keep this screen open." | Shows on the system back button (`ui/screens/WorkflowCreateScreen.kt:86`) | Shows on a tap on the dimmed back button of the bar, and on the back swipe | No system back button |
| 8 | Text fields | A field with a floating label | The label is over the field, as on the merged Workflows page | iPhone part that exists |
| 9 | A button that is off | The label is drawn at 45% (`ui/components/Linear.kt:353-360`) | A muted label on a second-level fill with a dashed border; the text stays at 4.5:1 or more | A label at 45% is under 4.5:1 (the rule of the merged page) |
| 10 | Notice over the bottom bar | A snackbar over the bottom navigation bar | The notice pill sits over the bottom bar; at the largest text it moves up with the bar | The bar is taller at the largest text |
| 11 | Edit sheets (settings, objective, transfer, move) | A bottom sheet; the title is a headline in the sheet and "Close" is beside the main button (`ui/screens/WorkflowSheets.kt:156`, `:170`) | A large sheet; the title is in the bar, "Close" is at the left of the bar and the main button has the full width (the shared action sheet of the merged page) | iPhone sheet with a navigation bar |
| 12 | Limit fields | Number keyboard (`ui/screens/WorkflowMenuSheet.kt:398`) | Number pad with a Done button over it | The iPhone number pad has no return key |
| 13 | "Run tasks", the people list and "Move to" | Radio button rows (`ui/screens/WorkflowMenuSheet.kt:280-285`, `:301-306`, `:367-376`) | Grouped list rows with a radio mark, 44 pt high | iPhone list |
| 14 | "Tasks to move" | Check box rows (`ui/screens/WorkflowMenuSheet.kt:361-365`, `:402-412`) | List rows with a tick box | iPhone list |
| 15 | "Edit objective: {title}" | A line of accent text (`ui/screens/WorkflowMenuSheet.kt:292-297`) | The same text as a link button 44 pt high | Tap size |
| 16 | Notice after Save objective | The snackbar of the tab behind the sheet (`ui/screens/WorkflowsTab.kt:88-99`) | The notice "Edit objective saved" shows over the Workflow settings sheet | A notice that comes while a sheet is open is drawn in the sheet (rule of the merged page) |
| 17 | Close of a sheet | Back or a swipe down | "Close" or a swipe down; both are blocked while a save is sent or has no reply | No system back button |
| 18 | Task sheets (prerequisites, withdraw, outside result) | A bottom sheet with "Close" beside the confirm button (`ui/screens/WorkflowSheets.kt:170`) | "Close" is in the bar and the confirm button has its own full-width line (the shared action sheet of the merged page) | iPhone sheet with a navigation bar |
| 19 | Danger question (Withdraw from scope, Withdraw outside result) | A dialog with the text buttons "Keep" and the confirm in the danger colour (`ui/screens/WorkflowSheets.kt:187-195`) | A system alert; the confirm is the destructive button | iPhone alert |
| 20 | Notice after a task change | Snackbar "{title} saved" (`ui/screens/WorkflowSheets.kt:141`) | The notice with the same text, over the task sheet | A notice that comes while a sheet is open is drawn in the sheet |
| 21 | Prerequisite rows | Check box and title; the second line starts 48 dp in (`ui/screens/WorkflowTaskActionSheet.kt:237-245`) | Tick row of the kit, the same texts | iPhone list |
| 22 | Add new tasks: the drafts | A flat list with no border (`ui/screens/WorkflowAddTasksSheet.kt:84-132`) | One card for each draft | The fields of two drafts stay apart at the largest text |
| 23 | "Remove new task n", "Add task summary", "Include the whole group and review again" | Text that can be tapped (`ui/screens/WorkflowAddTasksSheet.kt:110-121`; `ui/screens/WorkflowMenuSheet.kt:459`) | Link buttons 44 pt high. "Change dependents first" is readable text in a dashed border (Android: muted text, `ui/screens/WorkflowAddTasksSheet.kt:111`) | Tap size; an off control keeps readable text |
| 24 | Add existing tasks: search | A field with the floating label "Find an existing task" (`ui/screens/WorkflowMenuSheet.kt:311-314`) | A search field with the same words as its prompt | iPhone search field |
| 25 | Add existing tasks: group review and finished result | Text lines with no container (`ui/screens/WorkflowMenuSheet.kt:417-461`, `:466-489`) | The same lines in a card, as the impact card of the merged page | iPhone part that exists |
| 26 | Close of the membership sheet | A "Close" button at the end of the sheet (`ui/screens/WorkflowSmallSheets.kt:144`) | "Close" in the bar of the sheet | iPhone sheet with a navigation bar |
| 27 | Task menu that holds "Workflow membership…" | "More actions": Refresh, Reassign…, Make recurring…, Workflow membership…, Close task… (`ui/screens/TaskScreens.kt:238-274`) | "Task actions" of today (`ios/Orcha/Screens/TaskScreens.swift:79-94`): "Open full thread" is first and there is no Refresh (pull to refresh). "Workflow membership…" goes between "Make recurring…" and "Close task…" | The iPhone menu that exists |
| 28 | Membership rows | Text rows "Add to {title}" with no divider (`ui/screens/WorkflowSmallSheets.kt:135-143`) | A grouped list with the same words; an off row keeps its reason under it | iPhone list |

## 7. Faults that both apps have today

The design keeps these the same as Android, as the task asks. Each one needs one fix on both apps.

| # | Where | Fault |
|---|---|---|
| 1 | New workflow, pages 1 to 3 (rows 350 to 353) | An off Next, Save workflow or Add repeat group gives no reason (`ui/screens/WorkflowCreateScreen.kt:126-160`, `:348`) |
| 2 | Repeat group (row 352) | A draft with a repeat group cannot pass the review. The server needs a send-back rule with a target step (`portal_backend/workflow_graph.py:280-286`), and the phone's only send-back choice, "Back to the step under review", sends no target (`ui/WorkflowCreateDraft.kt:83`); it is refused with "Choose a step for a branch or a send-back, and only for those." So a workflow with a repeat group can be made on the laptop only |
| 3 | Repeat group (row 352) | A group with no review step is not sent, with no message; the summary line of page 3 still names it (`ui/WorkflowCreateDraft.kt:88-97`, `ui/screens/WorkflowCreateScreen.kt:403`) |
| 4 | Goal page (row 350) | An objective with no title is not sent, with no message (`ui/WorkflowCreateDraft.kt` draft body) |
| 5 | Steps page (row 351) | The first row of Assignee in a new step reads "Keep the current assignment"; it means no agent yet (`ui/screens/WorkflowTaskActionSheet.kt:204-221`) |
| 6 | Steps page (rows 351, 352) | A tap on a ninth outcome chip or an eleventh group step does nothing, with no message (`ui/screens/WorkflowCreateScreen.kt:266-278`, `:357-360`) |
| 7 | Steps page and save (rows 351, 353) | The phone takes 200 steps; a new workflow takes 50 tasks. A draft of 51 to 200 steps passes the review and is refused at the save with "The task limit would be exceeded." (`portal_backend/workflow_service.py:1869-1871`) |
| 8 | Review page (row 353) | The list "Fix these before saving" (`ui/screens/WorkflowCreateScreen.kt:406-409`) is never filled for a phone draft: the server lists blockers only for existing tasks, and each draft fault comes back alone as an error (`portal_backend/workflow_service.py:1489-1533`). The design draws the red banner, not the list |
| 9 | Review page (row 353) | The line "Saving will start work." (`ui/screens/WorkflowCreateScreen.kt:415`) cannot show: the server always answers that saving does not start work. Not drawn |
| 10 | Review page (row 353) | A field fault (an objective with an empty "Done when", a group of one step, an empty exit outcome) gives "Check the highlighted fields and review again. Nothing was saved." and no field is marked |
| 11 | Review page (row 353) | The plus button and the screen have no permission check: a viewer fills three pages and is refused at Review draft (`ui/screens/WorkflowsTab.kt:150-153`) |
| 12 | Save (row 353) | After "Check saved result" or "Retry same request" finds the save, the screen stays open with the draft and Save workflow is on again (`ui/screens/WorkflowDetailScreen.kt:289-290`) |
| 13 | Save (row 353) | After the refusal "The workflow draft or imported work changed. Review it again." the button still reads Save workflow; Review draft comes back only after a change to the draft (`ui/screens/WorkflowCreateScreen.kt:136-137`) |
| 14 | Steps page (row 351) | "Go to: {step}" lists each other step, but the server takes only a step that waits for this one ("A branch must lead to a step that waits for this one.") |
| 15 | Workflow settings (row 376) | The hint says "name" for the field "Title" (`domain/WorkflowLogic.kt:221`, `ui/screens/WorkflowMenuSheet.kt:277`) |
| 16 | Workflow settings (row 376) | The phone refuses a change of "Run tasks" on each started workflow that is not paused (`domain/WorkflowLogic.kt:213`); the server refuses only while a turn is live (`portal_backend/workflow_service.py:2316-2324`). A paused workflow with a live turn passes the check and is refused at the save |
| 17 | Workflow settings (row 376) | A task limit under the task count and a round limit under the current round pass the phone and are refused by the server (`portal_backend/workflow_service.py:2325-2332`) |
| 18 | Workflow settings, Edit objective (rows 376, 377) | No field is marked for a hint or for "Check the highlighted fields and review again. Nothing was saved." |
| 19 | Workflow settings (row 376) | Opening Edit objective loses what was typed in settings (`ui/screens/WorkflowMenuSheet.kt:70`, `:81-93`). The link stays on while a save is sent (`:295`) |
| 20 | Workflow settings, Edit objective (rows 376, 377) | The phone needs a Reason; the server does not (`domain/WorkflowLogic.kt:221`, `ui/screens/WorkflowMenuSheet.kt:513`), and for an objective the server does not store it (`portal_backend/workflow_service.py:4042-4048`) |
| 21 | Workflow settings, Move or remove tasks (rows 376, 381) | A changed goal and a move clear the goal acceptance, and no line in the sheet says so (`portal_backend/workflow_service.py:2364`, `:4131`, `:4139`) |
| 22 | Workflow settings (row 376) | For a project owner who is not the workflow owner the menu row is on and the sheet opens, but the check refuses each time (`domain/WorkflowLogic.kt:255-256`, `ui/screens/WorkflowMenuSheet.kt:156`) |
| 23 | Edit objective (row 377) | Saving an objective with no change still clears its acceptance and the goal acceptance (`portal_backend/workflow_service.py:4038-4047`) |
| 24 | Edit objective (row 377) | A check made before typing still counts after edits (`ui/screens/WorkflowMenuSheet.kt:517-531`). "Current:" follows the newest loaded workflow while the fields keep the typed text (`:504`, `:535`) |
| 25 | Transfer ownership (row 378) | Viewers are listed and the server refuses them (`ui/screens/WorkflowMenuSheet.kt:95`; `portal_backend/workflow_service.py:3848-3857`). A check with nobody picked passes (`ui/screens/WorkflowMenuSheet.kt:180`, `:209`) |
| 26 | Transfer ownership (row 378) | No second question, although the owner rights go at once (`domain/WorkflowLogic.kt:240`). "You keep read access." is not true for a project owner (`ui/screens/WorkflowMenuSheet.kt:52`). The new owner gets no notice (`portal_backend/workflow_service.py:1248-1254`) |
| 27 | Move or remove tasks (row 381) | Each task is listed with no off row and no reason, though the server sends a `move` entry for each task (`ui/screens/WorkflowMenuSheet.kt:361-365`; `portal_backend/workflow_service.py:834-842`). The check does not look at the ticked tasks or at the destination (`ui/screens/WorkflowMenuSheet.kt:152`) |
| 28 | Move or remove tasks (row 381) | Paused destinations are offered and refused (`ui/screens/WorkflowMenuSheet.kt:108`; `portal_backend/workflow_service.py:4075`). No help comes with "Move the complete connected group together." (`:4085-4088`) |
| 29 | Move or remove tasks (row 381) | The revision of the destination comes from the list copy and is not refreshed (`ui/screens/WorkflowMenuSheet.kt:232`): a second move to the same workflow is refused with "The workflow changed. Refresh before continuing." |
| 30 | Move or remove tasks (row 381) | The first line says that the history stays (`ui/screens/WorkflowMenuSheet.kt:55`), but only a task that never started and has no result can move. The server refuses a started task, and a finished task or one with an outside result gets "Tasks with result history stay in their workflow." (`portal_backend/workflow_service.py:4091-4099`); no frame draws this second text |
| 31 | Settings, objective, transfer, move (rows 376 to 378, 381) | After a refused save the passed check stays passed, and the old revision is sent again until Check runs. The hint "Fill in the fields above, then check again." does not name what is missing (`ui/screens/WorkflowMenuSheet.kt:209`) |
| 32 | Outside result (row 384) | A submitted outside result may never reach review: the review turn is taken by the workflow owner with no run id (`portal_backend/workflow_service.py:2442-2447`, `:2493-2504`), and the only caller of that code passes a run id (`portal_backend/workflow_worker_routes.py:81`). Read from the code, not run |
| 33 | Replace missing evidence (row 384) | The save may fail on the server: the person row is passed where the hook reads an id (`portal_backend/workflow_service.py:4144`, `:4180-4182`; `portal_backend/workflow_integration.py:114-122`). The phone then shows "no reply", as for each server error on a save (`data/ApiWorkflow.kt:69`). Read from the code, not run |
| 34 | Withdraw outside result (row 384) | The phone needs a Reason (`ui/screens/WorkflowTaskActionSheet.kt:118`); the server has no reason check (`portal_backend/workflow_service.py:3637-3671`). The sheet does not show the result text |
| 35 | Edit prerequisites (row 382) | After a tick change that follows a passed check, "Checked against revision n." stays while the button is off with "Fill in the fields above, then check again." (`ui/screens/WorkflowSheets.kt:165`, `:179-183`; `ui/screens/WorkflowTaskActionSheet.kt:119`, `:175`). A tick taken off and put back counts as a change |
| 36 | Task sheets (rows 382 to 384) | Typing after a passed check does not ask for a new check (`ui/screens/WorkflowTaskActionSheet.kt:127-153`); only a tick change in Edit prerequisites does (`:175`). No field has a counter or an error line. Text is cut with no message: Result and Evidence of Submit outside result at 1900 characters each, "Produced by" at 200, the Evidence of Replace missing evidence and each Reason at 4000 (`:178-180`, `:183`, `:198`) |
| 37 | Edit prerequisites (row 382) | The same two rules have three wordings: this sheet "This would create a cycle." and "At most 3 prerequisites." (`domain/WorkflowLogic.kt:408-409`); New workflow and Add new tasks "Would create a cycle" and "At most 3 prerequisites" (`:594-595`); the server "These prerequisites create a cycle." and "A task can have at most three prerequisites." (`portal_backend/workflow_graph.py:26-28`, `:66-68`) |
| 38 | Edit prerequisites (row 382) | The loop and the limit are checked on the phone only, from the loaded tasks; Check does not send the ticks (`ui/screens/WorkflowTaskActionSheet.kt:94-97`, `:107-109`). A workflow with one task shows an empty list with no text (`:233`) |
| 39 | Withdraw from scope (row 383) | The danger question says "cannot be undone" two times; for Withdraw outside result it says so though a new result can be submitted (`ui/screens/WorkflowSheets.kt:191`; `portal_backend/workflow_service.py:3608-3612`) |
| 40 | Withdraw from scope (row 383) | A withdrawn task that never started still gets Edit prerequisites from the server (`portal_backend/workflow_service.py:807-812`). Read from the code, not run |
| 41 | Add new tasks (row 379) | A passed check stays valid after a later edit (`ui/screens/WorkflowAddTasksSheet.kt:53-83`; `ui/screens/WorkflowSheets.kt:117`, `:135`) |
| 42 | Add new tasks (row 379) | The row for no agent reads "Keep the current assignment" (`ui/screens/WorkflowTaskActionSheet.kt:211`); the summary reads "Choose assignee later" (`ui/screens/WorkflowAddTasksSheet.kt:128`) |
| 43 | Add new tasks (row 379) | "Draft · Autonomy OFF" is fixed text (`ui/screens/WorkflowAddTasksSheet.kt:56`, `:87`, `:130`); the server uses the project's setting for new tasks, which can leave Autonomy ON (`portal_backend/workflow_service.py:1908`; `portal_backend/project_defaults.py:103-118`) |
| 44 | Add new tasks (row 379) | The sheet takes 200 drafts (`ui/screens/WorkflowAddTasksSheet.kt:116`); the task limit is 50 by default and the room left is not shown. "The task limit would be exceeded." comes only at the save (`portal_backend/workflow_service.py:1870-1871`) |
| 45 | Add new tasks (row 379) | A prerequisite that is a draft with no name reads "unavailable prerequisite" in the summary (`ui/screens/WorkflowAddTasksSheet.kt:50-51`) and "Untitled task" in the list (`:92`) |
| 46 | Add existing tasks (row 380) | The search has no loading state and no error state. "No tasks match this search." shows from the first character and after a failed search (`ui/screens/WorkflowMenuSheet.kt:312`, `:322`, `:340`). With a task picked and an empty field, the server's first five tasks are listed (`:320-325`; `portal_backend/workflow_routes.py:242-257`) |
| 47 | Add existing tasks (row 380) | Check is on with no task picked, and the server needs one (`portal_backend/schemas/workflows.py:212`) |
| 48 | Add existing tasks (row 380) | Each blocker of the check shows two times: in the banner and as a "• …" line (`ui/screens/WorkflowMenuSheet.kt:149`, `:456`) |
| 49 | Add existing tasks (row 380) | "Include the whole group and review again" only adds the tasks: no check starts and the old banner stays (`ui/screens/WorkflowMenuSheet.kt:344`; `ui/screens/WorkflowSheets.kt:130`, `:164`) |
| 50 | Add existing tasks (row 380) | The state line keeps "· Awaiting release" after the start choice is ticked (`ui/screens/WorkflowMenuSheet.kt:438-439`). "Completed: …" is the server time cut to 16 characters, not the time of the phone (`:477`) |
| 51 | Add existing tasks (row 380) | After a refused save the passed check stays, and the confirm button is on again with the old digest |
| 52 | Workflow membership (row 387) | The sheet lists only the workflows that the Workflows tab has loaded under its filter (`ui/screens/WorkflowSmallSheets.kt:126`). Paused workflows are listed and the server refuses them (`portal_backend/workflow_service.py:952`) |
| 53 | Workflow membership (row 387) | A stored "not in a workflow" answer is not checked again (`ui/WorkflowsController.kt:313`). After the save the person stays on the workflow page, with no way back to the task (`ui/screens/WorkflowSheets.kt:58`, `:74`) |

## 8. New API asks

None. Every screen uses routes that exist in `/openapi.json` today. The routes are on each board, in the API line.

## Room for Workflows 2.0 (PR #486)

PR #486 adds step kinds on the server: agent (today's step), person, gate, watch and qa. It has no phone code.
This design keeps one place for them: the first row of a step card is kept for "Step type" (board `create-steps`,
state "room for the step type"). The Assignee row is directly under it, so a type with no agent (person, gate,
watch) can hide it. The outcomes block is last in the card, so a gate can set its own outcomes. The row is not
drawn as a control today: Android has only the agent step.

## 9. Notes for Ethan (iPhone build)

1. Build order: the New workflow screen (goal, steps, repeat group, review), then the workflow sheets, then the
   task sheets, then Workflow membership. Each sheet uses the shared action sheet and the save notice of the
   merged page (boards `action-sheet` and `unclear-save` there).
2. The draft is one object in memory for each project and person. Keep it when the screen closes; clear it after
   a save and after Discard.
3. Keep the faults of section 7 as they are. Do not add a fix on the iPhone only: each fix is one change for
   both apps.
4. Review page: draw the red banner for a refused review. Build the list "Fix these before saving" as Android
   has it, but no frame shows it (fault 8).
5. Each edit sheet but Workflow membership is the shared action sheet: fill in, Check, read "Checked against
   revision n.", then confirm. The five task actions (Edit prerequisites, Withdraw from scope, Submit outside result, Withdraw
   outside result, Replace missing evidence) have no check route on the server: Check reads the workflow
   again (`GET /api/workflows/{workflow_id}`).
6. Edit objective is not a row of the Workflow actions list. It opens from the link "Edit objective: {title}"
   at the end of Workflow settings and closes back to Workflow settings.
7. Task sheet buttons keep the order of the server's `available_actions`. A closed More hides its actions; an
   open More shows them in place, not at the end (board `task-entry`).
8. The prerequisite list of the task sheet has its own words ("This would create a cycle.", "At most 3
   prerequisites."); the New workflow screen has other words for the same two limits. Keep both as Android.
9. Workflow membership: the task menu row shows only when the app knows the task is in no workflow. The rows
   are the open workflows that the app has loaded; a paused workflow is an off row. The sheet saves nothing: a
   row opens Add existing tasks with this task chosen (`ui/screens/WorkflowSmallSheets.kt:118-143`).

## 10. Accessibility

- Every button, chip, row and link is 44 pt or more in both directions.
- Text contrast in the Linear skin is as on the merged page: text 16.9:1 light and 15.7:1 dark; second-level text
  7.6:1 and 8.9:1; muted text 5.3:1 and 5.6:1. No dimmed text (difference 9).
- The page line reads "Page 1 of 3, Goal". An outcome chip is a check box. A route row is a button; its choices
  are a radio group. A row that is off reads its reason.
- The answer of a review and each notice are announced.
- At the largest text the bottom bar has two lines and the page scrolls under it.
- The iPhone alert and the tab bar are drawn by iOS with the system's colours and sizes. The red of a danger
  button in an alert or a menu is the iOS red (3.55:1 on white at the normal text size, 3 frames: boards `create-draft`,
  `withdraw`, `membership`); the app cannot change it. The setting Increase Contrast of iOS makes it darker.
  The tab bar labels are 10.5 pt, as in the app today.
- The title in a navigation bar is cut with "…" when it is long (iOS does this).

## 11. Self-check before hand-off

The page has 219 state rows on 16 boards. Each one was looked at picture by picture, in all four columns, and
compared with its note: the 44 rows of the five New workflow boards by Dana, the rows of the 11 edit boards by
Dana and three helper passes (one pass for each group of sheets). Each state changed by a fix was looked at again.

Fault kinds looked for: cut text, overlap, wrong layout, a note that differs from the picture, a wrong off or on
form, dark-mode faults, stub text, a label or a server text with no source. No stub text and no dark-mode fault
was found.

Checks on the facts: each Android string of the six source files was searched for in the page (the ones not
drawn are in section 7 or belong to other sheets); the source lines named in sections 3, 4, 6 and 7 were read
again in the Android and server code.

The faults found were fixed:

- Sample draft: a route that the server always refuses ("Back to the step under review") was in the "ready to
  save" story. The ready draft now has no repeat group; the group story ends in the server's refusal (fault 2).
- Bottom bar of New workflow: three buttons wrapped on the Review page. The main button now takes the free width.
- "limit: 8 outcomes" drew 2 route rows; it draws 8.
- Link buttons in the sheets were 21 pt high; they are 44 pt.
- Task sheet: the buttons, the open More and the lines under "Not available now" keep the server's order in
  every frame (boards `task-entry`, `prerequisites`, `withdraw`, `outside-result`).
- Task sheet after a withdrawn outside result: Prepare task… and Put on hold… were missing (board
  `outside-result`). Task sheet of a withdrawn task: the off lines of Prepare task and Put on hold were missing
  (board `withdraw`).
- Add new tasks and Add existing tasks: the answer of a check and the save notice were out of the two normal
  frames; all four frames now show them.
- Workflow settings: the field "Agent-turn allowance" does not depend on a repeat group; the state and rule 9
  now say what Android does.
- Notes made equal to the pictures.

Audit tool result at the final commit (`audit.py`, every frame of the 16 boards, no page error): 319 notes, all of
kinds that section 10 accepts. fold 164: lists and sheets that scroll. tiny 140: the tab bar labels at 10.5 px
(system tab bar). ellipsis 12: bar titles cut with "…". contrast 3: the red danger button of the system alert
and menu in light mode (3.55:1, system colour).
