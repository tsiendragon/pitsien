import { basename } from 'node:path'
import type { LiveSessionModelOption, LiveSessionSummary } from '../../../shared/src/live-sessions.js'
import type { Catalog } from './catalog.js'
import { DashboardRequestError, type DashboardClient } from './dashboardClient.js'
import type { Binding, Mapping } from './mapping.js'
import { actionRow, buttonRow, card, escapeMarkdown, hr, inline, md, type ButtonSpec, type Reply, type RichReply, replyText } from './cards.js'

export interface CommandContext {
  chatId: string
  threadId: string | null
  /** Id of the message that carried the command (topic anchor for replies). */
  messageId?: string
  catalog: Catalog
  mapping: Mapping
  dashboard: DashboardClient
  /** Send an extra message before the final reply (used for long commands). */
  notify?: (text: string) => Promise<void>
  /** Forward a command to the session as input (extension/TUI-adjacent commands). */
  forward?: (text: string) => Promise<void>
}

/** Lease length for `compact` / `abort`: long enough for one command, short-lived. */
const LEASE_MS = 30_000
/** `/new` looks the fresh session up again a few times: `/start` may answer one beat early. */
const NEW_LOOKUP_ATTEMPTS = 3
const NEW_LOOKUP_DELAY_MS = 400
const NEW_USAGE = [
  '用法：/new <cwd>（可带标题：/new <cwd> | <标题>）',
  'cwd 必须位于 liveSessions.roots 内（支持 ~ 与 ~/…），新建后自动绑定本聊天。',
].join('\n')
/** `/model` numbering is only meaningful against the list shown for this chat. */
const modelLists = new Map<string, { sessionFile: string; models: LiveSessionModelOption[] }>()

/** Test hook: forget cached `/model` lists. */
export function resetCommandState(): void {
  modelLists.clear()
}

/** Rows a card can hold before it gets unwieldy (and close to the size cap). */
const LIST_CARD_MAX = 20
const MODEL_CARD_MAX = 30

/** Actions on the bound session, shown under /status and after /bind. */
const SESSION_BUTTONS: ButtonSpec[] = [
  { text: '📊 上下文', command: '/context' },
  { text: '🧠 模型', command: '/model' },
  { text: '🗜 压缩', command: '/compact' },
  { text: '⏹ 中断', command: '/abort', type: 'danger' },
  { text: '♻️ 重载', command: '/reload' },
]

const HELP = [
  '可用命令：',
  '/list                列出当前 dashboard 的在线会话',
  '/bind <序号或名称>     绑定当前会话（/switch 同义）',
  '/new <cwd> [| 标题]  新建会话并自动绑定本聊天',
  '/unbind              解除绑定',
  '/status              查看当前绑定状态',
  '/model               列出可用模型；/model <序号|provider/id|名称片段> 切换',
  '/compact             压缩当前会话上下文',
  '/abort               中断当前回合',
  '/context             查看上下文用量',
  '/reload              重载扩展 / 技能',
  '/name <新名称>        重命名会话',
  '/effort <档位>        调整 thinking level（off|minimal|low|medium|high|xhigh|max）',
  '/shutdown confirm    关闭会话（必须带 confirm）',
  '',
  '其它 /xxx（/clear、/goal、skill 命令等）会原样转给会话。',
].join('\n')

/**
 * Parse and execute a slash command.
 *
 * Returns `null` when the text is not a gateway command: those are forwarded to
 * the bound session as normal input, which is how pi's extension/skill commands
 * (`/clear`, `/goal`, …) keep working from Lark. TUI built-ins are translated
 * into structured commands first, because pi does not dispatch them from the
 * input text stream.
 */
export async function handleCommand(text: string, ctx: CommandContext): Promise<string | null> {
  const reply = await runCommand(text, ctx)
  return reply === null ? null : replyText(reply)
}

