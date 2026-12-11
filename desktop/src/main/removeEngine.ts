/** "Remove project…" — take one project out of Embodent, cleaning up everything it owns.
 *
 *  Levels (shared/types RemoveOptions):
 *  - default ("Remove from Embodent"): stop the host daemons (notifier + terminal bridge, and
 *    their pid files), remove the stack's containers including its `orcha-run-*` sandboxes,
 *    its network and its project-specific portal image. KEEPS the data volume and every file,
 *    so adding the folder again (same compose name → same `<project>_pgdata`) brings it back.
 *  - `deleteData`: additionally removes the stack's volumes (`down -v`) — irreversible.
 *  - `removeFiles`: additionally removes Embodent's own files from the folder (never the
 *    user's code, their own .claude content or the git repo; worktrees with uncommitted
 *    changes and branches with unmerged work are kept, with a warning).
 *
 *  Every docker call is an argv array (never a shell string) naming exact resources selected
 *  by projectCleanup.ts. Electron-free, deps injected — removeEngine.test.ts. */
import path from 'node:path'
import type { RemoveOptions, RemovePhase, RemovePlan, RemoveResult, StackRuntime } from '../shared/types'
import { killLingeringDaemons, nodeProcessDeps, type ProcessDeps } from './daemonCleanup'
import { classifyFolder, removeOne, saveOutput } from './agentWorktrees'
import {
  COMMAND_FILE,
  IMAGES_FORMAT,
  LABELED_FORMAT,
  MAYBE_EMPTY_DIRS,
  ORCHA_DIRS,
  ORCHA_FILES,
  PS_FORMAT,
  SAFE_PROJECT,
  SKILL_DIR,
  folderBelongsTo,
  folderPidFiles,
  homePidFile,
  isQuorateBranch,
  isSafeFolder,
  nativeFolderBelongsTo,
  parseContainers,
  parseDiskSizes,
  parseImages,
  parseLabeled,
  parseWorktrees,
  projectContainers,
  projectImages,
  projectNetworks,
  projectSandboxes,
  projectVolumes,
  quorateWorktrees,
  stripManagedHooks,
  type ContainerInfo,
  type WorktreeEntry
} from './projectCleanup'

const STDERR_TAIL = 500

export type PathKind = 'dir' | 'file' | 'missing' | 'unreadable'

export interface RemoveFs {
  readText(p: string): string | null
  exists(p: string): boolean
  /** Bytes of a file, or of everything under a directory; null when missing / unreadable.
   *  Optional: without it the dialog shows native data without a size. */
  size?(p: string): number | null
  listDir(p: string): string[] | null
  /** True when `p` itself is a symbolic link (the link is not followed). */
  isSymlink(p: string): boolean
  /** `p` with every symbolic link resolved; null when it does not exist. */
  realPath(p: string): string | null
  /** What is at `p`, links followed. 'missing' only when it is certain that nothing is there;
   *  'unreadable' when the system does not let the place be looked at (no permission, a loop). */
  kind(p: string): PathKind
  /** The text of the symbolic link `p` itself (one step, not followed); null when it cannot be read. */
  readLink(p: string): string | null
  writeText(p: string, text: string): void
  /** Write `text` to `p` in one step. A symbolic link at `p` is replaced by a real file; what
   *  the link pointed at is not touched. Optional: without it the link is removed, then written. */
  replaceText?(p: string, text: string): void
  /** Recursive remove (missing is fine). A symbolic link goes as a link: never what it points at. */
  rmrf(p: string): void
  /** Single-file remove (missing is fine). */
  rmFile(p: string): void
  /** Remove a directory only when it is empty (never throws). */
  rmdirIfEmpty(p: string): void
}

export interface RemoveDeps {
  /** `docker <args>` with a Finder-safe PATH and a neutral cwd (never a project's). */
  docker(args: string[]): Promise<{ stdout: string }>
  /** A host tool (`orcha`, `git`) run in `cwd`. Rejects on a nonzero exit / missing binary. */
  run(cmd: string, args: string[], cwd: string): Promise<{ stdout: string }>
  fs: RemoveFs
  home: string
  processDeps?: ProcessDeps
  log?(line: string): void
}

/** A docker failure in plain terms: daemon down → DOCKER_UNAVAILABLE, else the stderr tail. */
export function dockerFailure(err: unknown): { code: 'DOCKER_UNAVAILABLE' } | { code: 'COMPOSE_FAILED'; stderr: string } {
  const e = err as { code?: unknown; stderr?: unknown; message?: unknown } | null
  const stderr = String(e?.stderr ?? e?.message ?? '')
  if (e?.code === 'ENOENT' || /Cannot connect to the Docker daemon|Is the docker daemon running|docker daemon is not running|error during connect/i.test(stderr)) {
    return { code: 'DOCKER_UNAVAILABLE' }
  }
  return { code: 'COMPOSE_FAILED', stderr: stderr.slice(-STDERR_TAIL) }
}

interface Inventory {
  containers: ContainerInfo[]
  sandboxes: ContainerInfo[]
  networks: string[]
  volumes: string[]
  images: string[]
}

async function inventory(project: string, cid: string | null, deps: RemoveDeps): Promise<Inventory> {
  try {
    const [ps, vols, nets, imgs] = await Promise.all([
      deps.docker(['ps', '-a', '--no-trunc', '--format', PS_FORMAT]),
      deps.docker(['volume', 'ls', '--format', LABELED_FORMAT]),
      deps.docker(['network', 'ls', '--format', LABELED_FORMAT]),
      deps.docker(['images', '--format', IMAGES_FORMAT])
    ])
    const all = parseContainers(ps.stdout)
    return {
      containers: projectContainers(all, project),
      sandboxes: projectSandboxes(all, project, cid),
      networks: projectNetworks(parseLabeled(nets.stdout), project),
      volumes: projectVolumes(parseLabeled(vols.stdout), project),
      images: projectImages(parseImages(imgs.stdout), project)
    }
  } catch (err) {
    throw dockerFailure(err)
  }
}

const EMPTY_INVENTORY: Inventory = { containers: [], sandboxes: [], networks: [], volumes: [], images: [] }

const hasDockerItems = (inv: Inventory): boolean =>
  inv.containers.length + inv.sandboxes.length + inv.networks.length + inv.volumes.length + inv.images.length > 0

/** A no-Docker project never needs Docker (GH #289). Items left from before a move off Docker
 *  are listed when Docker answers; when it does not, there is nothing to act on. */
async function leftoverInventory(project: string, cid: string | null, deps: RemoveDeps): Promise<Inventory> {
  try {
    return await inventory(project, cid, deps)
  } catch {
    return EMPTY_INVENTORY
  }
}

interface FolderFacts {
  folder: string | null
  /** The folder demonstrably belongs to this project (safe to `orcha down` / clean). */
  matches: boolean
  cid: string | null
}

