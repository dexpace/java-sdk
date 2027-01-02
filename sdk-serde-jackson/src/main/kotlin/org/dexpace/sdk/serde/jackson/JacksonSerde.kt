/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.ser.DefaultSerializerProvider
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.serde.jackson.internal.specializeType
import java.io.CharConversionException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Jackson-backed implementation of [Serde]. Encodes values and decodes streams through a single
 * [ObjectMapper] using [TypeRef] for full generic fidelity, so library types do not leak across
 * the `sdk-core` seam.
 *
 * The mapper itself is constructed via [JacksonObjectMappers.createDefault] (which sets the
 * SDK-correct defaults — see that file's KDoc) when callers use [withDefaults]; consumers with
 * bespoke serialization needs can pass their own pre-configured [ObjectMapper] to [create].
 *
 * ## Thread-safety
 *
 * [ObjectMapper] is documented as thread-safe **after configuration is complete**. Callers that
 * follow the recommended pattern (build and configure the mapper once at startup, do not mutate
 * afterwards) can share a single [JacksonSerde] across threads safely.
 */
public class JacksonSerde private constructor(
    /**
     * The underlying Jackson mapper. Exposed for advanced wiring (e.g. registering extra modules);
     * register any custom module before the serde first handles that type (Jackson caches resolved
     * serializers and deserializers per type).
     */
    public val mapper: ObjectMapper,
) : Serde {
    /** JSON is this serde's wire format, so bodies built from it default to `application/json`. */
    override val mediaType: MediaType = MediaType.APPLICATION_JSON

    @Throws(IOException::class)
    override fun <T : Any> encode(
        value: T,
        type: TypeRef<T>,
        output: OutputStream,
    ) {
        val target = FailureRecordingOutputStream(output)
        val rootType = specializeType(mapper.constructType(type.type), value.javaClass, mapper.typeFactory)
        // Build the generator from the mapper (not jsonFactory) so formatting settings such as
        // INDENT_OUTPUT are initialised, while disabling AUTO_CLOSE_TARGET per call so the caller
        // retains stream ownership and the shared mapper is never mutated.
        try {
            translateSerializationExceptions {
                mapper.createGenerator(target).disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET).use { gen ->
                    val provider = mapper.serializerProviderInstance as DefaultSerializerProvider
                    provider.serializeValue(gen, value, rootType)
                }
            }
        } catch (e: SerializationException) {
            throw target.failure ?: e
        }
    }

    @Throws(IOException::class)
    override fun <T : Any> decode(
        input: InputStream,
        type: TypeRef<T>,
    ): T {
        val javaType = mapper.constructType(type.type)
        return mapper.decodeStream(input, type.type.typeName) { parser ->
            mapper.readValue(parser, javaType)
        }
    }

    public companion object {
        /** Build a [JacksonSerde] backed by an [ObjectMapper] with the SDK-correct defaults. */
        @JvmStatic
        public fun withDefaults(): JacksonSerde = JacksonSerde(JacksonObjectMappers.createDefault())

        /**
         * Build a [JacksonSerde] backed by a caller-supplied [mapper].
         *
         * This method operates on a **defensive copy** of [mapper] — the caller's original instance
         * is never mutated — **for a standard `ObjectMapper` / `JsonMapper` (or a subclass that
         * overrides `copy()`)**. The copy is taken via [ObjectMapper.copy], and Jackson's own
         * `copy()` throws `IllegalStateException` for a subclass that does not override it. For such
         * a subclass the SDK no longer fails construction: it falls back to using the supplied mapper
         * directly (registering [OpenEnumModule] and [JsonFieldModule], plus [TristateModule] when
         * [registerTristateModule] is `true`, on it) instead of throwing. In that fallback the caller's
         * instance *is* mutated by the module registration.
         * Modules registered on [mapper] *after* this call are not reflected in the copy — register
         * them before calling [create], or register them on the returned serde's [mapper] before the
         * serde first handles that type (Jackson caches resolved serializers and deserializers per
         * type).
         *
         * ## Tristate PATCH semantics
         *
         * [org.dexpace.sdk.core.serde.Tristate] PATCH fields **require** [TristateModule] to be
         * registered on the underlying mapper. Without it, [org.dexpace.sdk.core.serde.Tristate.Absent]
         * and [org.dexpace.sdk.core.serde.Tristate.Null] are indistinguishable on the wire — both
         * serialize to a non-absent representation, silently corrupting `PATCH` payloads. By default,
         * [create] registers [TristateModule] automatically — on the defensive copy, or on the supplied
         * mapper itself in the subclass fallback described above.
         *
         * Pass `registerTristateModule = false` only when the caller's mapper already carries a
         * manually-registered [TristateModule] (or a compatible substitute) and a second
         * registration is undesirable.
         *
         * ## Open enums
         *
         * [OpenEnumModule] is always registered on the engine, so [org.dexpace.sdk.core.serde.OpenEnum]
         * subtypes travel as their raw JSON string instead of being bound as beans. With Jackson's
         * default `IGNORE_DUPLICATE_MODULE_REGISTRATIONS`, a mapper that already carries the module
         * is unaffected by the repeat registration.
         *
         * Jackson consults the most recently registered module first, so when [mapper] does not
         * already carry [OpenEnumModule], the one registered here takes precedence over any
         * `OpenEnum` (de)serializer [mapper]'s own modules provide. To customise one open-enum type,
         * annotate it with `@JsonSerialize` / `@JsonDeserialize(using = ...)`, which Jackson checks
         * before module handlers, or register the custom module on the returned serde's [mapper]
         * before the serde first handles that type (Jackson caches resolved serializers and
         * deserializers per type).
         *
         * ## JsonField and JsonValue
         *
         * [JsonFieldModule] is always registered: [org.dexpace.sdk.core.serde.JsonField] and
         * [org.dexpace.sdk.core.serde.JsonValue] have no other Jackson wiring, and registering it again
         * on a mapper that already has it is harmless (a no-op under Jackson's default duplicate-module
         * handling).
         *
         * As with [OpenEnumModule], when [mapper] does not already carry [JsonFieldModule], the one
         * registered here takes precedence over any `JsonField` or `JsonValue` (de)serializer [mapper]'s own
         * modules provide. To customise them, annotate the property with `@JsonSerialize` /
         * `@JsonDeserialize(using = ...)`, which Jackson checks before module handlers, or register the
         * custom module on the returned serde's [mapper] before the serde first handles that type
         * (Jackson caches resolved serializers and deserializers per type).
         *
         * The caller-owned-stream contract on [Serde.encode] and [Serde.decode] holds regardless of
         * the mapper's `AUTO_CLOSE_TARGET`/`AUTO_CLOSE_SOURCE` settings: each call drives a per-call
         * generator/parser with auto-close disabled, so the caller's [OutputStream]/[InputStream] is
         * left open.
         *
         * @param mapper The mapper to copy and use as the serialization engine.
         * @param registerTristateModule When `true` (the default), [TristateModule] is registered on the
         *   engine ([mapper]'s defensive copy, or [mapper] itself in the subclass fallback). Pass
         *   `false` when the caller has already registered the module or a compatible substitute.
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            mapper: ObjectMapper,
            registerTristateModule: Boolean = true,
        ): JacksonSerde {
            val engine =
                try {
                    mapper.copy()
                } catch (_: IllegalStateException) {
                    // ObjectMapper.copy() throws for a subclass that does not override copy(). Rather than
                    // fail construction, fall back to the supplied mapper, which we then mutate by registering
                    // the SDK modules (TristateModule only when requested), as documented above.
                    mapper
                }
            engine.registerModule(JsonFieldModule())
            if (registerTristateModule) engine.registerModule(TristateModule())
            engine.registerModule(OpenEnumModule())
            return JacksonSerde(engine)
        }
    }
}

/**
 * Run an encode [block], translating any Jackson [JsonProcessingException] into a
 * [SerializationException] so no `com.fasterxml.*` type escapes the `Serde` SPI.
 */
private inline fun <T> translateSerializationExceptions(block: () -> T): T =
    try {
        block()
    } catch (e: JsonProcessingException) {
        throw SerializationException(e.originalMessage ?: e.message, e)
    }

/**
 * Run a decode [block], translating any Jackson [JsonProcessingException] into a
 * [DeserializationException] so no `com.fasterxml.*` type escapes the `Serde` SPI.
 */
private inline fun <T> translateDeserializationExceptions(block: () -> T): T =
    try {
        block()
    } catch (e: JsonProcessingException) {
        throw DeserializationException(e.originalMessage ?: e.message, e)
    }

/**
 * Decodes [input] with [read], leaving it open: the caller owns closing it, so a per-call parser reads it with
 * `AUTO_CLOSE_SOURCE` off, as a caller-supplied mapper (see [JacksonSerde.create]) may have it on and is not mutated.
 *
 * An [IOException] that [input] itself threw is rethrown unwrapped (`SERDE-12`). Jackson lets most of them through but
 * wraps one raised while it reads an element of a collection, a map or an array in a [JsonProcessingException].
 * Conversely, a [CharConversionException] synthesized by Jackson's encoding detector (such as malformed UCS-4 byte
 * order marks) when [input] itself did not fail is translated into a [DeserializationException].
 */
private inline fun <T : Any> ObjectMapper.decodeStream(
    input: InputStream,
    typeName: String,
    read: (JsonParser) -> T?,
): T {
    val source = FailureRecordingInputStream(input)
    return try {
        translateDeserializationExceptions {
            createParser(source).disable(JsonParser.Feature.AUTO_CLOSE_SOURCE).use { parser ->
                requireNonNull(read(parser), typeName)
            }
        }
    } catch (e: DeserializationException) {
        throw source.failure ?: e
    } catch (e: CharConversionException) {
        throw source.failure ?: DeserializationException(e.message, e)
    }
}

/** Remembers the [failure] of a read of [input], to tell it from what Jackson or a model threw. */
private class FailureRecordingInputStream(input: InputStream) : FilterInputStream(input) {
    var failure: IOException? = null
        private set

    override fun read(): Int = recording { `in`.read() }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = recording { `in`.read(b, off, len) }

    private inline fun recording(read: () -> Int): Int =
        try {
            read()
        } catch (e: IOException) {
            failure = e
            throw e
        }
}

/** Remembers the [failure] of a write to [output], to tell it from what Jackson or a model threw. */
private class FailureRecordingOutputStream(output: OutputStream) : FilterOutputStream(output) {
    var failure: IOException? = null
        private set

    override fun write(b: Int) {
        recording { out.write(b) }
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        recording { out.write(b, off, len) }
    }

    override fun flush() {
        recording { out.flush() }
    }

    private inline fun recording(write: () -> Unit) {
        try {
            write()
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }
}

/**
 * Guards the non-null return contract of [Serde.decode]. Jackson's `readValue` yields `null` when
 * the document is the JSON literal `null`; convert it here into a [DeserializationException] naming
 * [typeName].
 */
private fun <T : Any> requireNonNull(
    value: T?,
    typeName: String,
): T =
    value
        ?: throw DeserializationException(
            "Decoded a null value for $typeName; the input was the JSON literal null.",
        )
