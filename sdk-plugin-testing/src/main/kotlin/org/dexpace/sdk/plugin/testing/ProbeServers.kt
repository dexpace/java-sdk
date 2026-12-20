/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Pending-connection backlog of a probe server's listening socket. */
private const val BACKLOG: Int = 4

/** How long a probe blocks in one read while it watches for the client to disconnect. */
private const val READ_POLL_MS: Int = 50

/** How long [StalledSseProbeServer] waits for the client to disconnect. */
private const val SSE_DISCONNECT_WAIT_SECONDS: Long = 10L

/** Size of the body [WireCancelProbeServer] streams after its hold when `streamLateBody` is set. */
private const val LATE_BODY_BYTES: Int = 32 * 1024 * 1024

/** Size of each write of that body. */
private const val LATE_BODY_CHUNK_BYTES: Int = 64 * 1024

/**
 * Loopback HTTP/1.1 probe server for wire-level cancellation tests. It accepts one connection,
 * reads the request head, then holds the response headers for [headersHoldMs] while watching for
 * the client to disconnect, which sets [abortedBeforeHeaders].
 *
 * When the client stays connected through the hold, the server closes the connection without
 * responding, unless [streamLateBody] is set: then it streams a 32 MiB response, and
 * [bodyWriteFailed] records whether writing it failed, as it does once the client closes the
 * connection before reading it all.
 */
public class WireCancelProbeServer(
    private val headersHoldMs: Long,
    private val streamLateBody: Boolean = false,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress())
    private val arrived = CountDownLatch(1)
    private val done = CountDownLatch(1)

    /** Whether the client disconnected while the server held the response headers. */
    public val abortedBeforeHeaders: AtomicBoolean = AtomicBoolean(false)

    /** Whether writing the late response failed; only ever set when [streamLateBody] is set. */
    public val bodyWriteFailed: AtomicBoolean = AtomicBoolean(false)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    init {
        executor.execute { serve() }
    }

    /** Returns the URL of [path] on this server. */
    public fun url(path: String): URL = URL("http://127.0.0.1:${serverSocket.localPort}$path")

    /** Waits up to [timeoutMs] for the request head to arrive; returns whether it did. */
    public fun awaitRequestArrived(timeoutMs: Long): Boolean = arrived.await(timeoutMs, TimeUnit.MILLISECONDS)

    /** Waits up to [timeoutMs] for the server to finish the exchange; returns whether it did. */
    public fun awaitServerDone(timeoutMs: Long): Boolean = done.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun serve() {
        try {
            serverSocket.accept().use { socket -> handleConnection(socket) }
        } catch (_: IOException) {
            // Closed during teardown.
        } finally {
            done.countDown()
        }
    }

    private fun handleConnection(socket: Socket) {
        val input = socket.getInputStream()
        readRequestHead(input)
        arrived.countDown()
        if (watchForDisconnect(socket, input)) {
            abortedBeforeHeaders.set(true)
            return
        }
        if (streamLateBody) {
            writeLargeResponse(socket)
        }
    }

    private fun watchForDisconnect(
        socket: Socket,
        input: InputStream,
    ): Boolean {
        socket.soTimeout = READ_POLL_MS
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headersHoldMs)
        while (System.nanoTime() < deadline) {
            try {
                if (input.read() == -1) {
                    return true
                }
            } catch (_: SocketTimeoutException) {
                // Still holding headers.
            } catch (_: IOException) {
                return true
            }
        }
        return false
    }

    private fun writeLargeResponse(socket: Socket) {
        val out = socket.getOutputStream()
        val chunk = ByteArray(LATE_BODY_CHUNK_BYTES) { 'x'.code.toByte() }
        try {
            val headers =
                "HTTP/1.1 200 OK\r\nContent-Length: $LATE_BODY_BYTES\r\nConnection: close\r\n\r\n"
            out.write(headers.toByteArray(Charsets.US_ASCII))
            out.flush()
            var remaining = LATE_BODY_BYTES
            while (remaining > 0) {
                val toWrite = minOf(chunk.size, remaining)
                out.write(chunk, 0, toWrite)
                out.flush()
                remaining -= toWrite
            }
        } catch (_: IOException) {
            bodyWriteFailed.set(true)
        }
    }

    override fun close() {
        closeProbe(serverSocket, executor)
    }
}

/**
 * Loopback HTTP/1.1 probe server for server-sent-event cancellation tests. It accepts one
 * connection, answers with an event stream that sends one event, `data: first`, and then stalls,
 * waiting up to 10 seconds for the client to disconnect.
 */
public class StalledSseProbeServer : AutoCloseable {
    private val serverSocket = ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress())
    private val disconnected = CountDownLatch(1)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    init {
        executor.execute { serve() }
    }

    /** Returns the URL of [path] on this server. */
    public fun url(path: String): URL = URL("http://127.0.0.1:${serverSocket.localPort}$path")

    /** Waits up to [timeoutMs] for the client to disconnect; returns whether it did. */
    public fun awaitClientDisconnected(timeoutMs: Long): Boolean = disconnected.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun serve() {
        try {
            serverSocket.accept().use { socket ->
                val input = socket.getInputStream()
                readRequestHead(input)
                val out = socket.getOutputStream()
                val header =
                    "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write("data: first\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                socket.soTimeout = READ_POLL_MS
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SSE_DISCONNECT_WAIT_SECONDS)
                while (System.nanoTime() < deadline) {
                    try {
                        if (input.read() == -1) {
                            disconnected.countDown()
                            return
                        }
                    } catch (_: SocketTimeoutException) {
                        // Keep waiting for disconnect.
                    } catch (_: IOException) {
                        disconnected.countDown()
                        return
                    }
                }
            }
        } catch (_: IOException) {
            disconnected.countDown()
        }
    }

    override fun close() {
        closeProbe(serverSocket, executor)
    }
}

/**
 * Reads [input] up to and including the blank line that ends a request head, or to end of stream.
 * Each state counts the bytes of the CR LF CR LF terminator matched so far.
 */
@Suppress("MagicNumber")
private fun readRequestHead(input: InputStream) {
    var state = 0
    while (state < 4) {
        val b = input.read()
        if (b == -1) {
            return
        }
        state =
            when {
                (state == 0 || state == 2) && b == '\r'.code -> state + 1
                (state == 1 || state == 3) && b == '\n'.code -> state + 1
                b == '\r'.code -> 1
                else -> 0
            }
    }
}

private fun closeProbe(
    serverSocket: ServerSocket,
    executor: ExecutorService,
) {
    try {
        serverSocket.close()
    } catch (_: IOException) {
        // Ignore close failures on teardown.
    }
    executor.shutdownNow()
}
