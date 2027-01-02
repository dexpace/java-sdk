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
import com.fasterxml.jackson.databind.BeanDescription
import com.fasterxml.jackson.databind.BeanProperty
import com.fasterxml.jackson.databind.DeserializationConfig
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.SerializationConfig
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.deser.ContextualDeserializer
import com.fasterxml.jackson.databind.deser.Deserializers
import com.fasterxml.jackson.databind.jsontype.TypeSerializer
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.ContextualSerializer
import com.fasterxml.jackson.databind.ser.Serializers
import com.fasterxml.jackson.databind.ser.impl.PropertySerializerMap
import com.fasterxml.jackson.databind.ser.std.StdSerializer
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.serde.jackson.internal.ANY_TYPE
import org.dexpace.sdk.serde.jackson.internal.firstTypeArgumentOrNull
import org.dexpace.sdk.serde.jackson.internal.isTristate
import org.dexpace.sdk.serde.jackson.internal.specializeType

/**
 * Jackson module wiring [Tristate]<T> ser/de.
 *
 * ## Why it's tricky
 *
 * `Tristate<T>` has three states that must be preserved through a JSON round trip:
 *  - [Tristate.Absent]  ⟷ the field key is missing from the JSON object entirely.
 *  - [Tristate.Null]    ⟷ the field key is present with a JSON `null` value.
 *  - [Tristate.Present] ⟷ the field key is present with a payload value.
 *
 * Jackson's default property handling treats nulls and missing keys identically (both fire the
 * deserializer's null-value hook), and a default serializer always writes a key for every
 * property — which would conflate Absent and Null. Both ends need explicit hooks.
 *
 * ## Deserialization
 *
 * [TristateDeserializer] implements [ContextualDeserializer] so the framework can hand us the
 * concrete `T` per call-site. The `deserialize` hook fires only on a present, non-null token,
 * producing [Tristate.Present]. The `getNullValue` hook fires when the key is present and
 * explicitly null, producing [Tristate.Null]. For absence we rely on the field's compile-time
 * default — generated DTOs should default `Tristate<T>` fields to `Tristate.Absent`.
 *
 * ## Serialization
 *
 * [TristateSerializer] writes Null as JSON `null` and Present(v) with the serializer for its
 * runtime class specialized from the declared element type (preserving polymorphic type ids and
 * element types inside collections/maps). Absent is the absence case — handled by
 * [OmittingPropertyWriter] (installed via the [OmittingSerializerModifier]) which **skips the
 * property** entirely when the value is Absent.
 *
 * The serializer also overrides `isEmpty` so callers relying on `@JsonInclude(NON_EMPTY)` get
 * Absent omission for free even without the bean-property wrapper.
 *
 * ## Unwrapping
 *
 * A `Tristate` property of a bean that is itself `@JsonUnwrapped` keeps all three states. `@JsonUnwrapped`
 * on the `Tristate` property is not supported, since a flattened Null would have no key to write: the read
 * or write fails with an `InvalidDefinitionException` rather than silently write the value nested and read
 * a flattened document as Absent.
 */
public class TristateModule :
    // Named by the fully qualified class name so a caller module carrying the simple name
    // "TristateModule" cannot cause Jackson's duplicate-module guard to skip this module.
    SimpleModule(TristateModule::class.java.name, Version(1, 0, 0, null, null, null)) {
    override fun setupModule(context: SetupContext) {
        super.setupModule(context)
        context.addDeserializers(TristateDeserializers())
        context.addSerializers(TristateSerializers())
        context.addBeanDeserializerModifier(UnwrappedRejectingModifier(Tristate::class.java))
        context.addBeanSerializerModifier(OmittingSerializerModifier(Tristate::class.java, Tristate.Absent::class.java))
    }
}

/**
 * Resolver that returns [TristateDeserializer] for any [Tristate] target type. Needed because
 * the default [SimpleModule.addDeserializer] path keys on the raw class but `Tristate<*>` calls
 * arrive parametrically — a `Deserializers` callback gives us the concrete [JavaType].
 */
internal class TristateDeserializers internal constructor() : Deserializers.Base() {
    override fun findBeanDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription,
    ): JsonDeserializer<*>? =
        if (type.isTristate()) {
            // Inner type defaults to Object when the user wrote `Tristate<*>` or raw `Tristate`.
            TristateDeserializer(type.firstTypeArgumentOrNull() ?: ANY_TYPE)
        } else {
            null
        }
}

