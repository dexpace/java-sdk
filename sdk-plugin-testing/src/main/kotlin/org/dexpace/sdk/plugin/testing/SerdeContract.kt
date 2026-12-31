/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.JsonValue
import org.dexpace.sdk.core.serde.OpenEnum
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.serde.encodeToBytes
import org.dexpace.sdk.core.serde.typeRef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Conformance contract for [Serde] implementations.
 *
 * Subclasses supply the codec under test via [serde] and may override [declaredTypeCases] to supply
 * adapter-annotated polymorphic models (for example Jackson `@JsonTypeInfo` hierarchies,
 * `HashMap.values()` views, and polymorphic `Tristate` / `JsonField` payloads) plus optional
 * format-specific failure inputs.
 */
@Suppress("MagicNumber")
public abstract class SerdeContract {
    /** Returns the [Serde] implementation under test. */
    protected abstract fun serde(): Serde

    /**
     * One encode-then-decode case verifying that encoding [value] with [encodeType] produces wire
     * bytes that decode with [decodeType] to [expected].
     */
    public class RoundTripCase<E : Any, D : Any>(
        public val name: String,
        public val value: E,
        public val encodeType: TypeRef<E>,
        public val decodeType: TypeRef<D>,
        public val expected: D,
    ) {
        public companion object {
            /** Convenience factory when encode and decode share one [type] and [value]. */
            @JvmStatic
            public fun <T : Any> sameType(
                name: String,
                value: T,
                type: TypeRef<T>,
            ): RoundTripCase<T, T> = RoundTripCase(name, value, type, type, value)
        }
    }

    /**
     * Additional adapter-annotated declared-type round-trip cases (for example polymorphic
     * hierarchies, container views, and polymorphic `Tristate` / `JsonField` models).
     */
    protected open fun declaredTypeCases(): List<RoundTripCase<*, *>> = emptyList()

    /** Malformed wire bytes that must fail [Serde.decode] with [DeserializationException]. */
    protected open fun malformedPayload(): ByteArray = "{not-valid-json".toByteArray(Charsets.UTF_8)

    /** A wire null document that must fail [Serde.decode] with [DeserializationException]. */
    protected open fun nullDocument(): ByteArray = "null".toByteArray(Charsets.UTF_8)

    /**
     * A value paired with its [TypeRef] that [Serde.encode] cannot represent and must reject with
     * [SerializationException], or `null` to skip this check.
     */
    protected open fun unencodableValue(): Pair<Any, TypeRef<Any>>? =
        SelfCycle().also { it.self = it } to TypeRef.of(Any::class.java)

    /** Plain DTO used across core contract tests. */
    public data class SampleItem(
        public val name: String,
        public val count: Int,
    )

    /** Sealed interface without properties for runtime-specialization checks. */
    public sealed interface Marker

    /** Concrete [Marker] subtype carrying a property. */
    public data class Tagged(
        public val tag: String,
    ) : Marker

    /** Base class whose concrete subtype adds fields that static typing would drop. */
    public open class Base(
        public open val id: String,
    ) {
        override fun equals(other: Any?): Boolean = other is Base && javaClass == other.javaClass && id == other.id

        override fun hashCode(): Int = id.hashCode()
    }

    /** Subclass of [Base] carrying an extra field. */
    public class Sub(
        id: String,
        public val extra: String,
    ) : Base(id) {
        override fun equals(other: Any?): Boolean = other is Sub && id == other.id && extra == other.extra

        override fun hashCode(): Int = 31 * id.hashCode() + extra.hashCode()
    }

    /** Generic envelope used to test declared generic parameters and subclass fields. */
    public open class Envelope<T : Any>(
        public val item: T,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Envelope<*> && javaClass == other.javaClass && item == other.item

        override fun hashCode(): Int = item.hashCode()
    }

    /** Subclass of [Envelope] carrying an extra field alongside the generic item. */
    public class ExtendedEnvelope<T : Any>(
        item: T,
        public val note: String,
    ) : Envelope<T>(item) {
        override fun equals(other: Any?): Boolean =
            other is ExtendedEnvelope<*> && item == other.item && note == other.note

        override fun hashCode(): Int = 31 * item.hashCode() + note.hashCode()
    }

