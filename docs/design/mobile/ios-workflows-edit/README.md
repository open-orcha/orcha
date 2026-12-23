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
  end, with the Check row and the main button.
- A notice pill floats over the content. On the New workflow screen it sits over the bottom bar.
- Each label, line, blocker and error text is the Android string or the server's sentence. A sample error is one
  that the server sends in a state the phone can reach.
- The sample draft is "Dark mode for the task page" with four steps. On the boards `create-steps` and
  `create-review` it has no repeat group; the board `create-repeat` adds one.

Design language: the app's default **Linear** skin and the parts the iPhone app has today (`LSegmented`, `LChip`,
`LSearchField`, `LCard`, `LButton`, `Banner`, `LEmptyState`, sheets with a navigation bar). No new colours.

## 1. Screen list

<!-- TABLE-1 -->
<!-- /TABLE-1 -->

Where each parity row is:

<!-- TABLE-COVER -->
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

<!-- RULES-EDIT: rules for rows 376 to 384 and 387 from work/E2-notes.md, E3-notes.md, E4-notes.md -->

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
<!-- WORDS-EDIT: one row per sheet from the fork notes -->

## 5. States on every board

"see board notes" = the board has no such state; the Notes line over the board says why.

<!-- TABLE-5 -->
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
<!-- DIFF-EDIT: add rows from the fork notes, numbered on -->

## 7. Faults that both apps have today

The design keeps these the same as Android, as the task asks. Each one needs one fix on both apps.

| # | Where | Fault |
|---|---|---|
| 1 | New workflow, pages 1 to 3 (rows 350 to 353) | An off Next, Save workflow or Add repeat group gives no reason (`ui/screens/WorkflowCreateScreen.kt:126-160`, `:345`) |
| 2 | Repeat group (row 352) | A draft with a repeat group cannot pass the review. The server needs a send-back rule with a target step (`portal_backend/workflow_graph.py:280-286`), and the phone's only send-back choice, "Back to the step under review", sends no target (`ui/WorkflowCreateDraft.kt:83`); it is refused with "Choose a step for a branch or a send-back, and only for those." So a workflow with a repeat group can be made on the laptop only |
| 3 | Repeat group (row 352) | A group with no review step is not sent, with no message; the summary line of page 3 still names it (`ui/WorkflowCreateDraft.kt:88-97`, `ui/screens/WorkflowCreateScreen.kt:403`) |
| 4 | Goal page (row 350) | An objective with no title is not sent, with no message (`ui/WorkflowCreateDraft.kt` draft body) |
| 5 | Steps page (row 351) | The first row of Assignee in a new step reads "Keep the current assignment"; it means no agent yet (`ui/screens/WorkflowTaskActionSheet.kt:204-221`) |
| 6 | Steps page (rows 351, 352) | A tap on a ninth outcome chip or an eleventh group step does nothing, with no message (`ui/screens/WorkflowCreateScreen.kt:266-278`, `:357-360`) |
| 7 | Steps page and save (rows 351, 353) | The phone takes 200 steps; a new workflow takes 50 tasks. A draft of 51 to 200 steps passes the review and is refused at the save with "The task limit would be exceeded." (`portal_backend/workflow_service.py:1869-1871`) |
| 8 | Review page (row 353) | The list "Fix these before saving" (`ui/screens/WorkflowCreateScreen.kt:406-409`) is never filled for a phone draft: the server lists blockers only for existing tasks, and each draft fault comes back alone as an error (`portal_backend/workflow_service.py:1489-1533`). The design draws the red banner, not the list |
| 9 | Review page (row 353) | The line "Saving will start work." (`ui/screens/WorkflowCreateScreen.kt:413`) cannot show: the server always answers that saving does not start work. Not drawn |
| 10 | Review page (row 353) | A field fault (an objective with an empty "Done when", a group of one step, an empty exit outcome) gives "Check the highlighted fields and review again. Nothing was saved." and no field is marked |
| 11 | Review page (row 353) | The plus button and the screen have no permission check: a viewer fills three pages and is refused at Review draft (`ui/screens/WorkflowsTab.kt:150-153`) |
| 12 | Save (row 353) | After "Check saved result" or "Retry same request" finds the save, the screen stays open with the draft and Save workflow is on again (`ui/screens/WorkflowDetailScreen.kt:289-290`) |
| 13 | Save (row 353) | After the refusal "The workflow draft or imported work changed. Review it again." the button still reads Save workflow; Review draft comes back only after a change to the draft (`ui/screens/WorkflowCreateScreen.kt:136-137`) |
| 14 | Steps page (row 351) | "Go to: {step}" lists each other step, but the server takes only a step that waits for this one ("A branch must lead to a step that waits for this one.") |
<!-- FAULTS-EDIT: add rows from the fork notes, numbered on -->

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
<!-- NOTES-EDIT: notes for the edit sheets from the fork notes -->

## 10. Accessibility

- Every button, chip, row and link is 44 pt or more in both directions.
- Text contrast in the Linear skin is as on the merged page: text 16.9:1 light and 15.7:1 dark; second-level text
  7.6:1 and 8.9:1; muted text 5.3:1 and 5.6:1. No dimmed text (difference 9).
- The page line reads "Page 1 of 3, Goal". An outcome chip is a check box. A route row is a button; its choices
  are a radio group. A row that is off reads its reason.
- The answer of a review and each notice are announced.
- At the largest text the bottom bar has two lines and the page scrolls under it.

## 11. Self-check before hand-off

<!-- SELF-CHECK: counts and the list of faults found, written after the full look -->
