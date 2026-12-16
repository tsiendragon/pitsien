export type FailureCode =
  | "turn_budget"
  | "timeout"
  | "output_schema"
  | "no_model"
  | "runtime_missing"
  | "inherit_disabled"
  | "pinned_failed"
  | "other";

export interface JobFailureClassification {
  readonly code: FailureCode;
  readonly summary: string;
}

const FAILURE_CLASSIFICATIONS: readonly {
  readonly pattern: RegExp;
  readonly code: FailureCode;
  readonly summary: string;
}[] = [
  { pattern: /model call budget/i, code: "turn_budget", summary: "达到模型回合上限，任务偏大" },
  { pattern: /hard wall time/i, code: "timeout", summary: "超过墙钟时限" },
  { pattern: /outputSchema|not valid JSON/i, code: "output_schema", summary: "输出格式与 schema 不符" },
  { pattern: /No .*model is usable/i, code: "no_model", summary: "没有可用的子代理模型" },
  { pattern: /spawn pi ENOENT/i, code: "runtime_missing", summary: "找不到 pi 可执行文件" },
  { pattern: /inheritModel is disabled/i, code: "inherit_disabled", summary: "inheritModel 被配置禁用" },
  { pattern: /Pinned model/i, code: "pinned_failed", summary: "固定模型失败且禁止回退" },
];

/** Maps a logged subagent error to a stable reason code and a short summary. */
export function classifyJobFailure(error?: string): JobFailureClassification {
  for (const classification of FAILURE_CLASSIFICATIONS) {
    if (classification.pattern.test(error ?? "")) {
      return { code: classification.code, summary: classification.summary };
    }
  }
  return { code: "other", summary: "其他错误" };
}
