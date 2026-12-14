/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JsonField} and {@link RawJson} the way Java callers and generated Java code use
 * them: every factory yields a correctly parameterized {@code JsonField<T>} with no raw type or
 * unchecked cast, the {@code @JvmStatic} / {@code @JvmField} members resolve as statics, and Java
 * callers cannot break a tree's immutability or validity.
 */
final class JsonFieldJavaTest {

    /**
     * javac accepts a raw {@code JsonField} (what Kotlin emits for {@code JsonField<Nothing>}) in a
     * typed assignment with only an unchecked note, so the assignments below cannot catch a factory
     * regressing to a raw return type. The generic signature can.
     */
    @Test
    void factoriesDeclareAGenericReturnType() throws NoSuchMethodException {
        Method[] factories = {
            JsonField.class.getMethod("missing"),
            JsonField.class.getMethod("nullValue"),
            JsonField.class.getMethod("known", Object.class),
            JsonField.class.getMethod("raw", RawJson.class),
            JsonField.class.getMethod("ofNullable", Object.class),
            JsonField.class.getMethod("fromTristate", Tristate.class),
        };
        for (Method factory : factories) {
            Type returnType = factory.getGenericReturnType();
            ParameterizedType parameterized =
                    assertInstanceOf(ParameterizedType.class, returnType, factory.getName() + " returns " + returnType);
            assertEquals(JsonField.class, parameterized.getRawType(), factory.getName());
            Type[] arguments = parameterized.getActualTypeArguments();
            assertEquals(1, arguments.length, factory.getName());
            assertInstanceOf(TypeVariable.class, arguments[0], factory.getName() + " returns " + returnType);
        }
    }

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
    void foldSelectsTheBranchForEachState() {
        List<JsonField<Integer>> states = Arrays.asList(
                JsonField.missing(), JsonField.nullValue(), JsonField.known(7), JsonField.raw(RawJson.Num.of("1.10")));
        List<String> folded = new ArrayList<>();
        for (JsonField<Integer> state : states) {
            folded.add(state.fold(() -> "missing", () -> "null", value -> "known " + (value + 1), raw -> "raw " + raw));
        }
        assertEquals(Arrays.asList("missing", "null", "known 8", "raw 1.10"), folded);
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

    @Test
    void numOfABigDecimalSubclassValidatesItsRendering() {
        // BigDecimal is not final, so its toString cannot be trusted to be a JSON number.
        BigDecimal notANumber =
                new BigDecimal("1") {
                    @Override
                    public String toString() {
                        return "NaN";
                    }
                };
        assertThrows(IllegalArgumentException.class, () -> RawJson.Num.of(notANumber));
    }

    @Test
    void rawJsonContainersRejectJavaNulls() {
        Map<String, RawJson> nullMember = new LinkedHashMap<>();
        nullMember.put("a", RawJson.Num.of(1));
        nullMember.put("b", null);
        IllegalArgumentException memberError =
                assertThrows(IllegalArgumentException.class, () -> RawJson.Obj.of(nullMember));
        assertTrue(memberError.getMessage().contains("\"b\""), memberError.getMessage());

        Map<String, RawJson> nullName = new HashMap<>();
        nullName.put(null, RawJson.Null.INSTANCE);
        assertThrows(IllegalArgumentException.class, () -> RawJson.Obj.of(nullName));

        IllegalArgumentException elementError = assertThrows(
                IllegalArgumentException.class, () -> RawJson.Arr.of(Arrays.asList(RawJson.Num.of(1), null)));
        assertTrue(elementError.getMessage().contains("element 1"), elementError.getMessage());
        assertThrows(
                IllegalArgumentException.class, () -> RawJson.Arr.of(Collections.<RawJson>singletonList(null)));
    }

    @Test
    void rawJsonContainersAreUnmodifiableFromJava() {
        Map<String, RawJson> one = Collections.singletonMap("a", RawJson.Num.of(1));
        Map<String, RawJson> two = new LinkedHashMap<>(one);
        two.put("b", RawJson.Num.of(2));
        for (Map<String, RawJson> members : Arrays.asList(one, two)) {
            Map<String, RawJson> view = RawJson.Obj.of(members).getMembers();
            assertThrows(UnsupportedOperationException.class, () -> view.put("c", RawJson.Null.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.remove("a"));
            assertThrows(UnsupportedOperationException.class, view::clear);
        }

        for (List<RawJson> elements : Arrays.asList(
                Collections.<RawJson>singletonList(RawJson.Num.of(1)),
                Arrays.<RawJson>asList(RawJson.Num.of(1), RawJson.Num.of(2)))) {
            List<RawJson> view = RawJson.Arr.of(elements).getElements();
            assertThrows(UnsupportedOperationException.class, () -> view.set(0, RawJson.Null.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.add(RawJson.Null.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.remove(0));
        }
    }
}
