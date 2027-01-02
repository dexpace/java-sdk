/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.ATTEMPT_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.effectiveSecretQueryParamNames
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.LogLevel
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlResolver
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.net.URL
import java.util.Locale

/**
 * Runtime [SlotStage] backing [Redirect] (SD-42, SD-46, SD-59).
 *
 * Runs iteratively across both synchronous and asynchronous drivers, allocating zero per-call
 * redirect state on calls that follow no redirects (REDIR-23, REDIR-29).
 */
internal class RedirectStage(
    private val redirect: Redirect,
    private val logger: ClientLogger,
    private val blockCrossOriginBodyResend: Boolean = false,
) : SlotStage {
    @JvmSynthetic
    internal fun forSidePipeline(): RedirectStage =
        if (blockCrossOriginBodyResend) {
            this
        } else {
            RedirectStage(redirect, logger, blockCrossOriginBodyResend = true)
        }

    override val description: String =
        "maxHops=${redirect.maxHops}, followSeeOther=${redirect.followSeeOther}, " +
            "allowSchemeDowngrade=${redirect.allowSchemeDowngrade}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean = redirect.maxHops > 0

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        var hopRequest = request
        var seenUrls: LinkedHashSet<String>? = null
        var hops = 0
        var heldResponse: Response? = null
        try {
            while (true) {
                val response = call.descend(nextStage, hopRequest, chainAttributes)
                heldResponse = response
                val decision = evaluateHop(call, hopRequest, response, hops)
                if (decision == null) {
                    heldResponse = null
                    return response
                }
                var visited = seenUrls
                if (visited == null) {
                    visited = seedVisited(request)
                    seenUrls = visited
                }
                if (!visited.add(decision.targetUrl.toString())) {
                    logRedirectLoop(call, response, decision.targetUrl)
                    heldResponse = null
                    return response
                }
                checkCanContinueHop(call)
                logAndEmitHop(call, hopRequest.url, response.status.code, decision)
                heldResponse = null
                closeQuietly(response)
                hops += 1
                advanceCallForNextHop(call)
                hopRequest = decision.nextRequest
            }
        } catch (t: Throwable) {
            throw closeSuppressing(heldResponse, t)
        }
    }

    @Throws(IOException::class)
    private fun checkCanContinueHop(call: Call) {
        val failure: IOException? =
            when {
                call.isSelfOrAncestorAborted() -> call.selfOrAncestorAbortException()
                call.isCallDeadlineExceededNow() -> {
                    call.cancel(byDeadline = true)
                    call.abortException()
                }
                !call.isAsync && Thread.currentThread().isInterrupted -> {
                    call.cancel(byDeadline = false)
                    call.abortException()
                }
                call.isAttemptDeadlineExceededNow() -> NetworkException(ATTEMPT_DEADLINE_EXCEEDED)
                else -> null
            }
        if (failure != null) {
            throw failure
        }
    }

    private fun evaluateHop(
        call: Call,
        hopRequest: Request,
        response: Response,
        hops: Int,
    ): HopDecision? {
        val statusCode = response.status.code
        val rawLocation =
            if (hops < redirect.maxHops && isRedirectStatus(statusCode)) {
                response.headers.get(redirect.locationHeader)
            } else {
                null
            }
        if (rawLocation.isNullOrEmpty()) {
            return null
        }
        val targetUrl = resolveTarget(call, hopRequest.url, rawLocation) ?: return null
        val isCrossOrigin = !Origin.isTrusted(call, targetUrl)
        if (isBlockedSideBodyResend(isCrossOrigin, statusCode, hopRequest)) {
            return null
        }
        return if (shouldFollow(hopRequest, response, targetUrl, isCrossOrigin, call)) {
            buildHopDecision(hopRequest, statusCode, targetUrl, isCrossOrigin)
        } else {
            null
        }
    }

    private fun isBlockedSideBodyResend(
        isCrossOrigin: Boolean,
        statusCode: Int,
        hopRequest: Request,
    ): Boolean {
        val preservesBody = statusCode != Status.SEE_OTHER.code && hopRequest.body != null
        return blockCrossOriginBodyResend && isCrossOrigin && preservesBody
    }

    private fun resolveTarget(
        call: Call,
        baseUrl: URL,
        rawLocation: String,
    ): URL? {
        val transport = call.requirePlan().transport
        return when (val resolution = UrlResolver.resolveHttpTarget(baseUrl, rawLocation, transport)) {
            is UrlResolver.LinkResolution.Resolved -> resolution.strippedUrl
            is UrlResolver.LinkResolution.Unresolvable -> {
                logUnresolvableLocation(call, rawLocation, resolution.reason)
                null
            }
        }
    }

    private fun shouldFollow(
        hopRequest: Request,
        response: Response,
        targetUrl: URL,
        isCrossOrigin: Boolean,
        call: Call,
    ): Boolean {
        val predicate = redirect.redirectPredicate
        if (predicate != null) {
            val context =
                RedirectContext(
                    request = hopRequest,
                    response = response,
                    location = targetUrl,
                    isCrossOrigin = isCrossOrigin,
                    call = call,
                )
            return predicate.shouldRedirect(context)
        }
        val statusCode = response.status.code
        if (statusCode == Status.SEE_OTHER.code) {
            return redirect.followSeeOther
        }
        return hopRequest.method in redirect.allowedMethods
    }

    private fun buildHopDecision(
        hopRequest: Request,
        statusCode: Int,
        targetUrl: URL,
        isCrossOrigin: Boolean,
    ): HopDecision {
        val isSchemeDowngrade = isHttpsToHttp(hopRequest.url, targetUrl)
        if (isSchemeDowngrade && !redirect.allowSchemeDowngrade) {
            val message =
                "Redirect scheme downgrade from HTTPS to HTTP is not allowed; " +
                    "set allowSchemeDowngrade(true) to override"
            throw NetworkException(message, java.net.ProtocolException(message), isRetryable = false)
        }
        if (statusCode == Status.SEE_OTHER.code) {
            val (headers, removed) = stripHeadersFor303(hopRequest.headers)
            val nextReq =
                Request.builder()
                    .method(Method.GET)
                    .rewrittenUrl(targetUrl)
                    .headers(headers)
                    .options(hopRequest.options)
                    .build()
            return HopDecision(
                targetUrl = targetUrl,
                nextRequest = nextReq,
                isCrossOrigin = isCrossOrigin,
                isSchemeDowngrade = isSchemeDowngrade,
                removedHeaderNames = removed,
            )
        }
        if (!TransportFailures.isBodyResendable(hopRequest)) {
            val message =
                "Redirect requires a replayable body when method and body are preserved; " +
                    "call Request.body.toReplayable(maxBytes) before send."
            throw NetworkException(message, java.net.ProtocolException(message), isRetryable = false)
        }
        val (headers, removed) = stripAuthorizationHeader(hopRequest.headers)
        val nextReq =
            hopRequest.newBuilder()
                .rewrittenUrl(targetUrl)
                .headers(headers)
                .build()
        return HopDecision(
            targetUrl = targetUrl,
            nextRequest = nextReq,
            isCrossOrigin = isCrossOrigin,
            isSchemeDowngrade = isSchemeDowngrade,
            removedHeaderNames = removed,
        )
    }

    private fun stripAuthorizationHeader(headers: Headers): Pair<Headers, Set<String>> {
        if (!headers.contains(HttpHeaderName.AUTHORIZATION)) {
            return headers to emptySet()
        }
        val updated =
            headers.newBuilder()
                .remove(HttpHeaderName.AUTHORIZATION)
                .build()
        return updated to setOf(HttpHeaderName.AUTHORIZATION.rawName)
    }

    private fun stripHeadersFor303(headers: Headers): Pair<Headers, Set<String>> {
        val builder = headers.newBuilder()
        var removed: LinkedHashSet<String>? = null
        if (headers.contains(HttpHeaderName.AUTHORIZATION)) {
            builder.remove(HttpHeaderName.AUTHORIZATION)
            removed = LinkedHashSet<String>().apply { add(HttpHeaderName.AUTHORIZATION.rawName) }
        }
        for (name in headers.names()) {
            if (name.lowercase(Locale.US).startsWith(CONTENT_HEADER_PREFIX)) {
                builder.remove(name)
                val set = removed ?: LinkedHashSet<String>().also { removed = it }
                set.add(canonicalContentHeaderName(name))
            }
        }
        return builder.build() to (removed ?: emptySet())
    }

    private fun logAndEmitHop(
        call: Call,
        fromUrl: URL,
        statusCode: Int,
        decision: HopDecision,
    ) {
        if (decision.isSchemeDowngrade && logger.isEnabled(LogLevel.WARN)) {
            val from = EventRedactor.redactUrl(call, fromUrl)
            val to = EventRedactor.redactUrl(call, decision.targetUrl)
            logger.atWarn()
                .event("http.redirect.scheme_downgrade")
                .field("from", from)
                .field("to", to)
                .log("HTTP redirect downgrades https to http: $from -> $to")
        }
        if (logger.isEnabled(LogLevel.INFO)) {
            val from = EventRedactor.redactUrl(call, fromUrl)
            val to = EventRedactor.redactUrl(call, decision.targetUrl)
            logger.atInfo()
                .event("http.redirect")
                .field("http.response.status_code", statusCode.toLong())
                .field("http.redirect.attempt", (call.hop + 1).toLong())
                .field("redirect.from_url", from)
                .field("redirect.target_url", to)
                .log("HTTP redirect $statusCode $from -> $to")
        }
        call.emitIfObserved(CoreEvents.REDIRECT_FOLLOWED) {
            RedirectFollowed(
                callId = call.id,
                fromUrl = EventRedactor.redactUrl(call, fromUrl),
                toUrl = EventRedactor.redactUrl(call, decision.targetUrl),
                status = statusCode,
                isCrossOrigin = decision.isCrossOrigin,
                removedHeaderNames = decision.removedHeaderNames,
            )
        }
    }

    private fun logRedirectLoop(
        call: Call,
        response: Response,
        targetUrl: URL,
    ) {
        if (logger.isEnabled(LogLevel.WARN)) {
            logger.atWarn()
                .event("http.redirect.loop_detected")
                .field("http.response.status_code", response.status.code.toLong())
                .field("url.repeat", EventRedactor.redactUrl(call, targetUrl))
                .log("HTTP redirect loop; the redirect response is returned")
        }
    }

    private fun logUnresolvableLocation(
        call: Call,
        rawLocation: String,
        errorType: String,
    ) {
        if (logger.isEnabled(LogLevel.WARN)) {
            val plan = call.plan
            val allowedQuery = plan?.allowedQueryParameterNames ?: UrlRedactor.DEFAULT_ALLOWED
            val secretQuery = call.effectiveSecretQueryParamNames()
            logger.atWarn()
                .event("http.redirect.malformed_location")
                .field("location.raw", UrlRedactor.redact(rawLocation, allowedQuery, secretQuery))
                .field("error.type", errorType)
                .log("HTTP redirect Location cannot be followed; the redirect response is returned")
        }
    }

    private fun advanceCallForNextHop(call: Call) {
        call.hop += 1
        call.resetAttemptAbortHooks()
    }

    private fun seedVisited(initialRequest: Request): LinkedHashSet<String> =
        LinkedHashSet<String>().apply {
            add(initialRequest.url.toString())
        }

    private fun isHttpsToHttp(
        from: URL,
        to: URL,
    ): Boolean =
        UrlSyntax.asciiEqualsIgnoreCase(from.protocol, "https") &&
            UrlSyntax.asciiEqualsIgnoreCase(to.protocol, "http")

    private fun isRedirectStatus(code: Int): Boolean =
        code == Status.MOVED_PERMANENTLY.code ||
            code == Status.FOUND.code ||
            code == Status.SEE_OTHER.code ||
            code == Status.TEMPORARY_REDIRECT.code ||
            code == Status.PERMANENT_REDIRECT.code

    private fun canonicalContentHeaderName(lowerName: String): String =
        when (lowerName) {
            HttpHeaderName.CONTENT_DISPOSITION.canonicalName ->
                HttpHeaderName.CONTENT_DISPOSITION.rawName
            HttpHeaderName.CONTENT_ENCODING.canonicalName -> HttpHeaderName.CONTENT_ENCODING.rawName
            HttpHeaderName.CONTENT_LANGUAGE.canonicalName -> HttpHeaderName.CONTENT_LANGUAGE.rawName
            HttpHeaderName.CONTENT_LENGTH.canonicalName -> HttpHeaderName.CONTENT_LENGTH.rawName
            HttpHeaderName.CONTENT_LOCATION.canonicalName -> HttpHeaderName.CONTENT_LOCATION.rawName
            HttpHeaderName.CONTENT_RANGE.canonicalName -> HttpHeaderName.CONTENT_RANGE.rawName
            HttpHeaderName.CONTENT_TYPE.canonicalName -> HttpHeaderName.CONTENT_TYPE.rawName
            else -> lowerName
        }

    private class HopDecision(
        val targetUrl: URL,
        val nextRequest: Request,
        val isCrossOrigin: Boolean,
        val isSchemeDowngrade: Boolean,
        val removedHeaderNames: Set<String>,
    )

    private companion object {
        private const val CONTENT_HEADER_PREFIX: String = "content-"
    }
}