function folderFacts(project: string, folder: string | null, fs: RemoveFs, runtime: StackRuntime = 'docker'): FolderFacts {
  if (!isSafeFolder(folder)) return { folder: null, matches: false, cid: null }
  const compose = fs.readText(path.join(folder, '.orcha', 'docker-compose.yml'))
  const cfgText = fs.readText(path.join(folder, '.claude', 'orcha.json'))
  let cid: string | null = null
  try {
    const cfg = JSON.parse(cfgText ?? 'null') as { current_container_id?: unknown } | null
    if (typeof cfg?.current_container_id === 'string' && cfg.current_container_id) cid = cfg.current_container_id
  } catch {
    cid = null
  }
  const matches = runtime === 'native' ? nativeFolderBelongsTo(project, folder, cfgText) : folderBelongsTo(project, compose, cfgText)
  return { folder, matches, cid: matches ? cid : null }
}

/** `a` is `b`, or lies below it. */
const within = (a: string, b: string): boolean => a === b || a.startsWith(b.endsWith(path.sep) ? b : `${b}${path.sep}`)

/** `p` with every symbolic link resolved, also when its last parts do not exist. A path that
 *  exists is resolved by the system as written (a `..` after a link is not shortened first). */
function canonical(fs: RemoveFs, p: string): string {
  const direct = fs.realPath(p)
  if (direct !== null) return direct
  let cur = path.resolve(p)
  const tail: string[] = []
  for (;;) {
    const real = fs.realPath(cur)
    if (real !== null) return path.join(real, ...tail)
    const parent = path.dirname(cur)
    if (parent === cur) return path.resolve(p)
    tail.unshift(path.basename(cur))
    cur = parent
  }
}

/** Where the directory entry `p` really is: its parent resolved, its own name as written. */
const entryPath = (fs: RemoveFs, p: string): string => path.join(canonical(fs, path.dirname(p)), path.basename(p))

/** How many directory entries the search for links below kept data may read (see linkTargets). */
export const KEEP_WALK_LIMIT = 20_000

/** How many links one path may go through (the system's own limit is lower). */
const MAX_LINK_HOPS = 40

/** The way from the path `start` to where it really is, one part at a time, as the system
 *  goes: every link entry on the way (each as its real parent plus its own name), also the links
 *  in the folders above `start`. A `..` is taken where it stands: it is the parent of the place
 *  the parts before it really lead to, so a link text is never shortened before its links are
 *  followed. `stops` are the folders a `..` step leaves: they must stay for the way to work.
 *  `ok` is false when a link on the way cannot be read or the way does not end. */
function linkChain(fs: RemoveFs, start: string): { links: string[]; stops: string[]; ok: boolean } {
  const links: string[] = []
  const stops: string[] = []
  const parts = (text: string): string[] => text.split(path.sep).filter((s) => s !== '' && s !== '.')
  const top = (abs: string): string => path.parse(abs).root
  const abs = path.isAbsolute(start) ? start : `${process.cwd()}${path.sep}${start}`
  let cur = top(abs)
  let todo = parts(abs.slice(cur.length))
  while (todo.length > 0) {
    const part = todo.shift() as string
    if (part === '..') {
      if (path.dirname(cur) !== cur) stops.push(cur)
      cur = path.dirname(cur)
      continue
    }
    const next = path.join(cur, part)
    if (!fs.isSymlink(next)) {
      cur = next
      continue
    }
    const text = fs.readLink(next)
    if (text === null || text === '' || links.length >= MAX_LINK_HOPS) return { links, stops, ok: false }
    links.push(next)
    if (path.isAbsolute(text)) {
      cur = top(text)
      todo = [...parts(text.slice(cur.length)), ...todo]
    } else {
      todo = [...parts(text), ...todo]
    }
  }
  return { links, stops, ok: true }
}

/** The link entry `p` with its parent resolved and its name as the disk has it (a link text can
 *  name a folder in another letter case on a Mac). */
function diskEntry(fs: RemoveFs, p: string): string {
  const dir = fs.realPath(path.dirname(p)) ?? path.dirname(p)
  const name = path.basename(p)
  const names = fs.listDir(dir) ?? []
  const same = (n: string): string => n.normalize('NFC').toLowerCase()
  return path.join(dir, names.includes(name) ? name : (names.find((n) => same(n) === same(name)) ?? name))
}

/** Where the links below the kept places `paths` lead, every link resolved: kept data can have
 *  its content somewhere else through a link (a backup or a saved report that is a link into
 *  the attachments folder), and that content is kept data too. Every kept place is read, and
 *  every directory a link leads to (each place once, so a loop of links ends).
 *  A link can lead to its content through other links (a saved report that is a link to
 *  `.orcha/via/report.md`, where `via` is a link to a folder): each link on that way that is
 *  inside the project `root` is in `links`, because the content cannot be reached without it.
 *  The same for the links in the folders above a kept place (`.orcha` can be a link to a
 *  link). `stops` are the folders inside `root` that a `..` on such a way leaves.
 *  `complete` is false when the answer is not certain: there are more than KEEP_WALK_LIMIT
 *  entries to read, a folder cannot be read, or a link cannot be followed for a reason other
 *  than "nothing is there". A cleanup must then delete nothing. */
function linkTargets(
  fs: RemoveFs,
  paths: string[],
  root: string | null
): { targets: string[]; links: string[]; stops: string[]; complete: boolean } {
  const targets = new Set<string>()
  const links = new Set<string>()
  const stops = new Set<string>()
  const seen = new Set<string>()
  let left = KEEP_WALK_LIMIT
  let certain = true
  /** Where the path `p` really is; null when nothing is there. */
  const follow = (p: string): string | null => {
    const chain = linkChain(fs, p)
    left -= chain.links.length
    if (root !== null) {
      for (const link of chain.links) {
        const entry = diskEntry(fs, link)
        if (within(entry, root)) links.add(entry)
      }
      for (const stop of chain.stops) {
        const entry = diskEntry(fs, stop)
        if (within(entry, root)) stops.add(entry)
      }
    }
    const real = fs.realPath(p)
    if (!chain.ok || (real === null && fs.kind(p) !== 'missing')) certain = false
    return real
  }
  const walk = (real: string): void => {
    if (left < 0 || seen.has(real)) return
    seen.add(real)
    const names = fs.listDir(real)
    if (names === null) {
      // A file has no entries. A folder that cannot be read can hold links nobody can see.
      const kind = fs.kind(real)
      if (kind === 'dir' || kind === 'unreadable') certain = false
      return
    }
    for (const name of names) {
      if (--left < 0) return
      const child = path.join(real, name)
      if (!fs.isSymlink(child)) {
        walk(child)
        continue
      }
      const target = follow(child)
      if (target === null) continue // a link that leads nowhere
      targets.add(target)
      walk(target)
    }
  }
  for (const p of paths) {
    if (!fs.exists(p) && !fs.isSymlink(p)) {
      // Nothing there is fine. A place that cannot be looked at is not known to be empty.
      if (fs.kind(p) === 'unreadable') certain = false
      continue
    }
    // From the path as written (a `..` in it stays where it is): a link in a folder above the
    // kept place is on the way too.
    const real = follow(path.isAbsolute(p) ? p : path.resolve(p))
    if (real !== null) walk(real)
  }
  return { targets: [...targets], links: [...links], stops: [...stops], complete: certain && left >= 0 }
}

const presentPaths = (fs: RemoveFs, paths: string[]): string[] => paths.filter((p) => fs.exists(p) || fs.isSymlink(p))

