import { afterEach, describe, expect, it } from 'vitest'
import { appendFile, mkdtemp, rm, writeFile } from 'fs/promises'
import os from 'os'
import path from 'path'
import { CacheHitStatsService, parseSessionsParam } from '../cache-stats.ts'

const rec = (sessionId, at, input, cacheRead, cacheWrite = 0) =>
  JSON.stringify({ id: `${sessionId}-${at}`, at, sessionKey: sessionId, sessionId, inputTokens: input, cacheReadTokens: cacheRead, cacheWriteTokens: cacheWrite }) + '\n'

const dirs = []
const tmp = async () => { const d = await mkdtemp(path.join(os.tmpdir(), 'cache-stats-')); dirs.push(d); return d }
afterEach(async () => { await Promise.all(dirs.splice(0).map(d => rm(d, { recursive: true, force: true }))) })

describe('CacheHitStatsService', () => {
  it('aggregates across months, skips bad lines, holds partial tail, and tails incrementally', async () => {
    const dir = await tmp()
    // 2026-09: A 两轮；坏 JSON；B 一条 prompt=0
    await writeFile(path.join(dir, '2026-09.jsonl'),
      rec('A', 1000, 100, 0) + '{not json\n' + rec('A', 2000, 10, 90) + rec('B', 1500, 0, 0))
    // 2026-10: A 一轮 + 半行残片 (A, 未写完)
    const full = rec('A', 3000, 50, 50, 0)
    const partialRec = rec('A', 4000, 0, 300, 100)
    await writeFile(path.join(dir, '2026-10.jsonl'), full + partialRec.slice(0, 40))
    await writeFile(path.join(dir, 'notes.txt'), 'ignore')

    let clock = Date.parse('2026-10-15T00:00:00Z')
    const svc = new CacheHitStatsService(dir, 'UTC', () => clock)

    const first = await svc.getStats()
    expect(first.partial).toBe(true) // 首次立刻返回，后台扫描
    await svc.refresh()
    clock += 1000
    const s1 = await svc.getStats()
    expect(s1.partial).toBe(false)
    expect(s1.month).toBe('2026-10')
    expect(s1.scannedFiles).toEqual(['2026-09.jsonl', '2026-10.jsonl'])
    // 全站：A(100,0)+(100,90 → prompt100)+(100,50)=300 prompt,140 read ; B prompt 0
    expect(s1.global).toMatchObject({ cacheReadTokens: 140, promptTokens: 300, turns: 4 })
    expect(s1.global.hitPercent).toBeCloseTo(46.666, 2)
    expect(s1.monthHit).toMatchObject({ cacheReadTokens: 50, promptTokens: 100, turns: 1, hitPercent: 50 })
    expect(s1.sessions.A.latest).toMatchObject({ cacheReadTokens: 50, promptTokens: 100, hitPercent: 50, turns: 1 })
    expect(s1.sessions.A.lastAt).toBe(3000)
    expect(s1.sessions.A.cumulative).toMatchObject({ cacheReadTokens: 140, promptTokens: 300, turns: 3 })
    expect(s1.sessions.B.latest.hitPercent).toBeNull()
    expect(s1.sessions.B.cumulative.hitPercent).toBeNull()
    expect(s1.sessions.B.cumulative.turns).toBe(1)

    // 20s 内：缓存，不读新增字节
    await appendFile(path.join(dir, '2026-10.jsonl'), partialRec.slice(40) + rec('C', 5000, 10, 90))
    clock += 5000
    const cached = await svc.getStats()
    expect(cached.sessions.C).toBeUndefined()
    expect(cached.sessions.A.cumulative.turns).toBe(3)

    // 超过 20s：增量 tail，半行拼接完整，数值继续增长
    clock += 20_000
    const s2 = await svc.getStats()
    expect(s2.sessions.A.latest).toMatchObject({ cacheReadTokens: 300, promptTokens: 400, hitPercent: 75 })
    expect(s2.sessions.A.lastAt).toBe(4000)
    expect(s2.sessions.A.cumulative).toMatchObject({ cacheReadTokens: 440, promptTokens: 700, turns: 4 })
    expect(s2.sessions.C.latest).toMatchObject({ cacheReadTokens: 90, promptTokens: 100, hitPercent: 90 })
    expect(s2.global).toMatchObject({ cacheReadTokens: 530, promptTokens: 800, turns: 6 })
    expect(s2.monthHit).toMatchObject({ cacheReadTokens: 440, promptTokens: 600, turns: 3 })
  })

  it('does not double count on repeated refresh and rescans a shrunk file', async () => {
    const dir = await tmp()
    const file = path.join(dir, '2026-11.jsonl')
    await writeFile(file, rec('A', 1, 10, 90) + rec('A', 2, 10, 90))
    const svc = new CacheHitStatsService(dir, 'UTC', () => 1_800_000_000_000)
    await svc.refresh(); await svc.refresh()
    expect((await svc.getStats()).sessions.A.cumulative.turns).toBe(2)
    await writeFile(file, rec('A', 3, 50, 50))
    await svc.refresh()
    const s = await svc.getStats()
    expect(s.sessions.A.cumulative).toMatchObject({ turns: 1, hitPercent: 50 })
    expect(s.sessions.A.latest.hitPercent).toBe(50)
  })

  it('returns empty stats when directory is missing', async () => {
    const svc = new CacheHitStatsService('/nonexistent/cache-stats-dir', 'UTC', () => 0)
    await svc.refresh()
    const s = await svc.getStats()
    expect(s.partial).toBe(false)
    expect(s.global.hitPercent).toBeNull()
    expect(s.sessions).toEqual({})
  })

  it('trims returned sessions by ?sessions ids or recent 30 days without changing global totals', async () => {
    const dir = await tmp()
    const now = Date.parse('2026-11-20T00:00:00Z')
    const day = 86_400_000
    await writeFile(path.join(dir, '2026-11.jsonl'),
      rec('A', now - day, 10, 90) + rec('B', now - 2 * day, 10, 90) + rec('C', now - 60 * day, 10, 90))
    const svc = new CacheHitStatsService(dir, 'UTC', () => now)
    await svc.refresh()
    const all = await svc.getStats()
    expect(Object.keys(all.sessions).sort()).toEqual(['A', 'B', 'C'])

    const picked = await svc.getStats(undefined, { sessionIds: ['A', 'C'] })
    expect(Object.keys(picked.sessions).sort()).toEqual(['A', 'C'])
    expect(picked.global).toEqual(all.global)
    expect(picked.monthHit).toEqual(all.monthHit)

    const recent = await svc.getStats(undefined, { recentDays: 30 })
    expect(Object.keys(recent.sessions).sort()).toEqual(['A', 'B'])
    expect(recent.global.turns).toBe(3)

    expect(parseSessionsParam('a%2Cb,c')).toEqual(['a,b', 'c'])
    expect(parseSessionsParam('%E0%A4%A')).toBeUndefined()
    expect(parseSessionsParam(Array.from({ length: 201 }, (_, i) => `s${i}`).join(','))).toBeUndefined()
    expect(parseSessionsParam('x'.repeat(201))).toBeUndefined()
    expect(parseSessionsParam('')).toBeUndefined()
  })
})
