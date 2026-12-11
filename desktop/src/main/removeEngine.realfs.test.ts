/** Remove project on the real filesystem (GH #289, review of PR #475): what "keep the data"
 *  must never delete, and what a cleanup must never reach. Every write and delete stays in a
 *  fresh temporary tree; the production adapter (nodeRemoveFs) does the file work. No Docker,
 *  CLI or process receives a command. */
import { afterEach, describe, expect, it } from 'vitest'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { planRemoval, removeProject, type RemoveDeps } from './removeEngine'
import { nodeRemoveFs } from './removeHost'
import type { RemoveOptions } from '../shared/types'

const roots: string[] = []
afterEach(() => {
  for (const root of roots.splice(0)) fs.rmSync(root, { recursive: true, force: true })
})

function fixture(dbPath?: string) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'gh289-realfs-'))
  roots.push(root)
  const folder = path.join(root, 'project')
  fs.mkdirSync(path.join(folder, '.claude'), { recursive: true })
  fs.mkdirSync(path.join(folder, '.orcha'), { recursive: true })
  fs.writeFileSync(path.join(folder, '.claude/orcha.json'), JSON.stringify({ runtime: 'native', project_name: 'review', db_path: dbPath }))
  const cli: string[][] = []
  const deps: RemoveDeps = {
    fs: { ...nodeRemoveFs },
    home: path.join(root, 'home'),
    docker: async () => {
      throw new Error('Docker absent')
    },
    run: async (cmd, args) => {
      if (cmd === 'orcha' && args[0] === 'worktrees') return { stdout: JSON.stringify({ ok: true, items: [] }) }
      if (cmd === 'orcha') cli.push(args)
      // What the CLI does on `down -v`: unlink the configured path and its companions.
      if (cmd === 'orcha' && args[0] === 'down' && args.includes('-v')) {
        const db = path.resolve(folder, dbPath ?? '.orcha/orcha.db')
        for (const p of [db, `${db}-wal`, `${db}-shm`]) fs.rmSync(p, { force: true })
      }
      return { stdout: '' }
    },
    processDeps: {
      findByCommand: async () => [],
      cwdOf: async () => null,
      kill: () => {
        throw new Error('unexpected process kill')
      }
    }
  }
  const remove = (opts: RemoveOptions = { deleteData: false, removeFiles: true }) =>
    removeProject('orcha-review', 'review', folder, opts, deps, () => {}, 'native')
  return { root, folder, deps, remove, cli }
}

