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
import com.fasterxml.jackson.core.util.JsonParserDelegate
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
import java.math.BigInteger
import java.time.DateTimeException

/**
 * Jackson module wiring [JsonField] and [RawJson]. [JacksonObjectMappers.defaultObjectMapper] and
 * [JacksonSerde.from] register it.
 *
 * Decoding a `JsonField<T>`:
 *  - absent key → [JsonField.Missing]. A constructor/creator parameter declared non-null
 *    (`JsonField<T>`) gets Missing even with no default; one declared nullable (`JsonField<T>?`) with
 *    no default gets `null`, which writes back as `null`. A setter- or field-bound property keeps its
 *    declared default, so default it to Missing.
 *  - `null` → [JsonField.Null].
 *  - a value that binds to `T` → [JsonField.Known]. The value is buffered first, keeping every
 *    number's exact literal, so the bind sees the wire number (a `BigDecimal` binds exactly) with the
 *    same number types and values a plain property would: integers keep their native width (negative
 *    zero is integer zero) and a `Float` is parsed from the literal, not rounded through a `Double`.
 *  - a value that does not fit `T` (shape mismatch, unknown subtype or enum constant, numeric
 *    overflow, or a value-level failure such as an out-of-range `Instant`) → [JsonField.Raw] holding
 *    the exact wire value. A `Double` or `Float` element whose numeric literal overflows to infinity
 *    counts as not fitting (a lenient `NaN` or `Infinity` token binds as Known); overflow nested inside
 *    a Known container is not detected. A definition error in `T` itself ([InvalidDefinitionException])
 *    still fails. With `T` unconstrained (`Any`, `*`, or a raw type) there is nothing to bind to, so
 *    every non-null value is Raw (a Known written for such a field reads back as Raw).
 *
 * Encoding: Missing omits the property, Null writes `null`, Known writes the value with the
 * serializer for its declared element type (keeping polymorphic type ids and the property's
 * `@JsonFormat`), and Raw writes its tree verbatim. Where there is no property to omit (a top-level
 * value, an array element, an array-shaped bean slot, or a map value) Missing writes `null`;
 * `@JsonInclude(content = NON_EMPTY)` omits Missing map values instead.
 *
 * Polymorphic type ids come from the element type (`@JsonTypeInfo` on the class or its supertype).
 * `@JsonTypeInfo` on a `JsonField` or `RawJson` property itself, or default typing that reaches one, is
 * not supported: the read or write fails rather than guess where the type id belongs.
 *
 * [RawJson] is a first-class type as well: `RawJson` (or subtype) properties, `Map<String, RawJson>`,
 * and a `@JsonAnySetter` taking `(String, RawJson)` decode with exact number text, so a model can
 * capture and re-emit unknown members without Jackson types. A JSON `null` decodes to
 * [RawJson.Null] when the target admits it (a subtype target such as `RawJson.Obj` gets no value);
 * an absent creator parameter decodes to `null`. A `byte[]` reached through `convertValue` becomes
 * its Base64 [RawJson.Str], as it would on the wire.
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
        val bound = buffered.bindParser().use { bind(deserializer, it, ctxt) }
        return if (bound != null && !overflowed(bound, buffered)) {
            JsonField.Known(bound)
        } else {
            JsonField.Raw(buffered.rawParser().use { RawJsonCodec.read(it, ctxt) })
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
        buffered: BufferedValue,
    ): Boolean {
        val nonFinite = (bound is Double && !bound.isFinite()) || (bound is Float && !bound.isFinite())
        if (!nonFinite || buffered.firstToken?.isNumeric != true) return false
        return buffered.rawParser().use { parser -> parser.text.any { it.isDigit() } }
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
     * Copies the value at the parser's current token into a [BufferedValue] so a later bind or [read]
     * sees exactly what was on the wire. Leaves [p] on the value's last token.
     */
    fun buffer(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): BufferedValue {
        val buffered = BufferedValue(ctxt.bufferForInputBuffering(p))
        var token: JsonToken? = p.currentToken()
        var depth = 0
        if (token == JsonToken.FIELD_NAME || token == JsonToken.END_OBJECT) {
            // The caller already consumed this object's START_OBJECT.
            buffered.writeStartObject()
            depth = 1
        }
        while (token != null) {
            buffered.append(p)
            if (token.isStructStart) {
                depth++
            } else if (token.isStructEnd) {
                depth--
            }
            if (depth == 0) return buffered
            token = p.nextToken()
        }
        return ctxt.reportInputMismatch(RawJson::class.java, "Unexpected end of input inside a JSON value")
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
        if (integral) writeInteger(literal, gen) else gen.writeNumber(literal, false)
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

/**
 * A JSON value copied by [RawJsonCodec.buffer]. Its tokens hold every number the way a plain parser
 * reports it, so [bindParser] binds as a plain property would: integers as the native `Int`, `Long`,
 * or `BigInteger` (negative zero as `0`) and floats as their literal text (a structure copy could force
 * them through `BigDecimal`). [rawParser] replays the same tokens for a [RawJsonCodec.read] rebuild,
 * with the `-0` text of each negative-zero integer restored.
 */
internal class BufferedValue(
    private val tokens: TokenBuffer,
) {
    /** The number of integer tokens appended so far; a negative zero is keyed by its ordinal among them. */
    private var integerCount = 0

    /** The literal text of each negative-zero integer by ordinal, or `null` while there is none. */
    private var negativeZeros: MutableMap<Int, String>? = null

    private var hasFloats = false

    /** The value's first token. */
    val firstToken: JsonToken?
        get() = tokens.firstToken()

    /** Opens an object whose `START_OBJECT` the caller already consumed. */
    fun writeStartObject() {
        tokens.writeStartObject()
    }

    /** Appends the token at [p]. */
    fun append(p: JsonParser) {
        when (p.currentToken()) {
            JsonToken.VALUE_NUMBER_INT -> appendInteger(p)
            JsonToken.VALUE_NUMBER_FLOAT -> {
                tokens.writeNumber(p.text, false)
                hasFloats = true
            }
            else -> tokens.copyCurrentEvent(p)
        }
    }

    private fun appendInteger(p: JsonParser) {
        when (p.numberType) {
            JsonParser.NumberType.INT -> {
                val value = p.intValue
                // No native integer holds negative zero: the bind sees 0, as from a plain parser, and
                // the text is kept for a Raw rebuild. Only a zero needs its text read.
                if (value == 0) {
                    val text = p.text
                    if (text.startsWith('-')) {
                        val texts = negativeZeros ?: HashMap<Int, String>().also { negativeZeros = it }
                        texts[integerCount] = text
                    }
                }
                tokens.writeNumber(value)
            }
            JsonParser.NumberType.LONG -> tokens.writeNumber(p.longValue)
            else -> tokens.writeNumber(p.bigIntegerValue)
        }
        integerCount++
    }

    /** A parser on the value for a bind attempt, positioned on its first token. */
    fun bindParser(): JsonParser {
        val parser = tokens.asParserOnFirstToken()
        return if (hasFloats) FloatTextParser(parser) else parser
    }

    /** A parser on the value for a Raw rebuild, positioned on its first token. */
    fun rawParser(): JsonParser {
        val parser = tokens.asParserOnFirstToken()
        val texts = negativeZeros
        return if (texts == null) parser else NegativeZeroParser(parser, texts)
    }
}

/**
 * Reads a buffered float the way a plain parser does. [TokenBuffer] would read a `float` held as text
 * as `(float) parseDouble(text)`, rounding twice (once to `double`, once to `float`); parsing the text
 * as a `float` rounds once, so a `Float` bind gets the same value as a plain `Float` property.
 */
private class FloatTextParser(
    parser: JsonParser,
) : JsonParserDelegate(parser) {
    override fun getFloatValue(): Float =
        if (hasToken(JsonToken.VALUE_NUMBER_FLOAT)) text.toFloat() else super.getFloatValue()
}

/**
 * Replays a buffered value for a Raw rebuild, giving back the literal text of each negative-zero
 * integer, which the buffer holds as `0`. [texts] is keyed by the integer's ordinal among the
 * value's integer tokens.
 */
private class NegativeZeroParser(
    parser: JsonParser,
    private val texts: Map<Int, String>,
) : JsonParserDelegate(parser) {
    /** The ordinal of the current or last-seen integer token; -1 before the first. */
    private var ordinal = if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) 0 else -1

    override fun nextToken(): JsonToken? {
        val token = super.nextToken()
        if (token == JsonToken.VALUE_NUMBER_INT) ordinal++
        return token
    }

    override fun getText(): String? =
        if (hasToken(JsonToken.VALUE_NUMBER_INT)) texts[ordinal] ?: super.getText() else super.getText()
}
