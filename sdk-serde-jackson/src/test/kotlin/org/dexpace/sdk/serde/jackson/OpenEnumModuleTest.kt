/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.Version
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.MapperFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.annotation.JsonSerialize
import com.fasterxml.jackson.databind.deser.DefaultDeserializationContext
import com.fasterxml.jackson.databind.deser.DeserializationProblemHandler
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.std.StdSerializer
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.OpenEnum
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.serde.encodeToBytes
import org.dexpace.sdk.core.serde.typeRef
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OpenEnumModuleTest {
    /** Open enum declared the way generated code would declare it, caching known singletons. */
    class Tier private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        enum class Known(val wireValue: String) {
            GOLD("gold"),
            SILVER("silver"),
        }

        enum class Value {
            GOLD,
            SILVER,
            UNKNOWN,
        }

        companion object {
            private val DESCRIPTOR = Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }

            @JvmField val GOLD: Tier = Tier("gold")

            @JvmField val SILVER: Tier = Tier("silver")

            @JvmStatic fun of(value: String): Tier =
                when (value) {
                    "gold" -> GOLD
                    "silver" -> SILVER
                    else -> Tier(value)
                }
        }
    }

    /** Declares `of` without `@JvmStatic`, so no static factory exists for the codec to find. */
    class CompanionOnly private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            fun of(value: String): CompanionOnly = CompanionOnly(value)
        }
    }

    /** A factory that rejects one input, to pin how a throwing factory surfaces. */
    class Strict private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): Strict {
                require(value != "forbidden") { "forbidden is rejected" }
                if (value == "io") throw IOException("io is rejected")
                return Strict(value)
            }
        }
    }

    /** A factory that returns `null` for one input, as a careless Java factory could. */
    class NullFactory private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): NullFactory? = if (value == "none") null else NullFactory(value)
        }
    }

    /** Customised per type through annotations, which Jackson consults before any module handler. */
    @JsonSerialize(using = ShoutingSerializer::class)
    @JsonDeserialize(using = LowercasingDeserializer::class)
    class Annotated private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): Annotated = Annotated(value)
        }
    }

    class ShoutingSerializer : StdSerializer<Annotated>(Annotated::class.java) {
        override fun serialize(
            value: Annotated,
            gen: JsonGenerator,
            provider: SerializerProvider,
        ) {
            gen.writeString(value.rawValue.uppercase())
        }
    }

    class LowercasingDeserializer : StdDeserializer<Annotated>(Annotated::class.java) {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): Annotated = Annotated.of(p.text.lowercase())
    }

    class FallbackHandler : DeserializationProblemHandler() {
        override fun handleUnexpectedToken(
            ctxt: DeserializationContext,
            targetType: JavaType,
            t: JsonToken,
            p: JsonParser,
            failureMsg: String?,
        ): Any? = if (targetType.rawClass == Tier::class.java) Tier.of("fallback") else NOT_HANDLED

        override fun handleInstantiationProblem(
            ctxt: DeserializationContext,
            instClass: Class<*>,
            argument: Any?,
            t: Throwable,
        ): Any? = if (instClass == Strict::class.java) Strict.of("fallback:$argument") else NOT_HANDLED
    }

    class InstanceFactory private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        fun of(value: String): InstanceFactory = InstanceFactory(value)

        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }
        }
    }

    class WideFactory private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): OpenEnum<*, *> = WideFactory(value)
        }
    }

    class Drifted private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Drifted.Value>(rawValue, DESCRIPTOR) {
        enum class Value {
            GOLD,
            SILVER,
            BRONZE,
            UNKNOWN,
        }

        companion object {
            private val DESCRIPTOR = Descriptor(Tier.Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): Drifted = Drifted(value)
        }
    }

    class UncopyableMapper : ObjectMapper()

    class PrefixedTierSerializer : StdSerializer<Tier>(Tier::class.java) {
        override fun serialize(
            value: Tier,
            gen: JsonGenerator,
            provider: SerializerProvider,
        ) {
            gen.writeString("custom:${value.rawValue}")
        }
    }

    data class Account(
        val name: String,
        val tier: Tier,
        val previousTier: Tier? = null,
    )

    data class Restricted(val level: Strict)

    data class Misdeclared(val kind: CompanionOnly)

    data class WithInstanceFactory(val kind: InstanceFactory)

    data class WithNullFactory(val kind: NullFactory)

    data class WithWideFactory(val kind: WideFactory)

    data class Legacy(val tier: Drifted)

    data class TierPatch(val tier: Tristate<Tier> = Tristate.Absent)

    data class TierQuotas(val quotas: Map<Tier, Int>)

    private val serde = JacksonSerde.withDefaults()

    private inline fun <reified T : Any> encode(
        value: T,
        target: Serde = serde,
    ): String = target.encodeToBytes(value, typeRef<T>()).decodeToString()

    private inline fun <reified T : Any> decode(
        json: String,
        target: Serde = serde,
    ): T = target.decode(json.toByteArray(), typeRef<T>())

    private fun decodeTier(json: String): Tier = decode(json)

    private fun causeMessages(failure: Throwable): String =
        generateSequence(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }

    @Test
    fun `known value encodes as its raw JSON string and decodes back to the known variant`() {
        assertEquals("\"gold\"", encode(Tier.GOLD))

        val decoded = decodeTier("\"gold\"")
        assertEquals(Tier.GOLD, decoded)
        assertSame(Tier.GOLD, decoded)
        assertEquals(Tier.Known.GOLD, decoded.known())
        assertEquals(Tier.Value.GOLD, decoded.value())
    }

    @Test
    fun `unknown value decodes without throwing and re-encodes verbatim`() {
        val decoded = decodeTier("\"platinum\"")

        assertTrue(decoded.isUnknown)
        assertEquals(Tier.Value.UNKNOWN, decoded.value())
        assertEquals("platinum", decoded.rawValue)
        assertEquals("\"platinum\"", encode(decoded))
    }

    @Test
    fun `any string decodes, including the empty string`() {
        val decoded = decodeTier("\"\"")

        assertTrue(decoded.isUnknown)
        assertEquals("", decoded.rawValue)
    }

    @Test
    fun `open enum round-trips as a DTO field, known and unknown`() {
        val original = Account(name = "ada", tier = Tier.SILVER, previousTier = Tier.of("bronze"))

        val json = encode(original)
        assertEquals("""{"name":"ada","tier":"silver","previousTier":"bronze"}""", json)

        val decoded: Account = decode(json)
        assertEquals(original, decoded)
        assertEquals(Tier.Known.SILVER, decoded.tier.known())
        assertTrue(decoded.previousTier!!.isUnknown)
    }

    @Test
    fun `a JSON null leaves a nullable open-enum field null`() {
        val decoded: Account = decode("""{"name":"ada","tier":"gold","previousTier":null}""")

        assertNull(decoded.previousTier)
        assertEquals("""{"name":"ada","tier":"gold","previousTier":null}""", encode(decoded))
    }

    @Test
    fun `open enums decode inside a parametric container`() {
        val decoded: List<Tier> =
            serde.decode(
                """["gold","platinum"]""".toByteArray(),
                object : TypeRef<List<Tier>>() {},
            )

        assertEquals(listOf(Tier.GOLD, Tier.of("platinum")), decoded)
    }

    @Test
    fun `open enum map keys decode through cached of(String) top-level and as a bean property`() {
        val topLevel: Map<Tier, Int> =
            serde.decode(
                """{"gold":10,"platinum":99}""".toByteArray(),
                TypeRef.mapOf(TypeRef.of(Tier::class.java), TypeRef.of(Int::class.java)),
            )
        assertEquals(2, topLevel.size)
        val topGoldKey = topLevel.keys.first { it.rawValue == "gold" }
        val topUnknownKey = topLevel.keys.first { it.rawValue == "platinum" }
        assertSame(Tier.GOLD, topGoldKey, "known map key must come from cached of(String)")
        assertTrue(topUnknownKey.isUnknown)
        assertEquals(10, topLevel[Tier.GOLD])
        assertEquals(99, topLevel[Tier.of("platinum")])
        assertEquals(
            """{"gold":10,"platinum":99}""",
            serde.encodeToBytes(topLevel, TypeRef.mapOf(TypeRef.of(Tier::class.java), TypeRef.of(Int::class.java)))
                .decodeToString(),
        )

        val beanJson = """{"quotas":{"gold":1,"diamond":42}}"""
        val bean: TierQuotas = decode(beanJson)
        val beanGoldKey = bean.quotas.keys.first { it.rawValue == "gold" }
        val beanUnknownKey = bean.quotas.keys.first { it.rawValue == "diamond" }
        assertSame(Tier.GOLD, beanGoldKey)
        assertTrue(beanUnknownKey.isUnknown)
        assertEquals(beanJson, encode(bean))
    }

    @Test
    fun `open enum map keys work with CAN_OVERRIDE_ACCESS_MODIFIERS disabled and surface factory failures`() {
        val restrictedMapper =
            JsonMapper.builder()
                .disable(MapperFeature.CAN_OVERRIDE_ACCESS_MODIFIERS)
                .build()
                .registerKotlinModule()
        val restrictedSerde = JacksonSerde.create(restrictedMapper)

        val mapType = TypeRef.mapOf(TypeRef.of(Tier::class.java), TypeRef.of(Int::class.java))
        val decoded = restrictedSerde.decode("""{"gold":5,"custom":6}""".toByteArray(), mapType)
        assertSame(Tier.GOLD, decoded.keys.first { it.rawValue == "gold" })
        assertEquals(6, decoded[Tier.of("custom")])

        val strictMapType = TypeRef.mapOf(TypeRef.of(Strict::class.java), TypeRef.of(Int::class.java))
        val err =
            assertFailsWith<DeserializationException> {
                serde.decode("""{"forbidden":1}""".toByteArray(), strictMapType)
            }
        assertTrue(causeMessages(err).contains("forbidden is rejected"), causeMessages(err))

        val ioErr =
            assertFailsWith<DeserializationException> {
                serde.decode("""{"io":1}""".toByteArray(), strictMapType)
            }
        assertTrue(causeMessages(ioErr).contains("io is rejected"), causeMessages(ioErr))
    }

    @Test
    fun `non-string tokens are rejected with a DeserializationException`() {
        for (token in listOf("1", "1.5", "true", "{}", "[]")) {
            assertFailsWith<DeserializationException>("top-level $token") { decodeTier(token) }
            assertFailsWith<DeserializationException>("field $token") {
                decode<Account>("""{"name":"ada","tier":$token}""")
            }
        }
    }

    @Test
    fun `a top-level JSON null into a non-null open enum fails naming the type`() {
        val failure = assertFailsWith<DeserializationException> { decodeTier("null") }

        assertTrue(failure.message!!.contains(Tier::class.java.name), failure.message)
    }

    @Test
    fun `a type without a static of(String) factory fails as a definition error`() {
        val failure = assertFailsWith<DeserializationException> { decode<Misdeclared>("""{"kind":"gold"}""") }

        val message = causeMessages(failure)
        assertTrue(message.contains(CompanionOnly::class.java.name), message)
        assertTrue(message.contains("of(String)"), message)
    }

    @Test
    fun `an instance or wrongly typed of(String) fails as a definition error, top-level and as a field`() {
        val cases =
            listOf(
                Pair(InstanceFactory::class.java, WithInstanceFactory::class.java),
                Pair(WideFactory::class.java, WithWideFactory::class.java),
            )
        for ((type, holder) in cases) {
            val topLevel =
                assertFailsWith<DeserializationException>("top-level ${type.simpleName}") {
                    serde.decode("\"gold\"".toByteArray(), TypeRef.of(type))
                }
            val asField =
                assertFailsWith<DeserializationException>("field ${type.simpleName}") {
                    serde.decode("""{"kind":"gold"}""".toByteArray(), TypeRef.of(holder))
                }

            for (failure in listOf(topLevel, asField)) {
                val message = causeMessages(failure)
                assertTrue(message.contains(type.name), message)
                assertTrue(message.contains("of(String)"), message)
            }
        }
    }

    @Test
    fun `a type failing its own initialization surfaces as a DeserializationException, every time`() {
        val first = assertFailsWith<DeserializationException> { decode<Drifted>("\"gold\"") }
        val firstMessage = causeMessages(first)
        assertTrue(firstMessage.contains(Drifted::class.java.name), firstMessage)
        assertTrue(firstMessage.contains("[BRONZE]"), firstMessage)
        assertIs<IllegalArgumentException>(first.cause?.cause, firstMessage)
        assertTrue(first.message!!.contains("mirror no known variant"), first.message)

        val second = assertFailsWith<DeserializationException> { decode<Legacy>("""{"tier":"gold"}""") }
        val secondMessage = causeMessages(second)
        assertTrue(secondMessage.contains(Drifted::class.java.name), secondMessage)
    }

    @Test
    fun `a throwing factory surfaces as a DeserializationException chaining the cause`() {
        assertEquals(Strict.of("allowed"), decode<Restricted>("""{"level":"allowed"}""").level)

        val failure = assertFailsWith<DeserializationException> { decode<Restricted>("""{"level":"forbidden"}""") }

        val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
        assertTrue(
            causes.any { it is IllegalArgumentException && it.message == "forbidden is rejected" },
            causes.toString(),
        )
    }

    @Test
    fun `factory failures stay serde failures for an IOException cause and with WRAP_EXCEPTIONS off`() {
        val ioFailure = assertFailsWith<DeserializationException> { decode<Strict>("\"io\"") }
        val ioCauses = generateSequence<Throwable>(ioFailure) { it.cause }
        assertTrue(ioCauses.any { it is IOException && it.message == "io is rejected" }, causeMessages(ioFailure))

        val unwrapping = JsonMapper.builder().disable(DeserializationFeature.WRAP_EXCEPTIONS).build()
        val failure =
            assertFailsWith<DeserializationException> {
                decode<Strict>("\"forbidden\"", JacksonSerde.create(unwrapping))
            }
        assertTrue(causeMessages(failure).contains("forbidden is rejected"), causeMessages(failure))
    }

    @Test
    fun `defaultObjectMapper registers OpenEnumModule directly`() {
        val defaultMapper = JacksonObjectMappers.createDefault()
        assertTrue(
            OpenEnumModule().typeId in defaultMapper.registeredModuleIds,
            defaultMapper.registeredModuleIds.toString(),
        )
    }

    @Test
    fun `serde built from a bare caller mapper registers the module on its copy only`() {
        val bare = ObjectMapper()
        val fromBare = JacksonSerde.create(bare, registerTristateModule = false)

        assertFalse(OpenEnumModule().typeId in bare.registeredModuleIds, "the caller's mapper must not be mutated")
        assertEquals("\"gold\"", encode(Tier.GOLD, fromBare))
        assertEquals(Tier.of("platinum"), decode<Tier>("\"platinum\"", fromBare))
    }

    @Test
    fun `serde built from a mapper subclass without copy() wires open enums on that mapper`() {
        val uncopyable = UncopyableMapper()
        val fromUncopyable = JacksonSerde.create(uncopyable, registerTristateModule = false)

        assertSame(uncopyable, fromUncopyable.mapper, "the documented fallback uses the caller's mapper")
        assertTrue(OpenEnumModule().typeId in uncopyable.registeredModuleIds, uncopyable.registeredModuleIds.toString())
        assertEquals("\"gold\"", encode(Tier.GOLD, fromUncopyable))
        assertEquals(Tier.of("platinum"), decode<Tier>("\"platinum\"", fromUncopyable))
    }

    @Test
    fun `caller module named OpenEnumModule does not shadow SDK OpenEnumModule and double registration is a no-op`() {
        val callerSameName = SimpleModule("OpenEnumModule", Version.unknownVersion())
        val fromCaller =
            JacksonSerde.create(
                ObjectMapper().registerModule(callerSameName),
                registerTristateModule = false,
            )

        assertTrue(OpenEnumModule().typeId in fromCaller.mapper.registeredModuleIds)
        assertEquals("\"gold\"", encode(Tier.GOLD, fromCaller))
        assertEquals(Tier.of("platinum"), decode<Tier>("\"platinum\"", fromCaller))

        val beforeCount = fromCaller.mapper.registeredModuleIds.size
        fromCaller.mapper.registerModule(OpenEnumModule())
        assertEquals(beforeCount, fromCaller.mapper.registeredModuleIds.size)
    }

    @Test
    fun `the module registered by create takes precedence over a caller module, but not over a later one`() {
        fun prefixing(): SimpleModule = SimpleModule().addSerializer(Tier::class.java, PrefixedTierSerializer())

        val shadowed = JacksonSerde.create(ObjectMapper().registerModule(prefixing()), registerTristateModule = false)
        assertEquals("\"gold\"", encode(Tier.GOLD, shadowed))

        val customised = JacksonSerde.withDefaults()
        customised.mapper.registerModule(prefixing())
        assertEquals("\"custom:gold\"", encode(Tier.GOLD, customised))
    }

    @Test
    fun `an open enum composes with Tristate for PATCH fields`() {
        fun decodePatch(json: String): TierPatch = decode(json)

        assertEquals(Tristate.Absent, decodePatch("{}").tier)
        assertEquals(Tristate.Null, decodePatch("""{"tier":null}""").tier)
        val present = decodePatch("""{"tier":"platinum"}""").tier
        assertEquals(Tristate.Present(Tier.of("platinum")), present)
        assertTrue((present as Tristate.Present).value.isUnknown)

        assertEquals("{}", encode(TierPatch()))
        assertEquals("""{"tier":null}""", encode(TierPatch(Tristate.Null)))
        assertEquals("""{"tier":"platinum"}""", encode(TierPatch(present)))
    }

    @Test
    fun `serde built from the default mapper keeps the open-enum wiring`() {
        val engine = JacksonSerde.create(JacksonObjectMappers.createDefault()).mapper

        assertTrue(OpenEnumModule().typeId in engine.registeredModuleIds, engine.registeredModuleIds.toString())
        assertEquals("\"gold\"", engine.writeValueAsString(Tier.GOLD))
    }

    @Test
    fun `the deserializer resolved for a type is cached and reused`() {
        val mapper = JacksonObjectMappers.createDefault()
        val context =
            (mapper.deserializationContext as DefaultDeserializationContext)
                .createInstance(mapper.deserializationConfig, null, null)
        val type = mapper.constructType(Tier::class.java)

        val resolved = context.findRootValueDeserializer(type)
        assertIs<OpenEnumDeserializer>(resolved)
        assertSame(resolved, context.findRootValueDeserializer(type))
    }

    @Test
    fun `a factory returning null fails as a DeserializationException, not as a decoded null`() {
        assertEquals("ok", decode<NullFactory>("\"ok\"").rawValue)

        val topLevel = assertFailsWith<DeserializationException> { decode<NullFactory>("\"none\"") }
        val asField = assertFailsWith<DeserializationException> { decode<WithNullFactory>("""{"kind":"none"}""") }

        for (failure in listOf(topLevel, asField)) {
            val message = causeMessages(failure)
            assertTrue(message.contains("${NullFactory::class.java.name}.of(String) returned null"), message)
            assertFalse(message.contains("JSON literal null"), message)
        }
    }

    @Test
    fun `per-type serializer and deserializer annotations take precedence over the module`() {
        val decoded: Annotated = decode("\"GOLD\"")

        assertEquals("gold", decoded.rawValue)
        assertEquals(Tier.Known.GOLD, decoded.known())
        assertEquals("\"GOLD\"", encode(Annotated.of("gold")))
    }

    @Test
    fun `a registered problem handler can recover from a non-string token and a failing factory`() {
        val recovering = JacksonSerde.create(JacksonObjectMappers.createDefault().addHandler(FallbackHandler()))

        assertEquals(Tier.of("fallback"), decode<Tier>("1", recovering))
        assertEquals(Tier.of("fallback"), decode<Account>("""{"name":"ada","tier":true}""", recovering).tier)
        assertEquals(Strict.of("fallback:forbidden"), decode<Strict>("\"forbidden\"", recovering))
        assertEquals(Strict.of("fallback:io"), decode<Restricted>("""{"level":"io"}""", recovering).level)
    }

    @Test
    fun `serde built from a bare caller mapper still rejects non-string tokens`() {
        val fromBare = JacksonSerde.create(ObjectMapper(), registerTristateModule = false)

        for (token in listOf("1", "true")) {
            assertFailsWith<DeserializationException>(token) { decode<Tier>(token, fromBare) }
        }
    }
}
