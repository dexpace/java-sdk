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
import com.fasterxml.jackson.core.exc.InputCoercionException
import com.fasterxml.jackson.databind.BeanDescription
import com.fasterxml.jackson.databind.BeanProperty
import com.fasterxml.jackson.databind.DeserializationConfig
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonMappingException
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
import com.fasterxml.jackson.databind.type.LogicalType
import com.fasterxml.jackson.databind.util.TokenBuffer
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.RawJson
import java.time.DateTimeException

/**
 * Jackson module wiring [JsonField] and [RawJson]. [JacksonObjectMappers.defaultObjectMapper] and
 * [JacksonSerde.from] register it.
 *
 * Decoding a `JsonField<T>`:
 *  - absent key → [JsonField.Missing]. A constructor/creator parameter gets Missing even with no
 *    default; a setter- or field-bound property keeps its declared default, so default it to Missing.
 *  - `null` → [JsonField.Null].
 *  - a value that binds to `T` → [JsonField.Known]. The value is buffered first, keeping every
 *    number's exact literal, so the bind sees the wire number (a `BigDecimal` binds exactly) with the
 *    same integer types a plain property would.
 *  - a value that does not fit `T` (shape mismatch, unknown subtype or enum constant, numeric
 *    overflow, or a value-level failure such as an out-of-range `Instant`) → [JsonField.Raw] holding
 *    the exact wire value. A `Double` or `Float` element that overflows to infinity counts as not
 *    fitting; overflow nested inside a Known container is not detected. A definition error in `T`
 *    itself ([InvalidDefinitionException]) still fails. With `T` unconstrained (`Any`, `*`, or a raw
 *    type) there is nothing to bind to, so every non-null value is Raw (a Known written for such a
 *    field reads back as Raw).
 *
 * Encoding: Missing omits the property, Null writes `null`, Known writes the value with the
 * serializer for its declared element type (keeping polymorphic type ids and the property's
 * `@JsonFormat`), and Raw writes its tree verbatim. Where there is no property to omit (a top-level
 * value, an array element, an array-shaped bean slot, or a map value) Missing writes `null`;
 * `@JsonInclude(content = NON_EMPTY)` omits Missing map values instead.
 *
 * [RawJson] is a first-class type as well: `RawJson` (or subtype) properties, `Map<String, RawJson>`,
 * and a `@JsonAnySetter` taking `(String, RawJson)` decode with exact number text, so a model can
 * capture and re-emit unknown members without Jackson types. A JSON `null` decodes to
 * [RawJson.Null] when the target admits it (a subtype target such as `RawJson.Obj` gets no value);
 * an absent creator parameter decodes to `null`. A `byte[]` reached through `convertValue` becomes
 * its Base64 [RawJson.Str], as it would on the wire.
 */
public class JsonFieldModule : SimpleModule("JsonFieldModule", Version(1, 0, 0, null, null, null)) {
    override fun setupModule(context: SetupContext) {
        super.setupModule(context)
        context.addDeserializers(JsonFieldDeserializers())
        context.addSerializers(JsonFieldSerializers())
        context.addBeanSerializerModifier(JsonFieldSerializerModifier())
    }
}

/** Resolves the [JsonField] and [RawJson] deserializers from the full (parameterised) [JavaType]. */
internal class JsonFieldDeserializers : Deserializers.Base() {
    override fun findBeanDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription,
    ): JsonDeserializer<*>? =
        when {
            type.isJsonField() -> JsonFieldDeserializer(type)
            type.isRawJson() -> RawJsonDeserializer(type.rawClass)
            else -> null
        }
}

/**
 * Decodes a `JsonField<T>`. [valueDeserializer] and [valueTypeDeserializer] bind `T`; they are
 * resolved per property in [createContextual].
 */
