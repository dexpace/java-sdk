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
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Deserializer
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.Serializer
import org.dexpace.sdk.core.serde.TypeRef
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Jackson-backed implementation of [Serde]. Bundles a [Serializer] and [Deserializer] that
 * delegate to a single [ObjectMapper], so the SDK's request and response pipelines can pull
 * one injection point and round-trip values without library types leaking past the seam.
 *
 * The mapper itself is constructed via [JacksonObjectMappers.defaultObjectMapper] (which sets
 * the SDK-correct defaults — see that file's KDoc) when callers use [withDefaults]; consumers
 * with bespoke serialization needs can pass their own pre-configured [ObjectMapper] instead.
 *
 * ## Type erasure and `T`
 *
 * Jackson's `readValue` requires runtime type information to materialize parametric types
 * (`List<MyDto>`, `Map<String, OtherDto>`, ...). The [Deserializer.deserialize] overloads inherited
 * from `sdk-core` carry an explicit `Class<T>` token (and a reified extension that forwards it), so
 * **non-parametric** targets materialize as their real type with no unchecked cast. For
 * **parametric** targets a raw `Class` is insufficient — use the [deserializeAs] family below
 * (which accepts a [TypeReference]).
 *
 * ## Thread-safety
 *
 * [ObjectMapper] is documented as thread-safe **after configuration is complete**. Callers that
 * follow the recommended pattern (build mapper once at startup, do not mutate afterwards) can
 * share a single [JacksonSerde] across threads safely.
 */
public class JacksonSerde private constructor(
    /** The underlying Jackson mapper. Exposed for advanced wiring (e.g. registering extra modules). */
    public val mapper: ObjectMapper,
) : Serde {
    override val serializer: Serializer = JacksonSerializer(mapper)
    override val deserializer: Deserializer = JacksonDeserializer(mapper)

    /** JSON is this serde's wire format, so bodies built from it default to `application/json`. */
    override fun contentType(): MediaType = MediaType.APPLICATION_JSON

    /**
     * Deserialize [input] into a value of the type captured by [type]. This overload is the
     * "correct" entry point for parametric or otherwise erased generic targets.
     *
     * @throws DeserializationException if [input] is malformed or does not match [type].
     */
    public fun <T> deserialize(
        input: String,
        type: TypeReference<T>,
    ): T = requireNonNull(translateDeserializationExceptions { mapper.readValue(input, type) }, type.type.typeName)

    /**
     * Deserialize from a [ByteArray]. See [deserialize] for type-reference rationale.
     *
     * @throws DeserializationException if [input] is malformed or does not match [type].
     */
    public fun <T> deserialize(
        input: ByteArray,
        type: TypeReference<T>,
    ): T = requireNonNull(translateDeserializationExceptions { mapper.readValue(input, type) }, type.type.typeName)

    /**
     * Deserialize by streaming from [inputStream]. The implementation reads to EOF but does
     * **not** close the stream — the caller retains ownership.
     *
     * @throws DeserializationException if the payload is malformed or does not match [type].
     */
    public fun <T> deserialize(
        inputStream: InputStream,
        type: TypeReference<T>,
    ): T = mapper.decodeStream(inputStream, type.type.typeName) { mapper.readValue(it, type) }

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
         * them before calling [create], or register them on the returned serde's [mapper].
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
         * before module handlers, or register the custom module on the returned serde's [mapper].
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
         * custom module on the returned serde's [mapper].
         *
         * The caller-owned-stream contract on [Serializer.serialize] / [Deserializer.deserialize]
         * holds regardless of the mapper's `AUTO_CLOSE_TARGET`/`AUTO_CLOSE_SOURCE` settings: the
         * stream overloads drive a per-call generator/parser with auto-close disabled, so the
         * caller's [OutputStream]/[InputStream] is left open.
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
 * Jackson-backed [Serializer] writing to strings, byte arrays, or output streams.
 *
 * `internal` — not meant for direct consumption; clients pull the [Serde] facade.
 */
internal class JacksonSerializer internal constructor(
    private val mapper: ObjectMapper,
) : Serializer {
    /** @throws SerializationException if [input] cannot be encoded. */
    override fun serialize(input: Any): String =
        translateSerializationExceptions { mapper.writeValueAsString(input) }

    /** @throws SerializationException if [input] cannot be encoded. */
    override fun serializeToByteArray(input: Any): ByteArray =
        translateSerializationExceptions { mapper.writeValueAsBytes(input) }

    /** @throws SerializationException if [input] cannot be encoded. */
    override fun serialize(
        input: Any,
        outputStream: OutputStream,
    ) {
        // The caller owns closing the stream. AUTO_CLOSE_TARGET is disabled on the per-call
        // generator instance (not the shared factory), so the caller-supplied mapper is never
        // mutated and the stream is left open after close()/flush — see JacksonSerde.create(...).
        val generator = mapper.factory.createGenerator(outputStream).disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET)
        generator.use { gen ->
            translateSerializationExceptions { mapper.writeValue(gen, input) }
        }
    }

    /**
     * @throws IndexOutOfBoundsException for a bad [offset] or overflow (thrown unwrapped, outside
     *   the encode wrapper).
     * @throws SerializationException if [input] cannot be encoded.
     */
    override fun serialize(
        input: Any,
        buffer: ByteArray,
        offset: Int,
    ): Int {
        // Render to bytes then memcpy into the caller's buffer at [offset], returning the count so
        // the caller can slice the valid prefix. Overflow / bad offset throws IndexOutOfBoundsException
        // per the Serializer contract; bounds-check is cheap — and stays outside the encode wrapper so
        // a bounds error is never re-wrapped as a SerializationException.
        if (offset !in 0..buffer.size) {
            throw IndexOutOfBoundsException(
                "offset $offset out of bounds for buffer of size ${buffer.size}.",
            )
        }
        val encoded = translateSerializationExceptions { mapper.writeValueAsBytes(input) }
        val remaining = buffer.size - offset
        if (encoded.size > remaining) {
            throw IndexOutOfBoundsException(
                "Encoded payload (${encoded.size} bytes) exceeds remaining buffer space " +
                    "($remaining bytes from offset $offset).",
            )
        }
        System.arraycopy(encoded, 0, buffer, offset, encoded.size)
        return encoded.size
    }
}

/**
 * Jackson-backed [Deserializer] reading from strings, byte arrays, or input streams.
 *
 * Each overload binds the target type via the caller-supplied [Class] token (`readValue(input,
 * type)`), so there is no unchecked cast and a non-parametric DTO materializes as its real type.
 * Parametric targets (`List<MyDto>`) need a [TypeReference]; use [JacksonSerde.deserialize].
 *
 * `internal` for the same reason as [JacksonSerializer].
 */
internal class JacksonDeserializer internal constructor(
    private val mapper: ObjectMapper,
) : Deserializer {
    /** @throws DeserializationException if [input] is malformed or does not match [type]. */
    override fun <T> deserialize(
        input: String,
        type: Class<T>,
    ): T = requireNonNull(translateDeserializationExceptions { mapper.readValue(input, type) }, type.typeName)

    /** @throws DeserializationException if [input] is malformed or does not match [type]. */
    override fun <T> deserialize(
        input: ByteArray,
        type: Class<T>,
    ): T = requireNonNull(translateDeserializationExceptions { mapper.readValue(input, type) }, type.typeName)

    /** @throws DeserializationException if the payload is malformed or does not match [type]. */
    override fun <T> deserialize(
        inputStream: InputStream,
        type: Class<T>,
    ): T = mapper.decodeStream(inputStream, type.typeName) { mapper.readValue(it, type) }

    /**
     * Resolves the parametric target via `mapper.constructType(ref.type)`, so a `List<MyDto>` decodes
     * with its element type intact — no Jackson type needed at the call site.
     *
     * @throws DeserializationException if [input] is malformed or does not match [ref].
     */
    override fun <T> deserialize(
        input: String,
        ref: TypeRef<T>,
    ): T =
        requireNonNull(
            translateDeserializationExceptions { mapper.readValue(input, mapper.constructType(ref.type)) },
            ref.type.typeName,
        )

    /**
     * Byte-array counterpart to the string [TypeRef] overload; resolves the parametric target via
     * `mapper.constructType(ref.type)` so a `List<MyDto>` decodes with its element type intact.
     *
     * @throws DeserializationException if [input] is malformed or does not match [ref].
     */
    override fun <T> deserialize(
        input: ByteArray,
        ref: TypeRef<T>,
    ): T =
        requireNonNull(
            translateDeserializationExceptions { mapper.readValue(input, mapper.constructType(ref.type)) },
            ref.type.typeName,
        )

    /**
     * Streaming counterpart to the string [TypeRef] overload. Reads to EOF but does **not** close the
     * stream — the caller retains ownership.
     *
     * @throws DeserializationException if the payload is malformed or does not match [ref].
     */
    override fun <T> deserialize(
        inputStream: InputStream,
        ref: TypeRef<T>,
    ): T = mapper.decodeStream(inputStream, ref.type.typeName) { mapper.readValue(it, mapper.constructType(ref.type)) }
}

/**
 * Run an encode [block], translating any Jackson [JsonProcessingException] into a
 * [SerializationException] so no `com.fasterxml.*` type escapes the `Serde` SPI. The original
 * Jackson failure is chained as the cause.
 *
 * [JsonProcessingException] is the root of Jackson's databind/streaming failure hierarchy and a
 * subtype of [IOException]; catching it specifically leaves a genuine stream [IOException] (a real
 * write failure, not a serde problem) to propagate untouched, matching the caller-owned-stream
 * contract on [Serializer.serialize].
 */
private inline fun <T> translateSerializationExceptions(block: () -> T): T =
    try {
        block()
    } catch (e: JsonProcessingException) {
        throw SerializationException(e.originalMessage ?: e.message, e)
    }

/**
 * Run a decode [block], translating any Jackson [JsonProcessingException] into a
 * [DeserializationException] so no `com.fasterxml.*` type escapes the `Serde` SPI. The original
 * Jackson failure is chained as the cause.
 *
 * As with [translateSerializationExceptions], only [JsonProcessingException] (malformed input, shape/type mismatch) is
 * wrapped; a genuine stream [IOException] propagates unchanged so existing `catch (IOException)`
 * sites on the read path keep working (see [decodeStream] for one Jackson itself wraps).
 */
private inline fun <T> translateDeserializationExceptions(block: () -> T): T =
    try {
        block()
    } catch (e: JsonProcessingException) {
        throw DeserializationException(e.originalMessage ?: e.message, e)
    }

/**
 * Decodes [input] with [read], leaving it open: the caller owns closing it, so a per-call parser reads it with
 * AUTO_CLOSE_SOURCE off, as a caller-supplied mapper (see [JacksonSerde.create]) may have it on and is not mutated.
 *
 * An [IOException] that [input] itself threw is rethrown unwrapped (SERDE-12). Jackson lets most of them through but
 * wraps one raised while it reads an element of a collection, a map or an array in a [JsonProcessingException].
 */
private inline fun <T> ObjectMapper.decodeStream(
    input: InputStream,
    typeName: String,
    read: (JsonParser) -> T,
): T {
    val source = FailureRecordingInputStream(input)
    return factory.createParser(source).disable(JsonParser.Feature.AUTO_CLOSE_SOURCE).use { parser ->
        try {
            requireNonNull(translateDeserializationExceptions { read(parser) }, typeName)
        } catch (e: DeserializationException) {
            throw source.failure ?: e
        }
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

/**
 * Guards the non-null return contract of the `deserialize` overloads. Jackson's
 * `readValue` yields a Java `null` when the document is the JSON literal `null`; left unchecked that
 * `null` flows through the non-null generic `T` return and detonates as a `NullPointerException` far
 * from the decode site. Convert it here into a [DeserializationException] naming [typeName], so the
 * failure is reported where it happens and callers catch the SDK's stable serde type.
 */
private fun <T> requireNonNull(
    value: T?,
    typeName: String,
): T =
    value
        ?: throw DeserializationException(
            "Decoded a null value for $typeName; the input was the JSON literal null.",
        )