/** The links below the kept places `paths` could all be read and followed (see linkTargets). */
const keepComplete = (fs: RemoveFs, paths: string[]): boolean => linkTargets(fs, paths, null).complete

/** What a cleanup must not delete. */
interface Keep {
  /** Kept places: each one and everything below it. */
  whole: string[]
  /** Link entries on the way to kept places: the entry itself only. What is written below a
   *  link is somewhere else, and that place is in `whole` when it is kept. */
  links: string[]
}

const NO_KEEP: Keep = { whole: [], links: [] }

/** What a cleanup must not delete, as written and with links resolved, what the links below it
 *  lead to, and the links inside the project `root` on the way there. Only what exists counts.
 *  When that cannot be established for certain (see linkTargets), everything counts as kept: a
 *  cleanup then deletes nothing. */
function keepInfo(fs: RemoveFs, paths: string[], root: string | null): { keep: Keep; complete: boolean } {
  const present = presentPaths(fs, paths)
  const below = linkTargets(fs, paths, root)
  const whole = [...present.flatMap((p) => [path.resolve(p), entryPath(fs, p), canonical(fs, p)]), ...below.targets]
  // A folder that a `..` leaves must stay a folder. One that holds kept data or a kept link
  // stays anyway (a cleanup empties a folder around them, it never removes it), and so does
  // one inside kept data; any other is kept whole.
  for (const stop of [...below.stops].sort((a, b) => b.length - a.length)) {
    if (![...whole, ...below.links].some((k) => within(k, stop)) && !whole.some((k) => within(stop, k))) whole.push(stop)
  }
  if (!below.complete) whole.push(path.parse(path.resolve(paths[0] ?? path.sep)).root)
  return { keep: { whole: [...new Set(whole)], links: below.links }, complete: below.complete }
}

const keepSet = (fs: RemoveFs, paths: string[], root: string | null): Keep => keepInfo(fs, paths, root).keep

/** Every place `p` can be: as written, with its parent resolved, with all links resolved. */
const forms = (fs: RemoveFs, p: string): string[] => [path.resolve(p), entryPath(fs, p), canonical(fs, p)]

/** `p` is kept data or lies inside kept data (also when a link leads there), or is a kept link. */
const insideKept = (fs: RemoveFs, p: string, keep: Keep): boolean =>
  forms(fs, p).some((h) => keep.whole.some((k) => within(h, k)) || keep.links.includes(h))

/** `p` is kept data, lies inside kept data, or kept data or a kept link is below it (through a
 *  link or not). */
function holdsKept(fs: RemoveFs, p: string, keep: Keep): boolean {
  const here = forms(fs, p)
  return here.some((h) => keep.whole.some((k) => within(k, h) || within(h, k)) || keep.links.some((l) => within(l, h)))
}

/** `p` is really inside the project `root`: the place its directory entry is in, and (when
 *  `follow`) the place its content is in once every link is resolved. */
const insideRoot = (fs: RemoveFs, p: string, root: string, follow = false): boolean =>
  within(entryPath(fs, p), root) && (!follow || within(canonical(fs, p), root))

type Removal = 'removed' | 'partial' | 'kept' | 'outside'

/** Delete `p` (a file or a directory tree) from the project `root`, with two guarantees (GH #289):
 *  - nothing in `keep` is deleted: an entry that is kept data or lies inside it (as written or
 *    through a link) is left, a directory that holds kept data is emptied around it, and a
 *    symbolic link that leads to kept data is left whole (the link is never walked);
 *  - nothing outside `root` is deleted: an entry reached through a linked parent is left. */
function guardedRemove(fs: RemoveFs, p: string, keep: Keep, root: string, file = false): Removal {
  if (!insideRoot(fs, p, root)) return 'outside'
  if (!holdsKept(fs, p, keep)) {
    if (file) fs.rmFile(p)
    else fs.rmrf(p)
    return 'removed'
  }
  if (fs.isSymlink(p) || insideKept(fs, p, keep)) return 'kept'
  const children = fs.listDir(p)
  if (children === null) return 'kept'
  for (const child of children) guardedRemove(fs, path.join(p, child), keep, root)
  return 'partial'
}

/** What a no-Docker project keeps on disk (orcha-cli: cli_runtime_mode.db_path, cli_service
 *  plist_path, cli_serve state.json). `folder` is null when it is unknown or not this project's. */
interface NativeFacts {
  /** The SQLite database and its `-wal` / `-shm` companions (absolute; may not exist). When the
   *  configured path is a symbolic link, the file behind it and its companions follow. */
  dbPaths: string[]
  /** The files behind a database path that is a symbolic link (also part of `dbPaths`). */
  backing: string[]
  attachments: string | null
  backups: string | null
  /** `~/Library/LaunchAgents/io.openorcha.<name>.plist` (the start-at-login service). */
  plist: string
  /** The background processes a running `orcha serve` reports. */
  services: string[]
}

function nativeFacts(folder: string | null, projectShort: string, deps: RemoveDeps): NativeFacts {
  const { fs } = deps
  const plist = path.join(deps.home, 'Library', 'LaunchAgents', `io.openorcha.${projectShort}.plist`)
  if (!folder) return { dbPaths: [], backing: [], attachments: null, backups: null, plist, services: [] }
  let raw: unknown = null
  try {
    raw = (JSON.parse(fs.readText(path.join(folder, '.claude', 'orcha.json')) ?? 'null') as { db_path?: unknown } | null)?.db_path
  } catch {
    raw = null
  }
  let db = typeof raw === 'string' && raw ? raw : path.join('.orcha', 'orcha.db')
  if (db === '~' || db.startsWith('~/')) db = `${deps.home}${db.slice(1)}`
  if (!path.isAbsolute(db)) db = `${folder}${path.sep}${db}`
  // A `..` in the set path means what the system says (the CLI opens the path as written): it
  // is the parent of the place the parts before it really lead to, and a link before it changes
  // that. So such a path stays as written, and the links on its way are kept with the data.
  if (!db.split(path.sep).includes('..')) db = path.normalize(db)
  // `orcha down -v` unlinks the configured path. When that path is a link, the database is the
  // file behind it (SQLite keeps the -wal / -shm files next to that file).
  let backing: string[] = []
  if (fs.isSymlink(db)) {
    const real = canonical(fs, db)
    backing = [real, `${real}-wal`, `${real}-shm`]
  }
  const dbPaths = [...new Set([db, `${db}-wal`, `${db}-shm`, ...backing])]
  let services: string[] = []
  try {
    const st = JSON.parse(fs.readText(path.join(folder, '.orcha', 'state.json')) ?? 'null') as { status?: unknown; children?: unknown } | null
    if (st?.status === 'running' && st.children && typeof st.children === 'object') services = Object.keys(st.children as object)
  } catch {
    services = []
  }
  return {
    dbPaths,
    backing,
    attachments: path.join(folder, '.claude', '.orcha-attachments'),
    backups: path.join(folder, '.orcha', 'backups'),
    plist,
    services
  }
}

/** What guardedRemove does with the single file `p`, without doing it. */
const fileFate = (fs: RemoveFs, p: string, keep: Keep, root: string): 'removed' | 'kept' | 'outside' =>
  !insideRoot(fs, p, root) ? 'outside' : holdsKept(fs, p, keep) ? 'kept' : 'removed'

