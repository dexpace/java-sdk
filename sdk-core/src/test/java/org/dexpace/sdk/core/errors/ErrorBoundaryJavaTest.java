/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.dexpace.sdk.core.client.DeadlineExceededException;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.client.NetworkException;
import org.dexpace.sdk.core.client.Sender;
import org.dexpace.sdk.core.client.TransportFailures;
import org.dexpace.sdk.core.testing.ManualClock;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping;
import org.dexpace.sdk.core.http.pipeline.plugins.Retry;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestOptions;
import org.dexpace.sdk.core.http.response.ParsedResponse;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.ResponseBody;
import org.dexpace.sdk.core.http.response.ResponseHandler;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.io.Io;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java caller ergonomics with zero checked {@link IOException} declarations or catch
 * blocks across {@code Sender.send}, {@code Response.close}, {@code ResponseBody.string/bytes},
 * {@code ParsedResponse.value/close}, {@code ErrorResponse.read}, {@code HttpException.from}, and
 * multi-catch inspection of {@link SdkException#mayHaveReachedServer()}.
 */
class ErrorBoundaryJavaTest {
    @Test
    void tryWithResourcesSendAndCloseCompileWithoutIoException() {
        HttpTransport deadTransport =
                (req, call) -> {
                    throw TransportFailures.classify(new ConnectException("refused"), call);
                };
        Sender sender = HttpPipeline.builder(deadTransport).remove(Retry.ID).build();
        Request req = Request.builder().method(Method.GET).url("https://api.example.com/items").build();

        boolean caught = false;
        try (Response r = sender.send(req)) {
            fail("expected SdkException, got " + r);
        } catch (SdkException e) {
            caught = true;
            assertInstanceOf(TransportException.class, e);
            assertFalse(e.mayHaveReachedServer());
            assertTrue(((TransportException) e).isRetryable());
        }
        assertTrue(caught);
    }

    @Test
    void multiCatchReadsMayHaveReachedServerOnSdkExceptionWithoutDowncast() {
        ManualClock clock = new ManualClock();
        HttpTransport slowTransport =
                (req, call) -> {
                    clock.advance(Duration.ofSeconds(5));
                    throw new SocketTimeoutException("read timed out");
                };
        Sender sender = HttpPipeline.builder(slowTransport).clock(clock).remove(Retry.ID).build();
        Request req = Request.builder().method(Method.POST).url("https://api.example.com/pay").build();
        RequestOptions opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build();

        boolean timedOut = false;
        try (Response r = sender.send(req, opts)) {
            fail("expected CallTimeoutException, got " + r);
        } catch (TransportException | CallTimeoutException e) {
            timedOut = true;
            assertInstanceOf(CallTimeoutException.class, e);
            assertTrue(e.mayHaveReachedServer());
        }
        assertTrue(timedOut);
    }

    @Test
    void wireConstructorsAndOverloadsWorkCleanlyFromJava() {
        IOException io = new IOException("wire");
        TransportException tDefault = new TransportException("x", io);
        assertTrue(tDefault.mayHaveReachedServer());
        assertSame(io, tDefault.getCause());
        assertTrue(tDefault.isRetryable());

        TransportException tNotReached = new TransportException("x", new NetworkException("refused", io, false, false), false);
        assertFalse(tNotReached.mayHaveReachedServer());
        assertFalse(tNotReached.isRetryable());

        CallTimeoutException timeout = new CallTimeoutException("t", new DeadlineExceededException("d"), false);
        assertFalse(timeout.mayHaveReachedServer());

        CallCancelledException cancelled = new CallCancelledException("c", new InterruptedIOException("i"), false);
        assertFalse(cancelled.mayHaveReachedServer());
    }

    @Test
    void responseBodyParsedResponseErrorResponseAndHttpExceptionRequireNoCheckedIoException() {
        Request req = Request.builder().method(Method.GET).url("https://api.example.com/pet/1").build();
        HttpTransport transport =
                (r, call) ->
                        Response.builder()
                                .request(r)
                                .status(Status.NOT_FOUND)
                                .protocol(Protocol.HTTP_1_1)
                                .body(ResponseBody.create(Io.getProvider().source("missing".getBytes())))
                                .build();
        Sender sender = HttpPipeline.builder(transport).install(HttpErrorMapping.INSTANCE).build();

        try (Response r = sender.send(req)) {
            fail("expected NotFoundException, got " + r);
        } catch (NotFoundException e) {
            assertEquals(Status.NOT_FOUND, e.getStatus());
            assertEquals("missing", e.getResponse().bodyString());
            assertArrayEquals("missing".getBytes(), e.getResponse().bodyBytes());
            assertFalse(e.getResponse().isBodyTruncated());
            assertTrue(e.mayHaveReachedServer());
        }

        Response rawOk =
                Response.builder()
                        .request(req)
                        .status(Status.OK)
                        .protocol(Protocol.HTTP_1_1)
                        .body(ResponseBody.create(Io.getProvider().source("hello".getBytes())))
                        .build();
        try (ParsedResponse<String> parsed = ParsedResponse.of(rawOk, ResponseHandler.string())) {
            assertEquals("hello", parsed.value());
        }

        Response raw404 =
                Response.builder()
                        .request(req)
                        .status(Status.NOT_FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .body(ResponseBody.create(Io.getProvider().source("oops".getBytes())))
                        .build();
        ErrorResponse errResp = ErrorResponse.read(raw404);
        assertEquals("oops", errResp.bodyString());
    }
}