/** Like `handleCommand`, but keeps the card rendering for transports that can show it. */
export async function runCommand(text: string, ctx: CommandContext): Promise<Reply | null> {
  const [name, ...rest] = text.slice(1).trim().split(/\s+/)
  const arg = rest.join(' ').trim()
  switch (name) {
    case '':
    case 'help':
      return helpReply()
    case 'list':
      return listSessions(ctx)
    case 'bind':
    case 'switch':
      return bindSession(arg, ctx)
    case 'new':
      return newSession(arg, ctx)
    case 'unbind':
      return unbindSession(ctx)
    case 'status':
      return status(ctx)
    case 'model':
    case 'models':
      return modelCommand(arg, ctx)
    case 'compact':
      return compact(ctx)
    case 'abort':
    case 'stop':
      return abortTurn(ctx)
    case 'context':
    case 'ctx':
      return contextUsage(ctx)
    case 'reload':
    case 'restart':
      return reload(ctx)
    case 'effort':
      return effortCommand(arg, ctx)
    case 'name':
    case 'rename':
      return rename(arg, ctx)
    case 'shutdown':
      return shutdown(arg, ctx)
    default:
      return null
  }
}

function helpReply(): Reply {
  return {
    text: HELP,
    card: card({
      title: 'pi-dashboard 命令',
      template: 'blue',
      elements: [
        md('**会话**'),
        buttonRow([
          { text: '📋 会话列表', command: '/list', type: 'primary' },
          { text: '📍 当前状态', command: '/status' },
          { text: '解绑', command: '/unbind' },
        ]),
        md('**当前会话操作**'),
        buttonRow(SESSION_BUTTONS),
        hr(),
        md(escapeMarkdown([
          '需要参数的命令请直接发送：',
          '/bind <序号或名称> · /new <cwd> [| 标题]',
          '/model <序号|provider/id|名称片段> · /name <新名称>',
          '/effort <off|minimal|low|medium|high|xhigh|max>',
          '/shutdown confirm（关闭会话）',
          '其它 /xxx（/clear、/goal、skill 命令等）会原样转给会话。',
        ].join('\n')), { size: 'notation' }),
      ],
    }),
  }
}

function statusIcon(status: LiveSessionSummary['status']): string {
  switch (status) {
    case 'running': return '🟢'
    case 'reconnecting': return '🟡'
    default: return '⚪'
  }
}

function sessionLabel(summary: LiveSessionSummary): string {
  const name = summary.sessionName?.trim()
  if (name) return name
  const project = basename(summary.cwd.replace(/[\\/]+$/, ''))
  return project ? `${project} 项目会话` : `Pi 会话 ${summary.processInstanceId.slice(-6)}`
}

function statusLabel(status: LiveSessionSummary['status']): string {
  switch (status) {
    case 'running': return '正在运行'
    case 'reconnecting': return '重连中'
    default: return '空闲待命'
  }
}

function describe(summary: LiveSessionSummary, ctx: CommandContext): string {
  const project = basename(summary.cwd.replace(/[\\/]+$/, '')) || summary.cwd
  const currentBinding = ctx.mapping.lookup(ctx.chatId, ctx.threadId)
  const isBoundHere = currentBinding?.sessionFile === summary.sessionFile
  const isBoundElsewhere = summary.sessionFile
    ? ctx.mapping.lookupsBySession(summary.sessionFile).some(binding => binding.chatId !== ctx.chatId || binding.threadId !== ctx.threadId)
    : false
  const details = [
    ...(summary.sessionName?.trim() ? [`项目：${project}`] : []),
    ...(summary.git?.branch ? [`分支：${summary.git.branch}`] : []),
    `状态：${statusLabel(summary.status)}`,
    ...(summary.model ? [`模型：${summary.model.id}`] : []),
    isBoundHere ? '当前聊天已绑定' : isBoundElsewhere ? '已绑定到其他聊天' : '当前聊天未绑定',
  ]
  return `「${sessionLabel(summary)}」\n   ${details.join('；')}\n   工作目录：${summary.cwd}`
}

