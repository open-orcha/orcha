/** Remove project: what the cleanup must never delete (GH #289, review rounds 2 to 7).
 *  Real temp folders and the real nodeRemoveFs, so links behave as they do on a Mac. */
import { afterEach, describe, expect, it } from 'vitest'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { KEEP_WALK_LIMIT, planRemoval, removeProject, type RemoveDeps } from './removeEngine'
import { nodeRemoveFs } from './removeHost'
import type { RemoveOptions, StackRuntime } from '../shared/types'

const roots: string[] = []
afterEach(() => {
  for (const root of roots.splice(0)) fs.rmSync(root, { recursive: true, force: true })
})

function fixture(runtime: StackRuntime = 'native', dbPath?: string) {
  const root = fs.realpathSync.native(fs.mkdtempSync(path.join(os.tmpdir(), 'gh289-guard-')))
  roots.push(root)
  const folder = path.join(root, 'project')
  const put = (rel: string, data = 'sentinel') => {
    const file = path.join(folder, rel)
    fs.mkdirSync(path.dirname(file), { recursive: true })
    fs.writeFileSync(file, data)
    return file
  }
  put('.claude/orcha.json', JSON.stringify({ runtime, project_name: 'review', ...(dbPath ? { db_path: dbPath } : {}) }))
  put('.orcha/orcha.db', 'database')
  if (runtime === 'docker') put('.orcha/docker-compose.yml', 'name: orcha-review\nservices: {}\n')
  const calls: string[] = []
  const deps: RemoveDeps = {
    fs: { ...nodeRemoveFs },
    home: path.join(root, 'home'),
    docker: async () => ({ stdout: '' }),
    run: async (cmd, args) => {
      calls.push(`${cmd} ${args.join(' ')}`)
      if (cmd === 'orcha' && args[0] === 'worktrees') return { stdout: JSON.stringify({ ok: true, items: [] }) }
      if (cmd === 'orcha' && args[0] === 'down' && args.includes('-v')) {
        // The CLI deletes the configured path and its companions (a dangling link is skipped).
        for (const suffix of ['', '-wal', '-shm']) fs.rmSync(path.join(folder, '.orcha/orcha.db' + suffix), { force: true })
      }
      return { stdout: '' }
    },
    processDeps: { findByCommand: async () => [], cwdOf: async () => null, kill: () => { throw new Error('unexpected kill') } }
  }
  const remove = (opts: RemoveOptions = { deleteData: false, removeFiles: true }) =>
    removeProject('orcha-review', 'review', folder, opts, deps, () => {}, runtime)
  return { root, folder, put, deps, remove, calls }
}

describe('Remove project: saved agent output that appears during the removal stays', () => {
  for (const runtime of ['native', 'docker'] as const) {
    it(`${runtime}: output first saved when the stopped worktree is removed is kept`, async () => {
      const { folder, put, deps, remove } = fixture(runtime)
      const worktree = path.join(folder, '.orcha-worktrees/agent')
      const original = put('.orcha-worktrees/agent/report.md', 'only copy of report')
      const saved = path.join(folder, '.orcha/saved-output/agent/report.md')
      const baseRun = deps.run
      deps.run = async (cmd, args, cwd) => {
        if (cmd === 'orcha' && args[0] === 'worktrees') {
          // In use while the project runs; removable (with output) once it is stopped.
          if (args[1] === 'list') return { stdout: JSON.stringify({ ok: true, items: [{ path: worktree, state: args.includes('--offline') ? 'has-output' : 'in-use', branch: 'orcha/agent' }] }) }
          if (args[1] === 'remove') {
            fs.mkdirSync(path.dirname(saved), { recursive: true })
            fs.copyFileSync(original, saved)
            fs.rmSync(worktree, { recursive: true })
            return { stdout: JSON.stringify({ ok: true, branch_note: 'deleted' }) }
          }
          throw new Error(`unexpected worktree operation: ${args.join(' ')}`)
        }
        return baseRun(cmd, args, cwd)
      }
      const result = await remove()
      expect(result.filesRemoved).toBe(true)
      expect(fs.existsSync(original)).toBe(false)
      expect(fs.readFileSync(saved, 'utf8')).toBe('only copy of report')
      expect(result.kept).toContain('Saved agent output in .orcha/saved-output')
      // the rest of .orcha still goes
      if (runtime === 'docker') expect(fs.existsSync(path.join(folder, '.orcha/orcha.db'))).toBe(false)
    })
  }
})

describe('Remove project: kept data is safe from every path that leads to it', () => {
  it('keeps an attachment that the commands folder reaches through a link', async () => {
    const { folder, put, remove } = fixture()
    const attachment = put('.claude/.orcha-attachments/orcha-report.md', 'user attachment')
    fs.symlinkSync('.orcha-attachments', path.join(folder, '.claude/commands'))
    const result = await remove()
    expect(result.dataDeleted).toBe(false)
    expect(fs.readFileSync(attachment, 'utf8')).toBe('user attachment')
    expect(result.warnings.join(' ')).toContain('.claude/commands')
  })

  it('keeps a backup that a skills folder reaches through a link', async () => {
    const { folder, put, remove } = fixture()
    const backup = put('.orcha/backups/orcha-old/data.db', 'backup')
    fs.mkdirSync(path.join(folder, '.agents'), { recursive: true })
    fs.symlinkSync(path.join(folder, '.orcha/backups'), path.join(folder, '.agents/skills'))
    await remove()
    expect(fs.readFileSync(backup, 'utf8')).toBe('backup')
  })

  it('keeps a database whose configured path is written in another letter case', async () => {
    const { folder, put, remove } = fixture('native', '.orcha/DATA/Live.SQLite')
    const db = put('.orcha/data/live.sqlite', 'custom database')
    if (!fs.existsSync(path.join(folder, '.orcha/DATA/Live.SQLite'))) return // case-sensitive disk: not the same file
    put('.orcha/data/cache.tmp')
    await remove()
    expect(fs.readFileSync(db, 'utf8')).toBe('custom database')
    expect(fs.existsSync(path.join(folder, '.orcha/data/cache.tmp'))).toBe(false)
  })
})

