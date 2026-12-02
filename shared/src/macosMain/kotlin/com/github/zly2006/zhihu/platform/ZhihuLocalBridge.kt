/*
 * Zhihu++ - Free & Ad-Free Zhihu client for all platforms.
 * Copyright (C) 2024-2026, zly2006 <i@zly2006.me>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation (version 3 only).
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.github.zly2006.zhihu.platform

import com.github.zly2006.zhihu.core.ZhihuDocument
import com.github.zly2006.zhihu.core.ZhihuDocuments
import com.github.zly2006.zhihu.core.ZhihuTarget
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import platform.posix.O_CLOEXEC
import platform.posix.O_NOFOLLOW
import platform.posix.O_NONBLOCK
import platform.posix.O_RDONLY
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.S_IRUSR
import platform.posix.S_IWUSR
import platform.posix.close
import platform.posix.fstat
import platform.posix.getenv
import platform.posix.geteuid
import platform.posix.open
import platform.posix.read
import platform.posix.stat

internal sealed interface ZhihuLocalResult {
    data class Found(
        val document: ZhihuDocument,
    ) : ZhihuLocalResult

    data class Failed(
        val error: Error,
    ) : ZhihuLocalResult

    enum class Error {
        LoginRequired,
        Restricted,
        NotFound,
        RateLimited,
        Unavailable,
    }
}

/** Starts an authenticated loopback bridge when its token-file environment variable is set. */
internal fun startZhihuLocalBridge(resolve: suspend (ZhihuTarget) -> ZhihuLocalResult): AutoCloseable? {
    val tokenPath = getenv(TOKEN_FILE_ENV)?.toKString() ?: return null
    require(tokenPath.isNotBlank()) { "ZHIHU_EXPORT_TOKEN_FILE must name a token file" }
    val token = readLocalToken(tokenPath)
    val port = getenv(PORT_ENV)?.toKString()?.let(::parsePort) ?: DEFAULT_PORT
    val resolutionSlots = Semaphore(1)

    val server = embeddedServer(CIO, host = LOOPBACK_HOST, port = port) {
        routing {
            route(RESOLVE_PATH) {
                handle {
                    val call = call
                    if (call.request.httpMethod != HttpMethod.Post) {
                        call.respondError(HttpStatusCode.MethodNotAllowed, "method_not_allowed")
                        return@handle
                    }
                    if (!call.hasJsonUtf8ContentType()) {
                        call.respondError(HttpStatusCode.UnsupportedMediaType, "unsupported_media_type")
                        return@handle
                    }
                    if (!call.hasValidBearerToken(token)) {
                        call.response.headers.append(HttpHeaders.WWWAuthenticate, "Bearer")
                        call.respondError(HttpStatusCode.Unauthorized, "unauthorized")
                        return@handle
                    }

                    val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (contentLength != null && contentLength > MAX_REQUEST_BYTES) {
                        call.respondError(HttpStatusCode.PayloadTooLarge, "request_too_large")
                        return@handle
                    }
                    val requestBytes = try {
                        withTimeout(REQUEST_BODY_TIMEOUT_MILLIS) {
                            call.receiveChannel().readRequestBytes(MAX_REQUEST_BYTES)
                        }
                    } catch (_: TimeoutCancellationException) {
                        call.respondError(HttpStatusCode.RequestTimeout, "request_timeout")
                        return@handle
                    }
                    if (requestBytes == null) {
                        call.respondError(HttpStatusCode.PayloadTooLarge, "request_too_large")
                        return@handle
                    }
                    val target = requestBytes.parseResolveTarget()
                    if (target == null) {
                        call.respondError(HttpStatusCode.BadRequest, "invalid_request")
                        return@handle
                    }
                    if (!resolutionSlots.tryAcquire()) {
                        call.respondError(HttpStatusCode.ServiceUnavailable, "busy")
                        return@handle
                    }

                    try {
                        val result = try {
                            withTimeoutOrNull(RESOLUTION_TIMEOUT_MILLIS) { resolve(target) }
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            ZhihuLocalResult.Failed(ZhihuLocalResult.Error.Unavailable)
                        }

                        withTimeout(RESPONSE_TIMEOUT_MILLIS) {
                            call.respondWithExport(result)
                        }
                    } finally {
                        resolutionSlots.release()
                    }
                }
            }
        }
    }
    server.start(wait = false)

    return object : AutoCloseable {
        override fun close() {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 500)
        }
    }
}

private const val TOKEN_FILE_ENV = "ZHIHU_EXPORT_TOKEN_FILE"
private const val PORT_ENV = "ZHIHU_EXPORT_PORT"
private const val LOOPBACK_HOST = "127.0.0.1"
private const val DEFAULT_PORT = 18765
private const val RESOLVE_PATH = "/v1/resolve"
private const val MAX_REQUEST_BYTES = 4 * 1024
private const val MAX_RESPONSE_BYTES = 64 * 1024 * 1024
private const val REQUEST_BODY_TIMEOUT_MILLIS = 3_000L
private const val RESOLUTION_TIMEOUT_MILLIS = 40_000L
private const val RESPONSE_TIMEOUT_MILLIS = 10_000L

private fun parsePort(value: String): Int {
    val port = value.toIntOrNull()
    require(port != null && port in 1..65_535) { "ZHIHU_EXPORT_PORT must be between 1 and 65535" }
    return port
}

