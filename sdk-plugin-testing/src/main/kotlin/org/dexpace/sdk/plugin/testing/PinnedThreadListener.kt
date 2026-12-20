/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.junit.platform.launcher.LauncherSession
import org.junit.platform.launcher.LauncherSessionListener
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.lang.reflect.Method
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * JUnit Platform [LauncherSessionListener] that captures `System.out` across the test JVM when
 * `-Djdk.tracePinnedThreads` is set (JDK 21 `testOnJdk21` tasks) and fails the session if any
 * virtual thread pins inside SDK or plugin code (SD-76, SD-78, §10.2).
 *
 * Registered via `META-INF/services/org.junit.platform.launcher.LauncherSessionListener`.
 * When `jdk.tracePinnedThreads` is unset (e.g., on JDK 8 test tasks), this listener is a no-op
 * and leaves `System.out` untouched. JDK 24 removed the property with JEP 491, so a later JDK
 * ignores it and prints no trace for this listener to fail on: the tasks that rely on it must keep
 * a JDK 21 launcher.
 *
 * Traces whose stack names the kit's intentional known-bad pinning sample are still recorded for
 * the self-test to assert, but do not fail the outer launcher session.
 */
public class PinnedThreadListener : LauncherSessionListener {
    override fun launcherSessionOpened(session: LauncherSession) {
        if (PinnedThreadCapture.isTracingEnabled()) {
            PinnedThreadCapture.install()
        }
    }

    override fun launcherSessionClosed(session: LauncherSession) {
        if (!PinnedThreadCapture.isInstalled()) {
            return
        }
        val unexpected = PinnedThreadCapture.uninstallAndCollectUnexpected()
        if (unexpected.isNotEmpty()) {
            throw AssertionError(
                "Detected ${unexpected.size} virtual-thread pinning trace(s) during test session:\n\n" +
                    unexpected.joinToString("\n\n"),
            )
        }
    }
}

/**
 * Process-wide capture of JDK 21 `-Djdk.tracePinnedThreads=full` traces printed to `System.out`.
 *
 * Replaces `System.out` with a [PrintStream] over a [TeeOutputStream], which copies what is printed
 * to the original stream and records each line in the order printed, a virtual thread's copy made on
 * the tee's own platform thread, so a pinned thread printing its trace never waits on the original
 * stream (see [TeeOutputStream]). Uses
 * [ReentrantLock], never `synchronized`.
 */
internal object PinnedThreadCapture {
    const val TRACE_PROPERTY: String = "jdk.tracePinnedThreads"
    const val KNOWN_BAD_PINNING_CLASS: String = "org.dexpace.sdk.plugin.testing.KnownBadPinningPlugin"

    private val lock = ReentrantLock()
    private var installDepth = 0
    private var originalOut: PrintStream? = null
    private var installedOut: PrintStream? = null
    private var teeStream: TeeOutputStream? = null
    private val buffer = PinnedThreadTraceBuffer(KNOWN_BAD_PINNING_CLASS)

    fun isTracingEnabled(): Boolean = !System.getProperty(TRACE_PROPERTY).isNullOrBlank()

    fun isInstalled(): Boolean = lock.withLock { installDepth > 0 }

    fun install() {
        lock.withLock {
            if (installDepth == 0) {
                val orig = System.out
                val tee = TeeOutputStream(orig, ::recordLine)
                // Exactly PrintStream, not a subclass: JDK 21's pinned-thread printer writes only to a
                // stream guarded by the JDK's internal lock, which it tries without waiting.
                val wrapped = PrintStream(tee, true, StandardCharsets.UTF_8.name())
                originalOut = orig
                installedOut = wrapped
                teeStream = tee
                System.setOut(wrapped)
            }
            installDepth += 1
        }
    }

    fun uninstallAndCollectUnexpected(): List<String> {
        var wrapped: PrintStream? = null
        var tee: TeeOutputStream? = null
        val shouldCollect =
            lock.withLock {
                if (installDepth <= 0) {
                    false
                } else {
                    installDepth -= 1
                    if (installDepth > 0) {
                        false
                    } else {
                        val orig = originalOut
                        wrapped = installedOut
                        tee = teeStream
                        originalOut = null
                        installedOut = null
                        teeStream = null
                        if (orig != null) {
                            System.setOut(orig)
                        }
                        true
                    }
                }
            }
        if (!shouldCollect) {
            return emptyList()
        }
        wrapped?.flush()
        tee?.stop()
        return lock.withLock { buffer.flushAndCollectUnexpected() }
    }