describe('Remove project: hook edits and tidy-up stay inside the project folder', () => {
  const orchaOnly = JSON.stringify({ hooks: { Stop: [{ hooks: [{ type: 'command', command: 'orcha unwatch' }] }] } })
  const mixed = JSON.stringify({
    hooks: { Stop: [{ hooks: [{ type: 'command', command: 'orcha unwatch' }] }, { hooks: [{ type: 'command', command: 'echo mine' }] }] }
  })

  for (const [name, text] of [['only Embodent hooks', orchaOnly], ['mixed hooks', mixed]] as const) {
    for (const runtime of ['native', 'docker'] as const) {
      it(`${runtime}: a settings file with ${name} in a linked .claude folder outside the project is not touched`, async () => {
        const { root, folder, put, remove } = fixture(runtime)
        put('.claude/settings.json', text)
        fs.mkdirSync(path.join(folder, '.claude/commands'))
        const external = path.join(root, 'shared-claude')
        fs.renameSync(path.join(folder, '.claude'), external)
        fs.symlinkSync(external, path.join(folder, '.claude'))
        const result = await remove()
        expect(fs.readFileSync(path.join(external, 'settings.json'), 'utf8')).toBe(text)
        expect(fs.existsSync(path.join(external, 'commands'))).toBe(true) // empty, but not ours to tidy
        expect(fs.existsSync(path.join(external, 'orcha.json'))).toBe(true)
        expect(result.warnings.join(' ')).toContain('Left .claude/settings.json unchanged')
        expect(result.removed).not.toContain('.claude/settings.json')
      })
    }
  }

  it('a settings file that is itself a link to a file outside the project is not written through', async () => {
    const { root, folder, remove } = fixture()
    const external = path.join(root, 'dotfiles-settings.json')
    fs.writeFileSync(external, mixed)
    fs.symlinkSync(external, path.join(folder, '.claude/settings.json'))
    const result = await remove()
    expect(fs.readFileSync(external, 'utf8')).toBe(mixed)
    expect(fs.lstatSync(path.join(folder, '.claude/settings.json')).isSymbolicLink()).toBe(true)
    expect(result.warnings.join(' ')).toContain('Left .claude/settings.json unchanged')
  })

  it('control: an ordinary settings file still loses only the Embodent hooks', async () => {
    const { folder, put, remove } = fixture()
    const settings = put('.claude/settings.json', mixed)
    const result = await remove()
    expect(fs.readFileSync(settings, 'utf8')).toContain('echo mine')
    expect(fs.readFileSync(settings, 'utf8')).not.toContain('orcha unwatch')
    expect(result.removed.join(' ')).toContain('1 Embodent hook from .claude/settings.json')
  })

  it('with the data deleted, files in a linked .claude folder outside the project are left, with a warning', async () => {
    const { root, folder, put, remove } = fixture()
    put('.claude/.orcha-attachments/a.txt', 'attachment')
    const external = path.join(root, 'shared-claude')
    fs.renameSync(path.join(folder, '.claude'), external)
    fs.symlinkSync(external, path.join(folder, '.claude'))
    const result = await remove({ deleteData: true, removeFiles: true })
    expect(fs.existsSync(path.join(folder, '.orcha/orcha.db'))).toBe(false)
    expect(fs.existsSync(path.join(external, '.orcha-attachments/a.txt'))).toBe(true)
    expect(fs.existsSync(path.join(external, 'orcha.json'))).toBe(true)
    expect(result.warnings.join(' ')).toContain('task attachments untouched')
    expect(result.warnings.join(' ')).toContain('Left .claude/orcha.json untouched')
    expect(result.removed).not.toContain('Task attachments')
  })
})

describe('Remove project: a linked database is deleted completely, also after a failure', () => {
  function linked() {
    const f = fixture()
    const database = f.put('.orcha/live.sqlite', 'database')
    const wal = f.put('.orcha/live.sqlite-wal', 'wal')
    const link = path.join(f.folder, '.orcha/orcha.db')
    fs.rmSync(link)
    fs.symlinkSync('live.sqlite', link)
    return { ...f, database, wal, link }
  }
  const opts = { deleteData: true, removeFiles: false }
  const isLink = (p: string): boolean => fs.lstatSync(p, { throwIfNoEntry: false })?.isSymbolicLink() ?? false

  it('deletes the real file, its -wal file and the link; the CLI only stops the project', async () => {
    const { database, wal, link, folder, remove, calls } = linked()
    const result = await remove(opts)
    expect(result.dataDeleted).toBe(true)
    expect([database, wal].map((p) => fs.existsSync(p))).toEqual([false, false])
    expect(isLink(link)).toBe(false)
    expect(calls).toContain('orcha down')
    expect(calls.some((c) => c.includes('-v'))).toBe(false)
    expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(false)
  })

  it('a failed delete of the real file keeps the link and the settings file; Try again finishes it', async () => {
    const { database, wal, link, folder, deps, remove } = linked()
    const baseRemove = deps.fs.rmFile
    let first = true
    deps.fs.rmFile = (file) => {
      if (file === database && first) { first = false; throw new Error('transient backing-file failure') }
      baseRemove(file)
    }
    await expect(remove(opts)).rejects.toMatchObject({ code: 'ORCHA_FAILED', stderr: expect.stringContaining('transient backing-file failure') })
    expect(fs.existsSync(database)).toBe(true)
    expect(isLink(link)).toBe(true) // still leads to what is left
    expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(true)
    const result = await remove(opts)
    expect(result.dataDeleted).toBe(true)
    expect([database, wal].map((p) => fs.existsSync(p))).toEqual([false, false])
    expect(isLink(link)).toBe(false)
    expect(result.removed).toContain('Data .orcha/orcha.db')
  })

  it('a failed delete of the link itself is finished by Try again (the link then leads nowhere)', async () => {
    const { database, link, deps, remove } = linked()
    const baseRemove = deps.fs.rmFile
    let first = true
    deps.fs.rmFile = (file) => {
      if (file === link && first) { first = false; throw new Error('link is busy') }
      baseRemove(file)
    }
    await expect(remove(opts)).rejects.toMatchObject({ code: 'ORCHA_FAILED' })
    expect(fs.existsSync(database)).toBe(false)
    expect(isLink(link)).toBe(true)
    const result = await remove(opts)
    expect(result.dataDeleted).toBe(true)
    expect(isLink(link)).toBe(false)
  })
})

