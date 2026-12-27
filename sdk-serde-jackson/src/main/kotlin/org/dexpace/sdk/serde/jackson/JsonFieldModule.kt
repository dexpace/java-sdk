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
import com.fasterxml.jackson.databind.PropertyName
import com.fasterxml.jackson.databind.SerializationConfig
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.deser.ContextualDeserializer
import com.fasterxml.jackson.databind.deser.Deserializers
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.jsontype.TypeDeserializer
import com.fasterxml.jackson.databind.jsontype.TypeSerializer
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier
import com.fasterxml.jackson.databind.ser.ContextualSerializer
import com.fasterxml.jackson.databind.ser.Serializers
import com.fasterxml.jackson.databind.ser.impl.PropertySerializerMap
import com.fasterxml.jackson.databind.ser.std.StdSerializer
import com.fasterxml.jackson.databind.util.TokenBuffer
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.JsonValue
import org.dexpace.sdk.serde.jackson.internal.ANY_TYPE
import org.dexpace.sdk.serde.jackson.internal.firstTypeArgumentOrNull
import org.dexpace.sdk.serde.jackson.internal.isJsonField
import org.dexpace.sdk.serde.jackson.internal.isJsonValue
import java.io.InterruptedIOException
import java.math.BigInteger
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Jackson module wiring [JsonField] and [JsonValue]. [JacksonObjectMappers.createDefault] and
 * [JacksonSerde.create] register it.
 *
 * Decoding a `JsonField<T>`:
 *  - absent key → [JsonField.Absent]. A constructor/creator parameter declared non-null
 *    (`JsonField<T>`) gets Absent even with no default; one declared nullable (`JsonField<T>?`) with
 *    no default gets `null`, which writes back as `null`. A setter- or field-bound property keeps its
 *    declared default, so default it to Absent.
 *  - `null` → [JsonField.Null].
 *  - any other value is copied into a Jackson [TokenBuffer] and `T` is bound from that copy, the way
 *    Jackson binds a value it buffers itself (e.g. members ahead of a trailing polymorphic type id). The
 *    copy keeps float and big-integer literals as text, so a `BigDecimal` binds the exact wire literal.
 *  - a value that binds → [JsonField.Known], holding whatever Jackson's buffered binding yields; nothing
 *    more is promised.
 *  - a value that does not bind → [JsonField.Raw], rebuilt from the same copy: float and big-integer
 *    literals keep their exact text, while `Int` and `Long` integers come from their parsed value, so an
 *    integer `-0` reads back as `0`, as it does in Jackson. Any exception from the bind means it did not
 *    bind (an interrupt among its causes is restored on the thread; a [SocketTimeoutException] is a read
 *    timeout, not an interrupt), with two exceptions that fail the decode instead: an
 *    [InvalidDefinitionException], and an [Error], which propagates also when it is wrapped in another
 *    exception (e.g. by Jackson, for one raised by a reflectively invoked setter or Java creator). A bind
 *    that yields `null`, or a top-level JSON number that binds a `Double` or `Float` to infinity
 *    (`1e400`), also yields Raw; any other non-finite result (a lenient `NaN` token, a quoted or unwrapped
 *    value, or one nested inside a Known value) is kept as Jackson binds it. With `T` unconstrained
 *    (`Any`, `*`, or a raw type) there is nothing to bind to, so every non-null value is Raw (a Known
 *    written for such a field reads back as Raw).
 *
 * `T`'s deserializer is resolved when the property is contextualised, outside the bind, so a definition
 * or configuration error found there fails the decode. One that Jackson only detects during the bind
 * itself (e.g. a malformed `@JsonFormat` pattern on a polymorphic subtype, whose deserializer Jackson
 * resolves when it first reads that type id) arrives as an ordinary exception and so yields Raw.
 *
 * Encoding: Absent omits the property, Null writes `null`, Known writes the value with the
 * serializer for its declared element type (keeping polymorphic type ids and the property's
 * `@JsonFormat`), and Raw writes its tree verbatim. Where there is no property to omit (a top-level
 * value, an array element, an array-shaped bean slot, or a map value) Absent writes `null`;
 * `@JsonInclude(content = NON_EMPTY)` omits Absent map values instead.
 *
 * Polymorphic type ids come from the element type (`@JsonTypeInfo` on the class or its supertype).
 * `@JsonTypeInfo` on a `JsonField` or `JsonValue` property itself, or default typing that reaches one, is
 * not supported: the read or write fails rather than guess where the type id belongs. Neither is
 * `@JsonUnwrapped` on a `JsonField` property (a value that may be a scalar or Raw has no members to
 * flatten): the read or write fails with an [InvalidDefinitionException] rather than silently write the
 * value nested and read a flattened document as Absent.
 *
 * [JsonValue] is a first-class type as well: `JsonValue` (or subtype) properties, `Map<String, JsonValue>`,
 * and a `@JsonAnySetter` taking `(String, JsonValue)` decode every number's exact literal text from the
 * parser they read, so a model can capture and re-emit unknown members without Jackson types. A JSON
 * `null` decodes to [JsonValue.JsonNull] when the target admits it (a subtype target such as `JsonValue.JsonObject`
 * gets no value); an absent creator parameter decodes to `null`. A `byte[]` reached through
 * `convertValue` becomes its Base64 [JsonValue.JsonString], as it would on the wire.
 */
