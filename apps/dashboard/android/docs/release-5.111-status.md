# Android 5.111 发布准备（工作记录）

## 目标
发布悬浮语音按钮半透明/可拖动/重置位置改动（提交 `be024a137`）。

## 已完成
- `app/build.gradle.kts`：versionCode 144→145，versionName 5.110→5.111。
- `releases/android-v5.111-build145.md`：发布说明已写。
- 功能提交：`be024a137 feat(android): make the voice button translucent and draggable`。

## 待执行
1. 全量 `:app:testDebugUnitTest --rerun-tasks`（0 failures/skipped）与 `:app:assembleDebug`。
2. 以明确路径提交版本号、发布说明与本记录。
3. `publish.py` dry-run 后 `--publish`。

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
- 真机交互未验收（脚本 `phoneEndToEndVerified` 固定 false）。
