# Android 5.93 (build 124)

## App 内改动

- 保留 5.92 的语音文字保护：停止、识别失败或连接中断时保留已识别文字，正常收尾不重复追加。
- Live 会话订阅按页面引用计数管理；旧页面退出不再误关新页面的订阅。临时列表缺项时保留已打开会话的详情缓存，减少恢复期间的空白或错误详情。
- 会话记录改用可滚动时间线展示连续步骤，支持紧凑、大字体与深色布局；点开步骤可查看工具参数、结果和错误详情。

## 不包含 / 部署边界

- DashScope `qwen-audio-3.1-asr-flash-streaming`、实时 WebSocket `/api-ws/v1/inference` 迁移以及 Live 会话状态汇总属于 Dashboard 后端，需单独构建、安装并重启 Dashboard 后才生效。
- Web 的语音草稿恢复、离线详情、错误边界、移动导航、聊天搜索/清空确认和子 Agent 状态展示属于前端，需重新构建并部署 Web 前端；安装 APK 本身不会更新这些页面或服务端协议。
- 子 Agent 完成消息投递、Workbench/bridge 任务跟踪和关闭留痕属于 Pi coding-agent 与扩展；MiniMax-M4 属于 Pi AI 模型目录。这些随运行时源码单独发布/安装，不打包进 APK。
- 未做真机麦克风、真实断网、设备端安装或 DashScope 延迟/准确率验收；本版本仍是使用既有固定 Debug 证书签名的预发布 APK。

## 验证

- `./gradlew :app:testDebugUnitTest :app:assembleDebug`（JDK 17、本机 Android SDK）。
- `python3 apps/dashboard/android/publish.py` 默认 dry-run，核验提交状态、版本、包名、固定证书、测试证据、产物时间与 SHA-256。
- 测试数量与产物摘要见同版本 `build-info.json`；`phoneEndToEndVerified` 为 `false`。
