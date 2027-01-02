/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OpenEnumTest {
    /**
     * Hand-written concrete enum declared exactly as a generated type would be: a closed [Known]
     * enum, a mirroring [Value] enum with an `UNKNOWN` sentinel, a private constructor, and a
     * companion holding the descriptor ahead of the public constants and the `of` factory.
     */
    class ReasoningEffort private constructor(
        rawValue: String,
    ) : OpenEnum<ReasoningEffort.Known, ReasoningEffort.Value>(rawValue, DESCRIPTOR) {
        enum class Known(val wireValue: String) {
            LOW("low"),
            MEDIUM("medium"),
            HIGH("high"),
        }

        enum class Value {
            LOW,
            MEDIUM,
            HIGH,
            UNKNOWN,
        }

        companion object {
            private val DESCRIPTOR = Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }

            @JvmField val LOW: ReasoningEffort = ReasoningEffort("low")

            @JvmField val HIGH: ReasoningEffort = ReasoningEffort("high")

            @JvmStatic fun of(value: String): ReasoningEffort = ReasoningEffort(value)
        }
    }

    /** A second open-enum type sharing the wire string `"low"`, to pin class-scoped equality. */
    class Priority private constructor(
        rawValue: String,
    ) : OpenEnum<Priority.Known, Priority.Value>(rawValue, DESCRIPTOR) {
        enum class Known { LOW }

        enum class Value { LOW, UNKNOWN }

        companion object {
            private val DESCRIPTOR = Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.name.lowercase() }

            @JvmStatic fun of(value: String): Priority = Priority(value)
        }
    }

    private enum class Known(val wireValue: String) {
        A("a"),
        B("b"),
    }

    private enum class Value {
        A,
        B,
        UNKNOWN,
    }

    /** A value enum left stale: `C` mirrors nothing in [Known]. */
    private enum class StaleValue {
        A,
        B,
        C,
        UNKNOWN,
    }

    /** A value enum with only the mirrors and no separate sentinel, as if the author forgot it. */
    private enum class NoSentinel {
        A,
        B,
    }

    /** A value enum carrying a second sentinel-like constant. */
    private enum class TwoSentinels {
        A,
        B,
        UNKNOWN,
        UNRECOGNIZED,
    }

    /** Minimal subclass taking its descriptor as an argument, to observe descriptor work. */
    private class Counted(
        rawValue: String,
        descriptor: OpenEnum.Descriptor<Known, Value>,
    ) : OpenEnum<Known, Value>(rawValue, descriptor)

    @Test
    fun `known value resolves to its Known variant`() {
        assertEquals(ReasoningEffort.Known.LOW, ReasoningEffort.LOW.known())
        assertEquals(ReasoningEffort.Known.HIGH, ReasoningEffort.of("high").known())
        assertEquals(ReasoningEffort.Known.MEDIUM, ReasoningEffort.of("medium").knownOrNull())
    }

    @Test
    fun `value() returns the mirrored Value for known inputs`() {
        assertEquals(ReasoningEffort.Value.LOW, ReasoningEffort.of("low").value())
        assertEquals(ReasoningEffort.Value.MEDIUM, ReasoningEffort.of("medium").value())
        assertEquals(ReasoningEffort.Value.HIGH, ReasoningEffort.HIGH.value())
    }

    @Test
    fun `unknown value constructs without throwing and keeps its raw string`() {
        val parsed = ReasoningEffort.of("ultra")

        assertTrue(parsed.isUnknown)
        assertEquals(ReasoningEffort.Value.UNKNOWN, parsed.value())
        assertNull(parsed.knownOrNull())
        assertEquals("ultra", parsed.rawValue)
        assertEquals("ultra", parsed.toString())
    }

    @Test
    fun `resolution matches the wire spelling, not the constant name`() {
        // "LOW" is the constant name; only "low" is the wire spelling.
        assertTrue(ReasoningEffort.of("LOW").isUnknown)
        assertTrue(ReasoningEffort.of("").isUnknown)
    }

    @Test
    fun `known() throws on an unknown value and names it`() {
        val failure = assertFailsWith<IllegalStateException> { ReasoningEffort.of("ultra").known() }
        assertTrue(failure.message!!.contains("ultra"), failure.message)
        assertTrue(failure.message!!.contains("ReasoningEffort"), failure.message)
    }

    @Test
    fun `isUnknown is false for recognised values`() {
        assertFalse(ReasoningEffort.LOW.isUnknown)
        assertEquals(ReasoningEffort.Known.LOW, ReasoningEffort.LOW.knownOrNull())
    }

    @Test
    fun `equality and hashCode follow the concrete type and raw value`() {
        assertEquals(ReasoningEffort.LOW, ReasoningEffort.of("low"))
        assertEquals(ReasoningEffort.LOW.hashCode(), ReasoningEffort.of("low").hashCode())
        assertEquals(
            31 * ReasoningEffort::class.java.name.hashCode() + "low".hashCode(),
            ReasoningEffort.LOW.hashCode(),
        )
        assertNotEquals(ReasoningEffort.LOW, ReasoningEffort.HIGH)
        assertEquals(ReasoningEffort.LOW, ReasoningEffort.LOW)
        assertNotEquals<Any>(ReasoningEffort.LOW, "low")
        assertNotEquals<Any?>(ReasoningEffort.LOW, null)
    }

    @Test
    fun `different open-enum types with the same raw value are not equal`() {
        val effort: OpenEnum<*, *> = ReasoningEffort.of("low")
        val priority: OpenEnum<*, *> = Priority.of("low")

        assertEquals(effort.rawValue, priority.rawValue)
        assertNotEquals(effort, priority)
        assertNotEquals(priority, effort)
    }

    @Test
    fun `unknown values compare equal when their raw strings match`() {
        assertEquals(ReasoningEffort.of("ultra"), ReasoningEffort.of("ultra"))
        assertNotEquals(ReasoningEffort.of("ultra"), ReasoningEffort.of("mega"))
    }

    @Test
    fun `descriptor accepts a list containing the same variant twice`() {
        val variants = listOf(Known.A, Known.A, Known.B)
        val descriptor = OpenEnum.Descriptor(variants, Value.entries, Value.UNKNOWN) { it.wireValue }

        assertSame(Known.A, descriptor.knownFor("a"))
        assertSame(Value.B, descriptor.valueFor(Known.B))
        assertSame(Value.UNKNOWN, descriptor.valueFor(null))
    }

    @Test
    fun `descriptor rejects two known variants sharing a wire value`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { "same" }
            }
        assertTrue(failure.message!!.contains("A and B"), failure.message)
        assertTrue(failure.message!!.contains("\"same\""), failure.message)
    }

    @Test
    fun `descriptor rejects a known variant with no mirrored value constant`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, listOf(Value.A, Value.UNKNOWN), Value.UNKNOWN) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("B"), failure.message)
    }

    @Test
    fun `descriptor rejects an unknown sentinel that mirrors a known variant`() {
        // No separate sentinel exists, so every other check passes: only the mirror check can
        // stop A from doubling as the sentinel and an unknown string classifying as A.
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, NoSentinel.entries, NoSentinel.A) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("sentinel A"), failure.message)
        assertTrue(failure.message!!.contains("mirrors a known variant"), failure.message)
    }

    @Test
    fun `a sentinel mirroring a known variant is reported ahead of the stray value constant it leaves`() {
        // Here the real sentinel UNKNOWN is left mirroring nothing, so the stray check would also
        // reject the input; the mirror check runs first and names the actual mistake.
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, Value.entries, Value.A) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("sentinel A"), failure.message)
        assertTrue(failure.message!!.contains("mirrors a known variant"), failure.message)
    }

    @Test
    fun `descriptor rejects a stale value constant that mirrors no known variant`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, StaleValue.entries, StaleValue.UNKNOWN) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("[C]"), failure.message)
    }

    @Test
    fun `descriptor rejects a second sentinel-like value constant`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, TwoSentinels.entries, TwoSentinels.UNKNOWN) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("[UNRECOGNIZED]"), failure.message)
    }

    @Test
    fun `descriptor rejects value constants that omit the unknown sentinel`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OpenEnum.Descriptor(Known.entries, listOf(Value.A, Value.B), Value.UNKNOWN) { it.wireValue }
            }
        assertTrue(failure.message!!.contains("UNKNOWN"), failure.message)
    }

    @Test
    fun `descriptor computes wire values once, at construction`() {
        var calls = 0
        val descriptor =
            OpenEnum.Descriptor(Known.entries, Value.entries, Value.UNKNOWN) {
                calls++
                it.wireValue
            }
        assertEquals(Known.entries.size, calls)

        val known = Counted("b", descriptor)
        val unknown = Counted("z", descriptor)
        repeat(3) {
            assertSame(Value.B, known.value())
            assertSame(Known.B, known.knownOrNull())
            assertSame(Value.UNKNOWN, unknown.value())
            assertTrue(unknown.isUnknown)
        }

        assertEquals(Known.entries.size, calls, "building and reading instances must not re-derive wire values")
    }
}
