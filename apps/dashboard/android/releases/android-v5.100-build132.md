# PiDash Android 5.100 (build 132)

修复 Markdown 段落中行内 KaTeX 公式与相邻文字上下错位的问题。渲染器测量公式在 WebView 中的实际基线，Compose 按正文基线放置公式位图，并为较高的分式、上下标预留行高，避免裁切或挤入相邻行。

## 验证

- Android 15（API 35）模拟器 `finnote_api35` 上，两项基线测试分别在默认字号和 2 倍字体缩放下，检查中英文混排段落中五种公式的实际像素位置；真实 WebView 的行内与独立公式位图回归测试也已通过。
- 935 项 JVM 单测、3 项 instrumentation 测试均通过，无失败、错误或跳过。
- 本版为 Debug 预发布版，尚未验证实体手机；模拟器结果不代表其他设备或 WebView 版本。
