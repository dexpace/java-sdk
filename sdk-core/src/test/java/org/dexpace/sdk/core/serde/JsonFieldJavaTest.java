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
 * Exercises {@link JsonField} and {@link JsonValue} the way Java callers and generated Java code use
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
            JsonField.class.getMethod("absent"),
            JsonField.class.getMethod("nullValue"),
            JsonField.class.getMethod("known", Object.class),
            JsonField.class.getMethod("raw", JsonValue.class),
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
        JsonField<String> missing = JsonField.absent();
        JsonField<String> explicitNull = JsonField.nullValue();
        JsonField<String> known = JsonField.known("v");
        JsonField<String> raw = JsonField.raw(JsonValue.JsonNumber.of("1.10"));
        JsonField<String> fromTristate = JsonField.fromTristate(Tristate.present("v"));
        JsonField<String> ofNullable = JsonField.ofNullable(null);

        assertSame(JsonField.Absent.INSTANCE, missing);
        assertSame(JsonField.Null.INSTANCE, explicitNull);
        assertEquals("v", known.getOrNull());
        assertTrue(raw.isRaw());
        assertEquals(new JsonField.Raw(JsonValue.JsonNumber.of("1.10")), raw);
        assertEquals(known, fromTristate);
        assertSame(JsonField.Null.INSTANCE, ofNullable);
    }

    @Test
    void foldSelectsTheBranchForEachState() {
        List<JsonField<Integer>> states = Arrays.asList(
                JsonField.absent(), JsonField.nullValue(), JsonField.known(7), JsonField.raw(JsonValue.JsonNumber.of("1.10")));
        List<String> folded = new ArrayList<>();
        for (JsonField<Integer> state : states) {
            folded.add(state.fold(() -> "missing", () -> "null", value -> "known " + (value + 1), raw -> "raw " + raw));
        }
        assertEquals(Arrays.asList("missing", "null", "known 8", "raw 1.10"), folded);
    }

    @Test
    void jsonValueTreeIsBuildableFromJava() {
        Map<String, JsonValue> members = new LinkedHashMap<>();
        members.put("id", JsonValue.JsonNumber.of(9007199254740993L));
        members.put("price", JsonValue.JsonNumber.of(new BigDecimal("19.990")));
        members.put("tags", JsonValue.JsonArray.of(Arrays.asList(new JsonValue.JsonString("a"), JsonValue.JsonBoolean.TRUE)));
        members.put("note", JsonValue.JsonNull.INSTANCE);
        JsonValue.JsonObject obj = JsonValue.JsonObject.of(members);

        assertEquals(4, obj.getSize());
        assertEquals("{\"id\":9007199254740993,\"price\":19.990,\"tags\":[\"a\",true],\"note\":null}", obj.toString());
        assertSame(JsonValue.JsonObject.EMPTY, JsonValue.JsonObject.of(new LinkedHashMap<>()));
        assertSame(JsonValue.JsonBoolean.FALSE, JsonValue.JsonBoolean.of(false));
        assertThrows(IllegalArgumentException.class, () -> JsonValue.JsonNumber.of("NaN"));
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
        assertThrows(IllegalArgumentException.class, () -> JsonValue.JsonNumber.of(notANumber));
    }

    @Test
    void jsonValueContainersRejectJavaNulls() {
        Map<String, JsonValue> nullMember = new LinkedHashMap<>();
        nullMember.put("a", JsonValue.JsonNumber.of(1));
        nullMember.put("b", null);
        IllegalArgumentException memberError =
                assertThrows(IllegalArgumentException.class, () -> JsonValue.JsonObject.of(nullMember));
        assertTrue(memberError.getMessage().contains("\"b\""), memberError.getMessage());

        Map<String, JsonValue> nullName = new HashMap<>();
        nullName.put(null, JsonValue.JsonNull.INSTANCE);
        assertThrows(IllegalArgumentException.class, () -> JsonValue.JsonObject.of(nullName));

        IllegalArgumentException elementError = assertThrows(
                IllegalArgumentException.class, () -> JsonValue.JsonArray.of(Arrays.asList(JsonValue.JsonNumber.of(1), null)));
        assertTrue(elementError.getMessage().contains("element 1"), elementError.getMessage());
        assertThrows(
                IllegalArgumentException.class, () -> JsonValue.JsonArray.of(Collections.<JsonValue>singletonList(null)));
    }

    @Test
    void jsonValueContainersAreUnmodifiableFromJava() {
        Map<String, JsonValue> one = Collections.singletonMap("a", JsonValue.JsonNumber.of(1));
        Map<String, JsonValue> two = new LinkedHashMap<>(one);
        two.put("b", JsonValue.JsonNumber.of(2));
        for (Map<String, JsonValue> members : Arrays.asList(one, two)) {
            Map<String, JsonValue> view = JsonValue.JsonObject.of(members).getMembers();
            assertThrows(UnsupportedOperationException.class, () -> view.put("c", JsonValue.JsonNull.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.remove("a"));
            assertThrows(UnsupportedOperationException.class, view::clear);
        }

        for (List<JsonValue> elements : Arrays.asList(
                Collections.<JsonValue>singletonList(JsonValue.JsonNumber.of(1)),
                Arrays.<JsonValue>asList(JsonValue.JsonNumber.of(1), JsonValue.JsonNumber.of(2)))) {
            List<JsonValue> view = JsonValue.JsonArray.of(elements).getElements();
            assertThrows(UnsupportedOperationException.class, () -> view.set(0, JsonValue.JsonNull.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.add(JsonValue.JsonNull.INSTANCE));
            assertThrows(UnsupportedOperationException.class, () -> view.remove(0));
        }
    }
}
