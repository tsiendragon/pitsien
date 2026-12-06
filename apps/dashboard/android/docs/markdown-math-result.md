# Markdown 数学公式（未提交、未发布）

起点是真实截图：模型输出标准 LaTeX 行间公式，App 显示成

```
[ H = \sum_{i<j}(1+\epsilon_{ij}), ... ]      ← 实际
[ Hepsilon=Jsumi<jj1+epsilonijj,... ]        ← 屏幕上
```

## 两个独立缺陷（都已修）

1. **反斜杠被当转义吃掉**（根因，与公式无关也伤路径）。`MarkdownParser.inline` 原来对任意字符都
   执行 `\x → x`，于是 `\[`→`[`、`\sum`→`sum`、`\frac`→`frac`。现在只对真正的 Markdown 可
   转义字符转义，其余保留反斜杠。
2. **定界符不全**。现在支持四种：行内 `$…$`、`\(…\)`；块级 `$$…$$`、`\[…\]`（可跨行）。

## 实现

- `MdInline.Math(tex, display)`、`MdBlock.MathBlock(tex)`；`parseSpans` 的块边界仍可按
  `lines.subList` 回放同一块。
- 保守边界：`$` 紧邻数字（"价格 $5 和 $6"）不算公式；未配对按字面；代码块与内联 code 内不解析。
- 渲染：离屏 WebView + 本地 `assets/katex`（0.16.22，MIT，含 LICENSE）。JS 开，file/content/DOM
  storage 关，只允许 `file:///android_asset/katex/`，无网络请求，用完 `destroy`。
- 行内用 `InlineTextContent` 占位，与文字同基线；块级单独成行，放得下居中、放不下左对齐并横向拖动。
- 相同 `(tex, 字号, 主题)` 只排版一次（LRU 128），滚动命中缓存。
- KaTeX 抛错、或 WebView 未执行 JS 时回退显示原始 tex（等宽、单行、可横向滚动），不崩溃、不留空白。

## 验证（`--rerun-tasks` fresh run）

| 检查 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest` | **888 tests / 0 failures / 0 errors / 0 skipped** |
| `:app:assembleDebug` | 成功，APK 16.97 MB，内含 23 个 `assets/katex` 条目 |
| 真实公式断言 | 解析后保留 `\sum_{i<j}`、`\epsilon_{ij}`、`\frac`，且不含 `Hepsilon` |

测试覆盖：四种定界符、跨行块级、`\$`、代码内不解析、金额不误判、未配对按字面、反斜杠保留、
行内与文字同段、块级放得下居中/放不下左对齐、失败回退、同公式只排版一次、2.0 字号放大不裁切。

## 真机待验（Robolectric 无法替代）

Robolectric 的 WebView 不执行 JS，所以测试里注入假排版器验证布局/缓存/回退；**KaTeX 实际字形、
光栅化清晰度、WebView 启动开销必须真机确认**。截图 `markdown-math*.png` 在当前环境显示的是回退
样式（原始 tex），这是该环境的真实表现，不是渲染成功的样子。

另外确认：200% 系统字号下公式是否跟正文同比放大、暗色下颜色是否跟随 `onSurface`、长公式拖动是否
顺滑。

## 复现

```bash
cd apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
rm -rf app/build/test-results/testDebugUnitTest
./gradlew --offline :app:testDebugUnitTest --rerun-tasks
./gradlew --offline :app:assembleDebug
```

未改版本、未提交、未发布。线上仍是 5.95/build126。