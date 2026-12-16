# Android Live 黑屏与离线缓存修复

## 纠正
用户指 Android 原生 App，不是 Web Dashboard。此前只更新前端不覆盖 App，原生改动需要新 APK。

## 已有事实
- App 已有 `EncryptedLiveDetailCache`：AES-GCM、noBackupFilesDir，身份包含 backend/origin/token digest/current Live cookie digest/process id。
- `LivePiRepository.restoreFromCache` 只接受本地缓存行或 lastSession，focus 时异步恢复；UI 无 detail 时显示 loading，缓存存在 `cachedSnapshots`。
- 新离线功能来自 677e185fa，截图设备版本及黑屏 crash 尚未实证，无 adb 设备。

## 已修复
- `LivePiRepository`：cacheSources 仅表示从磁盘恢复；新服务器 detail 清除该标记，切后台立即 flush，不再跳过保存最新 detail。
- `LivePiRepositoryOfflineTest` 主会话复跑 5/5 通过，assembleDebug 成功。临时 APK `/home/tsien/Downloads/pidash-5.88-live-cache-debug.apk`，将被合并图片修复后的最终 APK 替代。

## 图片附加问题（同包修复）
- `ImageAttachments.read` 对 raw<=3MiB 直接跳过尺寸检查；downscale 仅宽高同时过大才采样，长截图只有高超限时只降质量，未限制边长。
- 正在改为所有图片先检查 bounds，任一边超限按比例缩放，最长边 2000，原始<=3MiB；小尺寸合规 GIF 原样保留。
- PDF 渲染另有固定宽度导致超长页面问题，正在检查同源修复。
- 共享服务端上限不改：3MiB/张、4张、总6MiB。

## 验收
1. 离线缓存与图片/PDF 相关测试通过；`testDebugUnitTest` 与 `assembleDebug` 用显式 JDK/SDK 环境执行。
2. 最终一个 APK 包含全部修复，记录路径和 SHA-256。
3. 不声称已真机验证；若仍黑屏，需要 logcat 区分 Compose crash。
4. 不提交 git、不发布 GitHub release，除非用户要求。
