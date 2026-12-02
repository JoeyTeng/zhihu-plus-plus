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

package com.github.zly2006.zhihu.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.time.Instant

@Serializable
@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("kind")
sealed interface ZhihuTarget {
    /** Returns the canonical public URL, or null when this target has an invalid identity. */
    fun canonicalUrl(): String?

    @Serializable
    @SerialName("answer")
    data class Answer(
        @SerialName("question_id") val questionId: Long,
        @SerialName("answer_id") val answerId: Long,
    ) : ZhihuTarget {
        override fun canonicalUrl(): String? =
            if (questionId <= 0L || answerId <= 0L) {
                null
            } else {
                "https://www.zhihu.com/question/$questionId/answer/$answerId"
            }
    }

    @Serializable
    @SerialName("article")
    data class Article(
        @SerialName("article_id") val articleId: Long,
    ) : ZhihuTarget {
        override fun canonicalUrl(): String? =
            if (articleId <= 0L) {
                null
            } else {
                "https://zhuanlan.zhihu.com/p/$articleId"
            }
    }
}

@Serializable
data class ZhihuDetail(
    val source: ZhihuTarget,
    val title: String,
    @SerialName("body_html") val bodyHtml: String,
    val author: String? = null,
    @SerialName("published_at_epoch_seconds") val publishedAtEpochSeconds: Long? = null,
    @SerialName("updated_at_epoch_seconds") val updatedAtEpochSeconds: Long? = null,
    val images: Map<String, String> = emptyMap(),
    @SerialName("author_url") val authorUrl: String? = null,
    @SerialName("question_url") val questionUrl: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ZhihuDocument(
    val version: Int,
    @SerialName("source_url") val sourceUrl: String,
    val title: String,
    val author: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("body_html") val bodyHtml: String,
    val images: Map<String, String> = emptyMap(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("author_url") val authorUrl: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("question_url") val questionUrl: String? = null,
)

object ZhihuDocuments {
    private const val INVALID_INPUT_MESSAGE =
        "Invalid Zhihu input: expected a version 1 document or a valid detail object."

    private const val ANSWER_HOST = "www.zhihu.com"
    private const val BARE_ANSWER_HOST = "zhihu.com"
    private const val ARTICLE_HOST = "zhuanlan.zhihu.com"

    private val json = Json {
        prettyPrint = true
        explicitNulls = true
        encodeDefaults = true
    }

    fun fromDetail(detail: ZhihuDetail): ZhihuDocument? {
        val sourceUrl = detail.source.canonicalUrl() ?: return null
        if (detail.title.isBlank() || detail.bodyHtml.isBlank()) return null

        return ZhihuDocument(
            version = 1,
            sourceUrl = sourceUrl,
            title = detail.title,
            author = detail.author?.takeIf { it.isNotBlank() },
            publishedAt = detail.publishedAtEpochSeconds.toIsoUtcOrNull(),
            updatedAt = detail.updatedAtEpochSeconds.toIsoUtcOrNull(),
            bodyHtml = detail.bodyHtml,
            images = detail.images,
            authorUrl = detail.authorUrl?.takeIf(String::isNotBlank),
            questionUrl = detail.questionUrl?.takeIf(String::isNotBlank),
        )
    }

    fun parseUrl(url: String): ZhihuTarget? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val scheme = url.substring(0, schemeEnd)
        if (scheme.any { it.code > 127 } || !scheme.equals("https", ignoreCase = true)) return null

        val authorityStart = schemeEnd + 3
        val authorityEnd = indexOfAnyFrom(url, authorityStart, '/', '?', '#').let { index ->
            if (index < 0) url.length else index
        }
        val authority = url.substring(authorityStart, authorityEnd)
        if (authority.isEmpty() || '@' in authority || authority.any { it.code !in 33..126 }) return null

        val host = when {
            authority.equals(ANSWER_HOST, ignoreCase = true) ||
                authority.equals(BARE_ANSWER_HOST, ignoreCase = true) -> ANSWER_HOST
            authority.equals(ARTICLE_HOST, ignoreCase = true) -> ARTICLE_HOST
            else -> return null
        }

        val rawPath = if (authorityEnd < url.length && url[authorityEnd] == '/') {
            url.substring(authorityEnd)
        } else {
            ""
        }
        val pathEnd = indexOfAnyFrom(rawPath, 0, '?', '#').let { index ->
            if (index < 0) rawPath.length else index
        }
        val path = rawPath.substring(0, pathEnd).removeSuffix("/")
        if (path.endsWith('/')) return null
        val segments = path.split('/')

        return when {
            host == ANSWER_HOST && segments.size == 5 &&
                segments[0].isEmpty() && segments[1] == "question" && segments[3] == "answer" -> {
                val questionId = segments[2].toPositiveLongOrNull() ?: return null
                val answerId = segments[4].toPositiveLongOrNull() ?: return null
                ZhihuTarget.Answer(questionId, answerId)
            }

            host == ARTICLE_HOST && segments.size == 3 &&
                segments[0].isEmpty() && segments[1] == "p" -> {
                val articleId = segments[2].toPositiveLongOrNull() ?: return null
                ZhihuTarget.Article(articleId)
            }

            else -> null
        }
    }

    fun decodeInput(json: String): ZhihuDocument = try {
        val input = this.json.parseToJsonElement(json).jsonObject
        when {
            "version" in input -> decodeVersionOneDocument(input)
            "source" in input -> {
                val detail = this.json.decodeFromJsonElement<ZhihuDetail>(input)
                fromDetail(detail) ?: invalidInput()
            }

            else -> invalidInput()
        }
    } catch (exception: Exception) {
        throw IllegalArgumentException(INVALID_INPUT_MESSAGE, exception)
    }

    fun encode(document: ZhihuDocument): String = json.encodeToString(ZhihuDocument.serializer(), document)

    private fun decodeVersionOneDocument(input: kotlinx.serialization.json.JsonObject): ZhihuDocument {
        val version = input["version"] as? JsonPrimitive ?: invalidInput()
        if (version.isString || version.intOrNull != 1) invalidInput()
        val document = json.decodeFromJsonElement<ZhihuDocument>(input)
        val target = parseUrl(document.sourceUrl) ?: invalidInput()
        if (document.title.isBlank() || document.bodyHtml.isBlank()) invalidInput()
        return document.copy(sourceUrl = checkNotNull(target.canonicalUrl()))
    }

    private fun invalidInput(): Nothing = throw IllegalArgumentException(INVALID_INPUT_MESSAGE)

    private fun Long?.toIsoUtcOrNull(): String? {
        val seconds = this?.takeIf { it > 0L } ?: return null
        return try {
            Instant.fromEpochSeconds(seconds).toString()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun String.toPositiveLongOrNull(): Long? {
        if (isEmpty() || any { it !in '0'..'9' }) return null
        return toLongOrNull()?.takeIf { it > 0L }
    }

    private fun indexOfAnyFrom(value: String, startIndex: Int, vararg characters: Char): Int {
        for (index in startIndex until value.length) {
            if (value[index] in characters) return index
        }
        return -1
    }
}
