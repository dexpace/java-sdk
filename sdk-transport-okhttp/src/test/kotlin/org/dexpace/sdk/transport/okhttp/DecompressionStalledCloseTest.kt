/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.junit.jupiter.api.Timeout
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies that closing a half-stalled gzip response from another thread over real [OkHttpTransport]
 * returns promptly, wakes the blocked reader without a [NullPointerException], and drops the server
 * connection cleanly well below the transport's read timeout.
 */
@Timeout(30)
class DecompressionStalledCloseTest {
    @Test
    fun `closing a half-stalled gzip body from another thread wakes OkHttp reader promptly and closes server stream`() {
        val prefix = "hello-prefix"
        val rng = java.util.Random(42)
        val fullPayload = prefix + CharArray(40_000) { 'a' + rng.nextInt(26) }.concatToString()
        val fullGzip = gzipBytes(fullPayload.toByteArray(StandardCharsets.UTF_8))
        val firstHalf = fullGzip.copyOf(fullGzip.size / 2)
        val serverSawEof = CountDownLatch(1)
        val receivedAcceptEncoding = AtomicReference<String?>()
        val serverRelease = CountDownLatch(1)
        val serverSocket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val serverThread =
            startStalledGzipServer(
                serverSocket = serverSocket,
                firstChunk = firstHalf,
                receivedAcceptEncoding = receivedAcceptEncoding,
                serverSawEof = serverSawEof,
                serverRelease = serverRelease,
            )

        val transport = OkHttpTransport.builder().readTimeout(Duration.ofSeconds(10)).build()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(Decompression.INSTANCE)
                    .build()
            val response = pipeline.send(Request.get("http://127.0.0.1:${serverSocket.localPort}/stalled"))
            val readerHasPrefix = CountDownLatch(1)
            val readerDone = CountDownLatch(1)
            val readerError = AtomicReference<Throwable?>()
            val readerCompletedNormally = AtomicBoolean(false)
            val reader =
                startStalledReader(
                    response = response,
                    prefix = prefix,
                    readerHasPrefix = readerHasPrefix,
                    readerDone = readerDone,
                    readerError = readerError,
                    readerCompletedNormally = readerCompletedNormally,
                )
            assertTrue(readerHasPrefix.await(5, TimeUnit.SECONDS), "reader must receive initial decoded prefix")
            waitUntilReaderBlocksInBody(reader)

            val startNanos = System.nanoTime()
            response.close()
            val closeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            assertTrue(closeMillis < 3_000L, "cross-thread close must return promptly, took ${closeMillis}ms")
            assertTrue(readerDone.await(3, TimeUnit.SECONDS), "blocked reader must wake well before 10s readTimeout")
            reader.join(3_000)

            assertFalse(readerCompletedNormally.get(), "reader must fail after cross-thread close")
            assertNotNull(readerError.get(), "reader must observe an abort failure")
            assertFalse(readerError.get() is NullPointerException, "reader must not throw NPE: ${readerError.get()}")
            assertEquals("gzip, deflate", receivedAcceptEncoding.get())
            assertTrue(serverSawEof.await(3, TimeUnit.SECONDS), "server must observe client disconnect")
        } finally {
            serverRelease.countDown()
            runCatching { serverSocket.close() }
            serverThread.join(3_000)
            transport.close()
        }
    }

    private fun startStalledReader(
        response: org.dexpace.sdk.core.http.response.Response,
        prefix: String,
        readerHasPrefix: CountDownLatch,
        readerDone: CountDownLatch,
        readerError: AtomicReference<Throwable?>,
        readerCompletedNormally: AtomicBoolean,
    ): Thread =
        Thread {
            try {
                val src = response.body.source()
                val got = src.readByteArray(prefix.length.toLong()).toString(StandardCharsets.UTF_8)
                assertEquals(prefix, got)
                readerHasPrefix.countDown()
                src.readByteArray()
                readerCompletedNormally.set(true)
            } catch (t: Throwable) {
                readerError.set(t)
            } finally {
                readerDone.countDown()
            }
        }.apply { start() }

    private fun startStalledGzipServer(
        serverSocket: ServerSocket,
        firstChunk: ByteArray,
        receivedAcceptEncoding: AtomicReference<String?>,
        serverSawEof: CountDownLatch,
        serverRelease: CountDownLatch,
    ): Thread =
        Thread {
            runCatching {
                serverSocket.accept().use { socket ->
                    serveHalfStalledGzip(socket, firstChunk, receivedAcceptEncoding, serverSawEof, serverRelease)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

    private fun serveHalfStalledGzip(
        socket: Socket,
        firstChunk: ByteArray,
        receivedAcceptEncoding: AtomicReference<String?>,
        serverSawEof: CountDownLatch,
        serverRelease: CountDownLatch,
    ) {
        socket.soTimeout = 5_000
        val input = socket.getInputStream().bufferedReader(StandardCharsets.ISO_8859_1)
        var line = input.readLine()
        while (!line.isNullOrEmpty()) {
            if (line.startsWith("Accept-Encoding:", ignoreCase = true)) {
                receivedAcceptEncoding.set(line.substringAfter(':').trim())
            }
            line = input.readLine()
        }
        val out = socket.getOutputStream()
        val head =
            "HTTP/1.1 200 OK\r\n" +
                "Content-Encoding: gzip\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n"
        out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        out.write("${Integer.toHexString(firstChunk.size)}\r\n".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(firstChunk)
        out.write("\r\n".toByteArray(StandardCharsets.ISO_8859_1))
        out.flush()
        // Wait for the client to drop the socket (EOF or IOException on read) instead of sending final chunk.
        try {
            if (socket.getInputStream().read() == -1) {
                serverSawEof.countDown()
            }
        } catch (_: Throwable) {
            serverSawEof.countDown()
        }
        serverRelease.await(5, TimeUnit.SECONDS)
    }

    private fun waitUntilReaderBlocksInBody(reader: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (System.nanoTime() < deadline) {
            if (reader.stackTrace.any { it.className.contains("StreamedResponseBody") }) {
                Thread.sleep(30)
                return
            }
            Thread.sleep(5)
        }
    }

    private fun gzipBytes(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }
}
