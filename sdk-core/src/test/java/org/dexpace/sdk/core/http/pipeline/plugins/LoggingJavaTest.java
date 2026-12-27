/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Collections;
import org.dexpace.sdk.core.config.Configuration;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestOptions;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.instrumentation.NoopTracer;
import org.dexpace.sdk.core.testing.FakeHttpTransport;
import org.junit.jupiter.api.Test;

/** Verifies Java 8 interoperability of the Logging plugin and HttpLogLevel APIs (SD-75). */
class LoggingJavaTest {

    @Test
    void javaCallerCanConfigureAndInstallLoggingPlugin() throws Exception {
        Configuration cfg = Configuration.builder().put("APP_LOG", "headers").build();
        HttpLogLevel resolved = HttpLogLevel.fromConfiguration("APP_LOG", cfg);
        assertEquals(HttpLogLevel.HEADERS, resolved);
        assertEquals(HttpLogLevel.NONE, HttpLogLevel.fromConfiguration("MISSING", cfg));

        Logging logging =
                Logging.builder()
                        .level(resolved)
                        .allowedHeaderNames(Collections.singleton(HttpHeaderName.CONTENT_TYPE))
                        .allowedQueryParameterNames(Collections.singleton("page"))
                        .logRedactedHeaderNames(true)
                        .bodyPreviewMaxBytes(4096)
                        .enableReadAheadPreview(false)
                        .build();
        Tracing tracing = Tracing.builder().tracer(NoopTracer.INSTANCE).build();

        assertEquals(Logging.ID, logging.getId());
        assertEquals(Tracing.ID, tracing.getId());
        assertNotNull(Logging.LEVEL);
        Logging derived = logging.newBuilder().level(HttpLogLevel.NONE).build();
        assertEquals(Logging.ID, derived.getId());

        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (req, call) ->
                                        Response.builder()
                                                .request(req)
                                                .status(Status.OK)
                                                .protocol(Protocol.HTTP_1_1)
                                                .build());
        HttpPipeline pipeline =
                HttpPipeline.builder(transport).install(derived).install(tracing).build();
        Request request = Request.builder().get().url("https://api.example/v1/items").build();
        RequestOptions opts =
                RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.HEADERS).build();
        try (Response response = pipeline.send(request, opts)) {
            assertEquals(Status.OK, response.getStatus());
        }
    }
}