public class JsonFieldModule :
    // Named (and so identified for duplicate-registration checks) by the fully qualified class name, so
    // a caller's module that merely shares the simple name cannot make Jackson skip this one.
    SimpleModule(JsonFieldModule::class.java.name, Version(1, 0, 0, null, null, null)) {
    override fun setupModule(context: SetupContext) {
        super.setupModule(context)
        context.addDeserializers(JsonFieldDeserializers())
        context.addSerializers(JsonFieldSerializers())
        context.addBeanSerializerModifier(JsonFieldSerializerModifier())
    }
}

/** Resolves the [JsonField] and [JsonValue] deserializers from the full (parameterised) [JavaType]. */
private class JsonFieldDeserializers : Deserializers.Base() {
    override fun findBeanDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription,
    ): JsonDeserializer<*>? =
        when {
            type.isJsonField() -> JsonFieldDeserializer(type)
            type.isJsonValue() -> JsonValueDeserializer(type.rawClass)
            else -> null
        }
}

/**
 * Decodes a `JsonField<T>`. [valueDeserializer] and [valueTypeDeserializer] bind `T`; they are
 * resolved per property in [createContextual].
 */
private class JsonFieldDeserializer(
    fieldType: JavaType,
    private val valueDeserializer: JsonDeserializer<Any>? = null,
    private val valueTypeDeserializer: TypeDeserializer? = null,
) : StdDeserializer<JsonField<*>>(fieldType), ContextualDeserializer {
    /** The declared `T`; `Object` when the field is raw or star-projected. */
    private val elementType: JavaType = fieldType.firstTypeArgumentOrNull() ?: ANY_TYPE

    override fun createContextual(
        ctxt: DeserializationContext,
        property: BeanProperty?,
    ): JsonDeserializer<*> {
        if (property != null && property.isUnwrappedJsonField(ctxt)) {
            // Left alone, Jackson would read it as an ordinary property, so a flattened document reads as Missing.
            return ctxt.reportBadDefinition(property.type, unwrappedMessage(property.name))
        }
        // Resolved here, outside the bind attempt, so a definition or configuration error fails the decode.
        return if (elementType.isJavaLangObject) {
            this
        } else {
            JsonFieldDeserializer(
                valueType,
                ctxt.findContextualValueDeserializer(elementType, property),
                ctxt.factory.findTypeDeserializer(ctxt.config, elementType)?.forProperty(property),
            )
        }
    }

    /**
     * Whether this property is itself a `JsonField` marked `@JsonUnwrapped`. A container property holding
     * JsonFields, or a JsonField inside a bean that is unwrapped, is not.
     */
    private fun BeanProperty.isUnwrappedJsonField(ctxt: DeserializationContext): Boolean {
        val accessor = member ?: return false
        return type.isJsonField() && ctxt.annotationIntrospector?.findUnwrappingNameTransformer(accessor) != null
    }

    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonField<*> {
        if (p.hasToken(JsonToken.VALUE_NULL)) return JsonField.Null
        if (elementType.isJavaLangObject) return JsonField.Raw(JsonValueCodec.read(p, ctxt))
        // Resolved in createContextual unless a caller took this deserializer uncontextualised
        // (findNonContextualValueDeserializer); either way outside the bind attempt.
        val deserializer = valueDeserializer ?: ctxt.findRootValueDeserializer(elementType)
        // Buffered so a failed bind leaves the outer parser past the value and can be replayed as Raw.
        val buffer = bufferValue(p, ctxt)
        val bound = buffer.asParserOnFirstToken().use { bind(deserializer, it, ctxt) }
        return if (bound != null && !overflowed(bound, buffer)) {
            JsonField.Known(bound)
        } else {
            JsonField.Raw(buffer.asParserOnFirstToken().use { JsonValueCodec.read(it, ctxt) })
        }
    }

    /**
     * Copies the value at the parser's current token into a [TokenBuffer], leaving [p] on the value's
     * last token. On a `FIELD_NAME` or `END_OBJECT` the caller already consumed the object's
     * `START_OBJECT`, so the rest of that object is buffered as a whole object.
     */
    private fun bufferValue(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): TokenBuffer {
        if (!p.hasToken(JsonToken.FIELD_NAME) && !p.hasToken(JsonToken.END_OBJECT)) {
            return ctxt.bufferAsCopyOfValue(p)
        }
        val buffer = ctxt.bufferForInputBuffering(p)
        buffer.writeStartObject()
        while (p.hasToken(JsonToken.FIELD_NAME)) {
            buffer.copyCurrentStructure(p)
            p.nextToken()
        }
        buffer.writeEndObject()
        return buffer
    }

    /**
     * Binds the value at [p] to `T` with [deserializer], or returns `null` when it does not fit. A
     * deserializer that yields `null` for a non-null token also counts as not fitting, so the wire
     * value is kept rather than lost.
     */
    private fun bind(
        deserializer: JsonDeserializer<Any>,
        p: JsonParser,
        ctxt: DeserializationContext,
    ): Any? =
        try {
            val typeDeserializer = valueTypeDeserializer
            if (typeDeserializer == null) {
                deserializer.deserialize(p, ctxt)
            } else {
                deserializer.deserializeWithType(p, ctxt, typeDeserializer)
            }
        } catch (e: InvalidDefinitionException) {
            // A broken model definition is a bug to surface, not a server value to preserve.
            throw e
        } catch (e: Exception) {
            // Anything else (a shape mismatch, an unknown subtype or enum constant, a value the model
            // rejects, a JDK conversion failure, ...) means the value does not fit T, unless an Error caused it.
            surfaceFatalCauses(e)
            null
        }

    /**
     * Throws the first [Error] in [failure]'s cause chain. Jackson wraps an `Error` raised by a reflectively
     * invoked setter, any-setter, builder method or non-Kotlin creator in a `JsonMappingException`; it is
     * still fatal, not a value that does not fit. Also restores the thread's interrupt status when the
     * chain holds an interrupt, since the failure itself is about to be dropped.
     */
    private fun surfaceFatalCauses(failure: Exception) {
        // Identity-tracked because a cause chain can form a cycle.
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var cause: Throwable? = failure
        while (cause != null && seen.add(cause)) {
            if (cause is Error) throw cause
            if (cause.isInterrupt()) Thread.currentThread().interrupt()
            cause = cause.cause
        }
    }

    /** An interrupt signal; a [SocketTimeoutException] is a read timeout, not an interrupt. */
    private fun Throwable.isInterrupt(): Boolean =
        this is InterruptedException || (this is InterruptedIOException && this !is SocketTimeoutException)

    /**
     * Whether [bound] is a `Double` or `Float` that a top-level JSON number overflowed to infinity
     * (`1e400`). A JSON number literal is always finite; the buffer reports [JsonParser.isNaN] only for
     * a value that was already non-finite (a lenient `NaN` or `Infinity` token, or one a tree held).
     */
    private fun overflowed(
        bound: Any,
        buffer: TokenBuffer,
    ): Boolean {
        val infinite = (bound is Double && bound.isInfinite()) || (bound is Float && bound.isInfinite())
        return infinite && buffer.asParserOnFirstToken().use { it.currentToken()?.isNumeric == true && !it.isNaN }
    }

    override fun getNullValue(ctxt: DeserializationContext): JsonField<*> = JsonField.Null

    /** A creator parameter whose key is absent; without this Jackson would fall back to [getNullValue]. */
    override fun getAbsentValue(ctxt: DeserializationContext): Any = JsonField.Absent

    override fun getEmptyValue(ctxt: DeserializationContext): Any = JsonField.Absent
}

