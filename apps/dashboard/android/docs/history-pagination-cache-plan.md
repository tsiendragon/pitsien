# Live 历史分页与本地缓存计划

## 已确认的根因

- 服务端首屏 `DEFAULT_SNAPSHOT_TAIL_ENTRIES = 120`，detail 默认只返回最近 120 条。
- 服务端已有 `GET /api/live-sessions/:id/entries?before=<exclusive-index>&limit=<1..200>`，返回 `{entries,hasMore,nextBefore}`。
- Android `LiveSessionClient` 只有 `detail(id, compact)`，没有 entries 调用；`LiveDetail` 也未接收 `totalEntries/entriesTruncated`。
- `projectLiveTimeline` 只取最后 1000 条，且注释提到 backfill，但没有真正分页接线。
- 本地加密快照默认每会话 1536 KiB、全局 8 MiB、32 个会话，超限时从旧记录开始丢弃；因此不能把它当完整历史。

## 目标

1. 实时首屏仍轻量，不因长会话一次性传完整工具输出。
2. 连续对话顶部有真实“加载更早消息”，每次最多 200 条，前插后保持阅读位置。
3. 已加载历史与实时尾部按稳定 entry id 去重合并；新消息/重连/快照更新不清空已加载页。
4. 已加载页与最新尾部一起保存到加密缓存；离线可阅读已保存部分，明确还有未同步历史，不伪装为完整。
5. 缓存有明确上限且用户可配置/清理；提高默认值，图片仍不默认保存。
6. 达到服务端保留边界或本地裁剪时明确提示，不显示“已经加载全部”。

## 建议实现边界

- DTO：新增 `totalEntries`、`entriesTruncated`，`LiveEntryPage`/`nextBefore/hasMore`。
- Repository：维护每个 session 的 oldestCursor/loading/error/hasMore；`loadOlder(key)` 串行防重，按 epoch/session identity 防旧响应覆盖。
- 合并：服务器 delta 继续按现有协议应用；backfill 只前插，不能当成新尾部，不覆盖 pending UI/goal/summary。
- UI：列表顶部 item 独立于 WorkSummary；加载 spinner、失败重试、无更多时结束；记录首项 key/index 和 offset 恢复位置。
- 缓存：复用现有 AES-GCM 与身份绑定，不清空安全约束；上限设置和统计从现有 settings 入口接入。
- 容量：采用明确默认（例如每会话 16 MiB、全局 128 MiB、64 会话），设置可选更小/更大；最终数值由实现和测试确认。裁剪必须标记 truncated，并展示“本地仅保留部分历史”。

## 验收

- 0/1/多页、重复 entry、请求中双击、失败重试、空页、无更多。
- 加载期间新 delta 不丢；重连/换会话旧响应不串台；前插保持滚动位置。
- 冷启动离线恢复已加载旧页；有未同步页时提示。
- 每会话/全局字节和数量上限，超限裁剪、计数统计、清理/登出/换凭据删除。
- 图片不进缓存，compact 工具详情保持按需加载。
- 真机长列表性能、滚动位置、TalkBack 和离线提示待验；JVM 测试不冒充真机。
