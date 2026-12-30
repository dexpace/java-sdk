/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.net.URL;
import java.util.EnumSet;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 caller ergonomics for the built-in small plugins (PLUG-14, SD-65–SD-68, SD-75).
 */
final class SmallPluginsJavaTest {
    @Test
    void idempotencyAndUserAgentAreErgonomicFromJava() throws Exception {
        IdempotencyKeyGenerator generator = () -> "java-key-1";
        Idempotency idempotency =
                Idempotency.builder()
                        .headerName(Idempotency.DEFAULT_HEADER_NAME)
                        .methods(EnumSet.of(Method.POST))
                        .keyGenerator(generator)
                        .preserveExisting(true)
                        .build();
        UserAgent userAgent =
                UserAgent.builder()
                        .headerName(UserAgent.DEFAULT_HEADER_NAME)
                        .addToken("java-app/1.0")
                        .mode(UserAgent.Mode.REPLACE)
                        .build();

        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .addHeader("Echo-Key", req.getHeaders().get(HttpHeaderName.IDEMPOTENCY_KEY))
                                .addHeader("Echo-UA", req.getHeaders().get(HttpHeaderName.USER_AGENT))
                                .build();

        HttpPipeline pipeline =
                HttpPipeline.builder(transport).install(idempotency).install(userAgent).build();

        Request post =
                Request.builder().method(Method.POST).url(new URL("https://api.example/items")).build();
        try (Response resp = pipeline.send(post)) {
            assertEquals("java-key-1", resp.getHeaders().get("Echo-Key"));
            assertEquals("java-app/1.0", resp.getHeaders().get("Echo-UA"));
        }

        assertEquals("dexpace.idempotency", Idempotency.ID);
        assertEquals("dexpace.user-agent", UserAgent.ID);
        assertEquals(3, Idempotency.DEFAULT_METHODS.size());
    }

    @Test
    void dateHeaderAndHttpErrorMappingAreErgonomicFromJava() throws Exception {
        DateHeader dateHeader = DateHeader.INSTANCE;
        HttpErrorMapping throwOnError = HttpErrorMapping.INSTANCE;

        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .addHeader("Echo-Date", req.getHeaders().get(HttpHeaderName.DATE))
                                .build();

        HttpPipeline pipeline =
                HttpPipeline.builder(transport).install(dateHeader).install(throwOnError).build();

        Request get =
                Request.builder().method(Method.GET).url(new URL("https://api.example/date")).build();
        try (Response resp = pipeline.send(get)) {
            assertEquals(Status.OK, resp.getStatus());
            assertNotNull(resp.getHeaders().get("Echo-Date"));
        }

        assertEquals("dexpace.date-header", DateHeader.ID);
        assertEquals("dexpace.http-error-mapping", HttpErrorMapping.ID);
    }
}
