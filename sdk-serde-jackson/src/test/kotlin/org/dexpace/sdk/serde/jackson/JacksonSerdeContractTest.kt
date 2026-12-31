/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.databind.SerializationFeature
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.encodeToBytes
import org.dexpace.sdk.core.serde.typeRef
import org.dexpace.sdk.plugin.testing.SerdeContract
import kotlin.test.Test
import kotlin.test.assertTrue

class JacksonSerdeContractTest : SerdeContract() {
    override fun serde(): Serde = JacksonSerde.withDefaults()

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes(
        JsonSubTypes.Type(value = Cat::class, name = "cat"),
        JsonSubTypes.Type(value = Dog::class, name = "dog"),
    )
    sealed interface Pet

    data class Cat(val n: Int) : Pet

    data class Dog(val name: String) : Pet

    data class Patch(
        val pets: Tristate<List<Pet>> = Tristate.Absent,
        val pet: Tristate<Pet> = Tristate.Absent,
        val kept: Tristate<Pet> = Tristate.Absent,
        val cleared: Tristate<Pet> = Tristate.Absent,
    )

    data class PetCollectionTristate(
        val pets: Tristate<Collection<Pet>> = Tristate.Absent,
    )

    data class PetListTristate(
        val pets: Tristate<List<Pet>> = Tristate.Absent,
    )

    data class PetCollectionField(
        val pets: JsonField<Collection<Pet>> = JsonField.Absent,
    )

    data class PetListField(
        val pets: JsonField<List<Pet>> = JsonField.Absent,
    )

    data class PetFields(
        val pet: JsonField<Pet> = JsonField.Absent,
        val pets: JsonField<List<Pet>> = JsonField.Absent,
    )

    override fun declaredTypeCases(): List<RoundTripCase<*, *>> {
        val petType = TypeRef.of(Pet::class.java)
        val petListType = TypeRef.listOf(petType)
        val petMapType = TypeRef.mapOf(TypeRef.of(String::class.java), petType)
        val petCollectionType = TypeRef.parameterized<Collection<Pet>>(Collection::class.java, petType)
        val petIterableType = TypeRef.parameterized<Iterable<Pet>>(Iterable::class.java, petType)

        val petValuesMap = HashMap<String, Pet>().apply { put("a", Cat(1)) }
        val hashMapValues: Collection<Pet> = petValuesMap.values

        val patch =
            Patch(
                pets = Tristate.present(listOf(Cat(1), Dog("rex"))),
                pet = Tristate.present(Cat(2)),
                kept = Tristate.absent(),
                cleared = Tristate.nullValue(),
            )
        val patchType = TypeRef.of(Patch::class.java)
        val patchListType = TypeRef.listOf(patchType)
        val patchEnvelopeType = TypeRef.parameterized<Envelope<Patch>>(Envelope::class.java, patchType)

        return listOf(
            // Polymorphic sealed interface value declared by supertype.
            RoundTripCase.sameType("sealed interface Pet", Cat(1) as Pet, petType),
            // Polymorphic subclass inside a List<Pet> (both constructed and captured TypeRefs).
            RoundTripCase.sameType("List<Pet> constructed", listOf<Pet>(Cat(1), Dog("fido")), petListType),
            RoundTripCase.sameType("List<Pet> captured", listOf<Pet>(Cat(1), Dog("fido")), typeRef<List<Pet>>()),
            // Polymorphic subclass inside a Map<String, Pet>.
            RoundTripCase.sameType("Map<String, Pet>", mapOf<String, Pet>("one" to Cat(1)), petMapType),
            // Generic envelope and subclass carrying polymorphic Pet.
            RoundTripCase.sameType(
                "Envelope<Pet>",
                Envelope<Pet>(Cat(3)),
                TypeRef.parameterized<Envelope<Pet>>(Envelope::class.java, petType),
            ),
            RoundTripCase(
                name = "ExtendedEnvelope<Pet> encoded as Envelope<Pet>",
                value = ExtendedEnvelope<Pet>(Cat(4), "sub-note"),
                encodeType = TypeRef.parameterized<Envelope<Pet>>(Envelope::class.java, petType),
                decodeType = TypeRef.parameterized<ExtendedEnvelope<Pet>>(ExtendedEnvelope::class.java, petType),
                expected = ExtendedEnvelope<Pet>(Cat(4), "sub-note"),
            ),
            // HashMap.values() view loses element type on specialization; fallback to declared preserves type ids.
            RoundTripCase(
                name = "HashMap.values() as Collection<Pet>",
                value = hashMapValues,
                encodeType = petCollectionType,
                decodeType = petListType,
                expected = listOf(Cat(1)),
            ),
            RoundTripCase(
                name = "HashMap.values() as Iterable<Pet>",
                value = hashMapValues as Iterable<Pet>,
                encodeType = petIterableType,
                decodeType = petListType,
                expected = listOf(Cat(1)),
            ),
            // Tristate<List<Pet>> and Tristate<Pet> alone, in a List, and in an Envelope.
            RoundTripCase.sameType("Patch alone", patch, patchType),
            RoundTripCase.sameType("List<Patch>", listOf(patch), patchListType),
            RoundTripCase.sameType("Envelope<Patch>", Envelope(patch), patchEnvelopeType),
            RoundTripCase(
                name = "Tristate<Collection<Pet>> holding HashMap.values()",
                value = PetCollectionTristate(Tristate.present(hashMapValues)),
                encodeType = TypeRef.of(PetCollectionTristate::class.java),
                decodeType = TypeRef.of(PetListTristate::class.java),
                expected = PetListTristate(Tristate.present(listOf(Cat(1)))),
            ),
            // JsonField<Pet>, JsonField<List<Pet>>, and JsonField<Collection<Pet>> holding HashMap.values().
            RoundTripCase.sameType(
                "JsonField<Pet> and JsonField<List<Pet>>",
                PetFields(pet = JsonField.known(Cat(5)), pets = JsonField.known(listOf(Dog("spot")))),
                TypeRef.of(PetFields::class.java),
            ),
            RoundTripCase(
                name = "JsonField<Collection<Pet>> holding HashMap.values()",
                value = PetCollectionField(JsonField.known(hashMapValues)),
                encodeType = TypeRef.of(PetCollectionField::class.java),
                decodeType = TypeRef.of(PetListField::class.java),
                expected = PetListField(JsonField.known(listOf(Cat(1)))),
            ),
        )
    }

    @Test
    fun mapperIndentOutputSettingIsHonoredByEncode() {
        val indentedMapper = JacksonObjectMappers.createDefault().enable(SerializationFeature.INDENT_OUTPUT)
        val serde = JacksonSerde.create(indentedMapper)
        val wire = serde.encodeToBytes(SampleItem("pretty", 7), TypeRef.of(SampleItem::class.java)).decodeToString()
        assertTrue(wire.contains('\n'), "Expected indented output with newline, got: $wire")
        assertTrue(wire.contains("  \"name\""), "Expected indented property line, got: $wire")
    }
}
