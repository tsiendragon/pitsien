# Android 5.110 发布准备（工作记录）

## 目标
发布会话页视觉精致化提交 `cd2ef5151`。

## 已完成
- `app/build.gradle.kts`：versionCode 143→144，versionName 5.109→5.110。
- `releases/android-v5.110-build144.md`：发布说明已写。
- 功能提交：`cd2ef5151 feat(android): polish transcript typography and conversation chrome`。

## 待执行
1. 全量 `:app:testDebugUnitTest --rerun-tasks`（0 failures/skipped）与 `:app:assembleDebug`。
2. 以明确路径提交版本号、发布说明与本记录。
3. `publish.py` dry-run 后 `--publish`。

## 复现命令
```bash
cd apps/dashboard/android
JAVA_HOME=${JAVA_HOME:?set JDK 17} ANDROID_HOME=${ANDROID_HOME:?set Android SDK} \
  ./gradlew --offline :app:testDebugUnitTest
JAVA_HOME=${JAVA_HOME:?set JDK 17} ANDROID_HOME=${ANDROID_HOME:?set Android SDK} \
  ./gradlew --offline :app:assembleDebug
cd "$HOME/repos/pitsien" && python3 apps/dashboard/android/publish.py
cd "$HOME/repos/pitsien" && python3 apps/dashboard/android/publish.py --publish
```

## 风险
- 真机视觉未验收（脚本 `phoneEndToEndVerified` 固定 false）。
