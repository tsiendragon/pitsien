/**
 * 模型能力分数快照 — 数据来源 Artificial Analysis（artificialanalysis.ai）。
 * 抓取时间 2026-11-10，分数口径为 Intelligence Index v5（AA 于 2026-10-28 前后换版，
 * 旧版 v4 的分数已全部作废，不再是可比口径）。字段含义：
 *  - intelligenceIndex：AA 智能指数 v5（0-100，跨领域综合能力；Nine multi-step evals）
 *  - terminalBench40：Terminal-Bench 4.0 智能体终端任务胜率（%），最贴近 agentic coding
 *  - frontierCode：FrontierCode 开源仓库真实工单「维护者会合并」比例（%），智能体软件工程
 *  - terminalBench21：Terminal-Bench 2.1（上一代基准，%）；v5 之后 AA 仅对部分模型保留
 * 本机启用的 provider/model 关联不写在本文件：放在 `ourModels.local.json`（不进仓库），
 * 避免把个人 provider 与模型清单提交到公开仓库；关联逻辑见 ourModels.ts，
 * 没有该文件时榜单只显示公开能力分数，不显示真实成本/速度。
 * 没有分数字段的行表示 AA 当前榜单已查不到该模型（下线、退役或本快照未收录）。
 * 更新方式：从 AA 模型页与 /evaluations/<基准名> 页面抓取后重新生成本文件。
 */

export const SCORE_SNAPSHOT_DATE = '2026-11-10'
export const SCORE_SOURCE_URL = 'https://artificialanalysis.ai/models'

export interface ModelScore {
  slug: string
  name: string
  creator: string
  releaseDate?: string
  intelligenceIndex?: number
  terminalBench40?: number
  frontierCode?: number
  terminalBench21?: number
}

