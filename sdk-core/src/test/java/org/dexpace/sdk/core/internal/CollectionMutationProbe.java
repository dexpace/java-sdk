/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal;

import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Raw Java mutation probes for {@link CollectionAccessorsTest}.
 *
 * <p>Kotlin's {@code as MutableList}/{@code MutableSet}/{@code MutableMap} casts run
 * {@code TypeIntrinsics}, which throw {@code ClassCastException} on Kotlin's own {@code Empty*}
 * singletons before any mutation method executes. Invoking the {@code java.util.*} mutators from
 * Java exercises the exact attack path available to Java consumers.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
final class CollectionMutationProbe {
    private CollectionMutationProbe() {}

    static void add(Collection collection, Object value) {
        collection.add(value);
    }

    static void set(List list, int index, Object value) {
        list.set(index, value);
    }

    static void removeAt(List list, int index) {
        list.remove(index);
    }

    static void remove(Collection collection, Object value) {
        collection.remove(value);
    }

    static void clear(Collection collection) {
        collection.clear();
    }

    static void removeFirstViaIterator(Collection collection) {
        Iterator it = collection.iterator();
        it.next();
        it.remove();
    }

    static void put(Map map, Object key, Object value) {
        map.put(key, value);
    }

    static void removeKey(Map map, Object key) {
        map.remove(key);
    }

    static void clearMap(Map map) {
        map.clear();
    }

    static void clearKeys(Map map) {
        map.keySet().clear();
    }

    static void clearValues(Map map) {
        map.values().clear();
    }

    static void setEntryValue(Map.Entry entry, Object value) {
        entry.setValue(value);
    }
}
