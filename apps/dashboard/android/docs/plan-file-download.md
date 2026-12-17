# Android 文件下载（zip 等二进制文件保存到本机）

## 问题

App 里点击会话记录中的本地文件路径只走 `openPathPreview`（`LiveSessionScreen.kt`）：
PDF 走 `/api/file-read?raw=1`，其余全部走 `/api/file-read` 当文本读。服务器只允许
PDF 走 raw，所以 `.zip` 等二进制文件要么被按 UTF-8 读成乱码，要么根本没有保存入口。
后端已有 `GET /api/local-file/download?path=…`（`backend/routes/files.ts:315`，`res.download`，
不限类型），不需要改服务端。

## 目标

1. App 可以下载会话引用的任意本地文件（重点 zip / 压缩包 / Office 二进制）并保存到用户
   通过系统文件选择器指定的位置（SAF `ACTION_CREATE_DOCUMENT`，无需存储权限）。
2. 下载走现有 `LiveSessionClient` 的固定 origin、edge Authorization 与 `pi_live_session`
   cookie，不新增明文路径或凭据；失败给出可读提示，不留下半截文件。
3. 文本/PDF 预览对话框仍可用，并补一个「下载」入口。
4. 明确不可预览的二进制类型（zip 等）不再当文本预览，直接提供下载。
5. 单元测试覆盖：客户端下载请求（路径/认证/错误映射/大小上限）、保存文件名清洗、
   文件类型分类；按需更新 `guide/dashboard.md` 的 Android 版本说明与版本号。

## 范围约束

- 只改 `apps/dashboard/android/**`（以及 `guide/dashboard.md` 的版本说明）。
- 不改后端路由，不新增权限，不改签名。
- 不提交、不发布 GitHub Release（工作区有其它在途改动，发布由用户后续决定）。
- 当前工作区有未提交的其它改动（ConversationTimeline、WorkflowCard 等），不要碰这些文件，
  不要用 `git add -A`、`git checkout`、`git stash`。

## 验收

- `JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:testDebugUnitTest --offline`
  通过（至少新增相关测试与既有测试全部通过）。
- 新增代码有对应的纯 JVM 单测；文件读写/SAF 交互部分用可测试的纯函数拆分。
- `./gradlew :app:assembleDebug --offline` 能构建 APK。

## 状态

- [x] 实现（子代理）：客户端/仓库下载、64 MB 上限、SAF 保存、预览头部下载按钮、二进制分类、文件名清洗及 JVM 测试。
- [ ] 独立复核：待复核/已修复（问题 1 已修复，等待独立复核确认）

## 实现验证

- `JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:testDebugUnitTest --offline`：1119 项通过，0 失败。
- `JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:assembleDebug --offline`：通过。
- SAF 写入失败会尽力删除未完成目标；文档提供方拒绝删除时，snackbar 明确提示可能残留文件。
- 未改后端、上传白名单、权限、签名或 `app/build.gradle.kts` 版本号；未提交、未发布。

## 独立复核摘要（review 子代理）

**结论：不通过。** 单测与构建通过，下载认证、限制、预览等其余检查符合预期，但 SAF 打开目标失败时有
未清理且未说明的空文件残留边界。本次只追加本复核记录，未修改业务代码、测试、后端、权限、版本或 Git 状态。

### 独立运行结果

- `JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:testDebugUnitTest --offline`：BUILD SUCCESSFUL（缓存命中）；随后用同一命令加 `--rerun-tasks` 强制实际执行，BUILD SUCCESSFUL，28 个任务执行。
- 强制重跑后的 XML 报告：127 个 suite、1119 项测试、0 failures、0 errors、0 skipped；其中 `LiveSessionClientTest` 59 项、`FileDownloadsTest` 5 项、`FileDownloadTest` 5 项、`FilePreviewDialogWebViewTest` 11 项均通过。报告位于 `app/build/test-results/testDebugUnitTest/`。
- `JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:assembleDebug --offline`：BUILD SUCCESSFUL，APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
- 未进行真机/模拟器 SAF 实测；以下问题来自完整代码路径复核。

### 问题（低severity，但对应明确的保存失败验收要求）

1. **SAF 已创建目标后，打开输出流失败既不清理，也不提示可能残留空文件。**
   - `app/src/main/java/com/sam/pidash/ui/live/LiveSessionScreen.kt:457-468`：`CreateDocument` 成功返回 URI 后调用 `openOutputStream`；文档提供方此时可能已创建目标。
   - `app/src/main/java/com/sam/pidash/ui/live/FileDownload.kt:15-27`：`openTarget` 返回 null 或抛出异常时 `opened` 保持 false，直接返回普通“保存文件失败”，不会调用 `deleteTarget`，也没有“可能残留”说明。
   - `app/src/test/java/com/sam/pidash/ui/live/FileDownloadTest.kt:68-77`：现有测试反而断言此路径不删除，未覆盖 SAF 已建目标后的清理/残留告知。
   - 复现：下载一个小文件，在系统创建文档界面确认位置；令所选 `DocumentsProvider` 已创建文档但其 `openDocument` 返回错误（可用测试 provider 模拟），或使 app 的 `ContentResolver.openOutputStream` 抛出 `FileNotFoundException`/`SecurityException`。结果是 snackbar 仅显示保存失败，不尝试删除 URI，也不提示用户检查，目标可能留下空文件。

### 已通过的检查

- `LiveSessionClient.kt:157-200` 使用 `/api/local-file/download`，复用固定 origin、Authorization 与 `pi_live_session` cookie，默认 64 MiB；声明长度及无声明/ chunked 实际字节均受限并拒绝超限。HTTP/HTTPS 重定向均关闭。
- `LiveSessionClientTest.kt:120-199` 对编码路径、双凭据、404/403/401/413/500 中文映射、仅 `authentication_required` 的 401 清 cookie、声明与流式超限、`text/plain`/`application/zip` 等 MIME 原样下载及不跟随重定向均有实质断言，并非空转。
- 文件名 basename、危险字符、空名及 UTF-8 截断有测试；保存成功、写入/关闭异常、删除成功/失败有测试，但遗漏上述打开异常边界。
- 已知 zip/压缩包、Office、图片等二进制按扩展名绕过文本预览；文本与 PDF 预览路径保留且新增下载按钮。未修改 `app/build.gradle.kts`、Manifest 或后端 `routes/files.ts`，未新增 Android 权限。

## 独立复核问题 1 修复说明

`saveDownloadedBytes` 在 `openTarget` 返回 null 或抛异常时现在也会尽力调用 `deleteTarget`；删除成功时明确提示「已清理未完成文件」，删除返回失败或抛异常时提示「目标位置可能残留未完成文件，请手动检查并删除」。成功保存及写入/关闭失败路径的行为和提示保持不变。`FileDownloadTest.kt` 新增覆盖 null 与异常两种打开失败情况，并断言清理调用及成功/失败提示；原有测试保留。最终单测 XML 共 127 个 suite、1122 项测试、0 failures、0 errors、0 skipped，其中 `FileDownloadTest` 8 项全通过。`JAVA_HOME="$HOME/devtools/jdk-17" ANDROID_HOME="$HOME/Android/Sdk" ./gradlew :app:testDebugUnitTest --offline` 与 `./gradlew :app:assembleDebug --offline` 均通过；APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。本次未进行真机/模拟器 SAF 实测，独立复核待确认。