export const MODEL_SCORES: ModelScore[] = [
  { slug: "claude-opus-5-5", name: "Claude Opus 5.5", creator: "Anthropic", releaseDate: "2026-09-22", intelligenceIndex: 59.1, terminalBench40: 59.6, frontierCode: 52.2 },
  { slug: "claude-sonnet-5-5", name: "Claude Sonnet 5.5", creator: "Anthropic", releaseDate: "2026-09-28", intelligenceIndex: 54.5, terminalBench40: 63.6, frontierCode: 45.8 },
  { slug: "claude-haiku-5-5", name: "Claude Haiku 5.5", creator: "Anthropic", releaseDate: "2026-10-07", intelligenceIndex: 36.5, terminalBench40: 32.8, frontierCode: 41.8 },
  { slug: "gpt-6-astra", name: "GPT-6 Astra", creator: "OpenAI", releaseDate: "2026-09-03", intelligenceIndex: 56.9, terminalBench40: 59.1, frontierCode: 47.0, terminalBench21: 88.4 },
  { slug: "gpt-6-1-sol", name: "GPT-6.1 Sol", creator: "OpenAI", releaseDate: "2026-09-29", intelligenceIndex: 54.6, terminalBench40: 56.1, frontierCode: 49.1 },
  { slug: "gpt-6-sol", name: "GPT-6 Sol", creator: "OpenAI", releaseDate: "2026-09-22" },
  { slug: "gpt-6-luna", name: "GPT-6 Luna", creator: "OpenAI", releaseDate: "2026-09-22", intelligenceIndex: 27.9, terminalBench40: 12.6, frontierCode: 41.9 },
  { slug: "gpt-5-6-sol", name: "GPT-5.6 Sol", creator: "OpenAI", releaseDate: "2026-07-09" },
  { slug: "gpt-5-6-terra", name: "GPT-5.6 Terra", creator: "OpenAI", releaseDate: "2026-07-09" },
  { slug: "gpt-5-6-luna", name: "GPT-5.6 Luna", creator: "OpenAI", releaseDate: "2026-07-09" },
  { slug: "kimi-k3", name: "Kimi K3", creator: "Kimi", releaseDate: "2026-07-16" },
  { slug: "kimi-k3-1-pro", name: "Kimi K3.1 Pro", creator: "Kimi", releaseDate: "2026-10-23", intelligenceIndex: 46.5, terminalBench40: 67.2, frontierCode: 47.1 },
  { slug: "kimi-k2-7-code", name: "Kimi K2.7 Code", creator: "Kimi", releaseDate: "2026-06-12" },
  { slug: "glm-5-3", name: "GLM-5.3", creator: "Z AI", releaseDate: "2026-08-18", intelligenceIndex: 31.7, terminalBench40: 41.9, frontierCode: 40.1, terminalBench21: 83.9 },
  { slug: "glm-5-3-flash", name: "GLM-5.3-Flash", creator: "Z AI", releaseDate: "2026-08-26" },
  { slug: "qwen3-8-max", name: "Qwen3.8 Max (0902)", creator: "Alibaba", releaseDate: "2026-09-02", intelligenceIndex: 33.7, terminalBench40: 38.9, frontierCode: 43.2, terminalBench21: 88.8 },
  { slug: "qwen3-8-flash-next", name: "Qwen3.8 Flash (Next)", creator: "Alibaba", releaseDate: "2026-08-26" },
  { slug: "deepseek-v4-1-flash", name: "DeepSeek V4.1 Flash", creator: "DeepSeek", releaseDate: "2026-09-10" },
  { slug: "deepseek-v4-1-flash-1017", name: "DeepSeek V4.1 Flash 1017", creator: "DeepSeek", releaseDate: "2026-10-17", intelligenceIndex: 32.6, terminalBench40: 33.8, frontierCode: 43.7 },
  { slug: "deepseek-v4-pro", name: "DeepSeek V4 Pro 0813", creator: "DeepSeek", releaseDate: "2026-08-13" },
  { slug: "deepseek-v4-flash", name: "DeepSeek V4 Flash 0731", creator: "DeepSeek", releaseDate: "2026-07-31" },
  { slug: "", name: "Qwen3 Coder Plus", creator: "Alibaba" },
  { slug: "claude-fable-5-1", name: "Claude Fable 5.1", creator: "Anthropic", releaseDate: "2026-09-01", intelligenceIndex: 49.2, terminalBench40: 52.0, frontierCode: 49.0, terminalBench21: 91.4 },
  { slug: "claude-fable-5-2", name: "Claude Fable 5.2", creator: "Anthropic", releaseDate: "2026-11-09", intelligenceIndex: 64.6, terminalBench40: 59.6, frontierCode: 56.2 },
  { slug: "gemini-4-argon", name: "Gemini 4 Argon", creator: "Google", releaseDate: "2026-09-30" },
  { slug: "gemini-4-carbon", name: "Gemini 4 Carbon", creator: "Google", releaseDate: "2026-10-28", intelligenceIndex: 60.0, terminalBench40: 65.2 },
  { slug: "muse-wonder-full", name: "Muse Wonder Full", creator: "Meta", releaseDate: "2026-10-12", intelligenceIndex: 50.1, terminalBench40: 57.1, frontierCode: 44.9 },
  { slug: "muse-wonder", name: "Muse Wonder", creator: "Meta", releaseDate: "2026-10-12", intelligenceIndex: 43.6, terminalBench40: 52.0, frontierCode: 46.5 },
  { slug: "muse-spark-1-3", name: "Muse Spark 1.3", creator: "Meta", releaseDate: "2026-09-02" },
  { slug: "grok-4-7", name: "Grok 4.7", creator: "SpaceXAI", releaseDate: "2026-09-21", intelligenceIndex: 35.5, terminalBench40: 25.8, frontierCode: 33.8 },
  { slug: "mimo-v2-6-pro", name: "MiMo-V2.6-Pro", creator: "Xiaomi", releaseDate: "2026-09-21", intelligenceIndex: 29.9, terminalBench40: 34.8, frontierCode: 45.4 },
  { slug: "step-5", name: "Step 5 Preview", creator: "StepFun", releaseDate: "2026-09-18" },
  { slug: "gemini-3-8-flash", name: "Gemini 3.8 Flash", creator: "Google", releaseDate: "2026-09-02", intelligenceIndex: 30.8, terminalBench40: 19.7, frontierCode: 36.4, terminalBench21: 87.6 },
  { slug: "minimax-m3", name: "MiniMax-M3", creator: "MiniMax", releaseDate: "2026-06-01" },
]
