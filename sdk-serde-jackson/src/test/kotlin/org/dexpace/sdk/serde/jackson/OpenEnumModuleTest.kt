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
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JavaType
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
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.OpenEnum
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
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
    /** Open enum declared the way generated code would declare it. */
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

            @JvmStatic fun of(value: String): Tier = Tier(value)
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
                // Kotlin has no checked exceptions, so a factory can throw an IOException undeclared.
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

    /** Writes an [Annotated] value upper-cased, so the annotation's serializer is observable. */
    class ShoutingSerializer : StdSerializer<Annotated>(Annotated::class.java) {
        override fun serialize(
            value: Annotated,
            gen: JsonGenerator,
            provider: SerializerProvider,
        ) {
            gen.writeString(value.rawValue.uppercase())
        }
    }

    /** Reads an [Annotated] value lower-cased, so the annotation's deserializer is observable. */
    class LowercasingDeserializer : StdDeserializer<Annotated>(Annotated::class.java) {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): Annotated = Annotated.of(p.text.lowercase())
    }

    /** Recovers from a non-string [Tier] token and from a failing [Strict] factory with fallbacks. */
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

    /** Declares `of(String)` as an instance member, so there is no static factory to call. */
    class InstanceFactory private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        fun of(value: String): InstanceFactory = InstanceFactory(value)

        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }
        }
    }

    /** Declares a static `of(String)` whose return type is a supertype, not the type itself. */
    class WideFactory private constructor(
        rawValue: String,
    ) : OpenEnum<Tier.Known, Tier.Value>(rawValue, DESCRIPTOR) {
        companion object {
            private val DESCRIPTOR =
                Descriptor(Tier.Known.entries, Tier.Value.entries, Tier.Value.UNKNOWN) { it.wireValue }

            @JvmStatic fun of(value: String): OpenEnum<*, *> = WideFactory(value)
        }
    }

    /**
     * Its value enum is stale (`BRONZE` mirrors no known variant), so its descriptor fails during
     * class initialization, which first runs when the codec calls `of`. Touched only by one test.
     */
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

    /** A mapper subclass that does not override `copy()`, forcing `JacksonSerde.create`'s fallback. */
    class UncopyableMapper : ObjectMapper()

    /** A caller-side serializer for [Tier], to observe which handler Jackson picks. */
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

    private val serde = JacksonSerde.withDefaults()

    private fun encode(value: Any): String = serde.serializer.serialize(value)

    private fun decodeTier(json: String): Tier = serde.deserializer.deserialize(json, Tier::class.java)

    private fun causeMessages(failure: Throwable): String =
        generateSequence(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }

    @Test
    fun `known value encodes as its raw JSON string and decodes back to the known variant`() {
        assertEquals("\"gold\"", encode(Tier.GOLD))

        val decoded = decodeTier("\"gold\"")
        assertEquals(Tier.GOLD, decoded)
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

        val decoded = serde.deserializer.deserialize(json, Account::class.java)
        assertEquals(original, decoded)
        assertEquals(Tier.Known.SILVER, decoded.tier.known())
        assertTrue(decoded.previousTier!!.isUnknown)
    }

    @Test
    fun `a JSON null leaves a nullable open-enum field null`() {
        val decoded =
            serde.deserializer.deserialize(
                """{"name":"ada","tier":"gold","previousTier":null}""",
                Account::class.java,
            )

        assertNull(decoded.previousTier)
        assertEquals("""{"name":"ada","tier":"gold","previousTier":null}""", encode(decoded))
    }

    @Test
    fun `open enums decode inside a parametric container`() {
        val decoded = serde.deserializer.deserialize("""["gold","platinum"]""", object : TypeRef<List<Tier>>() {})

        assertEquals(listOf(Tier.GOLD, Tier.of("platinum")), decoded)
    }

    @Test
    fun `non-string tokens are rejected with a DeserializationException`() {
        for (token in listOf("1", "1.5", "true", "{}", "[]")) {
            assertFailsWith<DeserializationException>("top-level $token") { decodeTier(token) }
            assertFailsWith<DeserializationException>("field $token") {
                serde.deserializer.deserialize("""{"name":"ada","tier":$token}""", Account::class.java)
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
        val failure =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("""{"kind":"gold"}""", Misdeclared::class.java)
            }

        val message = causeMessages(failure)
        assertTrue(message.contains(CompanionOnly::class.java.name), message)
        assertTrue(message.contains("of(String)"), message)
    }

    @Test
    fun `an instance or wrongly typed of(String) fails as a definition error, top-level and as a field`() {
        val cases =
            listOf(
                InstanceFactory::class.java to WithInstanceFactory::class.java,
                WideFactory::class.java to WithWideFactory::class.java,
            )
        for ((type, holder) in cases) {
            val topLevel =
                assertFailsWith<DeserializationException>("top-level ${type.simpleName}") {
                    serde.deserializer.deserialize("\"gold\"", type)
                }
            val asField =
                assertFailsWith<DeserializationException>("field ${type.simpleName}") {
                    serde.deserializer.deserialize("""{"kind":"gold"}""", holder)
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
        // The first decode runs the static initializer, whose descriptor check throws
        // (ExceptionInInitializerError); the cause chain carries the descriptor's message.
        val first =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("\"gold\"", Drifted::class.java)
            }
        val firstMessage = causeMessages(first)
        assertTrue(firstMessage.contains(Drifted::class.java.name), firstMessage)
        assertTrue(firstMessage.contains("[BRONZE]"), firstMessage)
        // The ExceptionInInitializerError is unwrapped: the mapping exception chains the descriptor's
        // own failure directly, and its message carries the descriptor's reason.
        assertIs<IllegalArgumentException>(first.cause?.cause, firstMessage)
        assertTrue(first.message!!.contains("mirror no known variant"), first.message)

        // Later decodes find the class unusable (NoClassDefFoundError): still a serde failure.
        val second =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("""{"tier":"gold"}""", Legacy::class.java)
            }
        val secondMessage = causeMessages(second)
        assertTrue(secondMessage.contains(Drifted::class.java.name), secondMessage)
    }

    @Test
    fun `a throwing factory surfaces as a DeserializationException chaining the cause`() {
        assertEquals(
            Strict.of("allowed"),
            serde.deserializer.deserialize("""{"level":"allowed"}""", Restricted::class.java).level,
        )

        val failure =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("""{"level":"forbidden"}""", Restricted::class.java)
            }

        val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
        assertTrue(
            causes.any { it is IllegalArgumentException && it.message == "forbidden is rejected" },
            causes.toString(),
        )
    }

    @Test
    fun `factory failures stay serde failures for an IOException cause and with WRAP_EXCEPTIONS off`() {
        val ioFailure =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("\"io\"", Strict::class.java)
            }
        val ioCauses = generateSequence<Throwable>(ioFailure) { it.cause }
        assertTrue(ioCauses.any { it is IOException && it.message == "io is rejected" }, causeMessages(ioFailure))

        val unwrapping = JsonMapper.builder().disable(DeserializationFeature.WRAP_EXCEPTIONS).build()
        val failure =
            assertFailsWith<DeserializationException> {
                JacksonSerde.create(unwrapping).deserializer.deserialize("\"forbidden\"", Strict::class.java)
            }
        assertTrue(causeMessages(failure).contains("forbidden is rejected"), causeMessages(failure))
    }

    @Test
    fun `serde built from a bare caller mapper registers the module on its copy only`() {
        val bare = ObjectMapper()
        val fromBare = JacksonSerde.create(bare, registerTristateModule = false)

        assertFalse("OpenEnumModule" in bare.registeredModuleIds, "the caller's mapper must not be mutated")
        assertEquals("\"gold\"", fromBare.serializer.serialize(Tier.GOLD))
        assertEquals(Tier.of("platinum"), fromBare.deserializer.deserialize("\"platinum\"", Tier::class.java))
    }

    @Test
    fun `serde built from a mapper subclass without copy() wires open enums on that mapper`() {
        val uncopyable = UncopyableMapper()
        val fromUncopyable = JacksonSerde.create(uncopyable, registerTristateModule = false)

        assertSame(uncopyable, fromUncopyable.mapper, "the documented fallback uses the caller's mapper")
        assertTrue("OpenEnumModule" in uncopyable.registeredModuleIds, uncopyable.registeredModuleIds.toString())
        assertEquals("\"gold\"", fromUncopyable.serializer.serialize(Tier.GOLD))
        assertEquals(Tier.of("platinum"), fromUncopyable.deserializer.deserialize("\"platinum\"", Tier::class.java))
    }

    @Test
    fun `the module registered by from takes precedence over a caller module, but not over a later one`() {
        fun prefixing(): SimpleModule = SimpleModule().addSerializer(Tier::class.java, PrefixedTierSerializer())

        val shadowed = JacksonSerde.create(ObjectMapper().registerModule(prefixing()), registerTristateModule = false)
        assertEquals("\"gold\"", shadowed.serializer.serialize(Tier.GOLD))

        val customised = JacksonSerde.withDefaults()
        customised.mapper.registerModule(prefixing())
        assertEquals("\"custom:gold\"", customised.serializer.serialize(Tier.GOLD))
    }

    @Test
    fun `an open enum composes with Tristate for PATCH fields`() {
        fun decode(json: String): TierPatch = serde.deserializer.deserialize(json, TierPatch::class.java)

        assertEquals(Tristate.Absent, decode("{}").tier)
        assertEquals(Tristate.Null, decode("""{"tier":null}""").tier)
        val present = decode("""{"tier":"platinum"}""").tier
        assertEquals(Tristate.Present(Tier.of("platinum")), present)
        assertTrue((present as Tristate.Present).value.isUnknown)

        assertEquals("{}", encode(TierPatch()))
        assertEquals("""{"tier":null}""", encode(TierPatch(Tristate.Null)))
        assertEquals("""{"tier":"platinum"}""", encode(TierPatch(present)))
    }

    @Test
    fun `serde built from the default mapper keeps the open-enum wiring`() {
        val engine = JacksonSerde.create(JacksonObjectMappers.createDefault()).mapper

        assertTrue("OpenEnumModule" in engine.registeredModuleIds, engine.registeredModuleIds.toString())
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
        assertEquals("ok", serde.deserializer.deserialize("\"ok\"", NullFactory::class.java).rawValue)

        val topLevel =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("\"none\"", NullFactory::class.java)
            }
        val asField =
            assertFailsWith<DeserializationException> {
                serde.deserializer.deserialize("""{"kind":"none"}""", WithNullFactory::class.java)
            }

        for (failure in listOf(topLevel, asField)) {
            val message = causeMessages(failure)
            assertTrue(message.contains("${NullFactory::class.java.name}.of(String) returned null"), message)
            assertFalse(message.contains("JSON literal null"), message)
        }
    }

    @Test
    fun `per-type serializer and deserializer annotations take precedence over the module`() {
        val decoded = serde.deserializer.deserialize("\"GOLD\"", Annotated::class.java)

        assertEquals("gold", decoded.rawValue)
        assertEquals(Tier.Known.GOLD, decoded.known())
        assertEquals("\"GOLD\"", encode(Annotated.of("gold")))
    }

    @Test
    fun `a registered problem handler can recover from a non-string token and a failing factory`() {
        val recovering =
            JacksonSerde.create(JacksonObjectMappers.createDefault().addHandler(FallbackHandler())).deserializer

        assertEquals(Tier.of("fallback"), recovering.deserialize("1", Tier::class.java))
        assertEquals(
            Tier.of("fallback"),
            recovering.deserialize("""{"name":"ada","tier":true}""", Account::class.java).tier,
        )
        assertEquals(Strict.of("fallback:forbidden"), recovering.deserialize("\"forbidden\"", Strict::class.java))
        assertEquals(
            Strict.of("fallback:io"),
            recovering.deserialize("""{"level":"io"}""", Restricted::class.java).level,
        )
    }

    @Test
    fun `serde built from a bare caller mapper still rejects non-string tokens`() {
        // A bare mapper leaves scalar coercion on; the open-enum deserializer checks the token itself.
        val fromBare = JacksonSerde.create(ObjectMapper(), registerTristateModule = false).deserializer

        for (token in listOf("1", "true")) {
            assertFailsWith<DeserializationException>(token) { fromBare.deserialize(token, Tier::class.java) }
        }
    }
}
