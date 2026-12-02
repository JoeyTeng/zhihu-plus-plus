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

package com.github.zly2006.zhihu.platform

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Element
import com.github.zly2006.zhihu.util.extractImageUrl
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private const val MAX_IMAGE_COUNT = 24
private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_TOTAL_IMAGE_BYTES = 16 * 1024 * 1024
private const val IMAGE_REQUEST_TIMEOUT_MILLIS = 5_000L
private const val IMAGE_PHASE_TIMEOUT_MILLIS = 20_000L

private val imageAttributes = listOf(
    "data-original",
    "data-actualsrc",
    "data-actual-src",
    "data-original-src",
    "data-origin-src",
    "data-backsrc",
    "data-croporisrc",
    "data-lazy-src",
    "data-src",
    "data-thumbnail",
    "data-default-watermark-src",
    "src",
)

private val publicImageHost = Regex("pic[a-z0-9]*\\.zhimg\\.com")
private val originalImageToken = Regex("v2-[A-Za-z0-9_.-]{1,250}")
private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "avif")

private data class ApprovedImageUrl(
    val requestUrl: String,
    val authenticated: Boolean,
)

private sealed interface ImageFetchResult {
    data class Bytes(
        val value: ByteArray,
    ) : ImageFetchResult

    data object Omitted : ImageFetchResult

    data object AuthorizationDenied : ImageFetchResult

    data object RateLimited : ImageFetchResult
}

private sealed interface ImageBodyRead {
    data class Complete(
        val bytes: ByteArray,
    ) : ImageBodyRead

    data object TooLarge : ImageBodyRead
}

/** Fetches only article images from the approved public Zhihu image CDN or explicit Zhihu image paths. */
@OptIn(ExperimentalEncodingApi::class)
internal suspend fun fetchZhihuLocalImages(
    bodyHtml: String,
    accountImageClient: HttpClient,
): Map<String, String> {
    val candidateGroups = collectImageCandidateGroups(bodyHtml)
    if (candidateGroups.isEmpty()) return emptyMap()

    val result = linkedMapOf<String, String>()
    var totalBytes = 0
    var requestCount = 0
    val fetchedByRequestUrl = mutableMapOf<String, ImageFetchResult>()
    val publicClient = runCatching {
        HttpClient(Darwin) {
            followRedirects = false
        }
    }.getOrNull()
    try {
        withTimeoutOrNull(IMAGE_PHASE_TIMEOUT_MILLIS) {
            imageGroups@ for (group in candidateGroups) {
                for ((rawUrl, approved) in group) {
                    val cached = fetchedByRequestUrl[approved.requestUrl]
                    val fetchResult = if (cached != null) {
                        cached
                    } else {
                        val remainingBytes = MAX_TOTAL_IMAGE_BYTES - totalBytes
                        if (remainingBytes <= 0 || requestCount >= MAX_IMAGE_COUNT) break@imageGroups
                        val client = if (approved.authenticated) accountImageClient else publicClient
                        if (client == null) continue
                        requestCount++

                        val downloaded = try {
                            withTimeoutOrNull(IMAGE_REQUEST_TIMEOUT_MILLIS) {
                                fetchImage(client, approved.requestUrl, minOf(MAX_IMAGE_BYTES, remainingBytes)) { bytesRead ->
                                    totalBytes += bytesRead
                                }
                            } ?: ImageFetchResult.Omitted
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            ImageFetchResult.Omitted
                        }
                        fetchedByRequestUrl[approved.requestUrl] = downloaded
                        downloaded
                    }

                    when (fetchResult) {
                        ImageFetchResult.AuthorizationDenied -> continue@imageGroups
                        ImageFetchResult.RateLimited -> break@imageGroups
                        ImageFetchResult.Omitted -> Unit
                        is ImageFetchResult.Bytes -> {
                            result[rawUrl] = Base64.Default.encode(fetchResult.value)
                            break
                        }
                    }
                }
            }
        }
    } finally {
        publicClient?.close()
    }

    return result
}

private fun collectImageCandidateGroups(bodyHtml: String): List<List<Pair<String, ApprovedImageUrl>>> {
    val document = Ksoup.parseBodyFragment(bodyHtml)
    val groups = mutableListOf<List<Pair<String, ApprovedImageUrl>>>()

    for (image in document.select("img")) {
        if (image.isInsideNonContentContainer()) continue
        val candidates = linkedMapOf<String, ApprovedImageUrl>()
        val token = image.attr("data-original-token")
        if (originalImageToken.matches(token)) {
            val originalUrl = checkNotNull(extractImageUrl { name -> if (name == "data-original-token") token else "" })
            approveImageUrl(originalUrl)?.let { candidates[originalUrl] = it }
        }
        for (attribute in imageAttributes) {
            if (!image.hasAttr(attribute)) continue
            val rawUrl = image.attr(attribute)
            if (rawUrl.isBlank() || candidates.containsKey(rawUrl)) continue
            val approved = approveImageUrl(rawUrl) ?: continue
            candidates[rawUrl] = approved
        }
        if (candidates.isNotEmpty()) groups += candidates.entries.map { it.key to it.value }
        if (groups.size >= MAX_IMAGE_COUNT) break
    }

    return groups
}

private fun Element.isInsideNonContentContainer(): Boolean {
    val ignoredTags = setOf("head", "noscript", "template", "script", "style", "iframe", "object", "svg")
    var ancestor: Element? = this
    while (ancestor != null) {
        if (ancestor.tagName().lowercase() in ignoredTags) return true
        ancestor = ancestor.parent()
    }
    return false
}

