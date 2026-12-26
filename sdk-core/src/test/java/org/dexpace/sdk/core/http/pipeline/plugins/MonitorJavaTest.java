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
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.events.CallFinished;
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 caller ergonomics for {@link Monitor}, {@link EventHandler}, and
 * {@link Subscription} (SD-71, SD-75, §6.9).
 */
final class MonitorJavaTest {
    @Test
    void monitorSubscribeAndTryWithResourcesWorkWithoutCheckedExceptionInJava() throws IOException {
        Monitor monitor = Monitor.create();
        List<String> observed = new ArrayList<>();

        HttpTransport transport =
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .build();

        HttpPipeline pipeline = HttpPipeline.builder(transport).install(monitor).build();
        Request request =
                Request.builder().method(Method.GET).url(new URL("https://api.example/java")).build();

        EventHandler<CallFinished> handler =
                (payload, callId) -> {
                    assertTrue(callId > 0L);
                    observed.add(payload.getMethod() + ":" + payload.getStatus() + ":" + payload.getOutcome());
                };

        // Subscription.close() declares no checked exception, so try-with-resources needs no catch.
        try (Subscription sub = monitor.subscribe(CoreEvents.CALL_FINISHED, handler)) {
            try (Response response = pipeline.send(request)) {
                assertEquals(Status.OK, response.getStatus());
            }
        }

        // After try-with-resources closed the subscription, no further events are delivered.
        try (Response response = pipeline.send(request)) {
            assertEquals(Status.OK, response.getStatus());
        }

        assertEquals(1, observed.size());
        assertEquals("GET:200:SUCCESS", observed.get(0));
        assertEquals("dexpace.monitor", Monitor.ID);
    }

    @Test
    void subscriptionIsFunctionalInterfaceInJava() {
        AtomicBoolean closed = new AtomicBoolean(false);
        Subscription custom = () -> closed.set(true);
        assertFalse(closed.get());
        custom.close();
        assertTrue(closed.get());
    }
}
