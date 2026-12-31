/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import java.io.IOException

/**
 * Unchecked exception representing a non-2xx HTTP response returned by a server (`XCUT-4`,
 * `XCUT-8`, `HTTP-52`).
 *
 * Carries an immutable, connection-free [ErrorResponse] snapshot whose body has already been read
 * (up to [ErrorResponse.DEFAULT_MAX_BODY_BYTES]) and whose originating [Response] has been closed.
 * The default exception message names only the status, method, and server origin — never the
 * request path or query string, which remain accessible through [ErrorResponse.url].
 *
 * ## Hierarchy
 *
 *  - [ClientErrorException] is the `open` base for all 4xx responses (both codes with dedicated
 *    subclasses such as [NotFoundException] and codes without one).
 *  - [ServerErrorException] is the `open` base for all 5xx responses (both codes with dedicated
 *    subclasses such as [ServiceUnavailableException] and codes without one).
 *  - Non-2xx responses outside 4xx and 5xx (1xx and 3xx) map to this base class directly.
 *
 * All subclasses are `open` so generated service clients can derive domain-specific error types
 * (for example `PetNotFoundException : NotFoundException`).
 *
 * @property response Self-contained snapshot of the failed HTTP response.
 */
public open class HttpException(
    public val response: ErrorResponse,
) : SdkException(defaultMessage(response), cause = null, mayHaveReachedServer = true) {
    /** Shortcut for `response.status`. */
    public val status: Status
        get() = response.status

    public companion object {
        /**
         * Reads [response] into an [ErrorResponse], closes [response], and returns the matching
         * [HttpException] subclass for its status code:
         *  - 4xx → matching [ClientErrorException] subclass (or [ClientErrorException] directly).
         *  - 5xx → matching [ServerErrorException] subclass (or [ServerErrorException] directly).
         *  - 1xx / 3xx → base [HttpException].
         *
         * Rejects any 2xx response with [IllegalArgumentException], leaving [response] open for
         * the caller to read or close.
         *
         * If reading or closing the error body failed with a non-cancellation [IOException], the
         * returned exception still reflects the HTTP status and carries that failure as a
         * suppressed throwable.
         *
         * @throws IllegalArgumentException if `response.status.isSuccessful` is `true`.
         * @throws CallCancelledException if the reading thread is interrupted.
         */
        @JvmStatic
        public fun from(response: Response): HttpException =
            try {
                fromInternal(response, call = null)
            } catch (io: IOException) {
                throw io.toSdkException(null)
            }

        @JvmSynthetic
        @Throws(IOException::class)
        internal fun from(
            response: Response,
            call: Call,
        ): HttpException = fromInternal(response, call)

        @Throws(IOException::class)
        private fun fromInternal(
            response: Response,
            call: Call?,
        ): HttpException {
            val status = response.status
            require(!status.isSuccessful) {
                "HttpException.from called with successful status ${status.code}; expected a non-2xx response"
            }
            val snapshot = ErrorResponse.readInternal(response, ErrorResponse.DEFAULT_MAX_BODY_BYTES, call)
            val exception = instantiate(snapshot)
            snapshot.bodyFailure?.let { exception.addSuppressed(it) }
            return exception
        }

        private fun instantiate(snapshot: ErrorResponse): HttpException =
            when (val status = snapshot.status) {
                Status.BAD_REQUEST -> BadRequestException(snapshot)
                Status.UNAUTHORIZED -> UnauthorizedException(snapshot)
                Status.FORBIDDEN -> ForbiddenException(snapshot)
                Status.NOT_FOUND -> NotFoundException(snapshot)
                Status.METHOD_NOT_ALLOWED -> MethodNotAllowedException(snapshot)
                Status.REQUEST_TIMEOUT -> RequestTimeoutException(snapshot)
                Status.CONFLICT -> ConflictException(snapshot)
                Status.GONE -> GoneException(snapshot)
                Status.PAYLOAD_TOO_LARGE -> PayloadTooLargeException(snapshot)
                Status.UNSUPPORTED_MEDIA_TYPE -> UnsupportedMediaTypeException(snapshot)
                Status.UNPROCESSABLE_ENTITY -> UnprocessableEntityException(snapshot)
                Status.TOO_MANY_REQUESTS -> TooManyRequestsException(snapshot)
                Status.INTERNAL_SERVER_ERROR -> InternalServerErrorException(snapshot)
                Status.BAD_GATEWAY -> BadGatewayException(snapshot)
                Status.SERVICE_UNAVAILABLE -> ServiceUnavailableException(snapshot)
                Status.GATEWAY_TIMEOUT -> GatewayTimeoutException(snapshot)
                else ->
                    when {
                        status.isClientError -> ClientErrorException(snapshot)
                        status.isServerError -> ServerErrorException(snapshot)
                        else -> HttpException(snapshot)
                    }
            }

        private fun defaultMessage(response: ErrorResponse): String {
            val statusText =
                response.status.name?.let { "HTTP ${response.status.code} $it" }
                    ?: "HTTP ${response.status.code}"
            return "$statusText: ${response.method.name} ${response.origin}"
        }
    }
}
