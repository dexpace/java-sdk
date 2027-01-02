/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.lang.reflect.GenericArrayType
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import java.util.Objects

/**
 * Carries a full generic [Type] at runtime so a [Serde] can encode and decode parametric targets
 * (`List<User>`, `Map<String, User>`, `Envelope<User>`) that a bare [Class] token would erase.
 *
 * Build a token either by capturing it at a concrete call site — via [typeRef] in Kotlin or a
 * direct anonymous subclass `new TypeRef<List<User>>() {}` in Java — or from its parts with [of],
 * [listOf], [mapOf], and [parameterized].
 *
 * Equality is intentionally inherited from [Any] (reference identity): Kotlin captures a
 * read-only `List<User>` as `List<? extends User>`, whereas [listOf] builds `List<User>`, so a
 * captured token and a constructed token for the same target do not carry identical reflective
 * trees even though codecs handle them alike.
 *
 * @param T The type represented by this token.
 */
public abstract class TypeRef<T> {
    /**
     * The full reflective [Type]. For `object : TypeRef<List<User>>() {}` or
     * `TypeRef.listOf(TypeRef.of(User::class.java))` this is a [ParameterizedType]; for
     * `TypeRef.of(User::class.java)` it is `User::class.java`.
     */
    public val type: Type

    /**
     * Captures the type argument `T` from a direct concrete subclass of [TypeRef].
     *
     * Rejects intermediate subclasses (which would silently capture the wrong type parameter),
     * raw subclasses without a type argument, and types containing an unresolved [TypeVariable].
     */
    protected constructor() {
        require(javaClass.superclass === TypeRef::class.java) {
            "TypeRef must be created as a direct subclass of TypeRef, not through " +
                "${javaClass.superclass?.name}. Use object : TypeRef<...>() {}, typeRef<...>(), " +
                "or TypeRef.listOf / TypeRef.parameterized."
        }
        val superClass = javaClass.genericSuperclass
        require(superClass is ParameterizedType) {
            "TypeRef must be created as an anonymous subclass with a type argument, " +
                "e.g. object : TypeRef<List<User>>() {}."
        }
        val captured = superClass.actualTypeArguments.first()
        require(!containsTypeVariable(captured)) {
            "TypeRef captured an unresolved type variable ($captured). Build it with a concrete " +
                "type argument at the call site (e.g. object : TypeRef<List<User>>() {}); a TypeRef " +
                "created inside a generic function or a generic subclass erases its argument to the " +
                "bound and would silently decode into the wrong type."
        }
        type = captured
    }

    private constructor(resolvedType: Type) {
        type = resolvedType
    }

    /** Returns the reflective type name of [type]. */
    override fun toString(): String = type.typeName

    private class Resolved<T>(resolvedType: Type) : TypeRef<T>(resolvedType)

