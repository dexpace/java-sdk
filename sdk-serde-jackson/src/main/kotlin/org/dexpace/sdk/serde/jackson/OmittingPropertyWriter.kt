/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.PropertyName
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter

/**
 * Leaves a property out while its value is an instance of [omitted], the state of a `Tristate` or a
 * `JsonField` that means "no key on the wire"; otherwise writes it normally. The value is read once here to
 * test for that state and again by the base writer, so a computed getter runs twice for a value that is
 * written. Reusing the base writer keeps all of Jackson's own handling (inclusion rules, null serializers,
 * type ids, self-reference checks) rather than re-implementing it for a single read.
 */
internal class OmittingPropertyWriter private constructor(
    base: BeanPropertyWriter,
    name: PropertyName,
    private val omitted: Class<*>,
) : BeanPropertyWriter(base, name) {
    constructor(base: BeanPropertyWriter, omitted: Class<*>) : this(base, base.fullName, omitted)

    /** Keeps this writer (and so the omission) when Jackson renames, e.g. `@JsonUnwrapped(prefix)`. */
    override fun _new(newName: PropertyName): BeanPropertyWriter = OmittingPropertyWriter(this, newName, omitted)

    override fun serializeAsField(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        if (!omitted.isInstance(get(bean))) super.serializeAsField(bean, gen, prov)
    }

    override fun serializeAsElement(
        bean: Any,
        gen: JsonGenerator,
        prov: SerializerProvider,
    ) {
        // An array-shaped bean cannot skip a slot, so the omitted state degrades to null there.
        if (omitted.isInstance(get(bean))) {
            prov.defaultSerializeNull(gen)
        } else {
            super.serializeAsElement(bean, gen, prov)
        }
    }
}
