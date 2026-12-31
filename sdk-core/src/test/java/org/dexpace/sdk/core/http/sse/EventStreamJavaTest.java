/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.dexpace.sdk.core.errors.SdkException;
import org.dexpace.sdk.core.errors.TransportException;
import org.dexpace.sdk.core.http.common.MediaType;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.ResponseBody;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.io.BufferedSource;
import org.dexpace.sdk.core.io.Io;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies Java interoperability for {@link EventStream}, {@link ServerSentEvents},
 * {@link SseMapper}, and {@link ServerSentEventReader}:
 * <ul>
 *   <li>{@code SseMapper.value/skip/done} declare generic return types and compile under
 *       {@code -Xlint:unchecked -Werror} (#620),</li>
 *   <li>a Java mapper returning {@code null} fails naming the mapper and closes the response (#309),</li>
 *   <li>a Java mapper may throw {@link IOException}, which surfaces as {@link SdkException}, and</li>
 *   <li>try-with-resources over {@link EventStream} and {@link EventStream#stream()} requires no
 *       checked {@link IOException}.</li>
 * </ul>
 */
final class EventStreamJavaTest {
    private static final class NullReturningMapper implements SseMapper<String> {
        @Override
        public Result<String> map(ServerSentEvent event) {
            return null;
        }
    }

    private static Response sseResponse(String payload, AtomicInteger closeCount) {
        BufferedSource source = Io.getProvider().source(payload.getBytes(StandardCharsets.UTF_8));
        ResponseBody body =
                new ResponseBody() {
                    @Override
                    public MediaType mediaType() {
                        return null;
                    }

                    @Override
                    public long contentLength() {
                        return -1L;
                    }

                    @Override
                    public BufferedSource source() {
                        return source;
                    }

                    @Override
                    public void close() throws IOException {
                        closeCount.incrementAndGet();
                        source.close();
                    }
                };
        Request req =
                Request.builder()
                        .method(org.dexpace.sdk.core.http.request.Method.GET)
                        .url("https://example.test/events")
                        .build();
        return Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .setHeader("Content-Type", "text/event-stream")
                .body(body)
                .build();
    }

    @Test
    void mapperFactoriesDeclareGenericReturnTypes() throws NoSuchMethodException {
        Method[] factories = {
            SseMapper.class.getMethod("value", Object.class),
            SseMapper.class.getMethod("skip"),
            SseMapper.class.getMethod("done"),
        };
        for (Method factory : factories) {
            Type returnType = factory.getGenericReturnType();
            ParameterizedType parameterized =
                    assertInstanceOf(
                            ParameterizedType.class,
                            returnType,
                            factory.getName() + " returns " + returnType);
            assertEquals(SseMapper.Result.class, parameterized.getRawType(), factory.getName());
            Type[] args = parameterized.getActualTypeArguments();
            assertEquals(1, args.length, factory.getName());
            assertInstanceOf(TypeVariable.class, args[0], factory.getName() + " returns " + returnType);
        }
    }

    @Test
    void javaMapperCompilesCleanlyUnderXlintUncheckedAndWerror(@TempDir Path tempDir) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK compiler must be available to verify -Xlint:unchecked -Werror");

        String sourceCode =
                "import java.util.ArrayList;\n"
                        + "import java.util.List;\n"
                        + "import org.dexpace.sdk.core.errors.SdkException;\n"
                        + "import org.dexpace.sdk.core.http.response.Response;\n"
                        + "import org.dexpace.sdk.core.http.sse.EventStream;\n"
                        + "import org.dexpace.sdk.core.http.sse.IncompleteEvent;\n"
                        + "import org.dexpace.sdk.core.http.sse.ServerSentEvents;\n"
                        + "import org.dexpace.sdk.core.http.sse.SseMapper;\n"
                        + "public final class SseMapperStrictCompileProbe {\n"
                        + "    public static List<String> consume(Response response) {\n"
                        + "        SseMapper<String> mapper = event -> {\n"
                        + "            String data = event.getJoinedData();\n"
                        + "            if (\"[DONE]\".equals(data)) return SseMapper.done();\n"
                        + "            if (\"ignore\".equals(data)) return SseMapper.skip();\n"
                        + "            return SseMapper.value(data);\n"
                        + "        };\n"
                        + "        List<String> out = new ArrayList<>();\n"
                        + "        try (EventStream<String> stream = ServerSentEvents.events(response, IncompleteEvent.DISCARD, mapper)) {\n"
                        + "            for (String item : stream) {\n"
                        + "                out.add(item);\n"
                        + "            }\n"
                        + "        } catch (SdkException e) {\n"
                        + "            throw e;\n"
                        + "        }\n"
                        + "        return out;\n"
                        + "    }\n"
                        + "}\n";

        JavaFileObject file =
                new SimpleJavaFileObject(
                        URI.create("string:///SseMapperStrictCompileProbe.java"),
                        JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                        return sourceCode;
                    }
                };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            List<String> options =
                    Arrays.asList(
                            "-Xlint:unchecked",
                            "-Werror",
                            "-d",
                            tempDir.toString(),
                            "-cp",
                            System.getProperty("java.class.path"));
            Boolean compiled =
                    compiler.getTask(null, fileManager, diagnostics, options, null, Collections.singletonList(file))
                            .call();
            StringBuilder messages = new StringBuilder();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                messages.append(d.getKind()).append(": ").append(d.getMessage(null)).append('\n');
            }
            assertTrue(Boolean.TRUE.equals(compiled), "javac -Xlint:unchecked -Werror failed:\n" + messages);
        }
        assertTrue(Files.exists(tempDir.resolve("SseMapperStrictCompileProbe.class")));
    }

    @Test
    void nullReturningJavaMapperThrowsNamingMapperAndClosesResponse() {
        AtomicInteger closeCount = new AtomicInteger(0);
        Response response = sseResponse("data: hello\n\n", closeCount);
        SseMapper<String> nullMapper = new NullReturningMapper();

        // Deliberately do NOT use try-with-resources: EventStream itself must release the response
        // before propagating the null-mapper failure (#309).
        EventStream<String> stream = ServerSentEvents.events(response, nullMapper);
        try {
            NullPointerException thrown =
                    assertThrows(NullPointerException.class, () -> stream.iterator().hasNext());
            assertTrue(
                    thrown.getMessage() != null && thrown.getMessage().contains(NullReturningMapper.class.getName()),
                    "Expected mapper class name in error message, got: " + thrown.getMessage());
            assertEquals(1, closeCount.get(), "response must be closed before null-mapper failure propagates");
        } finally {
            stream.close();
        }
        assertEquals(1, closeCount.get());
    }

    @Test
    void allServerSentEventsOverloadsAndStreamAndIoExceptionMapperWorkFromJava() {
        SseMapper<String> mapper =
                event -> {
                    String data = event.getJoinedData();
                    if ("[DONE]".equals(data)) {
                        return SseMapper.done();
                    }
                    if ("skip".equals(data)) {
                        return SseMapper.skip();
                    }
                    return SseMapper.value(data);
                };

        // Overload 1 & 2: raw events(response) and events(response, incomplete)
        AtomicInteger c1 = new AtomicInteger(0);
        try (EventStream<ServerSentEvent> raw = ServerSentEvents.events(sseResponse("data: a\n\ndata: cut", c1))) {
            List<String> items = new ArrayList<>();
            for (ServerSentEvent e : raw) {
                items.add(e.getJoinedData());
            }
            assertEquals(Arrays.asList("a", "cut"), items);
        }
        assertEquals(1, c1.get());

        AtomicInteger c2 = new AtomicInteger(0);
        try (EventStream<ServerSentEvent> rawDiscard =
                ServerSentEvents.events(sseResponse("data: a\n\ndata: cut", c2), IncompleteEvent.DISCARD)) {
            List<String> items;
            try (Stream<ServerSentEvent> s = rawDiscard.stream()) {
                items = s.map(ServerSentEvent::getJoinedData).collect(Collectors.toList());
            }
            assertEquals(Collections.singletonList("a"), items);
        }
        assertEquals(1, c2.get());

        // Overload 3 & 4: events(response, mapper) and events(response, incomplete, mapper)
        AtomicInteger c3 = new AtomicInteger(0);
        try (EventStream<String> mapped =
                ServerSentEvents.events(sseResponse("data: a\n\ndata: skip\n\ndata: [DONE]\n\ndata: tail\n\n", c3), mapper)) {
            List<String> items = new ArrayList<>();
            for (String item : mapped) {
                items.add(item);
            }
            assertEquals(Collections.singletonList("a"), items);
        }
        assertEquals(1, c3.get());

        AtomicInteger c4 = new AtomicInteger(0);
        try (EventStream<String> mappedDiscard =
                ServerSentEvents.events(sseResponse("data: a\n\ndata: cut", c4), IncompleteEvent.DISCARD, mapper)) {
            List<String> items = new ArrayList<>();
            for (String item : mappedDiscard) {
                items.add(item);
            }
            assertEquals(Collections.singletonList("a"), items);
        }
        assertEquals(1, c4.get());

        // Mapper declaring checked IOException compiles and surfaces as TransportException with response closed.
        AtomicInteger c5 = new AtomicInteger(0);
        SseMapper<String> ioMapper =
                event -> {
                    throw new IOException("java mapper io failure");
                };
        TransportException caught =
                assertThrows(
                        TransportException.class,
                        () -> {
                            try (EventStream<String> stream =
                                    ServerSentEvents.events(sseResponse("data: boom\n\n", c5), ioMapper)) {
                                for (String ignored : stream) {
                                    // never reached
                                }
                            }
                        });
        assertEquals("java mapper io failure", caught.getCause().getMessage());
        assertEquals(1, c5.get());
    }

    @Test
    void readerOverloadsWorkFromJava() throws IOException {
        BufferedSource s1 = Io.getProvider().source("data: a\n\ndata: cut".getBytes(StandardCharsets.UTF_8));
        ServerSentEventReader r1 = new ServerSentEventReader(s1);
        assertEquals("a", r1.next().getJoinedData());
        assertEquals("cut", r1.next().getJoinedData());
        assertEquals(null, r1.next());

        BufferedSource s2 = Io.getProvider().source("data: a\n\ndata: cut".getBytes(StandardCharsets.UTF_8));
        ServerSentEventReader r2 = new ServerSentEventReader(s2, IncompleteEvent.DISCARD);
        assertEquals("a", r2.next().getJoinedData());
        assertEquals(null, r2.next());
    }
}