/** What a pid-file cleanup must never delete: the project's data and the files that prove the
 *  folder is the project's (a pid path can be a link to any of them). */
function pidKeep(fs: RemoveFs, folder: string | null, nf: NativeFacts | null): Keep {
  if (!folder) return NO_KEEP
  return keepSet(
    fs,
    [
      path.join(folder, '.claude', 'orcha.json'),
      path.join(folder, '.orcha', 'docker-compose.yml'),
      path.join(folder, '.orcha', 'saved-output'),
      ...(nf ? [...nf.dbPaths, ...(nf.backups ? [nf.backups] : []), ...(nf.attachments ? [nf.attachments] : [])] : [])
    ],
    canonical(fs, folder)
  )
}

interface PidFile {
  path: string
  /** As the dialog names it. */
  name: string
  fate: 'removed' | 'kept' | 'outside'
}

/** The daemon pid files a stopped project left behind, and what a removal does with each
 *  (GH #289). Two ownership rules:
 *  - in the folder (`.claude/.orcha-*.pid`): deleted only where the file really is in the
 *    project folder and is not kept data. A linked `.claude` puts these files in a folder that
 *    is not this project's, so they are left ('outside');
 *  - in the home folder (`~/.orcha/notifier-<container id>.pid`): not in the project folder on
 *    purpose. The container id in its name is what makes it this project's, so there is no
 *    folder boundary; it is left only when a link makes it kept data. */
function pidFiles(folder: string | null, cid: string | null, deps: RemoveDeps, nf: NativeFacts | null): PidFile[] {
  const { fs } = deps
  const present = (p: string): boolean => fs.exists(p) || fs.isSymlink(p)
  const keep = pidKeep(fs, folder, nf)
  const out: PidFile[] = []
  if (folder) {
    const root = canonical(fs, folder)
    for (const p of folderPidFiles(folder).filter(present)) out.push({ path: p, name: path.relative(folder, p), fate: fileFate(fs, p, keep, root) })
  }
  const inHome = homePidFile(cid, deps.home)
  if (inHome && present(inHome)) out.push({ path: inHome, name: inHome, fate: insideKept(fs, inHome, keep) ? 'kept' : 'removed' })
  return out
}

/** Add a warning unless the same text is already there (two steps can meet the same file). */
const warnOnce = (result: RemoveResult, text: string): void => void (result.warnings.includes(text) || result.warnings.push(text))

/** Delete the daemon pid files of a project (see pidFiles); what is left gets a warning. */
function removePidFiles(
  folder: string | null,
  cid: string | null,
  deps: RemoveDeps,
  nf: NativeFacts | null,
  result: RemoveResult,
  log: (line: string) => void
): void {
  for (const f of pidFiles(folder, cid, deps, nf)) {
    if (f.fate === 'removed') {
      deps.fs.rmFile(f.path)
      log(`removed pid file ${f.path}`)
    } else if (f.fate === 'outside') {
      warnOnce(result, `Left ${f.name} untouched — a link puts it outside the project folder.`)
    } else {
      warnOnce(result, `Left ${f.name} untouched — a link puts it inside data that is kept.`)
    }
  }
}

/** A path as the dialog shows it: relative when it is inside the project folder. */
const shown = (folder: string | null, p: string): string => (folder && p.startsWith(`${folder}${path.sep}`) ? path.relative(folder, p) : p)

const stderrTail = (err: unknown): string =>
  String((err as { stderr?: unknown } | null)?.stderr || (err as { message?: unknown } | null)?.message || '').slice(-STDERR_TAIL)

/** Embodent's files that exist in the folder (relative paths, for the dialog's summary). */
function existingFolderFiles(folder: string, fs: RemoveFs): string[] {
  const out: string[] = []
  for (const rel of [...ORCHA_DIRS, ...ORCHA_FILES]) if (fs.exists(path.join(folder, rel))) out.push(rel)
  const commands = (fs.listDir(path.join(folder, '.claude', 'commands')) ?? []).filter((n) => COMMAND_FILE.test(n))
  if (commands.length) out.push(`.claude/commands/orcha-*.md (${commands.length})`)
  const skills = (fs.listDir(path.join(folder, '.agents', 'skills')) ?? []).filter((n) => SKILL_DIR.test(n))
  if (skills.length) out.push(`.agents/skills/orcha-* (${skills.length})`)
  for (const rel of ['.claude/settings.json', '.codex/hooks.json']) {
    const text = fs.readText(path.join(folder, rel))
    if (text !== null && stripManagedHooks(text).kind !== 'unchanged' && stripManagedHooks(text).kind !== 'unparseable') {
      out.push(`${rel} (Embodent hooks only)`)
    }
  }
  return out
}

async function listWorktrees(folder: string, deps: RemoveDeps): Promise<WorktreeEntry[] | null> {
  try {
    const res = await deps.run('git', ['-C', folder, 'worktree', 'list', '--porcelain'], folder)
    return quorateWorktrees(parseWorktrees(res.stdout), folder)
  } catch {
    return null // not a git repo / git missing
  }
}

/** What a removal would touch, with the sizes docker can report — the dialog's summary. */
export async function planRemoval(
  project: string,
  projectShort: string,
  folder: string | null,
  deps: RemoveDeps,
  runtime: StackRuntime = 'docker'
): Promise<RemovePlan> {
  if (!SAFE_PROJECT.test(project)) throw { code: 'UNKNOWN_STACK' } as const
  const native = runtime === 'native'
  const facts = folderFacts(project, folder, deps.fs, runtime)
  const inv = native ? await leftoverInventory(project, facts.cid, deps) : await inventory(project, facts.cid, deps)
  let sizes = parseDiskSizes('')
  if (!native || hasDockerItems(inv)) {
    try {
      sizes = parseDiskSizes((await deps.docker(['system', 'df', '-v', '--format', '{{json .}}'])).stdout)
    } catch {
      // sizes are a nicety — the plan stands without them
    }
  }
  const nf = native ? nativeFacts(facts.matches ? facts.folder : null, projectShort, deps) : null
  const worktrees = facts.folder && facts.matches ? ((await listWorktrees(facts.folder, deps)) ?? []) : []
  // The CLI's classification (Embodent scaffolding is never a "change"); absent on an old CLI.
  const classified = facts.folder && facts.matches && worktrees.length ? await classifyFolder(facts.folder, deps.run) : null
  const byPath = new Map((classified ?? []).map((c) => [c.path, c]))
  // Only the pid files a removal deletes (one behind a linked folder is not this project's).
  const stalePids = pidFiles(facts.matches ? facts.folder : null, facts.cid, deps, nf).filter((f) => f.fate === 'removed').map((f) => f.path)
  return {
    project,
    projectShort,
    runtime,
    ...(nf
      ? {
          native: {
            services: nf.services,
            serviceInstalled: deps.fs.exists(nf.plist),
            dbFiles: nf.dbPaths.filter((p) => deps.fs.exists(p)).map((p) => ({ name: shown(facts.folder, p), size: deps.fs.size?.(p) ?? null })),
            attachmentsSize: nf.attachments && deps.fs.exists(nf.attachments) ? (deps.fs.size?.(nf.attachments) ?? null) : null,
            backups: nf.backups ? (deps.fs.listDir(nf.backups) ?? []).length : 0
          }
        }
      : {}),
    folder: facts.folder,
    folderMatches: facts.matches,
    containers: inv.containers.map((c) => c.name),
    sandboxes: inv.sandboxes.map((c) => c.name),
    networks: inv.networks,
    images: inv.images.map((name) => ({ name, size: sizes.images.get(name) ?? null })),
    volumes: inv.volumes.map((name) => ({ name, size: sizes.volumes.get(name) ?? null })),
    daemonPidFiles: stalePids,
    folderFiles: facts.folder && facts.matches ? existingFolderFiles(facts.folder, deps.fs) : [],
    worktrees: worktrees.map((w) => {
      const c = byPath.get(w.path)
      return c
        ? { path: w.path, branch: w.branch, state: c.state, size: c.size_bytes ?? null,
            files: c.state === 'has-output' ? [...(c.output ?? []), ...(c.modified ?? [])] : undefined }
        : { path: w.path, branch: w.branch }
    })
  }
}

