# PiDash Android 5.111 (build 145)

悬浮语音按钮支持半透明显示与拖动定位，不再遮挡正文，并且会记住你放置的位置。

## 变更

- **空闲半透明**：空闲时悬浮语音按钮 alpha 约 0.62，不遮挡正文；连接、录音、转写时
  提高到 0.92，不可用时为 0.35。
- **可拖动定位**：空闲时按住按钮移动超过 12 dp 即可拖动；松手后位置按屏幕比例保存，
  下次进入仍在原处。旋转屏幕或弹出键盘时会按容器重新换算，不会越界。
- **重置位置**：设置页「单手语音」下，自定义过位置后会出现「重置位置」，点击回到当前
  左/右手对应的默认角。
- **录音手势不变**：录音中仍保持上滑锁定免提、左滑取消，不会误触拖动；点击开始/再点结束
  与按住说话均保持不变。

## 说明

验证来自 Robolectric 语音相关测试（VoiceHoldFabTest 21、VoiceHoldGestureTest 10、
VoiceFabPlacementTest 5、SingleHandVoiceFabPlacementTest 3、VoiceFeedbackTest 6、
SettingsPrefsTest 12、ComposerPillTest 19，共 76 项通过，0 失败 0 跳过），
**尚未在真机上验收**：旋转、IME 与屏幕尺寸变化下的实际观感、拖动阻尼及设置页重置按钮的
交互仍需设备确认。

APK 见附件，SHA-256 在 SHA256SUMS 中。
