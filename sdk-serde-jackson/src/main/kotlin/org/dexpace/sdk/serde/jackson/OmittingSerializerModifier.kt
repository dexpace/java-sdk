/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.BeanDescription
import com.fasterxml.jackson.databind.SerializationConfig
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier

/**
 * Swaps the writer of every bean property declared as a [wrapper] (`Tristate` or `JsonField`) for an
 * [OmittingPropertyWriter], which leaves the property out while its value is an [omitted].
 *
 * A [wrapper] property marked `@JsonUnwrapped` fails the write as a definition error;
 * [UnwrappedRejectingModifier] is the same check for reads.
 */
internal class OmittingSerializerModifier(
    private val wrapper: Class<*>,
    private val omitted: Class<*>,
) : BeanSerializerModifier() {
    override fun changeProperties(
        config: SerializationConfig,
        beanDesc: BeanDescription,
        beanProperties: MutableList<BeanPropertyWriter>,
    ): MutableList<BeanPropertyWriter> {
        beanProperties.replaceAll { writer ->
            when {
                !writer.type.isTypeOrSubTypeOf(wrapper) -> writer
                // Left alone, the copied writer would drop the unwrapping and write the value nested.
                writer.isUnwrapping ->
                    throw InvalidDefinitionException.from(
                        null as JsonGenerator?,
                        unwrappedMessage(wrapper, writer.name),
                        beanDesc,
                        null,
                    )
                else -> OmittingPropertyWriter(writer, omitted)
            }
        }
        return beanProperties
    }
}

/** Why `@JsonUnwrapped` on the [wrapper] property [name] is rejected. */
@JvmSynthetic
internal fun unwrappedMessage(
    wrapper: Class<*>,
    name: String,
): String =
    "Cannot unwrap ${wrapper.simpleName} property \"$name\": `@JsonUnwrapped` is not supported on a " +
        "${wrapper.simpleName} (a null or scalar value has no members to flatten)"