    fun recordLine(line: String) {
        lock.withLock { buffer.recordLine(line) }
    }

    fun tracesContaining(marker: String): List<String> {
        flushStreams()
        return lock.withLock { buffer.tracesContaining(marker) }
    }

    fun unexpectedTraceCount(): Int {
        flushStreams()
        return lock.withLock { buffer.unexpectedTraceCount() }
    }

    fun unexpectedTracesSince(startIndex: Int): List<String> {
        flushStreams()
        return lock.withLock { buffer.unexpectedTracesSince(startIndex) }
    }

    private fun flushStreams() {
        val tee = lock.withLock { teeStream }
        System.out.flush()
        tee?.drain()
    }

    internal fun isTraceHeader(line: String): Boolean = PinnedThreadTraceBuffer.isTraceHeader(line)
}

internal class PinnedThreadTraceBuffer(
    private val knownBadClass: String,
) {
    private val activeTrace = StringBuilder()
    private var capturingTrace = false
    private val allTraces: MutableList<String> = ArrayList()
    private val unexpectedTraces: MutableList<String> = ArrayList()

    fun recordLine(line: String) {
        if (isTraceHeader(line)) {
            flushPendingTrace()
            capturingTrace = true
            activeTrace.append(line)
        } else if (capturingTrace) {
            if (isTraceFrame(line)) {
                activeTrace.append('\n').append(line)
            } else {
                flushPendingTrace()
            }
        }
    }

    fun flushAndCollectUnexpected(): List<String> {
        flushPendingTrace()
        return unexpectedTraces.toList()
    }

    fun tracesContaining(marker: String): List<String> {
        flushPendingTrace()
        return allTraces.filter { it.contains(marker) }
    }

    fun unexpectedTraceCount(): Int {
        flushPendingTrace()
        return unexpectedTraces.size
    }

    fun unexpectedTracesSince(startIndex: Int): List<String> {
        flushPendingTrace()
        return if (startIndex >= unexpectedTraces.size) {
            emptyList()
        } else {
            unexpectedTraces.subList(startIndex, unexpectedTraces.size).toList()
        }
    }

    private fun flushPendingTrace() {
        if (!capturingTrace) {
            return
        }
        val completed = activeTrace.toString()
        activeTrace.setLength(0)
        capturingTrace = false
        if (completed.isEmpty()) {
            return
        }
        allTraces.add(completed)
        if (!completed.contains(knownBadClass)) {
            unexpectedTraces.add(completed)
        }
    }

    companion object {
        fun isTraceHeader(line: String): Boolean {
            val startsWithThread = line.startsWith("VirtualThread[#") || line.startsWith("Thread[#")
            return startsWithThread && line.contains("reason:")
        }

        private fun isTraceFrame(line: String): Boolean =
            line.startsWith("    ") || line.startsWith("\t") || line.contains("<== monitors:")
    }
}

/**
 * Copies every write to [downstream] and hands each completed line to [onLine]. Lines are recorded
 * on this stream's own daemon platform thread, in the order written, so a line one thread prints
 * never lands inside a trace another printed before it. A platform thread copies its write to
 * [downstream] in place, so its output reaches the test runner's stream before its print returns
 * and is reported with the test that printed it. A virtual thread queues that copy too, and never
 * waits on [downstream]: a virtual thread prints its pinned-thread trace while pinned and holding
 * `System.out`'s lock, and blocked there on the test runner's output stream it parked on its
 * carrier, and the test thread waiting for that lock to flush `System.out` hung the suite.
 * [queuesWrite] makes that choice per writing thread. So a virtual thread's copy can reach
 * [downstream] after a platform thread's later one, while the lines keep the order written.
 */