const TOO_MUCH_KEPT_FILES =
  'Left Embodent’s files in the folder — the data that is kept holds too many files to check for links into them, or a part of it cannot be read.'
const TOO_MUCH_KEPT_DATA =
  'The data was not deleted — the data that is kept holds too many files to check for links into what would be deleted, or a part of it cannot be read.'

/** Remove Embodent's own files from `folder` (only called when it belongs to the project).
 *  False when nothing was removed because the kept data could not be checked. */
async function removeFolderFiles(
  folder: string,
  deps: RemoveDeps,
  result: RemoveResult,
  saveOutputFirst = true,
  /** What stays although it is Embodent's (absolute paths): a no-Docker project's data when
   *  the data is kept, and its settings file. Saved agent output always stays. */
  keepPaths: string[] = [],
  /** Directories of ORCHA_DIRS that the caller removes itself (relative paths). */
  skipDirs: string[] = []
): Promise<boolean> {
  const { fs } = deps
  const root = canonical(fs, folder)
  // Only what exists is kept, so the list is read again after every attempt to remove a
  // worktree (also one that fails): removing a worktree can be what first creates
  // .orcha/saved-output, and what it saves can be a link into a worktree that comes later.
  const keepNow = (): { keep: Keep; complete: boolean } => keepInfo(fs, [path.join(folder, '.orcha', 'saved-output'), ...keepPaths], root)
  let now = keepNow()
  if (!now.complete) {
    result.warnings.push(TOO_MUCH_KEPT_FILES)
    return false
  }
  // 1. agent worktrees — through the CLI's classification when it can give one (Embodent's own
  //    scaffolding is not "uncommitted work"; output is saved before a worktree goes; unmerged
  //    commits, in-use and non-Embodent worktrees are always kept). An old CLI falls back to
  //    plain `git worktree remove` (never --force).
  const classified = await classifyFolder(folder, deps.run, true)
  const trees = classified === null ? await listWorktrees(folder, deps) : []
  if (classified !== null) {
    for (const wt of classified) {
      if (!now.complete) break
      const name = path.basename(wt.path)
      if (holdsKept(fs, wt.path, now.keep)) {
        result.warnings.push(`Kept worktree ${name} — it holds data that is kept.`)
        continue
      }
      if (wt.state === 'not-quorate') {
        result.warnings.push(`Kept ${name} in .orcha-worktrees — it isn't a Embodent worktree.`)
        continue
      }
      if (wt.state === 'in-use') {
        result.warnings.push(`Kept worktree ${name} — something is still running in it.`)
        continue
      }
      if (wt.state === 'unmerged') {
        result.warnings.push(`Kept worktree ${name} — branch ${wt.branch} has commits that aren't merged.`)
        continue
      }
      if (wt.state === 'has-output' && !saveOutputFirst) {
        result.warnings.push(`Kept worktree ${name} — it has output you chose not to save.`)
        continue
      }
      const res = await removeOne(folder, wt.path, deps.run)
      // Also after an attempt that failed: the CLI saves the output first, so a removal that
      // fails at its last step has already changed what is kept.
      now = keepNow()
      if (!res.ok) {
        result.warnings.push(`Kept worktree ${name} — ${res.reason || 'it could not be removed safely'}.`)
        continue
      }
      result.removed.push(`Worktree ${name}`)
      if (res.branchNote === 'deleted' && wt.branch) result.removed.push(`Branch ${wt.branch}`)
    }
  } else if (trees === null) {
    if ((fs.listDir(path.join(folder, '.orcha-worktrees')) ?? []).length > 0) {
      result.warnings.push('Kept .orcha-worktrees/ — git could not list its worktrees.')
    }
  } else {
    for (const wt of trees) {
      if (!now.complete) break
      const name = path.basename(wt.path)
      if (holdsKept(fs, wt.path, now.keep)) {
        result.warnings.push(`Kept worktree ${name} — it holds data that is kept.`)
        continue
      }
      try {
        await deps.run('git', ['-C', folder, 'worktree', 'remove', wt.path], folder)
        result.removed.push(`Worktree ${name}`)
        now = keepNow()
      } catch {
        result.warnings.push(`Kept worktree ${name} — it has uncommitted changes.`)
        now = keepNow()
        continue
      }
      if (!isQuorateBranch(wt.branch)) continue
      let merged = false
      try {
        await deps.run('git', ['-C', folder, 'merge-base', '--is-ancestor', wt.branch, 'HEAD'], folder)
        merged = true
      } catch {
        merged = false
      }
      if (!merged) {
        result.warnings.push(`Kept branch ${wt.branch} — it has work that isn't merged.`)
        continue
      }
      try {
        await deps.run('git', ['-C', folder, 'branch', '-d', wt.branch], folder)
        result.removed.push(`Branch ${wt.branch}`)
      } catch {
        result.warnings.push(`Kept branch ${wt.branch} — git refused to delete it.`)
      }
    }
    try {
      await deps.run('git', ['-C', folder, 'worktree', 'prune'], folder)
    } catch {
      // best effort
    }
  }
  // 2. Embodent's directories and files (fixed relative paths only). Saved agent output
  //    (.orcha/saved-output) is the one thing inside .orcha that is the user's — it stays, and
  //    so does everything in `keepPaths`. guardedRemove never deletes kept data, never walks a
  //    link that leads to it, and never deletes outside the folder.
  now = keepNow()
  if (!now.complete) {
    // What a removed worktree saved cannot be checked: nothing more is deleted.
    result.warnings.push(TOO_MUCH_KEPT_FILES)
    return false
  }
  const keep = now.keep
  const outside = (rel: string): void => warnOnce(result, `Left ${rel} untouched — a link puts it outside the project folder.`)
  for (const rel of ORCHA_DIRS) {
    const p = path.join(folder, rel)
    if (!fs.exists(p) || skipDirs.includes(rel)) continue
    const res = guardedRemove(fs, p, keep, root)
    if (res === 'removed') result.removed.push(rel)
    else if (res === 'outside') outside(rel)
    else if (res === 'partial') {
      const left = (fs.listDir(p) ?? []).sort((a, b) => (a === 'saved-output' ? -1 : b === 'saved-output' ? 1 : a.localeCompare(b)))
      result.removed.push(`${rel} (except ${left.join(', ')})`)
    } else if (fs.isSymlink(p)) {
      result.warnings.push(`Left ${rel} untouched — it is a link to a place that holds data to keep.`)
    }
    if (rel === '.orcha' && res !== 'removed' && fs.exists(path.join(p, 'saved-output'))) result.kept.push('Saved agent output in .orcha/saved-output')
  }
  for (const rel of ORCHA_FILES) {
    const p = path.join(folder, rel)
    if (!fs.exists(p)) continue
    const res = guardedRemove(fs, p, keep, root, true)
    if (res === 'removed') result.removed.push(rel)
    else if (res === 'outside') outside(rel)
  }
  for (const [rel, pattern, file] of [['.claude/commands', COMMAND_FILE, true], ['.agents/skills', SKILL_DIR, false]] as const) {
    const dir = path.join(folder, rel)
    const left = (fs.listDir(dir) ?? [])
      .filter((n) => pattern.test(n))
      .map((n) => guardedRemove(fs, path.join(dir, n), keep, root, file))
    if (left.includes('outside')) outside(rel)
    else if (left.some((r) => r !== 'removed')) result.warnings.push(`Left ${rel} untouched — a link puts it inside data that is kept.`)
  }
  // 3. hooks — surgical JSON edit, the user's own hooks stay.
  for (const rel of ['.claude/settings.json', '.codex/hooks.json']) {
    const p = path.join(folder, rel)
    const text = fs.readText(p)
    if (text === null || holdsKept(fs, p, keep)) continue
    const edit = stripManagedHooks(text)
    // A write goes through a link, so the file must really be in the folder: a linked file,
    // or a file in a linked folder that is somewhere else, is the user's own to edit.
    if ((edit.kind === 'write' || edit.kind === 'delete') && (fs.isSymlink(p) || !insideRoot(fs, p, root, true))) {
      result.warnings.push(`Left ${rel} unchanged — a link puts it outside the project folder. It still holds Embodent hooks.`)
      continue
    }
    if (edit.kind === 'write') {
      fs.writeText(p, edit.text)
      result.removed.push(`${edit.removed} Embodent hook${edit.removed === 1 ? '' : 's'} from ${rel}`)
    } else if (edit.kind === 'delete') {
      fs.rmFile(p)
      result.removed.push(rel)
    } else if (edit.kind === 'unparseable') {
      result.warnings.push(`Left ${rel} unchanged — it isn't valid JSON.`)
    }
  }
  // 4. tidy directories the cleanup emptied (rmdir only — never a non-empty dir).
  for (const rel of MAYBE_EMPTY_DIRS) tidyDir(fs, path.join(folder, rel), keep, root)
  return true
}

