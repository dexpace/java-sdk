/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import java.util.Locale

internal fun HttpPipeline.Builder.withSlot(
    kind: SlotKind,
    stage: SlotStage,
): HttpPipeline.Builder =
    install(
        object : HttpPlugin {
            override val id: String = "test.slot.${kind.name.lowercase(Locale.ROOT)}"

            override fun install(builder: HttpPipeline.Builder) {
                builder.configureSlot(kind, stage)
            }
        },
    )

internal fun HttpPipeline.Builder.withCallSpan(lifecycle: CallSpanLifecycle): HttpPipeline.Builder =
    install(
        object : HttpPlugin {
            override val id: String = "test.call-span"

            override fun install(builder: HttpPipeline.Builder) {
                builder.configureCallSpan(lifecycle)
            }
        },
    )

internal fun HttpPipeline.Builder.withEventRedaction(
    allowedHeaderLowerNames: Set<String>,
    allowedQueryParamLowerNames: Set<String>,
): HttpPipeline.Builder =
    install(
        object : HttpPlugin {
            override val id: String = "test.event-redaction"

            override fun install(builder: HttpPipeline.Builder) {
                builder.configureEventRedaction(allowedHeaderLowerNames, allowedQueryParamLowerNames)
            }
        },
    )
