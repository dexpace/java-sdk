/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.deser.DefaultDeserializationContext
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.OpenEnum
import org.dexpace.sdk.core.serde.TypeRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
                return Strict(value)
            }
        }
    }

    data class Account(
        val name: String,
        val tier: Tier,
        val previousTier: Tier? = null,
    )

    data class Restricted(val level: Strict)

    data class Misdeclared(val kind: CompanionOnly)

    private val serde = JacksonSerde.withDefaults()

    private fun encode(value: Any): String = serde.serializer.serialize(value)

    private fun decodeTier(json: String): Tier = serde.deserializer.deserialize(json, Tier::class.java)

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

        val message = generateSequence<Throwable>(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }
        assertTrue(message.contains(CompanionOnly::class.java.name), message)
        assertTrue(message.contains("of(String)"), message)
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
    fun `serde built from a bare caller mapper registers the module on its copy only`() {
        val bare = ObjectMapper()
        val fromBare = JacksonSerde.from(bare, registerTristate = false)

        assertFalse("OpenEnumModule" in bare.registeredModuleIds, "the caller's mapper must not be mutated")
        assertEquals("\"gold\"", fromBare.serializer.serialize(Tier.GOLD))
        assertEquals(Tier.of("platinum"), fromBare.deserializer.deserialize("\"platinum\"", Tier::class.java))
    }

    @Test
    fun `serde built from the default mapper keeps the open-enum wiring`() {
        val engine = JacksonSerde.from(JacksonObjectMappers.defaultObjectMapper()).mapper

        assertTrue("OpenEnumModule" in engine.registeredModuleIds, engine.registeredModuleIds.toString())
        assertEquals("\"gold\"", engine.writeValueAsString(Tier.GOLD))
    }

    @Test
    fun `the deserializer resolved for a type is cached and reused`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        val context =
            (mapper.deserializationContext as DefaultDeserializationContext)
                .createInstance(mapper.deserializationConfig, null, null)
        val type = mapper.constructType(Tier::class.java)

        assertSame(context.findRootValueDeserializer(type), context.findRootValueDeserializer(type))
    }
}