/** Decodes a [JsonValue] (or a subtype such as [JsonValue.JsonObject]) with exact number text. */
private class JsonValueDeserializer(
    target: Class<*>,
) : StdDeserializer<JsonValue>(target) {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue {
        val json = JsonValueCodec.read(p, ctxt)
        return if (handledType().isInstance(json)) {
            json
        } else {
            ctxt.reportInputMismatch(
                this,
                "Cannot read %s from a JSON %s",
                handledType().name,
                json.javaClass.simpleName,
            )
        }
    }

    /** JSON `null` is [JsonValue.JsonNull] when the target admits it, otherwise no value. */
    override fun getNullValue(ctxt: DeserializationContext): JsonValue? =
        JsonValue.JsonNull.takeIf { handledType().isInstance(it) }

    /** An absent creator parameter has no value, keeping it distinct from an explicit JSON `null`. */
    override fun getAbsentValue(ctxt: DeserializationContext): Any? = null
}

/** Resolves the [JsonField] and [JsonValue] serializers. */
private class JsonFieldSerializers : Serializers.Base() {
    override fun findSerializer(
        config: SerializationConfig,
        type: JavaType,
        beanDesc: BeanDescription,
    ): JsonSerializer<*>? =
        when {
            type.isJsonField() -> JsonFieldSerializer(type.firstTypeArgumentOrNull())
            type.isJsonValue() -> JsonValueSerializer()
            else -> null
        }
}

