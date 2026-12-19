/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import java.util.Collections
import java.util.Objects

/**
 * Declarative ordering constraint for a hook or interceptor relative to handlers registered by
 * named plugins at the same [Position] and event (SD-37, SD-38).
 *
 * Constraints targeting a plugin id absent at that position and event are satisfied vacuously
 * and listed as unmatched by [HttpPipeline.describe].
 */
public class Order private constructor(
    internal val beforeIds: Set<String>,
    internal val afterIds: Set<String>,
) {
    /** Returns a new [Order] that also runs before every plugin id in [pluginIds]. */
    public fun andBefore(vararg pluginIds: String): Order =
        if (pluginIds.isEmpty()) {
            this
        } else {
            Order(mergeIds(beforeIds, pluginIds), afterIds)
        }

    /** Returns a new [Order] that also runs after every plugin id in [pluginIds]. */
    public fun andAfter(vararg pluginIds: String): Order =
        if (pluginIds.isEmpty()) {
            this
        } else {
            Order(beforeIds, mergeIds(afterIds, pluginIds))
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is Order) {
            return false
        }
        return beforeIds == other.beforeIds && afterIds == other.afterIds
    }

    override fun hashCode(): Int = Objects.hash(beforeIds, afterIds)

    override fun toString(): String = "Order(before=$beforeIds, after=$afterIds)"

    public companion object {
        /** No ordering constraints; placement follows entry order. */
        @JvmField
        public val NONE: Order = Order(emptySet(), emptySet())

        /** Returns an [Order] placing the handler before every plugin id in [pluginIds]. */
        @JvmStatic
        public fun before(vararg pluginIds: String): Order =
            if (pluginIds.isEmpty()) {
                NONE
            } else {
                Order(mergeIds(emptySet(), pluginIds), emptySet())
            }

        /** Returns an [Order] placing the handler after every plugin id in [pluginIds]. */
        @JvmStatic
        public fun after(vararg pluginIds: String): Order =
            if (pluginIds.isEmpty()) {
                NONE
            } else {
                Order(emptySet(), mergeIds(emptySet(), pluginIds))
            }

        private fun mergeIds(
            existing: Set<String>,
            added: Array<out String>,
        ): Set<String> {
            val result = LinkedHashSet<String>(existing.size + added.size)
            result.addAll(existing)
            for (id in added) {
                require(id.isNotBlank()) { "Plugin id in Order constraint must not be blank" }
                result.add(id)
            }
            return Collections.unmodifiableSet(result)
        }
    }
}
