/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson;

import java.util.Arrays;

import org.dexpace.sdk.core.serde.DeserializationException;
import org.dexpace.sdk.core.serde.OpenEnum;
import org.dexpace.sdk.core.serde.Serde;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Declares and consumes an {@link OpenEnum} the way a Java caller would: a Java subclass with a
 * static {@code of(String)} factory, a {@code switch} over its value enum, and a round-trip through
 * the SDK's Jackson serde.
 */
final class OpenEnumJavaTest {

    /** A Java-declared open enum. */
    public static final class Color extends OpenEnum<Color.Known, Color.Value> {
        public enum Known {
            RED("red"),
            GREEN("green");

            private final String wireValue;

            Known(String wireValue) {
                this.wireValue = wireValue;
            }
        }

        public enum Value { RED, GREEN, UNKNOWN }

        // Declared before the constants, which need it during class initialization.
        private static final Descriptor<Known, Value> DESCRIPTOR = new Descriptor<>(
                Arrays.asList(Known.values()), Arrays.asList(Value.values()), Value.UNKNOWN, known -> known.wireValue);

        public static final Color RED = new Color("red");
        public static final Color GREEN = new Color("green");

        private Color(String rawValue) {
            super(rawValue, DESCRIPTOR);
        }

        public static Color of(String rawValue) {
            return new Color(rawValue);
        }
    }

    /** A plain Java bean carrying an open-enum field. */
    public static final class Swatch {
        public String name;
        public Color color;
    }

    private final Serde serde = JacksonSerde.withDefaults();

    private static String describe(Color color) {
        switch (color.value()) {
            case RED:
                return "warm";
            case GREEN:
                return "cool";
            case UNKNOWN:
                return "unrecognised " + color.getRawValue();
            default:
                throw new AssertionError(color.value());
        }
    }

    @Test
    void knownValueRoundTripsAndClassifies() {
        assertEquals("\"red\"", serde.getSerializer().serialize(Color.RED));

        Color decoded = serde.getDeserializer().deserialize("\"green\"", Color.class);
        assertEquals(Color.GREEN, decoded);
        assertSame(Color.Known.GREEN, decoded.known());
        assertFalse(decoded.isUnknown());
        assertEquals("cool", describe(decoded));
    }

    @Test
    void unknownValueRoundTripsWithoutThrowing() {
        Color decoded = serde.getDeserializer().deserialize("\"teal\"", Color.class);

        assertTrue(decoded.isUnknown());
        assertSame(Color.Value.UNKNOWN, decoded.value());
        assertNull(decoded.knownOrNull());
        assertThrows(IllegalStateException.class, decoded::known);
        assertEquals("unrecognised teal", describe(decoded));
        assertEquals("\"teal\"", serde.getSerializer().serialize(decoded));
    }

    @Test
    void openEnumRoundTripsAsABeanField() {
        Swatch swatch = new Swatch();
        swatch.name = "sky";
        swatch.color = Color.of("teal");

        String json = serde.getSerializer().serialize(swatch);
        assertEquals("{\"name\":\"sky\",\"color\":\"teal\"}", json);

        Swatch decoded = serde.getDeserializer().deserialize(json, Swatch.class);
        assertEquals("sky", decoded.name);
        assertEquals(Color.of("teal"), decoded.color);
    }

    @Test
    void descriptorRejectsANullWireValue() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> new OpenEnum.Descriptor<Color.Known, Color.Value>(
                        Arrays.asList(Color.Known.values()),
                        Arrays.asList(Color.Value.values()),
                        Color.Value.UNKNOWN,
                        known -> null));

        assertTrue(failure.getMessage().contains("RED"), failure.getMessage());
    }

    @Test
    void nonStringFieldIsRejected() {
        assertThrows(
                DeserializationException.class,
                () -> serde.getDeserializer().deserialize("{\"name\":\"sky\",\"color\":7}", Swatch.class));
    }
}
