# Android 5.107 发布准备（工作记录）

## 目标
把工作区里两批未提交的 Android 改动一起打包发布为 5.107 / build 141：
1. 会话时间线排版（本次会话）：回复正文全宽 + ⋮ 下移到正文下方；短用户气泡高度只由文字决定。
2. 公式预览截断（另一会话）：`markdownPreviewPrefix` 避免预览切断公式，`NativeActivityCard` 复用。

## 已完成
- `apps/dashboard/android/app/build.gradle.kts`：versionCode 140→141，versionName 5.106→5.107。
- `apps/dashboard/android/releases/android-v5.107-build141.md`：发布说明已写。

## 待执行（发布脚本的前置条件）
`apps/dashboard/android/publish.py` 会依次强制检查：
1. Android 源码路径无未提交改动（`git status --porcelain` 对 SOURCE_PATHS 必须为空）→ 必须先提交。
2. APK 与测试报告都不早于当前源码 mtime → 必须在提交后重新跑测试与 `assembleDebug`。
3. APK 版本与 Gradle 一致、签名指纹匹配 `release-signing-cert.sha256`、无 skipped 测试。
4. `releases/android-v5.107-build141.md` 存在且已提交（`--publish` 时）。

## 复现命令
```bash
export JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk"
cd "$HOME/repos/pitsien/apps/dashboard/android"
./gradlew --offline :app:testDebugUnitTest
./gradlew --offline :app:assembleDebug
cd "$HOME/repos/pitsien"
python3 apps/dashboard/android/publish.py        # dry-run
python3 apps/dashboard/android/publish.py --publish
```

## 风险
- 全量测试要求 0 skipped；roborazzi 截图基线若因排版改变而失败，需确认新基线合理后重录。
- 真机视觉未验收（脚本 `phoneEndToEndVerified` 固定 false）。