internal class JsonFieldDeserializer(
    fieldType: JavaType,
    private val valueDeserializer: JsonDeserializer<Any>? = null,
    private val valueTypeDeserializer: TypeDeserializer? = null,
) : StdDeserializer<JsonField<*>>(fieldType), ContextualDeserializer {
    /** The declared `T`; `Object` when the field is raw or star-projected. */
    private val elementType: JavaType = fieldType.firstContainedOrNull() ?: ANY_TYPE

    override fun createContextual(
        ctxt: DeserializationContext,
        property: BeanProperty?,
    ): JsonDeserializer<*> =
        if (elementType.isJavaLangObject) {
            this
        } else {
            JsonFieldDeserializer(
                valueType,
                ctxt.findContextualValueDeserializer(elementType, property),
                ctxt.factory.findTypeDeserializer(ctxt.config, elementType)?.forProperty(property),
            )
        }

    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): JsonField<*> {
        if (p.hasToken(JsonToken.VALUE_NULL)) return JsonField.Null
        if (elementType.isJavaLangObject) return JsonField.Raw(RawJsonCodec.read(p, ctxt))
        // Resolved before the bind attempt: a lookup or configuration failure must surface, not become Raw.
        val deserializer = valueDeserializer ?: ctxt.findRootValueDeserializer(elementType)
        // Buffer the whole value so a failed bind leaves the outer parser past it and can be replayed
        // as RawJson with the original number text.
        val buffered = RawJsonCodec.buffer(p, ctxt)
        val bound = buffered.asParserOnFirstToken().use { bind(deserializer, it, ctxt) }
        return if (bound != null && !overflowed(bound, buffered)) {
            JsonField.Known(bound)
        } else {
            JsonField.Raw(buffered.asParserOnFirstToken().use { RawJsonCodec.read(it, ctxt) })
        }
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
        } catch (_: JsonMappingException) {
            null
        } catch (_: InputCoercionException) {
            null
        } catch (_: IllegalArgumentException) {
            // A value-level JDK failure, e.g. NumberFormatException for an exponent BigDecimal cannot hold.
            null
        } catch (_: ArithmeticException) {
            null
        } catch (_: DateTimeException) {
            // e.g. an epoch-seconds number beyond the Instant range.
            null
        }

    /**
     * Whether [bound] is a float that overflowed to infinity. Strict JSON cannot spell `Infinity` as a
     * number, so a non-finite result from a numeric literal (one with digits, unlike a lenient `NaN` or
     * `Infinity` token) means the value did not fit. A quoted `"Infinity"` is a string and is left alone.
     */
    private fun overflowed(
        bound: Any,
        buffered: TokenBuffer,
    ): Boolean {
        val nonFinite = (bound is Double && !bound.isFinite()) || (bound is Float && !bound.isFinite())
        if (!nonFinite || buffered.firstToken()?.isNumeric != true) return false
        return buffered.asParserOnFirstToken().use { parser -> parser.text.any { it.isDigit() } }
    }

    override fun getNullValue(ctxt: DeserializationContext): JsonField<*> = JsonField.Null

    /** A creator parameter whose key is absent; without this Jackson would fall back to [getNullValue]. */
    override fun getAbsentValue(ctxt: DeserializationContext): Any = JsonField.Missing

    override fun getEmptyValue(ctxt: DeserializationContext): Any = JsonField.Missing
}

/** Decodes a [RawJson] (or a subtype such as [RawJson.Obj]) with exact number text. */
internal class RawJsonDeserializer(
    target: Class<*>,
) : StdDeserializer<RawJson>(target) {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): RawJson {
        val json = RawJsonCodec.read(p, ctxt)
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

    /** JSON `null` is [RawJson.Null] when the target admits it, otherwise no value. */
    override fun getNullValue(ctxt: DeserializationContext): RawJson? =
        RawJson.Null.takeIf { handledType().isInstance(it) }

    /** An absent creator parameter has no value, keeping it distinct from an explicit JSON `null`. */
    override fun getAbsentValue(ctxt: DeserializationContext): Any? = null

    override fun logicalType(): LogicalType = LogicalType.Untyped
}

/** Resolves the [JsonField] and [RawJson] serializers. */
internal class JsonFieldSerializers : Serializers.Base() {
    override fun findSerializer(
        config: SerializationConfig,
        type: JavaType,
        beanDesc: BeanDescription,
    ): JsonSerializer<*>? =
        when {
            type.isJsonField() -> JsonFieldSerializer(type.firstContainedOrNull())
            type.isRawJson() -> RawJsonSerializer()
            else -> null
        }
}

/**
 * Encodes a `JsonField<T>`. [Known][JsonField.Known] values use the serializer for their runtime class
 * specialised from the declared [elementType], contextualised with [property], and wrapped with the
 * declared type's [elementTypeSerializer] so polymorphic type ids are written.
 */
internal class JsonFieldSerializer(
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
            // A bean property never reaches here for Missing (JsonFieldPropertyWriter omits it); a
            // top-level value, collection element, or map value has no property to omit, so it
            // degrades to null (a map with content inclusion NON_EMPTY skips it through isEmpty).
            JsonField.Missing, JsonField.Null -> gen.writeNull()
            is JsonField.Known<*> -> writeKnown(value.value, gen, provider)
            is JsonField.Raw -> RawJsonCodec.write(value.json, gen)
        }
    }

    /** Missing is "empty", so `@JsonInclude(NON_EMPTY)` omits it even outside a bean property. */
    override fun isEmpty(
        provider: SerializerProvider?,
        value: JsonField<*>?,
    ): Boolean = value == null || value is JsonField.Missing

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