describe('Remove project: daemon pid files are deleted only where they are the project’s', () => {
  const PIDS = ['.claude/.orcha-notifier.pid', '.claude/.orcha-terminal-bridge.pid']
  const OFF = { deleteData: false, removeFiles: false }
  /** Every delete the engine asks for, as the place on disk it would hit. */
  const recordDeletes = (deps: RemoveDeps): string[] => {
    const seen: string[] = []
    const real = (p: string): string => path.join(fs.realpathSync.native(path.dirname(p)), path.basename(p))
    const { rmFile, rmrf } = deps.fs
    deps.fs.rmFile = (p) => { seen.push(real(p)); rmFile(p) }
    deps.fs.rmrf = (p) => { seen.push(real(p)); rmrf(p) }
    return seen
  }
  /** Move `.claude` to a folder next to the project and leave a link in its place. */
  const shareClaude = (root: string, folder: string): string => {
    const shared = path.join(root, 'shared-claude')
    fs.renameSync(path.join(folder, '.claude'), shared)
    fs.symlinkSync(shared, path.join(folder, '.claude'))
    return shared
  }
  const withContainer = (folder: string, runtime: StackRuntime, cid: string): void =>
    fs.writeFileSync(path.join(folder, '.claude/orcha.json'), JSON.stringify({ runtime, project_name: 'review', current_container_id: cid }))

  for (const runtime of ['native', 'docker'] as const) {
    for (const removeFiles of [false, true]) {
      it(`${runtime}, remove files ${removeFiles ? 'on' : 'off'}: pid files behind a linked .claude folder are left, with a warning`, async () => {
        const { root, folder, put, deps, remove } = fixture(runtime)
        for (const rel of PIDS) put(rel, 'pid of another project')
        const shared = shareClaude(root, folder)
        const plan = await planRemoval('orcha-review', 'review', folder, deps, runtime)
        expect(plan.folderMatches).toBe(true)
        expect(plan.daemonPidFiles).toEqual([])
        const deletes = recordDeletes(deps)
        const result = await remove({ deleteData: false, removeFiles })
        if (!removeFiles) expect(deletes, JSON.stringify(result)).toEqual([])
        expect(deletes.filter((p) => p.startsWith(shared + path.sep))).toEqual([])
        for (const rel of PIDS) {
          expect(fs.readFileSync(path.join(shared, path.basename(rel)), 'utf8')).toBe('pid of another project')
          // Said once, also when the folder cleanup meets the same file again.
          expect(result.warnings.filter((w) => w === `Left ${rel} untouched — a link puts it outside the project folder.`)).toHaveLength(1)
        }
      })
    }

    it(`${runtime}: an ordinary folder loses its pid files and this container’s home pid file; the plan names the same files`, async () => {
      const { root, folder, put, deps, remove } = fixture(runtime)
      withContainer(folder, runtime, 'cid-1')
      const inFolder = PIDS.map((rel) => put(rel, '123'))
      const home = path.join(root, 'home/.orcha')
      fs.mkdirSync(home, { recursive: true })
      const mine = path.join(home, 'notifier-cid-1.pid')
      const other = path.join(home, 'notifier-cid-2.pid')
      for (const p of [mine, other]) fs.writeFileSync(p, '123')
      const plan = await planRemoval('orcha-review', 'review', folder, deps, runtime)
      expect(plan.daemonPidFiles).toEqual([...inFolder, mine])
      const deletes = recordDeletes(deps)
      const result = await remove(OFF)
      expect(deletes).toEqual(plan.daemonPidFiles)
      expect([...inFolder, mine].map((p) => fs.existsSync(p))).toEqual([false, false, false])
      expect(fs.existsSync(other)).toBe(true)
      expect(result.warnings).toEqual([])
    })
  }

  it('the home pid file follows the container id, not the folder: it goes also when .claude is a link', async () => {
    const { root, folder, put, deps, remove } = fixture()
    withContainer(folder, 'native', 'cid-1')
    put(PIDS[0], 'pid of another project')
    const shared = shareClaude(root, folder)
    const home = path.join(root, 'home/.orcha')
    fs.mkdirSync(home, { recursive: true })
    const mine = path.join(home, 'notifier-cid-1.pid')
    fs.writeFileSync(mine, '123')
    const deletes = recordDeletes(deps)
    await remove(OFF)
    expect(deletes).toEqual([mine])
    expect(fs.existsSync(path.join(shared, '.orcha-notifier.pid'))).toBe(true)
  })

  it('a pid path that is a link to the database is left: the link and the database stay', async () => {
    const { folder, deps, remove } = fixture()
    const link = path.join(folder, PIDS[0])
    fs.symlinkSync('../.orcha/orcha.db', link)
    const deletes = recordDeletes(deps)
    const result = await remove(OFF)
    expect(deletes).toEqual([])
    expect(fs.lstatSync(link).isSymbolicLink()).toBe(true)
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
    expect(result.warnings).toContain(`Left ${PIDS[0]} untouched — a link puts it inside data that is kept.`)
  })

  it('a pid file that is a link to a file somewhere else: only the link goes', async () => {
    const { root, folder, remove } = fixture()
    const target = path.join(root, 'elsewhere.pid')
    fs.writeFileSync(target, '456')
    const link = path.join(folder, PIDS[1])
    fs.symlinkSync(target, link)
    const result = await remove(OFF)
    expect(fs.lstatSync(link, { throwIfNoEntry: false })).toBeUndefined()
    expect(fs.readFileSync(target, 'utf8')).toBe('456')
    expect(result.warnings).toEqual([])
  })
})