internal class TristateDeserializer internal constructor(
    private val innerType: JavaType?,
) : JsonDeserializer<Tristate<*>>(), ContextualDeserializer {
    override fun createContextual(
        ctxt: DeserializationContext,
        property: BeanProperty?,
    ): JsonDeserializer<*> {
        // When wired through a typed BeanProperty (the common path: a field on a DTO), the
        // contextual type is the property's declared type and `containedType(0)` is the T in
        // `Tristate<T>`. Falling back to the constructor-provided innerType lets callers that
        // deserialize Tristate directly (without a wrapping bean) still get correct typing.
        val resolved: JavaType =
            property?.type?.takeIf { it.isTristate() }?.firstTypeArgumentOrNull()
                ?: innerType ?: ANY_TYPE
        return TristateDeserializer(resolved)
    }

    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): Tristate<*> {
        if (p.currentToken() == JsonToken.VALUE_NULL) {
            return Tristate.Null
        }
        val target = innerType ?: ANY_TYPE
        val value: Any? = ctxt.readValue(p, target)
        return if (value == null) Tristate.Null else Tristate.Present(value)
    }

    /**
     * Jackson invokes this when a JSON property's value is explicitly null. Distinguishes
     * "present and null" from "absent entirely" — the latter never reaches the deserializer
     * because Jackson short-circuits missing keys.
     */
    override fun getNullValue(ctxt: DeserializationContext): Tristate<*> = Tristate.Null

    /**
     * The empty value (returned when a missing key falls through to "absent" via property
     * defaults). Most DTOs default the field to `Tristate.Absent` at the Kotlin level, but if
     * Jackson asks us for the empty value (no default available), we still honour absence.
     */
    override fun getEmptyValue(ctxt: DeserializationContext): Tristate<*> = Tristate.Absent
}

/** Resolves [TristateSerializer] with the concrete element [JavaType] from `Tristate<T>`. */
private class TristateSerializers : Serializers.Base() {
    override fun findSerializer(
        config: SerializationConfig,
        type: JavaType,
        beanDesc: BeanDescription,
    ): JsonSerializer<*>? = if (type.isTristate()) TristateSerializer(type.firstTypeArgumentOrNull()) else null
}

/**
 * Writes [Tristate.Present] payloads using the serializer for their runtime class specialized from
 * the declared [elementType], contextualized with [property], and wrapped with
 * [elementTypeSerializer] so polymorphic type ids are preserved. Writes [Tristate.Null] as JSON
 * `null`. [Tristate.Absent] never reaches this serializer in the typical bean-property path:
 * [OmittingPropertyWriter] short-circuits the property write entirely. For top-level / raw
 * `Tristate` serialization (no wrapping bean), writes `null` for both Absent and Null.
 */
internal class TristateSerializer internal constructor(
    private val elementType: JavaType? = null,
    private val property: BeanProperty? = null,
    private val elementTypeSerializer: TypeSerializer? = null,
) : StdSerializer<Tristate<*>>(Tristate::class.java, false), ContextualSerializer {
    @Volatile
    private var dynamicSerializers: PropertySerializerMap = PropertySerializerMap.emptyForProperties()

    // Keeps its own elementType: a container contextualises its element serializer with the enclosing
    // property, so a Tristate inside a container must not take the outer property's element type.
    override fun createContextual(
        prov: SerializerProvider,
        property: BeanProperty?,
    ): JsonSerializer<*> = TristateSerializer(elementType, property, elementType?.let { prov.findTypeSerializer(it) })

    override fun serialize(
        value: Tristate<*>,
        gen: JsonGenerator,
        serializers: SerializerProvider,
    ) {
        when (value) {
            Tristate.Absent, Tristate.Null -> gen.writeNull()
            is Tristate.Present<*> -> writePresent(value.value, gen, serializers)
        }
    }

    /**
     * Serializer for the absent case — Jackson asks us via `isEmpty(...)` whether the value
     * should be omitted under `@JsonInclude(NON_EMPTY)` / `Include.NON_ABSENT`. Returning true
     * for Absent gives us the omission semantics consumers expect.
     */
    override fun isEmpty(
        provider: SerializerProvider?,
        value: Tristate<*>?,
    ): Boolean = value == null || value is Tristate.Absent

    private fun writePresent(
        inner: Any?,
        gen: JsonGenerator,
        serializers: SerializerProvider,
    ) {
        if (inner == null) {
            // Defensive guard against a null smuggled in via raw/erased generics.
            gen.writeNull()
            return
        }
        val serializer = serializerFor(inner.javaClass, serializers)
        val typeSerializer = elementTypeSerializer
        if (typeSerializer == null) {
            serializer.serialize(inner, gen, serializers)
        } else {
            serializer.serializeWithType(inner, gen, serializers, typeSerializer)
        }
    }

    private fun serializerFor(
        runtimeClass: Class<*>,
        provider: SerializerProvider,
    ): JsonSerializer<Any> {
        val map = dynamicSerializers
        map.serializerFor(runtimeClass)?.let { return it }
        val declared = elementType
        val result =
            if (declared != null && declared.rawClass.isAssignableFrom(runtimeClass)) {
                val target = specializeType(declared, runtimeClass, provider.typeFactory)
                if (target.rawClass == runtimeClass) {
                    map.findAndAddSecondarySerializer(target, provider, property)
                } else {
                    val ser = provider.findValueSerializer(target, property)
                    PropertySerializerMap.SerializerAndMapResult(ser, map.newWith(runtimeClass, ser))
                }
            } else {
                map.findAndAddSecondarySerializer(runtimeClass, provider, property)
            }
        dynamicSerializers = result.map
        return result.serializer
    }
}