describe('Remove project, no-Docker: keep-data boundaries on the real filesystem', () => {
  it('keeps a configured database that lies inside a folder the cleanup removes', async () => {
    const { folder, remove } = fixture('.claude/orcha-tabs/data.sqlite')
    const database = path.join(folder, '.claude/orcha-tabs/data.sqlite')
    fs.mkdirSync(path.dirname(database), { recursive: true })
    fs.writeFileSync(database, 'database sentinel')
    fs.writeFileSync(`${database}-wal`, 'wal sentinel')
    fs.writeFileSync(path.join(folder, '.claude/orcha-tabs/lead.json'), '{}')
    const result = await remove()
    expect(result.dataDeleted).toBe(false)
    expect(fs.readFileSync(database, 'utf8')).toBe('database sentinel')
    expect(fs.readFileSync(`${database}-wal`, 'utf8')).toBe('wal sentinel')
    expect(fs.existsSync(path.join(folder, '.claude/orcha-tabs/lead.json'))).toBe(false)
    expect(result.removed).toContain('.claude/orcha-tabs (except data.sqlite, data.sqlite-wal)')
  })

  it('keeps the file behind a database path that is a symbolic link', async () => {
    const { folder, remove } = fixture()
    const database = path.join(folder, '.orcha/live.sqlite')
    fs.writeFileSync(database, 'database sentinel')
    fs.writeFileSync(`${database}-wal`, 'wal sentinel')
    fs.writeFileSync(path.join(folder, '.orcha/state.json'), '{}')
    fs.symlinkSync('live.sqlite', path.join(folder, '.orcha/orcha.db'))
    const result = await remove()
    expect(result.dataDeleted).toBe(false)
    expect(fs.readFileSync(database, 'utf8')).toBe('database sentinel')
    expect(fs.readFileSync(`${database}-wal`, 'utf8')).toBe('wal sentinel')
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database sentinel')
    expect(fs.existsSync(path.join(folder, '.orcha/state.json'))).toBe(false)
  })

  it('keeps a database reached through a linked folder inside .orcha, and the link', async () => {
    const { root, folder, remove } = fixture('.orcha/data/live.sqlite')
    const external = path.join(root, 'shared-data')
    fs.mkdirSync(external)
    fs.writeFileSync(path.join(external, 'live.sqlite'), 'database sentinel')
    fs.writeFileSync(path.join(external, 'unrelated.txt'), 'unrelated content')
    fs.symlinkSync(external, path.join(folder, '.orcha/data'))
    await remove()
    expect(fs.readFileSync(path.join(folder, '.orcha/data/live.sqlite'), 'utf8')).toBe('database sentinel')
    expect(fs.existsSync(path.join(external, 'unrelated.txt'))).toBe(true)
  })

  it('does not delete files outside the project through a linked .orcha folder', async () => {
    const { root, folder, remove } = fixture()
    const external = path.join(root, 'other-project-state')
    fs.mkdirSync(external)
    fs.writeFileSync(path.join(external, 'orcha.db'), 'database sentinel')
    const unrelated = path.join(external, 'unrelated.txt')
    fs.writeFileSync(unrelated, 'unrelated content')
    fs.rmdirSync(path.join(folder, '.orcha'))
    fs.symlinkSync(external, path.join(folder, '.orcha'))
    const result = await remove()
    expect(fs.existsSync(unrelated)).toBe(true)
    expect(fs.readFileSync(path.join(external, 'orcha.db'), 'utf8')).toBe('database sentinel')
    expect(fs.lstatSync(path.join(folder, '.orcha')).isSymbolicLink()).toBe(true)
    expect(result.warnings.join(' ')).toContain('Left .orcha untouched')
  })

  it('with the data deleted, a linked .orcha folder goes as a link: its target keeps its other files', async () => {
    const { root, folder, remove } = fixture()
    const external = path.join(root, 'other-project-state')
    fs.mkdirSync(external)
    fs.writeFileSync(path.join(external, 'orcha.db'), 'database sentinel')
    const unrelated = path.join(external, 'unrelated.txt')
    fs.writeFileSync(unrelated, 'unrelated content')
    fs.rmdirSync(path.join(folder, '.orcha'))
    fs.symlinkSync(external, path.join(folder, '.orcha'))
    const result = await remove({ deleteData: true, removeFiles: true })
    expect(result.dataDeleted).toBe(true)
    expect(fs.existsSync(path.join(external, 'orcha.db'))).toBe(false)
    expect(fs.existsSync(unrelated)).toBe(true)
    expect(fs.existsSync(path.join(folder, '.orcha'))).toBe(false)
  })

  it('does not delete through a linked .claude folder that is outside the project', async () => {
    const { root, folder, remove } = fixture()
    const external = path.join(root, 'shared-claude')
    fs.renameSync(path.join(folder, '.claude'), external)
    fs.mkdirSync(path.join(external, 'orcha-tabs'))
    fs.writeFileSync(path.join(external, 'orcha-tabs/lead.json'), '{}')
    fs.mkdirSync(path.join(external, 'commands'))
    fs.writeFileSync(path.join(external, 'commands/orcha-inbox.md'), 'managed command')
    fs.symlinkSync(external, path.join(folder, '.claude'))
    fs.writeFileSync(path.join(folder, '.orcha/orcha.db'), 'database sentinel')
    const result = await remove()
    expect(fs.existsSync(path.join(external, 'orcha-tabs/lead.json'))).toBe(true)
    expect(fs.existsSync(path.join(external, 'commands/orcha-inbox.md'))).toBe(true)
    expect(fs.readFileSync(path.join(folder, '.orcha/orcha.db'), 'utf8')).toBe('database sentinel')
    expect(result.warnings.join(' ')).toContain('outside the project folder')
  })

  it('control: keeps a database in a nested folder of .orcha and removes its neighbours', async () => {
    const { folder, remove } = fixture('.orcha/data/live.sqlite')
    const database = path.join(folder, '.orcha/data/live.sqlite')
    fs.mkdirSync(path.dirname(database), { recursive: true })
    fs.writeFileSync(database, 'database sentinel')
    fs.writeFileSync(path.join(folder, '.orcha/data/other.txt'), 'x')
    fs.mkdirSync(path.join(folder, '.orcha/logs'))
    fs.writeFileSync(path.join(folder, '.orcha/logs/serve.log'), 'x')
    await remove()
    expect(fs.readFileSync(database, 'utf8')).toBe('database sentinel')
    expect(fs.existsSync(path.join(folder, '.orcha/data/other.txt'))).toBe(false)
    expect(fs.existsSync(path.join(folder, '.orcha/logs'))).toBe(false)
  })

  it('with the data deleted, the file behind a linked database path goes too', async () => {
    const { folder, remove, cli } = fixture()
    const database = path.join(folder, '.orcha/live.sqlite')
    fs.writeFileSync(database, 'database sentinel')
    fs.writeFileSync(`${database}-wal`, 'wal sentinel')
    fs.symlinkSync('live.sqlite', path.join(folder, '.orcha/orcha.db'))
    const plan = await planRemoval('orcha-review', 'review', folder, fixtureDeps(folder), 'native')
    expect(plan.native?.dbFiles.map((f) => path.basename(f.name)).sort()).toEqual(['live.sqlite', 'live.sqlite-wal', 'orcha.db'])
    const result = await remove({ deleteData: true, removeFiles: false })
    // A linked database: the CLI only stops the project; the engine deletes the real file, then the link.
    expect(cli[0]).toEqual(['down'])
    expect(result.dataDeleted).toBe(true)
    expect(fs.existsSync(database)).toBe(false)
    expect(fs.existsSync(`${database}-wal`)).toBe(false)
  })

  it('keeps the settings file until the cleanup has finished, so a failed removal can be tried again', async () => {
    const { folder, deps, remove } = fixture()
    const command = path.join(folder, '.claude/commands/orcha-leftover.md')
    fs.mkdirSync(path.dirname(command), { recursive: true })
    fs.writeFileSync(command, 'managed command')
    const realRemove = deps.fs.rmFile
    let first = true
    deps.fs.rmFile = (p) => {
      if (p === command && first) {
        first = false
        throw new Error('transient file removal failure')
      }
      realRemove(p)
    }
    const both: RemoveOptions = { deleteData: true, removeFiles: true }
    await expect(remove(both)).rejects.toThrow('transient file removal failure')
    expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(true)
    const result = await remove(both)
    expect(fs.existsSync(command)).toBe(false)
    expect(fs.existsSync(path.join(folder, '.claude/orcha.json'))).toBe(false)
    expect(fs.existsSync(path.join(folder, '.claude'))).toBe(false)
    expect(result.filesRemoved).toBe(true)
  })
})

/** Read-only deps for a plan on `folder` (same adapter, no CLI effects). */
function fixtureDeps(folder: string): RemoveDeps {
  return {
    fs: nodeRemoveFs,
    home: path.join(path.dirname(folder), 'home'),
    docker: async () => {
      throw new Error('Docker absent')
    },
    run: async () => ({ stdout: '' })
  }
}