describe('Remove project: deleting the data never deletes what the dialog says is kept', () => {
  const DATA_ONLY: RemoveOptions = { deleteData: true, removeFiles: false }
  const DATA_AND_FILES: RemoveOptions = { deleteData: true, removeFiles: true }
  const gone = (p: string): boolean => fs.lstatSync(p, { throwIfNoEntry: false }) === undefined

  it('backups that a link puts inside the attachments folder stay; the rest of the attachments go', async () => {
    const { folder, put, deps, remove } = fixture()
    const backup = put('.claude/.orcha-attachments/archive/backup.sqlite', 'only backup')
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    fs.symlinkSync(path.dirname(backup), path.join(folder, '.orcha/backups'))
    const plan = await planRemoval('orcha-review', 'review', folder, deps, 'native')
    expect(plan.native?.backups).toBe(1)
    const result = await remove(DATA_ONLY)
    expect(fs.readFileSync(backup, 'utf8')).toBe('only backup')
    expect(fs.readlinkSync(path.join(folder, '.orcha/backups'))).toBe(path.dirname(backup))
    expect(gone(upload)).toBe(true)
    expect(gone(path.join(folder, '.orcha/orcha.db'))).toBe(true)
    expect(gone(path.join(folder, '.claude/orcha.json'))).toBe(true)
    expect(result.dataDeleted).toBe(true)
    expect(result.kept).toContain('1 database backup in .orcha/backups')
    expect(result.removed).toContain('Task attachments (except the data that is kept)')
    expect(result.removed).not.toContain('Task attachments')
    expect(result.warnings).toEqual(['Left part of the task attachments folder in place — it holds data that is kept (.orcha/backups).'])
  })

  for (const opts of [DATA_ONLY, DATA_AND_FILES]) {
    it(`saved output that a link puts inside the attachments folder stays (remove files ${opts.removeFiles})`, async () => {
      const { folder, put, remove } = fixture()
      const report = put('.claude/.orcha-attachments/out/report.md', 'only report')
      const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
      fs.symlinkSync(path.dirname(report), path.join(folder, '.orcha/saved-output'))
      const result = await remove(opts)
      expect(fs.readFileSync(report, 'utf8')).toBe('only report')
      expect(fs.readFileSync(path.join(folder, '.orcha/saved-output/report.md'), 'utf8')).toBe('only report')
      expect(gone(upload)).toBe(true)
      expect(result.removed).toContain('Task attachments (except the data that is kept)')
      expect(result.warnings).toContain('Left part of the task attachments folder in place — it holds data that is kept (.orcha/saved-output).')
    })
  }

  it('with the files removed too, backups are not promised: backups inside the attachments folder go', async () => {
    const { folder, put, remove } = fixture()
    const backup = put('.claude/.orcha-attachments/archive/backup.sqlite', 'backup')
    fs.symlinkSync(path.dirname(backup), path.join(folder, '.orcha/backups'))
    const result = await remove(DATA_AND_FILES)
    expect(gone(backup)).toBe(true)
    expect(result.removed).toContain('Task attachments')
    expect(result.kept.join(' ')).not.toContain('backup')
  })

  it('an attachments folder that is a link into the backups folder is left whole', async () => {
    const { folder, put, remove } = fixture()
    const backup = put('.orcha/backups/uploads/backup.sqlite', 'only backup')
    fs.symlinkSync(path.dirname(backup), path.join(folder, '.claude/.orcha-attachments'))
    const result = await remove(DATA_ONLY)
    expect(fs.readFileSync(backup, 'utf8')).toBe('only backup')
    expect(fs.lstatSync(path.join(folder, '.claude/.orcha-attachments')).isSymbolicLink()).toBe(true)
    expect(result.removed.join(' ')).not.toContain('Task attachments')
    expect(result.warnings).toEqual(['Left the task attachments untouched — a link puts them inside data that is kept (.orcha/backups).'])
  })

  it('a settings file that is a link into the attachments folder stays until the last step, then both go', async () => {
    const { folder, put, deps, remove } = fixture()
    const cfg = path.join(folder, '.claude/orcha.json')
    const real = put('.claude/.orcha-attachments/settings.json', fs.readFileSync(cfg, 'utf8'))
    put('.claude/.orcha-attachments/upload.txt', 'attachment')
    fs.rmSync(cfg)
    fs.symlinkSync(real, cfg)
    // The settings file must still be readable when the attachments have been deleted:
    // the next step (the settings delete) is made to fail once, and Try again must still work.
    const rmFile = deps.fs.rmFile
    let failed = false
    deps.fs.rmFile = (p) => {
      if (p === cfg && !failed) {
        failed = true
        expect(JSON.parse(fs.readFileSync(cfg, 'utf8')).project_name).toBe('review')
        throw new Error('EBUSY')
      }
      rmFile(p)
    }
    await expect(remove(DATA_ONLY)).rejects.toThrow('EBUSY')
    // The link became a real file before the attachments went, so the folder is still known.
    expect(fs.lstatSync(cfg).isSymbolicLink()).toBe(false)
    expect(JSON.parse(fs.readFileSync(cfg, 'utf8')).project_name).toBe('review')
    const result = await remove(DATA_ONLY)
    expect(gone(real)).toBe(true)
    expect(gone(cfg)).toBe(true)
    expect(gone(path.join(folder, '.claude/.orcha-attachments'))).toBe(true)
    expect(result.removed).toContain('.claude/orcha.json')
    expect(result.warnings.join(' ')).not.toContain('folder isn’t known')
  })

  it('a settings file inside saved output (linked .claude) is left, with a warning', async () => {
    const { folder, remove } = fixture()
    const archive = path.join(folder, '.orcha/saved-output')
    fs.mkdirSync(archive, { recursive: true })
    fs.renameSync(path.join(folder, '.claude'), path.join(archive, 'claude'))
    fs.symlinkSync(path.join(archive, 'claude'), path.join(folder, '.claude'))
    const result = await remove(DATA_ONLY)
    expect(fs.existsSync(path.join(archive, 'claude/orcha.json'))).toBe(true)
    expect(result.removed).not.toContain('.claude/orcha.json')
    expect(result.warnings).toContain('Left .claude/orcha.json untouched — a link puts it inside data that is kept.')
  })

  for (const [name, link] of [['a link into the backups folder', true], ['a path inside the backups folder', false]] as const) {
    it(`a database that is ${name} is not deleted: what is kept wins, and the result says so`, async () => {
      const { folder, put, remove, calls } = link ? fixture() : fixture('native', '.orcha/backups/main.db')
      const real = put('.orcha/backups/main.db', 'database and backup')
      const db = path.join(folder, '.orcha/orcha.db')
      fs.rmSync(db)
      if (link) fs.symlinkSync(real, db)
      const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
      const result = await remove(DATA_ONLY)
      expect(fs.readFileSync(real, 'utf8')).toBe('database and backup')
      expect(fs.existsSync(upload)).toBe(true)
      expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(true)
      expect(calls.filter((c) => c.startsWith('orcha down'))).toEqual(['orcha down'])
      expect(result.dataDeleted).toBe(false)
      expect(result.removed.join(' ')).not.toContain('Data ')
      expect(result.kept).toContain('1 database backup in .orcha/backups')
      expect(result.warnings[0]).toContain('The data was not deleted')
      expect(result.warnings[0]).toContain('.orcha/backups, which is kept')
    })
  }

  it('control: ordinary backups and saved output stay, the attachments and the database go, no warning', async () => {
    const { folder, put, remove } = fixture()
    const backup = put('.orcha/backups/backup.sqlite', 'backup')
    const report = put('.orcha/saved-output/report.md', 'report')
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    const result = await remove(DATA_ONLY)
    expect(fs.readFileSync(backup, 'utf8')).toBe('backup')
    expect(fs.readFileSync(report, 'utf8')).toBe('report')
    expect(gone(upload)).toBe(true)
    expect(gone(path.join(folder, '.orcha/orcha.db'))).toBe(true)
    expect(result.removed).toEqual(['Background services', 'Data .orcha/orcha.db', 'Task attachments', '.claude/orcha.json'])
    expect(result.warnings).toEqual([])
  })
})

describe('Remove project: what a link below kept data leads to is kept too (review round 5)', () => {
  const BOTH: RemoveOptions = { deleteData: true, removeFiles: true }
  const ONLY_DATA: RemoveOptions = { deleteData: true, removeFiles: false }

  for (const kept of ['backups', 'saved-output'] as const) {
    for (const shape of ['file', 'directory'] as const) {
      it(`${kept}: a ${shape} link into the attachments folder keeps its content`, async () => {
        const { folder, put, remove } = fixture()
        const payload = put('.claude/.orcha-attachments/archive/report.md', 'only retained copy')
        const disposable = put('.claude/.orcha-attachments/disposable.txt', 'delete me')
        fs.mkdirSync(path.join(folder, '.orcha', kept), { recursive: true })
        const link = path.join(folder, '.orcha', kept, shape === 'file' ? 'report.md' : 'archive')
        fs.symlinkSync(shape === 'file' ? payload : path.dirname(payload), link)
        const result = await remove(ONLY_DATA)
        expect(fs.readFileSync(shape === 'file' ? link : path.join(link, 'report.md'), 'utf8')).toBe('only retained copy')
        expect(fs.existsSync(disposable)).toBe(false)
        expect(result.removed).toContain('Task attachments (except the data that is kept)')
        expect(result.removed).not.toContain('Task attachments')
        expect(result.warnings.join(' ')).toContain(`it holds data that is kept (.orcha/${kept})`)
        expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(false)
      })
    }
  }

  it('saved output with a link deep below it stays with both choices on', async () => {
    const { folder, put, remove } = fixture()
    const payload = put('.claude/.orcha-attachments/archive/report.md', 'only retained copy')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output/agent'), { recursive: true })
    const link = path.join(folder, '.orcha/saved-output/agent/report')
    fs.symlinkSync(path.dirname(payload), link)
    const result = await remove(BOTH)
    expect(fs.readFileSync(path.join(link, 'report.md'), 'utf8')).toBe('only retained copy')
    expect(result.kept).toContain('Saved agent output in .orcha/saved-output')
    expect(result.warnings.join(' ')).toContain('it holds data that is kept (.orcha/saved-output)')
  })

  it('a chain of links (kept data -> another folder -> attachments) is followed, and a loop of links ends', async () => {
    const { folder, put, remove } = fixture()
    const payload = put('.claude/.orcha-attachments/report.md', 'only retained copy')
    const disposable = put('.claude/.orcha-attachments/disposable.txt', 'delete me')
    put('shelf/note.txt', 'the user’s own')
    fs.symlinkSync(payload, path.join(folder, 'shelf/report.md'))
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    fs.symlinkSync(path.join(folder, 'shelf'), path.join(folder, '.orcha/saved-output/shelf'))
    // a loop: shelf/back -> saved-output -> shelf -> ...
    fs.symlinkSync(path.join(folder, '.orcha/saved-output'), path.join(folder, 'shelf/back'))
    await remove(ONLY_DATA)
    expect(fs.readFileSync(path.join(folder, '.orcha/saved-output/shelf/report.md'), 'utf8')).toBe('only retained copy')
    expect(fs.existsSync(disposable)).toBe(false)
  })

  it('too many files below the kept data to read every link: nothing is deleted, and the result says so', async () => {
    const { folder, put, deps, remove, calls } = fixture()
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    const saved = fs.realpathSync.native(path.dirname(put('.orcha/saved-output/agent/report.md', 'report')))
    const listDir = deps.fs.listDir
    deps.fs.listDir = (p) => (p === saved ? Array.from({ length: KEEP_WALK_LIMIT + 1 }, (_, i) => `file-${i}`) : listDir(p))
    const result = await remove(BOTH)
    expect(result.dataDeleted).toBe(false)
    expect(result.filesRemoved).toBe(false)
    expect(calls).not.toContain('orcha down -v --yes')
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
    expect(fs.readFileSync(upload, 'utf8')).toBe('attachment')
    expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(true)
    expect(result.warnings.join(' ')).toContain('too many files to check for links')
  }, 30_000)
})

