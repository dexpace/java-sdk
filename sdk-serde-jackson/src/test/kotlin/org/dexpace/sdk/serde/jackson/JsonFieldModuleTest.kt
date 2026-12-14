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
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyOrder
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonUnwrapped
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.json.JsonReadFeature
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.exc.MismatchedInputException
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.RawJson
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    private val mapper: ObjectMapper = JacksonObjectMappers.defaultObjectMapper()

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
    fun `a broken element type definition fails instead of degrading to Raw`() {
        assertFailsWith<InvalidDefinitionException> { mapper.readValue<Broken>("""{"shape":{}}""") }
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
        var node: RawJson = deep.readValue("[".repeat(depth) + "]".repeat(depth), RawJson::class.java)
        var levels = 0
        while (node is RawJson.Arr && !node.isEmpty()) {
            node = node[0]
            levels++
        }
        assertEquals(depth - 1, levels)
    }

    @Test
    fun `RawJson numbers keep their integral or decimal type through a TokenBuffer`() {
        assertEquals(5, mapper.convertValue(RawJson.Num.of("5"), Int::class.java))
        assertEquals(BigDecimal("1.10"), mapper.convertValue(RawJson.Num.of("1.10"), BigDecimal::class.java))
        val obj = RawJson.Obj.of(mapOf("n" to RawJson.Num.of(7), "f" to RawJson.Num.of("0.5")))
        val tree: JsonNode = mapper.valueToTree(obj)
        assertTrue(tree["n"].isIntegralNumber)
        assertTrue(tree["f"].isFloatingPointNumber)
    }

    @Test
    fun `values JSON cannot represent are rejected rather than mangled`() {
        assertFailsWith<IllegalArgumentException> {
            mapper.convertValue(mapOf("v" to byteArrayOf(1)), object : TypeReference<Map<String, RawJson>>() {})
        }
        val lenient =
            JsonMapper
                .builder()
                .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
                .addModule(KotlinModule.Builder().build())
                .addModule(JsonFieldModule())
                .build()
        val error = assertFailsWith<MismatchedInputException> { lenient.readValue("NaN", RawJson::class.java) }
        assertTrue(error.originalMessage.contains("NaN"), error.originalMessage)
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
    fun `JacksonSerde from wires JsonField even when Tristate registration is skipped`() {
        val serde = JacksonSerde.from(ObjectMapper().registerKotlinModule(), registerTristate = false)
        assertEquals("""{}""", serde.serializer.serialize(Holder(JsonField.Missing)))
    }
}
