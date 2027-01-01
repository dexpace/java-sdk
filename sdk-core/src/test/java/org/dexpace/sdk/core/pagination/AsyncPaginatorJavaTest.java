/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.client.NetworkException;
import org.dexpace.sdk.core.errors.SdkException;
import org.dexpace.sdk.core.errors.TransportException;
import org.dexpace.sdk.core.http.common.CommonMediaTypes;
import org.dexpace.sdk.core.http.common.MediaType;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.plugins.Retry;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestBody;
import org.dexpace.sdk.core.http.request.RequestExtensions;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.operation.OperationRequest;
import org.dexpace.sdk.core.serde.Serde;
import org.dexpace.sdk.core.serde.SerializationException;
import org.dexpace.sdk.core.serde.TypeRef;
import org.dexpace.sdk.core.testing.CloseCountingResponseBody;
import org.dexpace.sdk.core.testing.FakeHttpTransport;
import org.junit.jupiter.api.Test;

/**
 * Java interoperability tests for {@link Paginator}, {@link AsyncPaginator}, {@link Page},
 * {@link PaginationStrategy}, {@link CursorExtractor}, {@link ItemsExtractor},
 * {@link RequestExtensions}, and {@link OperationRequest}.
 */
class AsyncPaginatorJavaTest {

    private static final class PetsPage extends Page<String> {
        final int total;

        PetsPage(Response response, int total, List<String> items, Request nextRequest) {
            super(response, items, nextRequest);
            this.total = total;
        }
    }

