package com.sam.pidash.data.voice

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.domain.model.VoiceInputState
import com.sam.pidash.domain.model.appendVoiceTranscript
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Stop/recovery regressions for [VoiceInputController]. The socket is a fake in-process listener,
 * the recorder is Robolectric's silent AudioRecord source, and the draft is the same append helper
 * the composer uses, so what ends up in the field is asserted end to end without a device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class VoiceInputControllerTest {
    private val drafts = CopyOnWriteArrayList<String>()
    private var draft = ""
    private var polishCalls = 0
    private var controller: VoiceInputController? = null

    private inner class FakeSocket : WebSocket {
        val sent = CopyOnWriteArrayList<String>()
        private var listener: WebSocketListener? = null
        private val closed = CountDownLatch(1)

        fun attach(listener: WebSocketListener) { this.listener = listener }

        fun emit(text: String) { listener?.onMessage(this, text) }

        fun fail(t: Throwable) { listener?.onFailure(this, t, null) }

        fun awaitClosed(): Boolean = closed.await(5, TimeUnit.SECONDS)

        override fun request() = throw UnsupportedOperationException("not used by the controller")
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean { sent += text; return true }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean { closed.countDown(); return true }
        override fun cancel() { closed.countDown() }
    }

    @Before fun silenceTheMicrophone() {
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            // Never returns audio: frames come from the fake socket. The short sleep keeps the
            // recorder's read loop from spinning.
            override fun readInByteArray(bytes: ByteArray, offset: Int, size: Int, isBlocking: Boolean): Int {
                Thread.sleep(2)
                return 0
            }
        })
    }

    @After fun releaseTheMicrophone() {
        controller?.close()
        ShadowAudioRecord.clearSource()
    }

    /** A controller already past the handshake, plus the socket that feeds it frames. */
    private fun listening(polish: suspend (String) -> String = { it }): Pair<VoiceInputController, FakeSocket> {
        val socket = FakeSocket()
        val input = VoiceInputController(
            openSocket = { listener -> socket.attach(listener); socket },
            onTranscript = { text ->
                draft = appendVoiceTranscript(draft, text)
                drafts += draft
            },
            polish = { raw -> polishCalls++; polish(raw) },
        )
        controller = input
        input.start()
        socket.emit("""{"type":"ready"}""")
        assertEquals(VoiceInputPhase.Listening, input.state.value.phase)
        return input to socket
    }

    private fun interim(text: String, stash: String) =
        """{"type":"conversation.item.input_audio_transcription.text","text":"$text","stash":"$stash"}"""

    private fun completed(transcript: String) =
        """{"type":"conversation.item.input_audio_transcription.completed","transcript":"$transcript"}"""

    /** The controller hands the transcript to the draft on the main looper, paused under test. */
    private fun drainMainThread() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitPhase(input: VoiceInputController, phase: VoiceInputPhase): VoiceInputState {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            drainMainThread()
            val snapshot = input.state.value
            if (snapshot.phase == phase) return snapshot
            Thread.sleep(10)
        }
        throw AssertionError("expected $phase but still ${input.state.value.phase}")
    }

    /** Waits for the expected commits, then stays silent long enough for a duplicate to show. */
    private fun awaitDrafts(expected: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && drafts.size < expected) {
            drainMainThread()
            Thread.sleep(10)
        }
        Thread.sleep(150)
        drainMainThread()
        assertEquals("draft commits", expected, drafts.size)
    }

    @Test fun connectingTimeoutReturnsToIdleWithAnErrorAndClosesTheSocket() {
        val socket = FakeSocket()
        val input = VoiceInputController(
            openSocket = { listener -> socket.attach(listener); socket },
            onTranscript = { drafts += it },
            connectTimeoutMs = 50L,
        )
        controller = input

        input.start()
        assertEquals(VoiceInputPhase.Connecting, input.state.value.phase)

        val idle = awaitPhase(input, VoiceInputPhase.Idle)
        assertEquals("语音识别连接超时，请重试", idle.error)
        assertTrue(socket.awaitClosed())
        assertTrue(drafts.isEmpty())
    }

    @Test fun cancellingConnectingClosesTheSocketAndAllowsAnImmediateRestart() {
        val first = FakeSocket()
        val second = FakeSocket()
        val sockets = ArrayDeque(listOf(first, second))
        val input = VoiceInputController(
            openSocket = { listener -> sockets.removeFirst().also { it.attach(listener) } },
            onTranscript = { drafts += it },
            connectTimeoutMs = 5_000L,
        )
        controller = input

        input.start()
        input.cancel()
        assertEquals(VoiceInputState(), input.state.value)
        assertTrue(first.awaitClosed())

        input.start()
        second.emit("""{"type":"ready"}""")
        assertEquals(VoiceInputPhase.Listening, input.state.value.phase)
        assertTrue("ready cancels the connection timeout", first.awaitClosed())
    }

    @Test fun readyBeforeTheConnectionDeadlineKeepsTheRecordingAlive() {
        val socket = FakeSocket()
        val input = VoiceInputController(
            openSocket = { listener -> socket.attach(listener); socket },
            onTranscript = { drafts += it },
            connectTimeoutMs = 100L,
        )
        controller = input
        input.start()
        socket.emit("""{"type":"ready"}""")

        Thread.sleep(200)
        drainMainThread()
        assertEquals(VoiceInputPhase.Listening, input.state.value.phase)
        assertNull(input.state.value.error)
    }

    @Test fun stoppingWithOnlyProvisionalWordsKeepsThemVisibleAndCommitsThemOnce() {
        val (input, socket) = listening()
        socket.emit(interim("帮我看下", "登录"))
        input.stop()

        // The preview must survive the tap: losing it is the reported "words vanish on stop".
        assertEquals("帮我看下登录", awaitPhase(input, VoiceInputPhase.Transcribing).interim)

        // A stop can end the session without any completed frame; the tail is still recovered.
        socket.emit(completed(""))
        socket.emit("""{"type":"finished"}""")

        awaitDrafts(1)
        assertEquals("帮我看下登录", drafts.single())
        assertEquals("", awaitPhase(input, VoiceInputPhase.Idle).interim)
        assertEquals(1, polishCalls)
    }

    @Test fun finalSegmentSupersedesTheProvisionalPreviewOfTheSameWords() {
        val (input, socket) = listening(polish = { raw -> "润色:$raw" })
        socket.emit(interim("帮我 check 这个", " API"))
        input.stop()
        assertEquals("帮我 check 这个 API", awaitPhase(input, VoiceInputPhase.Transcribing).interim)

        socket.emit(completed("帮我 check 这个 API"))
        // Final for the same segment replaces the tail instead of appending to it.
        assertEquals("帮我 check 这个 API", awaitPhase(input, VoiceInputPhase.Transcribing).interim)
        socket.emit("""{"type":"finished"}""")

        awaitDrafts(1)
        assertEquals("润色:帮我 check 这个 API", drafts.single())
    }

    @Test fun failureWhileTranscribingPreservesTheLastWordsExactlyOnce() {
        val (input, socket) = listening()
        socket.emit(interim("第二段", "还没说完"))
        input.stop()
        awaitPhase(input, VoiceInputPhase.Transcribing)

        socket.fail(IOException("boom"))

        awaitDrafts(1)
        assertEquals("第二段还没说完", drafts.single())
        val idle = awaitPhase(input, VoiceInputPhase.Idle)
        // A transport failure has no user-facing diagnosis of its own, so the raw socket message is
        // surfaced rather than hidden behind a generic string.
        assertEquals("boom", idle.error)
        assertEquals("", idle.interim)
        assertEquals(0, polishCalls)

        // A late frame after the failure must not append the same words again.
        socket.emit(completed("第二段还没说完"))
        Thread.sleep(200)
        drainMainThread()
        assertEquals(1, drafts.size)
    }

    @Test fun aVisibleTailSurvivesFinishAfterAnEarlierConfirmedSegment() {
        val (input, socket) = listening()
        socket.emit(interim("开场", ""))
        socket.emit(completed("开场白"))
        socket.emit(interim("下一", "段"))
        input.stop()
        assertEquals("开场白 下一段", awaitPhase(input, VoiceInputPhase.Transcribing).interim)

        // The provider ends without confirming the tail; the confirmed segment must not suppress it.
        socket.emit("""{"type":"finished"}""")

        awaitDrafts(1)
        assertEquals("开场白 下一段", drafts.single())
    }

    @Test fun confirmedSegmentsAndAVisibleTailBothSurviveAFailure() {
        val (input, socket) = listening()
        socket.emit(interim("开场", ""))
        socket.emit(completed("开场白"))
        socket.emit(interim("下一", "段"))
        input.stop()
        assertEquals("开场白 下一段", awaitPhase(input, VoiceInputPhase.Transcribing).interim)

        socket.fail(IOException("boom"))

        awaitDrafts(1)
        // The confirmed segment and the tail the user could still see both survive; the tail is
        // an unfinished revision, not a duplicate of the confirmed words.
        assertEquals("开场白 下一段", drafts.single())
    }

    @Test fun anExistingTypedDraftIsAppendedToAndNeverOverwritten() {
        draft = "先看 README"
        val (input, socket) = listening()
        socket.emit(interim("再看日志", ""))
        input.stop()
        socket.emit("""{"type":"finished"}""")

        awaitDrafts(1)
        assertEquals("先看 README 再看日志", drafts.single())
        assertNull(input.state.value.error)
    }

    @Test fun cancelDiscardsThePreviewWithoutTouchingTheDraft() {
        draft = "已有草稿"
        val (input, socket) = listening()
        socket.emit(interim("不要这笔", ""))
        input.stop()
        awaitPhase(input, VoiceInputPhase.Transcribing)

        input.cancel()

        Thread.sleep(200)
        drainMainThread()
        assertTrue("cancel must not commit anything", drafts.isEmpty())
        assertEquals(VoiceInputState(), input.state.value)
        assertTrue(socket.awaitClosed())
    }
}