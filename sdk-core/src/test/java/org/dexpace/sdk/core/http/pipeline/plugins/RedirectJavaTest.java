/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;
import org.dexpace.sdk.core.http.common.Headers;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.io.Io;
import org.dexpace.sdk.core.testing.CloseCountingResponseBody;
import org.dexpace.sdk.core.testing.FakeHttpTransport;
import org.dexpace.sdk.io.okio.OkioIoProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 interoperability for {@link Redirect}, {@link Redirect.Builder}, {@link
 * RedirectContext}, and {@link RedirectPredicate} (PLUG-14, SD-59, SD-75).
 */
class RedirectJavaTest {
    @BeforeEach
    void installIo() {
        Io.installProvider(OkioIoProvider.INSTANCE);
    }

    @Test
    void javaCallerBuildsConfiguresAndInvokesRedirectWithLambdaPredicate() throws IOException {
        AtomicBoolean sawContext = new AtomicBoolean(false);
        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
            (req, call) ->
                Response.builder()
                    .request(req)
                    .status(Status.fromCode(302))
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, "/v2").build())
                    .body(CloseCountingResponseBody.ofText("moved"))
                    .build());
        transport.enqueueSync(
            (req, call) ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .body(CloseCountingResponseBody.ofText("done"))
                    .build());

        RedirectPredicate predicate =
            ctx -> {
                sawContext.set(true);
                assertEquals("/v1", ctx.getRequest().getUrl().getPath());
                assertEquals("/v2", ctx.getLocation().getPath());
                assertEquals(302, ctx.getResponse().getStatus().getCode());
                assertEquals(0, ctx.getCall().getHop());
                assertFalse(ctx.isCrossOrigin());
                return true;
            };

        Redirect redirect =
            Redirect.builder()
                .maxHops(4)
                .allowedMethods(EnumSet.of(Method.GET, Method.HEAD))
                .locationHeader(HttpHeaderName.LOCATION)
                .followSeeOther(false)
                .allowSchemeDowngrade(false)
                .redirectPredicate(predicate)
                .build();
        assertEquals(Redirect.ID, redirect.getId());
        Redirect derived = redirect.newBuilder().maxHops(2).build();

        HttpPipeline pipeline = HttpPipeline.builder(transport).install(derived).build();
        Request request = Request.builder().get().url("https://api.example/v1").build();
        try (Response response = pipeline.send(request)) {
            assertEquals(200, response.getStatus().getCode());
        }
        assertTrue(sawContext.get());
        assertEquals(2, transport.getRequestCount());
    }
}
