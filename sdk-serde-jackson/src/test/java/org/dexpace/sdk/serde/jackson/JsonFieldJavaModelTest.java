/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.dexpace.sdk.core.serde.JsonField;
import org.dexpace.sdk.core.serde.JsonValue;
import org.dexpace.sdk.core.serde.Serde;
import org.dexpace.sdk.core.serde.Serdes;
import org.dexpace.sdk.core.serde.TypeRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A hand-written Java model using {@link JsonField} and {@link JsonValue} the way generated Java code
 * would: creator-bound fields, unknown members captured through an any-setter, and no Jackson type in
 * the model's own field types.
 */
final class JsonFieldJavaModelTest {

    /** A Java model bound through a {@code @JsonCreator}, with unknown members captured as JsonValue. */
    static final class Account {
        private final JsonField<String> name;
        private final JsonField<Integer> limit;
        private final JsonValue metadata;
        private final Map<String, JsonValue> additionalProperties = new LinkedHashMap<>();

        @JsonCreator
        Account(
                @JsonProperty("name") JsonField<String> name,
                @JsonProperty("limit") JsonField<Integer> limit,
                @JsonProperty("metadata") JsonValue metadata) {
            this.name = name;
            this.limit = limit;
            this.metadata = metadata;
        }

        @JsonProperty("name")
        JsonField<String> name() {
            return name;
        }

        @JsonProperty("limit")
        JsonField<Integer> limit() {
            return limit;
        }

        @JsonProperty("metadata")
        JsonValue metadata() {
            return metadata;
        }

        @JsonAnySetter
        void putAdditionalProperty(String key, JsonValue value) {
            additionalProperties.put(key, value);
        }

        @JsonAnyGetter
        Map<String, JsonValue> additionalProperties() {
            return additionalProperties;
        }
    }

    /** Bound through a Java setter that fails with an {@link AssertionError}, which Jackson wraps. */
    static final class AssertingSetter {
        void setMax(int max) {
            throw new AssertionError("setter rejected " + max);
        }
    }

    /** Bound through a Java {@code @JsonCreator} that fails with an {@link AssertionError}, which Jackson wraps. */
    static final class AssertingCreator {
        @JsonCreator
        AssertingCreator(@JsonProperty("max") int max) {
            throw new AssertionError("creator rejected " + max);
        }
    }

    /** Holds each failing model in a {@link JsonField}, followed by a sibling field. */
    static final class Fatal {
        private final JsonField<AssertingSetter> setter;
        private final JsonField<AssertingCreator> creator;
        private final String other;

        @JsonCreator
        Fatal(
                @JsonProperty("setter") JsonField<AssertingSetter> setter,
                @JsonProperty("creator") JsonField<AssertingCreator> creator,
                @JsonProperty("other") String other) {
            this.setter = setter;
            this.creator = creator;
            this.other = other;
        }
    }

    private final Serde serde = JacksonSerde.withDefaults();
    private final TypeRef<Account> accountType = TypeRef.of(Account.class);
    private final TypeRef<Fatal> fatalType = TypeRef.of(Fatal.class);

    @Test
    void missingCreatorPropertiesDecodeToAbsentAndMissingJsonValueToNull() {
        Account account = Serdes.decode(serde, "{}".getBytes(StandardCharsets.UTF_8), accountType);

        assertSame(JsonField.Absent.INSTANCE, account.name());
        assertSame(JsonField.Absent.INSTANCE, account.limit());
        assertNull(account.metadata());
    }

    @Test
    void decodesEachStateAndPassesUnknownMembersThroughVerbatim() {
        String json = "{\"name\":\"ada\",\"limit\":{\"max\":1.10},\"metadata\":null,"
                + "\"balance\":1.000000000000000001,\"ratio\":1e400,\"tags\":[\"a\",-0]}";

        Account account = Serdes.decode(serde, json.getBytes(StandardCharsets.UTF_8), accountType);

        assertEquals(JsonField.<String>known("ada"), account.name());
        JsonField<Integer> expectedLimit =
                JsonField.raw(JsonValue.JsonObject.of(java.util.Collections.singletonMap("max", JsonValue.JsonNumber.of("1.10"))));
        assertEquals(expectedLimit, account.limit());
        assertSame(JsonValue.JsonNull.INSTANCE, account.metadata());
        assertEquals(JsonValue.JsonNumber.of("1.000000000000000001"), account.additionalProperties().get("balance"));
        assertEquals(json, new String(Serdes.encodeToBytes(serde, account, accountType), StandardCharsets.UTF_8));
    }

    @Test
    void anErrorRaisedByAJavaSetterOrCreatorPropagates() {
        assertThrows(AssertionError.class, () -> Serdes.decode(
                serde, "{\"setter\":{\"max\":1},\"other\":\"x\"}".getBytes(StandardCharsets.UTF_8), fatalType));
        assertThrows(AssertionError.class, () -> Serdes.decode(
                serde, "{\"creator\":{\"max\":1},\"other\":\"x\"}".getBytes(StandardCharsets.UTF_8), fatalType));
    }
}
