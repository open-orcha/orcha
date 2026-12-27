# Changelog

User-visible changes to the `orcha` CLI. Format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
semver (0.x until the agent-suggestion path lands — Orcha#17). **Every PR that
ships a user-visible change adds a bullet under [Unreleased]**; cutting a
release renames that section to the version + date. The release workflow
publishes the tagged section as the GitHub Release notes and fails if it's
missing.

## [Unreleased]

- Workflows: a **Mobile App Release** template (intake, fix loop, coverage, full regression, your go/no-go with a
  proof pack, store submit and promote, store review watched for you, live check) in a template library with
  parameters, removable steps, project copies, import/export and "Run again" with the build bumped. New step kinds
  (person, gate, watch) finish through the engine's own path; irreversible steps wait for a gate in the same run;
  watch steps poll a project's status command (`state` JSON); stalled workflows are flagged; a dry run rehearses
  the whole release with only people deciding. A new Workflows UI (board, template gallery, one-line editor with a
  live check and one Start, a run page with the proof pack) in the Recipes motion language; the classic screens stay
  at `?classic=1`. Migration 105 (SQLite 035), additive. A watch step's status command runs on the computer that
  runs Orcha, so only a project owner can save or start one; it sees none of the portal's own settings or keys.
- Workflows: a blank workflow now opens a composer in the new style (one line of steps, Enter to add, paste a plan, loops and outcomes inline, live check, Save as draft or Save and start). Same draft, checks and create path as before.
- Mobile App Release v2: Release home pre-filled from the project's release inventory; a version and build per platform; Fix and resubmit through a new go-ahead; manual iOS release is a person step before the live check; round history in the run view; watch errors and owner-only states told apart; next-release ignores dry runs.
- Quality runs show a live Activity panel on the pending, live session and run pages: what the agent is doing now, what happened before and why it waits (device holder, time waited, a free device to switch to, Cancel), from the new `GET /api/qa/run-log`.
- Run pages no longer freeze on a slow portal: reads wait for their answer instead of being restarted, retry after failures, and catch up when the tab returns. "Can't reach Embodent" now takes repeated failures.
- Explorations count real findings as issues and show automatic measured checks (contrast, tap size) apart.
- Pair phones with a one-time code. **Settings > Devices & pairing** shows a code and a QR picture that work once, for
  five minutes, and connects the phone over an encrypted connection with its own key. The same page lists the paired
  phones with Remove, and turns phone access on or off at once; `orcha pair --on` and `--off` do the same. Every phone
  has to be paired again, with a new version of the iPhone or Android app. The portal itself now answers only on this
  computer (`http://localhost:<port>`); a browser on another computer cannot open it. A project with a tunnel for Slack
  needs `ORCHA_SLACK_PUBLIC_HOST` (docs/slack-integration.md). Hosted projects do not change.

### Added
- QA handoff: any agent or person can send a task to QA (`orcha qa request`, the `orcha-qa-request` skill, or the
  portal) with what to test and what to prove. The result comes back on the task's thread, wakes its agent,
  proves its lines in the evidence pack and notifies people (category QA). `on_fail: reopen` sends a failed
  task back with the findings, for a set number of rounds. A QA result never verifies a task.
- Workflow QA steps and triage: a step can be a QA or a triage step, with the presets "Build, QA, fix" and
  "Build, QA, triage, fix". Triage re-runs each failure at least three times and only confirmed blockers and
  majors go to the fix step. Flaky scenarios are quarantined, minor bugs go to the backlog, and a person's
  "not a bug" is remembered.

### Changed
- Tasks and workflows: a link to a task opens it also when the project has more than 1000 tasks, and the project owner
  can turn a workflow step's autonomy ON or OFF on the workflow page (other people see the switch locked, with the
  reason). `GET /api/containers/{cid}/tasks` takes an optional `task` filter.