describe('Remove project: the settings file goes last, after the attachments (review round 5)', () => {
  const ONLY_DATA: RemoveOptions = { deleteData: true, removeFiles: false }

  it('a failed attachment delete with the settings linked into the attachments: Try again finishes', async () => {
    const { folder, put, deps, remove } = fixture()
    const cfg = path.join(folder, '.claude/orcha.json')
    const attachments = path.join(folder, '.claude/.orcha-attachments')
    const target = put('.claude/.orcha-attachments/settings.json', fs.readFileSync(cfg, 'utf8'))
    put('.claude/.orcha-attachments/disposable.txt', 'delete me')
    fs.rmSync(cfg)
    fs.symlinkSync(target, cfg)
    const rmrf = deps.fs.rmrf
    let failed = false
    deps.fs.rmrf = (p) => {
      if (p === attachments && !failed) {
        failed = true
        throw new Error('one-time EBUSY')
      }
      rmrf(p)
    }
    await expect(remove(ONLY_DATA)).rejects.toThrow('one-time EBUSY')
    expect(JSON.parse(fs.readFileSync(cfg, 'utf8')).project_name).toBe('review')
    const retried = await remove(ONLY_DATA)
    expect(fs.existsSync(target)).toBe(false)
    expect(fs.existsSync(attachments)).toBe(false)
    expect(fs.existsSync(cfg)).toBe(false)
    expect(retried.removed).toEqual(expect.arrayContaining(['Task attachments', '.claude/orcha.json']))
    expect(retried.warnings.join(' ')).not.toContain('folder isn’t known')
  })

  it('no delete runs after the settings file is gone', async () => {
    const { folder, put, deps, remove } = fixture()
    const cfg = path.join(folder, '.claude/orcha.json')
    const target = put('.claude/.orcha-attachments/settings.json', fs.readFileSync(cfg, 'utf8'))
    fs.rmSync(cfg)
    fs.symlinkSync(target, cfg)
    const late: string[] = []
    for (const op of ['rmrf', 'rmFile', 'writeText'] as const) {
      const real = deps.fs[op] as (...a: string[]) => void
      ;(deps.fs[op] as unknown) = (...a: string[]) => {
        const before = fs.existsSync(cfg)
        real(...a)
        if (!before) late.push(`${op} ${a[0]}`)
      }
    }
    await remove(ONLY_DATA)
    expect(fs.existsSync(cfg)).toBe(false)
    expect(late).toEqual([])
  })

  for (const removeFiles of [false, true]) {
    it(`a linked attachments folder that also holds the settings: the link goes, the files are named and left (remove files ${removeFiles})`, async () => {
      const { folder, put, remove } = fixture()
      const cfg = path.join(folder, '.claude/orcha.json')
      const target = put('uploads/settings.json', fs.readFileSync(cfg, 'utf8'))
      const upload = put('uploads/private-document.txt', 'private attachment')
      fs.symlinkSync(path.dirname(target), path.join(folder, '.claude/.orcha-attachments'))
      fs.rmSync(cfg)
      fs.symlinkSync(target, cfg)
      const result = await remove({ deleteData: true, removeFiles })
      expect(fs.readFileSync(upload, 'utf8')).toBe('private attachment')
      expect(fs.readFileSync(target, 'utf8')).toContain('review')
      expect(fs.lstatSync(path.join(folder, '.claude/.orcha-attachments'), { throwIfNoEntry: false })).toBeUndefined()
      expect(result.warnings).toContain(`The task attachments folder was a link: the link is removed, the files in ${path.dirname(target)} are left.`)
      expect(result.warnings.join(' ')).not.toContain('untouched')
      expect(result.removed).not.toContain('Task attachments')
      expect(result.removed).toContain('.claude/orcha.json')
    })
  }
})

