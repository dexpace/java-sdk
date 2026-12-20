/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.time.Duration;
import java.util.Collections;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.testing.CloseCountingResponseBody;
import org.dexpace.sdk.core.testing.FakeHttpTransport;
import org.junit.jupiter.api.Test;

/**
 * Java 8 interoperability checks for {@link Retry}, {@link RetryPredicate}, {@link RetryDelay},
 * {@link RetryContext}, and {@link ServerOverrideRetryPredicate} (PLUG-14, SD-54, SD-55, SD-75).
 */
class RetryJavaTest {

    @Test
    void retryBuilderAndSamInterfacesWorkFromJava8() throws Exception {
        Retry retry =
                Retry.builder()
                        .maxRetries(1)
                        .baseDelay(Duration.ofMillis(10))
                        .maxDelay(Duration.ofSeconds(1))
                        .maxWait(Duration.ofSeconds(5))
                        .fixedDelay(Duration.ZERO)
                        .retryAfterHeaders(Collections.singletonList(HttpHeaderName.RETRY_AFTER))
                        .shouldRetry(ctx -> ctx.getResponse() != null && ctx.getResponse().getStatus().getCode() == 503)
                        .delay(ctx -> Duration.ZERO)
                        .idempotencyHeader(HttpHeaderName.IDEMPOTENCY_KEY)
                        .attemptHeader(HttpHeaderName.fromString("X-Attempt"))
                        .build();

        assertEquals(Retry.ID, retry.getId());
        assertNotNull(Retry.defaultShouldRetry());
        assertEquals(HttpHeaderName.X_SHOULD_RETRY, ServerOverrideRetryPredicate.DEFAULT_HEADER_NAME);

        ServerOverrideRetryPredicate defaultOverride = new ServerOverrideRetryPredicate();
        ServerOverrideRetryPredicate customHeaderOverride =
                new ServerOverrideRetryPredicate(HttpHeaderName.fromString("X-Retry"));
        ServerOverrideRetryPredicate fullOverride =
                new ServerOverrideRetryPredicate(HttpHeaderName.X_SHOULD_RETRY, ctx -> false);
        assertNotNull(defaultOverride.getDelegate());
        assertNotNull(customHeaderOverride.getHeaderName());
        assertNotNull(fullOverride.getDelegate());

        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.SERVICE_UNAVAILABLE)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("retry"))
                                .build());
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("ok"))
                                .build());

        HttpPipeline pipeline = HttpPipeline.builder(transport).install(retry).build();
        Request req = Request.builder().method(Method.GET).url(new URL("https://api.example/j8")).build();
        try (Response res = pipeline.send(req)) {
            assertEquals(200, res.getStatus().getCode());
        }
        assertEquals(2, transport.getCallCount());
        assertTrue(pipeline.describe().contains(Retry.ID));
    }
}
