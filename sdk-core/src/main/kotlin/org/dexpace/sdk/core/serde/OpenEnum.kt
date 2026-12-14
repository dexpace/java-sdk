/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.util.function.Function

/**
 * Forward-compatible enum: an **open** value type over a single wire string. Building one from a
 * string this SDK build has never seen does not throw, and the string is kept so an unknown value
 * re-encodes unchanged instead of being dropped.
 *
 * A closed enum breaks every deployed client the moment a server adds a variant: decoding the new
 * string fails, and even a catch-all `UNKNOWN` constant loses the string itself. `OpenEnum` keeps
 * the string in [rawValue] and classifies it through two enums the concrete type declares:
 *
 *  - [K], the closed **Known** enum: exactly the variants this build understands, each with a wire
 *    spelling.
 *  - [V], the **Value** enum: mirrors every Known constant by name and adds exactly one unknown
 *    sentinel, nothing else. Use a lint-clean name such as `UNKNOWN`, not an underscore-prefixed
 *    marker.
 *
 * Both are plain enums, so a Kotlin `when` and a Java 14+ `switch` expression over them are checked
 * for exhaustiveness. A sealed hierarchy would also compile to Java 8 bytecode, but it would still
 * need a catch-all subtype to carry an unknown string, and compiled for Java 8 it gives Java callers
 * no exhaustive `switch` at all (Kotlin emits `PermittedSubclasses` only for JVM 17+ targets).
 *
 * ## Declaring a type
 *
 * The concrete type passes its per-type [Descriptor] to the protected constructor, so the known
 * variant is resolved once per instance with a hash lookup rather than on every accessor call:
 *
 * ```kotlin
 * public class ReasoningEffort private constructor(
 *     rawValue: String,
 * ) : OpenEnum<ReasoningEffort.Known, ReasoningEffort.Value>(rawValue, DESCRIPTOR) {
 *     public enum class Known(public val wireValue: String) { LOW("low"), MEDIUM("medium"), HIGH("high") }
 *
 *     public enum class Value { LOW, MEDIUM, HIGH, UNKNOWN }
 *
 *     public companion object {
 *         // Declared before the constants: they are built during companion initialization and
 *         // need the descriptor to exist already.
 *         private val DESCRIPTOR =
 *             OpenEnum.Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }
 *
 *         @JvmField public val LOW: ReasoningEffort = ReasoningEffort("low")
 *         @JvmField public val MEDIUM: ReasoningEffort = ReasoningEffort("medium")
 *         @JvmField public val HIGH: ReasoningEffort = ReasoningEffort("high")
 *
 *         @JvmStatic public fun of(value: String): ReasoningEffort = ReasoningEffort(value)
 *     }
 * }
 * ```
 *
 * The public static `of(String)` factory (`@JvmStatic` in a Kotlin companion) is the codec
 * convention: serde adapters build instances through it and encode [rawValue] back, so it must return
 * an instance for every string, never `null`. The adapter never checks whether a value is known; the
 * consumer decides whether to branch on the total [value] or to demand a [known] variant.
 *
 * Instances are immutable. Equality is by concrete type **and** [rawValue]: two instances of the
 * same type carrying the same string are equal, while two different open-enum types that happen
 * to share a string are not. [toString] renders [rawValue].
 *
 * @param K the closed enum of variants this build understands.
 * @param V the enum mirroring [K] by constant name plus exactly one unknown sentinel.
 */