    @Test
    void executorConstructorRunsTheWalkForASenderWithNoExecutor() throws Exception {
        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("page"))
                                .build());
        HttpPipeline sender = HttpPipeline.builder(transport).build();
        assertNull(sender.executor(), "the sender must have no executor for this case");
        Request request =
                Request.builder().method(Method.GET).url(new URL("https://api.example/items")).build();
        PaginationStrategy<Page<String>> onePage =
                (response, initial) -> new Page<>(response, Collections.singletonList("item"), null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            List<String> items =
                    new AsyncPaginator<>(sender, request, onePage, executor)
                            .collectAllAsync()
                            .get(5, TimeUnit.SECONDS);
            assertEquals(Collections.singletonList("item"), items);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void catchSdkExceptionAroundForEachOverDeadConnection() throws Exception {
        HttpTransport deadTransport =
                (req, call) -> {
                    throw new NetworkException(
                            "Connection refused", new ConnectException("Connection refused"), true, false);
                };
        HttpPipeline pipeline = HttpPipeline.builder(deadTransport).remove(Retry.ID).build();
        Request initial = Request.builder().method(Method.GET).url("https://api.example/pets").build();
        PaginationStrategy<Page<String>> strategy =
                (response, init) -> new Page<>(response, Collections.singletonList(response.getBody().string()), null);
        Paginator<String, Page<String>> paginator = new Paginator<>(pipeline, initial, strategy);

        SdkException caught = null;
        List<String> seen = new ArrayList<>();
        try {
            for (String pet : paginator) {
                seen.add(pet);
            }
        } catch (SdkException e) {
            caught = e;
        }
        assertNotNull(caught, "dead connection must be caught as SdkException without catching IOException");
        assertInstanceOf(TransportException.class, caught);
        assertFalse(caught.mayHaveReachedServer());
        assertTrue(seen.isEmpty());
    }

    @Test
    void cursorExtractorAndItemsExtractorLambdasMayThrowIoExceptionInJava() throws Exception {
        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("a,b|c2"))
                                .build());
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("c|"))
                                .build());
        HttpPipeline pipeline = HttpPipeline.builder(transport).build();
        Request initial = Request.builder().method(Method.GET).url("https://api.example/pets").build();

        // Decoding via Serde.decode / InputStream (which declare IOException) inside CursorExtractor lambda.
        CursorExtractor<String> cursorExtractor =
                response -> {
                    String raw = readAllUtf8(response.getBody().source().inputStream());
                    String[] parts = raw.split("\\|", -1);
                    List<String> items = Arrays.asList(parts[0].split(","));
                    String nextCursor = parts[1].isEmpty() ? null : parts[1];
                    return new CursorResult<>(items, nextCursor);
                };
        Paginator<String, Page<String>> paginator =
                new Paginator<>(pipeline, initial, new CursorPaginationStrategy<>(cursorExtractor));

        List<String> collected = new ArrayList<>();
        for (String item : paginator) {
            collected.add(item);
        }
        assertEquals(Arrays.asList("a", "b", "c"), collected);

        // ItemsExtractor lambda throwing checked IOException compiles and surfaces as TransportException.
        FakeHttpTransport okTransport = new FakeHttpTransport();
        okTransport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("x"))
                                .build());
        ItemsExtractor<String> failingItems =
                response -> {
                    throw new IOException("decode io failed");
                };
        Paginator<String, Page<String>> failingPaginator =
                new Paginator<>(
                        HttpPipeline.builder(okTransport).build(),
                        initial,
                        new PageNumberPaginationStrategy<>(failingItems));
        TransportException ex =
                assertThrows(
                        TransportException.class,
                        () -> failingPaginator.iterator().hasNext());
        assertInstanceOf(IOException.class, ex.getCause());
    }

    @Test
    void paginationStrategyLambdaMayThrowIoExceptionInJava() {
        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("x"))
                                .build());
        Request initial = Request.builder().method(Method.GET).url("https://api.example/pets").build();
        PaginationStrategy<Page<String>> failingStrategy =
                (response, init) -> {
                    throw new IOException("strategy io failed");
                };
        Paginator<String, Page<String>> paginator =
                new Paginator<>(HttpPipeline.builder(transport).build(), initial, failingStrategy);
        TransportException ex =
                assertThrows(TransportException.class, () -> paginator.iterator().hasNext());
        assertInstanceOf(IOException.class, ex.getCause());
        assertEquals("strategy io failed", ex.getCause().getMessage());
    }

    @Test
    void typedEnvelopePageAndRequestExtensionsWorkFromJava() throws Exception {
        FakeHttpTransport transport = new FakeHttpTransport();
        transport.enqueueSync(
                (req, call) ->
                        Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(CloseCountingResponseBody.ofText("fido"))
                                .build());
        HttpPipeline pipeline = HttpPipeline.builder(transport).build();
        Request initial = Request.builder().method(Method.GET).url("https://api.example/pets?a=1").build();

        Request withCursor = RequestExtensions.withQueryParameter(initial, "cursor", "tok");
        assertEquals("https://api.example/pets?a=1&cursor=tok", withCursor.getUrl().toExternalForm());
        Request withoutA = RequestExtensions.withoutQueryParameter(withCursor, "a");
        assertEquals("https://api.example/pets?cursor=tok", withoutA.getUrl().toExternalForm());
        assertThrows(
                NullPointerException.class,
                () -> RequestExtensions.withQueryParameter(initial, "cursor", null));

        PaginationStrategy<PetsPage> envelopeStrategy =
                (response, init) ->
                        new PetsPage(response, 1, Collections.singletonList(response.getBody().string()), null);
        Paginator<String, PetsPage> paginator = new Paginator<>(pipeline, initial, envelopeStrategy);

        List<PetsPage> pages = new ArrayList<>();
        for (PetsPage page : paginator.pages()) {
            pages.add(page);
        }
        assertEquals(1, pages.size());
        assertEquals(1, pages.get(0).total);
        assertEquals(Collections.singletonList("fido"), pages.get(0).getItems());
    }

    @Test
    void operationRequestBodyDeclaresIoExceptionForJavaImplementations() {
        OperationRequest failingOp =
                new OperationRequest() {
                    @Override
                    public Method getMethod() {
                        return Method.POST;
                    }

                    @Override
                    public String getPathTemplate() {
                        return "/upload";
                    }

                    @Override
                    public RequestBody body(Serde serde) throws IOException {
                        throw new IOException("cannot read upload source");
                    }
                };
        Serde stubSerde =
                new Serde() {
                    @Override
                    public MediaType getMediaType() {
                        return CommonMediaTypes.APPLICATION_JSON;
                    }

                    @Override
                    public <T> void encode(T value, TypeRef<T> type, OutputStream output) {}

                    @Override
                    public <T> T decode(InputStream input, TypeRef<T> type) {
                        throw new UnsupportedOperationException();
                    }
                };
        SerializationException ex =
                assertThrows(
                        SerializationException.class,
                        () -> failingOp.toRequest("https://api.example", stubSerde));
        assertInstanceOf(IOException.class, ex.getCause());
        assertFalse(ex.mayHaveReachedServer());
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        byte[] buf = new byte[1024];
        int len = in.read(buf);
        return len <= 0 ? "" : new String(buf, 0, len, StandardCharsets.UTF_8);
    }
}
