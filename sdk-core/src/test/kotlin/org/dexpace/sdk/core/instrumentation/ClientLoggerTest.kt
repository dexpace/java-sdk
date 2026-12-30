/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.junit.jupiter.api.Tag
import org.slf4j.event.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ClientLoggerTest {
    @Test
    fun `atError returns enabled event when ERROR is enabled and NOOP otherwise`() {
        val fake = RecordingSlf4jLogger(threshold = Level.ERROR)
        val logger = ClientLogger.forTesting(fake)
        assertNotSame(LoggingEvent.NOOP, logger.atError())

        fake.disableAll()
        assertSame(LoggingEvent.NOOP, logger.atError())
    }

    @Test
    fun `atWarn returns enabled event when WARN is enabled and NOOP otherwise`() {
        val fake = RecordingSlf4jLogger(threshold = Level.WARN)
        val logger = ClientLogger.forTesting(fake)
        assertNotSame(LoggingEvent.NOOP, logger.atWarn())

        fake.setThreshold(Level.ERROR)
        assertSame(LoggingEvent.NOOP, logger.atWarn())
    }

    @Test
    fun `atInfo returns enabled event when INFO is enabled and NOOP otherwise`() {
        val fake = RecordingSlf4jLogger(threshold = Level.INFO)
        val logger = ClientLogger.forTesting(fake)
        assertNotSame(LoggingEvent.NOOP, logger.atInfo())

        fake.setThreshold(Level.WARN)
        assertSame(LoggingEvent.NOOP, logger.atInfo())
    }

    @Test
    fun `atDebug returns enabled event when DEBUG is enabled and NOOP otherwise`() {
        val fake = RecordingSlf4jLogger(threshold = Level.DEBUG)
        val logger = ClientLogger.forTesting(fake)
        assertNotSame(LoggingEvent.NOOP, logger.atDebug())

        fake.setThreshold(Level.INFO)
        assertSame(LoggingEvent.NOOP, logger.atDebug())
    }

    @Test
    fun `isEnabled reflects underlying SLF4J threshold for each level`() {
        val fake = RecordingSlf4jLogger(threshold = Level.INFO)
        val logger = ClientLogger.forTesting(fake)

        assertTrue(logger.isEnabled(LogLevel.ERROR))
        assertTrue(logger.isEnabled(LogLevel.WARN))
        assertTrue(logger.isEnabled(LogLevel.INFO))
        assertFalse(logger.isEnabled(LogLevel.DEBUG))

        fake.setThreshold(Level.DEBUG)
        assertTrue(logger.isEnabled(LogLevel.DEBUG))
    }

    @Test
    fun `constructor accepts String name`() {
        ClientLogger("org.dexpace.test")
    }

    @Test
    fun `constructor accepts Java Class name`() {
        // Exercises the `Class<*>` overload — the natural Java-side `new ClientLogger(MyClass.class)`
        // surface. Construction must succeed without throwing; the underlying SLF4J binding is
        // slf4j-nop in tests so we cannot assert on the resolved logger name.
        val logger = ClientLogger(ClientLoggerTest::class.java)
        assertEquals("", logger.globalContext.entries.joinToString())
    }

    @Test
    fun `constructor accepts Java Class name with globalContext`() {
        val ctx = mapOf("svc" to "billing")
        val logger = ClientLogger(ClientLoggerTest::class.java, ctx)
        // The map reference is retained — not copied — so identity equality holds.
        assertSame(ctx, logger.globalContext)
    }

    @Test
    fun `empty name is rejected`() {
        assertFailsWith<IllegalArgumentException> { ClientLogger("") }
    }

    @Test
    fun `globalContext flows into every event`() {
        val fake = RecordingSlf4jLogger(threshold = Level.DEBUG)
        val logger =
            ClientLogger.forTesting(
                fake,
                globalContext = mapOf("service" to "auth", "version" to "1.2.3"),
            )

        logger.atInfo().log("hello")
        logger.atDebug().log("world")

        assertEquals(2, fake.records.size)
        for (rec in fake.records) {
            val kvMap = rec.keyValues.associate { it.key to it.value }
            assertEquals("auth", kvMap["service"])
            assertEquals("1.2.3", kvMap["version"])
        }
    }

    @Test
    fun `DEBUG maps to SLF4J DEBUG`() {
        val fake = RecordingSlf4jLogger(threshold = Level.TRACE)
        val logger = ClientLogger.forTesting(fake)

        logger.atError().log("e")
        logger.atWarn().log("w")
        logger.atInfo().log("i")
        logger.atDebug().log("v")

        assertEquals(
            listOf(Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG),
            fake.records.map { it.level },
        )
    }

    @Test
    @Tag("slf4j17")
    fun `first ClientLogger construction rejects SLF4J 1_7 with actionable IllegalStateException`() {
        val error =
            assertFailsWith<IllegalStateException> {
                val logger = ClientLogger("org.dexpace.slf4j17.test")
                logger.atInfo().log("unreachable")
            }
        val message = error.message.orEmpty()
        assertTrue(message.contains("2.0"), "Expected message to name SLF4J 2.0: $message")
        assertTrue(message.contains("Logback 1.3"), "Expected message to name Logback 1.3+: $message")
        assertTrue(message.contains("log4j-slf4j2-impl"), "Expected message to name log4j-slf4j2-impl: $message")
    }
}