/**
 * Encodes a `JsonField<T>`. [Known][JsonField.Known] values use the serializer for their runtime class
 * specialised from the declared [elementType], contextualised with [property], and wrapped with the
 * declared type's [elementTypeSerializer] so polymorphic type ids are written.
 */
private class JsonFieldSerializer(
    private val elementType: JavaType?,
    private val property: BeanProperty? = null,
    private val elementTypeSerializer: TypeSerializer? = null,
) : StdSerializer<JsonField<*>>(JsonField::class.java, false), ContextualSerializer {
    // Per-runtime-class serializer cache; an immutable map swapped on a miss, so a lost race only
    // repeats a lookup.
    @Volatile
    private var dynamicSerializers: PropertySerializerMap = PropertySerializerMap.emptyForProperties()

    // Keeps its own elementType: a container contextualises its element serializer with the enclosing
    // property, so a nested JsonField must not take the outer property's element type.
    override fun createContextual(
        prov: SerializerProvider,
        property: BeanProperty?,
    ): JsonSerializer<*> = JsonFieldSerializer(elementType, property, elementType?.let { prov.findTypeSerializer(it) })

    override fun serialize(
        value: JsonField<*>,
        gen: JsonGenerator,
        provider: SerializerProvider,
    ) {
        when (value) {
            // A bean property never reaches here for Absent (JsonFieldPropertyWriter omits it); a
            // top-level value, collection element, or map value has no property to omit, so it
            // degrades to null (a map with content inclusion NON_EMPTY skips it through isEmpty).
            JsonField.Absent, JsonField.Null -> gen.writeNull()
            is JsonField.Known<*> -> writeKnown(value.value, gen, provider)
            is JsonField.Raw -> JsonValueCodec.write(value.json, gen)
        }
    }

    /** Absent is "empty", so `@JsonInclude(NON_EMPTY)` omits it even outside a bean property. */
    override fun isEmpty(
        provider: SerializerProvider?,
        value: JsonField<*>?,
    ): Boolean = value == null || value is JsonField.Absent

    private fun writeKnown(
        value: Any,
        gen: JsonGenerator,
        provider: SerializerProvider,
    ) {
        val serializer = serializerFor(value.javaClass, provider)
        val typeSerializer = elementTypeSerializer
        if (typeSerializer == null) {
            serializer.serialize(value, gen, provider)
        } else {
            serializer.serializeWithType(value, gen, provider, typeSerializer)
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
            if (declared != null && declared.hasGenericTypes() && declared.rawClass.isAssignableFrom(runtimeClass)) {
                // Specialise the declared generic type (List<Animal> → ArrayList<Animal>) so element
                // types, and their type ids, survive the runtime-class lookup.
                val specialised = provider.constructSpecializedType(declared, runtimeClass)
                map.findAndAddSecondarySerializer(specialised, provider, property)
            } else {
                map.findAndAddSecondarySerializer(runtimeClass, provider, property)
            }
        dynamicSerializers = result.map
        return result.serializer
    }
}

/** Encodes a [JsonValue] tree verbatim. */
private class JsonValueSerializer : StdSerializer<JsonValue>(JsonValue::class.java) {
    override fun serialize(
        value: JsonValue,
        gen: JsonGenerator,
        provider: SerializerProvider,
    ) {
        JsonValueCodec.write(value, gen)
    }
}

/** Swaps every [JsonField]-typed bean property's writer for a [JsonFieldPropertyWriter]. */
private class JsonFieldSerializerModifier : BeanSerializerModifier() {
    override fun changeProperties(
        config: SerializationConfig,
        beanDesc: BeanDescription,
        beanProperties: MutableList<BeanPropertyWriter>,
    ): MutableList<BeanPropertyWriter> {
        beanProperties.replaceAll { writer ->
            when {
                !writer.type.isJsonField() -> writer
                // Left alone, the copied writer would drop the unwrapping and write the value nested.
                writer.isUnwrapping ->
                    throw InvalidDefinitionException.from(
                        null as JsonGenerator?,
                        unwrappedMessage(writer.name),
                        beanDesc,
                        null,
                    )
                else -> JsonFieldPropertyWriter(writer)
            }
        }
        return beanProperties
    }
}

/** Why `@JsonUnwrapped` on the `JsonField` property [name] is rejected. */
private fun unwrappedMessage(name: String): String =
    "Cannot unwrap JsonField property \"$name\": `@JsonUnwrapped` is not supported on a JsonField " +
        "(a scalar or Raw value has no members to flatten)"

/**
 * Omits the property when its value is [JsonField.Absent]; otherwise writes it normally. The value is
 * read once here to test for Absent and again by the base writer, so a computed getter runs twice for a
 * value that is written. Reusing the base writer keeps all of Jackson's own handling (inclusion rules,
 * null serializers, type ids, self-reference checks) rather than re-implementing it for a single read.
 */
private class JsonFieldPropertyWriter : BeanPropertyWriter {
    constructor(base: BeanPropertyWriter) : super(base)

    private constructor(base: BeanPropertyWriter, name: PropertyName) : super(base, name)

    /** Keeps this writer (and so Absent omission) when Jackson renames, e.g. `@JsonUnwrapped(prefix)`. */
    override fun _new(newName: PropertyName): BeanPropertyWriter = JsonFieldPropertyWriter(this, newName)

    override fun serializeAsField(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        if (get(bean) !is JsonField.Absent) super.serializeAsField(bean, gen, prov)
    }

    override fun serializeAsElement(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        // An array-shaped bean cannot skip a slot, so Absent degrades to null there.
        if (get(bean) is JsonField.Absent) {
            prov.defaultSerializeNull(gen)
        } else {
            super.serializeAsElement(bean, gen, prov)
        }
    }
}

/** Streams [JsonValue] to and from Jackson tokens, keeping every number's literal text. */
private object JsonValueCodec {
    /** Reads the value at the parser's current token. Leaves [p] on the value's last token. */
    fun read(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue =
        when (val first = p.currentToken()) {
            JsonToken.START_OBJECT, JsonToken.START_ARRAY, JsonToken.FIELD_NAME, JsonToken.END_OBJECT ->
                readContainer(p, ctxt, first)
            else -> readScalar(p, ctxt)
        }

    /**
     * Writes the RFC 8259 integer [literal] to [buffer] as the smallest of `Int`, `Long`, or
     * `BigInteger` that holds it, matching the number type Jackson's parser reports.
     */
    private fun writeInteger(
        literal: String,
        buffer: TokenBuffer,
    ) {
        val asInt = literal.toIntOrNull()
        val asLong = if (asInt == null) literal.toLongOrNull() else null
        when {
            asInt != null -> buffer.writeNumber(asInt)
            asLong != null -> buffer.writeNumber(asLong)
            else -> buffer.writeNumber(BigInteger(literal))
        }
    }

    /**
     * Writes [value] to [gen], numbers as their literal text. Recurses per nesting level; a decoded
     * tree's depth is bounded by the parser's nesting limit.
     */
    fun write(
        value: JsonValue,
        gen: JsonGenerator,
    ) {
        when (value) {
            JsonValue.JsonNull -> gen.writeNull()
            is JsonValue.JsonBoolean -> gen.writeBoolean(value.value)
            is JsonValue.JsonString -> gen.writeString(value.value)
            is JsonValue.JsonNumber -> writeNumber(value.literal, gen)
            is JsonValue.JsonArray -> {
                gen.writeStartArray()
                value.elements.forEach { write(it, gen) }
                gen.writeEndArray()
            }
            is JsonValue.JsonObject -> {
                gen.writeStartObject()
                value.members.forEach { (name, member) ->
                    gen.writeFieldName(name)
                    write(member, gen)
                }
                gen.writeEndObject()
            }
        }
    }

    private fun writeNumber(
        literal: String,
        gen: JsonGenerator,
    ) {
        if (gen !is TokenBuffer) {
            gen.writeNumber(literal)
            return
        }
        // A TokenBuffer (convertValue, valueToTree, polymorphic buffering) gets integers natively, so
        // they rebind and replay as a parsed integer would (`-0` becomes `0` there), and floats as text
        // so no precision is lost.
        val integral = literal.none { it == '.' || it == 'e' || it == 'E' }
        if (integral) writeInteger(literal, gen) else gen.writeNumber(literal, false)
    }

    /**
     * Assembles an object or array iteratively, so deep nesting cannot overflow the stack while
     * reading. ([write] and [JsonValue]'s own `toString`/`equals`/`hashCode` recurse.)
     */
    private fun readContainer(
        p: JsonParser,
        ctxt: DeserializationContext,
        first: JsonToken,
    ): JsonValue {
        val parents = ArrayDeque<Frame>()
        var current: Frame = if (first == JsonToken.START_ARRAY) ArrFrame() else ObjFrame()
        // On FIELD_NAME / END_OBJECT the caller already consumed START_OBJECT; start from that token.
        var token: JsonToken? = if (first.isStructStart) p.nextToken() else first
        while (true) {
            when (token) {
                JsonToken.FIELD_NAME -> current.name = p.currentName()
                JsonToken.START_OBJECT, JsonToken.START_ARRAY -> {
                    parents.addLast(current)
                    current = if (token == JsonToken.START_ARRAY) ArrFrame() else ObjFrame()
                }
                JsonToken.END_OBJECT, JsonToken.END_ARRAY -> {
                    val done = current.build()
                    current = parents.removeLastOrNull() ?: return done
                    current.add(done)
                }
                null -> return ctxt.reportInputMismatch(
                    JsonValue::class.java,
                    "Unexpected end of input inside a JSON value",
                )
                else -> current.add(readScalar(p, ctxt))
            }
            token = p.nextToken()
        }
    }

    private fun readScalar(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue =
        when (p.currentToken()) {
            JsonToken.VALUE_STRING -> JsonValue.JsonString(p.text)
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> readNumber(p, ctxt)
            JsonToken.VALUE_TRUE -> JsonValue.JsonBoolean.TRUE
            JsonToken.VALUE_FALSE -> JsonValue.JsonBoolean.FALSE
            JsonToken.VALUE_NULL -> JsonValue.JsonNull
            JsonToken.VALUE_EMBEDDED_OBJECT -> readEmbedded(p, ctxt)
            else ->
                ctxt.reportInputMismatch(
                    JsonValue::class.java,
                    "Cannot read a %s token as JsonValue",
                    p.currentToken(),
                )
        }

    /**
     * An embedded value only arises from a non-textual source such as `convertValue`'s token buffer. A
     * `byte[]` becomes its Base64 string, as it would be written to JSON; anything else has no JSON form.
     */
    private fun readEmbedded(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue =
        when (val embedded = p.embeddedObject) {
            is ByteArray -> JsonValue.JsonString(ctxt.base64Variant.encode(embedded))
            else ->
                ctxt.reportInputMismatch(
                    JsonValue::class.java,
                    "Cannot read an embedded %s as JsonValue",
                    embedded?.javaClass?.name,
                )
        }

    private fun readNumber(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonValue {
        val literal = p.text
        return try {
            JsonValue.JsonNumber.of(literal)
        } catch (_: IllegalArgumentException) {
            // Only reachable with a lenient JsonReadFeature (NaN, leading '+' or zeros, ...): JsonValue
            // holds valid JSON only.
            ctxt.reportInputMismatch(JsonValue::class.java, "Number '%s' is not a valid JSON number literal", literal)
        }
    }

    /** A container being assembled by [readContainer]; [name] is an object's pending member name. */
    private abstract class Frame {
        var name: String = ""

        abstract fun add(value: JsonValue)

        abstract fun build(): JsonValue
    }

    private class ObjFrame : Frame() {
        private val members = LinkedHashMap<String, JsonValue>()

        override fun add(value: JsonValue) {
            members[name] = value
        }

        override fun build(): JsonValue = JsonValue.JsonObject.of(members)
    }

    private class ArrFrame : Frame() {
        private val elements = ArrayList<JsonValue>()

        override fun add(value: JsonValue) {
            elements.add(value)
        }

        override fun build(): JsonValue = JsonValue.JsonArray.of(elements)
    }
}
