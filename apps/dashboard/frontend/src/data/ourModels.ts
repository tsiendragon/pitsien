/**
 * 本机启用（provider/model）与榜单模型 slug 的关联表。
 *
 * 真正的映射放在 `ourModels.local.json`：它被 .gitignore 忽略，所以公开仓库里
 * 不会出现具体 provider 名和模型清单（避免泄漏个人环境）。没有这份文件时页面
 * 只是不显示「已启用」和真实成本，不影响榜单本身。
 *
 * 文件里以 `_` 开头的键是元数据，不会被当成模型 slug：
 *  - `_noCacheAccounting`：这些 provider 的账本不上报缓存 token，单价会偏高。
 *
 * 参考 `ourModels.example.json` 的格式。
 */
export type OurModelMap = Record<string, string[]>

const META_PREFIX = '_'

const localModules = import.meta.glob('./ourModels.local.json', {
  eager: true,
  import: 'default',
}) as Record<string, Record<string, unknown>>

const raw: Record<string, unknown> = Object.values(localModules)[0] ?? {}

const modelMap: OurModelMap = Object.fromEntries(
  Object.entries(raw).filter(([key, value]) => !key.startsWith(META_PREFIX) && Array.isArray(value)),
) as OurModelMap

const noCacheAccounting = Array.isArray(raw._noCacheAccounting)
  ? (raw._noCacheAccounting as unknown[]).filter((value): value is string => typeof value === 'string')
  : []

/** 该榜单模型在本机对应哪些 provider/model key；没有映射时返回空数组。 */
export function ourModelsOf(slug: string, map: OurModelMap = modelMap): string[] {
  return map[slug] ?? []
}

/** 是否配置了本地映射。没配置时列表默认不按「只看已启用」过滤。 */
export function hasLocalMapping(map: OurModelMap = modelMap): boolean {
  return Object.keys(map).length > 0
}

/**
 * 这个 provider/model 通道是否不上报缓存 token（因此输入全按原价计费、单价偏高）。
 * 具体是哪些通道由本地配置决定，源码里不写死。
 */
export function needsCacheCaveat(key: string, prefixes: string[] = noCacheAccounting): boolean {
  return prefixes.some((prefix) => {
    if (!prefix) return false
    const normalized = prefix.endsWith('/') ? prefix : `${prefix}/`
    return key === prefix || key.startsWith(normalized)
  })
}