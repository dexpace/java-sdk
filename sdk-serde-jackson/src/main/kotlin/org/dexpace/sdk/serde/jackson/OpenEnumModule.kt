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
import com.fasterxml.jackson.databind.DeserializationConfig
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.KeyDeserializer
import com.fasterxml.jackson.databind.MapperFeature
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.deser.Deserializers
import com.fasterxml.jackson.databind.deser.KeyDeserializers
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.module.SimpleSerializers
import com.fasterxml.jackson.databind.ser.std.StdScalarSerializer
import com.fasterxml.jackson.databind.util.ClassUtil
import org.dexpace.sdk.core.serde.OpenEnum
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Jackson module wiring [OpenEnum] ser/de: every open-enum subtype travels as a JSON string, both
 * as a value and as a JSON object map key.
 *
 *  - **Serialization** writes [OpenEnum.rawValue] as a JSON string, so an unknown value received
 *    from the server re-encodes unchanged. Map keys use `OpenEnum.toString()`, which also returns
 *    [OpenEnum.rawValue].
 *  - **Deserialization** accepts any JSON string (or map key string), known to this build or not,
 *    and builds the concrete type through its public static `of(String)` factory (a `@JvmStatic`
 *    companion function in Kotlin). A JSON `null` follows Jackson's ordinary null handling. Any
 *    other value token (number, boolean, object, array) is rejected as a mismatched input — unless
 *    a registered problem handler supplies a value — which [JacksonSerde] surfaces as a
 *    [org.dexpace.sdk.core.serde.DeserializationException].
 *  - **Map keys** (`Map<MyOpenEnum, ...>`, top-level or as a bean property) decode through the
 *    same cached `of(String)` factory rather than reflectively invoking a private constructor, so
 *    singleton caching in `of(String)` is preserved and decoding works with
 *    [MapperFeature.CAN_OVERRIDE_ACCESS_MODIFIERS] disabled.
 *
 * The factory is found by reflection and cached per type, not resolved per decode: the per-type
 * value and key deserializers hold the resolved method and Jackson's deserializer cache keeps
 * them. A type without a suitable factory fails as an invalid definition naming the type, and a
 * failure raised by the factory, or by the type's own initialization, surfaces as a mapping
 * exception chaining it (which [JacksonSerde] translates to a `DeserializationException`); so does
 * a `null` returned by the factory, which must build an instance for every string. The shipped
 * consumer keep-rules retain `of(String)` on every `OpenEnum` subtype so the lookup survives
 * R8/ProGuard shrinking.
 *
 * [JacksonObjectMappers.createDefault] and [JacksonSerde.create] register this module; register it
 * yourself only on an [com.fasterxml.jackson.databind.ObjectMapper] used directly outside
 * [JacksonSerde].
 */
public class OpenEnumModule :
    // Named by the fully qualified class name so a caller module carrying the simple name
    // "OpenEnumModule" cannot cause Jackson's duplicate-module guard to skip this module.
    SimpleModule(OpenEnumModule::class.java.name, Version(1, 0, 0, null, null, null)) {
    override fun setupModule(context: SetupContext) {
        super.setupModule(context)
        context.addSerializers(SimpleSerializers().apply { addSerializer(OpenEnum::class.java, OpenEnumSerializer()) })
        context.addDeserializers(OpenEnumDeserializers())
        context.addKeyDeserializers(OpenEnumKeyDeserializers())
    }
}

/** Name of the static factory every [OpenEnum] subtype exposes for decoding. */
private const val FACTORY_NAME = "of"

/** Writes [OpenEnum.rawValue] verbatim as a JSON string. */
internal class OpenEnumSerializer internal constructor() : StdScalarSerializer<OpenEnum<*, *>>(
    OpenEnum::class.java,
    false,
) {
    override fun serialize(
        value: OpenEnum<*, *>,
        gen: JsonGenerator,
        provider: SerializerProvider,
    ) {
        gen.writeString(value.rawValue)
    }
}

/**
 * Resolver returning an [OpenEnumDeserializer] for any [OpenEnum] subtype. A `Deserializers`
 * callback is needed because the target is the concrete subtype, which `SimpleDeserializers` (keyed
 * on the exact class) would not match.
 */
internal class OpenEnumDeserializers internal constructor() : Deserializers.Base() {
    override fun findBeanDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription,
    ): JsonDeserializer<*>? {
        val rawClass = type.rawClass
        if (!OpenEnum::class.java.isAssignableFrom(rawClass)) return null
        return OpenEnumDeserializer(rawClass, openEnumFactoryFor(rawClass, config))
    }
}

