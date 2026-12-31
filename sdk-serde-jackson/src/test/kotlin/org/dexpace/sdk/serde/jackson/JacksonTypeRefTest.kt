/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.serde.typeRef
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Verifies [TypeRef] factories and captured tokens end-to-end against [JacksonSerde].
 */
class JacksonTypeRefTest {
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes(
        JsonSubTypes.Type(value = Cat::class, name = "cat"),
        JsonSubTypes.Type(value = Dog::class, name = "dog"),
    )
    sealed interface Pet

    data class Cat(val n: Int) : Pet

    data class Dog(val name: String) : Pet

    @Test
    fun `captured and constructed List of Pet decode the same JSON to equal values`() {
        val serde = JacksonSerde.withDefaults()
        val json = """[{"kind":"cat","n":1},{"kind":"dog","name":"rex"}]""".toByteArray()

        val captured: List<Pet> = serde.decode(json, typeRef<List<Pet>>())
        val built: List<Pet> = serde.decode(json, TypeRef.listOf(TypeRef.of(Pet::class.java)))

        assertEquals(listOf(Cat(1), Dog("rex")), captured)
        assertEquals(captured, built)
    }

    @Test
    fun `listOf of primitive Int class preserves null elements instead of coercing to zero`() {
        val serde = JacksonSerde.withDefaults()
        val json = "[1,null]".toByteArray()

        val decoded: List<Int> = serde.decode(json, TypeRef.listOf(TypeRef.of(Int::class.java)))

        @Suppress("UNCHECKED_CAST")
        val asNullable = decoded as List<Int?>
        assertEquals(listOf<Int?>(1, null), asNullable)
    }
}
