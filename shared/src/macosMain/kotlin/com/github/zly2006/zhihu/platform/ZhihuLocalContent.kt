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

import com.github.zly2006.zhihu.account.defaultNativeAccountStore
import com.github.zly2006.zhihu.core.ZhihuTarget
import com.github.zly2006.zhihu.data.DataHolder
import com.github.zly2006.zhihu.data.decodeArticleContentDetail
import com.github.zly2006.zhihu.data.zhihuContentDetailInclude
import com.github.zly2006.zhihu.data.zhihuContentDetailUrl
import com.github.zly2006.zhihu.navigation.Article
import com.github.zly2006.zhihu.navigation.ArticleType
import com.github.zly2006.zhihu.util.buildStructuredArticleExportDocument
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.cancellation.CancellationException

private const val MAX_EXPORT_BODY_CHARACTERS = 4 * 1024 * 1024
private const val MAX_UPSTREAM_DETAIL_BYTES = 16 * 1024 * 1024

internal suspend fun resolveNativeZhihuContent(target: ZhihuTarget): ZhihuLocalResult {
    val store = defaultNativeAccountStore
    val account = store.accountsState.value
    val accountId = account.activeAccountId
    if (accountId == null || !account.session.login) {
        return ZhihuLocalResult.Failed(ZhihuLocalResult.Error.LoginRequired)
    }
    val client = store.client

    fun accountIsCurrent(): Boolean =
        store.accountsState.value.let {
            it.activeAccountId == accountId && it.session.login && store.client === client
        }

    val destination = when (target) {
        is ZhihuTarget.Answer -> Article(
            type = ArticleType.Answer,
            id = target.answerId,
            questionId = target.questionId,
        )
        is ZhihuTarget.Article -> Article(type = ArticleType.Article, id = target.articleId)
    }
    val address = checkNotNull(zhihuContentDetailUrl(destination))
    val include = zhihuContentDetailInclude(destination)
    return try {
        client.readExportDetail(address, include) { response, transport ->
            if (!accountIsCurrent()) return@readExportDetail unavailable()
            if (response.status != HttpStatusCode.OK) return@readExportDetail bridgeFailure(response.status)
            val buffer = response.bodyAsChannel().readBuffer(MAX_UPSTREAM_DETAIL_BYTES + 1)
            if (buffer.size > MAX_UPSTREAM_DETAIL_BYTES) return@readExportDetail unavailable()
            val json = Json.parseToJsonElement(buffer.readByteArray().decodeToString(throwOnInvalidSequence = true)).jsonObject
            val content = decodeArticleContentDetail(destination, json)
            val fullBodyAvailable = when (content) {
                is DataHolder.Answer -> !content.contentNeedTruncated
                is DataHolder.Article -> !content.contentNeedTruncated
                else -> false
            }
            val document = buildStructuredArticleExportDocument(content)
            if (!fullBodyAvailable ||
                document == null ||
                document.sourceUrl != target.canonicalUrl() ||
                document.bodyHtml.length > MAX_EXPORT_BODY_CHARACTERS ||
                !accountIsCurrent()
            ) {
                return@readExportDetail unavailable()
            }
            val images = fetchZhihuLocalImages(document.bodyHtml, transport)
            if (!accountIsCurrent()) return@readExportDetail unavailable()
            ZhihuLocalResult.Found(document.copy(images = images))
        }
    } catch (cancelled: CancellationException) {
        if (!accountIsCurrent()) return unavailable()
        throw cancelled
    } catch (_: Exception) {
        unavailable()
    }
}

private fun unavailable(): ZhihuLocalResult.Failed = ZhihuLocalResult.Failed(ZhihuLocalResult.Error.Unavailable)

private fun bridgeFailure(status: HttpStatusCode): ZhihuLocalResult.Failed = ZhihuLocalResult.Failed(
    when (status) {
        HttpStatusCode.Unauthorized -> ZhihuLocalResult.Error.LoginRequired
        HttpStatusCode.Forbidden -> ZhihuLocalResult.Error.Restricted
        HttpStatusCode.NotFound, HttpStatusCode.Gone -> ZhihuLocalResult.Error.NotFound
        HttpStatusCode.TooManyRequests -> ZhihuLocalResult.Error.RateLimited
        else -> ZhihuLocalResult.Error.Unavailable
    },
)
