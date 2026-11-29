# 原文批注修复与标记

## 目标
恢复 Markdown 文档、回复全文弹窗的批注，并在原文旁留下可点击、可编辑和可删除的标记。

## 已核实
- 回复全文弹窗挂载在 body，显示层级为 70；原选区菜单仍在页面内部，层级为 50，不能跨越页面的层叠上下文。
- 文件批注已有引用、行号、编辑和删除接口；会话批注原来只保留待发送内容，没有保留会话条目编号。
- 文件源码编辑区使用 textarea 的选区，原批注代码却先要求页面选区存在，导致选区被误判为空。

## 最小方案
- 共享选区菜单和编辑框挂载到 body，显示在回复弹窗上方；文件批注菜单同样避开父容器的裁切。
- 在原文下加主题色细下划线，在同一行右侧留一个批注图标；点击打开小编辑框，可保存、取消或删除。
- 标记由文本选区的矩形位置生成，不改写原文，也不修改 React 管理的文字节点；正文换行或尺寸变化后重新计算。
- 会话批注保留原会话条目编号，避免相同文字的不同回复串标；文件复用原有批注保存路径。
- 保留原有“检查后发送”的流程，不自动发送批注，不改为永久保存会话批注。

## 验收
- Markdown 预览、源码选区和回复弹窗都可新增批注。
- 保存后原文出现标记，点击后可编辑并保存，也可单独删除。
- 回复弹窗关闭再打开仍能关联同一条待发送批注；删除后标记消失。
- 通过针对性的组件回归测试和前端类型检查；不构建部署目录，不重启服务。
- 保留仓库里其他人的在途修改；真实浏览器未验证时明确交接。

## 验证记录
- 已核实：最终检查 `bash-eed4` 完成，12 个测试文件、128 项测试通过，随后 `tsc --noEmit -p tsconfig.app.json` 通过。日志：`/tmp/pi-background/57521ea8c799f6ad-2852383/bash-eed4.log`。
- 已核实：真实 Chromium 在 1280×900 与 390×844 两种尺寸完成 40 项交互检查，全部通过，没有浏览器报错。报告：`/tmp/pi-comment-smoke-57521ea8/report.json`；截图在同目录。
- 已核实：浏览器检查覆盖新增、原文标记、重复句子、粗体引用、编辑、删除、回复窗口重开，以及菜单是否能点击、是否超出视口。
- 已核实：独立审查后，修复了首次添加或删除最后一条批注时重新创建正文的问题，以及焦点离开批注框后按 Escape 会关闭阅读窗的问题；补充组件回归通过。这两项修正后未重复截图。
- 已核实：`/home/user/repos/pi-dashboard/frontend/src/features/live-sessions/ActivityTimeline.tsx` 的 `QuoteAnchor` 与内部批注正文范围一致；`/home/user/repos/pi-dashboard/frontend/src/hooks/useDocumentComments.ts` 和 `/home/user/repos/pi-dashboard/frontend/src/features/live-sessions/LiveSessionPage.tsx` 的文件评论回调保留重复位置字段，并继续使用原保存接口。
- 已核实：旧评论列表保留，找不到原文的评论不显示错误位置标记；`git diff --check` 通过。
- 未核实：真实手机触屏拖选、手机软键盘弹出后的布局；浏览器测试使用程序建立原生文字选区。

## 当前状态
已完成代码修改、自审、独立审查及针对性验证，等待用户自行部署生效。

## 交接
- 没有构建正式前端目录，没有重启 Dashboard；临时浏览器测试服务已关闭。
- 保留其他人在途修改，未创建提交。
- 用户方便时在 `/home/user/repos/pi-dashboard` 执行 `./run.sh`（或自己的启动方式）使改动生效；该操作会中断活跃会话。
- 会话批注仍是待发送草稿，沿用原来的检查后发送流程；不新增跨刷新永久保存。

## 后续：默认收起底部批注
- 已核实：用户截图中的文档预览底部展开全部批注，挤占正文阅读空间。当前 `/home/user/repos/pi-dashboard/frontend/src/components/InlineComments.tsx` 默认渲染完整列表，调用位于 `/home/user/repos/pi-dashboard/frontend/src/components/DocumentPreviewModal.tsx`。
- 页面任务：阅读、选中原文写批注、点原文图标修改或删除，最后检查并发送；常驻底部不必重复展示所有内容。
- 最小方案：默认只留一行批注数量、“查看批注”和“检查并发送”。用户主动查看时才展开，并限制列表高度、单独滚动；新增输入区在列表外，不因收起列表而隐藏。沿用已有主题色、字号、按钮和原文标记，不改保存或发送流程。
- 验收：大量批注时默认不渲染列表正文；可查看、收起、编辑、删除和检查发送；新增保存后不会自动展开列表；宽屏、窄屏及组件回归通过。
- 已核实完成：底部默认只保留一行数量与操作，已有批注内容不再常驻。用户主动展开时列表限高并单独滚动，新增输入区与列表分开，收起不影响新增或原文标记。
- 已核实验证：后台检查 `bash-2204` 的 7 个相关测试文件、65 项测试和 `tsc --noEmit -p tsconfig.app.json` 全部通过。日志：`/tmp/pi-background/57521ea8c799f6ad-2852383/bash-2204.log`。
- 已核实视觉与交互：30 条批注在宽屏、窄屏和暗色主题下完成 58 项浏览器检查，全部通过，无页面报错。默认底栏高度均为 40 像素；主动展开后高度为宽屏 224、窄屏约 213 像素，列表可独立滚动、编辑、删除。新增保存不自动展开，原文标记和检查发送仍可用。报告：`/tmp/pi-comment-footer-smoke/report.json`；已自审同目录四张默认/展开截图。
- 本轮实际修改：`/home/user/repos/pi-dashboard/frontend/src/components/InlineComments.tsx`、`/home/user/repos/pi-dashboard/frontend/src/components/DocumentPreviewModal.tsx`、`/home/user/repos/pi-dashboard/frontend/src/test/InlineComments.test.tsx`、`/home/user/repos/pi-dashboard/frontend/src/test/DocumentPreviewModal.test.tsx`、`/home/user/repos/pi-dashboard/frontend/src/test/ReviewIntegration.test.tsx`、本文档。
- 未核实：真实手机触屏和软键盘、200% 浏览器缩放；本轮验证为实际 Chromium 的宽窄视口。
- 交接：本轮已完成，未构建正式前端、未重启服务、未提交；临时测试页面已清理。用户方便时在 `/home/user/repos/pi-dashboard` 执行 `./run.sh` 或自己的启动方式生效（会中断活跃会话）。