/** Encodes a [RawJson] tree verbatim. */
internal class RawJsonSerializer : StdSerializer<RawJson>(RawJson::class.java) {
    override fun serialize(
        value: RawJson,
        gen: JsonGenerator,
        provider: SerializerProvider,
    ) {
        RawJsonCodec.write(value, gen)
    }
}

/** Swaps every [JsonField]-typed bean property's writer for a [JsonFieldPropertyWriter]. */
internal class JsonFieldSerializerModifier : BeanSerializerModifier() {
    override fun changeProperties(
        config: SerializationConfig,
        beanDesc: BeanDescription,
        beanProperties: MutableList<BeanPropertyWriter>,
    ): MutableList<BeanPropertyWriter> {
        beanProperties.replaceAll { writer ->
            if (writer.type.isJsonField()) JsonFieldPropertyWriter(writer) else writer
        }
        return beanProperties
    }
}

/** Omits the property when its value is [JsonField.Missing]; otherwise writes it normally. */
internal class JsonFieldPropertyWriter : BeanPropertyWriter {
    constructor(base: BeanPropertyWriter) : super(base)

    private constructor(base: BeanPropertyWriter, name: PropertyName) : super(base, name)

    /** Keeps this writer (and so Missing omission) when Jackson renames, e.g. `@JsonUnwrapped(prefix)`. */
    override fun _new(newName: PropertyName): BeanPropertyWriter = JsonFieldPropertyWriter(this, newName)

    override fun serializeAsField(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        if (get(bean) !is JsonField.Missing) super.serializeAsField(bean, gen, prov)
    }

    override fun serializeAsElement(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        // An array-shaped bean cannot skip a slot, so Missing degrades to null there.
        if (get(bean) is JsonField.Missing) {
            prov.defaultSerializeNull(gen)
        } else {
            super.serializeAsElement(bean, gen, prov)
        }
    }
}

/** Streams [RawJson] to and from Jackson tokens, keeping every number's literal text. */
internal object RawJsonCodec {
    /** Reads the value at the parser's current token. Leaves [p] on the value's last token. */
    fun read(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): RawJson =
        when (val first = p.currentToken()) {
            JsonToken.START_OBJECT, JsonToken.START_ARRAY, JsonToken.FIELD_NAME, JsonToken.END_OBJECT ->
                readContainer(p, ctxt, first)
            else -> readScalar(p, ctxt)
        }

    /**
     * Copies the value at the parser's current token into a [TokenBuffer] so a later bind or [read]
     * sees exactly what was on the wire: integers as the native `Int`/`Long`/`BigInteger` a parser
     * reports (so a bind matches a plain property), negative zero and floats as their literal text (a
     * plain structure copy would drop the sign of `-0` and could force floats through `BigDecimal`).
     * Leaves [p] on the value's last token.
     */
    fun buffer(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): TokenBuffer {
        val buffer = ctxt.bufferForInputBuffering(p)
        var token: JsonToken? = p.currentToken()
        var depth = 0
        if (token == JsonToken.FIELD_NAME || token == JsonToken.END_OBJECT) {
            // The caller already consumed this object's START_OBJECT.
            buffer.writeStartObject()
            depth = 1
        }
        while (token != null) {
            when (token) {
                JsonToken.VALUE_NUMBER_INT -> bufferInteger(p, buffer)
                JsonToken.VALUE_NUMBER_FLOAT -> buffer.writeNumber(p.text, false)
                else -> buffer.copyCurrentEvent(p)
            }
            if (token.isStructStart) {
                depth++
            } else if (token.isStructEnd) {
                depth--
            }
            if (depth == 0) return buffer
            token = p.nextToken()
        }
        return ctxt.reportInputMismatch(RawJson::class.java, "Unexpected end of input inside a JSON value")
    }

    /**
     * Buffers the integer at [p] natively; only negative zero, which no native integer can hold, keeps
     * its text so a Raw rebuild re-emits `-0` (a bind of it sees `0`).
     */
    private fun bufferInteger(
        p: JsonParser,
        buffer: TokenBuffer,
    ) {
        val text = p.text
        if (isNegativeZero(text)) {
            buffer.writeNumber(text, true)
        } else if (!writeNativeInteger(text, buffer)) {
            buffer.copyCurrentEvent(p)
        }
    }