async function listSessions(ctx: CommandContext): Promise<Reply> {
  // A failed refresh still answers from cache, but it must say WHY: a silent
  // fallback once hid a dead dashboard channel for a full day.
  let staleReason = ''
  try {
    ctx.catalog.replace(await ctx.dashboard.listSessions())
  } catch (error) {
    staleReason = brief(error instanceof Error ? error.message : String(error))
    console.warn(`[gateway] /list refresh failed: ${staleReason}`)
  }
  const sessions = ctx.catalog.list()
  if (!sessions.length) {
    return staleReason
      ? `暂时无法读取 dashboard 的 live-session：${staleReason}`
      : '当前 dashboard 没有在线的 live-session。'
  }
  // Every session is returned: one card per page, the rest as follow-up messages
  // (the list used to stop at LIST_CARD_MAX, so later entries were unreachable).
  const pages = paginate(sessions, LIST_CARD_MAX)
  const linesOf = (page: LiveSessionSummary[], pageIndex: number): string[] =>
    page.map((summary, index) => `${pageIndex * LIST_CARD_MAX + index + 1}. ${describe(summary, ctx)}`)
  const text = [
    `当前 dashboard 有 ${sessions.length} 个在线会话${staleReason ? `（缓存列表，刷新失败：${staleReason}）` : ''}（用 /bind <序号> 绑定到当前聊天）：`,
    ...linesOf(sessions, 0),
  ].join('\n')
  const cards = pages.map((page, pageIndex) =>
    listCard(page, ctx, { staleReason, offset: pageIndex * LIST_CARD_MAX, total: sessions.length, pageIndex, pageCount: pages.length }),
  )
  const followUps = pages.slice(1).map((page, index) => ({
    text: [`在线会话（第 ${index + 2}/${pages.length} 页）：`, ...linesOf(page, index + 1)].join('\n'),
    card: cards[index + 1],
  }))
  return { text, card: cards[0], ...(followUps.length ? { followUps } : {}) }
}

/** Split a list into pages; an empty list still yields one (empty) page. */
function paginate<T>(items: T[], size: number): T[][] {
  const pages: T[][] = []
  for (let index = 0; index < items.length; index += size) pages.push(items.slice(index, index + size))
  return pages.length ? pages : [[]]
}

interface ListCardPage {
  staleReason: string
  /** 1-based index of the first row on this page, so numbering continues across pages. */
  offset: number
  total: number
  pageIndex: number
  pageCount: number
}

/** One row per session with a bind button; the bound one gets an unbind button instead. */
function listCard(sessions: LiveSessionSummary[], ctx: CommandContext, page: ListCardPage): RichReply['card'] {
  const { staleReason, offset, total, pageIndex, pageCount } = page
  const current = ctx.mapping.lookup(ctx.chatId, ctx.threadId)
  const rows = sessions.flatMap((summary, index) => {
    const number = offset + index + 1
    const project = basename(summary.cwd.replace(/[\\/]+$/, '')) || summary.cwd
    const isBoundHere = !!summary.sessionFile && current?.sessionFile === summary.sessionFile
    const elsewhere = summary.sessionFile
      ? ctx.mapping.lookupsBySession(summary.sessionFile).some(binding => binding.chatId !== ctx.chatId || binding.threadId !== ctx.threadId)
      : false
    const meta = [
      `${statusIcon(summary.status)} ${statusLabel(summary.status)}`,
      ...(summary.sessionName?.trim() ? [inline(project)] : []),
      ...(summary.git?.branch ? [`⎇ ${inline(summary.git.branch)}`] : []),
      ...(summary.model ? [inline(summary.model.id)] : []),
      ...(isBoundHere ? ['**✅ 已绑定本聊天**'] : elsewhere ? ['🔗 已绑定其他聊天'] : []),
    ].join(' · ')
    const body = `**${number}. ${inline(sessionLabel(summary))}**\n${meta}\n<font color='grey'>${inline(summary.cwd)}</font>`
    const action: ButtonSpec | undefined = isBoundHere
      ? { text: '解绑', command: '/unbind' }
      : summary.sessionFile
        ? { text: '绑定', command: `/bind ${number}`, type: 'primary' }
        : undefined
    return [...(index > 0 ? [hr()] : []), actionRow(body, action)]
  })
  const subtitle = pageCount > 1 ? `第 ${pageIndex + 1}/${pageCount} 页，共 ${total} 个会话 · 点「绑定」接到当前聊天` : '点「绑定」把会话接到当前聊天'
  return card({
    title: `在线会话（${total}）`,
    subtitle: staleReason ? `缓存列表，刷新失败：${staleReason}` : subtitle,
    template: staleReason ? 'orange' : 'blue',
    elements: [
      ...rows,
      ...(pageCount > 1 ? [md(`第 ${pageIndex + 1}/${pageCount} 页（共 ${total} 个会话）。也可直接发 /bind <序号> 绑定。`, { size: 'notation' })] : []),
      hr(),
      buttonRow([
        { text: '🔄 刷新', command: '/list' },
        { text: '📍 当前状态', command: '/status' },
        { text: '❓ 帮助', command: '/help' },
      ]),
    ],
  })
}