    private class SyntheticParameterizedType(
        private val raw: Class<*>,
        private val args: Array<Type>,
        private val owner: Type?,
    ) : ParameterizedType {
        override fun getActualTypeArguments(): Array<Type> = args.clone()

        override fun getRawType(): Type = raw

        override fun getOwnerType(): Type? = owner

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ParameterizedType) return false
            return Objects.equals(owner, other.ownerType) &&
                Objects.equals(raw, other.rawType) &&
                args.contentEquals(other.actualTypeArguments)
        }

        // Matches the JDK ParameterizedTypeImpl hashCode contract.
        override fun hashCode(): Int = args.contentHashCode() xor Objects.hashCode(owner) xor Objects.hashCode(raw)

        override fun toString(): String =
            buildString {
                if (owner != null) {
                    append(owner.typeName)
                    append(if (owner is ParameterizedType) '.' else '$')
                    append(raw.simpleName)
                } else {
                    append(raw.name)
                }
                if (args.isNotEmpty()) {
                    append('<')
                    for (i in args.indices) {
                        if (i > 0) append(", ")
                        append(args[i].typeName)
                    }
                    append('>')
                }
            }
    }

    public companion object {
        /**
         * Builds a [TypeRef] for a non-generic class [type].
         *
         * Primitive classes (such as `Int::class.java` in Kotlin or `int.class` in Java) are boxed
         * to their wrapper types so container compositions like `listOf(of(Int::class.java))`
         * preserve `null` elements rather than coercing them to primitive zeroes.
         *
         * @throws IllegalArgumentException if [type] declares type parameters.
         */
        @JvmStatic
        public fun <T : Any> of(type: Class<T>): TypeRef<T> {
            require(type.typeParameters.isEmpty()) {
                "${type.name} is generic and declares ${type.typeParameters.size} type parameter(s); " +
                    "use TypeRef.listOf, TypeRef.mapOf, or TypeRef.parameterized instead."
            }
            val resolved: Type = if (type.isPrimitive) boxPrimitive(type) else type
            return Resolved(resolved)
        }

        /** Builds a [TypeRef] for `List<E>` from its [element] token. */
        @JvmStatic
        public fun <E : Any> listOf(element: TypeRef<E>): TypeRef<List<E>> =
            Resolved(SyntheticParameterizedType(List::class.java, arrayOf(element.type), owner = null))

        /** Builds a [TypeRef] for `Map<K, V>` from its [key] and [value] tokens. */
        @JvmStatic
        public fun <K : Any, V : Any> mapOf(
            key: TypeRef<K>,
            value: TypeRef<V>,
        ): TypeRef<Map<K, V>> =
            Resolved(SyntheticParameterizedType(Map::class.java, arrayOf(key.type, value.type), owner = null))

        /**
         * Builds a [TypeRef] for a parameterized class [raw] applied to [arguments].
         *
         * @throws IllegalArgumentException if [raw] is not generic or [arguments] count does not
         *   match `raw.typeParameters.size`.
         */
        @JvmStatic
        public fun <T : Any> parameterized(
            raw: Class<in T>,
            vararg arguments: TypeRef<*>,
        ): TypeRef<T> {
            val expected = raw.typeParameters.size
            require(expected > 0) {
                "${raw.name} declares no type parameters; use TypeRef.of instead."
            }
            require(arguments.size == expected) {
                "${raw.name} declares $expected type parameter(s), got ${arguments.size}."
            }
            val types = Array<Type>(arguments.size) { arguments[it].type }
            return Resolved(SyntheticParameterizedType(raw, types, owner = raw.declaringClass))
        }

        private fun boxPrimitive(type: Class<*>): Class<*> =
            when (type) {
                Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
                Byte::class.javaPrimitiveType -> Byte::class.javaObjectType
                Short::class.javaPrimitiveType -> Short::class.javaObjectType
                Char::class.javaPrimitiveType -> Char::class.javaObjectType
                Int::class.javaPrimitiveType -> Int::class.javaObjectType
                Long::class.javaPrimitiveType -> Long::class.javaObjectType
                Float::class.javaPrimitiveType -> Float::class.javaObjectType
                Double::class.javaPrimitiveType -> Double::class.javaObjectType
                Void.TYPE -> Void::class.java
                else -> type
            }

        /**
         * True when [type] is, or transitively contains, an unresolved [TypeVariable]. Such a type
         * was captured where the argument is erased (a generic function or subclass), so decoding it
         * would resolve to `Object` rather than the intended type.
         */
        private fun containsTypeVariable(type: Type): Boolean =
            when (type) {
                is TypeVariable<*> -> true
                is ParameterizedType ->
                    type.actualTypeArguments.any(::containsTypeVariable) ||
                        type.ownerType?.let(::containsTypeVariable) == true
                is GenericArrayType -> containsTypeVariable(type.genericComponentType)
                is WildcardType ->
                    type.upperBounds.any(::containsTypeVariable) ||
                        type.lowerBounds.any(::containsTypeVariable)
                else -> false
            }
    }
}

/** Captures the reified type [T] as a [TypeRef] at the call site. */
public inline fun <reified T : Any> typeRef(): TypeRef<T> = object : TypeRef<T>() {}
