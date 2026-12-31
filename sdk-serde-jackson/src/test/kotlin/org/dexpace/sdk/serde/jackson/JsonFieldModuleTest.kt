/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.annotation.JsonAnyGetter
import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonIdentityInfo
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyOrder
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonUnwrapped
import com.fasterxml.jackson.annotation.Nulls
import com.fasterxml.jackson.annotation.ObjectIdGenerators
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.Version
import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonMappingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.annotation.JsonPOJOBuilder
import com.fasterxml.jackson.databind.annotation.JsonSerialize
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.util.TokenBuffer
import com.fasterxml.jackson.module.kotlin.KotlinModule
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.JsonValue
import org.dexpace.sdk.core.serde.Tristate
import org.junit.jupiter.api.Timeout
import java.io.InterruptedIOException
import java.math.BigDecimal
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JsonFieldModuleTest {
    data class Holder(val x: JsonField<String> = JsonField.Absent)

    data class IntHolder(val n: JsonField<Int> = JsonField.Absent)

    data class DecimalHolder(val d: JsonField<BigDecimal> = JsonField.Absent)

    data class AnyHolder(val v: JsonField<Any> = JsonField.Absent)

    data class Inner(val k: String)

    data class NestedHolder(val inner: JsonField<Inner> = JsonField.Absent)

    /** Bound through the Kotlin creator with no defaults, so a missing key hits the absent-value hook. */
    data class CreatorBound(val name: JsonField<String>, val count: JsonField<Int>)

    class AnnotatedCreator
        @JsonCreator
        constructor(
            @param:JsonProperty("value") val value: JsonField<String>,
        )

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(
        JsonSubTypes.Type(value = Dog::class, name = "dog"),
        JsonSubTypes.Type(value = Cat::class, name = "cat"),
    )
    sealed class Animal

    data class Dog(val name: String) : Animal()

    data class Cat(val lives: Int) : Animal()

    data class Zoo(
        val pet: JsonField<Animal> = JsonField.Absent,
        val pets: JsonField<List<Animal>> = JsonField.Absent,
    )

    data class Formatted(
        @get:JsonFormat(shape = JsonFormat.Shape.STRING) val id: JsonField<Long> = JsonField.Absent,
    )

    abstract class Shapeless

    data class Broken(val shape: JsonField<Shapeless> = JsonField.Absent)

    /** A model that captures unknown members through the any-setter and re-emits them. */
    class Envelope
        @JsonCreator
        constructor(
            @param:JsonProperty("id") val id: JsonField<Long>,
        ) {
            private val extra = LinkedHashMap<String, JsonValue>()

            @JsonAnySetter
            fun put(
                name: String,
                value: JsonValue,
            ) {
                extra[name] = value
            }

            @JsonAnyGetter
            fun extra(): Map<String, JsonValue> = extra
        }

    data class Bag(val extra: Map<String, JsonValue> = emptyMap())

    data class RequiredRaw(val any: JsonValue)

    data class ObjHolder(val obj: JsonValue.JsonObject? = null)

    data class Duo(val a: JsonField<String> = JsonField.Absent, val b: JsonField<String> = JsonField.Absent)

    data class Outer(
        @get:JsonUnwrapped(prefix = "p_") val inner: Duo,
    )

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder("a", "b")
    data class Row(val a: JsonField<String> = JsonField.Absent, val b: JsonField<String> = JsonField.Absent)

    data class DoubleHolder(val d: JsonField<Double> = JsonField.Absent)

    data class FloatHolder(val f: JsonField<Float> = JsonField.Absent)

    data class BigIntegerHolder(val b: JsonField<BigInteger> = JsonField.Absent)

    data class Event(val t: JsonField<Instant> = JsonField.Absent, val other: String? = null)

    data class Shelter(val pets: JsonField<List<JsonField<Animal>>> = JsonField.Absent)

    data class Kennel(val byName: JsonField<Map<String, JsonField<Animal>>> = JsonField.Absent)

    data class Litters(val litters: JsonField<List<JsonField<List<Dog>>>> = JsonField.Absent)

    enum class Color { RED, GREEN }

    data class Paint(val color: JsonField<Color> = JsonField.Absent)

    data class Labels(val labels: Map<String, JsonField<String>> = emptyMap())

    data class SparseLabels(
        @get:JsonInclude(content = JsonInclude.Include.NON_EMPTY)
        val labels: Map<String, JsonField<String>> = emptyMap(),
    )

    data class NullsAsEmpty(
        @param:JsonSetter(nulls = Nulls.AS_EMPTY) val x: JsonField<String> = JsonField.Absent,
    )

    data class Mixed(
        val a: JsonField<String> = JsonField.Absent,
        val pet: JsonField<Animal> = JsonField.Absent,
        val n: JsonField<Double> = JsonField.Absent,
    )

    data class Reading(val d: JsonField<Double> = JsonField.Absent, val other: String? = null)

    data class Span(val d: JsonField<Duration> = JsonField.Absent, val other: String? = null)

    /** Creator-bound like [CreatorBound], but the field itself is declared nullable. */
    data class NullableCreator(val x: JsonField<String>?)

    data class PropertyTyped(
        @field:JsonTypeInfo(use = JsonTypeInfo.Id.CLASS) val x: JsonField<Any> = JsonField.Absent,
    )

    data class Patch(val t: Tristate<String> = Tristate.Absent)

    data class FloatReading(val f: JsonField<Float> = JsonField.Absent, val other: String? = null)

    data class UnwrappedPart(val raw: JsonValue? = null, val n: JsonField<Int> = JsonField.Absent)

    class Unwrapping {
        @JsonUnwrapped
        var part: UnwrappedPart? = null
    }

    @JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator::class, property = "id")
    class Node {
        var id: String? = null
        var label: String? = null
    }

    data class Graph(val first: JsonField<Node> = JsonField.Absent, val nodes: List<Node> = emptyList())

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(JsonSubTypes.Type(value = BadDog::class, name = "dog"))
    sealed class BadAnimal

    /** A malformed date pattern, which Jackson only meets when it resolves the subtype during a read. */
    data class BadDog(
        @field:JsonFormat(pattern = "yyyy-MM-dd'") val born: LocalDate,
    ) : BadAnimal()

    data class BadPet(val pet: JsonField<BadAnimal> = JsonField.Absent)

    data class PlainBadPet(val pet: BadAnimal? = null)

    data class BadWrap(val pet: BadAnimal? = null)

    data class BadWrapHolder(val wrap: JsonField<BadWrap> = JsonField.Absent)

    data class DecimalBox(val d: BigDecimal)

    /** Value-level failures that a collection or bean deserializer wraps in a plain JsonMappingException. */
    data class Wrapped(
        val ts: JsonField<List<Instant>> = JsonField.Absent,
        val ds: JsonField<List<Duration>> = JsonField.Absent,
        val box: JsonField<DecimalBox> = JsonField.Absent,
        val other: String? = null,
    )

    /** Setter-bound; the setter rejects a negative value while the bean is read. */
    class Limits {
        var max: Int = 0
            set(value) {
                require(value >= 0) { "max must not be negative" }
                field = value
            }
    }

    /** The creator-bound twin of [Limits]: its constructor rejects the value. */
    data class CreatorLimits(val max: Int) {
        init {
            require(max >= 0) { "max must not be negative" }
        }
    }

    /** Takes its color by name through a `@JsonSetter`, so an unknown name fails in `Enum.valueOf`. */
    class NamedPaint {
        var color: Color? = null

        @JsonSetter("color")
        fun colorNamed(name: String) {
            color = Color.valueOf(name)
        }
    }

    /** Built through a `@JsonPOJOBuilder` whose `max` rejects a negative value. */
    @JsonDeserialize(builder = BuiltLimits.Builder::class)
    class BuiltLimits(val max: Int) {
        @JsonPOJOBuilder(withPrefix = "")
        class Builder {
            private var max = 0

            fun max(value: Int): Builder =
                apply {
                    require(value >= 0) { "max must not be negative" }
                    max = value
                }

            fun build(): BuiltLimits = BuiltLimits(max)
        }
    }

    /** Collects its members through an any-setter that rejects a negative value. */
    class Counters {
        val counts = LinkedHashMap<String, Int>()

        @JsonAnySetter
        fun put(
            name: String,
            value: Int,
        ) {
            require(value >= 0) { "$name must not be negative" }
            counts[name] = value
        }
    }

    /** Read by a custom deserializer that rejects a negative value with a bare `require`. */
    @JsonDeserialize(using = NonNegative.Reader::class)
    data class NonNegative(val value: Int) {
        class Reader : JsonDeserializer<NonNegative>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): NonNegative {
                val value = p.intValue
                require(value >= 0) { "must not be negative" }
                return NonNegative(value)
            }
        }
    }

    /** Each way a model can reject a value while it is read, followed by a sibling field. */
    data class Rejecting(
        val limits: JsonField<Limits> = JsonField.Absent,
        val limitsList: JsonField<List<Limits>> = JsonField.Absent,
        val creator: JsonField<CreatorLimits> = JsonField.Absent,
        val paint: JsonField<NamedPaint> = JsonField.Absent,
        val built: JsonField<BuiltLimits> = JsonField.Absent,
        val counters: JsonField<Counters> = JsonField.Absent,
        val count: JsonField<NonNegative> = JsonField.Absent,
        val counts: JsonField<List<NonNegative>> = JsonField.Absent,
        val other: String? = null,
    )

    /**
     * Read by a custom deserializer that throws an [Error] for `"error"`, an [IllegalStateException] wrapping
     * an [Error] for `"wrapped"`, and a plain [IllegalStateException] otherwise.
     */
    @JsonDeserialize(using = Faulty.Reader::class)
    class Faulty {
        class Reader : JsonDeserializer<Faulty>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): Faulty =
                when (p.text) {
                    "error" -> throw NotImplementedError("error")
                    "wrapped" -> throw IllegalStateException("wrapped", NotImplementedError("wrapped"))
                    else -> error("fail")
                }
        }
    }

    data class FaultyHolder(val f: JsonField<Faulty> = JsonField.Absent, val other: String? = null)

    /** Setter-bound; Jackson invokes the setter reflectively and wraps the [Error] it throws. */
    class AssertingSetter {
        var max: Int = 0
            set(value) {
                throw AssertionError("setter rejected $value")
            }
    }

    /** Collects its members through an any-setter that Jackson invokes reflectively. */
    class ExhaustedAnySetter {
        @JsonAnySetter
        fun put(
            name: String,
            value: Int,
        ) {
            throw OutOfMemoryError("any-setter exhausted at $name=$value")
        }
    }

    data class FatalHolder(
        val setter: JsonField<AssertingSetter> = JsonField.Absent,
        val anySetter: JsonField<ExhaustedAnySetter> = JsonField.Absent,
        val other: String? = null,
    )

    /** Read by a custom deserializer that is interrupted (`"interrupt"`) or times out (anything else). */
    @JsonDeserialize(using = Interrupted.Reader::class)
    class Interrupted {
        class Reader : JsonDeserializer<Interrupted>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): Interrupted =
                if (p.text == "interrupt") {
                    throw InterruptedIOException("interrupted")
                } else {
                    throw SocketTimeoutException("timed out")
                }
        }
    }

    /** Setter-bound; the setter is interrupted, so Jackson wraps the [InterruptedException]. */
    class InterruptedSetter {
        var max: Int = 0
            set(value) {
                throw InterruptedException("setter interrupted at $value")
            }
    }

    data class InterruptedHolder(
        val i: JsonField<Interrupted> = JsonField.Absent,
        val setter: JsonField<InterruptedSetter> = JsonField.Absent,
        val other: String? = null,
    )

    /** `T`'s deserializer takes the property's `@JsonFormat` only when it is resolved for this property. */
    data class Dated(
        @field:JsonFormat(pattern = "dd/MM/yyyy") val d: JsonField<LocalDate> = JsonField.Absent,
    )

    /** A malformed pattern that `T`'s deserializer rejects when it is resolved for this property. */
    data class BadlyDated(
        @field:JsonFormat(pattern = "yyyy-MM-dd'") val born: JsonField<LocalDate> = JsonField.Absent,
    )

    data class PlainBadlyDated(
        @field:JsonFormat(pattern = "yyyy-MM-dd'") val born: LocalDate? = null,
    )

    /**
     * The property's `@JsonIgnoreProperties` reaches the polymorphic subtype's deserializer only when the
     * element type deserializer is resolved for this property; [plain] is the same annotation on a plain property.
     */
    data class TolerantZoo(
        @field:JsonIgnoreProperties(ignoreUnknown = true) val pet: JsonField<Animal> = JsonField.Absent,
        @field:JsonIgnoreProperties(ignoreUnknown = true) val plain: Animal? = null,
    )

    /** Read by a custom deserializer whose failure has a cause chain that loops back on itself. */
    @JsonDeserialize(using = Looping.Reader::class)
    class Looping {
        class Reader : JsonDeserializer<Looping>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): Looping {
                val outer = IllegalStateException("outer")
                val inner = IllegalArgumentException("inner")
                outer.initCause(inner)
                inner.initCause(outer)
                throw outer
            }
        }
    }

    data class LoopingHolder(val l: JsonField<Looping> = JsonField.Absent, val other: String? = null)

    /** Its type id is written last, so Jackson buffers the whole object before reading its members. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(JsonSubTypes.Type(value = Measured::class, name = "measured"))
    sealed class Measurement

    data class Measured(
        val amount: JsonField<BigDecimal> = JsonField.Absent,
        val ratio: JsonField<Double> = JsonField.Absent,
        val extra: JsonValue? = null,
    ) : Measurement()

    /** Reads a `JsonField<Animal>` through the deserializer as Jackson caches it, before contextualisation. */
    class Uncontextualised(val pet: JsonField<*>)

    class UncontextualisedReader : JsonDeserializer<Uncontextualised>() {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): Uncontextualised {
            val type = ctxt.typeFactory.constructType(object : TypeReference<JsonField<Animal>>() {})
            return Uncontextualised(ctxt.findNonContextualValueDeserializer(type).deserialize(p, ctxt) as JsonField<*>)
        }
    }

    data class Letters(val k: String? = null, val j: String? = null)

    /** Setter-bound, so Jackson itself accepts the `@JsonUnwrapped` it rejects on a creator parameter. */
    class UnwrappedField {
        @JsonUnwrapped
        var pair: JsonField<Letters> = JsonField.Absent
        var other: String? = null
    }

    class OwnReader {
        @JsonUnwrapped
        @JsonDeserialize(using = LettersReader::class)
        var pair: JsonField<Letters> = JsonField.Absent
    }

    class LettersReader : JsonDeserializer<JsonField<Letters>>() {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): JsonField<Letters> = JsonField.known(p.readValueAs(Letters::class.java))
    }

    class UnwrappedLabels {
        @JsonUnwrapped
        var labels: Map<String, JsonField<String>> = emptyMap()
    }

    data class RawHolder(val r: JsonField<JsonValue> = JsonField.Absent)

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    data class MarkedRow(
        @get:JsonSerialize(using = MarkerSerializer::class) val a: JsonField<String> = JsonField.Absent,
    )

    /** A caller-side serializer that writes a marker, to observe which handler Jackson picks. */
    class MarkerSerializer : JsonSerializer<Any>() {
        override fun serialize(
            value: Any,
            gen: JsonGenerator,
            serializers: SerializerProvider,
        ) {
            gen.writeString("custom")
        }
    }

    /** An [ObjectMapper] subclass that does not override `copy()`, so `ObjectMapper.copy()` throws. */
    class NoCopyMapper : ObjectMapper()

    private val mapper: ObjectMapper = JacksonObjectMappers.createDefault()

    /** Accepts `NaN`, `Infinity`, and `-Infinity` as number tokens. */
    private val lenient: ObjectMapper =
        JsonMapper
            .builder()
            .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
            .addModule(KotlinModule.Builder().build())
            .addModule(JsonFieldModule())
            .build()

    /** A mapper with no coercion lockdown, so a value Jackson can coerce reaches the element deserializer. */
    private val permissive: ObjectMapper =
        JsonMapper.builder().addModule(KotlinModule.Builder().build()).addModule(JsonFieldModule()).build()

    /** Reads [json] as [type] with the default mapper's strict coercion plus lenient non-numeric numbers. */
    private fun <T> readStrictLenient(
        json: String,
        type: TypeReference<T>,
    ): T = mapper.readerFor(type).with(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS).readValue(json)

    // ----- decoding the four states -----

    @Test
    fun `decodes absent null bound and unbindable values into the four states`() {
        assertSame(JsonField.Absent, mapper.readValue<Holder>("""{}""").x)
        assertSame(JsonField.Null, mapper.readValue<Holder>("""{"x":null}""").x)
        assertEquals(JsonField.Known("value"), mapper.readValue<Holder>("""{"x":"value"}""").x)
        assertEquals(JsonField.Known(42), mapper.readValue<IntHolder>("""{"n":42}""").n)
        assertEquals(JsonField.Known(Inner("v")), mapper.readValue<NestedHolder>("""{"inner":{"k":"v"}}""").inner)
    }

    @Test
    fun `a value that does not bind is captured as Raw without failing the document`() {
        val parsed: IntHolder = mapper.readValue("""{"n":{"unexpected":[1,2.50]}}""")
        val expected =
            JsonValue.JsonObject.of(
                mapOf(
                    "unexpected" to
                        JsonValue.JsonArray.of(
                            listOf(JsonValue.JsonNumber.of("1"), JsonValue.JsonNumber.of("2.50")),
                        ),
                ),
            )
        assertEquals(JsonField.Raw(expected), parsed.n)
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("1.5")), mapper.readValue<IntHolder>("""{"n":1.5}""").n)
        assertEquals(JsonField.Raw(JsonValue.JsonString("7")), mapper.readValue<IntHolder>("""{"n":"7"}""").n)
        assertEquals(JsonField.Raw(JsonValue.JsonBoolean.TRUE), mapper.readValue<Holder>("""{"x":true}""").x)
    }

    @Test
    fun `an integer that overflows the declared type is captured as Raw`() {
        val decoded = mapper.readValue<IntHolder>("""{"n":99999999999}""")
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("99999999999")), decoded.n)
    }

    @Test
    fun `a float that overflows the declared type is captured as Raw and re-emitted verbatim`() {
        for (literal in listOf("1e400", "-1e400", "1" + "0".repeat(400))) {
            val json = """{"d":$literal}"""
            val parsed: DoubleHolder = mapper.readValue(json)
            assertEquals(JsonField.Raw(JsonValue.JsonNumber.of(literal)), parsed.d, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }
        val float: FloatHolder = mapper.readValue("""{"f":1e39}""")
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("1e39")), float.f)
        assertEquals("""{"f":1e39}""", mapper.writeValueAsString(float))
        // Underflow is ordinary rounding, and a quoted "Infinity" is a string Jackson coerces on purpose.
        assertEquals(JsonField.Known(0.0), mapper.readValue<DoubleHolder>("""{"d":1e-400}""").d)
        val quoted: DoubleHolder = mapper.readValue("""{"d":"Infinity"}""")
        assertEquals(JsonField.Known(Double.POSITIVE_INFINITY), quoted.d)
        assertEquals("""{"d":"Infinity"}""", mapper.writeValueAsString(quoted))
    }

    @Test
    fun `overflow anywhere but a top-level JSON number is bound as Jackson binds it`() {
        // Only a top-level number token is checked: a quoted literal that a permissive coercion parses, an
        // array that UNWRAP_SINGLE_VALUE_ARRAYS unwraps, and a number nested in a Known value all follow Jackson.
        assertEquals(
            JsonField.Known(Double.POSITIVE_INFINITY),
            permissive.readValue<DoubleHolder>("""{"d":"1e400"}""").d,
        )
        val unwrapping =
            JacksonObjectMappers.createDefault().enable(DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS)
        assertEquals(
            JsonField.Known(Double.POSITIVE_INFINITY),
            unwrapping.readValue<DoubleHolder>("""{"d":[1e400]}""").d,
        )
        assertEquals(
            JsonField.Known(listOf(Double.POSITIVE_INFINITY)),
            mapper.readValue<JsonField<List<Double>>>("[1e400]"),
        )
    }

    @Test
    fun `lenient non-numeric tokens bind as Known rather than overflow`() {
        val nan: Reading = lenient.readValue("""{"d":NaN,"other":"x"}""")
        assertEquals(JsonField.Known(Double.NaN), nan.d)
        assertEquals("x", nan.other)
        val positive: DoubleHolder = lenient.readValue("""{"d":Infinity}""")
        assertEquals(JsonField.Known(Double.POSITIVE_INFINITY), positive.d)
        val negative: DoubleHolder = lenient.readValue("""{"d":-Infinity}""")
        assertEquals(JsonField.Known(Double.NEGATIVE_INFINITY), negative.d)
        val float: FloatHolder = lenient.readValue("""{"f":Infinity}""")
        assertEquals(JsonField.Known(Float.POSITIVE_INFINITY), float.f)
        // Under the same mapper a finite literal that overflows is still Raw: the token decides, not the feature.
        assertEquals(
            JsonField.Raw(JsonValue.JsonNumber.of("1e400")),
            lenient.readValue<DoubleHolder>("""{"d":1e400}""").d,
        )

        // Jackson's -INF / +INF spellings bind like the others, and the sibling field still decodes.
        for ((token, expected) in listOf("-INF" to Double.NEGATIVE_INFINITY, "+INF" to Double.POSITIVE_INFINITY)) {
            val reading: Reading = lenient.readValue("""{"d":$token,"other":"x"}""")
            assertEquals(JsonField.Known(expected), reading.d, token)
            assertEquals("x", reading.other, token)
            val floatReading: FloatReading = lenient.readValue("""{"f":$token,"other":"x"}""")
            assertEquals(JsonField.Known(expected.toFloat()), floatReading.f, token)
            assertEquals("x", floatReading.other, token)
        }
    }

    @Test
    fun `a value-level JDK failure is captured as Raw without failing the document`() {
        val event: Event = mapper.readValue("""{"t":1e20,"other":"x"}""")
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("1e20")), event.t)
        assertEquals("x", event.other)

        for (literal in listOf("1e9999999999", "1e-9999999999")) {
            val json = """{"d":$literal}"""
            val parsed: DecimalHolder = mapper.readValue(json)
            assertEquals(JsonField.Raw(JsonValue.JsonNumber.of(literal)), parsed.d, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }

        // A bare mapper accepts float-to-integer coercion, so the BigInteger bind reaches the BigDecimal parse.
        val bare = JsonMapper.builder().addModule(KotlinModule.Builder().build()).addModule(JsonFieldModule()).build()
        assertEquals(
            JsonField.Raw(JsonValue.JsonNumber.of("1e9999999999")),
            bare.readValue<BigIntegerHolder>("""{"b":1e9999999999}""").b,
        )
        assertEquals(JsonField.Known(BigInteger("100")), bare.readValue<BigIntegerHolder>("""{"b":1e2}""").b)
    }

    @Test
    fun `a value-level failure wrapped by a collection or bean deserializer is captured as Raw`() {
        val json = """{"ts":[1e20],"ds":[-9223372036854775808.5],"box":{"d":1e9999999999},"other":"x"}"""
        val parsed: Wrapped = mapper.readValue(json)
        assertEquals(JsonField.Raw(JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of("1e20")))), parsed.ts)
        assertEquals(
            JsonField.Raw(JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of("-9223372036854775808.5")))),
            parsed.ds,
        )
        assertEquals(
            JsonField.Raw(JsonValue.JsonObject.of(mapOf("d" to JsonValue.JsonNumber.of("1e9999999999")))),
            parsed.box,
        )
        assertEquals("x", parsed.other)
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `the element deserializer is resolved for the property, so its format applies`() {
        assertEquals(
            JsonField.Known(LocalDate.of(2026, 12, 14)),
            mapper.readValue<Dated>("""{"d":"14/12/2026"}""").d,
        )
        assertEquals(
            JsonField.Raw(JsonValue.JsonString("2026-12-14")),
            mapper.readValue<Dated>("""{"d":"2026-12-14"}""").d,
        )
    }

    @Test
    fun `the element type deserializer is resolved for the property, so a subtype takes its annotations`() {
        val strict = mapper.readerFor(TolerantZoo::class.java).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        val dog = """{"type":"dog","name":"Rex","extra":1}"""
        val parsed: TolerantZoo = strict.readValue("""{"pet":$dog,"plain":$dog}""")
        assertEquals(Dog("Rex"), parsed.plain)
        assertEquals(JsonField.Known(Dog("Rex")), parsed.pet)
    }

    @Test
    fun `a configuration defect found while resolving the element deserializer fails the decode`() {
        // Resolved eagerly for the property, outside the bind, exactly as a plain property fails.
        val plain =
            assertFailsWith<IllegalArgumentException> {
                mapper.readValue<PlainBadlyDated>("""{"born":"2020-01-01"}""")
            }
        for (json in listOf("""{"born":"2020-01-01"}""", "{}")) {
            val failure = assertFailsWith<IllegalArgumentException>(json) { mapper.readValue<BadlyDated>(json) }
            assertEquals(plain.message, failure.message, json)
        }
    }

    @Test
    fun `a configuration defect Jackson only detects during the bind yields Raw`() {
        // Pins a documented limitation: Jackson resolves a polymorphic subtype's deserializer when it first
        // reads the type id, inside the bind, and raises the malformed pattern as a plain IllegalArgumentException.
        val pet = """{"pet":{"type":"dog","born":"2020-01-01"}}"""
        assertFailsWith<JsonMappingException> { mapper.readValue<PlainBadPet>(pet) }
        val raw = JsonField.Raw(mapper.readValue("""{"type":"dog","born":"2020-01-01"}""", JsonValue::class.java))
        repeat(2) { assertEquals(raw, mapper.readValue<BadPet>(pet).pet) }
        assertEquals(
            JsonField.Raw(JsonValue.JsonObject.of(mapOf("pet" to raw.json))),
            mapper.readValue<BadWrapHolder>("""{"wrap":$pet}""").wrap,
        )
    }

    @Test
    fun `a value the model rejects while it is read is captured as Raw however the model is bound`() {
        // Each rejection is an IllegalArgumentException, bare or wrapped with a path in a plain JsonMappingException.
        val members =
            linkedMapOf(
                "limits" to """{"max":-1}""",
                "limitsList" to """[{"max":1},{"max":-1}]""",
                "creator" to """{"max":-1}""",
                "paint" to """{"color":"PURPLE"}""",
                "built" to """{"max":-1}""",
                "counters" to """{"a":1,"b":-1}""",
                "count" to "-1",
                "counts" to "[1,-1]",
            )
        val json = members.entries.joinToString(",", "{", ""","other":"x"}""") { (name, value) -> "\"$name\":$value" }
        val parsed: Rejecting = mapper.readValue(json)
        val fields =
            mapOf(
                "limits" to parsed.limits,
                "limitsList" to parsed.limitsList,
                "creator" to parsed.creator,
                "paint" to parsed.paint,
                "built" to parsed.built,
                "counters" to parsed.counters,
                "count" to parsed.count,
                "counts" to parsed.counts,
            )
        for ((name, value) in members) {
            assertEquals(JsonField.Raw(mapper.readValue(value, JsonValue::class.java)), fields[name], name)
        }
        assertEquals("x", parsed.other)
        assertEquals(json, mapper.writeValueAsString(parsed))

        // The same models bind as Known when they accept the value.
        val accepted: Rejecting = mapper.readValue("""{"limits":{"max":1},"built":{"max":2},"count":3}""")
        assertEquals(1, accepted.limits.getOrNull()?.max)
        assertEquals(2, accepted.built.getOrNull()?.max)
        assertEquals(JsonField.Known(NonNegative(3)), accepted.count)
    }

    @Test
    fun `any exception from the bind yields Raw while an Error propagates`() {
        val parsed: FaultyHolder = mapper.readValue("""{"f":"fail","other":"x"}""")
        assertEquals(JsonField.Raw(JsonValue.JsonString("fail")), parsed.f)
        assertEquals("x", parsed.other)
        assertFailsWith<NotImplementedError> { mapper.readValue<FaultyHolder>("""{"f":"error"}""") }
        // Also when the model itself wraps the Error in an ordinary exception.
        assertFailsWith<NotImplementedError> { mapper.readValue<FaultyHolder>("""{"f":"wrapped","other":"x"}""") }
    }

    @Test
    fun `an Error that Jackson wraps while invoking the model still propagates`() {
        // Jackson wraps an Error from a reflectively invoked setter or any-setter in a JsonMappingException.
        assertFailsWith<AssertionError> {
            mapper.readValue<FatalHolder>("""{"setter":{"max":1},"other":"x"}""")
        }
        assertFailsWith<OutOfMemoryError> {
            mapper.readValue<FatalHolder>("""{"anySetter":{"a":1},"other":"x"}""")
        }
    }

    @Test
    fun `an interrupted bind yields Raw and restores the interrupt status`() {
        try {
            val direct: InterruptedHolder = mapper.readValue("""{"i":"interrupt","other":"x"}""")
            assertEquals(JsonField.Raw(JsonValue.JsonString("interrupt")), direct.i)
            assertEquals("x", direct.other)
            assertTrue(Thread.interrupted(), "a direct InterruptedIOException restores the interrupt status")

            // Jackson wraps the setter's InterruptedException in a JsonMappingException.
            val wrapped: InterruptedHolder = mapper.readValue("""{"setter":{"max":1},"other":"x"}""")
            assertTrue(wrapped.setter.isRaw)
            assertEquals("x", wrapped.other)
            assertTrue(Thread.interrupted(), "a wrapped InterruptedException restores the interrupt status")

            // A read timeout is an InterruptedIOException too, but not an interrupt.
            val timedOut: InterruptedHolder = mapper.readValue("""{"i":"timeout"}""")
            assertEquals(JsonField.Raw(JsonValue.JsonString("timeout")), timedOut.i)
            assertFalse(Thread.interrupted(), "a SocketTimeoutException leaves the interrupt status alone")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a bind failure whose cause chain loops still yields Raw`() {
        val parsed: LoopingHolder = mapper.readValue("""{"l":"v","other":"x"}""")
        assertEquals(JsonField.Raw(JsonValue.JsonString("v")), parsed.l)
        assertEquals("x", parsed.other)
    }

    @Test
    fun `an arithmetic overflow inside the element deserializer is captured as Raw`() {
        // Long.MIN_VALUE seconds less half a second: Duration.ofSeconds overflows in Math.addExact.
        val json = """{"d":-9223372036854775808.5,"other":"x"}"""
        val span: Span = mapper.readValue(json)
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("-9223372036854775808.5")), span.d)
        assertEquals("x", span.other)
        assertEquals(json, mapper.writeValueAsString(span))
        assertEquals(JsonField.Known(Duration.ofMillis(1500)), mapper.readValue<Span>("""{"d":1.5}""").d)
    }

    @Test
    fun `an unknown enum constant is captured as Raw and re-emitted verbatim`() {
        val json = """{"color":"PURPLE"}"""
        val parsed: Paint = mapper.readValue(json)
        assertEquals(JsonField.Raw(JsonValue.JsonString("PURPLE")), parsed.color)
        assertEquals(json, mapper.writeValueAsString(parsed))
        assertEquals(JsonField.Known(Color.RED), mapper.readValue<Paint>("""{"color":"RED"}""").color)

        val lenient =
            JacksonObjectMappers.createDefault().enable(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        assertEquals(JsonField.Raw(JsonValue.JsonString("PURPLE")), lenient.readValue<Paint>(json).color)
    }

    @Test
    fun `malformed JSON inside a value fails the decode rather than becoming Raw`() {
        assertFailsWith<JsonProcessingException> { mapper.readValue<IntHolder>("""{"n":[1,}""") }
        assertFailsWith<JsonProcessingException> { mapper.readValue<IntHolder>("""{"n":{"a" 1}}""") }
    }

    @Test
    fun `the parser continues after a Raw value`() {
        val parsed: List<IntHolder> = mapper.readValue("""[{"n":{"a":[{"b":1}]}},{"n":3}]""")
        assertTrue(parsed[0].n.isRaw)
        assertEquals(JsonField.Known(3), parsed[1].n)
    }

    @Test
    fun `an unconstrained element type keeps the value as Raw`() {
        val parsed: AnyHolder = mapper.readValue("""{"v":{"a":1.10}}""")
        assertEquals(JsonField.Raw(JsonValue.JsonObject.of(mapOf("a" to JsonValue.JsonNumber.of("1.10")))), parsed.v)
    }

    @Test
    fun `a JsonField of JsonValue binds any value as Known`() {
        val parsed: JsonField<JsonValue> = mapper.readValue("""[1e2]""")
        assertEquals(JsonField.Known(JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of("1e2")))), parsed)
    }

    // ----- number fidelity -----

    @Test
    fun `numbers in a Raw value round-trip verbatim`() {
        val literals =
            listOf(
                "1.000000000000000001", "3.141592653589793238462643383279", "1e400", "-1e400", "1.0E-330",
                "1.10", "100.0", "100.000", "1E+2", "2.5e-3", "-0.0", "9007199254740993",
                "123456789012345678901234567890",
            )
        for (literal in literals) {
            val json = """{"x":$literal}"""
            val parsed: Holder = mapper.readValue(json)
            assertEquals(JsonField.Raw(JsonValue.JsonNumber.of(literal)), parsed.x, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }
    }

    @Test
    fun `an integer negative zero reads back as zero from the buffer while float literals keep their text`() {
        // The buffer holds Int and Long integers natively, as Jackson does; JsonValue read straight from the
        // parser (a plain JsonValue property, or an unconstrained JsonField) keeps the sign.
        val json = """{"n":[-0,1,-0.0,1E+2,1.10,{"k":-0}]}"""
        assertEquals(
            """{"n":[0,1,-0.0,1E+2,1.10,{"k":0}]}""",
            mapper.writeValueAsString(mapper.readValue<IntHolder>(json)),
        )
        val known = mapper.readValue<JsonField<JsonValue>>("[-0,-0.0]")
        assertEquals(
            JsonField.Known(
                JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of(0), JsonValue.JsonNumber.of("-0.0"))),
            ),
            known,
        )
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("-0")), mapper.readValue<AnyHolder>("""{"v":-0}""").v)
        assertEquals("-0", mapper.writeValueAsString(mapper.readValue("-0", JsonValue::class.java)))
    }

    @Test
    fun `a BigDecimal element binds the exact wire literal`() {
        assertEquals(
            JsonField.Known(BigDecimal("1.000000000000000001")),
            mapper.readValue<DecimalHolder>("""{"d":1.000000000000000001}""").d,
        )
        val scaled: DecimalHolder = mapper.readValue("""{"d":1.10}""")
        assertEquals(JsonField.Known(BigDecimal("1.10")), scaled.d)
        assertEquals("""{"d":1.10}""", mapper.writeValueAsString(scaled))
    }

    @Test
    fun `a value Jackson already buffered binds and rebuilds with the same fidelity`() {
        // A trailing type id makes Jackson buffer the whole object, so each field reads from a TokenBuffer.
        val json = """{"amount":1.000000000000000001,"ratio":1e400,"extra":[-0,-0.0,1.10],"type":"measured"}"""
        val parsed = assertIs<Measured>(mapper.readValue<Measurement>(json))
        assertEquals(JsonField.Known(BigDecimal("1.000000000000000001")), parsed.amount)
        assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("1e400")), parsed.ratio)
        // A plain JsonValue member read from Jackson's buffer gets the integer -0 back as 0, as SERDE-43 allows.
        assertEquals(
            """{"type":"measured","amount":1.000000000000000001,"ratio":1e400,"extra":[0,-0.0,1.10]}""",
            mapper.writerFor(Measurement::class.java).writeValueAsString(parsed),
        )

        assertEquals(JsonField.Known(5), mapper.convertValue(mapOf("n" to 5), IntHolder::class.java).n)
    }

    @Test
    fun `a large long id binds exactly`() {
        assertEquals(
            JsonField.Known(9007199254740993L),
            mapper.readValue<JsonField<Long>>("""9007199254740993"""),
        )
    }

    @Test
    fun `integers inside a Known value keep the number types Jackson's buffer holds`() {
        // Jackson's buffer keeps Int, Long and BigInteger integers natively, so these happen to match a plain
        // property; the contract is only Jackson's buffered binding.
        val literals = listOf("5", "-7", "-0", "1000000000", "9000000000000000000", "123456789012345678901234567890")
        for (literal in literals) {
            val json = """{"a":$literal,"b":[$literal]}"""
            val plainMap: Map<String, Any> = mapper.readValue(json)
            val fieldMap = mapper.readValue<JsonField<Map<String, Any>>>(json)
            assertEquals(JsonField.Known(plainMap), fieldMap, "map with $literal")
            assertEquals(plainMap["a"]?.javaClass, fieldMap.getOrNull()?.get("a")?.javaClass, "map with $literal")

            val plainList: List<Any> = mapper.readValue("[$literal]")
            val fieldList = mapper.readValue<JsonField<List<Any>>>("[$literal]")
            assertEquals(JsonField.Known(plainList), fieldList, "list with $literal")
            assertEquals(plainList[0].javaClass, fieldList.getOrNull()?.get(0)?.javaClass, "list with $literal")

            val plainNumber: Number = mapper.readValue(literal)
            assertEquals(JsonField.Known(plainNumber), mapper.readValue<JsonField<Number>>(literal), literal)
        }
    }

    // ----- creator-bound models -----

    @Test
    fun `a missing creator property decodes to Absent and is omitted on write`() {
        val empty: CreatorBound = mapper.readValue("""{}""")
        assertSame(JsonField.Absent, empty.name)
        assertSame(JsonField.Absent, empty.count)
        assertEquals("""{}""", mapper.writeValueAsString(empty))

        val partial: CreatorBound = mapper.readValue("""{"name":null}""")
        assertSame(JsonField.Null, partial.name)
        assertSame(JsonField.Absent, partial.count)
        assertEquals("""{"name":null}""", mapper.writeValueAsString(partial))
    }

    @Test
    fun `an explicit JsonCreator parameter decodes a missing key to Absent`() {
        assertSame(JsonField.Absent, mapper.readValue<AnnotatedCreator>("""{}""").value)
        assertEquals(JsonField.Known("v"), mapper.readValue<AnnotatedCreator>("""{"value":"v"}""").value)
    }

    @Test
    fun `a nullable creator parameter with no default decodes a missing key to null`() {
        val absent: NullableCreator = mapper.readValue("""{}""")
        assertNull(absent.x)
        assertEquals("""{"x":null}""", mapper.writeValueAsString(absent))
        assertSame(JsonField.Null, mapper.readValue<NullableCreator>("""{"x":null}""").x)
    }

    // ----- polymorphic and annotated Known values -----

    @Test
    fun `polymorphic Known values keep their type ids and round-trip`() {
        val zoo = Zoo(pet = JsonField.known(Dog("rex")), pets = JsonField.known(listOf(Dog("a"), Cat(9))))
        val json = mapper.writeValueAsString(zoo)
        assertEquals(
            """{"pet":{"type":"dog","name":"rex"},"pets":[{"type":"dog","name":"a"},{"type":"cat","lives":9}]}""",
            json,
        )
        assertEquals(zoo, mapper.readValue<Zoo>(json))
    }

    @Test
    fun `a root JsonField written for its declared type keeps the type id`() {
        val json =
            mapper
                .writerFor(object : TypeReference<JsonField<Animal>>() {})
                .writeValueAsString(JsonField.known(Cat(3)))
        assertEquals("""{"type":"cat","lives":3}""", json)
    }

    @Test
    fun `a nested JsonField keeps its own element type and type ids`() {
        val shelter = Shelter(JsonField.known(listOf(JsonField.known(Dog("rex")), JsonField.known(Cat(9)))))
        val shelterJson = mapper.writeValueAsString(shelter)
        assertEquals("""{"pets":[{"type":"dog","name":"rex"},{"type":"cat","lives":9}]}""", shelterJson)
        assertEquals(shelter, mapper.readValue<Shelter>(shelterJson))

        val kennel = Kennel(JsonField.known(mapOf("a" to JsonField.known(Cat(3)), "b" to JsonField.Null)))
        val kennelJson = mapper.writeValueAsString(kennel)
        assertEquals("""{"byName":{"a":{"type":"cat","lives":3},"b":null}}""", kennelJson)
        assertEquals(kennel, mapper.readValue<Kennel>(kennelJson))

        val litters = Litters(JsonField.known(listOf(JsonField.known(listOf(Dog("a"), Dog("b"))))))
        val littersJson = mapper.writeValueAsString(litters)
        assertEquals("""{"litters":[[{"type":"dog","name":"a"},{"type":"dog","name":"b"}]]}""", littersJson)
        assertEquals(litters, mapper.readValue<Litters>(littersJson))
    }

    @Test
    fun `repeated subtypes keep their type id, also across threads`() {
        val shelter = Shelter(JsonField.known(listOf(JsonField.known(Dog("a")), JsonField.known(Dog("b")))))
        val expected = """{"pets":[{"type":"dog","name":"a"},{"type":"dog","name":"b"}]}"""
        assertEquals(expected, mapper.writeValueAsString(shelter))
        assertEquals(expected, mapper.writeValueAsString(shelter))

        val serde = JacksonSerde.withDefaults()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val start = CountDownLatch(1)
            val results =
                (0 until threads).map { thread ->
                    pool.submit(
                        Callable {
                            start.await()
                            repeat(200) { i ->
                                val pet: Animal = if (i % 2 == 0) Dog("d$thread-$i") else Cat(i)
                                val mixed = Mixed(JsonField.known("t$i"), JsonField.known(pet), JsonField.Null)
                                val json = serde.encodeJson(mixed)
                                assertEquals(mixed, serde.decodeJson<Mixed>(json), json)
                            }
                        },
                    )
                }
            start.countDown()
            results.forEach { it.get(1, TimeUnit.MINUTES) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `property-level type info on a JsonField fails rather than guess where the type id goes`() {
        assertFailsWith<InvalidDefinitionException> { mapper.writeValueAsString(PropertyTyped(JsonField.known("s"))) }
        assertFailsWith<MismatchedInputException> { mapper.readValue<PropertyTyped>("""{"x":"s"}""") }
    }

    @Test
    fun `default typing that reaches a JsonField or JsonValue property fails rather than guess`() {
        val validator = BasicPolymorphicTypeValidator.builder().allowIfBaseType(Any::class.java).build()
        val typed =
            JsonMapper
                .builder()
                .addModule(KotlinModule.Builder().build())
                .addModule(JsonFieldModule())
                .activateDefaultTyping(validator, ObjectMapper.DefaultTyping.NON_FINAL)
                .build()
        assertFailsWith<InvalidDefinitionException> { typed.writeValueAsString(Holder(JsonField.known("s"))) }
        assertFailsWith<InvalidDefinitionException> { typed.writeValueAsString(RequiredRaw(JsonValue.JsonString("s"))) }
        assertFailsWith<MismatchedInputException> { typed.readValue<Holder>("""{"x":"s"}""") }
        assertFailsWith<MismatchedInputException> { typed.readValue<RequiredRaw>("""{"any":"s"}""") }
    }

    @Test
    fun `JsonUnwrapped on a JsonField property fails on read and write rather than be ignored`() {
        val field = UnwrappedField().apply { pair = JsonField.known(Letters("a", "b")) }
        val write = assertFailsWith<InvalidDefinitionException> { mapper.writeValueAsString(field) }
        assertTrue(write.originalMessage.contains("\"pair\""), write.originalMessage)
        val read =
            assertFailsWith<InvalidDefinitionException> { mapper.readValue<UnwrappedField>("""{"k":"a","j":"b"}""") }
        assertTrue(read.originalMessage.contains("\"pair\""), read.originalMessage)
        // Nor does a deserializer of the property's own lift the rejection.
        assertFailsWith<InvalidDefinitionException> { mapper.readValue<OwnReader>("""{"k":"a","j":"b"}""") }
        // Unwrapping a bean whose properties are JsonFields stays supported.
        val unwrapping = mapper.readValue<Unwrapping>("""{"raw":1,"n":2}""")
        assertEquals(JsonField.Known(2), unwrapping.part?.n)
    }

    @Test
    fun `JsonUnwrapped on a container of JsonFields is left to Jackson`() {
        val parsed = mapper.readValue<UnwrappedLabels>("""{"labels":{"a":"x"}}""")
        assertEquals(mapOf("a" to JsonField.known("x")), parsed.labels)
    }

    @Test
    fun `an object-identity reference binds backwards but stays Raw when it points forwards`() {
        val node = """{"id":"n1","label":"a"}"""
        val backward = mapper.readValue<Graph>("""{"nodes":[$node],"first":"n1"}""")
        assertSame(backward.nodes[0], backward.first.getOrNull())
        // A forward reference has no property left to resolve into once the buffered bind is over.
        val forward = mapper.readValue<Graph>("""{"first":"n1","nodes":[$node]}""")
        assertEquals(JsonField.Raw(JsonValue.JsonString("n1")), forward.first)
        assertEquals("a", forward.nodes[0].label)
    }

    @Test
    fun `an unknown subtype is captured as Raw and re-emitted verbatim`() {
        val json = """{"pet":{"type":"bird","wings":2}}"""
        val parsed: Zoo = mapper.readValue(json)
        assertTrue(parsed.pet.isRaw)
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a deserializer that yields null for a present value produces Raw`() {
        val lenient = JacksonObjectMappers.createDefault().disable(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE)
        val parsed: Zoo = lenient.readValue("""{"pet":{"type":"bird"}}""")
        assertEquals(JsonField.Raw(JsonValue.JsonObject.of(mapOf("type" to JsonValue.JsonString("bird")))), parsed.pet)
    }

    @Test
    fun `a property JsonFormat applies to the Known value`() {
        assertEquals("""{"id":"5"}""", mapper.writeValueAsString(Formatted(JsonField.known(5L))))
    }

    @Test
    fun `a property JsonFormat does not relax strict coercion on read, so the formatted value reads back as Raw`() {
        val parsed: Formatted = mapper.readValue("""{"id":"5"}""")
        assertEquals(JsonField.Raw(JsonValue.JsonString("5")), parsed.id)
        assertEquals("""{"id":"5"}""", mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a broken element type definition fails instead of degrading to Raw`() {
        assertFailsWith<InvalidDefinitionException> { mapper.readValue<Broken>("""{"shape":{}}""") }
    }

    @Test
    fun `a deserializer taken before contextualisation still binds polymorphic values`() {
        val reader =
            JacksonObjectMappers
                .createDefault()
                .registerModule(SimpleModule().addDeserializer(Uncontextualised::class.java, UncontextualisedReader()))
        assertEquals(
            JsonField.Known(Cat(3)),
            reader.readValue("""{"type":"cat","lives":3}""", Uncontextualised::class.java).pet,
        )
        assertTrue(reader.readValue("""{"type":"bird"}""", Uncontextualised::class.java).pet.isRaw)
    }

    @Test
    fun `a null token handed straight to the deserializer decodes to Null`() {
        // A MappingIterator calls the root deserializer even for a null token, bypassing getNullValue.
        val values =
            mapper
                .readerFor(object : TypeReference<JsonField<String>>() {})
                .readValues<JsonField<String>>("""null "a" null""")
                .readAll()
        assertEquals(listOf(JsonField.Null, JsonField.Known("a"), JsonField.Null), values)
    }

    // ----- encoding -----

    @Test
    fun `encodes each state of a bean property`() {
        assertEquals("""{}""", mapper.writeValueAsString(Holder(JsonField.Absent)))
        assertEquals("""{"x":null}""", mapper.writeValueAsString(Holder(JsonField.Null)))
        assertEquals("""{"x":"hello"}""", mapper.writeValueAsString(Holder(JsonField.known("hello"))))
        val raw =
            JsonValue.JsonObject.of(
                mapOf("a" to JsonValue.JsonNumber.of("9007199254740993"), "b" to JsonValue.JsonNull),
            )
        val encoded = mapper.writeValueAsString(IntHolder(JsonField.Raw(raw)))
        assertEquals("""{"n":{"a":9007199254740993,"b":null}}""", encoded)
    }

    @Test
    fun `Absent degrades to null where there is no key to omit`() {
        assertEquals("null", mapper.writeValueAsString(JsonField.Absent))
        assertEquals("null", mapper.writeValueAsString(JsonField.Null))
        val list: List<JsonField<String>> = listOf(JsonField.Absent, JsonField.known("x"))
        assertEquals("""[null,"x"]""", mapper.writeValueAsString(list))
        assertEquals("""[null,"x"]""", mapper.writeValueAsString(Row(b = JsonField.known("x"))))
        // The slot is null by the property writer: a serializer named on the property never sees Absent.
        assertEquals("[null]", mapper.writeValueAsString(MarkedRow()))
        assertEquals("""["custom"]""", mapper.writeValueAsString(MarkedRow(JsonField.known("x"))))
    }

    @Test
    fun `Absent stays omitted inside an unwrapped and renamed property`() {
        val outer = Outer(Duo(a = JsonField.known("x")))
        assertEquals("""{"p_a":"x"}""", mapper.writeValueAsString(outer))
    }

    @Test
    fun `every state round-trips through a bean property`() {
        val states: List<JsonField<String>> =
            listOf(JsonField.Absent, JsonField.Null, JsonField.Known("v"), JsonField.Raw(JsonValue.JsonNumber.of("12")))
        for (state in states) {
            val json = mapper.writeValueAsString(Holder(state))
            assertEquals(Holder(state), mapper.readValue<Holder>(json), "round-trip of $state via $json")
        }
    }

    @Test
    fun `a Known raw null reads back as Null and a Known unconstrained value reads back as Raw`() {
        val rawNull = mapper.writeValueAsString(RawHolder(JsonField.known(JsonValue.JsonNull)))
        assertEquals("""{"r":null}""", rawNull)
        assertSame(JsonField.Null, mapper.readValue<RawHolder>(rawNull).r)

        val unconstrained = mapper.writeValueAsString(AnyHolder(JsonField.known(mapOf("a" to 1))))
        assertEquals("""{"v":{"a":1}}""", unconstrained)
        val expected = JsonField.Raw(JsonValue.JsonObject.of(mapOf("a" to JsonValue.JsonNumber.of(1))))
        assertEquals(expected, mapper.readValue<AnyHolder>(unconstrained).v)
    }

    @Test
    fun `Absent map values write null unless content inclusion omits empty values`() {
        val labels = mapOf("a" to JsonField.Absent, "b" to JsonField.known("x"), "c" to JsonField.Null)
        assertEquals("""{"labels":{"a":null,"b":"x","c":null}}""", mapper.writeValueAsString(Labels(labels)))
        assertEquals("""{"labels":{"b":"x","c":null}}""", mapper.writeValueAsString(SparseLabels(labels)))
    }

    @Test
    fun `nulls AS_EMPTY decodes an explicit null to Absent`() {
        assertSame(JsonField.Absent, mapper.readValue<NullsAsEmpty>("""{"x":null}""").x)
        assertEquals(JsonField.Known("v"), mapper.readValue<NullsAsEmpty>("""{"x":"v"}""").x)
    }

    @Test
    fun `map values decode and encode each state`() {
        val json = """{"a":1,"b":"x","c":null,"d":99999999999}"""
        val parsed: Map<String, JsonField<Int>> = mapper.readValue(json)
        assertEquals(
            mapOf(
                "a" to JsonField.Known(1),
                "b" to JsonField.Raw(JsonValue.JsonString("x")),
                "c" to JsonField.Null,
                "d" to JsonField.Raw(JsonValue.JsonNumber.of("99999999999")),
            ),
            parsed,
        )
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    // ----- JsonValue pass-through -----

    @Test
    fun `an any-setter captures unknown members and the any-getter re-emits them byte for byte`() {
        val json =
            """{"id":9007199254740993,"price":1.000000000000000001,"huge":1e400,"scaled":1.10,"exp":1E+2,""" +
                """"negz":-0,"nested":{"a":[true,false,null,"s\"q"]},"nil":null}"""
        val parsed: Envelope = mapper.readValue(json)
        assertEquals(JsonField.Known(9007199254740993L), parsed.id)
        assertEquals(JsonValue.JsonNumber.of("1e400"), parsed.extra()["huge"])
        assertSame(JsonValue.JsonNull, parsed.extra()["nil"])
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a map of JsonValue decodes explicit null as JsonNull and round-trips`() {
        val json = """{"extra":{"a":1.10,"b":null,"c":[1e400,"t"]}}"""
        val parsed: Bag = mapper.readValue(json)
        assertSame(JsonValue.JsonNull, parsed.extra["b"])
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a top-level JsonValue round-trips and a top-level null is JsonNull`() {
        val json = """[1,2.50,{"x":-0,"y":"z"},[],{}]"""
        val parsed: JsonValue = mapper.readValue(json, JsonValue::class.java)
        assertEquals(json, mapper.writeValueAsString(parsed))
        assertSame(JsonValue.JsonNull, mapper.readValue("null", JsonValue::class.java))
        assertEquals(JsonValue.JsonString("s"), mapper.readValue("\"s\"", JsonValue::class.java))
    }

    @Test
    fun `an absent JsonValue creator parameter has no value while an explicit null is JsonNull`() {
        assertSame(JsonValue.JsonNull, mapper.readValue<RequiredRaw>("""{"any":null}""").any)
        assertFailsWith<MismatchedInputException> { mapper.readValue<RequiredRaw>("""{}""") }
    }

    @Test
    fun `a JsonValue subtype target accepts only that shape`() {
        val obj = mapper.readValue<ObjHolder>("""{"obj":{"k":1}}""").obj
        assertEquals(JsonValue.JsonObject.of(mapOf("k" to JsonValue.JsonNumber.of(1))), obj)
        assertNull(mapper.readValue<ObjHolder>("""{"obj":null}""").obj)
        val error = assertFailsWith<MismatchedInputException> { mapper.readValue<ObjHolder>("""{"obj":[1]}""") }
        assertTrue(error.originalMessage.contains("JsonValue\$JsonObject"), error.originalMessage)
    }

    /** Holds what [StartConsumingDeserializer] decoded. */
    class AfterStart(val value: Any?)

    /** Jackson binds the whole object through the delegate, after it has consumed the object's START_OBJECT. */
    class DelegatingWrapper
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        constructor(
            val field: JsonField<Map<String, Int>>,
        )

    /**
     * Consumes an object's START_OBJECT itself and hands the rest to the deserializer for [target], the
     * way Jackson's polymorphic handling does once it has read a leading type id.
     */
    class StartConsumingDeserializer(
        private val target: JavaType,
    ) : JsonDeserializer<AfterStart>() {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): AfterStart {
            p.nextToken()
            return AfterStart(ctxt.readValue<Any?>(p, target))
        }
    }

    private fun readAfterStart(
        json: String,
        target: TypeReference<*>,
    ): Any? {
        val type = mapper.typeFactory.constructType(target)
        val module = SimpleModule().addDeserializer(AfterStart::class.java, StartConsumingDeserializer(type))
        val reader = JacksonObjectMappers.createDefault().registerModule(module)
        // Trailing tokens fail the read, so the value's deserializer must leave the parser on the object's END_OBJECT.
        return reader
            .readerFor(AfterStart::class.java)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .readValue<AfterStart>(json)
            .value
    }

    @Test
    fun `decoding can resume inside an object whose start token was already consumed`() {
        val expected =
            JsonValue.JsonObject.of(
                mapOf(
                    "a" to JsonValue.JsonNumber.of(1),
                    "b" to JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of("2.0"))),
                ),
            )
        assertEquals(expected, readAfterStart("""{"a":1,"b":[2.0]}""", object : TypeReference<JsonValue>() {}))
        assertSame(JsonValue.JsonObject.EMPTY, readAfterStart("""{}""", object : TypeReference<JsonValue>() {}))

        val mapField = object : TypeReference<JsonField<Map<String, Int>>>() {}
        assertEquals(JsonField.Known(mapOf("a" to 1)), readAfterStart("""{"a":1}""", mapField))
        assertEquals(JsonField.Known(emptyMap<String, Int>()), readAfterStart("""{}""", mapField))
        assertEquals(
            JsonField.Raw(JsonValue.JsonObject.of(mapOf("a" to JsonValue.JsonString("x")))),
            readAfterStart("""{"a":"x"}""", mapField),
        )
        // Every remaining member is buffered, not just the one the parser stands on.
        assertEquals(JsonField.Known(mapOf("a" to 1, "b" to 2)), readAfterStart("""{"a":1,"b":2}""", mapField))
        assertEquals(
            JsonField.Raw(
                JsonValue.JsonObject.of(
                    mapOf("a" to JsonValue.JsonNumber.of(1), "b" to JsonValue.JsonString("x")),
                ),
            ),
            readAfterStart("""{"a":1,"b":"x"}""", mapField),
        )
    }

    @Test
    fun `a delegating creator hands the field the rest of each object and the next element reads cleanly`() {
        // Jackson consumes START_OBJECT before it calls a delegating creator's deserializer, so the JsonField
        // starts on the first FIELD_NAME (or END_OBJECT); each sibling element checks where the parser was left.
        val parsed: List<DelegatingWrapper> = mapper.readValue("""[{"a":1,"b":2},{"a":1,"b":"x"},{"c":3},{}]""")
        assertEquals(
            listOf(
                JsonField.Known(mapOf("a" to 1, "b" to 2)),
                JsonField.Raw(
                    JsonValue.JsonObject.of(
                        mapOf("a" to JsonValue.JsonNumber.of(1), "b" to JsonValue.JsonString("x")),
                    ),
                ),
                JsonField.Known(mapOf("c" to 3)),
                JsonField.Known(emptyMap<String, Int>()),
            ),
            parsed.map { it.field },
        )
    }

    @Test
    fun `deeply nested input is read without recursion`() {
        val depth = 20_000
        val factory =
            JsonFactory
                .builder()
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(depth + 1).build())
                .build()
        val deep = JsonMapper.builder(factory).addModule(JsonFieldModule()).build()
        val json = "[".repeat(depth) + "]".repeat(depth)

        fun levels(root: JsonValue): Int {
            var node = root
            var levels = 0
            while (node is JsonValue.JsonArray && !node.isEmpty()) {
                node = node[0]
                levels++
            }
            return levels
        }
        assertEquals(depth - 1, levels(deep.readValue(json, JsonValue::class.java)))
        // A JsonField buffers the value and rebuilds it as Raw, both without recursion.
        val field = deep.readValue(json, object : TypeReference<JsonField<Int>>() {})
        assertEquals(depth - 1, levels(assertIs<JsonField.Raw>(field).json))
    }

    @Test
    fun `input that ends inside a value fails as mismatched input`() {
        fun truncated(): JsonParser =
            TokenBuffer(mapper, false)
                .apply {
                    writeStartArray()
                    writeNumber(1)
                }.asParser()
        assertFailsWith<MismatchedInputException> { mapper.readValue(truncated(), JsonValue::class.java) }
        assertFailsWith<MismatchedInputException> {
            mapper.readValue(truncated(), object : TypeReference<JsonField<Int>>() {})
        }
    }

    @Test
    fun `JsonValue numbers keep their integral or decimal type through a TokenBuffer`() {
        assertEquals(5, mapper.convertValue(JsonValue.JsonNumber.of("5"), Int::class.java))
        assertEquals(BigDecimal("1.10"), mapper.convertValue(JsonValue.JsonNumber.of("1.10"), BigDecimal::class.java))
        val obj =
            JsonValue.JsonObject.of(
                mapOf(
                    "n" to JsonValue.JsonNumber.of(7),
                    "l" to JsonValue.JsonNumber.of("9000000000000000000"),
                    "b" to JsonValue.JsonNumber.of("123456789012345678901234567890"),
                    "f" to JsonValue.JsonNumber.of("0.5"),
                    "e" to JsonValue.JsonNumber.of("1e400"),
                    "E" to JsonValue.JsonNumber.of("1E+2"),
                ),
            )
        val tree: JsonNode = mapper.valueToTree(obj)
        assertTrue(tree["n"].isInt)
        assertTrue(tree["l"].isLong)
        assertTrue(tree["b"].isBigInteger)
        assertTrue(tree["f"].isFloatingPointNumber)
        // An exponent makes a literal a float even without a decimal point (and 1e400 is a double infinity).
        assertTrue(tree["E"].isFloatingPointNumber)
        assertTrue(tree["e"].isFloatingPointNumber)
        assertEquals(obj, mapper.convertValue(obj, JsonValue::class.java))
        assertEquals(
            mapper.readTree("[7]"),
            mapper.valueToTree<JsonNode>(JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of(7)))),
        )
    }

    @Test
    fun `a TokenBuffer holding a Raw value replays as JSON`() {
        val raw =
            JsonValue.JsonArray.of(
                listOf(JsonValue.JsonNumber.of(5), JsonValue.JsonNumber.of("-0"), JsonValue.JsonNumber.of("1.10")),
            )
        val buffer = TokenBuffer(mapper, false)
        mapper.writeValue(buffer, IntHolder(JsonField.Raw(raw)))
        // Negative zero is integral but unsigned in Jackson's own representation.
        assertEquals("""{"n":[5,0,1.10]}""", mapper.writeValueAsString(buffer))

        val converted =
            mapper.convertValue(
                JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of(7))),
                TokenBuffer::class.java,
            )
        assertEquals("[7]", mapper.writeValueAsString(converted))

        // Exponent-only literals are floats, replayed verbatim.
        val exponents =
            JsonValue.JsonObject.of(
                mapOf("e" to JsonValue.JsonNumber.of("1e400"), "E" to JsonValue.JsonNumber.of("1E+2")),
            )
        val replayed = mapper.convertValue(exponents, TokenBuffer::class.java)
        assertEquals("""{"e":1e400,"E":1E+2}""", mapper.writeValueAsString(replayed))
    }

    @Test
    fun `byte arrays become Base64 while other embedded values and lenient non-numeric numbers are rejected`() {
        val bytes = mapOf("v" to byteArrayOf(1, 2, 3))
        val converted = mapper.convertValue(bytes, object : TypeReference<Map<String, JsonValue>>() {})
        assertEquals(mapOf("v" to JsonValue.JsonString("AQID")), converted)
        assertEquals(mapper.readValue<Map<String, JsonValue>>(mapper.writeValueAsString(bytes)), converted)

        val embedded = TokenBuffer(mapper, false).apply { writeEmbeddedObject(Any()) }
        assertFailsWith<MismatchedInputException> { mapper.readValue(embedded.asParser(), JsonValue::class.java) }

        val error = assertFailsWith<MismatchedInputException> { lenient.readValue("NaN", JsonValue::class.java) }
        assertTrue(error.originalMessage.contains("NaN"), error.originalMessage)

        // Through a JsonField the bind fails under strict coercion, and the Raw rebuild rejects the token in the
        // spelling Jackson's buffer gives it.
        val cases =
            listOf(
                Triple("NaN", "NaN", object : TypeReference<JsonField<String>>() {}),
                Triple("-INF", "-Infinity", object : TypeReference<JsonField<Int>>() {}),
            )
        for ((token, buffered, type) in cases) {
            val failure = assertFailsWith<MismatchedInputException> { readStrictLenient(token, type) }
            assertTrue(failure.originalMessage.contains("'$buffered'"), failure.originalMessage)
        }
        val rawValueHolder =
            object {
                @Suppress("unused")
                @get:com.fasterxml.jackson.annotation.JsonRawValue
                val raw: String = """{"a":1}"""
            }
        val rawValueErr =
            assertFailsWith<IllegalArgumentException> {
                mapper.convertValue(rawValueHolder, object : TypeReference<Map<String, JsonValue>>() {})
            }
        assertIs<MismatchedInputException>(rawValueErr.cause)
        assertTrue(rawValueErr.cause!!.message.orEmpty().contains("RawValue"), rawValueErr.cause!!.message)
    }

    data class PetCollectionHolder(val pets: JsonField<Collection<Animal>> = JsonField.Absent)

    data class PetListHolder(val pets: JsonField<List<Animal>> = JsonField.Absent)

    @Test
    fun `JsonField of Collection of polymorphic base keeps type ids for HashMap values view`() {
        val backing = HashMap<String, Animal>().apply { put("first", Cat(9)) }
        val json = mapper.writeValueAsString(PetCollectionHolder(JsonField.known(backing.values)))
        assertEquals("""{"pets":[{"type":"cat","lives":9}]}""", json)
        assertEquals(PetListHolder(JsonField.known(listOf(Cat(9)))), mapper.readValue<PetListHolder>(json))
    }

    // ----- registration -----

    private inline fun <reified T : Any> org.dexpace.sdk.core.serde.Serde.encodeJson(value: T): String =
        java.io.ByteArrayOutputStream().also { out ->
            encode(value, org.dexpace.sdk.core.serde.typeRef<T>(), out)
        }.toByteArray().decodeToString()

    private inline fun <reified T : Any> org.dexpace.sdk.core.serde.Serde.decodeJson(json: String): T =
        decode(json.byteInputStream(), org.dexpace.sdk.core.serde.typeRef<T>())

    @Test
    fun `JacksonSerde from a bare mapper wires JsonField and JsonValue`() {
        val serde = JacksonSerde.create(ObjectMapper().registerKotlinModule())
        assertEquals("""{}""", serde.encodeJson(Holder(JsonField.Absent)))
        val decimal = serde.decodeJson<DecimalHolder>("""{"d":1.000000000000000001}""")
        assertEquals(JsonField.Known(BigDecimal("1.000000000000000001")), decimal.d)
        val raw = serde.decodeJson<IntHolder>("""{"n":{"v":1e400}}""")
        assertEquals(JsonField.Raw(JsonValue.JsonObject.of(mapOf("v" to JsonValue.JsonNumber.of("1e400")))), raw.n)
        assertEquals("""{"n":{"v":1e400}}""", serde.encodeJson(raw))
    }

    @Test
    fun `JacksonSerde from a default mapper registers the module harmlessly and leaves a bare mapper untouched`() {
        val serde = JacksonSerde.create(JacksonObjectMappers.createDefault())
        val mixed = Mixed(pet = JsonField.known(Dog("rex")), n = JsonField.Raw(JsonValue.JsonNumber.of("1e400")))
        val json = serde.encodeJson(mixed)
        assertEquals("""{"pet":{"type":"dog","name":"rex"},"n":1e400}""", json)
        assertEquals(mixed, serde.decodeJson<Mixed>(json))

        val bare = ObjectMapper().registerKotlinModule()
        JacksonSerde.create(bare)
        assertNotEquals("""{}""", bare.writeValueAsString(Holder(JsonField.Absent)))
    }

    @Test
    fun `JacksonSerde from wires JsonField even when Tristate registration is skipped`() {
        val serde = JacksonSerde.create(ObjectMapper().registerKotlinModule(), registerTristateModule = false)
        assertEquals("""{}""", serde.encodeJson(Holder(JsonField.Absent)))
    }

    @Test
    fun `JacksonSerde from a mapper subclass without copy wires the supplied mapper itself`() {
        for (registerTristateModule in listOf(true, false)) {
            val noCopy = NoCopyMapper().registerKotlinModule()
            val serde = JacksonSerde.create(noCopy, registerTristateModule)
            assertSame(noCopy, serde.mapper, "registerTristateModule=$registerTristateModule")
            assertEquals("""{}""", serde.encodeJson(Holder(JsonField.Absent)))
            val raw = serde.decodeJson<DoubleHolder>("""{"d":1e400}""")
            assertEquals(JsonField.Raw(JsonValue.JsonNumber.of("1e400")), raw.d)
            assertEquals("""{"d":1e400}""", serde.encodeJson(raw))
            val absentOmitted = serde.encodeJson(Patch()) == "{}"
            assertEquals(registerTristateModule, absentOmitted, "registerTristateModule=$registerTristateModule")
        }
    }

    @Test
    fun `the module registered by from takes precedence over a caller module, but not over a later one`() {
        fun marking(): SimpleModule =
            SimpleModule()
                .addSerializer(JsonValue::class.java, MarkerSerializer())
                .addSerializer(JsonField::class.java, MarkerSerializer())
        val raw = JsonValue.JsonNumber.of("1e400")
        val known = Holder(JsonField.known("v"))

        val shadowed = JacksonSerde.create(ObjectMapper().registerKotlinModule().registerModule(marking()))
        assertEquals("1e400", shadowed.encodeJson(raw))
        assertEquals("""{"x":"v"}""", shadowed.encodeJson(known))

        val customised = JacksonSerde.withDefaults()
        customised.mapper.registerModule(marking())
        assertEquals("\"custom\"", customised.encodeJson(raw))
        assertEquals("""{"x":"custom"}""", customised.encodeJson(known))
        assertEquals("""{}""", customised.encodeJson(Holder(JsonField.Absent)))
    }

    @Test
    fun `a caller module that shares the simple name does not shadow the SDK module`() {
        val sameName = SimpleModule("JsonFieldModule", Version.unknownVersion())
        val serde = JacksonSerde.create(ObjectMapper().registerKotlinModule().registerModule(sameName))
        assertEquals("""{}""", serde.encodeJson(Holder(JsonField.Absent)))
    }
}
