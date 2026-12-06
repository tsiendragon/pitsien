# 子代理/工作流与文件预览实施计划

## 子代理与任务流

- 连续对话正文末尾或适当事件位置显示真实 `LiveSubagentWorkflow` 摘要；无活动/待处理记录不占空间。
- 点击打开底部弹层，展示真实子代理 label/status、工作流阶段与任务计数；stale 明示「上次同步 · 只读」。
- 可复用现有 `SubagentWorkflowDialog` 的内容，但改为与步骤一致的 ModalBottomSheet 视觉，保留原菜单入口兼容。
- 已有 `subagent-workbench-completion` 只包含结果元数据时可展示真实结果/状态；没有正文/输出的记录明确说明接口未提供，不伪造。
- 不新增 start/retry/pause/approve 控制；仍由 Workbench 负责。

## 网页 / PDF / Markdown 预览

- 复用 `/api/file-read` 授权读取及路径解析，点击正文/详情里的文件链接即可打开。
- Markdown 全屏使用现有 MarkdownBody，PDF 使用现有 PdfPreviewDialog。
- 新增 HTML/HTM 应用内预览：授权读取文本后用 Android WebView 展示；源码/预览切换。
- 默认 JavaScript 关闭，不启用文件访问、内容访问、DOM storage 或任意通用 JS bridge；外部 http(s) 链接显式交给外部浏览器，非 http(s) 拒绝。
- 单个 HTML 的 CSS/内联 SVG 可展示；外部 CSS/JS/图片是否允许需要明确安全策略，首版不保证完整网站或多文件构建产物运行。React/Vite 等需构建后的单文件 HTML 才可直接预览。
- 全屏加载/错误/空内容状态，路径显示与关闭，48dp 操作；不请求新 Android 权限。

## 验收与发布边界

- 子代理真实状态/空态/stale/大字体/弹层返回；工作流计数。
- HTML 加载/源码切换/脚本关闭/链接拦截；Markdown/PDF 原回归。
- 相关 Android 测试与 assembleDebug；真机 WebView/PDF/IME/TalkBack 单独验收。
- 不修改 voice/repository/offline 等其他会话文件，不提交/发布，除非用户再次明确要求。
