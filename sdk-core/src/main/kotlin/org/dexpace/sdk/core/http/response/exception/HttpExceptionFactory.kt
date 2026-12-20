/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response.exception

import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status

/**
 * Maps a non-2xx [Response] to the matching [HttpException] subclass.
 *
 * Status-code dispatch:
 *
 * | Range / code | Subclass |
 * |---|---|
 * | 400 | [BadRequestException] |
 * | 401 | [UnauthorizedException] |
 * | 403 | [ForbiddenException] |
 * | 404 | [NotFoundException] |
 * | 405 | [MethodNotAllowedException] |
 * | 408 | [RequestTimeoutException] |
 * | 409 | [ConflictException] |
 * | 410 | [GoneException] |
 * | 413 | [PayloadTooLargeException] |
 * | 415 | [UnsupportedMediaTypeException] |
 * | 422 | [UnprocessableEntityException] |
 * | 429 | [TooManyRequestsException] |
 * | 500 | [InternalServerErrorException] |
 * | 502 | [BadGatewayException] |
 * | 503 | [ServiceUnavailableException] |
 * | 504 | [GatewayTimeoutException] |
 * | other 4xx | [ClientErrorException] |
 * | other 5xx | [ServerErrorException] |
 *
 * Passing a 1xx / 2xx / 3xx response is a caller bug — those status ranges describe
 * successful, informational, or redirection outcomes and should not be funneled through
 * the exception path. The factory throws [IllegalArgumentException] in that case rather
 * than silently producing a "successful exception".
 */
public object HttpExceptionFactory {
    /**
     * Maps [response] to its [HttpException] subclass, or returns `null` when the status is not
     * an error (1xx / 2xx / 3xx). Unlike [fromResponse], a non-error status is a no-op rather
     * than an [IllegalArgumentException], so this is the convenient form for "map it if it is
     * an error" call sites.
     */
    @JvmStatic
    public fun fromResponseOrNull(response: Response): HttpException? =
        if (response.status.isError) fromResponse(response) else null

    /**
     * Returns the [HttpException] subclass that corresponds to [response]'s status code.
     *
     * @throws IllegalArgumentException if `response.status` is not in the 400..599 range —
     *   1xx/2xx/3xx outcomes are not exceptions and must not be funneled through this factory.
     */
    @JvmStatic
    @Throws(IllegalArgumentException::class)
    public fun fromResponse(response: Response): HttpException {
        val status = response.status
        return when (status) {
            Status.BAD_REQUEST -> BadRequestException(response)
            Status.UNAUTHORIZED -> UnauthorizedException(response)
            Status.FORBIDDEN -> ForbiddenException(response)
            Status.NOT_FOUND -> NotFoundException(response)
            Status.METHOD_NOT_ALLOWED -> MethodNotAllowedException(response)
            Status.REQUEST_TIMEOUT -> RequestTimeoutException(response)
            Status.CONFLICT -> ConflictException(response)
            Status.GONE -> GoneException(response)
            Status.PAYLOAD_TOO_LARGE -> PayloadTooLargeException(response)
            Status.UNSUPPORTED_MEDIA_TYPE -> UnsupportedMediaTypeException(response)
            Status.UNPROCESSABLE_ENTITY -> UnprocessableEntityException(response)
            Status.TOO_MANY_REQUESTS -> TooManyRequestsException(response)
            Status.INTERNAL_SERVER_ERROR -> InternalServerErrorException(response)
            Status.BAD_GATEWAY -> BadGatewayException(response)
            Status.SERVICE_UNAVAILABLE -> ServiceUnavailableException(response)
            Status.GATEWAY_TIMEOUT -> GatewayTimeoutException(response)
            else ->
                when {
                    status.isClientError -> ClientErrorException(response)
                    status.isServerError -> ServerErrorException(response)
                    else ->
                        throw IllegalArgumentException(
                            "HttpExceptionFactory.fromResponse called with non-error status ${status.code}; " +
                                "use this factory only for 4xx / 5xx responses.",
                        )
                }
        }
    }
}