describe('Remove project: kept data that cannot be read for certain stops every delete (review round 6)', () => {
  const ONLY_DATA: RemoveOptions = { deleteData: true, removeFiles: false }
  const BOTH: RemoveOptions = { deleteData: true, removeFiles: true }
  const ONLY_FILES: RemoveOptions = { deleteData: false, removeFiles: true }
  // An administrator account reads every folder, so a locked folder proves nothing there.
  const locked = process.getuid?.() === 0 ? it.skip : it

  for (const kept of ['backups', 'saved-output'] as const) {
    for (const [label, opts] of [['delete data', ONLY_DATA], ['both', BOTH]] as const) {
      // With both options the backups are not kept (they go with the files), so only saved output counts.
      if (kept === 'backups' && opts === BOTH) continue
      locked(`${label}: a folder below ${kept} that cannot be opened — nothing is deleted, the result says why`, async () => {
        const { folder, put, remove, calls } = fixture()
        const target = put('.claude/.orcha-attachments/report.md', 'retained content')
        const dir = path.join(folder, '.orcha', kept, 'private')
        fs.mkdirSync(dir, { recursive: true })
        fs.symlinkSync(target, path.join(dir, 'report.md'))
        fs.chmodSync(dir, 0o000)
        try {
          const result = await remove(opts)
          expect(fs.readFileSync(target, 'utf8')).toBe('retained content')
          expect(result.dataDeleted).toBe(false)
          expect(result.filesRemoved).toBe(false)
          expect(calls).not.toContain('orcha down -v --yes')
          expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
          expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(true)
          expect(result.removed).not.toContain('Task attachments')
          expect(result.warnings.join(' ')).toContain('cannot be read')
        } finally {
          fs.chmodSync(dir, 0o700)
        }
      })
    }
  }

  locked('remove files, data kept: a saved-output folder that cannot be opened — no file of the folder is deleted', async () => {
    const { folder, put, remove } = fixture('docker')
    const tab = put('.claude/orcha-tabs/report.md', 'retained content')
    const dir = path.join(folder, '.orcha/saved-output/private')
    fs.mkdirSync(dir, { recursive: true })
    fs.symlinkSync(tab, path.join(dir, 'report.md'))
    fs.chmodSync(dir, 0o000)
    try {
      const result = await remove(ONLY_FILES)
      expect(result.filesRemoved).toBe(false)
      expect(fs.readFileSync(tab, 'utf8')).toBe('retained content')
      expect(fs.existsSync(path.join(folder, '.orcha/docker-compose.yml'))).toBe(true)
      expect(result.warnings.join(' ')).toContain('cannot be read')
    } finally {
      fs.chmodSync(dir, 0o700)
    }
  })

  locked('a link below kept data that leads into a folder that cannot be opened — nothing is deleted', async () => {
    const { folder, put, remove } = fixture()
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    const vault = path.join(folder, 'vault')
    put('vault/report.md', 'report')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    fs.symlinkSync(path.join(vault, 'report.md'), path.join(folder, '.orcha/saved-output/report.md'))
    fs.chmodSync(vault, 0o000)
    try {
      const result = await remove(ONLY_DATA)
      expect(result.dataDeleted).toBe(false)
      expect(fs.readFileSync(upload, 'utf8')).toBe('attachment')
      expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
      expect(result.warnings.join(' ')).toContain('cannot be read')
    } finally {
      fs.chmodSync(vault, 0o700)
    }
  })

  it('a link below kept data that leads nowhere is no reason to stop: the data is deleted', async () => {
    const { folder, put, remove } = fixture()
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    fs.symlinkSync(path.join(folder, 'no-such-place/report.md'), path.join(folder, '.orcha/saved-output/report.md'))
    put('.orcha/saved-output/plain.md', 'a plain file is not a folder that cannot be read')
    const result = await remove(ONLY_DATA)
    expect(result.dataDeleted).toBe(true)
    expect(result.warnings).toEqual([])
    expect(fs.existsSync(upload)).toBe(false)
    expect(fs.readFileSync(path.join(folder, '.orcha/saved-output/plain.md'), 'utf8')).toContain('plain file')
  })

  it('a link below kept data that only leads back to itself cannot be followed: nothing is deleted', async () => {
    const { folder, put, remove } = fixture()
    const upload = put('.claude/.orcha-attachments/upload.txt', 'attachment')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    const a = path.join(folder, '.orcha/saved-output/a')
    const b = path.join(folder, '.orcha/saved-output/b')
    fs.symlinkSync(b, a)
    fs.symlinkSync(a, b)
    const result = await remove(ONLY_DATA)
    expect(result.dataDeleted).toBe(false)
    expect(fs.readFileSync(upload, 'utf8')).toBe('attachment')
    expect(result.warnings.join(' ')).toContain('cannot be read')
  })
})

describe('Remove project: the links on the way to kept content stay (review round 6)', () => {
  const BOTH: RemoveOptions = { deleteData: true, removeFiles: true }
  const ONLY_FILES: RemoveOptions = { deleteData: false, removeFiles: true }

  /** saved-output/report.md -> .orcha/<via>/report.md, .orcha/via -> shelf/, shelf/report.md -> `target`. */
  function chain(folder: string, target: string, text: (viaFile: string, shelf: string) => [string, string] = (v, s) => [v, s]) {
    const shelf = path.join(folder, 'shelf')
    fs.mkdirSync(shelf)
    fs.symlinkSync(target, path.join(shelf, 'report.md'))
    const via = path.join(folder, '.orcha/via')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    const saved = path.join(folder, '.orcha/saved-output/report.md')
    const [savedText, viaText] = text(path.join(via, 'report.md'), shelf)
    fs.symlinkSync(viaText, via)
    fs.symlinkSync(savedText, saved)
    expect(fs.readFileSync(saved, 'utf8')).toBe('retained content')
    return { saved, via }
  }

  it('both options: a saved report reached through a linked folder keeps that link and its content', async () => {
    const { folder, put, remove } = fixture()
    const target = put('.claude/.orcha-attachments/report.md', 'retained content')
    const disposable = put('.claude/.orcha-attachments/disposable.txt', 'delete me')
    const { saved, via } = chain(folder, target)
    const result = await remove(BOTH)
    expect(fs.readFileSync(saved, 'utf8')).toBe('retained content')
    expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
    expect(fs.existsSync(disposable)).toBe(false)
    expect(fs.existsSync(path.join(folder, '.orcha/orcha.db'))).toBe(false)
    expect(result.removed).toContain('.orcha (except saved-output, via)')
    expect(result.removed).toContain('Task attachments (except the data that is kept)')
    expect(result.removed).not.toContain('Task attachments')
    expect(result.kept).toContain('Saved agent output in .orcha/saved-output')
  })

  it('relative link texts: the same report stays readable', async () => {
    const { folder, put, remove } = fixture()
    const target = put('.claude/.orcha-attachments/report.md', 'retained content')
    const { saved, via } = chain(folder, target, () => ['../via/report.md', '../shelf'])
    await remove(BOTH)
    expect(fs.readFileSync(saved, 'utf8')).toBe('retained content')
    expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
  })

  it('a link text in another letter case (a Mac ignores the case): the same report stays readable', async (ctx) => {
    const { folder, put, remove } = fixture()
    if (!fs.existsSync(path.join(folder, '.ORCHA'))) return ctx.skip()
    const target = put('.claude/.orcha-attachments/report.md', 'retained content')
    const { saved, via } = chain(folder, target, () => [path.join(folder, '.ORCHA/VIA/report.md'), path.join(folder, 'SHELF')])
    await remove(BOTH)
    expect(fs.readFileSync(saved, 'utf8')).toBe('retained content')
    expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
  })

  it('Docker project, remove files: the link on the way and the content in an Embodent folder stay', async () => {
    const { folder, put, remove } = fixture('docker')
    const target = put('.claude/orcha-tabs/report.md', 'retained content')
    const disposable = put('.claude/orcha-tabs/disposable.txt', 'delete me')
    const { saved, via } = chain(folder, target)
    const result = await remove(ONLY_FILES)
    expect(result.filesRemoved).toBe(true)
    expect(fs.readFileSync(saved, 'utf8')).toBe('retained content')
    expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
    expect(fs.existsSync(disposable)).toBe(false)
    expect(fs.existsSync(path.join(folder, '.orcha/docker-compose.yml'))).toBe(false)
  })

  it('a backup reached through a linked folder keeps that link when the data is kept', async () => {
    const { folder, put, remove } = fixture()
    const target = put('.claude/orcha-tabs/backup.db', 'retained content')
    fs.mkdirSync(path.join(folder, 'shelf'))
    fs.symlinkSync(target, path.join(folder, 'shelf/backup.db'))
    fs.symlinkSync(path.join(folder, 'shelf'), path.join(folder, '.orcha/via'))
    fs.mkdirSync(path.join(folder, '.orcha/backups'))
    const backup = path.join(folder, '.orcha/backups/backup.db')
    fs.symlinkSync(path.join(folder, '.orcha/via/backup.db'), backup)
    await remove(ONLY_FILES)
    expect(fs.readFileSync(backup, 'utf8')).toBe('retained content')
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
  })
})