/** Keep an error readable inside a chat bubble. */
function brief(text: string): string {
  const flat = text.replace(/\s+/g, ' ').trim()
  return flat.length > 120 ? `${flat.slice(0, 120)}…` : flat
}

function errorText(error: unknown): string {
  return error instanceof Error ? error.message : String(error)
}

async function bindSession(arg: string, ctx: CommandContext): Promise<Reply> {
  if (!arg) return '用法：/bind <序号或名称>；先用 /list 查看。'
  const target = ctx.catalog.resolve(arg)
  if (!target) return `未找到会话「${arg}」。用 /list 查看可用会话。`
  if (!target.sessionFile) return `会话「${sessionLabel(target)}」缺少稳定的 sessionFile，无法绑定。`
  await ctx.mapping.bind(ctx.chatId, target.sessionFile, target.sessionName, ctx.threadId, ctx.messageId)
  // The numbered model list belongs to the session that was bound.
  modelLists.delete(scopeKey(ctx))
  const text = `已绑定到「${sessionLabel(target)}」（${statusLabel(target.status)}）。之后直接发消息即可。`
  return {
    text,
    card: card({
      title: `已绑定：${sessionLabel(target)}`,
      template: 'green',
      elements: [
        md(`${statusIcon(target.status)} ${statusLabel(target.status)} · <font color='grey'>${inline(target.cwd)}</font>\n之后直接发消息即可进入该会话。`),
        buttonRow(SESSION_BUTTONS),
      ],
    }),
  }
}

async function unbindSession(ctx: CommandContext): Promise<string> {
  const removed = await ctx.mapping.unbind(ctx.chatId, ctx.threadId)
  modelLists.delete(scopeKey(ctx))
  return removed ? '已解除绑定。' : '当前没有绑定。'
}

async function newSession(arg: string, ctx: CommandContext): Promise<string> {
  const [cwdPart, ...titleParts] = arg.split('|')
  const cwd = (cwdPart ?? '').trim()
  if (!cwd) return NEW_USAGE
  const title = titleParts.join('|').trim() || undefined

  // `/start` answers only after the new Pi registered (median ~7s, up to 120s), so
  // the chat gets an immediate notice instead of minutes of silence.
  await ctx.notify?.(`正在创建「${cwd}」…（首次启动可能要 10–30 秒）`)

  let created = false
  try {
    const result = await ctx.dashboard.startSession(cwd, title)
    created = true
    const summary = await locateStarted(result, ctx)
    if (!summary?.sessionFile) {
      return `已新建会话（sessionId=${result.sessionId ?? '?'}），但还没在列表里看到它。稍候用 /list 查看，再用 /bind 绑定。`
    }
    // Register it locally too: outbound answers resolve through this catalog.
    ctx.catalog.upsert(summary)
    await ctx.mapping.bind(ctx.chatId, summary.sessionFile, summary.sessionName, ctx.threadId, ctx.messageId)
    modelLists.delete(scopeKey(ctx))
    return `已新建并绑定「${sessionLabel(summary)}」（${summary.cwd ?? cwd}）。直接发消息即可。`
  } catch (error) {
    // A failure after `/start` returned means the session exists: say so instead
    // of reporting a creation failure the user would retry.
    if (created) return `会话已创建，但收尾步骤失败：${brief(errorText(error))}。用 /list 查看后再 /bind。`
    return startFailureMessage(error)
  }
}

/**
 * Find the session that just started.
 *
 * `/start` only answers once the Pi has registered, so one read of the list
 * usually suffices; the short poll covers a snapshot that is one beat behind.
 */
