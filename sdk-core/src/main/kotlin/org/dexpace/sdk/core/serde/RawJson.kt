/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.math.BigDecimal
import java.util.Collections

/**
 * A dependency-free, immutable JSON value tree: [Obj], [Arr], [Str], [Num], [Bool], or [Null].
 *
 * `RawJson` lets `sdk-core` and the models built on it carry JSON the model has no typed field for
 * (unknown properties, wrong-typed payloads that must survive a read-modify-write) without a JSON
 * library on the core surface. Conversion to and from a real parser lives in adapter modules (e.g.
 * `sdk-serde-jackson`'s `JsonFieldModule`), the same split [Tristate] uses.
 *
 * Every instance is deeply immutable and valid JSON: containers copy their input, reject `null`
 * names and values, and expose unmodifiable views (even to Java callers); [Num] accepts only RFC 8259
 * number literals, which it keeps verbatim so no precision is lost. Equality is structural; [Obj]
 * member order is preserved for re-emission but not significant for equality. [toString] renders
 * compact JSON for diagnostics. [toString], [equals], and [hashCode] recurse, so their depth is
 * bounded by the decoder's nesting limit.
 */
public sealed class RawJson {
    /** A JSON object. [members] keeps insertion order. */
    public class Obj private constructor(
        /** The members, in insertion order; an unmodifiable defensive copy. */
        public val members: Map<String, RawJson>,
    ) : RawJson() {
        /** The member named [key], or `null` if there is none. */
        public operator fun get(key: String): RawJson? = members[key]

        /** Whether a member named [key] exists. */
        public operator fun contains(key: String): Boolean = members.containsKey(key)

        /** The number of members. */
        public val size: Int
            get() = members.size

        /** Whether the object has no members. */
        public fun isEmpty(): Boolean = members.isEmpty()

        override fun equals(other: Any?): Boolean = other is Obj && other.members == members

        override fun hashCode(): Int = members.hashCode()

        override fun toString(): String =
            members.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (key, value) ->
                "${quote(key)}:$value"
            }

        public companion object {
            /** The empty object. */
            @JvmField
            public val EMPTY: Obj = Obj(emptyMap())

            /**
             * An object holding a copy of [members], in their iteration order. Throws
             * [IllegalArgumentException] for a `null` member name or value (reachable from Java), which
             * no JSON object can hold; use [RawJson.Null] for a JSON `null` member.
             */
            @JvmStatic
            public fun of(members: Map<String, RawJson>): Obj {
                if (members.isEmpty()) return EMPTY
                // Viewed untyped so the null checks are meaningful for Java callers and raw maps.
                val untyped: Map<*, *> = members
                val copy = LinkedHashMap<String, RawJson>()
                for ((name, value) in untyped) {
                    require(name is String) { "RawJson.Obj member name must be a String, got $name" }
                    require(value is RawJson) { "RawJson.Obj member \"$name\" must be a RawJson, got $value" }
                    copy[name] = value
                }
                return Obj(Collections.unmodifiableMap(copy))
            }
        }
    }

    /** A JSON array. */
    public class Arr private constructor(
        /** The elements, in order; an unmodifiable defensive copy. */
        public val elements: List<RawJson>,
    ) : RawJson() {
        /** The element at [index]; throws [IndexOutOfBoundsException] when out of range. */
        public operator fun get(index: Int): RawJson = elements[index]

        /** The number of elements. */
        public val size: Int
            get() = elements.size

        /** Whether the array has no elements. */
        public fun isEmpty(): Boolean = elements.isEmpty()

        override fun equals(other: Any?): Boolean = other is Arr && other.elements == elements

        override fun hashCode(): Int = elements.hashCode()

        override fun toString(): String = elements.joinToString(prefix = "[", postfix = "]", separator = ",")

        public companion object {
            /** The empty array. */
            @JvmField
            public val EMPTY: Arr = Arr(emptyList())

            /**
             * An array holding a copy of [elements]. Throws [IllegalArgumentException] for a `null`
             * element (reachable from Java); use [RawJson.Null] for a JSON `null` element.
             */
            @JvmStatic
            public fun of(elements: List<RawJson>): Arr {
                if (elements.isEmpty()) return EMPTY
                // Viewed untyped so the null check is meaningful for Java callers and raw lists.
                val untyped: List<*> = elements
                val copy = ArrayList<RawJson>(untyped.size)
                untyped.forEachIndexed { index, element ->
                    require(element is RawJson) { "RawJson.Arr element $index must be a RawJson, got $element" }
                    copy.add(element)
                }
                return Arr(Collections.unmodifiableList(copy))
            }
        }
    }

    /** A JSON string. */
    public data class Str(public val value: String) : RawJson() {
        override fun toString(): String = quote(value)
    }

    /**
     * A JSON number, kept as its verbatim [literal] so large integers, high-precision decimals,
     * trailing zeros, and exponent forms round-trip unchanged.
     *
     * Equality is lexical: `1.0` and `1.00` are different literals. Compare [toBigDecimal] values
     * with `compareTo` for numeric equality.
     */
    public class Num private constructor(
        /** The RFC 8259 number literal, exactly as written. */
        public val literal: String,
    ) : RawJson() {
        /**
         * The exact numeric value. Throws [NumberFormatException] when the literal's [BigDecimal] scale
         * (its fraction digits minus its exponent) falls outside the `Int` range, e.g. `1e-2147483648`
         * or `0.5e-2147483647`, which includes any exponent beyond the `Int` range.
         */
        public fun toBigDecimal(): BigDecimal = BigDecimal(literal)

        /**
         * The nearest [Double]. Never throws, but is lossy: excess precision is rounded, values
         * beyond the `Double` range become ±[Double.POSITIVE_INFINITY], and values too small for it
         * become ±0.0. Use [toBigDecimal] for the exact value.
         */
        public fun toDouble(): Double = literal.toDouble()

        /** The value as a [Long], or `null` unless the literal is a plain integer within `Long` range. */
        public fun toLongOrNull(): Long? = literal.toLongOrNull()

        /** The value as an [Int], or `null` unless the literal is a plain integer within `Int` range. */
        public fun toIntOrNull(): Int? = literal.toIntOrNull()

        override fun equals(other: Any?): Boolean = other is Num && other.literal == literal

        override fun hashCode(): Int = literal.hashCode()

        override fun toString(): String = literal

        public companion object {
            /**
             * A number with the given [literal]. Throws [IllegalArgumentException] unless [literal]
             * matches the RFC 8259 `number` grammar, so `NaN`, `Infinity`, `+1`, `01`, `.5`, `1.`, and
             * surrounding whitespace are all rejected.
             */
            @JvmStatic
            public fun of(literal: String): Num {
                require(isJsonNumber(literal)) { "Not an RFC 8259 JSON number literal: \"$literal\"" }
                return Num(literal)
            }

            /** A number with the decimal rendering of [value]. */
            @JvmStatic
            public fun of(value: Long): Num = Num(value.toString())

            /** A number with the decimal rendering of [value]. */
            @JvmStatic
            public fun of(value: Int): Num = Num(value.toString())

            /**
             * A number with the [BigDecimal.toString] rendering of [value], which keeps its scale
             * (`1.10` stays `1.10`) and uses an exponent rather than expanding huge or tiny values.
             * The rendering is validated like any literal, since a `BigDecimal` subclass may override
             * `toString`; such a subclass rendering a non-number throws [IllegalArgumentException].
             */
            @JvmStatic
            public fun of(value: BigDecimal): Num = of(value.toString())
        }
    }

    /** A JSON boolean: [TRUE] or [FALSE], the only two instances. */
    public class Bool private constructor(
        /** The boolean value. */
        public val value: Boolean,
    ) : RawJson() {
        override fun equals(other: Any?): Boolean = other is Bool && other.value == value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = value.toString()

        public companion object {
            /** JSON `true`. */
            @JvmField
            public val TRUE: Bool = Bool(true)

            /** JSON `false`. */
            @JvmField
            public val FALSE: Bool = Bool(false)

            /** [TRUE] or [FALSE] for [value]. */
            @JvmStatic
            public fun of(value: Boolean): Bool = if (value) TRUE else FALSE
        }
    }

    /** JSON `null`. */
    public object Null : RawJson() {
        override fun toString(): String = "null"
    }

    /** Whether this is the JSON [Null] literal. */
    public val isNull: Boolean
        get() = this === Null
}

