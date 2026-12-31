/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Verifies CD-7 (#303, #452): `Headers`, `Request`, `Response`, and `QueryParams` render no
 * secrets in `toString()`, and `Headers`, `MediaType`, `Request`, and `Response` are plain classes
 * with no `componentN` methods.
 */
class ModelToStringTest {
    @Test
    fun `Headers toString prints allow-listed values, redacts URL headers, and hides unlisted values`() {
        val secretHeader = "HDR_SECRET_9911"
        val secretLocQuery = "LOC_QUERY_SECRET_2233"
        val secretLocUser = "LOC_USER_SECRET_4455"
        val headers =
            Headers.builder()
                .set("Accept", "*/*")
                .set("Authorization", "Bearer $secretHeader")
                .set("X-Api-Key", "KEY_$secretHeader")
                .set("Location", "https://user:$secretLocUser@cdn.example/next?token=$secretLocQuery&api-version=2")
                .build()

        val rendered = headers.toString()
        assertEquals(
            "{accept=[*/*], authorization=***, x-api-key=***, " +
                "location=[https://***:***@cdn.example/next?token=***&api-version=2]}",
            rendered,
        )
        assertFalse(rendered.contains(secretHeader), "secret header leaked: $rendered")
        assertFalse(rendered.contains(secretLocQuery), "Location query secret leaked: $rendered")
        assertFalse(rendered.contains(secretLocUser), "Location userinfo secret leaked: $rendered")
        assertEquals("{}", Headers.EMPTY.toString())
    }

    @Test
    fun `Request toString redacts URL userinfo, query values, and unlisted headers`() {
        val userSecret = "USER_SECRET_111"
        val querySecret = "QUERY_SECRET_222"
        val headerSecret = "HEADER_SECRET_333"
        val body = RequestBody.create("{\"ok\":true!}", MediaType.APPLICATION_JSON)
        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://alice:$userSecret@h/x?token=$querySecret&api-version=2")
                .setHeader("Accept", "*/*")
                .setHeader("Authorization", "Bearer $headerSecret")
                .body(body)
                .build()

        val rendered = request.toString()
        assertEquals(
            "Request(POST https://***:***@h/x?token=***&api-version=2, " +
                "headers={accept=[*/*], authorization=***}, body=application/json, 12 bytes)",
            rendered,
        )
        assertFalse(rendered.contains(userSecret), "userinfo secret leaked: $rendered")
        assertFalse(rendered.contains(querySecret), "query secret leaked: $rendered")
        assertFalse(rendered.contains(headerSecret), "header secret leaked: $rendered")
    }

    @Test
    fun `Request toString without body omits body clause`() {
        val request =
            Request.builder()
                .method(Method.GET)
                .url("https://h/x?token=SECRET_Q")
                .setHeader("X-Custom", "SECRET_H")
                .build()

        val rendered = request.toString()
        assertEquals("Request(GET https://h/x?token=***, headers={x-custom=***})", rendered)
        assertFalse(rendered.contains("SECRET_Q"))
        assertFalse(rendered.contains("SECRET_H"))
    }

    @Test
    fun `Response toString redacts request URL and response headers`() {
        val userSecret = "RESP_USER_SECRET"
        val querySecret = "RESP_QUERY_SECRET"
        val cookieSecret = "RESP_COOKIE_SECRET"
        val request = Request.get("https://u:$userSecret@h/x?token=$querySecret")
        val response =
            Response.builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .reasonPhrase("OK")
                .setHeader("Content-Type", "application/json")
                .setHeader("Set-Cookie", "sid=$cookieSecret")
                .build()

        val rendered = response.toString()
        assertEquals(
            "Response(HTTP/1.1 200 OK, GET https://***:***@h/x?token=***, " +
                "headers={content-type=[application/json], set-cookie=***})",
            rendered,
        )
        assertFalse(rendered.contains(userSecret))
        assertFalse(rendered.contains(querySecret))
        assertFalse(rendered.contains(cookieSecret))
    }

    @Test
    fun `Response uses identity equality while Headers and MediaType use value equality`() {
        val req = Request.get("https://h/x")
        val r1 = Response.builder().request(req).protocol(Protocol.HTTP_1_1).status(Status.OK).build()
        val r2 = r1.newBuilder().build()
        assertEquals(r1, r1)
        assertNotEquals(r1, r2)

        val h1 = Headers.builder().add("Accept", "*/*").build()
        val h2 = Headers.builder().add("accept", "*/*").build()
        assertEquals(h1, h2)
        assertEquals(h1.hashCode(), h2.hashCode())

        val m1 = MediaType.of("text", "plain", mapOf("charset" to "utf-8"))
        val m2 = MediaType.parse("TEXT/PLAIN; CHARSET=utf-8")
        assertEquals(m1, m2)
        assertEquals(m1.hashCode(), m2.hashCode())
    }

    @Test
    fun `QueryParams toString hides unlisted query and form field values`() {
        val formSecret = "CLIENT_SECRET_XYZ"
        val pageVal = "SECRET_PAGE_VAL"
        val params =
            QueryParams.builder()
                .add("page", pageVal)
                .add("api-version", "2")
                .add("client_secret", formSecret)
                .add("API-VERSION", "3;sig=$formSecret")
                .build()

        val rendered = params.toString()
        assertEquals("{page=***, api-version=2, client_secret=***, API-VERSION=***}", rendered)
        assertFalse(rendered.contains(formSecret), "form secret leaked: $rendered")
        assertFalse(rendered.contains(pageVal), "unlisted param value leaked: $rendered")
        assertEquals("{}", QueryParams.EMPTY.toString())
    }

    @Test
    fun `HTTP model classes expose no data-class componentN methods`() {
        val models =
            listOf(
                Headers::class.java,
                MediaType::class.java,
                Request::class.java,
                Response::class.java,
            )
        for (model in models) {
            val componentMethods =
                model.declaredMethods.filter { it.name.startsWith("component") }
            assertTrue(
                componentMethods.isEmpty(),
                "${model.simpleName} must not be a data class; found ${componentMethods.map { it.name }}",
            )
        }
    }
}
