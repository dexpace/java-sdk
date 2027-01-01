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
 * Opt-in: `sdk-plugin-testing` does not auto-register this listener. Test suites that enable
 * virtual-thread pinning detection register it via their own test resource
 * `META-INF/services/org.junit.platform.launcher.LauncherSessionListener`.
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

    public companion object {
        /**
         * Returns `true` when [PinnedThreadListener] has installed pinned-thread capture for the
         * current JUnit Platform launcher session.
         */
        @JvmStatic
        public fun isActive(): Boolean = PinnedThreadCapture.isInstalled()
    }
}

/**
 * Process-wide capture of JDK 21 `-Djdk.tracePinnedThreads=full` traces printed to `System.out`.
 *
 * Replaces `System.out` with a [PrintStream] over an [AsyncTeeOutputStream], whose own platform thread
 * copies what is printed to the original stream and records each line, so a printing thread never
 * waits on the original stream (see [AsyncTeeOutputStream]). Uses [ReentrantLock], never `synchronized`.
 */
internal object PinnedThreadCapture {
    const val TRACE_PROPERTY: String = "jdk.tracePinnedThreads"
    const val EXCLUDED_PINNING_CLASS: String = "org.dexpace.sdk.plugin.testing.KnownBadPinningPlugin"

    private val lock = ReentrantLock()
    private var installDepth = 0
    private var originalOut: PrintStream? = null
    private var installedOut: PrintStream? = null
    private var teeStream: AsyncTeeOutputStream? = null
    private val buffer = PinnedThreadTraceBuffer(EXCLUDED_PINNING_CLASS)

    fun isTracingEnabled(): Boolean = !System.getProperty(TRACE_PROPERTY).isNullOrBlank()

    fun isInstalled(): Boolean = lock.withLock { installDepth > 0 }

    fun install() {
        lock.withLock {
            if (installDepth == 0) {
                val orig = System.out
                val tee = AsyncTeeOutputStream(orig, ::recordLine)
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
        var tee: AsyncTeeOutputStream? = null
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

    @JvmSynthetic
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
 * Queues every write for its own daemon platform thread, which copies it to [downstream] and hands
 * each completed line to [onLine] in the order written, so a writer never waits on [downstream].
 * A virtual thread prints its pinned-thread trace while pinned and holding `System.out`'s lock:
 * blocked there on the test runner's output stream, it parked on its carrier, and the test thread
 * waiting for that lock to flush `System.out` hung the suite. A platform thread's write is queued
 * too: copied in place, it held that lock while the runner's stream worked, and JDK 21's printer,
 * which only tries the lock, dropped the traces of pins meanwhile. It still drops one printed in
 * the moment another thread holds the lock to queue a write.
 *
 * So output reaches the runner's stream just after its print returns, and a line printed as a test
 * ends can be reported with the next test.
 */
internal class AsyncTeeOutputStream(
    private val downstream: OutputStream,
    private val onLine: (String) -> Unit,
    private val drainTimeoutMillis: Long = TimeUnit.SECONDS.toMillis(DRAIN_TIMEOUT_SECONDS),
) : OutputStream() {
    /** Written chunks ([ByteArray]) and [Drain] requests, in order. */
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
        enqueue(b.copyOfRange(off, off + len))
    }

    /** Waits for nothing: [forwarder] flushes [downstream] whenever it has emptied the queue. */
    override fun flush() {
        // Intentionally empty: waiting here would block the writer.
    }

    /**
     * Waits until everything written before the call has been handed to [onLine], an unfinished
     * last line included, and copied to [downstream]. A chunk's lines reach [onLine] before it is
     * copied, so they are recorded even when [downstream] then blocks. An interrupt ends the wait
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

    /** Drains, then ends [forwarder]; a later write is dropped. */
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
            is ByteArray -> forward(item)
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

    private fun forward(chunk: ByteArray) {
        for (byte in chunk) {
            when (val value = byte.toInt() and BYTE_MASK) {
                NEWLINE -> onLine(drainLine())
                CARRIAGE_RETURN -> Unit
                else -> lineBuffer.write(value)
            }
        }
        downstream.write(chunk)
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
