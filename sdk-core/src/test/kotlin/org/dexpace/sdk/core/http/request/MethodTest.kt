/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import kotlin.test.Test
import kotlin.test.assertEquals

class MethodTest {
    @Test
    fun `all methods carry the canonical uppercase enum name`() {
        assertEquals("GET", Method.GET.name)
        assertEquals("POST", Method.POST.name)
        assertEquals("PUT", Method.PUT.name)
        assertEquals("DELETE", Method.DELETE.name)
        assertEquals("PATCH", Method.PATCH.name)
        assertEquals("HEAD", Method.HEAD.name)
        assertEquals("OPTIONS", Method.OPTIONS.name)
        assertEquals("TRACE", Method.TRACE.name)
        assertEquals("CONNECT", Method.CONNECT.name)
    }

    @Test
    fun `toString returns the wire token for every method`() {
        for (m in Method.entries) {
            assertEquals(m.name, m.toString(), "toString mismatch for $m")
        }
    }

    @Test
    fun `valueOf round trips through name`() {
        for (m in Method.entries) {
            assertEquals(m, Method.valueOf(m.name))
        }
    }

    @Test
    fun `entries enumerates exactly nine methods`() {
        assertEquals(9, Method.entries.size)
    }

    @Test
    fun `permitsRequestBody is false only for GET HEAD TRACE and CONNECT`() {
        assertEquals(false, Method.GET.permitsRequestBody)
        assertEquals(false, Method.HEAD.permitsRequestBody)
        assertEquals(false, Method.TRACE.permitsRequestBody)
        assertEquals(false, Method.CONNECT.permitsRequestBody)

        assertEquals(true, Method.POST.permitsRequestBody)
        assertEquals(true, Method.PUT.permitsRequestBody)
        assertEquals(true, Method.PATCH.permitsRequestBody)
        assertEquals(true, Method.DELETE.permitsRequestBody)
        assertEquals(true, Method.OPTIONS.permitsRequestBody)
    }
}
