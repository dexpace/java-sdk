/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.opentelemetry.api.OpenTelemetry;
import org.dexpace.sdk.core.instrumentation.Span;
import org.dexpace.sdk.core.instrumentation.Tracer;
import org.junit.jupiter.api.Test;

/**
 * Java interop smoke test pinning {@link OpenTelemetryTracer#create(io.opentelemetry.api.trace.Tracer)}
 * as a {@code @JvmStatic} factory returning {@link Tracer}.
 */
class OpenTelemetryTracerJavaTest {
    @Test
    void createIsJvmStaticAndReturnsTracer() throws Exception {
        Tracer tracer = OpenTelemetryTracer.create(OpenTelemetry.noop().getTracer("java-smoke"));
        assertNotNull(tracer);
        assertEquals(
                Tracer.class,
                OpenTelemetryTracer.class
                        .getMethod("create", io.opentelemetry.api.trace.Tracer.class)
                        .getReturnType());
        Span span = tracer.startSpan("smoke");
        assertNotNull(span);
        span.end();
    }
}
