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
import com.fasterxml.jackson.core.JsonToken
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
import org.dexpace.sdk.core.serde.RawJson
import org.dexpace.sdk.core.serde.Tristate
import java.io.StringWriter
import java.math.BigDecimal
import java.math.BigInteger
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
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JsonFieldModuleTest {
    data class Holder(val x: JsonField<String> = JsonField.Missing)

    data class IntHolder(val n: JsonField<Int> = JsonField.Missing)

    data class DecimalHolder(val d: JsonField<BigDecimal> = JsonField.Missing)

    data class AnyHolder(val v: JsonField<Any> = JsonField.Missing)

    data class Inner(val k: String)

    data class NestedHolder(val inner: JsonField<Inner> = JsonField.Missing)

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
        val pet: JsonField<Animal> = JsonField.Missing,
        val pets: JsonField<List<Animal>> = JsonField.Missing,
    )

    data class Formatted(
        @get:JsonFormat(shape = JsonFormat.Shape.STRING) val id: JsonField<Long> = JsonField.Missing,
    )

    abstract class Shapeless

    data class Broken(val shape: JsonField<Shapeless> = JsonField.Missing)

    /** A model that captures unknown members through the any-setter and re-emits them. */
    class Envelope
        @JsonCreator
        constructor(
            @param:JsonProperty("id") val id: JsonField<Long>,
        ) {
            private val extra = LinkedHashMap<String, RawJson>()

            @JsonAnySetter
            fun put(
                name: String,
                value: RawJson,
            ) {
                extra[name] = value
            }

            @JsonAnyGetter
            fun extra(): Map<String, RawJson> = extra
        }

    data class Bag(val extra: Map<String, RawJson> = emptyMap())

    data class RequiredRaw(val any: RawJson)

    data class ObjHolder(val obj: RawJson.Obj? = null)

    data class Duo(val a: JsonField<String> = JsonField.Missing, val b: JsonField<String> = JsonField.Missing)

    data class Outer(
        @get:JsonUnwrapped(prefix = "p_") val inner: Duo,
    )

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder("a", "b")
    data class Row(val a: JsonField<String> = JsonField.Missing, val b: JsonField<String> = JsonField.Missing)

    data class DoubleHolder(val d: JsonField<Double> = JsonField.Missing)

    data class FloatHolder(val f: JsonField<Float> = JsonField.Missing)

    data class BigIntegerHolder(val b: JsonField<BigInteger> = JsonField.Missing)

    data class Event(val t: JsonField<Instant> = JsonField.Missing, val other: String? = null)

    data class NodeBean(val node: JsonNode)

    data class Shelter(val pets: JsonField<List<JsonField<Animal>>> = JsonField.Missing)

    data class Kennel(val byName: JsonField<Map<String, JsonField<Animal>>> = JsonField.Missing)

    data class Litters(val litters: JsonField<List<JsonField<List<Dog>>>> = JsonField.Missing)

    enum class Color { RED, GREEN }

    data class Paint(val color: JsonField<Color> = JsonField.Missing)

    data class Labels(val labels: Map<String, JsonField<String>> = emptyMap())

    data class SparseLabels(
        @get:JsonInclude(content = JsonInclude.Include.NON_EMPTY)
        val labels: Map<String, JsonField<String>> = emptyMap(),
    )

    data class NullsAsEmpty(
        @param:JsonSetter(nulls = Nulls.AS_EMPTY) val x: JsonField<String> = JsonField.Missing,
    )

    data class Mixed(
        val a: JsonField<String> = JsonField.Missing,
        val pet: JsonField<Animal> = JsonField.Missing,
        val n: JsonField<Double> = JsonField.Missing,
    )

    data class Reading(val d: JsonField<Double> = JsonField.Missing, val other: String? = null)

    data class PlainFloat(val f: Float)

    data class FloatList(val fs: JsonField<List<Float>> = JsonField.Missing)

    data class Span(val d: JsonField<Duration> = JsonField.Missing, val other: String? = null)

    /** Creator-bound like [CreatorBound], but the field itself is declared nullable. */
    data class NullableCreator(val x: JsonField<String>?)

    data class PropertyTyped(
        @field:JsonTypeInfo(use = JsonTypeInfo.Id.CLASS) val x: JsonField<Any> = JsonField.Missing,
    )

    data class Patch(val t: Tristate<String> = Tristate.Absent)

    data class FloatReading(val f: JsonField<Float> = JsonField.Missing, val other: String? = null)

    /** Takes number text inside a Known value three ways: a property, an any-setter, a nested field. */
    @JsonPropertyOrder("r", "n")
    class Carrier(
        val r: RawJson? = null,
        val n: JsonField<Int> = JsonField.Missing,
    ) {
        private val extra = LinkedHashMap<String, RawJson>()

        @JsonAnySetter
        fun put(
            name: String,
            value: RawJson,
        ) {
            extra[name] = value
        }

        @JsonAnyGetter
        fun extra(): Map<String, RawJson> = extra
    }

    /** Setter-bound, so the bind skips an unknown member with `skipChildren`. */
    @JsonPropertyOrder("r", "z")
    class RawPair {
        var r: RawJson? = null
        var z: RawJson? = null
    }

    /**
     * Collects each member value's text, moving with `nextValue` as some deserializers do, through every
     * text view a parser offers; a value whose views disagree is recorded with all of them.
     */
    @JsonDeserialize(using = MemberTexts.Reader::class)
    class MemberTexts(val texts: List<String>) {
        class Reader : JsonDeserializer<MemberTexts>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): MemberTexts {
                val texts = ArrayList<String>()
                while (p.nextValue() != JsonToken.END_OBJECT) {
                    val written = StringWriter().also { p.getText(it) }.toString()
                    val views =
                        setOf(
                            p.text,
                            p.valueAsString,
                            p.getValueAsString(null),
                            String(p.textCharacters, p.textOffset, p.textLength),
                            written,
                        )
                    texts.add(views.singleOrNull() ?: views.toString())
                }
                return MemberTexts(texts)
            }
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(JsonSubTypes.Type(value = Sample::class, name = "sample"))
    abstract class Tagged

    class Sample : Tagged() {
        var s: JsonField<String> = JsonField.Missing
        var r: RawJson? = null
        private val extra = LinkedHashMap<String, RawJson>()

        @JsonAnySetter
        fun put(
            name: String,
            value: RawJson,
        ) {
            extra[name] = value
        }

        fun extra(): Map<String, RawJson> = extra
    }

    data class UnwrappedPart(val raw: RawJson? = null, val n: JsonField<Int> = JsonField.Missing)

    class Unwrapping {
        @JsonUnwrapped
        var part: UnwrappedPart? = null
    }

    @JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator::class, property = "id")
    class Node {
        var id: String? = null
        var label: String? = null
    }

    data class Graph(val first: JsonField<Node> = JsonField.Missing, val nodes: List<Node> = emptyList())

    /**
     * Setter-bound with a float, so the bind runs over the buffered parser and skips an unknown member
     * with `skipChildren` (a creator-bound bean buffers unknown members itself instead).
     */
    @JsonPropertyOrder("price", "name", "r")
    class Product {
        var price: Double? = null
        var name: String? = null
        var r: RawJson? = null
    }

    /** Each JsonField paired with a plain property of the same element type. */
    data class NativeNumbers(
        val v: JsonField<Map<String, Any>> = JsonField.Missing,
        val p: Map<String, Any> = emptyMap(),
        val nv: JsonField<Number> = JsonField.Missing,
        val np: Number? = null,
        val jv: JsonField<JsonNode> = JsonField.Missing,
        val jp: JsonNode? = null,
        val dv: JsonField<Double> = JsonField.Missing,
        val dp: Double? = null,
    )

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes(JsonSubTypes.Type(value = BadDog::class, name = "dog"))
    sealed class BadAnimal

    /** A malformed date pattern, which Jackson only meets when it resolves the subtype during a read. */
    data class BadDog(
        @field:JsonFormat(pattern = "yyyy-MM-dd'") val born: LocalDate,
    ) : BadAnimal()

    data class BadPet(val pet: JsonField<BadAnimal> = JsonField.Missing)

    data class PlainBadPet(val pet: BadAnimal? = null)

    data class BadWrap(val pet: BadAnimal? = null)

    data class BadWrapHolder(val wrap: JsonField<BadWrap> = JsonField.Missing)

    data class DecimalBox(val d: BigDecimal)

    /** Value-level failures that a collection or bean deserializer wraps in a plain JsonMappingException. */
    data class Wrapped(
        val ts: JsonField<List<Instant>> = JsonField.Missing,
        val ds: JsonField<List<Duration>> = JsonField.Missing,
        val box: JsonField<DecimalBox> = JsonField.Missing,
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
        val limits: JsonField<Limits> = JsonField.Missing,
        val limitsList: JsonField<List<Limits>> = JsonField.Missing,
        val creator: JsonField<CreatorLimits> = JsonField.Missing,
        val paint: JsonField<NamedPaint> = JsonField.Missing,
        val built: JsonField<BuiltLimits> = JsonField.Missing,
        val counters: JsonField<Counters> = JsonField.Missing,
        val count: JsonField<NonNegative> = JsonField.Missing,
        val counts: JsonField<List<NonNegative>> = JsonField.Missing,
        val other: String? = null,
    )

    /** Throws an `IllegalArgumentException` with no stack trace, so its origin cannot be placed. */
    @JsonDeserialize(using = Unplaceable.Reader::class)
    class Unplaceable {
        class Reader : JsonDeserializer<Unplaceable>() {
            override fun deserialize(
                p: JsonParser,
                ctxt: DeserializationContext,
            ): Unplaceable = throw IllegalArgumentException("no stack trace").apply { stackTrace = emptyArray() }
        }
    }

    data class UnplaceableHolder(
        val one: JsonField<Unplaceable> = JsonField.Missing,
        val many: JsonField<List<Unplaceable>> = JsonField.Missing,
    )

    data class Letters(val k: String? = null, val j: String? = null)

    /** Setter-bound, so Jackson itself accepts the `@JsonUnwrapped` it rejects on a creator parameter. */
    class UnwrappedField {
        @JsonUnwrapped
        var pair: JsonField<Letters> = JsonField.Missing
        var other: String? = null
    }

    data class RawHolder(val r: JsonField<RawJson> = JsonField.Missing)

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

    private val mapper: ObjectMapper = JacksonObjectMappers.defaultObjectMapper()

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
        assertSame(JsonField.Missing, mapper.readValue<Holder>("""{}""").x)
        assertSame(JsonField.Null, mapper.readValue<Holder>("""{"x":null}""").x)
        assertEquals(JsonField.Known("value"), mapper.readValue<Holder>("""{"x":"value"}""").x)
        assertEquals(JsonField.Known(42), mapper.readValue<IntHolder>("""{"n":42}""").n)
        assertEquals(JsonField.Known(Inner("v")), mapper.readValue<NestedHolder>("""{"inner":{"k":"v"}}""").inner)
    }

    @Test
    fun `a value that does not bind is captured as Raw without failing the document`() {
        val parsed: IntHolder = mapper.readValue("""{"n":{"unexpected":[1,2.50]}}""")
        val expected =
            RawJson.Obj.of(
                mapOf("unexpected" to RawJson.Arr.of(listOf(RawJson.Num.of("1"), RawJson.Num.of("2.50")))),
            )
        assertEquals(JsonField.Raw(expected), parsed.n)
        assertEquals(JsonField.Raw(RawJson.Num.of("1.5")), mapper.readValue<IntHolder>("""{"n":1.5}""").n)
        assertEquals(JsonField.Raw(RawJson.Str("7")), mapper.readValue<IntHolder>("""{"n":"7"}""").n)
        assertEquals(JsonField.Raw(RawJson.Bool.TRUE), mapper.readValue<Holder>("""{"x":true}""").x)
    }

    @Test
    fun `an integer that overflows the declared type is captured as Raw`() {
        val decoded = mapper.readValue<IntHolder>("""{"n":99999999999}""")
        assertEquals(JsonField.Raw(RawJson.Num.of("99999999999")), decoded.n)
    }

    @Test
    fun `a float that overflows the declared type is captured as Raw and re-emitted verbatim`() {
        for (literal in listOf("1e400", "-1e400", "1" + "0".repeat(400))) {
            val json = """{"d":$literal}"""
            val parsed: DoubleHolder = mapper.readValue(json)
            assertEquals(JsonField.Raw(RawJson.Num.of(literal)), parsed.d, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }
        val float: FloatHolder = mapper.readValue("""{"f":1e39}""")
        assertEquals(JsonField.Raw(RawJson.Num.of("1e39")), float.f)
        assertEquals("""{"f":1e39}""", mapper.writeValueAsString(float))
        // Underflow is ordinary rounding, and a quoted "Infinity" is a string Jackson coerces on purpose.
        assertEquals(JsonField.Known(0.0), mapper.readValue<DoubleHolder>("""{"d":1e-400}""").d)
        val quoted: DoubleHolder = mapper.readValue("""{"d":"Infinity"}""")
        assertEquals(JsonField.Known(Double.POSITIVE_INFINITY), quoted.d)
        assertEquals("""{"d":"Infinity"}""", mapper.writeValueAsString(quoted))
        // A permissive mapper parses a quoted literal too: overflowing digits make it Raw, kept verbatim.
        val quotedOverflow: DoubleHolder = permissive.readValue("""{"d":"1e400"}""")
        assertEquals(JsonField.Raw(RawJson.Str("1e400")), quotedOverflow.d)
        assertEquals("""{"d":"1e400"}""", permissive.writeValueAsString(quotedOverflow))
        val quotedInfinity: DoubleHolder = permissive.readValue("""{"d":"Infinity"}""")
        assertEquals(JsonField.Known(Double.POSITIVE_INFINITY), quotedInfinity.d)
    }

    @Test
    fun `an overflowing float unwrapped from a single-element array is Raw and re-emitted verbatim`() {
        val unwrapping =
            JacksonObjectMappers.defaultObjectMapper().enable(DeserializationFeature.UNWRAP_SINGLE_VALUE_ARRAYS)
        for (literal in listOf("1e400", "-1e400", "1" + "0".repeat(400))) {
            val json = """{"d":[$literal]}"""
            val parsed: DoubleHolder = unwrapping.readValue(json)
            assertEquals(JsonField.Raw(RawJson.Arr.of(listOf(RawJson.Num.of(literal)))), parsed.d, "decoding $literal")
            assertEquals(json, unwrapping.writeValueAsString(parsed), "re-encoding $literal")
        }
        val float: FloatHolder = unwrapping.readValue("""{"f":[1e39]}""")
        assertEquals(JsonField.Raw(RawJson.Arr.of(listOf(RawJson.Num.of("1e39")))), float.f)
        assertEquals(JsonField.Known(1.5), unwrapping.readValue<DoubleHolder>("""{"d":[1.5]}""").d)

        // A lenient non-numeric token has no digits, so it stays Known when unwrapped as well.
        val lenientUnwrapping =
            unwrapping.readerFor(Reading::class.java).with(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
        for ((token, expected) in listOf("NaN" to Double.NaN, "-INF" to Double.NEGATIVE_INFINITY)) {
            val reading = lenientUnwrapping.readValue<Reading>("""{"d":[$token],"other":"x"}""")
            assertEquals(JsonField.Known(expected), reading.d, token)
            assertEquals("x", reading.other, token)
        }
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
        // Under the same mapper a digit literal that overflows is still Raw: its digits decide, not the feature.
        assertEquals(JsonField.Raw(RawJson.Num.of("1e400")), lenient.readValue<DoubleHolder>("""{"d":1e400}""").d)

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
    fun `a lenient non-numeric token binds inside a Known value as it does for a plain property`() {
        // With BigDecimal floats on, a tree or untyped map keeps NaN as a double rather than parse it as a decimal.
        val decimal = lenient.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        val json = """{"n":NaN}"""
        val node = decimal.readValue<JsonField<JsonNode>>(json)
        assertEquals(JsonField.Known(decimal.readTree(json)), node)
        assertTrue(node.getOrNull()!!["n"].isDouble)
        val plainMap: Map<String, Any> = decimal.readValue(json)
        assertEquals(JsonField.Known(plainMap), decimal.readValue<JsonField<Map<String, Any>>>(json))
        // A text reader sees the token as spelled, not the double's own rendering.
        for (token in listOf("-INF", "+INF", "NaN")) {
            val plain: String = lenient.readValue(token)
            assertEquals(JsonField.Known(plain), lenient.readValue<JsonField<String>>(token), token)
        }
        assertEquals(JsonField.Known("-INF"), lenient.readValue<JsonField<String>>("-INF"))
    }

    @Test
    fun `a Float element binds the same value as a plain Float property`() {
        // Just above the midpoint between 1f and the next float up. Parsed as a float it rounds up; rounded
        // through a double first it lands exactly on the midpoint, which then ties to even (down to 1f).
        val literal = "1.000000059604644775390625001"
        val plain = mapper.readValue<PlainFloat>("""{"f":$literal}""").f
        assertEquals(Math.nextUp(1f), plain)
        assertEquals(JsonField.Known(plain), mapper.readValue<FloatHolder>("""{"f":$literal}""").f)
        assertEquals(JsonField.Known(listOf(plain, 0.5f)), mapper.readValue<FloatList>("""{"fs":[$literal,0.5]}""").fs)
    }

    @Test
    fun `a value-level JDK failure is captured as Raw without failing the document`() {
        val event: Event = mapper.readValue("""{"t":1e20,"other":"x"}""")
        assertEquals(JsonField.Raw(RawJson.Num.of("1e20")), event.t)
        assertEquals("x", event.other)

        for (literal in listOf("1e9999999999", "1e-9999999999")) {
            val json = """{"d":$literal}"""
            val parsed: DecimalHolder = mapper.readValue(json)
            assertEquals(JsonField.Raw(RawJson.Num.of(literal)), parsed.d, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }

        // A bare mapper accepts float-to-integer coercion, so the BigInteger bind reaches the BigDecimal parse.
        val bare = JsonMapper.builder().addModule(KotlinModule.Builder().build()).addModule(JsonFieldModule()).build()
        assertEquals(
            JsonField.Raw(RawJson.Num.of("1e9999999999")),
            bare.readValue<BigIntegerHolder>("""{"b":1e9999999999}""").b,
        )
        assertEquals(JsonField.Known(BigInteger("100")), bare.readValue<BigIntegerHolder>("""{"b":1e2}""").b)
    }

    @Test
    fun `a value-level failure wrapped by a collection or bean deserializer is captured as Raw`() {
        val json = """{"ts":[1e20],"ds":[-9223372036854775808.5],"box":{"d":1e9999999999},"other":"x"}"""
        val parsed: Wrapped = mapper.readValue(json)
        assertEquals(JsonField.Raw(RawJson.Arr.of(listOf(RawJson.Num.of("1e20")))), parsed.ts)
        assertEquals(JsonField.Raw(RawJson.Arr.of(listOf(RawJson.Num.of("-9223372036854775808.5")))), parsed.ds)
        assertEquals(JsonField.Raw(RawJson.Obj.of(mapOf("d" to RawJson.Num.of("1e9999999999")))), parsed.box)
        assertEquals("x", parsed.other)
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a definition error Jackson finds lazily during the bind fails the decode instead of becoming Raw`() {
        fun assertDefinitionFailure(error: Throwable) {
            val causes = generateSequence(error) { it.cause }
            assertTrue(causes.any { it is IllegalArgumentException && it !is NumberFormatException }, error.toString())
        }
        val pet = """{"pet":{"type":"dog","born":"2020-01-01"}}"""
        // A plain property fails, so the JsonField must too, on every read: nothing is cached as Raw.
        assertDefinitionFailure(assertFailsWith<JsonMappingException> { mapper.readValue<PlainBadPet>(pet) })
        repeat(2) {
            assertDefinitionFailure(assertFailsWith<JsonMappingException> { mapper.readValue<BadPet>(pet) })
        }
        // Nested in a bean, Jackson wraps the bare IllegalArgumentException with a path first.
        val wrapped = """{"wrap":$pet}"""
        assertDefinitionFailure(assertFailsWith<JsonMappingException> { mapper.readValue<BadWrapHolder>(wrapped) })
    }

    @Test
    fun `a value the model rejects while it is read is captured as Raw however the model is bound`() {
        // Each rejection is an IllegalArgumentException, bare or wrapped with a path in a plain
        // JsonMappingException, the same shapes a definition error takes; only its origin tells them apart.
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
            assertEquals(JsonField.Raw(mapper.readValue(value, RawJson::class.java)), fields[name], name)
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
    fun `an IllegalArgumentException with no stack trace fails the decode since its origin is unknown`() {
        for (json in listOf("""{"one":1}""", """{"many":[1]}""")) {
            val error = assertFailsWith<JsonMappingException>(json) { mapper.readValue<UnplaceableHolder>(json) }
            assertTrue(generateSequence(error as Throwable) { it.cause }.any { it.message == "no stack trace" }, json)
        }
    }

    @Test
    fun `an arithmetic overflow inside the element deserializer is captured as Raw`() {
        // Long.MIN_VALUE seconds less half a second: Duration.ofSeconds overflows in Math.addExact.
        val json = """{"d":-9223372036854775808.5,"other":"x"}"""
        val span: Span = mapper.readValue(json)
        assertEquals(JsonField.Raw(RawJson.Num.of("-9223372036854775808.5")), span.d)
        assertEquals("x", span.other)
        assertEquals(json, mapper.writeValueAsString(span))
        assertEquals(JsonField.Known(Duration.ofMillis(1500)), mapper.readValue<Span>("""{"d":1.5}""").d)
    }

    @Test
    fun `an unknown enum constant is captured as Raw and re-emitted verbatim`() {
        val json = """{"color":"PURPLE"}"""
        val parsed: Paint = mapper.readValue(json)
        assertEquals(JsonField.Raw(RawJson.Str("PURPLE")), parsed.color)
        assertEquals(json, mapper.writeValueAsString(parsed))
        assertEquals(JsonField.Known(Color.RED), mapper.readValue<Paint>("""{"color":"RED"}""").color)

        val lenient =
            JacksonObjectMappers.defaultObjectMapper().enable(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        assertEquals(JsonField.Raw(RawJson.Str("PURPLE")), lenient.readValue<Paint>(json).color)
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
        assertEquals(JsonField.Raw(RawJson.Obj.of(mapOf("a" to RawJson.Num.of("1.10")))), parsed.v)
    }

    @Test
    fun `a JsonField of RawJson binds any value as Known`() {
        val parsed: JsonField<RawJson> = mapper.readValue("""[1e2]""")
        assertEquals(JsonField.Known(RawJson.Arr.of(listOf(RawJson.Num.of("1e2")))), parsed)
    }

    @Test
    fun `negative zero inside a Known value keeps its text for every reader that takes text`() {
        for (json in listOf("-0", "[1,-0]")) {
            val parsed = mapper.readValue<JsonField<RawJson>>(json)
            assertEquals(JsonField.Known(mapper.readValue(json, RawJson::class.java)), parsed, json)
            assertEquals(json, mapper.writeValueAsString(parsed), json)
        }
        val map = """{"a":-0}"""
        val parsedMap = mapper.readValue<JsonField<Map<String, RawJson>>>(map)
        assertEquals(JsonField.Known(mapOf("a" to RawJson.Num.of("-0"))), parsedMap)
        assertEquals(map, mapper.writeValueAsString(parsedMap))

        // A RawJson property, a RawJson any-setter, and a nested JsonField that does not bind.
        val carrier = """{"r":-0,"n":{"a":-0},"x":-0}"""
        val known = mapper.readValue<JsonField<Carrier>>(carrier)
        assertEquals(JsonField.Raw(RawJson.Obj.of(mapOf("a" to RawJson.Num.of("-0")))), known.getOrNull()?.n)
        assertEquals(carrier, mapper.writeValueAsString(known))

        // A plain String reads the literal, and so does one bound inside a JsonField.
        assertEquals("-0", permissive.readValue<String>("-0"))
        assertEquals(JsonField.Known("-0"), permissive.readValue<JsonField<String>>("-0"))
    }

    @Test
    fun `negative zero keeps its position however the bind moves through the value`() {
        // The default mapper ignores unknown members; a setter-bound bean skips one with skipChildren, whose
        // integers must still be counted so the -0 text lands on z and not on r.
        // An unknown scalar member is skipped too, and skipping a scalar must not move the parser at all.
        val inputs =
            listOf(
                """{"ignored":[-0,2,{"k":3}],"r":1,"z":-0}""",
                """{"ignored":[-0,2,{"k":3}],"skip":-0,"r":1,"z":-0}""",
            )
        for (json in inputs) {
            val pair = assertIs<JsonField.Known<RawPair>>(mapper.readValue<JsonField<RawPair>>(json), json).value
            assertEquals(RawJson.Num.of(1), pair.r, json)
            assertEquals(RawJson.Num.of("-0"), pair.z, json)
            assertEquals("""{"r":1,"z":-0}""", mapper.writeValueAsString(pair), json)
        }

        // A deserializer that moves with nextValue sees each literal at its own position, in every text view.
        val texts = mapper.readValue<JsonField<MemberTexts>>("""{"a":-0,"b":1,"c":-0,"d":"s"}""")
        assertEquals(listOf("-0", "1", "-0", "s"), texts.getOrNull()?.texts)
        val lenientTexts = lenient.readValue<JsonField<MemberTexts>>("""{"a":-INF,"b":2.50,"c":NaN}""")
        assertEquals(listOf("-INF", "2.50", "NaN"), lenientTexts.getOrNull()?.texts)
    }

    @Test
    fun `an unknown scalar member ahead of bound members is skipped without losing them`() {
        // The float puts the bind on the buffered parser; the default mapper skips "skip" with skipChildren.
        val json = """{"price":1.5,"skip":7,"name":"x","r":-0}"""
        val product = mapper.readValue<JsonField<Product>>(json)
        val bound = assertIs<JsonField.Known<Product>>(product).value
        assertEquals(1.5, bound.price)
        assertEquals("x", bound.name)
        assertEquals(RawJson.Num.of("-0"), bound.r)
        assertEquals("""{"price":1.5,"name":"x","r":-0}""", mapper.writeValueAsString(product))
    }

    @Test
    fun `integer negative zero that Jackson buffers itself arrives as zero while other literals keep their text`() {
        // Pins a codec limit SERDE-43 allows: Jackson copies members ahead of a trailing type id, and
        // @JsonUnwrapped properties, into its own buffer as native integers before this module sees them.
        val first = assertIs<Sample>(mapper.readValue<Tagged>("""{"type":"sample","s":-0,"r":-0,"zz":-0}"""))
        assertEquals(JsonField.Raw(RawJson.Num.of("-0")), first.s)
        assertEquals(RawJson.Num.of("-0"), first.r)
        assertEquals(mapOf("zz" to RawJson.Num.of("-0")), first.extra())

        val last =
            assertIs<Sample>(
                mapper.readValue<Tagged>("""{"s":-0,"r":-0,"zz":-0,"f":-0.0,"b":1E+2,"c":1.10,"type":"sample"}"""),
            )
        assertEquals(JsonField.Raw(RawJson.Num.of("0")), last.s)
        assertEquals(RawJson.Num.of("0"), last.r)
        val floats = mapOf("f" to RawJson.Num.of("-0.0"), "b" to RawJson.Num.of("1E+2"), "c" to RawJson.Num.of("1.10"))
        assertEquals(mapOf("zz" to RawJson.Num.of("0")) + floats, last.extra())

        val unwrapped = mapper.readValue<Unwrapping>("""{"raw":[-0,-0.0,1E+2,1.10],"n":[-0]}""").part
        val raw = listOf("0", "-0.0", "1E+2", "1.10").map { RawJson.Num.of(it) }
        assertEquals(RawJson.Arr.of(raw), unwrapped?.raw)
        assertEquals(JsonField.Raw(RawJson.Arr.of(listOf(RawJson.Num.of("0")))), unwrapped?.n)
    }

    // ----- number fidelity -----

    @Test
    fun `numbers in a Raw value round-trip verbatim`() {
        val literals =
            listOf(
                "1.000000000000000001", "3.141592653589793238462643383279", "1e400", "-1e400", "1.0E-330",
                "1.10", "100.0", "100.000", "1E+2", "2.5e-3", "-0", "-0.0", "9007199254740993",
                "123456789012345678901234567890",
            )
        for (literal in literals) {
            val json = """{"x":$literal}"""
            val parsed: Holder = mapper.readValue(json)
            assertEquals(JsonField.Raw(RawJson.Num.of(literal)), parsed.x, "decoding $literal")
            assertEquals(json, mapper.writeValueAsString(parsed), "re-encoding $literal")
        }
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
    fun `a large long id binds exactly`() {
        assertEquals(
            JsonField.Known(9007199254740993L),
            mapper.readValue<JsonField<Long>>("""9007199254740993"""),
        )
    }

    @Test
    fun `integers inside a Known value bind to the same types as a plain property`() {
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

    @Test
    fun `numbers a source holds natively bind to the same types and values as a plain property`() {
        val decimal = BigDecimal("0.1000000000000000000001")
        val members = mapOf("x" to decimal, "f" to 0.1f, "s" to 5.toShort(), "d" to 0.25)
        val tree = mapOf("x" to decimal, "f" to 0.1f)
        val source =
            mapOf(
                "v" to members,
                "p" to members,
                "nv" to decimal,
                "np" to decimal,
                "jv" to tree,
                "jp" to tree,
                "dv" to 0.1f,
                "dp" to 0.1f,
            )
        val converted = mapper.convertValue(source, NativeNumbers::class.java)
        assertEquals(decimal, converted.p["x"])
        assertEquals(0.1f, converted.p["f"])
        assertEquals(5.toShort(), converted.p["s"])
        assertKnownMatchesPlain(converted)

        // treeToValue over a DecimalNode and a FloatNode.
        val sourceTree: JsonNode = mapper.valueToTree(source)
        assertTrue(sourceTree["nv"].isBigDecimal)
        assertTrue(sourceTree["dv"].isFloat)
        assertKnownMatchesPlain(mapper.treeToValue(sourceTree, NativeNumbers::class.java))

        // A tree read with USE_BIG_DECIMAL_FOR_FLOATS holds decimals that a default-mapper bind sees natively.
        val decimalJson =
            """{"v":{"x":$decimal},"p":{"x":$decimal},"nv":$decimal,"np":$decimal,""" +
                """"jv":{"x":$decimal},"jp":{"x":$decimal}}"""
        val decimalTree = mapper.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(decimalJson)
        assertTrue(decimalTree["nv"].isBigDecimal)
        val fromDecimalTree = mapper.treeToValue(decimalTree, NativeNumbers::class.java)
        assertEquals(decimal, fromDecimalTree.np)
        assertKnownMatchesPlain(fromDecimalTree)
    }

    /** Each JsonField of [numbers] equals its plain twin, types included, and re-encodes identically. */
    private fun assertKnownMatchesPlain(numbers: NativeNumbers) {
        val pairs =
            listOf(numbers.v to numbers.p, numbers.nv to numbers.np, numbers.jv to numbers.jp, numbers.dv to numbers.dp)
        for ((field, plain) in pairs) {
            if (plain == null) {
                assertSame(JsonField.Missing, field)
                continue
            }
            assertEquals(JsonField.Known(plain), field)
            assertEquals(mapper.writeValueAsString(plain), mapper.writeValueAsString(field))
        }
        val plainTypes = numbers.p.mapValues { it.value.javaClass }
        assertEquals(plainTypes, numbers.v.getOrNull()?.mapValues { it.value.javaClass })
    }

    @Test
    fun `a JsonNode inside a Known value matches the tree a plain read builds`() {
        val json = """{"a":5,"z":-0,"b":[1000000000,9000000000000000000,123456789012345678901234567890,1.10,1e400]}"""
        val field = mapper.readValue<JsonField<JsonNode>>(json)
        assertEquals(JsonField.Known(mapper.readTree(json)), field)
        assertTrue(field.getOrNull()!!["a"].isInt)
        // Negative zero binds as the int zero a plain read builds, not an arbitrary-precision zero.
        assertTrue(field.getOrNull()!!["z"].isInt)

        val nested = mapper.readValue<JsonField<NodeBean>>("""{"node":{"a":5}}""")
        assertEquals(mapper.readTree("""{"a":5}"""), nested.getOrNull()?.node)
    }

    @Test
    fun `negative zero survives inside a Raw container`() {
        val json = """{"m":{"a":-0,"b":"x"}}"""
        val parsed = mapper.readValue<Map<String, JsonField<Map<String, Int>>>>(json)
        assertTrue(parsed.getValue("m").isRaw)
        assertEquals(json, mapper.writeValueAsString(parsed))

        // Each negative zero keeps its sign by position, among other integers, zeros, and floats.
        val mixed = """{"n":[-0,1,0,{"k":-0},-0.0,2,-0]}"""
        val holder: IntHolder = mapper.readValue(mixed)
        assertTrue(holder.n.isRaw)
        assertEquals(mixed, mapper.writeValueAsString(holder))
    }

    // ----- creator-bound models -----

    @Test
    fun `a missing creator property decodes to Missing and is omitted on write`() {
        val empty: CreatorBound = mapper.readValue("""{}""")
        assertSame(JsonField.Missing, empty.name)
        assertSame(JsonField.Missing, empty.count)
        assertEquals("""{}""", mapper.writeValueAsString(empty))

        val partial: CreatorBound = mapper.readValue("""{"name":null}""")
        assertSame(JsonField.Null, partial.name)
        assertSame(JsonField.Missing, partial.count)
        assertEquals("""{"name":null}""", mapper.writeValueAsString(partial))
    }

    @Test
    fun `an explicit JsonCreator parameter decodes a missing key to Missing`() {
        assertSame(JsonField.Missing, mapper.readValue<AnnotatedCreator>("""{}""").value)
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
                                val json = serde.serializer.serialize(mixed)
                                assertEquals(mixed, serde.deserializer.deserialize(json, Mixed::class.java), json)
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
    fun `default typing that reaches a JsonField or RawJson property fails rather than guess`() {
        val validator = BasicPolymorphicTypeValidator.builder().allowIfBaseType(Any::class.java).build()
        val typed =
            JsonMapper
                .builder()
                .addModule(KotlinModule.Builder().build())
                .addModule(JsonFieldModule())
                .activateDefaultTyping(validator, ObjectMapper.DefaultTyping.NON_FINAL)
                .build()
        assertFailsWith<InvalidDefinitionException> { typed.writeValueAsString(Holder(JsonField.known("s"))) }
        assertFailsWith<InvalidDefinitionException> { typed.writeValueAsString(RequiredRaw(RawJson.Str("s"))) }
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
        // Unwrapping a bean whose properties are JsonFields stays supported.
        val unwrapping = mapper.readValue<Unwrapping>("""{"raw":1,"n":2}""")
        assertEquals(JsonField.Known(2), unwrapping.part?.n)
    }

    @Test
    fun `an object-identity reference binds backwards but stays Raw when it points forwards`() {
        val node = """{"id":"n1","label":"a"}"""
        val backward = mapper.readValue<Graph>("""{"nodes":[$node],"first":"n1"}""")
        assertSame(backward.nodes[0], backward.first.getOrNull())
        // A forward reference has no property left to resolve into once the buffered bind is over.
        val forward = mapper.readValue<Graph>("""{"first":"n1","nodes":[$node]}""")
        assertEquals(JsonField.Raw(RawJson.Str("n1")), forward.first)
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
        val lenient = JacksonObjectMappers.defaultObjectMapper().disable(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE)
        val parsed: Zoo = lenient.readValue("""{"pet":{"type":"bird"}}""")
        assertEquals(JsonField.Raw(RawJson.Obj.of(mapOf("type" to RawJson.Str("bird")))), parsed.pet)
    }

    @Test
    fun `a property JsonFormat applies to the Known value`() {
        assertEquals("""{"id":"5"}""", mapper.writeValueAsString(Formatted(JsonField.known(5L))))
    }

    @Test
    fun `a property JsonFormat does not relax strict coercion on read, so the formatted value reads back as Raw`() {
        val parsed: Formatted = mapper.readValue("""{"id":"5"}""")
        assertEquals(JsonField.Raw(RawJson.Str("5")), parsed.id)
        assertEquals("""{"id":"5"}""", mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a broken element type definition fails instead of degrading to Raw`() {
        assertFailsWith<InvalidDefinitionException> { mapper.readValue<Broken>("""{"shape":{}}""") }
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
        assertEquals("""{}""", mapper.writeValueAsString(Holder(JsonField.Missing)))
        assertEquals("""{"x":null}""", mapper.writeValueAsString(Holder(JsonField.Null)))
        assertEquals("""{"x":"hello"}""", mapper.writeValueAsString(Holder(JsonField.known("hello"))))
        val raw = RawJson.Obj.of(mapOf("a" to RawJson.Num.of("9007199254740993"), "b" to RawJson.Null))
        val encoded = mapper.writeValueAsString(IntHolder(JsonField.Raw(raw)))
        assertEquals("""{"n":{"a":9007199254740993,"b":null}}""", encoded)
    }

    @Test
    fun `Missing degrades to null where there is no key to omit`() {
        assertEquals("null", mapper.writeValueAsString(JsonField.Missing))
        assertEquals("null", mapper.writeValueAsString(JsonField.Null))
        val list: List<JsonField<String>> = listOf(JsonField.Missing, JsonField.known("x"))
        assertEquals("""[null,"x"]""", mapper.writeValueAsString(list))
        assertEquals("""[null,"x"]""", mapper.writeValueAsString(Row(b = JsonField.known("x"))))
    }

    @Test
    fun `Missing stays omitted inside an unwrapped and renamed property`() {
        val outer = Outer(Duo(a = JsonField.known("x")))
        assertEquals("""{"p_a":"x"}""", mapper.writeValueAsString(outer))
    }

    @Test
    fun `every state round-trips through a bean property`() {
        val states: List<JsonField<String>> =
            listOf(JsonField.Missing, JsonField.Null, JsonField.Known("v"), JsonField.Raw(RawJson.Num.of("12")))
        for (state in states) {
            val json = mapper.writeValueAsString(Holder(state))
            assertEquals(Holder(state), mapper.readValue<Holder>(json), "round-trip of $state via $json")
        }
    }

    @Test
    fun `a Known raw null reads back as Null and a Known unconstrained value reads back as Raw`() {
        val rawNull = mapper.writeValueAsString(RawHolder(JsonField.known(RawJson.Null)))
        assertEquals("""{"r":null}""", rawNull)
        assertSame(JsonField.Null, mapper.readValue<RawHolder>(rawNull).r)

        val unconstrained = mapper.writeValueAsString(AnyHolder(JsonField.known(mapOf("a" to 1))))
        assertEquals("""{"v":{"a":1}}""", unconstrained)
        val expected = JsonField.Raw(RawJson.Obj.of(mapOf("a" to RawJson.Num.of(1))))
        assertEquals(expected, mapper.readValue<AnyHolder>(unconstrained).v)
    }

    @Test
    fun `Missing map values write null unless content inclusion omits empty values`() {
        val labels = mapOf("a" to JsonField.Missing, "b" to JsonField.known("x"), "c" to JsonField.Null)
        assertEquals("""{"labels":{"a":null,"b":"x","c":null}}""", mapper.writeValueAsString(Labels(labels)))
        assertEquals("""{"labels":{"b":"x","c":null}}""", mapper.writeValueAsString(SparseLabels(labels)))
    }

    @Test
    fun `nulls AS_EMPTY decodes an explicit null to Missing`() {
        assertSame(JsonField.Missing, mapper.readValue<NullsAsEmpty>("""{"x":null}""").x)
        assertEquals(JsonField.Known("v"), mapper.readValue<NullsAsEmpty>("""{"x":"v"}""").x)
    }

    @Test
    fun `map values decode and encode each state`() {
        val json = """{"a":1,"b":"x","c":null,"d":99999999999}"""
        val parsed: Map<String, JsonField<Int>> = mapper.readValue(json)
        assertEquals(
            mapOf(
                "a" to JsonField.Known(1),
                "b" to JsonField.Raw(RawJson.Str("x")),
                "c" to JsonField.Null,
                "d" to JsonField.Raw(RawJson.Num.of("99999999999")),
            ),
            parsed,
        )
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    // ----- RawJson pass-through -----

    @Test
    fun `an any-setter captures unknown members and the any-getter re-emits them byte for byte`() {
        val json =
            """{"id":9007199254740993,"price":1.000000000000000001,"huge":1e400,"scaled":1.10,"exp":1E+2,""" +
                """"negz":-0,"nested":{"a":[true,false,null,"s\"q"]},"nil":null}"""
        val parsed: Envelope = mapper.readValue(json)
        assertEquals(JsonField.Known(9007199254740993L), parsed.id)
        assertEquals(RawJson.Num.of("1e400"), parsed.extra()["huge"])
        assertSame(RawJson.Null, parsed.extra()["nil"])
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a map of RawJson decodes explicit null as RawJson Null and round-trips`() {
        val json = """{"extra":{"a":1.10,"b":null,"c":[1e400,"t"]}}"""
        val parsed: Bag = mapper.readValue(json)
        assertSame(RawJson.Null, parsed.extra["b"])
        assertEquals(json, mapper.writeValueAsString(parsed))
    }

    @Test
    fun `a top-level RawJson round-trips and a top-level null is RawJson Null`() {
        val json = """[1,2.50,{"x":-0,"y":"z"},[],{}]"""
        val parsed: RawJson = mapper.readValue(json, RawJson::class.java)
        assertEquals(json, mapper.writeValueAsString(parsed))
        assertSame(RawJson.Null, mapper.readValue("null", RawJson::class.java))
        assertEquals(RawJson.Str("s"), mapper.readValue("\"s\"", RawJson::class.java))
    }

    @Test
    fun `an absent RawJson creator parameter has no value while an explicit null is RawJson Null`() {
        assertSame(RawJson.Null, mapper.readValue<RequiredRaw>("""{"any":null}""").any)
        assertFailsWith<MismatchedInputException> { mapper.readValue<RequiredRaw>("""{}""") }
    }

    @Test
    fun `a RawJson subtype target accepts only that shape`() {
        val obj = mapper.readValue<ObjHolder>("""{"obj":{"k":1}}""").obj
        assertEquals(RawJson.Obj.of(mapOf("k" to RawJson.Num.of(1))), obj)
        assertNull(mapper.readValue<ObjHolder>("""{"obj":null}""").obj)
        val error = assertFailsWith<MismatchedInputException> { mapper.readValue<ObjHolder>("""{"obj":[1]}""") }
        assertTrue(error.originalMessage.contains("RawJson\$Obj"), error.originalMessage)
    }

    /** Holds what [StartConsumingDeserializer] decoded. */
    class AfterStart(val value: Any?)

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
        val reader = JacksonObjectMappers.defaultObjectMapper().registerModule(module)
        return reader.readValue(json, AfterStart::class.java).value
    }

    @Test
    fun `decoding can resume inside an object whose start token was already consumed`() {
        val expected =
            RawJson.Obj.of(mapOf("a" to RawJson.Num.of(1), "b" to RawJson.Arr.of(listOf(RawJson.Num.of("2.0")))))
        assertEquals(expected, readAfterStart("""{"a":1,"b":[2.0]}""", object : TypeReference<RawJson>() {}))
        assertSame(RawJson.Obj.EMPTY, readAfterStart("""{}""", object : TypeReference<RawJson>() {}))

        val mapField = object : TypeReference<JsonField<Map<String, Int>>>() {}
        assertEquals(JsonField.Known(mapOf("a" to 1)), readAfterStart("""{"a":1}""", mapField))
        assertEquals(JsonField.Known(emptyMap<String, Int>()), readAfterStart("""{}""", mapField))
        assertEquals(
            JsonField.Raw(RawJson.Obj.of(mapOf("a" to RawJson.Str("x")))),
            readAfterStart("""{"a":"x"}""", mapField),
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

        fun levels(root: RawJson): Int {
            var node = root
            var levels = 0
            while (node is RawJson.Arr && !node.isEmpty()) {
                node = node[0]
                levels++
            }
            return levels
        }
        assertEquals(depth - 1, levels(deep.readValue(json, RawJson::class.java)))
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
        assertFailsWith<MismatchedInputException> { mapper.readValue(truncated(), RawJson::class.java) }
        assertFailsWith<MismatchedInputException> {
            mapper.readValue(truncated(), object : TypeReference<JsonField<Int>>() {})
        }
    }

    @Test
    fun `RawJson numbers keep their integral or decimal type through a TokenBuffer`() {
        assertEquals(5, mapper.convertValue(RawJson.Num.of("5"), Int::class.java))
        assertEquals(BigDecimal("1.10"), mapper.convertValue(RawJson.Num.of("1.10"), BigDecimal::class.java))
        val obj =
            RawJson.Obj.of(
                mapOf(
                    "n" to RawJson.Num.of(7),
                    "l" to RawJson.Num.of("9000000000000000000"),
                    "b" to RawJson.Num.of("123456789012345678901234567890"),
                    "f" to RawJson.Num.of("0.5"),
                    "e" to RawJson.Num.of("1e400"),
                    "E" to RawJson.Num.of("1E+2"),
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
        assertEquals(obj, mapper.convertValue(obj, RawJson::class.java))
        assertEquals(mapper.readTree("[7]"), mapper.valueToTree<JsonNode>(RawJson.Arr.of(listOf(RawJson.Num.of(7)))))
    }

    @Test
    fun `a TokenBuffer holding a Raw value replays as JSON`() {
        val raw = RawJson.Arr.of(listOf(RawJson.Num.of(5), RawJson.Num.of("-0"), RawJson.Num.of("1.10")))
        val buffer = TokenBuffer(mapper, false)
        mapper.writeValue(buffer, IntHolder(JsonField.Raw(raw)))
        // Negative zero is integral but unsigned in Jackson's own representation.
        assertEquals("""{"n":[5,0,1.10]}""", mapper.writeValueAsString(buffer))

        val converted = mapper.convertValue(RawJson.Arr.of(listOf(RawJson.Num.of(7))), TokenBuffer::class.java)
        assertEquals("[7]", mapper.writeValueAsString(converted))

        // Exponent-only literals are floats, replayed verbatim.
        val exponents = RawJson.Obj.of(mapOf("e" to RawJson.Num.of("1e400"), "E" to RawJson.Num.of("1E+2")))
        val replayed = mapper.convertValue(exponents, TokenBuffer::class.java)
        assertEquals("""{"e":1e400,"E":1E+2}""", mapper.writeValueAsString(replayed))
    }

    @Test
    fun `byte arrays become Base64 while other embedded values and lenient non-numeric numbers are rejected`() {
        val bytes = mapOf("v" to byteArrayOf(1, 2, 3))
        val converted = mapper.convertValue(bytes, object : TypeReference<Map<String, RawJson>>() {})
        assertEquals(mapOf("v" to RawJson.Str("AQID")), converted)
        assertEquals(mapper.readValue<Map<String, RawJson>>(mapper.writeValueAsString(bytes)), converted)

        val embedded = TokenBuffer(mapper, false).apply { writeEmbeddedObject(Any()) }
        assertFailsWith<MismatchedInputException> { mapper.readValue(embedded.asParser(), RawJson::class.java) }

        val error = assertFailsWith<MismatchedInputException> { lenient.readValue("NaN", RawJson::class.java) }
        assertTrue(error.originalMessage.contains("NaN"), error.originalMessage)

        // Through a JsonField the bind fails under strict coercion, and the Raw rebuild rejects the token as spelled.
        val cases =
            listOf(
                "NaN" to object : TypeReference<JsonField<String>>() {},
                "-INF" to object : TypeReference<JsonField<Int>>() {},
            )
        for ((token, type) in cases) {
            val failure = assertFailsWith<MismatchedInputException> { readStrictLenient(token, type) }
            assertTrue(failure.originalMessage.contains("'$token'"), failure.originalMessage)
        }
    }

    // ----- registration -----

    @Test
    fun `JacksonSerde from a bare mapper wires JsonField and RawJson`() {
        val serde = JacksonSerde.from(ObjectMapper().registerKotlinModule())
        assertEquals("""{}""", serde.serializer.serialize(Holder(JsonField.Missing)))
        val decimal = serde.deserializer.deserialize("""{"d":1.000000000000000001}""", DecimalHolder::class.java)
        assertEquals(JsonField.Known(BigDecimal("1.000000000000000001")), decimal.d)
        val raw = serde.deserializer.deserialize("""{"n":{"v":1e400}}""", IntHolder::class.java)
        assertEquals(JsonField.Raw(RawJson.Obj.of(mapOf("v" to RawJson.Num.of("1e400")))), raw.n)
        assertEquals("""{"n":{"v":1e400}}""", serde.serializer.serialize(raw))
    }

    @Test
    fun `JacksonSerde from a default mapper registers the module harmlessly and leaves a bare mapper untouched`() {
        val serde = JacksonSerde.from(JacksonObjectMappers.defaultObjectMapper())
        val mixed = Mixed(pet = JsonField.known(Dog("rex")), n = JsonField.Raw(RawJson.Num.of("1e400")))
        val json = serde.serializer.serialize(mixed)
        assertEquals("""{"pet":{"type":"dog","name":"rex"},"n":1e400}""", json)
        assertEquals(mixed, serde.deserializer.deserialize(json, Mixed::class.java))

        val bare = ObjectMapper().registerKotlinModule()
        JacksonSerde.from(bare)
        assertNotEquals("""{}""", bare.writeValueAsString(Holder(JsonField.Missing)))
    }

    @Test
    fun `JacksonSerde from wires JsonField even when Tristate registration is skipped`() {
        val serde = JacksonSerde.from(ObjectMapper().registerKotlinModule(), registerTristate = false)
        assertEquals("""{}""", serde.serializer.serialize(Holder(JsonField.Missing)))
    }

    @Test
    fun `JacksonSerde from a mapper subclass without copy wires the supplied mapper itself`() {
        for (registerTristate in listOf(true, false)) {
            val noCopy = NoCopyMapper().registerKotlinModule()
            val serde = JacksonSerde.from(noCopy, registerTristate)
            assertSame(noCopy, serde.mapper, "registerTristate=$registerTristate")
            assertEquals("""{}""", serde.serializer.serialize(Holder(JsonField.Missing)))
            val raw = serde.deserializer.deserialize("""{"d":1e400}""", DoubleHolder::class.java)
            assertEquals(JsonField.Raw(RawJson.Num.of("1e400")), raw.d)
            assertEquals("""{"d":1e400}""", serde.serializer.serialize(raw))
            // Tristate.Absent is omitted only when the Tristate module was registered too.
            val absentOmitted = serde.serializer.serialize(Patch()) == "{}"
            assertEquals(registerTristate, absentOmitted, "registerTristate=$registerTristate")
        }
    }

    @Test
    fun `the module registered by from takes precedence over a caller module, but not over a later one`() {
        fun marking(): SimpleModule =
            SimpleModule()
                .addSerializer(RawJson::class.java, MarkerSerializer())
                .addSerializer(JsonField::class.java, MarkerSerializer())
        val raw = RawJson.Num.of("1e400")
        val known = Holder(JsonField.known("v"))

        val shadowed = JacksonSerde.from(ObjectMapper().registerKotlinModule().registerModule(marking()))
        assertEquals("1e400", shadowed.serializer.serialize(raw))
        assertEquals("""{"x":"v"}""", shadowed.serializer.serialize(known))

        val customised = JacksonSerde.withDefaults()
        customised.mapper.registerModule(marking())
        assertEquals("\"custom\"", customised.serializer.serialize(raw))
        assertEquals("""{"x":"custom"}""", customised.serializer.serialize(known))
        // Missing is still omitted: that is the property writer's job, not the value serializer's.
        assertEquals("""{}""", customised.serializer.serialize(Holder(JsonField.Missing)))
    }

    @Test
    fun `a caller module that shares the simple name does not shadow the SDK module`() {
        val sameName = SimpleModule("JsonFieldModule", Version.unknownVersion())
        val serde = JacksonSerde.from(ObjectMapper().registerKotlinModule().registerModule(sameName))
        assertEquals("""{}""", serde.serializer.serialize(Holder(JsonField.Missing)))
    }
}