private fun approveImageUrl(rawUrl: String): ApprovedImageUrl? {
    if (rawUrl.length > 4096 || rawUrl.any { it.code !in 0x21..0x7e || it == '\\' }) return null
    val requestUrl = when {
        rawUrl.startsWith("https://") -> rawUrl
        rawUrl.startsWith("//") -> "https:$rawUrl"
        rawUrl.startsWith("/") -> "https://www.zhihu.com$rawUrl"
        else -> return null
    }

    val remainder = requestUrl.removePrefix("https://")
    val authority = remainder.takeWhile { it != '/' && it != '?' && it != '#' }
    val path = remainder.drop(authority.length).substringBefore('?').substringBefore('#')
    val parsed = runCatching { Url(requestUrl) }.getOrNull() ?: return null
    if (parsed.protocol.name != "https" || parsed.host != authority) return null

    return when {
        publicImageHost.matches(authority) -> ApprovedImageUrl(requestUrl, authenticated = false)
        authority == "www.zhihu.com" && path.hasRasterImageExtension() -> ApprovedImageUrl(requestUrl, authenticated = true)
        else -> null
    }
}

private fun String.hasRasterImageExtension(): Boolean {
    val extension = substringAfterLast('/', missingDelimiterValue = "").substringAfterLast('.', missingDelimiterValue = "")
    return extension.lowercase() in imageExtensions
}

private suspend fun fetchImage(
    client: HttpClient,
    url: String,
    maxBytes: Int,
    recordBytesRead: (Int) -> Unit,
): ImageFetchResult = client.prepareGet(url).execute { response ->
    if (response.status == HttpStatusCode.Unauthorized || response.status == HttpStatusCode.Forbidden) {
        return@execute ImageFetchResult.AuthorizationDenied
    }
    if (response.status == HttpStatusCode.TooManyRequests) return@execute ImageFetchResult.RateLimited
    if (!response.status.isSuccess()) return@execute ImageFetchResult.Omitted
    if (response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { it > maxBytes } == true) {
        return@execute ImageFetchResult.Omitted
    }

    when (val body = response.bodyAsChannel().readBytesWithin(maxBytes, recordBytesRead)) {
        ImageBodyRead.TooLarge -> ImageFetchResult.Omitted
        is ImageBodyRead.Complete -> {
            val bytes = body.bytes
            if (bytes.isNotEmpty() && bytes.hasRasterImageMagic()) {
                ImageFetchResult.Bytes(bytes)
            } else {
                ImageFetchResult.Omitted
            }
        }
    }
}

private suspend fun ByteReadChannel.readBytesWithin(
    maxBytes: Int,
    recordBytesRead: (Int) -> Unit,
): ImageBodyRead {
    val buffer = ByteArray(maxBytes)
    var size = 0
    while (true) {
        if (size == buffer.size) {
            return if (awaitContent(1)) ImageBodyRead.TooLarge else ImageBodyRead.Complete(buffer)
        }
        val count = readAvailable(buffer, size, buffer.size - size)
        when {
            count < 0 -> return ImageBodyRead.Complete(buffer.copyOf(size))
            count == 0 -> if (!awaitContent(1)) return ImageBodyRead.Complete(buffer.copyOf(size))
            else -> {
                size += count
                recordBytesRead(count)
            }
        }
    }
}

private fun ByteArray.hasRasterImageMagic(): Boolean =
    startsWithBytes(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) ||
        startsWithBytes(0xff, 0xd8, 0xff) ||
        startsWithBytes(0x47, 0x49, 0x46, 0x38, 0x37, 0x61) ||
        startsWithBytes(0x47, 0x49, 0x46, 0x38, 0x39, 0x61) ||
        (
            size >= 12 &&
                startsWithBytes(0x52, 0x49, 0x46, 0x46) &&
                this[8] == 'W'.code.toByte() &&
                this[9] == 'E'.code.toByte() &&
                this[10] == 'B'.code.toByte() &&
                this[11] == 'P'.code.toByte()
        ) ||
        hasAvifFileTypeBrand()

private fun ByteArray.hasAvifFileTypeBrand(): Boolean {
    if (size < 16 || !matchesBytesAt(4, 0x66, 0x74, 0x79, 0x70)) return false
    val boxSize =
        ((this[0].toInt() and 0xff).toLong() shl 24) or
            ((this[1].toInt() and 0xff).toLong() shl 16) or
            ((this[2].toInt() and 0xff).toLong() shl 8) or
            (this[3].toInt() and 0xff).toLong()
    if (boxSize < 16 || boxSize > size) return false
    if (isAvifBrandAt(8)) return true

    var offset = 16
    while (offset + 4 <= boxSize.toInt()) {
        if (isAvifBrandAt(offset)) return true
        offset += 4
    }
    return false
}

private fun ByteArray.isAvifBrandAt(offset: Int): Boolean =
    size >= offset + 4 &&
        this[offset] == 'a'.code.toByte() &&
        this[offset + 1] == 'v'.code.toByte() &&
        this[offset + 2] == 'i'.code.toByte() &&
        (this[offset + 3] == 'f'.code.toByte() || this[offset + 3] == 's'.code.toByte())

private fun ByteArray.matchesBytesAt(offset: Int, vararg values: Int): Boolean =
    size >= offset + values.size && values.indices.all { this[offset + it].toInt() and 0xff == values[it] }

private fun ByteArray.startsWithBytes(vararg values: Int): Boolean =
    size >= values.size && values.indices.all { this[it].toInt() and 0xff == values[it] }
