/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.dexpace.sdk.core.http.common.CommonMediaTypes;
import org.dexpace.sdk.core.http.common.MediaType;
import org.dexpace.sdk.core.http.common.QueryParams;
import org.dexpace.sdk.core.serde.Serde;
import org.dexpace.sdk.core.serde.TypeRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Exercises the {@code @JvmStatic} factory forwarders on {@link RequestBody} from Java syntax
 * and verifies checked {@link IOException} declarations for Java callers.
 */
final class RequestBodyJavaTest {

    @Test
    void createFromByteArrayCallsClassLevelStatic() {
        byte[] bytes = "hi".getBytes(StandardCharsets.UTF_8);
        RequestBody body = RequestBody.create(bytes, MediaType.parse("text/plain"));
        assertNotNull(body);
        assertEquals(2L, body.contentLength());
        assertTrue(body.isReplayable());
    }

    @Test
    void createFromStringCallsClassLevelStatic() {
        RequestBody body = RequestBody.create("hi", MediaType.parse("text/plain"));
        assertNotNull(body);
        assertEquals(2L, body.contentLength());
        assertTrue(body.isReplayable());
    }

    @Test
    void createFromInputStreamCallsClassLevelStaticAndToReplayableDeclaresIOException() throws IOException {
        InputStream unknownLen = new ByteArrayInputStream("hi".getBytes(StandardCharsets.UTF_8));
        RequestBody oneShotUnknown = RequestBody.create(unknownLen);
        assertEquals(-1L, oneShotUnknown.contentLength());
        assertFalse(oneShotUnknown.isReplayable());

        RequestBody replayable = oneShotUnknown.toReplayable(16L);
        assertTrue(replayable.isReplayable());
        assertEquals(2L, replayable.contentLength());

        InputStream knownLen = new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8));
        RequestBody oneShotKnown = RequestBody.create(knownLen, 3L, MediaType.parse("application/octet-stream"));
        assertEquals(3L, oneShotKnown.contentLength());
        assertFalse(oneShotKnown.isReplayable());
    }

    @Test
    void formFactoryCallsClassLevelStatic() {
        QueryParams fields = QueryParams.builder().add("k", "v 1").add("k", "v2").build();
        RequestBody body = RequestBody.form(fields);
        assertEquals(CommonMediaTypes.APPLICATION_FORM_URLENCODED, body.mediaType());
        assertEquals("k=v+1&k=v2".length(), body.contentLength());
        assertTrue(body.isReplayable());
    }

    @Test
    void encodedFactoryCallsClassLevelStatic() {
        Serde serde = new Serde() {
            @Override
            public MediaType getMediaType() {
                return CommonMediaTypes.APPLICATION_JSON;
            }

            @Override
            public <T> void encode(T value, TypeRef<T> type, OutputStream output) throws IOException {
                output.write(("\"" + value + "\"").getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public <T> T decode(InputStream input, TypeRef<T> type) {
                throw new UnsupportedOperationException();
            }
        };
        RequestBody body = RequestBody.encoded(serde, "ok", TypeRef.of(String.class));
        assertEquals(CommonMediaTypes.APPLICATION_JSON, body.mediaType());
        assertEquals(4L, body.contentLength());
        assertTrue(body.isReplayable());
    }

    @Test
    void createFromFilePathCallsClassLevelStatic() throws IOException {
        Path file = Files.createTempFile("rb-java", ".bin");
        try {
            Files.write(file, "hi".getBytes(StandardCharsets.UTF_8));
            RequestBody body = RequestBody.create(file);
            assertEquals(2L, body.contentLength());
            assertTrue(body.isReplayable());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void fileFactoriesDeclareCheckedIOExceptionForJavaCallers() throws IOException {
        Path dir = Files.createTempDirectory("rb-java-missing");
        Path missing = dir.resolve("absent.bin");
        try {
            // Each catch(IOException) compiles only if the target declares throws IOException.
            try {
                new FileRequestBody(missing);
                fail("expected IOException");
            } catch (IOException expected) {
                assertInstanceOf(java.nio.file.NoSuchFileException.class, expected);
            }
            try {
                RequestBody.create(missing);
                fail("expected IOException");
            } catch (IOException expected) {
                assertInstanceOf(java.nio.file.NoSuchFileException.class, expected);
            }
            try {
                MultipartBody.Part.file("f", missing);
                fail("expected IOException");
            } catch (IOException expected) {
                assertInstanceOf(java.nio.file.NoSuchFileException.class, expected);
            }
            try {
                MultipartBody.builder().addFile("f", missing);
                fail("expected IOException");
            } catch (IOException expected) {
                assertInstanceOf(java.nio.file.NoSuchFileException.class, expected);
            }
        } finally {
            Files.deleteIfExists(dir);
        }
    }
}