describe('Remove project: what one worktree saves protects the worktrees after it (review round 6)', () => {
  function twoWorktrees(save: (saved: string, second: string) => void) {
    const fx = fixture()
    const { folder, put, deps } = fx
    const first = path.join(folder, '.orcha-worktrees/agent-a')
    const second = path.join(folder, '.orcha-worktrees/agent-b')
    put('.orcha-worktrees/agent-a/result.md', 'result')
    const report = put('.orcha-worktrees/agent-b/report.md', 'tracked report')
    const saved = path.join(folder, '.orcha/saved-output/agent-a')
    const removedTrees: string[] = []
    const baseRun = deps.run
    deps.run = async (cmd, args, cwd) => {
      if (cmd === 'orcha' && args[0] === 'worktrees') {
        if (args[1] === 'list') {
          const state = (i: number): string => (!args.includes('--offline') ? 'in-use' : i === 0 ? 'has-output' : 'clean')
          return { stdout: JSON.stringify({ ok: true, items: [first, second].map((p, i) => ({ path: p, state: state(i), branch: `orcha/agent-${i === 0 ? 'a' : 'b'}` })) }) }
        }
        if (args[1] === 'remove') {
          if (args[2] === first) save(saved, second)
          fs.rmSync(args[2], { recursive: true })
          removedTrees.push(path.basename(args[2]))
          return { stdout: JSON.stringify({ ok: true, branch_note: 'deleted' }) }
        }
        throw new Error(`unexpected worktree operation: ${args.join(' ')}`)
      }
      return baseRun(cmd, args, cwd)
    }
    return { ...fx, second, report, saved, removedTrees }
  }

  it('the first removal saves a link into the second worktree: the second worktree is kept, with a warning', async () => {
    const { remove, report, saved, removedTrees } = twoWorktrees((dir, second) => {
      fs.mkdirSync(dir, { recursive: true })
      fs.symlinkSync(path.join(second, 'report.md'), path.join(dir, 'result.md'))
    })
    const result = await remove()
    expect(removedTrees).toEqual(['agent-a'])
    expect(fs.readFileSync(path.join(saved, 'result.md'), 'utf8')).toBe('tracked report')
    expect(fs.readFileSync(report, 'utf8')).toBe('tracked report')
    expect(result.removed).toContain('Worktree agent-a')
    expect(result.removed).not.toContain('Worktree agent-b')
    expect(result.warnings).toContain('Kept worktree agent-b — it holds data that is kept.')
    expect(result.kept).toContain('Saved agent output in .orcha/saved-output')
  })

  it('the first removal saves plain files: the second worktree goes as before', async () => {
    const { remove, saved, removedTrees } = twoWorktrees((dir) => {
      fs.mkdirSync(dir, { recursive: true })
      fs.writeFileSync(path.join(dir, 'result.md'), 'result')
    })
    const result = await remove()
    expect(removedTrees).toEqual(['agent-a', 'agent-b'])
    expect(fs.readFileSync(path.join(saved, 'result.md'), 'utf8')).toBe('result')
    expect(result.warnings).toEqual([])
  })

  it('the first removal saves a folder that cannot be opened: no more worktree and no file is deleted', async () => {
    if (process.getuid?.() === 0) return
    let lockedDir = ''
    const { folder, remove, report, removedTrees } = twoWorktrees((dir) => {
      lockedDir = path.join(dir, 'private')
      fs.mkdirSync(lockedDir, { recursive: true })
      fs.chmodSync(lockedDir, 0o000)
    })
    try {
      const result = await remove()
      expect(removedTrees).toEqual(['agent-a'])
      expect(fs.readFileSync(report, 'utf8')).toBe('tracked report')
      expect(result.filesRemoved).toBe(false)
      expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
      expect(result.warnings.join(' ')).toContain('cannot be read')
    } finally {
      if (lockedDir) fs.chmodSync(lockedDir, 0o700)
    }
  })
})

describe('Remove project: a ".." in a link text is taken where the system takes it (review round 7)', () => {
  for (const dotdot of [true, false]) {
    it(`a saved report through a linked folder ${dotdot ? 'and ".."' : '(control: no "..")'} keeps the link and the content, with the data deleted`, async () => {
      const { folder, put, remove } = fixture()
      const target = put('.claude/.orcha-attachments/report.md', 'retained content')
      put('.claude/.orcha-attachments/other.png', 'attachment')
      fs.mkdirSync(path.join(folder, 'shelf/deep'), { recursive: true })
      fs.symlinkSync(target, path.join(folder, 'shelf/report.md'))
      const via = path.join(folder, '.orcha/via')
      fs.symlinkSync(path.join(folder, 'shelf', dotdot ? 'deep' : ''), via)
      const saved = put('.orcha/saved-output/keep.txt', 'plain')
      const link = path.join(folder, '.orcha/saved-output/report.md')
      fs.symlinkSync(via + (dotdot ? '/../report.md' : '/report.md'), link)
      const result = await remove({ deleteData: true, removeFiles: true })
      expect(fs.readFileSync(link, 'utf8')).toBe('retained content')
      expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
      expect(fs.readFileSync(saved, 'utf8')).toBe('plain')
      expect(fs.existsSync(path.join(folder, '.claude/.orcha-attachments/other.png'))).toBe(false)
      expect(result.removed).toContain('Task attachments (except the data that is kept)')
      expect(result.kept).toContain('Saved agent output in .orcha/saved-output')
    })
  }

  it('the folder that a ".." leaves stays, and the cleanup still empties what is around it', async () => {
    const { folder, put, remove } = fixture()
    const content = put('.claude/orcha-tabs/a/report.md', 'retained content')
    put('.claude/orcha-tabs/a/deep/scratch.txt', 'scratch')
    put('.claude/orcha-tabs/tab.json', '{}')
    fs.symlinkSync(path.join(folder, '.claude/orcha-tabs/a/deep'), path.join(folder, '.orcha/via'))
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    const link = path.join(folder, '.orcha/saved-output/report.md')
    fs.symlinkSync(path.join(folder, '.orcha/via') + '/../report.md', link)
    expect(fs.readFileSync(link, 'utf8')).toBe('retained content')
    await remove()
    expect(fs.readFileSync(link, 'utf8')).toBe('retained content')
    expect(fs.readFileSync(content, 'utf8')).toBe('retained content')
    expect(fs.statSync(path.join(folder, '.claude/orcha-tabs/a/deep')).isDirectory()).toBe(true)
    expect(fs.existsSync(path.join(folder, '.claude/orcha-tabs/tab.json'))).toBe(false)
  })

  it('a link text that goes up with ".." from saved output does not stop the cleanup of .orcha', async () => {
    const { folder, put, remove } = fixture()
    const content = put('.claude/orcha-tabs/report.md', 'retained content')
    fs.mkdirSync(path.join(folder, '.claude/orcha-tabs/x'), { recursive: true })
    put('.orcha/state.json', '{}')
    fs.mkdirSync(path.join(folder, '.orcha/saved-output'), { recursive: true })
    const link = path.join(folder, '.orcha/saved-output/report.md')
    fs.symlinkSync('../../.claude/orcha-tabs/x/../report.md', link)
    expect(fs.readFileSync(link, 'utf8')).toBe('retained content')
    const result = await remove()
    expect(fs.readFileSync(link, 'utf8')).toBe('retained content')
    expect(fs.readFileSync(content, 'utf8')).toBe('retained content')
    expect(fs.statSync(path.join(folder, '.claude/orcha-tabs/x')).isDirectory()).toBe(true)
    expect(fs.existsSync(path.join(folder, '.orcha/state.json'))).toBe(false)
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
    expect(result.filesRemoved).toBe(true)
  })

  it('a database path set with ".." after a linked folder: the real file is the data, and the link on its way stays', async () => {
    const { folder, put, deps, remove } = fixture('native', '.orcha/via/../live.db')
    const db = put('store/live.db', 'custom database')
    fs.mkdirSync(path.join(folder, 'store/deep'))
    const via = path.join(folder, '.orcha/via')
    fs.symlinkSync(path.join(folder, 'store/deep'), via)
    const asSet = path.join(folder, '.orcha/via') + '/../live.db'
    expect(fs.readFileSync(asSet, 'utf8')).toBe('custom database')
    const plan = await planRemoval('orcha-review', 'review', folder, deps, 'native')
    expect(plan.native?.dbFiles.length).toBe(1)
    await remove()
    expect(fs.readFileSync(asSet, 'utf8')).toBe('custom database')
    expect(fs.readFileSync(db, 'utf8')).toBe('custom database')
    expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
  })
})

