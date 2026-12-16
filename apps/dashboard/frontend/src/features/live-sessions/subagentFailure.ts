import { textValue, type ProjectionRecord } from './subagentProjection'

const FAILURE_SUMMARIES = {
  maxTurns: '回合上限：任务范围过大，或需调整 maxTurns',
  outputSchema: '输出格式不符：任务需写明 JSON 形状',
  noModel: '无可用模型：检查子代理模型配置',
  wallTimeout: '运行超时：可重派任务或调大 timeoutMs',
  spawnPi: '启动失败：找不到 pi 可执行文件',
  inheritModel: '模型继承已禁用：请显式选择子代理模型',
  pinnedModel: '固定模型失败且禁止回退',
} as const

type FailureCode = keyof typeof FAILURE_SUMMARIES

/** C1 may use wire-style names; normalize its code before applying the one canonical mapping. */
function failureCode(value: string): FailureCode | undefined {
  const code = value.toLowerCase().replace(/[^a-z0-9]/g, '')
  if (code.includes('maxturn') || code.includes('callbudget') || code === 'turnbudget') return 'maxTurns'
  if (code.includes('outputschema') || code.includes('schemamismatch')) return 'outputSchema'
  if (code.includes('nomodel') || code.includes('modelunavailable') || code.includes('unusablemodel')) return 'noModel'
  if (code.includes('walltimeout') || code.includes('walltime') || code === 'timeout') return 'wallTimeout'
  if (code.includes('spawnpi') || code.includes('enoent') || code === 'runtimemissing') return 'spawnPi'
  if (code.includes('inheritmodel') || code === 'inheritdisabled') return 'inheritModel'
  if (code.includes('pinnedmodel') || code === 'pinnedfailed') return 'pinnedModel'
  return undefined
}

function fallbackFailureCode(error: string): FailureCode | undefined {
  const text = error.toLowerCase()
  if (text.includes('model call budget') || text.includes('model_call_budget')) return 'maxTurns'
  if (text.includes('outputschema')) return 'outputSchema'
  if (/no\b.*\bmodel is usable/.test(text) || text.includes('no usable model')) return 'noModel'
  if (text.includes('hard wall time') || text.includes('run_wall_timeout')) return 'wallTimeout'
  if (text.includes('spawn pi enoent')) return 'spawnPi'
  if (text.includes('inheritmodel')) return 'inheritModel'
  if (text.includes('pinned model')) return 'pinnedModel'
  return undefined
}

function nestedFailure(record: ProjectionRecord | undefined): ProjectionRecord | undefined {
  const failure = record?.failure
  return failure && typeof failure === 'object' && !Array.isArray(failure) ? failure as ProjectionRecord : undefined
}

/** Map C1's failure code first; keyword matching is the compatibility fallback until that field arrives. */
export function subagentFailureSummary(record: ProjectionRecord | undefined): string {
  const failure = nestedFailure(record)
  const code = textValue(record?.failureCode) || textValue(failure?.code)
  if (code) {
    const known = failureCode(code)
    if (known) return FAILURE_SUMMARIES[known]
    const supplied = textValue(record?.failureSummary) || textValue(failure?.summary)
    if (supplied) return supplied
  }
  const error = textValue(record?.error) || textValue(failure?.error)
  const known = fallbackFailureCode(error)
  if (known) return FAILURE_SUMMARIES[known]
  return textValue(record?.failureSummary) || textValue(failure?.summary) || '查看错误详情'
}
