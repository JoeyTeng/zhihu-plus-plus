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

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZhihuDocumentsTest {
    @Test
    fun encodePreservesTheVersionOneExportSchemaAndExplicitNulls() {
        val document = ZhihuDocument(
            version = 1,
            sourceUrl = "https://www.zhihu.com/question/2001/answer/2002",
            title = "回答问题",
            author = null,
            publishedAt = null,
            updatedAt = "2024-03-09T16:10:00Z",
            bodyHtml = "<p>原始回答正文</p>",
            images = mapOf("cover" to "https://pic.example/cover.jpg"),
        )

        val encoded = ZhihuDocuments.encode(document)
        val json = Json.parseToJsonElement(encoded).jsonObject

        assertTrue(encoded.startsWith("{\n"))
        assertEquals(
            listOf("version", "source_url", "title", "author", "published_at", "updated_at", "body_html", "images"),
            json.keys.toList(),
        )
        assertEquals(1, json.getValue("version").jsonPrimitive.content.toInt())
        assertEquals(document.sourceUrl, json.getValue("source_url").jsonPrimitive.content)
        assertEquals(JsonNull, json.getValue("author"))
        assertEquals(JsonNull, json.getValue("published_at"))
        assertEquals(document.updatedAt, json.getValue("updated_at").jsonPrimitive.content)
        assertEquals(document.bodyHtml, json.getValue("body_html").jsonPrimitive.content)
        assertEquals(document, ZhihuDocuments.decodeInput(encoded))
    }

    @Test
    fun detailTargetsKeepBothIdentityFormsAndLargeLongIds() {
        val answer = ZhihuTarget.Answer(Long.MAX_VALUE, 9_223_372_036_854_775_806L)
        val answerJson = Json.encodeToString(
            ZhihuDetail.serializer(),
            detail(source = answer),
        )
        val encodedSource = Json.parseToJsonElement(answerJson).jsonObject.getValue("source").jsonObject

        assertEquals(listOf("kind", "question_id", "answer_id"), encodedSource.keys.toList())
        assertEquals("answer", encodedSource.getValue("kind").jsonPrimitive.content)
        assertEquals(Long.MAX_VALUE.toString(), encodedSource.getValue("question_id").jsonPrimitive.content)
        assertEquals("9223372036854775806", encodedSource.getValue("answer_id").jsonPrimitive.content)
        assertEquals(
            "https://www.zhihu.com/question/${Long.MAX_VALUE}/answer/9223372036854775806",
            answer.canonicalUrl(),
        )

        val article = ZhihuTarget.Article(Long.MAX_VALUE)
        val articleJson = Json.encodeToString(
            ZhihuDetail.serializer(),
            detail(source = article),
        )
        val encodedArticle = Json.parseToJsonElement(articleJson).jsonObject.getValue("source").jsonObject

        assertEquals(listOf("kind", "article_id"), encodedArticle.keys.toList())
        assertEquals("article", encodedArticle.getValue("kind").jsonPrimitive.content)
        assertEquals(Long.MAX_VALUE.toString(), encodedArticle.getValue("article_id").jsonPrimitive.content)
        assertEquals("https://zhuanlan.zhihu.com/p/${Long.MAX_VALUE}", article.canonicalUrl())
    }

    @Test
    fun fromDetailPreservesContentAndMapsTimesToUtc() {
        val detail = detail(
            source = ZhihuTarget.Answer(2001L, 2002L),
            title = " 标题 ",
            bodyHtml = " <p>原样 HTML</p> ",
            author = " \t ",
            publishedAtEpochSeconds = 1_710_000_000L,
            updatedAtEpochSeconds = 0L,
            images = mapOf("inline" to "https://pic.example/image.png"),
        )

        assertEquals(
            ZhihuDocument(
                version = 1,
                sourceUrl = "https://www.zhihu.com/question/2001/answer/2002",
                title = " 标题 ",
                author = null,
                publishedAt = "2024-03-09T16:00:00Z",
                updatedAt = null,
                bodyHtml = " <p>原样 HTML</p> ",
                images = mapOf("inline" to "https://pic.example/image.png"),
            ),
            ZhihuDocuments.fromDetail(detail),
        )

        assertNull(ZhihuDocuments.fromDetail(detail.copy(source = ZhihuTarget.Answer(0L, 2002L))))
        assertNull(ZhihuDocuments.fromDetail(detail.copy(source = ZhihuTarget.Article(-1L))))
        assertNull(ZhihuDocuments.fromDetail(detail.copy(title = " \n ")))
        assertNull(ZhihuDocuments.fromDetail(detail.copy(bodyHtml = "\t")))
    }

    @Test
    fun parseUrlAcceptsOnlyCanonicalZhihuTargetsAndStripsQueryAndFragment() {
        val answerUrl = "https://www.zhihu.com/question/9223372036854775807/answer/2?utm_source=test#answer"
        val articleUrl = "https://zhuanlan.zhihu.com/p/9223372036854775807?share=1#section"
        val answerAlias = "https://zhihu.com/question/1/answer/2/?from=share#answer"

        assertEquals(
            ZhihuTarget.Answer(Long.MAX_VALUE, 2L),
            ZhihuDocuments.parseUrl(answerUrl),
        )
        assertEquals(
            "https://www.zhihu.com/question/9223372036854775807/answer/2",
            ZhihuDocuments.parseUrl(answerUrl)?.canonicalUrl(),
        )
        assertEquals(
            ZhihuTarget.Article(Long.MAX_VALUE),
            ZhihuDocuments.parseUrl(articleUrl),
        )
        assertEquals(
            "https://zhuanlan.zhihu.com/p/9223372036854775807",
            ZhihuDocuments.parseUrl(articleUrl)?.canonicalUrl(),
        )
        assertEquals(
            ZhihuTarget.Answer(1L, 2L),
            ZhihuDocuments.parseUrl(answerAlias),
        )
        assertEquals(
            ZhihuTarget.Article(1001L),
            ZhihuDocuments.parseUrl("https://zhuanlan.zhihu.com/p/1001/"),
        )

        listOf(
            "http://www.zhihu.com/question/1/answer/2",
            "http\u017F://www.zhihu.com/question/1/answer/2",
            "https://www.zh\u0131hu.com/question/1/answer/2",
            "https://evil.example/question/1/answer/2",
            "https://www.zhihu.com.evil.example/question/1/answer/2",
            "https://www.zhihu.com@evil.example/question/1/answer/2",
            "https://evil.example@www.zhihu.com/question/1/answer/2",
            "https://www.zhihu.com:443/question/1/answer/2",
            "https://www.zhihu.com/question/0/answer/2",
            "https://www.zhihu.com/question/-1/answer/2",
            "https://www.zhihu.com/question/9223372036854775808/answer/2",
            "https://www.zhihu.com/question/1/answer/2/extra",
            "https://zhuanlan.zhihu.com/question/1/answer/2",
            "https://zhuanlan.zhihu.com/p/0",
            "https://zhuanlan.zhihu.com/p/9223372036854775808",
        ).forEach { url ->
            assertNull(ZhihuDocuments.parseUrl(url), url)
        }
    }

    @Test
    fun decodeInputAcceptsV1DocumentsAndDetailDtosWithOneDiagnosticForInvalidInput() {
        val document = ZhihuDocument(
            version = 1,
            sourceUrl = "https://zhuanlan.zhihu.com/p/1001?share=1",
            title = "专栏文章",
            author = "作者",
            publishedAt = null,
            updatedAt = null,
            bodyHtml = "<p>正文</p>",
            images = emptyMap(),
        )
        val detail = detail(
            source = ZhihuTarget.Article(1001L),
            title = "专栏文章",
            bodyHtml = "<p>正文</p>",
            author = "作者",
        )
        val expectedDetailDocument = document.copy(sourceUrl = "https://zhuanlan.zhihu.com/p/1001")

        assertEquals(
            expectedDetailDocument,
            ZhihuDocuments.decodeInput(ZhihuDocuments.encode(document)),
        )
        assertEquals(
            expectedDetailDocument,
            ZhihuDocuments.decodeInput(Json.encodeToString(ZhihuDetail.serializer(), detail)),
        )

        val minimalV1 =
            """
            {
              "version": 1,
              "source_url": "https://www.zhihu.com/question/1/answer/2",
              "title": "Minimal",
              "body_html": "<p>Body</p>"
            }
            """.trimIndent()
        val decodedMinimal = ZhihuDocuments.decodeInput(minimalV1)
        assertEquals(null, decodedMinimal.author)
        assertEquals(null, decodedMinimal.publishedAt)
        assertEquals(null, decodedMinimal.updatedAt)
        assertEquals(emptyMap(), decodedMinimal.images)

        val minimalEncoded = Json.parseToJsonElement(ZhihuDocuments.encode(decodedMinimal)).jsonObject
        assertEquals(JsonNull, minimalEncoded.getValue("author"))
        assertEquals(JsonNull, minimalEncoded.getValue("published_at"))
        assertEquals(JsonNull, minimalEncoded.getValue("updated_at"))
        assertTrue(minimalEncoded.getValue("images").jsonObject.isEmpty())

        val unknownVersion = ZhihuDocuments.encode(document.copy(version = 2))
        val unknownVersionFailure = assertFailsWith<IllegalArgumentException> {
            ZhihuDocuments.decodeInput(unknownVersion)
        }
        assertEquals(INVALID_INPUT_MESSAGE, unknownVersionFailure.message)

        val malformedFailure = assertFailsWith<IllegalArgumentException> {
            ZhihuDocuments.decodeInput("[]")
        }
        assertEquals(INVALID_INPUT_MESSAGE, malformedFailure.message)
    }

    private fun detail(
        source: ZhihuTarget = ZhihuTarget.Answer(1L, 2L),
        title: String = "标题",
        bodyHtml: String = "<p>正文</p>",
        author: String? = null,
        publishedAtEpochSeconds: Long? = null,
        updatedAtEpochSeconds: Long? = null,
        images: Map<String, String> = emptyMap(),
    ) = ZhihuDetail(
        source = source,
        title = title,
        bodyHtml = bodyHtml,
        author = author,
        publishedAtEpochSeconds = publishedAtEpochSeconds,
        updatedAtEpochSeconds = updatedAtEpochSeconds,
        images = images,
    )

    private companion object {
        const val INVALID_INPUT_MESSAGE =
            "Invalid Zhihu input: expected a version 1 document or a valid detail object."
    }
}