private fun readLocalToken(path: String): String {
    val descriptor = open(path, O_RDONLY or O_NOFOLLOW or O_CLOEXEC or O_NONBLOCK)
    require(descriptor >= 0) { "ZHIHU_EXPORT_TOKEN_FILE could not be opened safely" }

    try {
        memScoped {
            val info = alloc<stat>()
            require(fstat(descriptor, info.ptr) == 0) { "ZHIHU_EXPORT_TOKEN_FILE metadata could not be read" }
            require((info.st_mode.toInt() and S_IFMT) == S_IFREG) {
                "ZHIHU_EXPORT_TOKEN_FILE must be a regular file"
            }
            require(info.st_uid == geteuid()) { "ZHIHU_EXPORT_TOKEN_FILE must be owned by this user" }
            require((info.st_mode.toInt() and 0xFFF) == (S_IRUSR or S_IWUSR)) {
                "ZHIHU_EXPORT_TOKEN_FILE must have POSIX mode 0600"
            }
        }

        val bytes = ByteArray(TOKEN_BYTES + 2)
        var size = 0
        while (size < bytes.size) {
            val count = bytes.usePinned { pinned ->
                read(descriptor, pinned.addressOf(size), (bytes.size - size).convert())
            }
            require(count >= 0) { "ZHIHU_EXPORT_TOKEN_FILE could not be read" }
            if (count == 0L) break
            size += count.toInt()
        }
        val tokenSize = when {
            size == TOKEN_BYTES -> TOKEN_BYTES
            size == TOKEN_BYTES + 1 && bytes[TOKEN_BYTES] == '\n'.code.toByte() -> TOKEN_BYTES
            else -> throw IllegalArgumentException("ZHIHU_EXPORT_TOKEN_FILE must contain a 64-character hex token")
        }
        val token = bytes.decodeToString(endIndex = tokenSize)
        require(token.length == TOKEN_BYTES && token.all(Char::isHexDigit)) {
            "ZHIHU_EXPORT_TOKEN_FILE must contain a 64-character hex token"
        }
        return token
    } finally {
        close(descriptor)
    }
}

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f'

private suspend fun ByteReadChannel.readRequestBytes(maxBytes: Int): ByteArray? {
    val buffer = ByteArray(maxBytes + 1)
    var size = 0
    while (size < buffer.size) {
        val count = readAvailable(buffer, size, buffer.size - size)
        when {
            count < 0 -> return buffer.copyOf(size)
            count == 0 -> if (!awaitContent(1)) return buffer.copyOf(size)
            else -> size += count
        }
    }
    return null
}

private fun ByteArray.parseResolveTarget(): ZhihuTarget? {
    return try {
        val request = Json.parseToJsonElement(decodeToString(throwOnInvalidSequence = true)) as? JsonObject
            ?: return null
        if (request.keys != setOf("url")) return null
        val url = (request["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        ZhihuDocuments.parseUrl(url)
    } catch (_: Exception) {
        null
    }
}

private fun ApplicationCall.hasJsonUtf8ContentType(): Boolean {
    val rawValue = request.headers[HttpHeaders.ContentType] ?: return false
    val contentType = runCatching { ContentType.parse(rawValue) }.getOrNull() ?: return false
    return contentType.contentType.equals("application", ignoreCase = true) &&
        contentType.contentSubtype.equals("json", ignoreCase = true) &&
        contentType.parameter("charset")?.equals("utf-8", ignoreCase = true) != false
}

private fun ApplicationCall.hasValidBearerToken(token: String): Boolean {
    val authorization = request.headers[HttpHeaders.Authorization] ?: return false
    if (authorization.length != BEARER_PREFIX.length + TOKEN_BYTES ||
        !authorization.regionMatches(0, BEARER_PREFIX, 0, BEARER_PREFIX.length, ignoreCase = true)
    ) {
        return false
    }
    var difference = 0
    for (index in token.indices) {
        difference = difference or (token[index].code xor authorization[BEARER_PREFIX.length + index].code)
    }
    return difference == 0
}

private suspend fun ApplicationCall.respondError(status: HttpStatusCode, code: String) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    respondBytes("{\"error\":\"$code\"}".encodeToByteArray(), ContentType.Application.Json, status)
}

private suspend fun ApplicationCall.respondWithExport(result: ZhihuLocalResult?) {
    when (result) {
        null -> respondError(HttpStatusCode.GatewayTimeout, "timeout")
        is ZhihuLocalResult.Found -> {
            val responseBytes = ZhihuDocuments.encode(result.document).encodeToByteArray()
            if (responseBytes.size > MAX_RESPONSE_BYTES) {
                respondError(HttpStatusCode.BadGateway, "response_too_large")
                return
            }
            response.headers.append(HttpHeaders.CacheControl, "no-store")
            respondBytes(responseBytes, ContentType.Application.Json)
        }

        is ZhihuLocalResult.Failed -> {
            val (status, message) = result.error.toHttpError()
            respondError(status, message)
        }
    }
}

private fun ZhihuLocalResult.Error.toHttpError(): Pair<HttpStatusCode, String> =
    when (this) {
        ZhihuLocalResult.Error.LoginRequired -> HttpStatusCode.Unauthorized to "login_required"
        ZhihuLocalResult.Error.Restricted -> HttpStatusCode.Forbidden to "restricted"
        ZhihuLocalResult.Error.NotFound -> HttpStatusCode.NotFound to "not_found"
        ZhihuLocalResult.Error.RateLimited -> HttpStatusCode.TooManyRequests to "rate_limited"
        ZhihuLocalResult.Error.Unavailable -> HttpStatusCode.ServiceUnavailable to "unavailable"
    }

private const val TOKEN_BYTES = 64
private const val BEARER_PREFIX = "Bearer "