describe('Remove project: the links in the path above a kept place stay (review round 7)', () => {
  for (const arrangement of ['direct', 'via', 'multi'] as const) {
    it(`.orcha is a link (${arrangement}): the database and saved output stay reachable by their set paths`, async () => {
      const { folder, put, remove } = fixture()
      put('.orcha/saved-output/report.md', 'retained report')
      const dataRoot = path.join(folder, 'data-root')
      fs.renameSync(path.join(folder, '.orcha'), dataRoot)
      put('.claude/orcha-tabs/tab.json', '{}')
      const via = path.join(folder, '.claude/orcha-tabs/via')
      if (arrangement === 'multi') {
        fs.mkdirSync(path.join(folder, 'shelf'))
        fs.symlinkSync(dataRoot, path.join(folder, 'shelf/content'))
        fs.symlinkSync(path.join(folder, 'shelf'), via)
        fs.symlinkSync(via + '/content', path.join(folder, '.orcha'))
      } else if (arrangement === 'via') {
        fs.symlinkSync(dataRoot, via)
        fs.symlinkSync(via, path.join(folder, '.orcha'))
      } else {
        fs.symlinkSync(dataRoot, path.join(folder, '.orcha'))
      }
      const result = await remove()
      expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database')
      expect(fs.readFileSync(path.join(folder, '.orcha/saved-output/report.md'), 'utf8')).toBe('retained report')
      // The cleanup still does its work around the links that stay.
      expect(fs.existsSync(path.join(folder, '.claude/orcha-tabs/tab.json'))).toBe(false)
      if (arrangement !== 'direct') expect(fs.lstatSync(via).isSymbolicLink()).toBe(true)
      expect(result.kept).toContain('Data .orcha/orcha.db')
    })
  }

  it('a kept link is only the link: .claude as a link to a folder inside the project is still cleaned', async () => {
    const { folder, put, remove } = fixture()
    fs.renameSync(path.join(folder, '.claude'), path.join(folder, 'dot-claude'))
    fs.symlinkSync(path.join(folder, 'dot-claude'), path.join(folder, '.claude'))
    put('dot-claude/orcha-tabs/tab.json', '{}')
    const result = await remove()
    expect(fs.existsSync(path.join(folder, 'dot-claude/orcha-tabs'))).toBe(false)
    expect(fs.lstatSync(path.join(folder, '.claude')).isSymbolicLink()).toBe(true)
    expect(JSON.parse(fs.readFileSync(path.join(folder, '.claude/orcha.json'), 'utf8')).project_name).toBe('review')
    expect(result.removed).toContain('.claude/orcha-tabs')
  })
})

describe('Remove project: the kept list is read again after a worktree removal that fails (review round 7)', () => {
  for (const failFirst of [true, false]) {
    it(`the first removal saves a link into the second worktree and ${failFirst ? 'then fails' : 'succeeds (control)'}: the second worktree is kept`, async () => {
      const { folder, put, deps, remove } = fixture()
      const first = path.join(folder, '.orcha-worktrees/agent-a')
      const second = path.join(folder, '.orcha-worktrees/agent-b')
      put('.orcha-worktrees/agent-a/result.md', 'result')
      const report = put('.orcha-worktrees/agent-b/report.md', 'tracked report')
      const saved = path.join(folder, '.orcha/saved-output/agent-a/result.md')
      const asked: string[] = []
      const baseRun = deps.run
      deps.run = async (cmd, args, cwd) => {
        if (cmd === 'orcha' && args[0] === 'worktrees') {
          if (args[1] === 'list') {
            const state = (i: number): string => (!args.includes('--offline') ? 'in-use' : i === 0 ? 'has-output' : 'clean')
            return { stdout: JSON.stringify({ ok: true, items: [first, second].map((p, i) => ({ path: p, state: state(i), branch: `orcha/agent-${i === 0 ? 'a' : 'b'}` })) }) }
          }
          if (args[1] === 'remove') {
            asked.push(path.basename(args[2]))
            if (args[2] === first) {
              // As the CLI does: the output is saved first, the worktree goes last.
              fs.mkdirSync(path.dirname(saved), { recursive: true })
              fs.symlinkSync(path.join(second, 'report.md'), saved)
              if (failFirst) return { stdout: JSON.stringify({ ok: false, reason: 'git could not remove it' }) }
            }
            fs.rmSync(args[2], { recursive: true })
            return { stdout: JSON.stringify({ ok: true, branch_note: 'deleted' }) }
          }
          throw new Error(`unexpected worktree operation: ${args.join(' ')}`)
        }
        return baseRun(cmd, args, cwd)
      }
      const result = await remove()
      expect(asked).toEqual(['agent-a'])
      expect(fs.readFileSync(saved, 'utf8')).toBe('tracked report')
      expect(fs.readFileSync(report, 'utf8')).toBe('tracked report')
      expect(fs.existsSync(first)).toBe(failFirst)
      expect(result.warnings).toContain('Kept worktree agent-b — it holds data that is kept.')
      if (failFirst) expect(result.warnings).toContain('Kept worktree agent-a — git could not remove it.')
      expect(result.removed).not.toContain('Worktree agent-b')
    })
  }
})