internal class TeeOutputStream(
    private val downstream: OutputStream,
    private val onLine: (String) -> Unit,
    private val drainTimeoutMillis: Long = TimeUnit.SECONDS.toMillis(DRAIN_TIMEOUT_SECONDS),
    private val queuesWrite: (Thread) -> Boolean = ::isVirtualThread,
) : OutputStream() {
    /** Queued [Chunk]s and [Drain] requests, in order. */
    private val pending = ConcurrentLinkedQueue<Any>()

    /** The current line's bytes, touched only by [forwarder]. */
    private val lineBuffer = ByteArrayOutputStream()

    @Volatile
    private var stopped = false

    private val forwarder: Thread = thread(isDaemon = true, name = FORWARDER_NAME) { forwardLoop() }

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        if (off < 0 || len < 0 || len > b.size - off) {
            throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
        }
        if (len == 0) {
            return
        }
        val copiedInPlace = !queuesWrite(Thread.currentThread())
        enqueue(Chunk(b.copyOfRange(off, off + len), copiedInPlace))
        if (copiedInPlace) {
            downstream.write(b, off, len)
        }
    }

    override fun flush() {
        if (!queuesWrite(Thread.currentThread())) {
            downstream.flush()
        }
    }

    /**
     * Waits until everything written before the call has been handed to [onLine] and copied to
     * [downstream], then hands on an unfinished last line. A chunk's lines reach [onLine] before it
     * is copied, so they are recorded even when [downstream] then blocks. An interrupt ends the wait
     * early, with the interrupt restored and no such guarantee.
     *
     * @throws IllegalStateException when that takes longer than [drainTimeoutMillis], as when
     *   [downstream] blocks for good: the capture cannot vouch for what was printed after it.
     */
    fun drain() {
        val done = CountDownLatch(1)
        enqueue(Drain(done))
        val drained =
            try {
                done.await(drainTimeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        check(drained) {
            "System.out capture did not drain within $drainTimeoutMillis ms: the test runner's output stream blocks"
        }
    }

    /** Drains, then ends [forwarder]; a later queued write is dropped. */
    fun stop() {
        drain()
        stopped = true
        LockSupport.unpark(forwarder)
    }

    private fun enqueue(item: Any) {
        pending.add(item)
        LockSupport.unpark(forwarder)
    }

    private fun forwardLoop() {
        while (true) {
            val item = pending.poll()
            if (item == null) {
                flushDownstream()
                if (stopped) {
                    return
                }
                LockSupport.park(this)
            } else {
                // One item failing, in the runner's stream or in the trace buffer, must not end the
                // thread: every later line would go unrecorded and every drain would time out.
                try {
                    process(item)
                } catch (_: Exception) {
                    // Keep forwarding; a Drain counts down in process's finally.
                }
            }
        }
    }

    private fun process(item: Any) {
        when (item) {
            is Chunk -> {
                recordLines(item.bytes)
                if (!item.copiedInPlace) {
                    downstream.write(item.bytes)
                }
            }
            is Drain ->
                try {
                    if (lineBuffer.size() > 0) {
                        onLine(drainLine())
                    }
                    flushDownstream()
                } finally {
                    item.done.countDown()
                }
        }
    }

    private fun recordLines(bytes: ByteArray) {
        for (byte in bytes) {
            when (val value = byte.toInt() and BYTE_MASK) {
                NEWLINE -> onLine(drainLine())
                CARRIAGE_RETURN -> Unit
                else -> lineBuffer.write(value)
            }
        }
    }

    private fun flushDownstream() {
        try {
            downstream.flush()
        } catch (_: Exception) {
            // The runner's stream failed; nothing to retry.
        }
    }

    private fun drainLine(): String {
        val text = String(lineBuffer.toByteArray(), StandardCharsets.UTF_8)
        lineBuffer.reset()
        return text
    }

    /** A write's bytes; [copiedInPlace] when the writing thread already copied them to [downstream]. */
    private class Chunk(
        val bytes: ByteArray,
        val copiedInPlace: Boolean,
    )

    private class Drain(
        val done: CountDownLatch,
    )

    private companion object {
        private const val FORWARDER_NAME: String = "dexpace-pinned-thread-capture"
        private const val DRAIN_TIMEOUT_SECONDS: Long = 30
        private const val NEWLINE: Int = '\n'.code
        private const val CARRIAGE_RETURN: Int = '\r'.code
        private const val BYTE_MASK: Int = 0xFF
    }
}

/** `Thread.isVirtual()`, read reflectively as this module targets Java 8; `false` before JDK 21. */
private val IS_VIRTUAL_METHOD: Method? =
    try {
        Thread::class.java.getMethod("isVirtual")
    } catch (_: NoSuchMethodException) {
        null
    }

private fun isVirtualThread(thread: Thread): Boolean = IS_VIRTUAL_METHOD?.invoke(thread) == true