/** Remove the directory `p` when it is empty — only a real directory of the project `root`
 *  (never a link, never a place a link leads to outside, never kept data). */
function tidyDir(fs: RemoveFs, p: string, keep: Keep, root: string): void {
  if (fs.isSymlink(p) || !insideRoot(fs, p, root, true) || insideKept(fs, p, keep)) return
  fs.rmdirIfEmpty(p)
}

/** Steps 2-3 of a removal, for what Docker holds: containers (sandboxes first: they hold the
 *  network), the stack, its network, its image, then the data volumes. Throws a BridgeError
 *  when a load-bearing docker call fails. */
async function removeDockerItems(
  project: string,
  cid: string | null,
  inv: Inventory,
  opts: RemoveOptions,
  deps: RemoveDeps,
  result: RemoveResult,
  log: (line: string) => void,
  onPhase: (phase: RemovePhase) => void
): Promise<void> {
  // 2. containers (sandboxes first: they hold the network), the stack, its network, its image.
  if (inv.sandboxes.length > 0) {
    try {
      // -v: the sandbox's own anonymous volumes only (named volumes are never removed by rm).
      await deps.docker(['rm', '-f', '-v', ...inv.sandboxes.map((c) => c.name)])
      result.removed.push(`${inv.sandboxes.length} agent sandbox container${inv.sandboxes.length === 1 ? '' : 's'}`)
    } catch (err) {
      const f = dockerFailure(err)
      if (f.code === 'DOCKER_UNAVAILABLE') throw f
      result.warnings.push('Some agent sandbox containers could not be removed.')
    }
  }
  try {
    await deps.docker(['compose', '-p', project, 'down', ...(opts.deleteData ? ['-v'] : [])])
  } catch (err) {
    const f = dockerFailure(err)
    if (f.code === 'DOCKER_UNAVAILABLE') throw f
    log(`compose down for ${project} failed; removing its containers directly`)
  }
  // Anything still carrying this project's exact label: stop gracefully (the db flushes),
  // then remove — so a compose hiccup never leaves the stack half there.
  const after = await inventory(project, cid, deps)
  if (after.containers.length > 0) {
    const names = after.containers.map((c) => c.name)
    try {
      await deps.docker(['stop', ...names])
      await deps.docker(['rm', ...names])
    } catch (err) {
      throw dockerFailure(err)
    }
  }
  if (inv.containers.length > 0) result.removed.push(`Containers ${inv.containers.map((c) => c.name).join(', ')}`)
  for (const net of after.networks) {
    try {
      await deps.docker(['network', 'rm', net])
    } catch {
      result.warnings.push(`Network ${net} is still in use and was left.`)
      continue
    }
  }
  if (inv.networks.length > 0) result.removed.push(`Network ${inv.networks.join(', ')}`)
  for (const image of inv.images) {
    try {
      // No -f: only untags/removes when nothing uses it; a shared image ID stays for its other tags.
      await deps.docker(['image', 'rm', image])
      result.removed.push(`Image ${image}`)
    } catch {
      result.warnings.push(`Image ${image} is in use and was left.`)
    }
  }

  // 3. data — only on the explicit, typed confirmation.
  if (opts.deleteData) {
    onPhase('deleting-data')
    const left = (await inventory(project, cid, deps)).volumes
    if (left.length > 0) {
      try {
        await deps.docker(['volume', 'rm', ...left])
      } catch (err) {
        throw dockerFailure(err)
      }
    }
    if (inv.volumes.length > 0) result.removed.push(`Data ${inv.volumes.join(', ')}`)
  } else {
    for (const v of inv.volumes) result.kept.push(`Data ${v}`)
  }
}

/** Remove a no-Docker (native) project (GH #289). Docker is never required: the CLI stops the
 *  project (`orcha down`) and removes its start-at-login service; the data is the SQLite file.
 *  - data kept: the database, task attachments, backups and `.claude/orcha.json` all stay (the
 *    settings file is what lets the folder be added again with its data), also with removeFiles;
 *  - deleteData: `orcha down -v --yes` deletes the database; attachments and the settings file
 *    (it would point at a database that no longer exists) go too. Backups go only with removeFiles. */