    /** Patch model exercising all three [Tristate] states. */
    public data class TristatePatch(
        public val kept: Tristate<String> = Tristate.Absent,
        public val cleared: Tristate<String> = Tristate.Absent,
        public val updated: Tristate<String> = Tristate.Absent,
    )

    /** Forward-compatible model exercising [JsonField] and [JsonValue]. */
    public data class ForwardModel(
        public val count: JsonField<Int> = JsonField.Absent,
        public val note: JsonField<String> = JsonField.Absent,
        public val missing: JsonField<String> = JsonField.Absent,
        public val extra: Map<String, JsonValue> = emptyMap(),
    )

    /** Sample [OpenEnum] whose `of(String)` returns canonical singletons for known values. */
    public class ContractTier private constructor(
        rawValue: String,
    ) : OpenEnum<ContractTier.Known, ContractTier.Value>(rawValue, DESCRIPTOR) {
        /** Known tiers. */
        public enum class Known(public val wireValue: String) {
            GOLD("gold"),
            SILVER("silver"),
        }

        /** Total value enum mirroring [Known] plus [UNKNOWN]. */
        public enum class Value {
            GOLD,
            SILVER,
            UNKNOWN,
        }

        public companion object {
            private val DESCRIPTOR = Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }

            /** Canonical gold singleton. */
            @JvmField
            public val GOLD: ContractTier = ContractTier("gold")

            /** Canonical silver singleton. */
            @JvmField
            public val SILVER: ContractTier = ContractTier("silver")

            /** Builds or looks up a [ContractTier] by wire value. */
            @JvmStatic
            public fun of(value: String): ContractTier =
                when (value) {
                    "gold" -> GOLD
                    "silver" -> SILVER
                    else -> ContractTier(value)
                }
        }
    }

    /** Model carrying an [OpenEnum] value and an [OpenEnum]-keyed map. */
    public data class TierHolder(
        public val tier: ContractTier,
        public val quotas: Map<ContractTier, Int>,
    )

    /** Self-referential graph used as a default unencodable input. */
    public class SelfCycle {
        public var self: SelfCycle? = null
    }

    @Test
    public fun mediaTypeIsDeclared() {
        val mt = serde().mediaType
        assertTrue(mt.type.isNotBlank())
        assertTrue(mt.subtype.isNotBlank())
    }

    @Test
    public fun roundTripPlainModel() {
        val s = serde()
        val item = SampleItem("widget", 42)
        val type = TypeRef.of(SampleItem::class.java)
        val bytes = s.encodeToBytes(item, type)
        assertTrue(bytes.isNotEmpty())
        assertEquals(item, s.decode(bytes, type))
    }

    @Test
    public fun roundTripCollectionsAndMapsWithCapturedAndConstructedTypeRefs() {
        val s = serde()
        val items = listOf(SampleItem("a", 1), SampleItem("b", 2))
        val capturedList = typeRef<List<SampleItem>>()
        val builtList = TypeRef.listOf(TypeRef.of(SampleItem::class.java))
        val listBytes = s.encodeToBytes(items, capturedList)
        assertEquals(items, s.decode(listBytes, capturedList))
        assertEquals(items, s.decode(listBytes, builtList))

        val map = mapOf("first" to SampleItem("a", 1), "second" to SampleItem("b", 2))
        val capturedMap = typeRef<Map<String, SampleItem>>()
        val builtMap = TypeRef.mapOf(TypeRef.of(String::class.java), TypeRef.of(SampleItem::class.java))
        val mapBytes = s.encodeToBytes(map, builtMap)
        assertEquals(map, s.decode(mapBytes, capturedMap))
        assertEquals(map, s.decode(mapBytes, builtMap))

        val envelope = Envelope(SampleItem("wrapped", 9))
        val envType =
            TypeRef.parameterized<Envelope<SampleItem>>(
                Envelope::class.java,
                TypeRef.of(SampleItem::class.java),
            )
        assertEquals(envelope, s.decode(s.encodeToBytes(envelope, envType), envType))
    }

    @Test
    public fun encodeAndDecodeDoNotCloseCallerStreams() {
        val s = serde()
        val item = SampleItem("streamed", 3)
        val type = TypeRef.of(SampleItem::class.java)
        val outBacking = ByteArrayOutputStream()
        val outCloses = AtomicInteger(0)
        val trackedOut =
            object : OutputStream() {
                override fun write(b: Int) {
                    outBacking.write(b)
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    outBacking.write(b, off, len)
                }

                override fun close() {
                    outCloses.incrementAndGet()
                }
            }

        s.encode(item, type, trackedOut)
        assertEquals(0, outCloses.get(), "Serde.encode must not close caller OutputStream")

        val inCloses = AtomicInteger(0)
        val trackedIn =
            object : InputStream() {
                private val delegate = ByteArrayInputStream(outBacking.toByteArray())

                override fun read(): Int = delegate.read()

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = delegate.read(b, off, len)

                override fun close() {
                    inCloses.incrementAndGet()
                }
            }

        assertEquals(item, s.decode(trackedIn, type))
        assertEquals(0, inCloses.get(), "Serde.decode must not close caller InputStream")
    }

    @Test
    public fun streamWriteFailurePropagatesOriginalIoException() {
        val s = serde()
        val boom = IOException("sink disconnected")
        val failingOut =
            object : OutputStream() {
                override fun write(b: Int): Unit = throw boom

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Unit = throw boom
            }

        val thrown =
            assertThrows(IOException::class.java) {
                s.encode(SampleItem("x", 1), TypeRef.of(SampleItem::class.java), failingOut)
            }
        assertSame(boom, thrown)
    }

    @Test
    public fun streamReadFailureAtStartAndInsideListPropagatesOriginalIoException() {
        val s = serde()
        val startBoom = IOException("stream broke at byte 0")
        val failingStart =
            object : InputStream() {
                override fun read(): Int = throw startBoom

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = throw startBoom
            }
        val thrownStart =
            assertThrows(IOException::class.java) {
                s.decode(failingStart, TypeRef.of(SampleItem::class.java))
            }
        assertSame(startBoom, thrownStart)

        // Encode a two-element list and slice inside the second element so codecs that wrap mid-element
        // I/O errors (e.g. Jackson's JsonMappingException.wrapWithPath) are caught unless unwrapped.
        val listType = TypeRef.listOf(TypeRef.of(SampleItem::class.java))
        val validBytes = s.encodeToBytes(listOf(SampleItem("first", 1), SampleItem("second", 2)), listType)
        val cut = (validBytes.size * 3) / 4
        val midBoom = IOException("connection reset inside list")
        val midStream =
            object : InputStream() {
                private var offset = 0

                override fun read(): Int {
                    if (offset >= cut) throw midBoom
                    return validBytes[offset++].toInt() and 0xFF
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (offset >= cut) throw midBoom
                    val count = minOf(len, cut - offset)
                    System.arraycopy(validBytes, offset, b, off, count)
                    offset += count
                    return count
                }
            }

        val thrownMid =
            assertThrows(IOException::class.java) {
                s.decode(midStream, listType)
            }
        assertSame(midBoom, thrownMid)
    }

    @Test
    public fun malformedPayloadThrowsDeserializationException() {
        val ex =
            assertThrows(DeserializationException::class.java) {
                serde().decode(malformedPayload(), TypeRef.of(SampleItem::class.java))
            }
        assertNotNull(ex.cause)
    }

    @Test
    public fun nullDocumentThrowsDeserializationException() {
        assertThrows(DeserializationException::class.java) {
            serde().decode(nullDocument(), TypeRef.of(SampleItem::class.java))
        }
    }

    @Test
    public fun unencodableValueThrowsSerializationException() {
        val pair = unencodableValue() ?: return
        assertThrows(SerializationException::class.java) {
            serde().encodeToBytes(pair.first, pair.second)
        }
    }

    @Test
    public fun sealedInterfaceWithoutPropertiesEncodesRuntimeSubclass() {
        val s = serde()
        val tagged: Marker = Tagged("ok")
        val bytes = s.encodeToBytes(tagged, TypeRef.of(Marker::class.java))
        assertEquals(Tagged("ok"), s.decode(bytes, TypeRef.of(Tagged::class.java)))
    }

    @Test
    public fun subclassFieldsSurviveInsideListMapAndGenericEnvelope() {
        val s = serde()

        val listOfBase: List<Base> = listOf(Sub("a", "extra-1"))
        val listBytes = s.encodeToBytes(listOfBase, TypeRef.listOf(TypeRef.of(Base::class.java)))
        assertEquals(listOf(Sub("a", "extra-1")), s.decode(listBytes, TypeRef.listOf(TypeRef.of(Sub::class.java))))

        val mapOfBase: Map<String, Base> = mapOf("k" to Sub("b", "extra-2"))
        val mapBytes =
            s.encodeToBytes(mapOfBase, TypeRef.mapOf(TypeRef.of(String::class.java), TypeRef.of(Base::class.java)))
        assertEquals(
            mapOf("k" to Sub("b", "extra-2")),
            s.decode(mapBytes, TypeRef.mapOf(TypeRef.of(String::class.java), TypeRef.of(Sub::class.java))),
        )

        val envelope: Envelope<Base> = ExtendedEnvelope(Sub("c", "extra-3"), "note-3")
        val envType = TypeRef.parameterized<Envelope<Base>>(Envelope::class.java, TypeRef.of(Base::class.java))
        val extType =
            TypeRef.parameterized<ExtendedEnvelope<Sub>>(ExtendedEnvelope::class.java, TypeRef.of(Sub::class.java))
        val envBytes = s.encodeToBytes(envelope, envType)
        assertEquals(ExtendedEnvelope(Sub("c", "extra-3"), "note-3"), s.decode(envBytes, extType))
    }

    @Test
    public fun tristateAbsentNullAndPresentRoundTrip() {
        val s = serde()
        val patch =
            TristatePatch(
                kept = Tristate.Absent,
                cleared = Tristate.Null,
                updated = Tristate.Present("new-value"),
            )
        val type = TypeRef.of(TristatePatch::class.java)
        val bytes = s.encodeToBytes(patch, type)
        val wire = bytes.decodeToString()
        assertFalse(wire.contains("\"kept\""), "Tristate.Absent must be omitted: $wire")
        assertEquals(patch, s.decode(bytes, type))
    }

    @Test
    public fun jsonFieldAndJsonValueRoundTrip() {
        val s = serde()
        val type = TypeRef.of(ForwardModel::class.java)
        val wire = """{"count":7,"note":{"unexpected":1e400},"extra":{"big":9007199254740993}}"""
        val decoded = s.decode(wire.toByteArray(Charsets.UTF_8), type)
        assertEquals(JsonField.known(7), decoded.count)
        assertTrue(decoded.note.isRaw)
        assertTrue(decoded.missing.isAbsent)
        assertEquals(JsonValue.JsonNumber.of("9007199254740993"), decoded.extra["big"])
        assertEquals(wire, s.encodeToBytes(decoded, type).decodeToString())
    }

    @Test
    public fun openEnumValuesAndMapKeysRoundTrip() {
        val s = serde()
        val holder =
            TierHolder(
                tier = ContractTier.of("platinum"),
                quotas = linkedMapOf(ContractTier.GOLD to 100, ContractTier.of("platinum") to 500),
            )
        val type = TypeRef.of(TierHolder::class.java)
        val decoded = s.decode(s.encodeToBytes(holder, type), type)
        assertEquals(holder, decoded)
        assertTrue(decoded.tier.isUnknown)
        val goldKey = decoded.quotas.keys.first { it.rawValue == "gold" }
        assertSame(ContractTier.GOLD, goldKey, "OpenEnum map keys must be constructed via of(String)")
    }

    @Test
    public fun declaredTypePolymorphicRoundTrips() {
        val s = serde()
        for (case in declaredTypeCases()) {
            runCase(s, case)
        }
    }

    private fun <E : Any, D : Any> runCase(
        serde: Serde,
        case: RoundTripCase<E, D>,
    ) {
        val bytes = serde.encodeToBytes(case.value, case.encodeType)
        val decoded = serde.decode(bytes, case.decodeType)
        assertEquals(
            case.expected,
            decoded,
            "Round-trip failed for '${case.name}' (wire=${bytes.decodeToString()})",
        )
    }
}