/** Resolver returning an [OpenEnumKeyDeserializer] for any [OpenEnum] map key subtype. */
internal class OpenEnumKeyDeserializers internal constructor() : KeyDeserializers {
    override fun findKeyDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription,
    ): KeyDeserializer? {
        val rawClass = type.rawClass
        if (!OpenEnum::class.java.isAssignableFrom(rawClass)) return null
        return OpenEnumKeyDeserializer(rawClass, openEnumFactoryFor(rawClass, config))
    }
}

/**
 * Finds the public static `of(String)` factory on [type]. Throws [IllegalArgumentException] when
 * it is missing or does not return [type]; Jackson reports that as an invalid type definition.
 */
private fun openEnumFactoryFor(
    type: Class<*>,
    config: DeserializationConfig,
): Method {
    val factory =
        try {
            type.getMethod(FACTORY_NAME, String::class.java)
        } catch (_: NoSuchMethodException) {
            null
        }
    require(factory != null && Modifier.isStatic(factory.modifiers) && type.isAssignableFrom(factory.returnType)) {
        "OpenEnum type ${type.name} needs a public static $FACTORY_NAME(String) factory returning " +
            "${type.simpleName} (a @JvmStatic companion function in Kotlin) to be deserialized."
    }
    // Same access policy Jackson applies to its own creator methods, so a non-public declaring
    // class (a nested or package-private type) still works when access overrides are enabled.
    if (config.canOverrideAccessModifiers()) {
        ClassUtil.checkAndFixAccess(factory, config.isEnabled(MapperFeature.OVERRIDE_PUBLIC_ACCESS_MODIFIERS))
    }
    return factory
}

/**
 * Invokes [factory] with [raw] and translates factory, reflection, null-return, or class-init
 * failures through Jackson's instantiation problem hook so they always surface as a mapping
 * exception (and therefore a `DeserializationException` through [JacksonSerde]).
 */
private fun invokeOpenEnumFactory(
    type: Class<*>,
    factory: Method,
    raw: String,
    ctxt: DeserializationContext,
): OpenEnum<*, *>? {
    val cause =
        try {
            val decoded = factory.invoke(null, raw) as OpenEnum<*, *>?
            if (decoded != null) return decoded
            // A Java factory can return null despite its declared type. That is a broken factory,
            // not a decoded JSON null, so it fails like any other factory problem.
            IllegalStateException("${type.name}.$FACTORY_NAME(String) returned null.")
        } catch (e: InvocationTargetException) {
            e.targetException ?: e
        } catch (e: ReflectiveOperationException) {
            e
        } catch (e: LinkageError) {
            // The first call runs the type's static initializer, which builds its Descriptor; an
            // inconsistent declaration fails there (ExceptionInInitializerError), and every later
            // call fails as NoClassDefFoundError. Both are definition problems with this type.
            (e as? ExceptionInInitializerError)?.cause ?: e
        }
    // Wrap before consulting problem handlers, as Jackson's own creators do, so the failure
    // surfaces as a mapping exception even when the cause is an IOException or WRAP_EXCEPTIONS
    // is disabled, instead of escaping raw past the serde boundary.
    val problem = ctxt.instantiationException(type, cause)
    return ctxt.handleInstantiationProblem(type, raw, problem) as OpenEnum<*, *>?
}

/**
 * Decodes a JSON string into one concrete [OpenEnum] subtype through its resolved [factory]. Jackson
 * caches the instance per subtype in the mapper's deserializer cache, so the reflective lookup is not
 * repeated per decode.
 */
internal class OpenEnumDeserializer internal constructor(
    type: Class<*>,
    private val factory: Method,
) : StdScalarDeserializer<OpenEnum<*, *>>(type) {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): OpenEnum<*, *>? {
        if (!p.hasToken(JsonToken.VALUE_STRING)) {
            // Throws a MismatchedInputException unless a registered problem handler supplies a value.
            return ctxt.handleUnexpectedToken(handledType(), p) as OpenEnum<*, *>?
        }
        return invokeOpenEnumFactory(handledType(), factory, p.text, ctxt)
    }

    // One instance per subtype, holding the resolved factory: let Jackson cache it.
    override fun isCachable(): Boolean = true
}

/**
 * Decodes a JSON object map key string into one concrete [OpenEnum] subtype through its resolved
 * [factory]. Cached per subtype by Jackson's deserializer cache.
 */
internal class OpenEnumKeyDeserializer internal constructor(
    private val type: Class<*>,
    private val factory: Method,
) : KeyDeserializer() {
    override fun deserializeKey(
        key: String?,
        ctxt: DeserializationContext,
    ): Any? = key?.let { invokeOpenEnumFactory(type, factory, it, ctxt) }
}
