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

Design language: the app's default **Linear** skin and the parts the iPhone app has today (`LSegmented`, `LChip`,
`LSearchField`, `LCard`, `LButton`, `Banner`, `LEmptyState`, sheets with a navigation bar). No new colours.

## 1. Screen list

<!-- TABLE-1 -->

Each row of the table, and the boards that draw it:

<!-- TABLE-COVER -->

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
   the server's reason.
8. **The same for iPhone and Android:** states, wording, order of the parts of each screen, and what each tap does.

## 4. Words

Every word in the frames is the Android word, with these exceptions:

| Where | iPhone word | Why |
|---|---|---|
| Bar of a sheet | "Done" (task sheet, Workflow actions), "Close" (action sheets) | Android has a Close icon or a Close button. "Close" is the Android word; "Done" is the iPhone word for a sheet that only shows data |
| Workflow link chip (row 388) | "Open workflow · {title}", "Open workflow {first 8 characters of the id}", "Open Workflows" | New on both apps. Follows the task chip "Open task · {title}". Android must use the same words |
| Task page, verification card | "See full review", "Reject…", "Accept" | The card the iPhone app has today. It only shows for a task that is in no workflow |

<!-- WORDS-MORE -->

## 5. States on every board

"see board notes" = the board has no such state; the Notes line over the board says why.

<!-- TABLE-5 -->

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
<!-- DIFF-MORE -->

## 7. Faults that both apps have today

The design keeps these the same as Android, as the task asks. Each one needs one fix on both apps.

| # | Where | Fault |
|---|---|---|
| 1 | Discussion in the task sheet (row 349) | A thread that cannot be read stays on "Loading the thread…". No error words, no retry |
| 2 | Discussion without a paired person (row 349) | The field and Send are not there, with no reason |
| 3 | Saved evidence (row 348) | The reason of a missing set is a server code (`required_evidence_unavailable`, `evidence_missing`), shown as it is |
| 4 | Saved evidence (row 348) | "Load earlier evidence" that fails shows nothing |
| 5 | Unclear save (row 356) | After "Saved" from Check saved result the action sheet stays open with its confirm button on (the same request cannot save twice) |
<!-- FAULTS-MORE -->

## 8. New API asks

None. Every screen uses routes that exist in `/openapi.json` today. The routes are on each board, in the API line.
Row 388 (workflow link) needs no route: it is link handling in the two apps.

## 9. Notes for Ethan (iPhone build)

1. Build order: the list and the page (read), the task sheet, the shared action sheet, then each action, then
   the review and decide sheets. The shared action sheet (board `action-sheet`) and the save notice (board
   `unclear-save`) are one component each: every action uses them.
2. Take every state label, blocker, warning and reason from the server answer. Do not write a table of them in the app.
3. The app's own sentences are in `domain/WorkflowLogic.kt:128-176` (`ACTION_MESSAGES`) on Android. Use the same
   sentences, word for word.
4. One idempotency key for each open action sheet, used again for each retry (Android: `"android-" + UUID`; iPhone: `"ios-" + UUID`).
5. An action sheet must refuse to close while a save runs or is unclear (`interactiveDismissDisabled`), and show
   "Still saving — keep this sheet open." on a swipe-down try.
6. The task page hides Reassign…, Close task… and the verification card while the membership check runs, when it
   failed, and for a task in a workflow (board `task-page`).
7. The route graph is read-only: pan, pinch (0.4 to 3), tap on a node. No legend, as on Android.
<!-- ETHAN-MORE -->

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
- The iPhone alert and the tab bar are drawn by iOS with the system's colours and sizes.

## 11. Self-check before hand-off

<!-- SELF-CHECK -->
