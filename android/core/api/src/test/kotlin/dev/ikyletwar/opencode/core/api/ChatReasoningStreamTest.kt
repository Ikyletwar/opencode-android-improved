package dev.ikyletwar.opencode.core.api

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reasoning arrives as its own stream, separate from text.
 *
 * The block is only worth showing if the start/delta/end sequence lands in state
 * with the same rules as text: deltas accumulate, the final text wins, and the
 * "still writing" flag clears exactly when the engine says it has ended.
 */
class ChatReasoningStreamTest {

    private fun event(type: String, data: String) = """data: {"type":"$type","data":$data}""" + "\n\n"

    @Test
    fun `reasoning accumulates, then the final text wins and streaming clears`() {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val listener = Thread {
            while (true) {
                val connection = try { socket.accept() } catch (e: IOException) { break }
                connection.use {
                    val requestLine = runCatching { it.getInputStream().bufferedReader().readLine() }
                        .getOrNull().orEmpty()
                    if ("/api/event" in requestLine) {
                        val out = it.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/event-stream\r\n" +
                                    "Transfer-Encoding: chunked\r\n\r\n"
                                ).encodeToByteArray(),
                        )
                        // Started and the first delta: the block must be open here.
                        writeChunk(
                            out,
                            event(
                                "session.reasoning.started",
                                """{"sessionID":"s1","assistantMessageID":"a1"}""",
                            ) + event(
                                "session.reasoning.delta",
                                """{"sessionID":"s1","assistantMessageID":"a1","delta":"Let me "}""",
                            ),
                        )
                        out.flush()
                        // A pause the test can observe: it proves the flag was set mid-stream.
                        Thread.sleep(700)
                        writeChunk(
                            out,
                            event(
                                "session.reasoning.delta",
                                """{"sessionID":"s1","assistantMessageID":"a1","delta":"look."}""",
                            ) + event(
                                // The end carries the authoritative block and clears the flag.
                                "session.reasoning.ended",
                                """{"sessionID":"s1","assistantMessageID":"a1",""" +
                                    """"text":"Let me look at the file."}""",
                            ),
                        )
                        out.flush()
                        // Hold the connection so a reconnect does not resync and wipe state.
                        Thread.sleep(10_000)
                    } else {
                        val body = """{"data":[]}"""
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        it.getOutputStream().write(response.encodeToByteArray())
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        val scope = CoroutineScope(Job() + Dispatchers.IO)
        try {
            val client = EngineClient("http://127.0.0.1:${socket.localPort}", "Basic dXNlcjp4")
            val repository = ChatRepository(SessionApi(client), EventStream(client), scope)
            repository.open("s1")

            runBlocking {
                // While it streams: text is partial and the message is marked live.
                var live: ChatState? = null
                withTimeoutOrNull(5_000) {
                    while (live == null) {
                        val state = repository.state.value
                        if ("a1" in state.reasoningStreaming) live = state else delay(10)
                    }
                }
                assertEquals("Let me ", live?.reasoning?.get("a1"))
                assertTrue(live?.reasoningStreaming?.contains("a1") == true)

                // When it ends: the engine's text replaces the deltas, flag gone.
                var done: ChatState? = null
                withTimeoutOrNull(5_000) {
                    while (done == null) {
                        val state = repository.state.value
                        if ("a1" !in state.reasoningStreaming && state.reasoning["a1"]?.isNotBlank() == true) {
                            done = state
                        } else {
                            delay(10)
                        }
                    }
                }
                assertEquals("Let me look at the file.", done?.reasoning?.get("a1"))
                assertFalse(done?.reasoningStreaming?.contains("a1") == true)
            }
        } finally {
            scope.cancel()
            runCatching { socket.close() }
            listener.interrupt()
        }
    }

    /** One HTTP/1.1 chunk: length, the data, then its terminator. */
    private fun writeChunk(out: java.io.OutputStream, text: String) {
        val bytes = text.encodeToByteArray()
        out.write("${bytes.size.toString(16)}\r\n".encodeToByteArray())
        out.write(bytes)
        out.write("\r\n".encodeToByteArray())
    }
}