async function removeNative(
  project: string,
  projectShort: string,
  facts: FolderFacts,
  inv: Inventory,
  opts: RemoveOptions,
  deps: RemoveDeps,
  onPhase: (phase: RemovePhase) => void,
  result: RemoveResult,
  log: (line: string) => void
): Promise<RemoveResult> {
  const { fs } = deps
  const folder = facts.matches ? facts.folder : null
  const nf = nativeFacts(folder, projectShort, deps)
  const root = folder ? canonical(fs, folder) : ''
  const cfg = folder ? path.join(folder, '.claude', 'orcha.json') : null
  const present = (p: string): boolean => fs.exists(p) || fs.isSymlink(p)
  // What a removal that deletes the data still promises to keep, by whatever path a delete
  // reaches it (a link can put it inside the attachments folder, or put the database inside
  // it): saved agent output always, the backups unless the files go too.
  const promisedPaths = folder
    ? [path.join(folder, '.orcha', 'saved-output'), ...(nf.backups && !opts.removeFiles ? [nf.backups] : [])]
    : []
  /** The promise as a keep list. `settings` adds the settings file: it stays until the last
   *  step, because a Try again needs it to recognise the folder. */
  const promised = (settings: boolean): Keep => keepSet(fs, [...promisedPaths, ...(settings && cfg ? [cfg] : [])], folder ? root : null)
  /** The promised places that `p` is in, or that are inside `p` (as the dialog names them). */
  const promisedAt = (p: string): string =>
    promisedPaths.filter((k) => present(k) && holdsKept(fs, p, keepSet(fs, [k], folder ? root : null))).map((k) => shown(folder, k)).join(', ')
  // A link that leads nowhere counts: it is what a failed earlier attempt can leave.
  const dbBefore = nf.dbPaths.filter(present)
  // A database that is inside promised data (its path, or a link, puts it in the backups
  // folder or in saved output) cannot be deleted without breaking that promise. What is kept
  // wins: nothing of the data is deleted and the result says why.
  // The same when the promised data holds too many files to find every link below it.
  const unchecked = opts.deleteData && !keepComplete(fs, cfg ? [...promisedPaths, cfg] : promisedPaths)
  const dbHeld = opts.deleteData && !unchecked ? dbBefore.filter((p) => insideKept(fs, p, promised(false))) : []
  const deleteData = opts.deleteData && dbHeld.length === 0 && !unchecked
  if (unchecked) {
    result.dataDeleted = false
    result.warnings.push(TOO_MUCH_KEPT_DATA)
  } else if (dbHeld.length > 0) {
    result.dataDeleted = false
    result.warnings.push(
      `The data was not deleted — the database ${shown(folder, dbHeld[0])} is inside ${promisedAt(dbHeld[0])}, which is kept. Move the database out of there to delete it.`
    )
  }
  const dbName = dbBefore.length > 0 ? shown(folder, nf.dbPaths[0]) : null
  const hadAttachments = !!nf.attachments && fs.exists(nf.attachments)
  const backups = nf.backups ? (fs.listDir(nf.backups) ?? []).length : 0

  // 1. stop. `orcha down` is the only thing that stops `orcha serve` (and, with -v, deletes
  //    the database), so its failure is the load-bearing one: the dialog offers Try again.
  //    --yes: without a terminal the CLI refuses `down -v` before it stops anything.
  onPhase('stopping')
  // A database path that is a link: the CLI's `down -v` would delete the link first, and a
  // failure after that could not find the real file again. So the CLI only stops the project
  // and step 3 deletes the real file first and the link last (a Try again still finds it).
  const linkedDb = nf.backing.length > 0
  if (folder) {
    const args = deleteData && !linkedDb ? ['down', '-v', '--yes'] : ['down']
    try {
      await deps.run('orcha', args, folder)
      log(`orcha ${args.join(' ')} in ${folder}`)
    } catch (err) {
      throw { code: 'ORCHA_FAILED', stderr: stderrTail(err) } as const
    }
    result.removed.push(nf.services.length > 0 ? `Background services (${nf.services.join(', ')})` : 'Background services')
    const hadService = fs.exists(nf.plist)
    try {
      await deps.run('orcha', ['service', 'uninstall'], folder)
      log(`orcha service uninstall in ${folder}`)
    } catch {
      // no service installed (or not macOS) — checked below
    }
    if (hadService) {
      if (fs.exists(nf.plist)) result.warnings.push('The start-at-login service could not be removed. Run `orcha service uninstall` in the folder.')
      else result.removed.push('Start-at-login service')
    }
  } else {
    // Without the folder there is no CLI to run and no file that is safely this project's.
    result.dataDeleted = false
    result.warnings.push(
      `Nothing was stopped${opts.deleteData ? ' or deleted' : ''} — the folder isn’t known or no longer belongs to this project.`
    )
  }
  await killLingeringDaemons(folder, facts.cid, deps.processDeps ?? nodeProcessDeps)
  removePidFiles(folder, facts.cid, deps, nf, result, log)

  // 2. Docker items left from before a move off Docker (exact label only). Never fatal here.
  onPhase('removing')
  if (hasDockerItems(inv)) {
    try {
      await removeDockerItems(project, facts.cid, inv, opts, deps, result, log, () => {})
    } catch {
      result.warnings.push('Some old Docker items of this project could not be removed.')
    }
  }

  // 3. data — only on the explicit, typed confirmation.
  let attachmentsSlot = 0
  if (deleteData) {
    onPhase('deleting-data')
    if (linkedDb && folder) {
      // The file behind the link is the database the person asked to delete. Order: its
      // -wal / -shm files, the file, and only then the link — so after a failure the link
      // still leads to what is left and a Try again finishes the deletion.
      const [db, wal, shm] = nf.dbPaths
      const [real, realWal, realShm] = nf.backing
      for (const p of [realWal, realShm, real, wal, shm, db]) {
        if (!fs.exists(p) && !fs.isSymlink(p)) continue
        try {
          fs.rmFile(p)
        } catch (err) {
          throw { code: 'ORCHA_FAILED', stderr: `The project database could not be deleted: ${p} (${stderrTail(err)})` } as const
        }
        log(`removed ${p}`)
      }
    }
    const left = nf.dbPaths.filter((p) => fs.exists(p) || fs.isSymlink(p))
    if (left.length > 0) throw { code: 'ORCHA_FAILED', stderr: `The project database is still on disk: ${left.join(', ')}` } as const
    if (dbName) result.removed.push(`Data ${dbName}`)
    attachmentsSlot = result.removed.length
    // The settings file must stay to the very end (a Try again needs it to recognise the
    // folder), and the attachments go before it. So a settings file that is a link stops
    // being one here: its content could be inside the attachments folder, and then the
    // attachments could not go while it stays. The file the link pointed at is not touched.
    if (cfg && fs.isSymlink(cfg) && fileFate(fs, cfg, promised(false), root) === 'removed') {
      const text = fs.readText(cfg)
      if (text !== null) {
        if (fs.replaceText) fs.replaceText(cfg, text)
        else {
          fs.rmFile(cfg)
          fs.writeText(cfg, text)
        }
        log(`settings link ${cfg} replaced by a real file`)
      }
    }
  } else {
    if (dbName) result.kept.push(`Data ${dbName}`)
    if (hadAttachments) result.kept.push('Task attachments in .claude/.orcha-attachments')
    if (backups > 0) result.kept.push(`${backups} database backup${backups === 1 ? '' : 's'} in .orcha/backups`)
  }

  // 4. Embodent's files in the folder (opt-in). With the data kept, the data files stay.
  if (opts.removeFiles && facts.folder) {
    onPhase('removing-files')
    if (folder) {
      // The settings file stays through the whole helper in both modes: it is what proves the
      // folder is this project's, so a Try again after a failure still works. With the data
      // deleted it goes in the last step below.
      const keep = [path.join(folder, '.claude', 'orcha.json')]
      if (!deleteData) keep.push(...nf.dbPaths, ...(nf.backups ? [nf.backups] : []), ...(nf.attachments ? [nf.attachments] : []))
      // With the data deleted the attachments go in the last step, after this one: removing a
      // worktree here can still save output, and saved output is kept by whatever path.
      result.filesRemoved = await removeFolderFiles(folder, deps, result, opts.saveOutput !== false, keep, deleteData ? ['.claude/.orcha-attachments'] : [])
      if (!deleteData) result.kept.push('Project settings in .claude/orcha.json (needed to add the folder again)')
    } else {
      result.warnings.push('Left the folder untouched — it no longer belongs to this project.')
    }
  }
  if (deleteData && folder && cfg) {
    if (hadAttachments && nf.attachments && present(nf.attachments)) {
      // Attachments are deleted only where they really are in the folder. A linked folder is
      // the user's arrangement: the link goes, the files behind it are named and left.
      // Promised data that a link puts inside the attachments folder stays, and so does what a
      // link below promised data leads to: the folder is emptied around it. The list is read
      // here, after every step that can save output.
      const behind = fs.isSymlink(nf.attachments) ? canonical(fs, nf.attachments) : null
      const held = promisedAt(nf.attachments) || '.claude/orcha.json'
      const gone = guardedRemove(fs, nf.attachments, promised(true), root)
      if (gone === 'outside') {
        result.warnings.push('Left the task attachments untouched — a link puts them outside the project folder.')
      } else if (gone === 'removed' && behind) {
        result.warnings.push(`The task attachments folder was a link: the link is removed, the files in ${behind} are left.`)
      } else if (gone === 'removed') {
        result.removed.splice(attachmentsSlot, 0, 'Task attachments')
      } else if (gone === 'partial') {
        result.removed.splice(attachmentsSlot, 0, 'Task attachments (except the data that is kept)')
        result.warnings.push(`Left part of the task attachments folder in place — it holds data that is kept (${held}).`)
      } else {
        result.warnings.push(`Left the task attachments untouched — a link puts them inside data that is kept (${held}).`)
      }
    }
    // The settings file is the last thing that can fail: until it is gone a Try again still
    // recognises the folder and finishes what is left.
    if (present(cfg)) {
      const res = guardedRemove(fs, cfg, promised(false), root, true)
      if (res === 'removed') result.removed.push('.claude/orcha.json')
      else if (res === 'outside') result.warnings.push('Left .claude/orcha.json untouched — a link puts it outside the project folder.')
      else result.warnings.push('Left .claude/orcha.json untouched — a link puts it inside data that is kept.')
    }
    if (opts.removeFiles) tidyDir(fs, path.join(folder, '.claude'), promised(false), root)
    if (!opts.removeFiles && backups > 0) result.kept.push(`${backups} database backup${backups === 1 ? '' : 's'} in .orcha/backups`)
  }
  if (facts.folder) result.kept.push(`Your code in ${facts.folder}`)

  onPhase('cleaning')
  log(
    `removed ${project} (native): ${result.removed.join('; ') || 'nothing'} | kept: ${result.kept.join('; ') || 'nothing'}` +
      (result.warnings.length ? ` | warnings: ${result.warnings.join(' ')}` : '')
  )
  return result
}

