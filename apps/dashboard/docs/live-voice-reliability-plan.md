# Live Pi 语音输入排查

反馈：讲话到一半会中断；中断前的识别结果不易确认或找回。尚未确认用户遇到问题的客户端及识别后端。

1. Web 与 Android 并行排查：沿 Live Pi 的录音、识别事件、自动结束、部分结果与最终结果链路，找出能由代码证明的中断或丢字条件，区分设备实际表现和代码推断。
2. 确认受影响客户端后，优先修复早停和丢结果，再调整界面反馈。将当前识别预览与已确认草稿分开；停止或出错不应清掉可恢复的文字。不动 `/chat`，不重启服务，不发布 APK。
3. 验收覆盖短暂停顿后续说、识别报错或超时、手动停止，以及重试不重复写入；用受影响客户端做真实麦克风验收，明确未验证项。

当前：步骤 1；真机现象待确认。已由源码复核以下场景：

- `backend/asr-realtime.ts`：服务端在 500 ms 静音时切分语段。切段本身不会关闭会话；但单个语段的 `input_audio_transcription.failed` 会透传，两端均把它当作整场失败并结束录音。
- `frontend/src/features/voice/useVoiceInput.ts`：已完成语段立即写入草稿；未定稿预览在连接中断、识别失败或收到结束消息时被清空。
- `android/app/src/main/java/com/sam/pidash/data/voice/VoiceInputController.kt`：已完成语段在失败路径有回填，未定稿文字没有；开始下一段时实时预览会覆盖上一段已确认文字的展示，手动停止也会清除预览。

Web 子代理排查超时，上述 Web 结论来自主会话直接阅读源码。以上是可触发的行为，不代表已经确认用户遇到的断线是由其中某条引起。

追加反馈：手动停止后, 已识别文字全部消失且无法发送。先修复与该症状吻合的 Android 路径：收尾期间显示累计预览；正常结束优先采用最终文字，只有缺少最终语段或识别中断时才回填最后一段预览；不覆盖输入框已有文字，也不重复追加。保留现有可选润色，不发布 APK。验收执行 Android 语音回归，真实设备验证单独说明。

Android 定向回归：13 项通过，0 失败。结果在 `android/app/build/test-results/testDebugUnitTest/TEST-com.sam.pidash.data.voice.VoiceInput{,Controller}Test.xml`；在 `android/` 执行 `JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk ./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.data.voice.*'` 复现。未做真机验收、未发布 APK。

