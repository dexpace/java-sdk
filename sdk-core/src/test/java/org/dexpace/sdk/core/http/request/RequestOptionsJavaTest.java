/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.dexpace.sdk.core.auth.SecurityRequirement;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java interop for {@link RequestOptions}, {@link AttributeKey}, and
 * {@link SecurityRequirement}, including type-checked reads after an unchecked raw-key write.
 */
final class RequestOptionsJavaTest {
    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rawAttributeKeyWriteOfWrongTypeFailsOnRead() {
        AttributeKey<Integer> intKey = AttributeKey.of("retries-hint", Integer.class);
        AttributeKey rawKey = intKey;
        RequestOptions options = RequestOptions.builder().attribute(rawKey, "not-an-int").build();

        assertThrows(ClassCastException.class, () -> options.attribute(intKey));
    }

    @Test
    void javaCallersCanUseTypedAttributesAndSecurityRequirements() {
        AttributeKey<String> key = AttributeKey.of("tenant", String.class);
        SecurityRequirement req = SecurityRequirement.of("oauth", "read").or(SecurityRequirement.ANONYMOUS);
        RequestOptions options =
            RequestOptions.builder()
                .security(req)
                .operationName("widgets.get")
                .attribute(key, "acme")
                .build();

        assertEquals("acme", options.attribute(key));
        assertEquals(req, options.getSecurity());
        assertEquals("widgets.get", options.getOperationName());
    }
}
