/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.testing.recordingEventSink

/** Returns an [EventSink] that observes only [CoreEvents.SECRET_STRIPPED] and adds each payload to [out]. */
internal fun secretStrippedSink(out: MutableList<SecretStripped>): EventSink =
    recordingEventSink(CoreEvents.SECRET_STRIPPED, out)
