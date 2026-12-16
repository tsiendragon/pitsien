# Android 5.108 发布准备（工作记录）

## 目标
发布已提交的富可视化正文功能（`753f5eb0b`）：工具/文件图标、Markdown 图片、任务清单、
Diff 卡片、Mermaid 离线流程图。

## 已完成
- `app/build.gradle.kts`：versionCode 141→142，versionName 5.107→5.108。
- `releases/android-v5.108-build142.md`：发布说明已写。
- 代码提交：`753f5eb0b feat(android): render mermaid diagrams, diffs and tool icons`。

## 待执行
1. 全量 `:app:testDebugUnitTest`（0 failures/0 skipped）与 `:app:assembleDebug`。
2. 以明确路径提交版本号、发布说明与本记录。
3. `python3 apps/dashboard/android/publish.py` dry-run 核对后 `--publish`。

## 复现命令
```bash
cd apps/dashboard/android
JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" \
  ./gradlew --offline :app:testDebugUnitTest --rerun-tasks
JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" \
  ./gradlew --offline :app:assembleDebug
cd "$HOME/repos/pitsien" && python3 apps/dashboard/android/publish.py
cd "$HOME/repos/pitsien" && python3 apps/dashboard/android/publish.py --publish
```

## 风险
- 真机视觉未验收（脚本 `phoneEndToEndVerified` 固定 false）。
- mermaid.min.js 约 3.1 MB，APK 体积相应增大。
