/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JsonField} and {@link RawJson} the way Java callers and generated Java code use
 * them: every factory yields a correctly parameterized {@code JsonField<T>} with no raw type or
 * unchecked cast, and the {@code @JvmStatic} / {@code @JvmField} members resolve as statics.
 */
final class JsonFieldJavaTest {

    @Test
    void factoriesAreTypedForJavaCallers() {
        JsonField<String> missing = JsonField.missing();
        JsonField<String> explicitNull = JsonField.nullValue();
        JsonField<String> known = JsonField.known("v");
        JsonField<String> raw = JsonField.raw(RawJson.Num.of("1.10"));
        JsonField<String> fromTristate = JsonField.fromTristate(Tristate.present("v"));
        JsonField<String> ofNullable = JsonField.ofNullable(null);

        assertSame(JsonField.Missing.INSTANCE, missing);
        assertSame(JsonField.Null.INSTANCE, explicitNull);
        assertEquals("v", known.getOrNull());
        assertTrue(raw.isRaw());
        assertEquals(new JsonField.Raw(RawJson.Num.of("1.10")), raw);
        assertEquals(known, fromTristate);
        assertSame(JsonField.Null.INSTANCE, ofNullable);
    }

    @Test
    void rawJsonTreeIsBuildableFromJava() {
        Map<String, RawJson> members = new LinkedHashMap<>();
        members.put("id", RawJson.Num.of(9007199254740993L));
        members.put("price", RawJson.Num.of(new BigDecimal("19.990")));
        members.put("tags", RawJson.Arr.of(Arrays.asList(new RawJson.Str("a"), RawJson.Bool.TRUE)));
        members.put("note", RawJson.Null.INSTANCE);
        RawJson.Obj obj = RawJson.Obj.of(members);

        assertEquals(4, obj.getSize());
        assertEquals("{\"id\":9007199254740993,\"price\":19.990,\"tags\":[\"a\",true],\"note\":null}", obj.toString());
        assertSame(RawJson.Obj.EMPTY, RawJson.Obj.of(new LinkedHashMap<>()));
        assertSame(RawJson.Bool.FALSE, RawJson.Bool.of(false));
        assertThrows(IllegalArgumentException.class, () -> RawJson.Num.of("NaN"));
    }
}
