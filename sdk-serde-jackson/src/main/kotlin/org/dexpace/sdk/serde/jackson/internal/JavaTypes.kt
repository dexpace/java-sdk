/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson.internal

import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.type.TypeFactory
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.JsonValue
import org.dexpace.sdk.core.serde.Tristate

/** The element [JavaType] for `Object` — the fallback when a wrapper type is raw or star-projected. */
@get:JvmSynthetic
internal val ANY_TYPE: JavaType = TypeFactory.defaultInstance().constructType(Any::class.java)

/** The first contained type argument, or `null` when the type is raw / carries no parameters. */
@JvmSynthetic
internal fun JavaType.firstTypeArgumentOrNull(): JavaType? = if (containedTypeCount() > 0) containedType(0) else null

/** Whether this type is (or extends) [Tristate]. */
@JvmSynthetic
internal fun JavaType.isTristate(): Boolean = Tristate::class.java.isAssignableFrom(rawClass)

/** Whether this type is (or extends) [JsonField]. */
@JvmSynthetic
internal fun JavaType.isJsonField(): Boolean = JsonField::class.java.isAssignableFrom(rawClass)

/** Whether this type is (or extends) [JsonValue]. */
@JvmSynthetic
internal fun JavaType.isJsonValue(): Boolean = JsonValue::class.java.isAssignableFrom(rawClass)

/**
 * Resolves the serialization [JavaType] for a value of [runtimeClass] declared as [declared].
 *
 * Specializes [declared] to [runtimeClass] so runtime subclass fields and type parameters survive,
 * while falling back to [declared] when specializing a container or `Iterable` view class (such as
 * `HashMap.values()`) drops the declared element type parameters.
 */
@JvmSynthetic
internal fun specializeType(
    declared: JavaType,
    runtimeClass: Class<*>,
    typeFactory: TypeFactory,
): JavaType {
    if (!declared.rawClass.isAssignableFrom(runtimeClass)) {
        return typeFactory.constructType(runtimeClass)
    }
    val actual = typeFactory.constructSpecializedType(declared, runtimeClass)
    // A view class such as HashMap.values() does not name its element type; then the declared type is all there is.
    val holdsElements = declared.isContainerType || declared.hasRawClass(Iterable::class.java)
    val declaredParams = declared.findTypeParameters(declared.rawClass)
    val actualParams = actual.findTypeParameters(declared.rawClass)
    return if (holdsElements && !declaredParams.contentEquals(actualParams)) declared else actual
}
