/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.util.Collections

/**
 * Returns an unmodifiable defensive copy of [source] preserving iteration order.
 *
 * Uses [emptyList] for 0 elements, [Collections.singletonList] for 1 element, and an unmodifiable
 * wrapper over a fresh [ArrayList] for 2 or more elements.
 */
@JvmSynthetic
internal fun <T> immutableList(source: Collection<T>): List<T> =
    when (source.size) {
        0 -> emptyList()
        1 -> Collections.singletonList(source.first())
        else -> Collections.unmodifiableList(ArrayList(source))
    }

/**
 * Returns an unmodifiable defensive copy of [source] preserving entry order.
 *
 * Uses [emptyMap] for 0 entries, [Collections.singletonMap] for 1 entry, and an unmodifiable
 * wrapper over a fresh [LinkedHashMap] for 2 or more entries.
 */
@JvmSynthetic
internal fun <K, V> immutableMap(source: Map<K, V>): Map<K, V> =
    when (source.size) {
        0 -> emptyMap()
        1 -> {
            val entry = source.entries.first()
            Collections.singletonMap(entry.key, entry.value)
        }
        else -> Collections.unmodifiableMap(LinkedHashMap(source))
    }

/**
 * Returns an unmodifiable defensive copy of [source] preserving iteration order.
 *
 * Uses [emptySet] for 0 elements, [Collections.singleton] for 1 element, and an unmodifiable
 * wrapper over a fresh [LinkedHashSet] for 2 or more elements.
 */
@JvmSynthetic
internal fun <T> immutableSet(source: Collection<T>): Set<T> =
    when (source.size) {
        0 -> emptySet()
        1 -> Collections.singleton(source.first())
        else -> Collections.unmodifiableSet(LinkedHashSet(source))
    }

/**
 * Returns an unmodifiable map with the same keys and entry order as [source] and each value
 * transformed by [transform], avoiding an intermediate copy for 0- and 1-entry maps.
 */
@JvmSynthetic
internal inline fun <K, V, R> immutableMapValues(
    source: Map<K, V>,
    transform: (V) -> R,
): Map<K, R> =
    when (source.size) {
        0 -> emptyMap()
        1 -> {
            val entry = source.entries.first()
            Collections.singletonMap(entry.key, transform(entry.value))
        }
        else -> {
            val copy = LinkedHashMap<K, R>(source.size)
            source.forEach { (key, value) ->
                copy[key] = transform(value)
            }
            Collections.unmodifiableMap(copy)
        }
    }
