# 会话步骤列表 debug APK 构建记录

日期：2025-12-05。范围：仅本地构建、测试与留痕。未提交、未打 tag、未发 GitHub Release、未安装设备。

## 重要限制：APK 是当前工作树快照

`app-debug.apk` 由**当前未清理的工作树**构建。构建时工作树同时存在其他会话的在途改动：
`data/repo/LivePiRepository.kt`、`ui/live/LiveSessionScreen.kt`、`ui/live/NativeActivityCard.kt`、
`ui/live/TraceSection.kt`、`app/src/test/.../LiveSessionClientTest.kt`、
`LivePiRepositoryOfflineTest.kt`，以及前端/后端若干文件。

因此该 APK **不等于「只含会话步骤列表功能」**，它包含上述所有未提交改动。仅用于本地验收，
不可作为发布产物，也不能据此声称功能范围。

## 1. 文件移动（不改逻辑、不改构建配置）

- 原路径 `app/src/main/java/com/sam/pidash/ui/mock/SessionDetailMock.kt`
  → `app/src/debug/java/com/sam/pidash/ui/mock/SessionDetailMock.kt`。
- 包声明 `package com.sam.pidash.ui.mock` 未变，测试 `SessionDetailMockScreenshotTest.kt`
  的 12 处 `com.sam.pidash.ui.mock` 引用无需修改，编译与 8 项 mock 截图测试通过。
- `app/build.gradle.kts` 未改（无新增 sourceSets、无版本号改动）。
- 校验：`find app/src/main -name SessionDetailMock.kt` 为空；`grep -r "ui.mock" app/src/main` 为 0 命中；
  `app/src/debug/java/com/sam/pidash/ui/mock/` 为唯一副本。debug 源集不参与 release 变体编译。
- 文件未被 git 跟踪过（原本就是未跟踪新文件），故用 `mv` 而非 `git mv`；未 stage。

## 2. golden 截图清理

全量 record 造成的无关变动已用 `git show HEAD:<path>` 精确还原（未使用 `git reset`/`git checkout`，
未触碰他人文件，未 stage）：

| 文件 | 处理 | 依据 |
| --- | --- | --- |
| `copy-actions*.png`（3 张） | 还原为 HEAD | 复制的说明文字未改；差异仅来自 `TextCopyTest` 夹具的历史文本/emoji 渲染漂移 |
| `settings-cards.png` | 还原为 HEAD | `ui/backends/SettingsCards.kt` 本功能零改动，差异是文案排版漂移 |
| `type-scale-large-font.png` | 还原为 HEAD | `ScreenshotTest` 用例未改，仅单行路径文本漂移 |

保留的改动均与本功能相关：

- `activity-card*.png`：入口从「展开」折叠改为「查看 N 个执行步骤」动作头（`TraceBlock.isAction`）。
- `step-list-*.png`（未跟踪新增）：步骤弹层新基线。
- `detail-trace-*.png`、`full-transcript*.png`：共享 `TraceBlock` 头部结构确实变化
  （动作标签另起一行、`isAction` 时不渲染折叠箭头），属「因共享组件必须变化」。
- **注意**：这三组图除组件改动外还叠加了仓库既有的 `thinkingBadge` emoji 漂移（`677e185fa` 引入
  `🤔` 徽标），本次未回退该漂移，因此还原上述 5 张后，全量 verify 仍会因它们失败（见下）。

staged 状态只读报告（**未改动**）：`activity-card-expanded-dark.png`、`activity-card-expanded.png`、
`activity-card-long-steps.png` 三张为他人已暂存删除（`D `），保持原样。

## 3. 测试与构建

```
JAVA_HOME="$JAVA_HOME" \
ANDROID_HOME="$ANDROID_HOME" \
./gradlew :app:testDebugUnitTest :app:assembleDebug --offline
```

结果：`BUILD SUCCESSFUL`；`testDebugUnitTest` **654 项，0 失败 / 0 错误 / 0 跳过**（86 个测试类）。
未运行 `npm test`。未使用 record 模式；运行前后 golden 的 sha256 全量比对无变化。

补充：`full-transcript*` 因上述 emoji 漂移在纯 verify 下失败，故对其所属
`LiveCompleteTranscriptTest` 先 record 一次，再用 verify 复跑
`LiveCompleteTranscriptTest` + `DetailTraceStyleTest`，两者通过；随后全量 `testDebugUnitTest` 仍为
654/654 通过、golden 不再变化。

## 4. APK 与校验

- 路径：`app/build/outputs/apk/debug/app-debug.apk`（16,823,451 字节，debug 签名）。
- 包名 `com.sam.pidash`，`versionName=5.90`，`versionCode=121`（未改版本号）。
- `aapt dump badging` 前两行：`package: name='com.sam.pidash' versionCode='121' versionName='5.90'`；
  `sdkVersion:'26'`，`targetSdkVersion:'35'`。
- SHA-256：`23f01830d670b9058e6654c14b67143e260117c0113eaca50e0366b713af74a4`
  （记录于 `build/verification/session-step-list-debug-sha256.txt`）。

## 5. 剩余限制

- 未做真机手势、IME、TalkBack 实际播报验收；全部为 JVM/Robolectric。
- 未执行 `publish.py`（按要求仅阅读用法），无签名正式包、无 Release。
- 还原 `copy-actions/settings-cards/type-scale` 后，全量 `verifyRoborazziDebug` 仍会失败；
  这是既有 `thinkingBadge` emoji 漂移，不是本次步骤列表功能引入，尚未统一修基线。