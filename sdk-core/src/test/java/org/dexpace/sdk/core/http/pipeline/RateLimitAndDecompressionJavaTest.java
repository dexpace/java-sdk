/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.errors.TransportException;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents;
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition;
import org.dexpace.sdk.core.http.pipeline.events.EventSink;
import org.dexpace.sdk.core.http.pipeline.events.RateLimitWait;
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression;
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimit;
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimitedException;
import org.dexpace.sdk.core.http.pipeline.plugins.Retry;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestBody;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.ResponseBody;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.io.Buffer;
import org.dexpace.sdk.core.io.BufferedSink;
import org.dexpace.sdk.core.io.Io;
import org.dexpace.sdk.core.io.ProgressListener;
import org.dexpace.sdk.core.io.TransferProgress;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 caller ergonomics for {@link RateLimit}, {@link RateLimitedException}, {@link
 * RateLimitWait}, {@link CoreEvents#RATE_LIMIT_WAIT}, {@link Decompression}, {@link
 * ProgressListener}, and {@link TransferProgress}.
 */
class RateLimitAndDecompressionJavaTest {
    @Test
    void rateLimitAndRateLimitWaitWorkErgonomicallyFromJava() {
        List<RateLimitWait> waitEvents = new ArrayList<>();
        EventSink sink =
                new EventSink() {
                    @Override
                    public boolean observes(EventDefinition<?> definition) {
                        return definition == CoreEvents.RATE_LIMIT_WAIT;
                    }

                    @Override
                    public <T> void accept(EventDefinition<T> definition, T payload, long timestampNanos) {
                        if (definition == CoreEvents.RATE_LIMIT_WAIT) {
                            waitEvents.add((RateLimitWait) payload);
                        }
                    }
                };
        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .status(Status.OK)
                                .build();
        RateLimit rateLimit =
                RateLimit.builder()
                        .permits(1, Duration.ofSeconds(10))
                        .burst(1)
                        .maxWait(Duration.ZERO)
                        .build();
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .addEventSink(sink)
                        .install(rateLimit)
                        .build();

        Request req = Request.get("https://api.example.com/java");
        try (Response ok = pipeline.send(req)) {
            assertEquals(Status.OK, ok.getStatus());
        }
        TransportException refused = assertThrows(TransportException.class, () -> pipeline.send(req));
        assertInstanceOf(RateLimitedException.class, refused.getCause());
        assertEquals(1, waitEvents.size());
        assertTrue(waitEvents.get(0).isRefused());
        assertTrue(waitEvents.get(0).getWait().compareTo(Duration.ZERO) > 0);
        assertFalse(refused.isRetryable());
    }

    @Test
    void decompressionAndTransferProgressWorkErgonomicallyFromJava() throws IOException {
        byte[] plain = "hello from java".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(gzOut)) {
            gz.write(plain);
        }
        byte[] wireGz = gzOut.toByteArray();

        HttpTransport transport =
                (req, call) -> {
                    if (req.getBody() != null) {
                        Buffer buf = Io.getProvider().buffer();
                        BufferedSink sink = Io.getProvider().bufferedSink(buf);
                        req.getBody().writeTo(sink);
                        sink.flush();
                        buf.close();
                    }
                    return Response.builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .status(Status.OK)
                            .addHeader("Content-Encoding", "gzip")
                            .body(ResponseBody.create(Io.getProvider().source(wireGz), null, wireGz.length))
                            .build();
                };
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .install(Decompression.INSTANCE)
                        .build();

        List<Long> uploadSeen = new ArrayList<>();
        ProgressListener uploadListener = (transferred, total) -> uploadSeen.add(transferred);
        RequestBody body = TransferProgress.withProgress(RequestBody.create("payload"), uploadListener);
        Request req = Request.post("https://api.example.com/upload", body);

        List<Long> downloadSeen = new ArrayList<>();
        try (Response resp =
                TransferProgress.withProgress(pipeline.send(req), (transferred, total) -> downloadSeen.add(transferred))) {
            assertEquals("hello from java", resp.getBody().string());
        }
        assertEquals(7L, uploadSeen.get(uploadSeen.size() - 1));
        assertEquals((long) plain.length, downloadSeen.get(downloadSeen.size() - 1));
    }
}
