# Android 5.91 (build 122) 发布：中断状态与下一步

## 已完成

- 提交 `0b132cfd5 fix(agent): add mobile step list drill-down`（父提交 `e3219dea4`），
  只含步骤列表功能：`LiveSessionScreen.kt`（仅 `fullDetailLoading`/`fullDetailError` 两参数）、
  `NativeActivityCard.kt`、`TraceSection.kt`、新 `StepListSheet.kt`、debug 源集
  `SessionDetailMock.kt`、`ActivityCardStyleTest.kt`、新 `StepListSheetTest.kt`、
  `SessionDetailMockScreenshotTest.kt`、`docs/session-detail-*.md`(5)、
  `releases/android-v5.91-build122.md`、相关截图。
  未含 LivePiRepository / voice / ComposerPill / 离线缓存 / 前端 / 后端。
- 三张旧内联展开截图（`activity-card-expanded.png`、`activity-card-expanded-dark.png`、
  `activity-card-long-steps.png`）已确认是本功能淘汰的基线（代码中零引用，新用例改用
  `activity-card-steps-sheet*.png`），其上原本已 staged 的删除被纳入本提交。
- 版本已提升 5.91 / 122；本地已创建 tag `android-v5.91-build122` → `0b132cfd5`。
- 干净 worktree `/tmp/rel591`（= 该提交）重构建：`651 项测试，0 失败/0 错误/0 跳过`，
  `:app:assembleDebug` 成功。APK 16,428,962 字节，
  SHA-256 `4f27bacdbec86839d7bb796506fd462de979c8acf68406b4b21f0484348f0b6e`，
  签名证书 `c55ba5463d71be6f765a2dbc68a551f88c54d08fee35c46a8e63b6008136e1b0`（与
  `release-signing-cert.sha256` 一致）。`publish.py` dry-run 通过并输出上述元数据。
- 截图未偏移：功能相关 golden 与 worktree 逐字节一致，verify 后无变化。

## 阻塞点（唯一未完成项）

`publish.py --publish` 在 `git push origin refs/tags/android-v5.91-build122` 处中止，原因不是脚本
逻辑，而是仓库 `pre-push` 钩子（`extensions/packages/pi-tsien-secret-guard`）判定 4 处
"本机个人路径"：

```
apps/dashboard/android/docs/session-detail-build.md:52,53
apps/dashboard/android/docs/session-detail-cleanup-review.md:38
apps/dashboard/android/docs/session-detail-mock-review-b.md:199
```

均为文档里的构建/复现命令示例（`JAVA_HOME=$JAVA_HOME`、`ANDROID_HOME=$ANDROID_HOME`、
`cd apps/dashboard/android`），非凭据。

### 外部副作用（当前真实状态）

- 远端：**无** tag、**无** Release（`gh release view` = release not found）。
- 本地：commit + tag 已存在；未推送 main 分支。

## 下一步（新会话按序执行）

1. 修掉 4 处路径：改成 `$HOME/jdk-17.0.19+10`、`$ANDROID_HOME` 等占位符（推荐），
   或按钩子提示在对应行加 `# secret-guard:allow 文档构建命令示例`。
2. `git commit --amend --no-edit`（tag 需同步重建：`git tag -f android-v5.91-build122`），
   或追加一个独立的 docs commit 并把 tag 指向它 —— 二者都要保证
   `androidSourceCommit` 与构建来源一致，因此**必须**在 `/tmp/rel591` 重新
   `:app:testDebugUnitTest :app:assembleDebug --offline` 并重跑 dry-run。
3. `git push --dry-run origin refs/tags/android-v5.91-build122` 确认钩子放行（注意：钩子需要
   `node_modules`，在 `/tmp/rel591` 里不存在，应在 `<repo>` 推送）。
4. `python3 publish.py --publish`，然后
   `gh release view android-v5.91-build122 --repo tsiendragon/pitsien --json isDraft,url,assets`
   核对 APK / SHA256SUMS / build-info.json 与 prerelease 状态。