async function locateStarted(
  result: { sessionId?: string; processInstanceId?: string },
  ctx: CommandContext,
): Promise<LiveSessionSummary | undefined> {
  const byProcessId = result.processInstanceId
  if (!byProcessId && !result.sessionId) return undefined
  for (let attempt = 0; attempt < NEW_LOOKUP_ATTEMPTS; attempt++) {
    if (attempt > 0) await new Promise(resolve => setTimeout(resolve, NEW_LOOKUP_DELAY_MS))
    const sessions = await ctx.dashboard.listSessions()
    const match = sessions.find(session =>
      byProcessId ? session.processInstanceId === byProcessId : session.sessionId === result.sessionId,
    )
    if (match) return match
  }
  return undefined
}

/**
 * Translate launcher/route failures into something a chat can act on.
 *
 * The raw messages carry a path-policy rejection, a `tmux capture-pane` tail or
 * a Trust-prompt hint; none of that is readable in a chat bubble.
 */
function startFailureMessage(error: unknown): string {
  const raw = errorText(error)
  const status = error instanceof DashboardRequestError ? error.status : 0
  const code = error instanceof DashboardRequestError ? error.code : ''
  if (raw.includes('outside configured live session roots')) {
    return '目录不在允许范围：只能新建 liveSessions.roots 内的目录（在 ~/.pi/dashboard.json 里配置，支持 ~ 与 ~/…）。'
  }
  if (raw.includes('live_pi_blocked_on_prompt')) {
    return '启动卡在「Trust project folder?」：pane 没有键盘回答不了。先在终端对该目录跑一次 pi 并选 Trust，或把它写进 ~/.pi/agent/trust.json。'
  }
  if (raw.includes('live_pi_registration_timeout') || status === 504) {
    return '启动超时：Pi 在限定时间内没有注册上来（默认 120s，可用 PI_DASH_LIVE_START_TIMEOUT_MS 调整）。'
  }
  if (code === 'live_launcher_unavailable') {
    return '服务端没启用 live session 启动器：检查 ~/.pi/dashboard.json 的 liveSessions.roots 是否为空。'
  }
  if (code === 'live_sessions_disabled') return '服务端禁用了 live session（liveSessions.enabled）。'
  return `新建失败：${brief(raw)}`
}

async function status(ctx: CommandContext): Promise<Reply> {
  const binding = ctx.mapping.lookup(ctx.chatId, ctx.threadId)
  if (!binding) {
    const text = '当前未绑定会话。用 /list 和 /bind 绑定。'
    return { text, card: card({ title: '未绑定会话', template: 'grey', elements: [md(escapeMarkdown(text)), buttonRow([{ text: '📋 会话列表', command: '/list', type: 'primary' }])] }) }
  }
  const summary = ctx.catalog.resolveBinding(binding.sessionFile)
  const state = summary ? `在线（${summary.status}）` : '离线（会话已结束或未连接）'
  const model = summary?.model ? `${summary.model.provider}/${summary.model.id}` : '—'
  const name = summary ? sessionLabel(summary) : binding.sessionName || basename(binding.sessionFile)
  const scope = binding.threadId ? '仅本话题' : '整个聊天'
  const text = [
    `绑定：${name}`,
    `状态：${state}`,
    `作用域：${scope}`,
    `模型：${model}`,
    `工作目录：${summary?.cwd ?? '—'}`,
  ].join('\n')
  const fields = [
    `**状态**：${summary ? `${statusIcon(summary.status)} ${statusLabel(summary.status)}` : '⚫ 离线（会话已结束或未连接）'}`,
    `**作用域**：${scope}`,
    `**模型**：${inline(model)}`,
    `**工作目录**：${inline(summary?.cwd ?? '—')}`,
    ...(summary?.git?.branch ? [`**分支**：${inline(summary.git.branch)}`] : []),
  ].join('\n')
  const actions: ButtonSpec[] = summary
    ? [...SESSION_BUTTONS, { text: '解绑', command: '/unbind' }]
    : [{ text: '📋 会话列表', command: '/list', type: 'primary' }, { text: '解绑', command: '/unbind' }]
  return {
    text,
    card: card({
      title: name,
      subtitle: '当前绑定',
      template: summary ? (summary.status === 'running' ? 'wathet' : 'green') : 'grey',
      elements: [md(fields), hr(), buttonRow(actions)],
    }),
  }
}

