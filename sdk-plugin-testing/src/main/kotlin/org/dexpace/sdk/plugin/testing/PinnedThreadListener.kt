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
import java.util.concurrent.locks.ReentrantLock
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
        if (!PinnedThreadCapture.isTracingEnabled()) {
            return
        }
        PinnedThreadCapture.install()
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
 * Uses [ReentrantLock] exclusively (never `synchronized`) and wraps `System.out` with a direct
 * [PrintStream] instance (not a subclass) over [TeeOutputStream] so printing from a virtual thread
 * never itself pins a carrier thread.
 */
internal object PinnedThreadCapture {
    const val TRACE_PROPERTY: String = "jdk.tracePinnedThreads"
    const val KNOWN_BAD_PINNING_CLASS: String = "org.dexpace.sdk.plugin.testing.KnownBadPinningPlugin"

    private val lock: ReentrantLock = ReentrantLock()
    private var installDepth: Int = 0
    private var originalOut: PrintStream? = null
    private var installedOut: PrintStream? = null
    private var teeStream: TeeOutputStream? = null
    private val buffer: PinnedThreadTraceBuffer = PinnedThreadTraceBuffer(KNOWN_BAD_PINNING_CLASS)

    fun isTracingEnabled(): Boolean = !System.getProperty(TRACE_PROPERTY).isNullOrBlank()

    fun isInstalled(): Boolean = lock.withLock { installDepth > 0 }

    fun install() {
        lock.withLock {
            if (installDepth == 0) {
                val orig = System.out
                val tee = TeeOutputStream(orig) { line -> recordLine(line) }
                // Construct exact PrintStream.class (not a subclass) so JDK 21 uses internalLock.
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
        tee?.flushIncompleteLine()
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
        tee?.flushIncompleteLine()
    }

    internal fun isTraceHeader(line: String): Boolean = PinnedThreadTraceBuffer.isTraceHeader(line)
}

internal class PinnedThreadTraceBuffer(
    private val knownBadClass: String,
) {
    private val activeTrace: StringBuilder = StringBuilder()
    private var capturingTrace: Boolean = false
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

private class TeeOutputStream(
    private val downstream: OutputStream,
    private val onLine: (String) -> Unit,
) : OutputStream() {
    private val bufferLock: ReentrantLock = ReentrantLock()
    private val lineBuffer: ByteArrayOutputStream = ByteArrayOutputStream()

    override fun write(b: Int) {
        downstream.write(b)
        val completed =
            bufferLock.withLock {
                appendByteLocked(b)
            }
        if (completed != null) {
            onLine(completed)
        }
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        downstream.write(b, off, len)
        val completed =
            bufferLock.withLock {
                appendBytesLocked(b, off, len)
            }
        for (line in completed) {
            onLine(line)
        }
    }

    override fun flush() {
        downstream.flush()
    }

    fun flushIncompleteLine() {
        val remaining =
            bufferLock.withLock {
                if (lineBuffer.size() == 0) {
                    null
                } else {
                    drainLineLocked()
                }
            }
        if (remaining != null) {
            onLine(remaining)
        }
    }

    private fun appendByteLocked(b: Int): String? {
        if (b == NEWLINE) {
            return drainLineLocked()
        }
        if (b != CARRIAGE_RETURN) {
            lineBuffer.write(b)
        }
        return null
    }

    private fun appendBytesLocked(
        bytes: ByteArray,
        off: Int,
        len: Int,
    ): List<String> {
        val lines = ArrayList<String>()
        val end = off + len
        for (i in off until end) {
            val byteVal = bytes[i].toInt() and BYTE_MASK
            if (byteVal == NEWLINE) {
                lines.add(drainLineLocked())
            } else if (byteVal != CARRIAGE_RETURN) {
                lineBuffer.write(byteVal)
            }
        }
        return lines
    }

    private fun drainLineLocked(): String {
        val text = String(lineBuffer.toByteArray(), StandardCharsets.UTF_8)
        lineBuffer.reset()
        return text
    }

    private companion object {
        private const val NEWLINE: Int = '\n'.code
        private const val CARRIAGE_RETURN: Int = '\r'.code
        private const val BYTE_MASK: Int = 0xFF
    }
}
