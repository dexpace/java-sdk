/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Verifies Java 8 classes can implement {@link Tracer} and {@link Span} cleanly (SD-102, SD-75). */
class TracingJavaTest {

    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    private static final class JavaSpan implements Span {
        private final String traceId;
        private final String spanId;
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private String errorType;
        private boolean ended;
        private Throwable endedThrowable;

        JavaSpan(String traceId, String spanId, Map<String, Object> initialAttributes) {
            this.traceId = traceId;
            this.spanId = spanId;
            this.attributes.putAll(initialAttributes);
        }

        @Override
        public boolean isRecording() {
            return true;
        }

        @Override
        public String getTraceId() {
            return traceId;
        }

        @Override
        public String getSpanId() {
            return spanId;
        }

        @Override
        public Span setAttribute(String key, Object value) {
            attributes.put(key, value);
            return this;
        }

        @Override
        public Span setError(String errorType) {
            this.errorType = errorType;
            return this;
        }

        @Override
        public TracingScope makeCurrent() {
            return () -> {};
        }

        @Override
        public void end() {
            ended = true;
        }

        @Override
        public void end(Throwable throwable) {
            endedThrowable = throwable;
        }
    }

    private static final class JavaTracer implements Tracer {
        private String lastName;
        private Map<String, Object> lastAttributes;

        @Override
        public Span startSpan(String name, Map<String, ?> attributes) {
            this.lastName = name;
            this.lastAttributes = new LinkedHashMap<>(attributes);
            return new JavaSpan(TRACE_ID, SPAN_ID, lastAttributes);
        }
    }

    @Test
    void javaClassImplementsTracerAndSpanWithStringIdsAndDefaultStartSpan() {
        JavaTracer tracer = new JavaTracer();
        Span span = tracer.startSpan("op-default");

        assertEquals("op-default", tracer.lastName);
        assertEquals(Collections.emptyMap(), tracer.lastAttributes);
        assertTrue(span.isRecording());
        assertEquals(TRACE_ID, span.getTraceId());
        assertEquals(SPAN_ID, span.getSpanId());
        assertSame(span, span.setAttribute("k", "v").setError("Boom"));
        try (TracingScope scope = span.makeCurrent()) {
            assertEquals("v", ((JavaSpan) span).attributes.get("k"));
        }
        assertEquals("Boom", ((JavaSpan) span).errorType);
        span.end();
        assertTrue(((JavaSpan) span).ended);
        RuntimeException ex = new RuntimeException("fail");
        span.end(ex);
        assertSame(ex, ((JavaSpan) span).endedThrowable);
    }

    @Test
    void noopSpanExposesAllZeroSentinels() {
        assertFalse(NoopSpan.INSTANCE.isRecording());
        assertEquals("00000000000000000000000000000000", NoopSpan.INSTANCE.getTraceId());
        assertEquals("0000000000000000", NoopSpan.INSTANCE.getSpanId());
    }
}