// --- session commands -------------------------------------------------------

function scopeKey(ctx: CommandContext): string {
  return ctx.threadId ? `${ctx.chatId}#${ctx.threadId}` : ctx.chatId
}

/** The bound session, or the message explaining why there is none. */
function bound(ctx: CommandContext): { binding: Binding; summary: LiveSessionSummary } | { error: string } {
  const binding = ctx.mapping.lookup(ctx.chatId, ctx.threadId)
  if (!binding) return { error: '当前未绑定会话。用 /list 查看，/bind <序号> 绑定。' }
  const summary = ctx.catalog.resolveBinding(binding.sessionFile)
  if (!summary) {
    return { error: `会话「${binding.sessionName || basename(binding.sessionFile)}」当前不可用，请 /list 后重新 /bind。` }
  }
  return { binding, summary }
}

function isDashboardError(error: unknown, check: (error: DashboardRequestError) => boolean): boolean {
  return error instanceof DashboardRequestError && check(error)
}

/**
 * Run `action` while holding the exclusive lease, then hand it straight back.
 * `compact` / `abort` are the only commands that require it; the lease is what
 * the web UI also uses, so the lock screen shows the bot as the owner for a
 * second or two.
 */
async function withLease(
  ctx: CommandContext,
  summary: LiveSessionSummary,
  action: (leaseId: string) => Promise<string>,
): Promise<string> {
  let leaseId: string
  try {
    leaseId = (await ctx.dashboard.claim(summary.processInstanceId, LEASE_MS)).leaseId
  } catch (error) {
    if (isDashboardError(error, failed => failed.status === 423 || failed.code === 'session_already_claimed')) {
      return '会话正被网页端接管（同一时刻只能一个客户端操作）。等半分钟或先在网页端放手后再试。'
    }
    throw error
  }
  try {
    return await action(leaseId)
  } catch (error) {
    if (isDashboardError(error, failed => failed.code === 'invalid_lease')) {
      return '接管已失效（可能被网页端抢占），请再发一次。'
    }
    if (isDashboardError(error, failed => failed.code === 'command_timeout' || failed.status === 504)) {
      // Dispatched, but the bridge took longer than the broker's 30s budget: a long
      // compaction keeps going after the timeout.
      return '命令已下发，但 30 秒内没等到完成（长会话压缩会更久）。稍后用 /context 看结果。'
    }
    throw error
  } finally {
    await ctx.dashboard.release(summary.processInstanceId, leaseId).catch(error => {
      console.warn(`[gateway] lease release failed: ${brief(error instanceof Error ? error.message : String(error))}`)
    })
  }
}

/** `1` (from the last `/model` list), `provider/id`, or a name fragment. */
function pickModel(arg: string, models: LiveSessionModelOption[]): { model: LiveSessionModelOption } | { error: string } {
  if (/^\d+$/.test(arg)) {
    const model = models[Number.parseInt(arg, 10) - 1]
    return model ? { model } : { error: `序号超范围：共 ${models.length} 个模型。先发 /model 看列表。` }
  }
  const needle = arg.toLowerCase()
  const entries = models.map(model => ({
    model,
    full: `${model.provider}/${model.id}`,
    haystack: `${model.provider}/${model.id} ${model.id} ${model.name}`.toLowerCase(),
  }))
  const exact = entries.filter(entry => entry.haystack.split(' ').includes(needle) || entry.full.toLowerCase() === needle)
  if (exact.length === 1) return { model: exact[0].model }
  const fuzzy = entries.filter(entry => entry.haystack.includes(needle))
  if (fuzzy.length === 1) return { model: fuzzy[0].model }
  if (fuzzy.length === 0) return { error: `没有匹配「${arg}」的模型。先发 /model 看列表。` }
  return {
    error: `「${arg}」匹配到 ${fuzzy.length} 个模型，请更具体：\n${fuzzy.slice(0, 8).map(entry => `  ${entry.full}`).join('\n')}`,
  }
}