/** Sentinel scan position meaning the input does not match the grammar. */
private const val NO_MATCH = -1

/** Radix of the `\uXXXX` escape's hex digits. */
private const val HEX_RADIX = 16

/** Width of a `\uXXXX` escape's hex digits. */
private const val UNICODE_ESCAPE_DIGITS = 4

/**
 * Whether [text] matches the RFC 8259 grammar
 * `number = [ minus ] int [ frac ] [ exp ]`, where `int = zero / ( digit1-9 *DIGIT )`,
 * `frac = "." 1*DIGIT`, and `exp = ( "e" / "E" ) [ minus / plus ] 1*DIGIT`.
 */
private fun isJsonNumber(text: String): Boolean {
    var pos = scanInt(text, if (text.startsWith('-')) 1 else 0)
    if (pos != NO_MATCH && text.getOrNull(pos) == '.') {
        pos = scanDigits(text, pos + 1)
    }
    if (pos != NO_MATCH && (text.getOrNull(pos) == 'e' || text.getOrNull(pos) == 'E')) {
        val sign = text.getOrNull(pos + 1)
        pos = scanDigits(text, if (sign == '+' || sign == '-') pos + 2 else pos + 1)
    }
    return pos == text.length
}

/** Scans `zero / ( digit1-9 *DIGIT )` at [from]; returns the end position or [NO_MATCH]. */
private fun scanInt(
    text: String,
    from: Int,
): Int {
    val first = text.getOrNull(from)
    return when {
        first == '0' -> from + 1
        first != null && first in '1'..'9' -> skipDigits(text, from + 1)
        else -> NO_MATCH
    }
}

/** Scans `1*DIGIT` at [from]; returns the end position, or [NO_MATCH] when there is no digit. */
private fun scanDigits(
    text: String,
    from: Int,
): Int {
    val end = skipDigits(text, from)
    return if (end == from) NO_MATCH else end
}

/** Returns the position after the run of ASCII digits starting at [from] (possibly [from] itself). */
private fun skipDigits(
    text: String,
    from: Int,
): Int {
    var pos = from
    while (pos < text.length && text[pos] in '0'..'9') pos++
    return pos
}

/** Quotes [raw] as a JSON string for the [RawJson.toString] previews. */
private fun quote(raw: String): String =
    buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else ->
                    if (ch < ' ') {
                        append("\\u").append(ch.code.toString(HEX_RADIX).padStart(UNICODE_ESCAPE_DIGITS, '0'))
                    } else {
                        append(ch)
                    }
            }
        }
        append('"')
    }