/** Remove a project. Throws a BridgeError ({code}) when the load-bearing step fails, so the
 *  dialog can offer Retry; a retry is safe (every step is idempotent). */
export async function removeProject(
  project: string,
  projectShort: string,
  folder: string | null,
  opts: RemoveOptions,
  deps: RemoveDeps,
  onPhase: (phase: RemovePhase) => void = () => {},
  runtime: StackRuntime = 'docker'
): Promise<RemoveResult> {
  if (!SAFE_PROJECT.test(project)) throw { code: 'UNKNOWN_STACK' } as const
  const log = deps.log ?? (() => {})
  const result: RemoveResult = {
    project,
    projectShort,
    dataDeleted: opts.deleteData,
    filesRemoved: false,
    removed: [],
    kept: [],
    warnings: []
  }
  const native = runtime === 'native'
  const facts = folderFacts(project, folder, deps.fs, runtime)
  const inv = native ? await leftoverInventory(project, facts.cid, deps) : await inventory(project, facts.cid, deps)

  // 0. save agent output while the portal still runs (it is attached to its task; with no
  //    task it is copied to .orcha/saved-output, which the file removal keeps).
  if (opts.removeFiles && opts.saveOutput !== false && facts.folder && facts.matches) {
    const rows = await classifyFolder(facts.folder, deps.run)
    for (const wt of (rows ?? []).filter((r) => r.state === 'has-output')) {
      if (await saveOutput(facts.folder, wt.path, deps.run)) {
        result.removed.push(`Saved the output of ${path.basename(wt.path)}`)
      } else {
        result.warnings.push(`Couldn't save the output of ${path.basename(wt.path)} — its worktree is kept.`)
      }
    }
  }

  if (native) return removeNative(project, projectShort, facts, inv, opts, deps, onPhase, result, log)

  // 1. stop: the CLI's own `orcha down` from the folder stops the notifier + terminal bridge
  //    via their pid files (exactly like a Terminal `orcha down`), then the belt-and-braces
  //    process match. Only for a folder that demonstrably belongs to this project.
  onPhase('stopping')
  if (facts.folder && facts.matches) {
    try {
      await deps.run('orcha', opts.deleteData ? ['down', '-v'] : ['down'], facts.folder)
      log(`orcha down${opts.deleteData ? ' -v' : ''} in ${facts.folder}`)
    } catch {
      // missing CLI / nonzero exit — the docker steps below still do the teardown
    }
  }
  await killLingeringDaemons(facts.matches ? facts.folder : null, facts.cid, deps.processDeps ?? nodeProcessDeps)
  removePidFiles(facts.matches ? facts.folder : null, facts.cid, deps, null, result, log)

  // 2-3. containers, network, image, then the data volume (only on the typed confirmation).
  onPhase('removing')
  await removeDockerItems(project, facts.cid, inv, opts, deps, result, log, onPhase)

  // 4. Embodent's files in the folder (opt-in).
  if (opts.removeFiles && facts.folder) {
    onPhase('removing-files')
    if (facts.matches) {
      result.filesRemoved = await removeFolderFiles(facts.folder, deps, result, opts.saveOutput !== false)
    } else {
      result.warnings.push('Left the folder untouched — it no longer belongs to this project.')
    }
  }
  if (facts.folder) result.kept.push(`Your code in ${facts.folder}`)

  onPhase('cleaning')
  log(
    `removed ${project}: ${result.removed.join('; ') || 'nothing'} | kept: ${result.kept.join('; ') || 'nothing'}` +
      (result.warnings.length ? ` | warnings: ${result.warnings.join(' ')}` : '')
  )
  return result
}