async function modelList(ctx: CommandContext, summary: LiveSessionSummary, binding: Binding): Promise<LiveSessionModelOption[]> {
  const cached = modelLists.get(scopeKey(ctx))
  if (cached && cached.sessionFile === binding.sessionFile) return cached.models
  const models = await ctx.dashboard.models(summary.processInstanceId)
  modelLists.set(scopeKey(ctx), { sessionFile: binding.sessionFile, models })
  return models
}

async function modelCommand(arg: string, ctx: CommandContext): Promise<Reply> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { binding, summary } = target
  const current = summary.model ? `${summary.model.provider}/${summary.model.id}` : ''
  const models = await modelList(ctx, summary, binding)

  if (!arg) {
    if (models.length === 0) return `会话「${sessionLabel(summary)}」没有可切换的模型列表（旧版本扩展可能不支持）。`
    const text = [
      `会话「${sessionLabel(summary)}」当前模型：${current || '未知'}`,
      `用 /model <序号|provider/id|名称片段> 切换；共 ${models.length} 个：`,
      ...models.map((model, index) => {
        const full = `${model.provider}/${model.id}`
        const label = model.name && model.name !== model.id ? `（${model.name}）` : ''
        return `${index + 1}. ${full}${label}${full === current ? ' ← 当前' : ''}`
      }),
    ].join('\n')
    const rows = models.slice(0, MODEL_CARD_MAX).map((model, index) => {
      const full = `${model.provider}/${model.id}`
      const label = model.name && model.name !== model.id ? ` <font color='grey'>${inline(model.name)}</font>` : ''
      const isCurrent = full === current
      return actionRow(
        `${isCurrent ? '**✅ ' : ''}${index + 1}. ${inline(full)}${isCurrent ? '**' : ''}${label}`,
        isCurrent ? undefined : { text: '切换', command: `/model ${index + 1}` },
      )
    })
    return {
      text,
      card: card({
        title: `模型 · ${sessionLabel(summary)}`,
        subtitle: `当前：${current || '未知'}`,
        template: 'indigo',
        elements: [
          ...rows,
          ...(models.length > MODEL_CARD_MAX ? [md(`还有 ${models.length - MODEL_CARD_MAX} 个未显示，用 /model <序号|名称片段> 切换。`, { size: 'notation' })] : []),
        ],
      }),
    }
  }

  const picked = pickModel(arg, models)
  if ('error' in picked) return picked.error
  await ctx.dashboard.command(summary.processInstanceId, {
    type: 'set_model',
    provider: picked.model.provider,
    modelId: picked.model.id,
  })
  return `已切换模型：${picked.model.provider}/${picked.model.id}（会话：${sessionLabel(summary)}）`
}

async function compact(ctx: CommandContext): Promise<string> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  await ctx.notify?.(`正在压缩「${sessionLabel(summary)}」的上下文…（可能要十几秒）`)
  return withLease(ctx, summary, async leaseId => {
    await ctx.dashboard.command(summary.processInstanceId, { type: 'compact', leaseId })
    return `上下文压缩完成（会话：${sessionLabel(summary)}）。`
  })
}

async function abortTurn(ctx: CommandContext): Promise<string> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  return withLease(ctx, summary, async leaseId => {
    await ctx.dashboard.command(summary.processInstanceId, { type: 'abort', leaseId })
    return `已请求中断「${sessionLabel(summary)}」当前的回合。`
  })
}

async function reload(ctx: CommandContext): Promise<string> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  await ctx.dashboard.command(summary.processInstanceId, { type: 'reload' })
  return `已触发「${sessionLabel(summary)}」重载。扩展/技能/提示词改动现已生效。`
}

const EFFORT_USAGE = [
  '用法：/effort <档位>：off | minimal | low | medium | high | xhigh | max',
  '（不带档位会弹选择框，那需要终端或网页端，聊天里不会有反应）',
].join('\n')

/**
 * `/effort` is registered by the pi-tsien-thinking-level extension, so it must
 * ride the input stream to reach the agent. Without an argument it opens a
 * `ctx.ui.select` dialog, which a headless live session cannot show — hence the
 * local usage hint instead of a silent no-op.
 */
