/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.util.function.Function
import java.util.function.Supplier

/**
 * Four-valued container for a model field read from the wire, distinguishing:
 *
 *  - [Absent]  — the key was absent.
 *  - [Null]    — the key was present with an explicit `null`.
 *  - [Known]   — the key was present and its value bound to the declared type `T`.
 *  - [Raw]     — the key was present but its value did not bind to `T` (a newer or wrong-typed
 *    server value), kept as a [JsonValue] tree so it can be re-emitted on a read-modify-write
 *    rather than dropped (a codec adapter may read an integer `-0` back as `0`).
 *
 * `JsonField` is the forward-compatible **read** model; [Tristate] is the **PATCH write** model,
 * where only leave-alone / clear / set are meaningful. [fromTristate] lifts a `Tristate` into a
 * `JsonField` and never yields [Raw]. There is deliberately no conversion the other way: a [Raw]
 * value has no lossless three-state mapping, and silently turning it into a set or an absent PATCH
 * field would be a guess — decide explicitly what a [Raw] means for the write.
 *
 * Like [Tristate], codec wiring lives in adapter modules (e.g. `sdk-serde-jackson`'s
 * `JsonFieldModule`). Covariant in `T`; [Absent], [Null], and [Raw] satisfy any `JsonField<T>`.
 * Instances are immutable.
 */
public sealed class JsonField<out T> {
    /** The key was absent from the wire payload. A serializer omits the key. */
    public object Absent : JsonField<Nothing>() {
        override fun toString(): String = "Absent"
    }

    /** The key was present with an explicit `null`. A serializer emits `"key": null`. */
    public object Null : JsonField<Nothing>() {
        override fun toString(): String = "Null"
    }

    /**
     * The value bound to `T`. Bounded `T : Any`, so `Known(null)` cannot alias [Null]. A
     * `Known(JsonValue.JsonNull)`, possible only when `T` admits a `JsonValue` (e.g.
     * `JsonField<JsonValue>` or `JsonField<Any>`), is written as a JSON `null` and so reads back as
     * [Null].
     */
    public data class Known<out T : Any>(public val value: T) : JsonField<T>()

    /**
     * The value did not bind to `T`; [json] is the value as the adapter captured it (for example,
     * an adapter may read an integer `-0` back as `0`), re-emitted verbatim on write. Never
     * [JsonValue.JsonNull], so `Raw` cannot alias [Null]: constructing one throws
     * [IllegalArgumentException].
     */
    public data class Raw(public val json: JsonValue) : JsonField<Nothing>() {
        init {
            require(json !== JsonValue.JsonNull) { "A JSON null is JsonField.Null, not JsonField.Raw" }
        }
    }

    /** Whether this is [Absent]. */
    public val isAbsent: Boolean
        get() = this is Absent

    /** Whether this is [Null]. */
    public val isNull: Boolean
        get() = this is Null

    /** Whether this is a [Known]. */
    public val isKnown: Boolean
        get() = this is Known<*>

    /** Whether this is a [Raw]. */
    public val isRaw: Boolean
        get() = this is Raw

    /** [Known.value], or `null` for [Absent], [Null], and [Raw]. */
    public fun getOrNull(): T? =
        when (this) {
            is Known -> value
            is Raw, Absent, Null -> null
        }

    /** Applies the function matching this state and returns its result. */
    public fun <R> fold(
        onAbsent: Supplier<out R>,
        onNull: Supplier<out R>,
        onKnown: Function<in T, out R>,
        onRaw: Function<in JsonValue, out R>,
    ): R =
        when (this) {
            Absent -> onAbsent.get()
            Null -> onNull.get()
            is Known -> onKnown.apply(value)
            is Raw -> onRaw.apply(json)
        }

    public companion object {
        /** [Absent], typed for Java callers and generic call sites. */
        @JvmStatic
        public fun <T> absent(): JsonField<T> = Absent

        /** [Null], typed for Java callers and generic call sites. */
        @JvmStatic
        public fun <T> nullValue(): JsonField<T> = Null

        /** [Known] wrapping [value]. */
        @JvmStatic
        public fun <T : Any> known(value: T): JsonField<T> = Known(value)

        /** [Raw] wrapping [json], typed for Java callers and generic call sites; [json] must not be [JsonValue.JsonNull]. */
        @JvmStatic
        public fun <T> raw(json: JsonValue): JsonField<T> = Raw(json)

        /** [Known] for a non-null [value], [Null] for `null`; never [Absent] or [Raw]. */
        @JvmStatic
        public fun <T : Any> ofNullable(value: T?): JsonField<T> = if (value == null) Null else Known(value)

        /**
         * The matching `JsonField` for [tristate]: [Tristate.Absent] → [Absent], [Tristate.Null] →
         * [Null], [Tristate.Present] → [Known]. Never yields [Raw].
         */
        @JvmStatic
        public fun <T : Any> fromTristate(tristate: Tristate<T>): JsonField<T> =
            when (tristate) {
                Tristate.Absent -> Absent
                Tristate.Null -> Null
                is Tristate.Present -> Known(tristate.value)
            }
    }
}
