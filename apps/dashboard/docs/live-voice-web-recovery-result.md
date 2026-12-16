# Web Live Pi 语音恢复：实现记录

依据计划 `apps/dashboard/docs/live-voice-reliability-plan.md`（“后续：说到一半中断” / Web 切口）。只改 Web 前端，未动 Android、后端、部署或提交。

## 改动文件

- `frontend/src/features/voice/useVoiceInput.ts`
  - `RealtimeCapture` 新增 `visibleInterim`（最新未定稿预览）、`collected`（已交付的最终段）、`finishTimer`。
  - `takeProvisionalTail()`：结束路径取走可见预览；若该文字已以最终段到达（相等或以预览结尾）则丢弃，保证不重复。
  - `finishCapture(capture, closeSocket, recovery)`，recovery = `emit`（写入草稿）| `flush`（交给等待中的发送）| `drop`。
    断线/错误/`finished` 无最终段/超时都走这里，已确认段保留、最后预览不丢。
  - `receiveServerMessage` 开头丢弃已结束/已替换 capture 的迟到事件（stale events）。
  - `completed` 清空预览并只追加一次；`finished` 若只有预览也算识别到内容（不再误报“没有识别到语音内容”）。
  - `FINISH_TIMEOUT_MS = 10_000`：手动停止必须有界，超时保留预览并提示；`FLUSH_TIMEOUT_MS = 4_000` 保持发送等待上限。
  - 卸载时 `recovery='flush'`：丢弃草稿但让正在等待的发送仍拿到文字。
  - 不自动重发、不重启录音。
- `frontend/src/features/live-sessions/LiveSessionComposer.tsx`
  - `submit()` 用提交时的 `startedText` 快照计算要发的内容，避免收尾期间用户新输入被覆盖（新文字保留在输入框）。
  - 发送被拒时把已收集的听写文字回填（`appendVoiceTranscript`，不覆盖期间输入），便于重试且只写一次。
- `frontend/src/test/voiceInput.test.tsx`：新增 10 个 hook 用例（真断线、错误、预览被最终段替换、finished 无最终段、stale events、手动停止超时、发送 flush 超时）+ 4 个 composer 用例（断线后草稿可发送、提交失败重试只一次、收尾期间输入不被覆盖、确认超时仍带文字发送）。

## 验证

```
cd apps/dashboard/frontend
npx tsc -b --noEmit
npx vitest run src/test/voiceInput.test.tsx src/test/CommentVoiceInputs.test.tsx \
  src/test/liveSessionsUi.test.tsx src/test/selectionQuote.test.tsx \
  src/test/ReviewCommentsDialog.test.tsx
```
结果：5 个文件 63 项全部通过（`voiceInput.test.tsx` 22 项）。改动前同组基线也是全绿。

## 未验证 / 后续

- 未做真实麦克风与真实断网端到端验收（计划要求设备与部署环境）。
- `ChatPage.tsx`、`VoiceInputButton.tsx`、`ReviewCommentsDialog.tsx` 未改，但因为共享 hook 行为变化（结束时回填预览），它们的草稿也会保留最后预览；相关测试已通过，未单独做真机/交互验收。
- 未跑全量前端测试（仅跑受影响文件）。