async function effortCommand(arg: string, ctx: CommandContext): Promise<string> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  if (!arg) return EFFORT_USAGE
  if (!ctx.forward) return '当前通道不支持转发命令。'
  await ctx.forward(`/effort ${arg}`)
  // The extension's own `ctx.ui.notify` comes back as a receipt message.
  return `已下发 /effort ${arg}`
}

async function rename(arg: string, ctx: CommandContext): Promise<string> {  if (!arg) return '用法：/name <新会话名>'
  if (arg.length > 160) return '会话名太长（最多 160 字）。'
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  await ctx.dashboard.command(summary.processInstanceId, { type: 'set_session_name', name: arg })
  return `会话已改名为「${arg}」。`
}

async function shutdown(arg: string, ctx: CommandContext): Promise<Reply> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  if (arg.toLowerCase() !== 'confirm') {
    const warning = `这会关闭「${sessionLabel(summary)}」：结束它正在跑的 Pi 进程，未落盘的工作会丢。`
    return {
      text: [warning, '确认请发：/shutdown confirm'].join('\n'),
      card: card({
        title: '关闭会话？',
        template: 'red',
        elements: [
          md(escapeMarkdown(warning)),
          buttonRow([
            { text: '确认关闭', command: '/shutdown confirm', type: 'danger', confirm: { title: '关闭会话', text: `确定关闭「${sessionLabel(summary)}」？` } },
            { text: '取消', command: '/status' },
          ]),
        ],
      }),
    }
  }
  await ctx.dashboard.command(summary.processInstanceId, { type: 'shutdown' })
  return `已请求关闭「${sessionLabel(summary)}」。绑定仍然保留，用 /list 可重新绑定。`
}

interface ContextViewLike {
  source?: string
  format?: string
  model?: { provider?: string; id?: string }
  totals?: { tokens?: number }
  contextUsage?: { tokens?: number | null; contextWindow?: number; percent?: number | null }
}

async function contextUsage(ctx: CommandContext): Promise<Reply> {
  const target = bound(ctx)
  if ('error' in target) return target.error
  const { summary } = target
  const view = (await ctx.dashboard.command(summary.processInstanceId, { type: 'get_context' })) as ContextViewLike | undefined
  const tokens = typeof view?.totals?.tokens === 'number' ? view.totals.tokens : undefined
  const usage = view?.contextUsage
  const percent = typeof usage?.percent === 'number' ? `${usage.percent.toFixed(1)}%` : '—'
  const window = typeof usage?.contextWindow === 'number' ? formatNumber(usage.contextWindow) : '—'
  const model = view?.model?.provider && view?.model?.id ? `${view.model.provider}/${view.model.id}` : '—'
  const text = [
    `上下文（会话：${sessionLabel(summary)}）`,
    `估算 tokens：${tokens === undefined ? '—' : formatNumber(tokens)} · 窗口占用：${percent} / ${window}`,
    `模型：${model}${view?.source ? `（${view.source}${view.format ? `, ${view.format}` : ''}）` : ''}`,
  ].join('\n')
  const ratio = typeof usage?.percent === 'number' ? usage.percent : undefined
  return {
    text,
    card: card({
      title: `上下文 · ${sessionLabel(summary)}`,
      template: ratio === undefined ? 'blue' : ratio >= 80 ? 'red' : ratio >= 60 ? 'orange' : 'green',
      elements: [
        md([
          `**窗口占用**：${percent} / ${window}${ratio === undefined ? '' : `\n${usageBar(ratio)}`}`,
          `**估算 tokens**：${tokens === undefined ? '—' : formatNumber(tokens)}`,
          `**模型**：${inline(model)}`,
        ].join('\n')),
        buttonRow([
          { text: '🗜 压缩上下文', command: '/compact', type: ratio !== undefined && ratio >= 60 ? 'primary' : 'default' },
          { text: '🔄 刷新', command: '/context' },
        ]),
      ],
    }),
  }
}

function usageBar(percent: number): string {
  const filled = Math.max(0, Math.min(20, Math.round(percent / 5)))
  return `\`${'█'.repeat(filled)}${'░'.repeat(20 - filled)}\``
}

function formatNumber(value: number): string {
  return String(Math.round(value)).replace(/\B(?=(\d{3})+(?!\d))/g, ',')
}
