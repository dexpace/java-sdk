/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

/** Java callers of {@link AsyncPaginator}'s constructors. */
class AsyncPaginatorJavaTest {

    @BeforeEach
    void installIo() {
        Io.INSTANCE.installProvider(OkioIoProvider.INSTANCE);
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
        Request request = Request.builder().method(Method.GET).url(new URL("https://api.example/items")).build();
        PaginationStrategy<String> onePage =
                (response, initial) -> new PageResult<>(Collections.singletonList("item"), null);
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
}