独立事项：用户要求将实时语音切换到更新的 3.1。当前默认 `qwen3-asr-flash-realtime`。先核实官方模型 ID、实时 WebSocket 协议、地区支持与上下文功能；只升级实时入口，批量识别保持原状。官方确认长时间连续流式版本为 `qwen-audio-3.1-asr-flash-streaming`（另有面向短语音的 `-message`），北京、新加坡均支持。[模型选型](https://help.aliyun.com/zh/model-studio/asr-model) · [WebSocket 协议](https://help.aliyun.com/zh/model-studio/qwen-audio-asr-streaming-websocket-api) · [事件参数](https://help.aliyun.com/zh/model-studio/qwen-audio-asr-streaming-client-events)。

1. 后端修改上游协议：旧 `/api-ws/v1/realtime` 改为 `/api-ws/v1/inference`，适配 `run-task`、二进制 PCM、结果和 `finish-task`，保留 Web/Android 面向 Dashboard 的事件契约。按文档处理语言与 Android 上下文，不静默更改其隐私设置或暴露文本。
2. 更新实时模型声明、指南和模拟 WebSocket 测试。验收开录、多个段落、预览与最终稿、不重复拼接、点停止、有尾句、错误和上下文在握手前可用；不能用模拟测试证明实测延迟或准确率。保留批量识别配置和接口，不重启服务、不发布 APK。

3.1 定向回归：`npm --prefix apps/dashboard test -- backend/__tests__/asr-realtime.test.ts backend/__tests__/asr.test.ts --reporter=verbose`，2 文件 19 项通过。客户端必须等 `ready` 才发音频，桥接在 `task-started` 后、`ready` 前发送排队的最新上下文。尚未做真实 DashScope 识别或延迟/准确率对比，未部署。

## 后续：说到一半中断

并行处理两个独立切口：

- 后端 `backend/asr-realtime.ts`：按 3.1 官方事件区分普通切段、服务端异常提前结束和用户点停止。模拟多个语段、间隔后的音频以及真正提前结束；评估是否改用更适合自然停顿的官方断句默认值，同时验证普通切段不关闭录音，不能把调阈值当成治愈断线。
- Web `frontend/src/features/voice/useVoiceInput.ts` 与 Live Pi 提交链路：遇断线或收尾超时，将最后的可见文字保留为可编辑草稿；正常结束用最终段替换该段预览，不重复。加模拟回归覆盖中断、手动停止、发送时收尾以及提交失败后仍可找回文字。

后端切口回归：3.1 使用官方默认的 800 ms 断句；模拟第一段结束后继续推送 PCM、空结果/心跳不关闭录音、正常停止接收尾句、服务端提前结束显示中断。重复上面的后端测试命令现在为 22 项通过；`cd apps/dashboard && npm run typecheck:backend` 通过。Web 切口已实现。断线和收尾超时保留可见文字，发送失败保留草稿，故意重复同一句不误删。最终 5 个文件 65 项测试通过（含两项重复语段和空最终段的补充回归）；复现命令见 `live-voice-web-recovery-result.md`，最终运行日志 `/tmp/vitest-voice.log`。该结果文档的初版计数为 63，最终以此处为准。

不自动重发、不启动新录音、不重启服务，不把模拟测试描述成真机验收。最终以连续说话、短暂停顿后继续、真实断网后可编辑和手动停止后可发送做端到端验收；需要可用的设备和部署环境。

## Android 真机测试预发布

用户已要求发布 APK。基线为 GitHub 已发布的 `android-v5.91-build122`（`fe8413ce8`）；用独立 worktree 从该提交准备 `android-v5.92-build123`，仅带入 Android 语音保字的控制器、状态、输入框和两项测试文件，另递增版本并写 release notes。主工作区其他在途文件与暂存区不变。先在独立树跑 Android 测试和构建，再按 `guide/dashboard.md` 核验固定公有证书、构建产物、测试和提交归属；通过后用 `android/publish.py --publish` 发布 Debug 预发布并检查三个公开附件。仅推版本 tag，不推 main，不部署或重启 Dashboard。交付 GitHub APK 链接、版本、验收范围。

已发布 [5.92 build 123](https://github.com/tsiendragon/pitsien/releases/tag/android-v5.92-build123) Debug 预发布。核验 661 项 Android 单测通过，固定签名匹配，APK SHA-256 `bd7ed28776e7adc7cfa6be5559603124fd9c4fb7e0f323a1458c0e9ed1b4495d`。来源提交 `1ffc20a03a21ff65965e05bf516bef03e8e5d3d5`，独立发布树 `/home/tsien/devtools/pitsien-android-v5.92-build123`。运行 `python3 apps/dashboard/android/publish.py --publish`（按指南配置 SDK/JDK）发布；`gh release view android-v5.92-build123 -R tsiendragon/pitsien --json url,isDraft,isPrerelease,assets` 确认已公开且三项附件齐全。未部署 Dashboard，真机待验。

## 汇总提交与下一版 APK

用户另行授权盘点本地改动、提交、推送及发布新版 APK。起点：本地 `main` 为 `fe8413ce8`，远端 `main` 为 `5a2c2cea2`（本地领先两提交）；5.92 公开 tag 为脱离主线的 `1ffc20a03`，其只包含语音修复和单独的扩展测试断言修正。盘点快照 `/tmp/pitsien-next-release-status.txt`（初检 105 个路径）。

1. 审查工作树并形成明确文件清单：Android 原生、Dashboard Web/同步/语音、Pi AI 模型与扩展/消息投递各自拆分；核对待发布 1.8.3 元数据是否为独立发行步骤；排除本地运行记录、临时文件、敏感材料和禁止暂存的生成模型缓存。和 5.92 tag 比对，不重复应用语音代码。
2. 按清单在隔离树集成并分组提交，正常 hooks 和相关测试通过后向远端 `main` 做快进推送；不强推，不碰主工作树的暂存区或未提交文件。将 5.92 的已验证测试断言修正纳入检查所需的基线（若主线工作已提供等价修复则不重复）。
3. 基于集成树递增 Android 版本（预期 5.93/build124，发布前重新核对远端），跑 Android 全量验证和签名校验，发布 Debug 预发布并验证 APK/SHA256SUMS/build-info。源码推送不是 Dashboard 部署；不擅自重启，交付时说明 APK 与 Web/AI 生效条件。

当前：步骤 2 的隔离集成准备。盘点补充 `/tmp/pitsien-audit-addendum.md`：现有 coding-agent wrapper 给四参数 AgentTool 多传上下文，根级 tsc 失败；消息投递套件 1 个竞态用例超时；未推送提交改动了已发布 changelog。先建以 5.92 tag 为基线的磁盘隔离树，修复这三项并跑对应验证，再接 Dashboard 与 Android 等改动。模型缓存禁止暂存；1.8.3 发布元数据作为独立范围核验，不等同于发布 Pi runtime。润色耗时为新增反馈，尚未要求改变交互，不混入本次集成。

已完成集成、核验和发布：远端 `main` 与 `android-v5.93-build124` 同为 `7776eeca176d206f28b5645f309bb21ec7e1de4c`。GitHub [5.93 build 124](https://github.com/tsiendragon/pitsien/releases/tag/android-v5.93-build124) 预发布已公开，APK、SHA256SUMS、build-info.json 齐全；684 项 Android 单测通过，原签名，APK SHA-256 `9a606f4f39697440b7b1987a55e69d67741b4928adbbb069984ed5c7b8bccd40`。复现及全仓检查记录：`/home/tsien/devtools/pitsien-integrated-apk-release.md`；沿用上一版发布核验命令，将 tag v5.92-build123 替换为 v5.93-build124。源工作区未切换，独立 1.8.3 发布元数据未混入；未部署 Dashboard/Pi runtime，未做 5.93 真机验证。

## 5.93 真机反馈：偶发连接失败

用户已覆盖安装。多数尝试可识别，偶发点麦克风后转圈，未进入识别就停止。暂无失败时提示或服务端日志，不能认定实机根因。以 5.93 源码复核：Android 在应用层 `ready` 到达前始终处于 `Connecting`，自身只对停止后的转写设超时；旧连接 listener 也无本次尝试归属校验，晚到的失败可能影响重试。

先在独立工作区实现启动就绪超时、过期连接回调隔离和输入框附近的可重试提示；用模拟连接验证无 `ready`、启动失败、快速重试、正常连接。保留停止保字和润色语义，不自动重启麦克风、不记录语音/正文，不发布 APK 或重启服务。设备上仍需按失败时间和可见错误核对真实链路。

补丁已落在 `/home/tsien/devtools/pitsien-voice-start`（基于 5.93），5 个 Android 文件；`git diff --check` 通过。任务超时前已生成最新定向 JUnit 报告：`apps/dashboard/android/app/build/test-results/testDebugUnitTest/` 中 `VoiceInputControllerTest` 11、`VoiceInputTest` 6、`ComposerPillTest` 20，总计 37 项无失败。复现：在该树的 `apps/dashboard/android` 用 `JAVA_HOME=/home/tsien/devtools/jdk-17 ANDROID_HOME=/home/tsien/Android/Sdk ./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.data.voice.*' --tests 'com.sam.pidash.ComposerPillTest'`。未做全量检查、真机验收、提交或发布。
