# Live 会话离线可读与错误恢复

## 用户问题

已打开会话在弱网/重连时出现整页 loading，随后黑屏。要求本地缓存最后可读内容，联网后只增量更新。

## 已确认现状

- `store/liveSessionsSlice.ts` 的 `details` 仅存在内存；没有消息快照持久化。
- `useLiveSessions.ts` 已在 WebSocket URL 带 `since=eventSequence`/`epoch`，但不能帮助首次进入或页面刷新后的空缓存。
- `LiveSessionPage.tsx` 约 1939 行：`if (!detail) return <main>正在加载会话…</main>`，覆盖整个内容。
- `App.tsx:369` 的 `ErrorBoundary` 位于 layout 外层；`App.tsx:373-376` 的 Live route 没被局部错误边界包住。错误边界目前默认英文，也不是可用的会话恢复界面。
- 现有 `useLiveSessionCacheHit.ts` 是模型 token 命中率，不是消息缓存。

## 方案与验收

1. 新增有界、版本化的 IndexedDB 缓存，只保存每个会话最近可读快照（detail entries + summary + cursor）；存储失败不阻断 UI，无隐私数据复制到别的目录。
2. 路由会话切换时先恢复本地快照，再正常走 WS；缓存带游标，连接只取 since 增量；服务端若 epoch/顺序不匹配仍用权威快照重锚。
3. 有缓存时网络失败不显示全页 loading，保留内容并显示离线/重连状态。无缓存才显示首次加载。
4. 在 Live route 内加局部 ErrorBoundary，提供“显示缓存/重试/回会话列表”，记录错误；不能把黑屏掩盖成静默成功。
5. 测试：缓存恢复→增量、断网仍可读、无缓存加载、渲染异常有恢复 UI、缓存损坏可忽略。运行前端 typecheck 与相关 vitest；不以缺 ESLint 配置的既有失败宣称 check 全过。
6. 不修改其他会话的 registry/App/ChatPage/MessageSearch 工作。