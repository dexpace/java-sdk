/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.BeanDescription
import com.fasterxml.jackson.databind.DeserializationConfig
import com.fasterxml.jackson.databind.deser.BeanDeserializerModifier
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition

/**
 * Fails the read of a bean as a definition error when one of its properties is itself a [wrapper] (`Tristate`
 * or `JsonField`) marked `@JsonUnwrapped`. Left alone, Jackson would read one bound by a setter or a field as
 * an ordinary property, so a flattened document would read as a missing key. A container property holding
 * wrappers, or a wrapper inside a bean that is unwrapped, is accepted.
 *
 * The check is a modifier because one in the wrapper's own deserializer would miss a property that names
 * another deserializer by `@JsonDeserialize`.
 */
internal class UnwrappedRejectingModifier(
    private val wrapper: Class<*>,
) : BeanDeserializerModifier() {
    override fun updateProperties(
        config: DeserializationConfig,
        beanDesc: BeanDescription,
        propDefs: List<BeanPropertyDefinition>,
    ): List<BeanPropertyDefinition> {
        propDefs.firstOrNull { isUnwrappedWrapper(it, config) }?.let { property ->
            throw InvalidDefinitionException.from(
                null as JsonParser?,
                unwrappedMessage(wrapper, property.name),
                beanDesc,
                property,
            )
        }
        return propDefs
    }

    /** A property only ever written (a getter with nothing to bind) has no mutator, and reads nothing. */
    private fun isUnwrappedWrapper(
        property: BeanPropertyDefinition,
        config: DeserializationConfig,
    ): Boolean {
        val mutator = property.mutator ?: return false
        return property.primaryType.isTypeOrSubTypeOf(wrapper) &&
            config.annotationIntrospector.findUnwrappingNameTransformer(mutator) != null
    }
}
