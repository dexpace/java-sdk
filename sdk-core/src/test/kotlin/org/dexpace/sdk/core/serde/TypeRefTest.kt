/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TypeRefTest {
    data class User(val id: Int)

    // Invariant container: its reflected type argument is the element type itself, unlike the
    // read-only List<out E>, which Kotlin reflects as java.util.List<? extends E> (a wildcard).
    class Box<T>(
        @Suppress("unused") val value: T,
    )

    // A generic subclass of TypeRef whose genericSuperclass carries an unresolved type variable.
    private class Foo<T> : TypeRef<T>()

    // Intermediate generic subclass: an anonymous subclass `object : ListRef<String>() {}` would
    // silently capture String instead of List<String> without the direct-superclass check.
    private open class ListRef<X> : TypeRef<List<X>>()

    // Intermediate non-generic subclass: also rejected because superclass !== TypeRef::class.java.
    private open class UserRef : TypeRef<User>()

    // Generic outer class with generic inner class: Outer<T>.Inner<String> puts T in ownerType.
    class Outer<T> {
        inner class Inner<U>
    }

    // Anonymous TypeRef built inside a generic function: T is the function's type variable, erased.
    private fun <T> makeErasedRef(): TypeRef<T> = object : TypeRef<T>() {}

    private fun <T> makeErasedOwnerRef(): TypeRef<Outer<T>.Inner<String>> =
        object : TypeRef<Outer<T>.Inner<String>>() {}

    @Test
    fun `non-generic captured ref captures the plain Class`() {
        val ref = object : TypeRef<User>() {}
        assertSame(User::class.java, ref.type)
        assertEquals(User::class.java.typeName, ref.toString())
    }

    @Test
    fun `typeRef inline helper captures simple and parametric types`() {
        val simple = typeRef<User>()
        assertSame(User::class.java, simple.type)

        val list = typeRef<List<User>>()
        val pt = list.type as ParameterizedType
        assertSame(List::class.java, pt.rawType)
        assertEquals(1, pt.actualTypeArguments.size)
    }

    @Test
    fun `invariant parametric ref captures the exact element type`() {
        val ref = object : TypeRef<Box<User>>() {}
        val type = ref.type as ParameterizedType
        assertSame(Box::class.java, type.rawType)
        assertSame(User::class.java, type.actualTypeArguments.first())
    }

    @Test
    fun `nested parametric ref preserves the full type tree`() {
        val ref = object : TypeRef<Map<String, List<User>>>() {}
        val type = ref.type as ParameterizedType
        assertSame(Map::class.java, type.rawType)
        assertEquals(2, type.actualTypeArguments.size)
    }

    @Test
    fun `anonymous TypeRef built in a generic function rejects the unresolved type variable`() {
        assertFailsWith<IllegalArgumentException> { makeErasedRef<User>() }
    }

    @Test
    fun `unresolved type variable in ParameterizedType ownerType is rejected while concrete ownerType succeeds`() {
        assertFailsWith<IllegalArgumentException> { makeErasedOwnerRef<User>() }
        val concrete = object : TypeRef<Outer<User>.Inner<String>>() {}
        val pt = concrete.type as ParameterizedType
        val owner = pt.ownerType as ParameterizedType
        assertSame(User::class.java, owner.actualTypeArguments.single())
        assertSame(String::class.java, pt.actualTypeArguments.single())
    }

    @Test
    fun `generic subclass of TypeRef rejects its unresolved type variable`() {
        assertFailsWith<IllegalArgumentException> { Foo<User>() }
    }

    @Test
    fun `intermediate subclass of TypeRef is rejected instead of capturing the wrong argument`() {
        val ex = assertFailsWith<IllegalArgumentException> { object : ListRef<String>() {} }
        assertTrue(ex.message.orEmpty().contains("direct subclass"), ex.message)
        assertFailsWith<IllegalArgumentException> { object : UserRef() {} }
    }

    @Test
    fun `of accepts non-generic classes and boxes primitive classes`() {
        assertSame(User::class.java, TypeRef.of(User::class.java).type)
        assertSame(IntArray::class.java, TypeRef.of(IntArray::class.java).type)

        val primitivePairs: List<Pair<Class<*>?, Class<*>>> =
            listOf(
                Boolean::class.javaPrimitiveType to Boolean::class.javaObjectType,
                Byte::class.javaPrimitiveType to Byte::class.javaObjectType,
                Short::class.javaPrimitiveType to Short::class.javaObjectType,
                Char::class.javaPrimitiveType to Char::class.javaObjectType,
                Int::class.javaPrimitiveType to Int::class.javaObjectType,
                Long::class.javaPrimitiveType to Long::class.javaObjectType,
                Float::class.javaPrimitiveType to Float::class.javaObjectType,
                Double::class.javaPrimitiveType to Double::class.javaObjectType,
                Void.TYPE to Void::class.java,
            )
        for ((primitive, boxed) in primitivePairs) {
            @Suppress("UNCHECKED_CAST")
            val ref = TypeRef.of(primitive as Class<Any>)
            assertSame(boxed, ref.type, "expected ${primitive.name} to box to ${boxed.name}")
        }
        // Kotlin Int::class.java is int.class (primitive) and must box to java.lang.Integer.
        assertSame(Int::class.javaObjectType, TypeRef.of(Int::class.java).type)
        val intListType = TypeRef.listOf(TypeRef.of(Int::class.java)).type as ParameterizedType
        assertSame(Int::class.javaObjectType, intListType.actualTypeArguments.single())
    }

    @Test
    fun `of rejects generic classes and names listOf and parameterized`() {
        val ex = assertFailsWith<IllegalArgumentException> { TypeRef.of(List::class.java) }
        assertTrue(ex.message.orEmpty().contains("listOf"), ex.message)
        assertTrue(ex.message.orEmpty().contains("parameterized"), ex.message)

        assertFailsWith<IllegalArgumentException> { TypeRef.of(Map::class.java) }
        assertFailsWith<IllegalArgumentException> { TypeRef.of(Box::class.java) }
    }

    @Test
    fun `listOf, mapOf, and parameterized construct JDK-compatible ParameterizedTypes`() {
        val builtList = TypeRef.listOf(TypeRef.of(User::class.java)).type as ParameterizedType
        val jdkList = (object : TypeRef<MutableList<User>>() {}).type as ParameterizedType
        assertEquals(jdkList, builtList)
        assertEquals(builtList, jdkList)
        assertEquals(jdkList.hashCode(), builtList.hashCode())
        assertNull(builtList.ownerType)

        val builtMap =
            TypeRef.mapOf(
                TypeRef.of(String::class.java),
                TypeRef.of(User::class.java),
            ).type as ParameterizedType
        val jdkMap = (object : TypeRef<MutableMap<String, User>>() {}).type as ParameterizedType
        assertEquals(jdkMap, builtMap)
        assertEquals(builtMap, jdkMap)
        assertEquals(jdkMap.hashCode(), builtMap.hashCode())

        val builtBox =
            TypeRef.parameterized<Box<User>>(
                Box::class.java,
                TypeRef.of(User::class.java),
            ).type as ParameterizedType
        val jdkBox = (object : TypeRef<Box<User>>() {}).type as ParameterizedType
        assertEquals(jdkBox, builtBox)
        assertEquals(builtBox, jdkBox)
        assertEquals(jdkBox.hashCode(), builtBox.hashCode())
        assertSame(TypeRefTest::class.java, builtBox.ownerType)

        // Mutating the returned actualTypeArguments array must not affect the synthetic type.
        val argsCopy: Array<Type> = builtBox.actualTypeArguments
        argsCopy[0] = String::class.java
        assertSame(User::class.java, builtBox.actualTypeArguments[0])
    }

    @Test
    fun `parameterized rejects non-generic classes and mismatched type-argument counts`() {
        assertFailsWith<IllegalArgumentException> {
            TypeRef.parameterized<User>(User::class.java)
        }
        assertFailsWith<IllegalArgumentException> {
            TypeRef.parameterized<Box<User>>(Box::class.java)
        }
        assertFailsWith<IllegalArgumentException> {
            TypeRef.parameterized<Box<User>>(
                Box::class.java,
                TypeRef.of(User::class.java),
                TypeRef.of(String::class.java),
            )
        }
    }

    @Test
    fun `TypeRef defines no structural equality`() {
        val a = TypeRef.of(User::class.java)
        val b = TypeRef.of(User::class.java)
        assertNotEquals(a, b)
        assertEquals(a, a)
    }
}
