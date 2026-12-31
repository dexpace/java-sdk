/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson.hidden;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.dexpace.sdk.core.serde.DeserializationException;
import org.dexpace.sdk.core.serde.OpenEnum;
import org.dexpace.sdk.core.serde.Serde;
import org.dexpace.sdk.core.serde.Serdes;
import org.dexpace.sdk.core.serde.TypeRef;
import org.dexpace.sdk.serde.jackson.JacksonSerde;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Decodes an {@link OpenEnum} whose class is package-private and lives outside the codec's package.
 * Its {@code of(String)} is public, but the declaring class is not, so the codec can only invoke it
 * by overriding access checks, under the same policy Jackson applies to its own creator methods.
 */
final class PackagePrivateOpenEnumTest {

    /** Package-private, so a reflective call from another package needs an access override. */
    static final class Hue extends OpenEnum<Hue.Known, Hue.Value> {
        enum Known { WARM, COOL }

        enum Value { WARM, COOL, UNKNOWN }

        private static final Descriptor<Known, Value> DESCRIPTOR = new Descriptor<>(
                Arrays.asList(Known.values()),
                Arrays.asList(Value.values()),
                Value.UNKNOWN,
                known -> known.name().toLowerCase(Locale.ROOT));

        private Hue(String rawValue) {
            super(rawValue, DESCRIPTOR);
        }

        public static Hue of(String rawValue) {
            return new Hue(rawValue);
        }
    }

    private static final TypeRef<Hue> HUE_TYPE = TypeRef.of(Hue.class);

    @Test
    void decodesThroughAnAccessOverrideByDefault() {
        Serde serde = JacksonSerde.withDefaults();

        Hue known = Serdes.decode(serde, "\"warm\"".getBytes(StandardCharsets.UTF_8), HUE_TYPE);
        assertSame(Hue.Known.WARM, known.known());

        Hue unknown = Serdes.decode(serde, "\"teal\"".getBytes(StandardCharsets.UTF_8), HUE_TYPE);
        assertTrue(unknown.isUnknown());
        assertEquals("\"teal\"", new String(Serdes.encodeToBytes(serde, unknown, HUE_TYPE), StandardCharsets.UTF_8));
    }

    @Test
    void failsAsADeserializationExceptionWhenAccessOverridesAreDisabled() {
        Serde serde = JacksonSerde.create(
                JsonMapper.builder().disable(MapperFeature.CAN_OVERRIDE_ACCESS_MODIFIERS).build());

        DeserializationException failure = assertThrows(
                DeserializationException.class,
                () -> Serdes.decode(serde, "\"warm\"".getBytes(StandardCharsets.UTF_8), HUE_TYPE));

        assertTrue(failure.getMessage().contains(Hue.class.getName()), failure.getMessage());
    }
}