    private fun isNegativeZero(text: String): Boolean =
        text.length > 1 && text[0] == '-' && (1 until text.length).all { text[it] == '0' }

    /**
     * Writes the decimal integer [text] to [buffer] as the smallest of `Int`, `Long`, or `BigInteger`
     * that holds it, matching the number type Jackson's parser reports. Returns `false`, writing
     * nothing, when [text] is not a plain decimal integer.
     */
    private fun writeNativeInteger(
        text: String,
        buffer: TokenBuffer,
    ): Boolean {
        val asInt = text.toIntOrNull()
        val asLong = if (asInt == null) text.toLongOrNull() else null
        val asBig = if (asInt == null && asLong == null) text.toBigIntegerOrNull() else null
        when {
            asInt != null -> buffer.writeNumber(asInt)
            asLong != null -> buffer.writeNumber(asLong)
            asBig != null -> buffer.writeNumber(asBig)
            else -> return false
        }
        return true
    }

    /**
     * Writes [value] to [gen], numbers as their literal text. Recurses per nesting level; a decoded
     * tree's depth is bounded by the parser's nesting limit.
     */
    fun write(
        value: RawJson,
        gen: JsonGenerator,
    ) {
        when (value) {
            RawJson.Null -> gen.writeNull()
            is RawJson.Bool -> gen.writeBoolean(value.value)
            is RawJson.Str -> gen.writeString(value.value)
            is RawJson.Num -> writeNumber(value.literal, gen)
            is RawJson.Arr -> {
                gen.writeStartArray()
                value.elements.forEach { write(it, gen) }
                gen.writeEndArray()
            }
            is RawJson.Obj -> {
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
        if (!integral || !writeNativeInteger(literal, gen)) gen.writeNumber(literal, false)
    }

    /**
     * Assembles an object or array iteratively, so deep nesting cannot overflow the stack while
     * reading. ([write] and [RawJson]'s own `toString`/`equals`/`hashCode` recurse.)
     */
    private fun readContainer(
        p: JsonParser,
        ctxt: DeserializationContext,
        first: JsonToken,
    ): RawJson {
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
                    RawJson::class.java,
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
    ): RawJson =
        when (p.currentToken()) {
            JsonToken.VALUE_STRING -> RawJson.Str(p.text)
            JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> readNumber(p, ctxt)
            JsonToken.VALUE_TRUE -> RawJson.Bool.TRUE
            JsonToken.VALUE_FALSE -> RawJson.Bool.FALSE
            JsonToken.VALUE_NULL -> RawJson.Null
            JsonToken.VALUE_EMBEDDED_OBJECT -> readEmbedded(p, ctxt)
            else -> ctxt.reportInputMismatch(RawJson::class.java, "Cannot read a %s token as RawJson", p.currentToken())
        }

    /**
     * An embedded value only arises from a non-textual source such as `convertValue`'s token buffer. A
     * `byte[]` becomes its Base64 string, as it would be written to JSON; anything else has no JSON form.
     */
    private fun readEmbedded(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): RawJson =
        when (val embedded = p.embeddedObject) {
            is ByteArray -> RawJson.Str(ctxt.base64Variant.encode(embedded))
            else ->
                ctxt.reportInputMismatch(
                    RawJson::class.java,
                    "Cannot read an embedded %s as RawJson",
                    embedded?.javaClass?.name,
                )
        }

    private fun readNumber(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): RawJson {
        val literal = p.text
        return try {
            RawJson.Num.of(literal)
        } catch (_: IllegalArgumentException) {
            // Only reachable with a lenient JsonReadFeature (NaN, leading '+' or zeros, ...): RawJson
            // holds valid JSON only.
            ctxt.reportInputMismatch(RawJson::class.java, "Number '%s' is not a valid JSON number literal", literal)
        }
    }

    /** A container being assembled by [readContainer]; [name] is an object's pending member name. */
    private abstract class Frame {
        var name: String = ""

        abstract fun add(value: RawJson)

        abstract fun build(): RawJson
    }

    private class ObjFrame : Frame() {
        private val members = LinkedHashMap<String, RawJson>()

        override fun add(value: RawJson) {
            members[name] = value
        }

        override fun build(): RawJson = RawJson.Obj.of(members)
    }

    private class ArrFrame : Frame() {
        private val elements = ArrayList<RawJson>()

        override fun add(value: RawJson) {
            elements.add(value)
        }

        override fun build(): RawJson = RawJson.Arr.of(elements)
    }
}
