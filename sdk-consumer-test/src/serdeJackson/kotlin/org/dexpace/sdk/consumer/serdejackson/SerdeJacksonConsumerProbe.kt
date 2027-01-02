/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.serdejackson

import com.fasterxml.jackson.databind.ObjectMapper
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.serde.jackson.JacksonObjectMappers
import org.dexpace.sdk.serde.jackson.JacksonSerde

/** Consumer compile probe for `:sdk-serde-jackson` (`api(sdk-core)`, `api(jackson-databind)`). */
public object SerdeJacksonConsumerProbe {
    public fun compileCheck(): Serde {
        val mapper: ObjectMapper = JacksonObjectMappers.createDefault()
        return JacksonSerde.create(mapper)
    }
}
