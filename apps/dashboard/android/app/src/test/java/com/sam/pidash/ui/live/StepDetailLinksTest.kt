package com.sam.pidash.ui.live

import com.sam.pidash.domain.model.FileLinkPath
import com.sam.pidash.domain.model.LiveTimelineItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The link rules of one tool step, as pure data (no Compose, no server).
 *
 * What this file protects:
 * - a path argument (`path` / `file_path`) is a link, and so is any absolute path or `http(s)`
 *   URL the arguments or the output literally contain;
 * - a bare file name (`report.html`) is not: nothing there says which file on which disk;
 * - ordinary log lines produce no link at all, so the dialog can never look like a wall of fake
 *   blue text;
 * - a relative path still resolves through the existing `FileLinkPath`, i.e. `docs/mock.html`
 *   reaches the HTML preview the same way a Markdown link does;
 * - an omitted (compact) body is not guessed at.
 */
class StepDetailLinksTest {

    private fun step(
        tool: String,
        args: String?,
        output: String,
        argsOmitted: Boolean = false,
        outputOmitted: Boolean = false,
    ) = LiveTimelineItem(
        "s1", "tool", output, toolName = tool, toolCallId = "call-1", toolArgs = args,
        toolArgsOmitted = argsOmitted, toolOutputOmitted = outputOmitted,
    )

    private fun files(links: List<StepDetailLink>) = links.filterNot { it.url }.map { it.target }
    private fun urls(links: List<StepDetailLink>) = links.filter { it.url }.map { it.target }

    /* --------------------------------------------------- decided link places */

    @Test
    fun pathArgumentIsTheFirstFileLink() {
        val links = stepDetailLinks(step("read", """{"path":"docs/mock/index.html"}""", ""))
        assertEquals(listOf("docs/mock/index.html"), files(links))
        assertEquals("docs/mock/index.html", links.first().label)
        assertFalse(links.first().url)
    }

    @Test
    fun filePathAliasAndHomePathsAreAccepted() {
        assertEquals(
            listOf("/home/me/project/mock/index.html"),
            files(stepDetailLinks(step("write", """{"file_path":"/home/me/project/mock/index.html"}""", ""))),
        )
        assertEquals(
            listOf("~/notes/todo.md"),
            files(stepDetailLinks(step("read", """{"filePath":"~/notes/todo.md"}""", ""))),
        )
    }

    @Test
    fun absolutePathsInOutputBecomeLinks() {
        val links = stepDetailLinks(
            step("bash", """{"command":"ls -R src"}""", "app.html\n/tmp/report.pdf\n"),
        )
        assertTrue(files(links).contains("/tmp/report.pdf"))
        // A bare name printed by `ls` is not a link: nothing says where that file lives.
        assertFalse(files(links).any { it == "app.html" })
    }

    @Test
    fun relativePathWithDirectoryResolvesLikeAMarkdownLink() {
        val links = stepDetailLinks(step("bash", """{"command":"open docs/foo.html"}""", "wrote docs/foo.html"))
        assertEquals(listOf("docs/foo.html"), files(links))
        // The path parser keeps it relative; the screen's existing resolver owns the cwd rule.
        assertEquals("/work/docs/foo.html", FileLinkPath.resolve(files(links).single(), "/work"))
    }

    @Test
    fun httpLinksInOutputAreOfferedWithTheUrlFlag() {
        val links = stepDetailLinks(
            step("bash", """{"command":"curl -s localhost"}""", "见 https://example.test/mock/report.html 。"),
        )
        assertEquals(listOf("https://example.test/mock/report.html"), urls(links))
        // The URL is not also offered as a file path.
        assertTrue(files(links).none { it.contains("example.test") })
    }

    @Test
    fun duplicateTargetsAreListedOnceAndOutputOrderIsKept() {
        val links = stepDetailLinks(
            step(
                "bash",
                """{"path":"/a/b.html","command":"open /a/b.html"}""",
                "/a/b.html\n/c/d.md\nhttps://x.test/1\nhttps://x.test/1",
            ),
        )
        assertEquals(listOf("/a/b.html", "/c/d.md"), files(links))
        assertEquals(listOf("https://x.test/1"), urls(links))
    }

    /* ------------------------------------------------------------- no fakes */

    @Test
    fun ordinaryLogLinesProduceNoLinks() {
        val output = """
            added 421 packages in 12s
            PASS app.test.ts
            3 passing (0.4s)
            version 1.2.3
            done
        """.trimIndent()
        val links = stepDetailLinks(step("bash", """{"command":"npm ci"}""", output))
        assertEquals(emptyList<StepDetailLink>(), links)
    }

    @Test
    fun bareFileNamesAndVersionsAreNotLinks() {
        assertTrue(pathsInText("report.html notes.md todo.txt").isEmpty())
        assertTrue(pathsInText("version 1.2.3 / 2024/03.15").isEmpty())
        // Even with a leading dot, a section-relative name needs a directory to be unambiguous.
        assertTrue(pathsInText("./report.html").singleOrNull() == "./report.html")
    }

    @Test
    fun compactOmittedBodiesAreNotGuessedAt() {
        val links = stepDetailLinks(
            step("read", """{"path":"docs/a.html"}""", "/tmp/b.html", argsOmitted = true, outputOmitted = true),
        )
        assertEquals(emptyList<StepDetailLink>(), links)
        assertNull(toolPathArgument(step("read", """{"path":"/tmp/a"}""", "", argsOmitted = true)))
    }

    @Test
    fun commandOnlyStepsHaveNoPathArgument() {
        assertNull(toolPathArgument(step("bash", """{"command":"npm test"}""", "")))
        assertNull(toolPathArgument(step("bash", null, "")))
    }

    @Test
    fun sectionsAreBounded() {
        val many = (1..40).joinToString("\n") { "/tmp/file$it.html" }
        assertEquals(8, pathsInText(many).size)
        assertEquals(0, pathsInText(many, limit = 0).size)
        assertEquals(3, urlsInText((1..40).joinToString(" ") { "https://e.test/$it" }, limit = 3).size)
    }
}