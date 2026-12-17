package com.sam.pidash.domain.model

import org.junit.Assert.*
import org.junit.Test

class WholeMessageTextTest {
    private fun item(text: String = "", role: String = "assistant", thinkingCount: Int = 0) =
        LiveTimelineItem("id", role, text, thinkingCount = thinkingCount)

    @Test fun plainBodyRemainsExactIncludingWhitespaceAndMarkdown() {
        val raw = "  **正文**\n\t尾部  "
        assertEquals(raw, wholeMessageText(item(raw)))
    }
    @Test fun thinkingCountsAreNotExportedAsProse() {
        assertEquals(" 正文  ", wholeMessageText(item(" 正文  ", thinkingCount = 2)))
    }
    @Test fun activityPreservesChronologyAndAllRepliesWithoutThinking() {
        val items = listOf(item("请求", "user"), item(thinkingCount = 1),
            item("中间回复"), item(thinkingCount = 1),
            item("  输出\n尾行 ", "tool").copy(toolName = "bash", toolArgs = "{\"command\":\"pwd\"}"),
            item("最终回复"))
        assertEquals("【用户请求】\n请求\n\n【助手消息】\n中间回复\n\n" +
            "【工具：bash】\n\n状态：done\n\n【参数】\n{\"command\":\"pwd\"}\n\n【输出】\n  输出\n尾行 \n\n" +
            "【助手消息】\n最终回复", wholeActivityText(items))
    }
    @Test fun completionRecordsAreNeverExportedAsRawMessageText() {
        val completion = item("原始完成正文", "completion").copy(
            completion = LiveWorkCompletion("work-a", "agent", "completed", output = "原始完成正文"),
        )
        assertEquals("", wholeMessageText(completion))
        assertEquals("【用户请求】\n请求\n\n【助手消息】\n回复", wholeActivityText(listOf(
            item("请求", "user"), completion, item("回复"),
        )))
    }
    @Test fun hugeParametersAndHiddenTailAreNotTruncated() {
        val args = "x".repeat(70000) + "TAIL"
        val text = wholeMessageText(item("output", "tool").copy(toolArgs = args, toolName = "write"))
        assertTrue(text.contains(args)); assertTrue(text.endsWith("output"))
    }
    @Test fun imagesAreHonestPlaceholdersWithoutBinaryData() {
        val raw = wholeMessageText(item().copy(images = listOf(LiveImage("image/png", "DO_NOT_EXPORT_IMAGE_BYTES"))))
        assertEquals("[包含 1 张图片，图片本体未复制]", raw)
        assertFalse(raw.contains("DO_NOT_EXPORT_IMAGE_BYTES"))
    }
    @Test fun emptyEntriesDoNotProduceEmptyRoleHeadings() {
        assertEquals("", wholeActivityText(emptyList()))
        assertEquals("", wholeActivityText(listOf(item(), item(thinkingCount = 1))))
    }
    @Test fun failedAndRunningToolsNeverBecomeSuccessful() {
        val failed = wholeMessageText(item("原始错误", "tool").copy(toolName = "bash", isError = true))
        assertTrue(failed.contains("状态：失败")); assertTrue(failed.contains("原始错误"))
        val running = wholeMessageText(item(role = "tool").copy(toolName = "bash", status = "running"))
        assertTrue(running.contains("状态：running")); assertFalse(running.contains("done"))
    }
    @Test fun unknownRolesDoNotBecomeAssistantReplies() {
        assertEquals("【记录：system】\n提示", wholeActivityText(listOf(item("提示", "system"))))
    }
}