- Claude Opus 5.6 (`claude-opus-5-6`) and Sonnet 5.6 (`claude-sonnet-5-6`) replace Opus 5.5 and
  Sonnet 5.5 in the model picker, with all five effort levels (low to max). Opus 5.6 is the default
  for agents that never picked a model, and the built-in LLM helper (onboarding, curation, vision)
  uses Sonnet 5.6 with its Opus option on Opus 5.6. Source: platform.claude.com models overview and
  effort page, 2026-12-21. An agent saved on Opus 5.5 or Sonnet 5.5 launches on its 5.6 successor at
  once and moves to it at the next idle boundary with its effort kept, recorded once. Runs, usage,
  config history and saved LLM settings on 5.5 are untouched and keep their readable names. The
  desktop cost estimate prices Opus 5.6 ($4 input / $20 output / $0.20 cache read per million
  tokens) and Sonnet 5.6 ($2 / $10 / $0.10), and now prices Sonnet 5.5 cache reads at the official
  $0.10 (was $0.20); desktop version 2.7.1. The web portal, iOS and Android apps read the list from
  the server.
- The Codex model picker offers only the newest Codex models: GPT-6.3 Astra, GPT-6.2 Sol,
  GPT-6.1 Terra and GPT-6 Luna (source: the installed Codex CLI's model list, 2026-12-14).
  GPT-6 Astra, GPT-5.6 Sol/Terra/Luna, GPT-5.5, GPT-5.4, GPT-5.4 mini and GPT-5.3 Codex Spark are
  removed. An agent saved on a removed model launches on its Codex replacement at once and moves
  to it at the next idle boundary, with the change recorded once; it never falls back to Claude.
  A project file saved with a removed Codex model imports that agent on the Codex replacement.
  Historical runs, usage and prices are untouched. The web portal, iOS and Android apps all read
  the list from the server.
- Fable 5.1 is no longer offered for new model selections. Saved agents move to the supported
  default at an idle launch boundary, with the change recorded once. Active runs and historical
  model labels, usage and cost estimates are preserved; Fable 5.2 remains available (GH #432).
- QA onboarding: a person's Run click now approves the agent's plan, so it goes straight on. Bringing your
  tests in is free and immediate: each one becomes a draft pointing at its file, with no agent. A stuck live
  pass says why, the cost shown is what the run really cost, and the estimate is realistic.

### Fixed
- A paused task now shows "Paused by <name>" and Resume in the portal (task page and task list). The portal dropped the pause it got from the server, so the page kept showing Pause. The label and button change as soon as the server confirms.
- QA onboarding no longer reads `.orcha-worktrees`, `.orcha`, `.claude` or git-ignored folders. A session that
  could not get a device is no longer listed as a failed run, and the Screen atlas uses the project's name.
- Desktop: the Mac app no longer keeps showing the macOS "would like to access data
  from other apps" prompt. It used to write the widget's status file into another
  team's App Group folder every 15 seconds. Now a small bundled helper, signed for the
  App Group (`FX6LQ4M698.orcha`, shared with the widget), asks macOS for that folder and
  writes the file; builds whose signing team does not own the group write nothing, and
  the app stops for the session if macOS denies access. Desktop version: 2.2.1 (GH #397).
- Failed automatic runs now wait 30 then 60 seconds before retrying, pause after three failures, and raise one Needs you request with the cause. Activity shows the actual provider error and lets a human resume after fixing it. Unfinished task runs lost in a notifier restart are requeued once; stopped, completed, and reassigned work is left alone. Desktop version: 1.2.1.
- Desktop: the menu-bar popover no longer stays an empty dark panel after its
  renderer process dies; the next click opens a fresh one (GH #347).
- Orcha's runtime files no longer show up in a project's `git status`. On every
  project start, `.orcha/` (the stack's database, the `.env` with the master key,
  GitHub tokens, logs) gets a `.gitignore` that ignores the folder, and the hidden
  `.claude/.orcha-*` files (notifier heartbeat, pid and log files, attachments,
  wake logs) are added to the repository's local `.git/info/exclude`. `git add -A`
  no longer stages the stack's secrets, and Claude Code sessions started afterwards
  no longer show the heartbeat and portal log as changed after nearly every
  command. Nothing tracked is touched (GH #366).

### Added
- Claude Fable 5.2 (`claude-fable-5-2`) is in the model catalog. The per-agent
  model picker offers it, the desktop Stats & Usage cost
  estimate prices it ($8 input / $40 output / $0.20 cache read per million
  tokens), and the built-in LLM utility client sends it the `tool_choice: auto`
  request shape because it rejects a forced `tool_choice`. Opus 5.5 stays the
  default model. Desktop version: 2.2.2.
- **QA for apps** (iOS, Android and web): agents can map an app, explore
  it, draft QA scenarios and check approved ones on a simulator, an emulator or a headless
  browser. `orcha qa enable` in a project gives its agents the `orcha-qa` tools (`orcha qa mcp`;
  install `orcha-cli[qa]`, check with `orcha qa doctor`); `orcha qa map build` reads the app's code
  into the map. New skills: `/orcha-qa-map`, `/orcha-qa-explore`, `/orcha-qa-draft`,
  `/orcha-qa-check`, `/orcha-qa-test-design`. The new **QA** project tab shows the map, the
  scenarios (a person approves each draft), the sessions with their findings ("File as task") and
  the apps; task detail shows a task's QA work. Setup: `docs/orcha-qa-setup.md`.
- Completed workflows now offer **Run again**, which creates a separate editable draft in the same project. Review its setup and explicitly choose Start; the original workflow and its history are kept (first slice of GH #364).
- Desktop: a local memory log at
  `~/Library/Application Support/Orcha/logs/memory.jsonl`. A minute after
  launch and then every 10 minutes it records the resident memory of each app
  process (main, the manager window, the tray popover, each portal, GPU), so
  slow growth shows up as a curve. At most about 2 MB on disk; nothing is sent
  anywhere (GH #347).
- **Bring agent changes into main / update a worktree from main** (GH #288).
  A human-triggered action per task worktree — in Settings › Agent worktrees,
  Code Space › Changes, the per-agent menu and `orcha worktrees bring-in |
  update-from-main` — that always shows a dry run first (files, conflicts,
  base-commit check, main's dirty files) and then lands the agent's delta in
  main's working tree as uncommitted changes (or merges its branch), with a
  named stash for your own uncommitted files, an explicit confirmation when
  main is on another branch, conflicts reported (and handed to the agent to
  resolve in its worktree) rather than applied, incremental repeat bring-ins,
  and the reverse direction. See `docs/agent-worktrees-bring-in.md`.
- `orcha portal` runs a project's portal as a plain host process from the
  installed CLI, with no portal container (first step of running Orcha without
  Docker, GH #258). Postgres still comes from the project's Docker `db` service
  for now, so on an existing project `docker compose -f .orcha/docker-compose.yml
  stop portal && orcha portal` serves the same UI on the same port. It binds
  127.0.0.1 unless `.claude/orcha.json` has `"bind": "lan"` (needed for phone
  pairing); `--host`/`--port` override. The CLI now depends on the portal's
  Python packages (FastAPI, uvicorn, psycopg, python-multipart, qrcode), and
  the Homebrew formula installs them as pinned source resources generated from
  `packaging/homebrew/resources.json` (`render_formula.py lock` refreshes it).

### Changed
- **Agents always work in their own worktree** (GH #288). The "Disable
  worktrees" project setting and the checkout carry it put on every worker,
  resident and live-terminal start are gone: a start is never paused on a
  refused carry any more (the "no runtime attached" failure class). Instead the
  worker starts in its destination and the task thread gets one notice naming
  the previous checkout that still holds uncommitted work. Migration 072 forces
  the setting off for existing projects.
- **Orcha runs without Docker or Postgres** (GH #258). A project's portal,
  wake daemon and terminal bridge run as ordinary background processes under
  `orcha serve`, kept alive by a login service (launchd on macOS, systemd on
  Linux), and all of its data lives in one SQLite file,
  `<project>/.orcha/orcha.db`. The recommended install is now the Mac app or
  `uv tool install orcha-cli`; Homebrew still works. Docker-era instructions
  moved to `docs/legacy-docker-runtime.md`.
  <!-- TODO(#258): `orcha serve`/`logs` confirmed (plan PR 6); the login service (`orcha service`, plan PR 10), `doctor`, `backup` and `migrate-runtime` are still unconfirmed. -->
- The product is now called **Embodent** (formerly Quorate). The portal's
  title, sidebar, pairing dialog, device page and every user-facing message
  say Embodent, and the portal carries the new Embodent mark (a figure split
  light | grey; near-black | grey in light mode) — in the sidebar, the pairing
  QR code's centre tile, favicons, the apple-touch icon and a new PWA manifest.
  The `orcha` CLI command, `ORCHA_*` env vars, API paths and the `orcha://`
  URL scheme are unchanged.
- Claude model catalog refreshed to the current generation. The per-agent
  model picker now offers Opus 5.5 and Sonnet 5.5, and
  Opus 5.5 is the default for agents that never picked a model; Fable 5,
  Opus 5 and Sonnet 5 stay selectable so existing agents keep their choice.
  The built-in LLM utility client (onboarding roster drafts, digest
  curation, attachment transcription) moves its Sonnet default to Sonnet 5.5
  and its Opus option from Opus 4.8 to Opus 5.5, and sends those models the
  forced-tool request shape they accept (`tool_choice: auto` plus a
  system-prompt instruction) instead of the forced `tool_choice` they reject
  with a 400.

### Deprecated
- The Docker-local runtime. Existing Docker projects keep running untouched;
  move each one with `orcha migrate-runtime` (your old Docker data is kept
  until you run `orcha migrate-runtime --purge-docker`). Docker support and
  `docs/legacy-docker-runtime.md` are removed one release later.

### Removed
- **The Verdikt integration is gone from Embodent.** Verdikt is now a separate product you
  download and use on its own; Embodent's built-in QA is the new **QA** project tab. Removed:
  Settings › Integrations › Verdikt, the Verdikt section and auto-fix loop on the verification
  gate and in task detail, the preview environments the notifier started for Verdikt runs, the
  background Verdikt check, the "Verdikt / evidence results" notification category, the
  desktop app's "Open in Verdikt" link handling and the Verdikt sections in the iOS and Android
  apps. The evidence pack (tests, changes, definition of done) stays. Every `/verdikt` API
  route is removed (`/api/containers/{cid}/verdikt…`, `/api/tasks/{tid}/verdikt…`,
  `/api/verdikt/previews/…`); an older mobile build that still calls them gets 404s, and saved
  notification settings that name the old category are read without it. The old Verdikt
  tables (migrations 058, 064, 068) are kept, so no data is lost.

### Fixed
- Workers stopped waking on task-thread and conversation posts once a run's
  recorded worktree AND its retained `orcha/*` branch were gone: the checkout
  carry gate (added 2026-09-20) tried to recover from the deleted branch, failed
  closed, and paused every later wake for that stream while re-posting "Run start
  paused…" to the task thread on every scan tick. A deleted commit-less branch now
  means "nothing to carry" and the wake proceeds; a genuine handoff failure holds
  the agent down for 5 minutes and posts the thread notice at most every 30 min.

- With worktrees disabled, a wake into a real developer checkout could crash the
  whole notifier tick (`UnicodeDecodeError` while diffing a non-UTF-8 ignored
  file) right after claiming the agent's lease, starving that agent for the lease
  TTL and then crashing again — silently under `--quiet`. Git output is now
  decoded byte-faithfully, the destination's dirtiness is decided from one
  `git status` instead of one `git diff` per ignored file (36k subprocesses on a
  checkout with a virtualenv), and a crashing candidate/conversation now releases
  its lease, is held down for 5 min, and is logged even in quiet mode.
- With worktrees disabled, a task wake whose previous worktree cannot be carried
  into the (dirty) main checkout now starts in main anyway and posts once where
  the previous checkout's files still are, instead of pausing every wake for
  good. With worktrees enabled the carry still fails closed.

### Added
- `orcha file-guard` — per-file edit lock for agents that share one checkout
  (project has "Disable worktrees" on). Registered as PreToolUse (waits for
  another session's lock on the same file, `ORCHA_FILE_LOCK_WAIT_SECS`, default
  600 s), PostToolUse and SessionEnd hooks; different files never wait on each
  other; `ORCHA_FILE_LOCK=0` disables. Locks live in `.git/orcha/file-locks`.
  Codex workers are covered too: the same guard is registered in
  `<project>/.codex/hooks.json` (Codex CLI ≥ 0.153 hooks), `apply_patch` calls
  lock every file the patch touches, and headless Codex runs pass
  `--dangerously-bypass-hook-trust` when the installed CLI supports it.
- Conversation lane, worktrees disabled: when a resident cannot move into the
  main checkout safely, Orcha now asks in the conversation instead of retrying
  silently — reply **discard** to drop the previous worktree's uncommitted
  changes and continue in main (committed work stays reachable under
  `orcha-discarded/*`), or re-enable worktrees to keep everything. The question
  is asked once; a "no" is answered once with the re-enable instruction.
- Shared-checkout guardrail: when worktrees are disabled and another agent is
  already working on a different task in the same main checkout, the wake posts
  one heads-up to the task thread asking to enable worktrees (once per task per
  6 h) and continues.
- PR #223 review + audit pass (cloud unification):
  - Container reset (`POST /api/containers/{cid}/reset`) now wipes the
    unification tables too (device tokens, Code Space threads/messages, wake
    backoff, push outbox, roster analysis) in FK-safe order — it previously
    failed with a ForeignKeyViolation once a device token or code thread existed.
  - Access model gaps closed: `GET /api/github/repos?cid=` is a member read of
    that project (it unlocked the project's saved PAT for any signed-in user);
    Code Space thread/message writes bind the proxy identity (viewers refused,
    claimed actors overridden); worktree file PUT / commit / push and GitHub
    propose refuse the viewer role; the wake-backoff listing is project-isolated.
  - Re-inviting a removed member reactivates their retired row instead of a
    permanent 409 lockout.
  - Auto-wake "Off" from the phones (which omit null keys) is now a disable,
    not a 422.
  - Worktree file read/write refuse a symlinked path that resolves outside the
    repo. Migration 045 is re-run tolerant (`IF NOT EXISTS`).
  - iOS: GitHub labels decode the `{name, color}` shape (real repo colors, legacy
    strings still accepted); Connect-repository passes the selected project so a
    saved PAT lists repos; the first message to an agent no longer fails to
    decode. Android: bearer tokens are keyed by origin (scheme+host+port), and
    the close-task blast radius decodes the server's real shape. Both phones now
    fill PR-row CI chips through the batch `…/github/checks` call.
  - Restored `.github/dependabot.yml`; added a shipping-path test for the React
    notification center.

### Added
- Downgrade guard on `orcha upgrade` (CLI and desktop app): the migration-chain
  tip is compared between the installed templates and the project's
  `.orcha/migrations` copy — an older CLI/app now refuses with "update the CLI
  first" instead of silently re-copying older templates over a newer portal
  (vanilla shell at `/`, 404 feature routes). `--allow-downgrade` overrides for
  deliberate rollbacks.
- PR human-attribution CLI capture: `orcha init --as` / `orcha connect --as`
  accept optional `--github <handle>` and `--git-email <email>`, stored on the
  human's agents row (mig 036/042) so agent-opened PRs credit the triggering
  human (`> 🧑 Triggered by @<handle>` blockquote + `Co-authored-by:` trailer;
  docs/agent-prs.md). Back-compatible: omitted → NULL → alias-only attribution.

### Changed
- Portal frontend rewritten in React 18 + TypeScript + Vite (all six pages,
  live terminal included) at full parity with the vanilla portal — same clean
  URLs, same `/api` contract, same Docker image shape. The vanilla HTML/JS
  files are removed; the built bundle ships in `static/dist/`. Includes a
  GitHub-style files-changed diff viewer on task runs and a
  downstream-extension seam (`frontend/src/extensions.ts`) for
  distribution-specific pages, nav entries, and settings sections.

### Fixed
- GitHub hub "Fix" dispatch no longer counts Orcha's own status comment as PR
  review feedback. Every dispatch posts a "🤖 Orcha started task ..." comment
  back on the PR, and GitHub counts it in the PR's conversation-comment total —
  so a second Fix click on the same PR handed the dispatched agent
  "1 review comment to address" that was really Orcha's own note. The Fix
  dispatch now nets Orcha-authored comments out of that count before composing
  the task's definition of done. The status comment itself is unchanged (it is
  useful to humans watching the PR), and inline code-review comments were never
  affected.
- Sandbox session continuity + path-identical mounts: each sandboxed wake's
  `~/.claude` (session transcripts, hook state) now persists on the host at
  `<workspace-root>/.orcha/agent-home`, so a resident conversation's pinned
  session can `--resume` across container restarts instead of always dying
  with "No conversation found with session ID" and surfacing an empty chat
  turn. Sandbox mounts are now **path-identical** (the workspace root is
  mounted at its real host path, `-w` is the actual spawn dir, and the
  container gets `ORCHA_WORKSPACE_ROOT`), which un-breaks git inside
  resident/task worktree wakes (their `.git` pointer files reference
  host-absolute paths) and lets the `gh` wrapper and git credential helper
  find the rotating `.orcha/github-token` from any spawn dir. The notifier is
  also resilient when a resume still fails: the empty result is never posted
  as a blank chat bubble — the pinned session is dropped and the resident
  reboots fresh once, re-servicing the same turn (a fresh boot that also
  produces nothing stamps a visible error turn instead). Requires a runner
  image rebuild (`orcha sandbox build-image`) for the updated `gh` wrapper.

### Added
- Agent→PR: sandboxed agents can branch, commit, push, and open GitHub PRs as
  the `orcha-cloud-app[bot]` App installation — never a human account. The
  runner image now ships the `gh` CLI plus a `/usr/local/bin/gh` wrapper that
  re-reads the workspace's rotating 1-hour installation token on every
  invocation (long resident sessions never hold a stale token); the box
  provisioner stamps the bot commit identity (workspace-local
  `user.name`/`user.email`) on cloned repos; and repo-credentialed workspaces
  get a standing "Working with the repository" persona block (branch
  `orcha/<task-slug>` → push → `gh pr create`; merge is always human). See
  `docs/agent-prs.md`.
- Metrics page (`/metrics`, in the portal nav): usage and estimated spend per
  agent — stat cards (est. cost with an honest "estimated, N of M runs reported
  cost" caption, runs, humanized sandbox compute, tasks completed/verified), a
  per-agent cost table with a pure-CSS proportion bar, and a daily activity
  sparkline over a 7/30-day window. Backed by one aggregate endpoint,
  `GET /api/containers/{cid}/metrics?days=`, which prefers daemon-recorded run
  usage and falls back to parsing each run's captured stream-json tail
  (`docs/metrics.md`).
- Per-device bearer tokens for Orcha Cloud: the iOS app pairs via GitHub OAuth in a
  browser sheet (`/auth/device` mints a token tied to the signed-in member and hands
  it over through the `orcha://` URL scheme), and the perimeter's new wildcard bearer
  lane validates tokens against the portal (`GET /api/auth/check`) and forwards the
  member's verified GitHub identity upstream — phone requests are attributed to the
  human who paired the device. Tokens are stored hash-only, listable, and revocable
  (owner: anyone's; member: their own); the exact-match team token stays first in the
  Caddyfile as the break-glass lane (`docs/device-tokens.md`).
- Sandbox wake mode (opt-in via `orcha sandbox on`): agent wakes run inside
  isolated, resource-capped Docker containers instead of directly on the host,
  and survive daemon restarts instead of being orphaned by them. Per-run
  metering rides the existing `worker_runs` table. New `orcha sandbox`
  CLI (`on` / `off` / `status` / `build-image`); see `docs/sandbox-mode.md`.
- GitHub-aware project dashboard: the portal home page shows the workspace's bound
  GitHub repo (or a Connect-repo modal listing the GitHub App installation's repos)
  and persists the binding; self-hosters without the App see a graceful off state
  (`docs/github-dashboard.md`).
- Collab v1: the portal's acting human is now a verified GitHub identity behind the
  cloud OAuth proxy (opt-in `ORCHA_TRUST_PROXY_USER=1`; the first arrival claims the
  founding "root" human), owners invite/manage project members from Settings →
  Members (roles, pending invites, retire-style removal), and owners can name a
  task's reviewer — surfaced on the task detail and de-emphasized for everyone else
  in the home queue. Self-hosters without a proxy see no behavior change
  (`docs/collab.md`).

## [0.5.0] - 2026-07-20

### Added
- Per-agent reasoning effort: pick an effort level (low → xhigh) alongside an
  agent's model, and its workers launch with it (Orcha#51).
- Autonomy and the Event-notifier are now separate, independently toggled
  controls in the web portal and the Android and iOS apps (Orcha#148).
- Agents can schedule a task-scoped self-wake that restores their saved context
  when it fires (Orcha#122).
- Task links in requests, conversations, and thread messages are clickable in
  the iOS and Android apps; the desktop app reuses the existing portal window
  for same-origin task links (Orcha#140).
- Work-shaped info requests are auto-promoted into task requests, so real work
  gets tracked instead of being answered away (Orcha#71).
- Portal: an opt-in "Swiss" design skin (selectable from Settings) and a
  collapsible sidebar.

### Fixed
- Worker continuity (Orcha#110): a task worker's worktree and uncommitted work
  now survive across wakes instead of restarting from origin/main.
- One wake drains all handleable notifications instead of just the first
  (Orcha#58), and a drain turn can no longer swallow the answer event that
  unblocks the agent's own task (Orcha#72).
- Task attribution: a worker session that spans multiple tasks now narrates on
  every task it touched (Orcha#144, Orcha#83), and agents' "Now" labels are
  accurate again (Orcha#125, Orcha#126).
- A claimed-but-nonexistent "task created/started" report now hard-fails loudly
  at session end instead of being narrated as success (Orcha#152).
- Orphaned notifier daemons self-terminate when their container is gone
  (Orcha#36), and switching a live agent's model recycles the warm session so
  the next reply actually uses the new model (Orcha#88).
- Portal: resolved 22 CodeQL alerts (path containment, no error-body leaks).

### Docs
- `orcha-listen` is documented as the default event-loop primitive for agents
  (Orcha#160).

## [0.4.0] - 2026-07-04

### Added
- Native mobile companion apps for iOS and Android (Orcha#30): pair your phone by
  scanning a QR code, then read your tasks and requests, watch a live run-log
  feed, create tasks, and nudge or close any request from your phone.
- Portal: a mobile-pairing QR modal, so connecting a phone is a single scan.
- Separate conversation and work lanes (Orcha#90, Orcha#91): chatting with an
  agent and assigning it work are now distinct, and a conversation can hand off a
  task directly.
- Claude Sonnet 5 is now offered in the model picker.
- Agents recognize review verdicts when they wake, so review hand-offs move
  forward without a human re-explaining the outcome.

### Fixed
- Notifier no longer folds active-task wakes into the resident drain, so a busy
  agent's task wakes aren't dropped.
- Portal: task threads no longer get stuck on "Loading thread…" — a repaint
  guard misfired on pre-filled protocol fields (Orcha#74).
- Android: creating a task no longer double-fires on a fast double-tap
  (Orcha#124).

## [0.3.0] - 2026-06-30

### Added
- xAI / Grok support: Grok is now a selectable LLM provider, and you can store a
  per-provider xAI / Grok API key from the Settings page. All provider keys
  (including Anthropic) now live in one place.
- Set a task's collaboration protocol at creation time, so agents bind to the
  right conventions from their first turn.
- Standalone, state-routed request nudge — wakes whoever owns the next action on
  a request — and humans can now close any open or answered request.

### Fixed
- Worker watchdog: a runtime-aware liveness probe no longer hard-kills healthy
  Codex workers, and a stalled-but-still-alive worker is checkpoint-respawned
  instead of being abandoned at the hard cap.
- Agent wake-up: claiming a task now surfaces the full task body (description +
  definition of done), not just the title, and a turn-budget gate that could
  429 an agent off its own ready task has been removed.
- Portal: a retry button appears when a task thread fails to load, plus topbar
  layout, search field, and autonomy-pill alignment fixes.

### Docs
- README: added Anthropic API-key setup steps to the install guide and a note
  that buying API credit reduces token usage.

## [0.2.0] - 2026-06-11

### Added
- `orcha --version`.
- Private Homebrew distribution: `brew tap open-orcha/orcha
  git@github.com:open-orcha/homebrew-orcha.git && brew install
  open-orcha/orcha/orcha`. Python arrives as a hidden brew dependency.
- `orcha update` self-upgrades a Homebrew-managed CLI (`brew upgrade`) before
  updating the project — one command for CLI + templates + portal + DB.
  Versioned installs (`orcha@X.Y.Z`) are treated as pins and never moved.
- Tag-driven release workflow: build + smoke test + GitHub Release + tap
  formula bump, including a frozen `orcha@X.Y.Z` formula per release for
  downgrades.

### Changed
- First versioned release. Everything before 0.2.0 was installed from a
  source clone (`uv tool install --from ... orcha-cli`).