public abstract class OpenEnum<K : Enum<K>, V : Enum<V>> protected constructor(
    rawValue: String,
    descriptor: Descriptor<K, V>,
) {
    /**
     * The exact string received on the wire or supplied by the caller. Always kept, so an
     * unrecognised value re-encodes unchanged.
     */
    public val rawValue: String = rawValue

    // Resolved once at construction; every accessor below reads these fields.
    private val resolvedKnown: K? = descriptor.knownFor(rawValue)
    private val resolvedValue: V = descriptor.valueFor(resolvedKnown)

    /**
     * Total classifier: the [V] constant mirroring the known variant, or the unknown sentinel when
     * [rawValue] is not recognised. Never throws, so a `when` or `switch` with an unknown branch
     * keeps working when the server adds a variant.
     */
    public fun value(): V = resolvedValue

    /** The known variant for [rawValue], or `null` when this build does not recognise it. */
    public fun knownOrNull(): K? = resolvedKnown

    /**
     * The known variant for [rawValue]. Use this only where an unrecognised value genuinely cannot
     * be handled; prefer [value] or [knownOrNull] on any path that must survive server-side
     * evolution.
     *
     * @throws IllegalStateException if [rawValue] is not a known variant.
     */
    public fun known(): K = checkNotNull(resolvedKnown) { "Unknown ${javaClass.simpleName} value: $rawValue" }

    /** `true` when [rawValue] is not a known variant of this build. */
    public val isUnknown: Boolean
        get() = resolvedKnown == null

    /**
     * Equal when [other] is an instance of the same concrete class carrying the same [rawValue].
     * Different open-enum types never compare equal, even when their wire strings match.
     */
    final override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpenEnum<*, *> || other.javaClass != javaClass) return false
        return rawValue == other.rawValue
    }

    // The class name, not the Class identity hash, so the hash (and hash-ordered iteration) is the
    // same on every run.
    final override fun hashCode(): Int = 31 * javaClass.name.hashCode() + rawValue.hashCode()

    /** Renders [rawValue] verbatim, so logs and string conversions show the wire form. */
    final override fun toString(): String = rawValue

    /**
     * The immutable, per-type lookup an [OpenEnum] subclass passes to its constructor. Build exactly
     * one per concrete type, typically as a private companion constant.
     *
     * Construction indexes [known] by wire spelling and pairs each known variant with the [values]
     * constant of the same name, so resolving an instance is a single hash lookup. It fails fast,
     * at the concrete type's class initialization, on an inconsistent declaration: [values] must be
     * exactly one mirror per known variant plus the [unknown] sentinel, so drift between the two
     * enums is caught in either direction.
     *
     * The enum constants are passed in explicitly rather than discovered reflectively, so a shrinker
     * cannot break the lookup. Because nothing is discovered, both lists must be **complete**: pass
     * `Known.entries` / `Value.entries` in Kotlin, or `Arrays.asList(Known.values())` /
     * `Arrays.asList(Value.values())` in Java. A partial [values] list hides drift from the checks.
     *
     * @param known every variant this build understands.
     * @param values every constant of the [V] enum, including [unknown].
     * @param unknown the [V] sentinel returned by [OpenEnum.value] for an unrecognised string.
     * @param wireValue maps a known variant to its wire spelling.
     * @throws IllegalArgumentException if [wireValue] returns `null` for a known variant, two known
     *   variants share a wire spelling, a known variant has no [values] constant of the same name,
     *   [unknown] mirrors a known variant, [unknown] is not among [values], or a [values] constant
     *   other than [unknown] mirrors no known variant (a stale variant or a second sentinel).
     */
    public class Descriptor<K : Enum<K>, V : Enum<V>>(
        known: List<K>,
        values: List<V>,
        unknown: V,
        wireValue: Function<in K, String>,
    ) {
        private val unknown: V = unknown
        private val knownByWire: Map<String, K>
        private val valueByKnown: Map<K, V>

        init {
            val valuesByName = values.associateBy { it.name }
            val byWire = HashMap<String, K>()
            val byKnown = HashMap<K, V>()
            for (variant in known) {
                // A Java Function can return null despite the String type argument; such a variant
                // could never be matched, so reject it instead of indexing it under a null key.
                val wire = requireNotNull(wireValue.apply(variant)) { "Known variant $variant has a null wire value." }
                val previous = byWire.put(wire, variant)
                require(previous == null || previous == variant) {
                    "Known variants $previous and $variant share the wire value \"$wire\"."
                }
                byKnown[variant] =
                    requireNotNull(valuesByName[variant.name]) {
                        "Known variant $variant has no value constant of the same name."
                    }
            }
            require(unknown !in byKnown.values) {
                "The unknown sentinel $unknown mirrors a known variant; it must be a separate value constant."
            }
            require(unknown in values) { "The unknown sentinel $unknown is not among the value constants." }
            // With the mirror check above, this makes the value constants exactly the mirrors plus the
            // sentinel: a stale variant left behind in V, or a second sentinel, is rejected here.
            val mirrored = byKnown.values.toHashSet()
            val stray = values.filter { it != unknown && it !in mirrored }.distinct()
            require(stray.isEmpty()) {
                "Value constants $stray mirror no known variant; the value enum must mirror the known enum " +
                    "plus exactly one unknown sentinel."
            }
            knownByWire = byWire
            valueByKnown = byKnown
        }

        /** The known variant spelled [rawValue] on the wire, or `null` when it is not recognised. */
        @JvmSynthetic
        internal fun knownFor(rawValue: String): K? = knownByWire[rawValue]

        /** The value constant mirroring [known], or the unknown sentinel when [known] is `null`. */
        @JvmSynthetic
        internal fun valueFor(known: K?): V = if (known == null) unknown else valueByKnown.getValue(known)
    }
}
