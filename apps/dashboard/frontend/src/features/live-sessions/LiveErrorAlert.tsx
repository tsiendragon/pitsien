/**
 * 输入框上方的出错横幅。
 *
 * 它只回答一个问题：**现在是不是出错了**。所以它贴着输入框、不自动消失、三种状态互斥：
 * 重试中（黄）／已停止（红）／已恢复（绿，8 秒后由调用方收起）。
 * 「刚才出过错但已经过去」不该出现在这里，只能出现在活动卡片里。
 */
export type LiveErrorAlertView =
  | { phase: 'retrying'; message: string; attempts: number; maxAttempts?: number; delayMs?: number }
  | { phase: 'stopped'; message: string; attempts: number; fatal: boolean }
  | { phase: 'recovered'; attempts: number }

/** 把服务端原文翻成一句人话；翻不出来就返回空串，别硬编。 */
export function explainProviderError(message: string): string {
  const status = /^(\d{3})\b/.exec(message.trim())?.[1]
  if (status === '429') return '模型服务限流，不是你的操作问题。'
  if (status === '401') return '密钥或权限有问题。'
  if (status === '403') return '服务端拒绝了这个请求。'
  if (status === '404') return '这个模型不可用。'
  if (status === '400') return '请求被服务端拒绝。'
  if (status && Number(status) >= 500) return '模型服务端出错，不是你的操作问题。'
  if (/timeout|timed out|did not complete within/i.test(message)) return '请求超时，没拿到回复。'
  if (/invalid api key|unauthorized|no api key|could not resolve/i.test(message)) return '密钥或模型配置有问题。'
  return ''
}

/** 横幅第二行：原因 + 下一步能做什么。 */
function alertSummary(view: Extract<LiveErrorAlertView, { phase: 'retrying' | 'stopped' }>): string {
  const reason = explainProviderError(view.message)
  const raw = view.message.split('\n')[0]?.trim() || ''
  const head = reason || (raw.length > 90 ? `${raw.slice(0, 89)}…` : raw)
  if (view.phase === 'retrying') return `${head}可以等它自己重试，也可以现在打断。`
  if (view.fatal) return `${head}重试没有用，需要先换模型或更新密钥。`
  return `${head}这条请求没有得到回复；会话本身没坏，可以重新输入再发一次。`
}

export default function LiveErrorAlert({ view, onDetail, onReapply, onInterrupt, onDismiss }: {
  view: LiveErrorAlertView
  onDetail?: () => void
  onReapply?: () => void
  onInterrupt?: () => void
  onDismiss?: () => void
}) {
  if (view.phase === 'recovered') {
    return (
      <div role="status" aria-label="模型请求已恢复" className="flex items-center gap-2 border-t border-ok/25 bg-ok-subtle px-3 py-1.5 text-2xs text-ok">
        <span aria-hidden="true" className="shrink-0 leading-5">✓</span>
        <span className="min-w-0 flex-1 truncate">{`已恢复：刚才失败 ${view.attempts} 次后成功，这次请求没有受影响。`}</span>
        <button
          type="button"
          onClick={onDismiss}
          className="shrink-0 cursor-pointer rounded border border-transparent bg-transparent px-1.5 text-2xs text-ok opacity-80 hover:underline hover:opacity-100"
        >收起</button>
      </div>
    )
  }

  const retrying = view.phase === 'retrying'
  const danger = !retrying
  const title = retrying
    ? `模型请求失败，正在自动重试${view.maxAttempts ? `（第 ${Math.min(view.attempts, view.maxAttempts)} / ${view.maxAttempts} 次）` : ''}`
    : view.fatal ? '请求失败，重试没有用' : '模型请求失败，本次已停止'
  const tone = danger
    ? 'border-t border-danger/35 bg-danger-subtle text-danger'
    : 'border-t border-warn/30 bg-warn-subtle text-warn'

  return (
    <div role="alert" aria-label={title} className={`flex items-start gap-2 px-3 py-1.5 text-2xs ${tone}`}>
      <span aria-hidden="true" className="shrink-0 leading-5">{retrying ? '⚠️' : '⛔'}</span>
      <div className="min-w-0 flex-1">
        <div className="flex min-w-0 flex-wrap items-center gap-1.5 font-semibold">
          <span>{title}</span>
          {retrying && view.delayMs !== undefined && (
            <span className="rounded bg-black/5 px-1 font-mono font-normal">{`约 ${Math.max(1, Math.round(view.delayMs / 1000))} 秒后重试`}</span>
          )}
          {!retrying && <span className="rounded bg-black/5 px-1 font-mono font-normal">{`失败 ${view.attempts} 次`}</span>}
        </div>
        <div className="mt-0.5 truncate font-normal opacity-85" title={view.message}>{alertSummary(view)}</div>
      </div>
      <div className="flex shrink-0 items-center gap-1.5 pt-px">
        {onDetail && <button
          type="button"
          onClick={onDetail}
          className="cursor-pointer rounded border border-current bg-transparent px-1.5 text-2xs opacity-90 hover:bg-card/50 hover:opacity-100"
        >查看详情</button>}
        {retrying && onInterrupt && <button
          type="button"
          onClick={onInterrupt}
          className="cursor-pointer rounded border border-current bg-transparent px-1.5 text-2xs opacity-90 hover:bg-card/50 hover:opacity-100"
        >打断</button>}
        {!retrying && onReapply && <button
          type="button"
          onClick={onReapply}
          title="把这条请求的原文放回输入框，不会自动发送"
          className="cursor-pointer rounded border border-current bg-transparent px-1.5 text-2xs opacity-90 hover:bg-card/50 hover:opacity-100"
        >重新输入这条请求</button>}
        {onDismiss && <button
          type="button"
          onClick={onDismiss}
          className="cursor-pointer rounded border border-transparent bg-transparent px-1.5 text-2xs opacity-70 hover:underline hover:opacity-100"
        >知道了</button>}
      </div>
    </div>
  )
}