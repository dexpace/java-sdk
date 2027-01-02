/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

// Category parents and concrete HTTP status exception subclasses.
//
// `ClientErrorException` is the parent of every 4xx exception (and the concrete class used for 4xx
// codes without a dedicated subclass); `ServerErrorException` is the parent of every 5xx exception
// (and the concrete class used for 5xx codes without a dedicated subclass). Every class is `open`
// with one constructor taking an `ErrorResponse` so generated code can derive typed error classes.

/**
 * Base exception for all `4xx` client-error responses, and concrete class for 4xx codes without a
 * dedicated subclass (such as 402, 406, 411, 414, 416–418, 421, 423–428, 431, 451).
 */
public open class ClientErrorException(
    response: ErrorResponse,
) : HttpException(response)

/**
 * Base exception for all `5xx` server-error responses, and concrete class for 5xx codes without a
 * dedicated subclass (such as 501, 505–511).
 */
public open class ServerErrorException(
    response: ErrorResponse,
) : HttpException(response)

/** `400 Bad Request`. The server cannot process the request due to a client error. */
public open class BadRequestException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `401 Unauthorized`. The request lacks valid authentication credentials. */
public open class UnauthorizedException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `403 Forbidden`. The server understood the request but refuses to authorize it. */
public open class ForbiddenException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `404 Not Found`. The server has no current representation of the target resource. */
public open class NotFoundException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `405 Method Not Allowed`. The request method is not supported by the target resource. */
public open class MethodNotAllowedException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `408 Request Timeout`. The server timed out waiting for the request. */
public open class RequestTimeoutException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `409 Conflict`. The request conflicts with the current state of the target resource. */
public open class ConflictException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `410 Gone`. The target resource is no longer available at the origin server. */
public open class GoneException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `413 Payload Too Large`. The request payload exceeds the server's size limit. */
public open class PayloadTooLargeException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `415 Unsupported Media Type`. The server refuses the request payload's media format. */
public open class UnsupportedMediaTypeException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `422 Unprocessable Entity`. The request syntax is valid but its semantics could not be processed. */
public open class UnprocessableEntityException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `429 Too Many Requests`. The caller has sent too many requests in a given amount of time. */
public open class TooManyRequestsException(
    response: ErrorResponse,
) : ClientErrorException(response)

/** `500 Internal Server Error`. Generic server-side failure with no more specific status code. */
public open class InternalServerErrorException(
    response: ErrorResponse,
) : ServerErrorException(response)

/** `502 Bad Gateway`. An intermediary received an invalid response from an upstream server. */
public open class BadGatewayException(
    response: ErrorResponse,
) : ServerErrorException(response)

/** `503 Service Unavailable`. The server is currently unable to handle the request. */
public open class ServiceUnavailableException(
    response: ErrorResponse,
) : ServerErrorException(response)

/** `504 Gateway Timeout`. An intermediary did not receive a timely response from an upstream server. */
public open class GatewayTimeoutException(
    response: ErrorResponse,
) : ServerErrorException(response)
