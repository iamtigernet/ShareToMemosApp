package com.example.sharetomemos.network

import android.util.Base64
import com.example.sharetomemos.data.MemosApiProfile
import com.example.sharetomemos.data.MemosPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class MemosResult(
    val success: Boolean,
    val message: String,
    val usedEndpoint: String? = null
)

data class XPostResult(
    val formattedText: String,
    val imageUrls: List<String>,
    val threadCount: Int = 1
)

private data class UploadedMedia(
    val index: Int,
    val filename: String,
    val name: String? = null,
    val legacyId: Long? = null,
    val isAttachmentApi: Boolean = true
) {
    fun inlineMarkdownPath(): String? {
        return when {
            !name.isNullOrBlank() -> "/file/$name/$filename"
            legacyId != null -> "/o/r/$legacyId/$filename"
            else -> null
        }
    }
}

private data class ParsedTweet(
    val id: String,
    val text: String,
    val authorName: String,
    val authorHandle: String,
    val url: String,
    val imageUrls: List<String>,
    val isArticle: Boolean = false
)

object MemosClient {

    private val PLACEHOLDER_REGEX = Regex("\\[\\[IMG_(\\d+)]]")

    suspend fun createMemo(
        prefs: MemosPrefs,
        content: String,
        visibility: String = prefs.defaultVisibility,
        imageUrls: List<String> = emptyList(),
        inlineImages: Boolean = prefs.inlineImagesInBody
    ): MemosResult = withContext(Dispatchers.IO) {
        val baseUrl = prefs.serverUrl.trim().trimEnd('/')
        val token = prefs.accessToken.trim()

        if (baseUrl.isEmpty() || token.isEmpty()) {
            return@withContext MemosResult(false, "请先在「Memos 速享」主界面配置服务器地址与 Token")
        }
        if (content.isBlank()) {
            return@withContext MemosResult(false, "发送内容不能为空")
        }

        val candidates = buildEndpointOrder(prefs)
        var lastError = "未知错误"

        for (endpoint in candidates) {
            val uploaded = if (imageUrls.isNotEmpty()) {
                uploadImagesForEndpoint(baseUrl, token, endpoint, imageUrls)
            } else {
                emptyList()
            }

            val finalContent = resolveImagePlaceholders(content, uploaded, inlineImages)
            val bodyJson = buildRequestBody(endpoint, finalContent, visibility, uploaded)
            val attempt = sendJson("POST", "$baseUrl$endpoint", token, bodyJson, useBearer = true)

            if (attempt.first in 200..299) {
                if (prefs.apiProfile == MemosApiProfile.AUTO) {
                    prefs.cachedEndpoint = endpoint
                }
                val attachNote = if (uploaded.isNotEmpty()) {
                    linkAttachmentsIfNeeded(baseUrl, token, endpoint, attempt.second, uploaded)
                    if (inlineImages) "（含 ${uploaded.size} 张图文混排附件）" else "（含 ${uploaded.size} 张图片附件）"
                } else if (imageUrls.isNotEmpty()) {
                    "（图片附件上传失败，仅保存文字）"
                } else {
                    ""
                }
                return@withContext MemosResult(true, "已保存到 Memos$attachNote", endpoint)
            }

            if (endpoint == "/api/v1/memo" && attempt.first in listOf(401, 403)) {
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val openIdAttempt = sendJson(
                    "POST",
                    "$baseUrl$endpoint?openId=$encodedToken",
                    token,
                    bodyJson,
                    useBearer = false
                )
                if (openIdAttempt.first in 200..299) {
                    if (prefs.apiProfile == MemosApiProfile.AUTO) {
                        prefs.cachedEndpoint = endpoint
                    }
                    val attachNote = if (uploaded.isNotEmpty()) "（含 ${uploaded.size} 张图片附件）" else ""
                    return@withContext MemosResult(true, "已保存到 Memos$attachNote", endpoint)
                }
            }

            lastError = "HTTP ${attempt.first}: ${attempt.second}"
            if (attempt.first !in listOf(404, 405, 410)) {
                return@withContext MemosResult(false, lastError)
            }
        }

        MemosResult(false, "所有 API 版本均未匹配：$lastError")
    }

    private fun resolveImagePlaceholders(
        rawContent: String,
        uploaded: List<UploadedMedia>,
        inlineImages: Boolean
    ): String {
        val byIndex = uploaded.associateBy { it.index }
        val replaced = PLACEHOLDER_REGEX.replace(rawContent) { match ->
            val idx = match.groupValues[1].toIntOrNull()
            if (inlineImages && idx != null) {
                val path = byIndex[idx]?.inlineMarkdownPath()
                if (path != null) "![image]($path)" else ""
            } else {
                ""
            }
        }
        return replaced
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    suspend fun testConnection(prefs: MemosPrefs): MemosResult = withContext(Dispatchers.IO) {
        val baseUrl = prefs.serverUrl.trim().trimEnd('/')
        val token = prefs.accessToken.trim()
        if (baseUrl.isEmpty() || token.isEmpty()) {
            return@withContext MemosResult(false, "请填写服务器地址和 Token")
        }

        val probeEndpoints = listOf(
            "/api/memos?pageSize=1" to "/api/memos",
            "/api/v1/memos?pageSize=1" to "/api/v1/memos",
            "/api/v1/memo?limit=1" to "/api/v1/memo"
        )

        var lastError = "无法连接服务器"
        for ((queryPath, postPath) in probeEndpoints) {
            val res = getJson("$baseUrl$queryPath", token)
            if (res.first in 200..299) {
                prefs.cachedEndpoint = postPath
                return@withContext MemosResult(true, "连接成功，已适配端点 $postPath", postPath)
            }
            if (postPath == "/api/v1/memo" && res.first in listOf(401, 403)) {
                val encoded = URLEncoder.encode(token, "UTF-8")
                val openIdRes = getJson("$baseUrl$postPath?openId=$encoded&limit=1", null)
                if (openIdRes.first in 200..299) {
                    prefs.cachedEndpoint = postPath
                    return@withContext MemosResult(true, "连接成功 (兼容 0.15~0.21 openId)", postPath)
                }
            }
            lastError = "HTTP ${res.first}: ${res.second}"
            if (res.first !in listOf(404, 405, 410)) {
                return@withContext MemosResult(false, "鉴权或网络异常 ($lastError)")
            }
        }
        MemosResult(false, "探测失败：$lastError")
    }

    suspend fun tryExpandXPost(
        rawText: String,
        translateToZh: Boolean = true,
        unrollThread: Boolean = true,
        maxImages: Int = 4,
        inlineImages: Boolean = true
    ): XPostResult? = withContext(Dispatchers.IO) {
        val regex = Regex("https?://(?:x\\.com|twitter\\.com)/([A-Za-z0-9_]+)/status/(\\d+)")
        val match = regex.find(rawText) ?: return@withContext null
        val user = match.groupValues[1]
        val statusId = match.groupValues[2]
        val fallbackUrl = "https://x.com/$user/status/$statusId"
        val limit = maxImages.coerceIn(1, 30)

        if (unrollThread) {
            val threadPosts = fetchThreadPosts(statusId, user, translateToZh, inlineImages)
            if (threadPosts != null && threadPosts.isNotEmpty()) {
                val first = threadPosts.first()
                val authorName = first.authorName
                val authorHandle = first.authorHandle.ifBlank { user }
                val rootUrl = first.url.ifBlank { fallbackUrl }

                val collectedImages = mutableListOf<String>()
                val mergedSegments = mutableListOf<String>()

                for (post in threadPosts) {
                    if (post.isArticle) {
                        val remapped = remapArticlePlaceholders(post.text, post.imageUrls, collectedImages, limit, inlineImages)
                        if (remapped.isNotBlank()) mergedSegments.add(remapped)
                    } else {
                        val segBuilder = StringBuilder()
                        if (post.text.isNotBlank()) segBuilder.append(post.text)
                        val addedIndices = mutableListOf<Int>()
                        for (url in post.imageUrls) {
                            val existing = collectedImages.indexOf(url)
                            if (existing >= 0) {
                                addedIndices.add(existing + 1)
                            } else if (collectedImages.size < limit) {
                                collectedImages.add(url)
                                addedIndices.add(collectedImages.size)
                            }
                        }
                        if (inlineImages && addedIndices.isNotEmpty()) {
                            for (idx in addedIndices) {
                                if (segBuilder.isNotEmpty()) segBuilder.append("\n\n")
                                segBuilder.append("[[IMG_$idx]]")
                            }
                        }
                        if (segBuilder.isNotEmpty()) mergedSegments.add(segBuilder.toString())
                    }
                }

                val mergedBody = mergedSegments.joinToString("\n\n")
                if (mergedBody.isNotBlank() || collectedImages.isNotEmpty()) {
                    val formatted = buildString {
                        if (mergedBody.isNotBlank()) {
                            append(mergedBody)
                            append("\n\n")
                        }
                        if (authorName.isNotBlank()) {
                            append("**$authorName** (@$authorHandle)\n")
                        }
                        append(rootUrl)
                    }
                    return@withContext XPostResult(formatted, collectedImages, threadPosts.size)
                }
            }
        }

        var single = fetchSingleTweet(user, statusId, translateToZh, inlineImages) ?: return@withContext null
        if (translateToZh && single.text.isNotBlank() && !isMostlyChinese(single.text)) {
            val fallback = translatePreservingPlaceholders(single.text)
            if (!fallback.isNullOrBlank()) {
                single = single.copy(text = fallback)
            }
        }

        val collectedImages = mutableListOf<String>()
        val bodyText = if (single.isArticle) {
            remapArticlePlaceholders(single.text, single.imageUrls, collectedImages, limit, inlineImages)
        } else {
            val sb = StringBuilder()
            if (single.text.isNotBlank()) sb.append(single.text)
            val added = mutableListOf<Int>()
            for (url in single.imageUrls) {
                if (collectedImages.size < limit && url !in collectedImages) {
                    collectedImages.add(url)
                    added.add(collectedImages.size)
                }
            }
            if (inlineImages && added.isNotEmpty()) {
                for (idx in added) {
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append("[[IMG_$idx]]")
                }
            }
            sb.toString()
        }

        if (bodyText.isNotBlank() || collectedImages.isNotEmpty()) {
            val formatted = buildString {
                if (bodyText.isNotBlank()) {
                    append(bodyText)
                    append("\n\n")
                }
                if (single.authorName.isNotBlank()) {
                    append("**${single.authorName}** (@${single.authorHandle.ifBlank { user }})\n")
                }
                append(single.url.ifBlank { fallbackUrl })
            }
            XPostResult(formatted, collectedImages, 1)
        } else null
    }

    private fun remapArticlePlaceholders(
        articleText: String,
        articleImages: List<String>,
        globalImages: MutableList<String>,
        limit: Int,
        inlineImages: Boolean
    ): String {
        val localToGlobal = mutableMapOf<Int, Int>()
        articleImages.forEachIndexed { idx, url ->
            val localId = idx + 1
            val existing = globalImages.indexOf(url)
            if (existing >= 0) {
                localToGlobal[localId] = existing + 1
            } else if (globalImages.size < limit) {
                globalImages.add(url)
                localToGlobal[localId] = globalImages.size
            }
        }
        val replaced = PLACEHOLDER_REGEX.replace(articleText) { m ->
            val localId = m.groupValues[1].toIntOrNull()
            val globalId = if (localId != null) localToGlobal[localId] else null
            if (inlineImages && globalId != null) "[[IMG_$globalId]]" else ""
        }
        return replaced.replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    private suspend fun fetchThreadPosts(
        statusId: String,
        fallbackUser: String,
        translateToZh: Boolean,
        inlineImages: Boolean
    ): List<ParsedTweet>? = coroutineScope {
        val apiUrl = "https://api.fxtwitter.com/2/thread/$statusId"
        val res = getJsonWithUa(apiUrl) ?: return@coroutineScope null
        val json = runCatching { JSONObject(res) }.getOrNull() ?: return@coroutineScope null

        val rawArray = json.optJSONArray("thread")
            ?: json.optJSONArray("statuses")
            ?: json.optJSONArray("results")
            ?: return@coroutineScope null

        if (rawArray.length() == 0) return@coroutineScope null

        val parsed = mutableListOf<ParsedTweet>()
        for (i in 0 until minOf(rawArray.length(), 25)) {
            val item = rawArray.optJSONObject(i) ?: continue
            val statusObj = item.optJSONObject("status")
                ?: item.optJSONObject("tweet")
                ?: item
            parsed.add(parseTweetObject(statusObj, fallbackUser, translateToZh, inlineImages))
        }

        if (parsed.isEmpty()) return@coroutineScope null

        if (translateToZh) {
            val translatedList = parsed.map { post ->
                async {
                    if (post.text.isNotBlank() && !isMostlyChinese(post.text)) {
                        val handle = post.authorHandle.ifBlank { fallbackUser }
                        var candidate = if (!post.isArticle && post.id.isNotBlank()) {
                            fetchSingleTweet(handle, post.id, true, inlineImages)?.text
                                ?: fetchSingleTweet(handle, post.id, true, inlineImages)?.text
                        } else null
                        if (candidate.isNullOrBlank() || !isMostlyChinese(candidate)) {
                            val fallback = translatePreservingPlaceholders(post.text)
                            if (!fallback.isNullOrBlank()) {
                                candidate = fallback
                            }
                        }
                        if (!candidate.isNullOrBlank()) post.copy(text = candidate) else post
                    } else {
                        post
                    }
                }
            }.awaitAll()
            return@coroutineScope translatedList
        }

        parsed
    }

    private fun fetchSingleTweet(
        user: String,
        statusId: String,
        translateToZh: Boolean,
        inlineImages: Boolean
    ): ParsedTweet? {
        val langSuffix = if (translateToZh) "/zh" else ""
        val v1Url = "https://api.fxtwitter.com/$user/status/$statusId$langSuffix"
        val v1Body = getJsonWithUa(v1Url)
        val v1Tweet = v1Body?.let { b ->
            runCatching { JSONObject(b) }.getOrNull()?.let { it.optJSONObject("tweet") ?: it.optJSONObject("status") }
        }
        if (v1Tweet != null) {
            val parsedV1 = parseTweetObject(v1Tweet, user, translateToZh, inlineImages)
            if (parsedV1.text.isNotBlank() || parsedV1.imageUrls.isNotEmpty()) {
                return parsedV1
            }
        }
        val v2Url = "https://api.fxtwitter.com/2/status/$statusId"
        val v2Body = getJsonWithUa(v2Url) ?: return null
        val v2Tweet = runCatching { JSONObject(v2Body) }.getOrNull()?.let {
            it.optJSONObject("status") ?: it.optJSONObject("tweet")
        } ?: return null
        return parseTweetObject(v2Tweet, user, translateToZh, inlineImages)
    }

    private fun parseTweetObject(
        tweet: JSONObject,
        fallbackUser: String,
        translateToZh: Boolean,
        inlineImages: Boolean
    ): ParsedTweet {
        val id = tweet.optString("id").orEmpty()
        val authorObj = tweet.optJSONObject("author")
        val authorName = authorObj?.optString("name").orEmpty()
        val authorHandle = authorObj?.optString("screen_name").orEmpty().ifBlank { fallbackUser }
        val url = tweet.optString("url").orEmpty()
            .replace("https://twitter.com/", "https://x.com/")

        val articleObj = tweet.optJSONObject("article")
        if (articleObj != null) {
            val (articleText, articleImages) = extractArticleWithInlineImages(articleObj, inlineImages)
            if (articleText.isNotBlank() || articleImages.isNotEmpty()) {
                return ParsedTweet(id, articleText, authorName, authorHandle, url, articleImages, isArticle = true)
            }
        }

        val translated = tweet.optJSONObject("translation")?.optString("text").orEmpty()
        val rawText = tweet.optJSONObject("raw_text")?.optString("text").orEmpty()
        val original = tweet.optString("text").orEmpty().ifBlank { rawText }
        val text = if (translateToZh && translated.isNotBlank()) translated else original
        val imageUrls = extractStandardMediaUrls(tweet)
        return ParsedTweet(id, text, authorName, authorHandle, url, imageUrls, isArticle = false)
    }

    private fun extractArticleWithInlineImages(
        article: JSONObject,
        inlineImages: Boolean
    ): Pair<String, List<String>> {
        val images = mutableListOf<String>()
        fun registerImage(url: String): Int {
            val existing = images.indexOf(url)
            return if (existing >= 0) {
                existing + 1
            } else {
                images.add(url)
                images.size
            }
        }

        // Build mediaId -> original_img_url map from media_entities
        val mediaIdToUrl = mutableMapOf<String, String>()
        val mediaEntities = article.optJSONArray("media_entities")
        if (mediaEntities != null) {
            for (i in 0 until mediaEntities.length()) {
                val entry = mediaEntities.optJSONObject(i) ?: continue
                val mediaId = entry.optString("media_id").ifBlank { entry.optString("id") }
                val imgUrl = entry.optJSONObject("media_info")?.optString("original_img_url").orEmpty()
                if (mediaId.isNotBlank() && imgUrl.isNotBlank()) {
                    mediaIdToUrl[mediaId] = imgUrl
                }
            }
        }

        // Build entityKey -> list of image URLs from content.entityMap
        val contentObj = article.optJSONObject("content")
        val entityKeyToUrls = mutableMapOf<String, List<String>>()
        val entityMapAny = contentObj?.opt("entityMap")
        if (entityMapAny is JSONArray) {
            for (i in 0 until entityMapAny.length()) {
                val item = entityMapAny.optJSONObject(i) ?: continue
                val key = item.optString("key")
                val value = item.optJSONObject("value") ?: continue
                val urls = extractUrlsFromEntityValue(value, mediaIdToUrl)
                if (key.isNotBlank() && urls.isNotEmpty()) entityKeyToUrls[key] = urls
            }
        } else if (entityMapAny is JSONObject) {
            val keys = entityMapAny.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = entityMapAny.optJSONObject(key) ?: continue
                val urls = extractUrlsFromEntityValue(value, mediaIdToUrl)
                if (urls.isNotEmpty()) entityKeyToUrls[key] = urls
            }
        }

        val sb = StringBuilder()
        val title = article.optString("title").orEmpty().trim()
        if (title.isNotBlank()) {
            sb.append("# ").append(title)
        }

        val coverUrl = article.optJSONObject("cover_media")
            ?.optJSONObject("media_info")
            ?.optString("original_img_url")
            .orEmpty()
        if (coverUrl.isNotBlank()) {
            val idx = registerImage(coverUrl)
            if (inlineImages) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append("[[IMG_$idx]]")
            }
        }

        val blocks = contentObj?.optJSONArray("blocks")
        var orderedIndex = 1
        if (blocks != null) {
            for (i in 0 until blocks.length()) {
                val block = blocks.optJSONObject(i) ?: continue
                val type = block.optString("type")
                if (type != "ordered-list-item") orderedIndex = 1

                // Check atomic / entityRanges for inline media
                val ranges = block.optJSONArray("entityRanges")
                if (ranges != null) {
                    for (r in 0 until ranges.length()) {
                        val key = ranges.optJSONObject(r)?.opt("key")?.toString().orEmpty()
                        val urls = entityKeyToUrls[key].orEmpty()
                        for (u in urls) {
                            val idx = registerImage(u)
                            if (inlineImages) {
                                if (sb.isNotEmpty()) sb.append("\n\n")
                                sb.append("[[IMG_$idx]]")
                            }
                        }
                    }
                }

                val blockText = block.optString("text").trim()
                if (blockText.isBlank()) continue
                val formatted = when (type) {
                    "header-one" -> "## $blockText"
                    "header-two" -> "### $blockText"
                    "header-three" -> "#### $blockText"
                    "blockquote" -> "> $blockText"
                    "unordered-list-item" -> "- $blockText"
                    "ordered-list-item" -> "${orderedIndex++}. $blockText"
                    else -> blockText
                }
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append(formatted)
            }
        }

        // Register any remaining media_entities not referenced by entityMap
        for ((_, imgUrl) in mediaIdToUrl) {
            if (imgUrl !in images) {
                val idx = registerImage(imgUrl)
                if (inlineImages) {
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append("[[IMG_$idx]]")
                }
            }
        }

        if (sb.isEmpty()) {
            val preview = article.optString("preview_text").trim()
            if (preview.isNotBlank()) sb.append(preview)
        }
        return sb.toString() to images
    }

    private fun extractUrlsFromEntityValue(
        value: JSONObject,
        mediaIdToUrl: Map<String, String>
    ): List<String> {
        val urls = mutableListOf<String>()
        val data = value.optJSONObject("data") ?: return urls
        val mediaItems = data.optJSONArray("mediaItems")
        if (mediaItems != null) {
            for (i in 0 until mediaItems.length()) {
                val item = mediaItems.optJSONObject(i) ?: continue
                val mid = item.optString("mediaId").ifBlank { item.optString("media_id") }
                val mapped = mediaIdToUrl[mid]
                if (!mapped.isNullOrBlank()) urls.add(mapped)
            }
        }
        val directId = data.optString("mediaId").ifBlank { data.optString("media_id") }
        if (directId.isNotBlank()) {
            mediaIdToUrl[directId]?.let { if (it !in urls) urls.add(it) }
        }
        val directUrl = data.optString("url")
        if (directUrl.startsWith("https://pbs.twimg.com/") && directUrl !in urls) {
            urls.add(directUrl)
        }
        return urls
    }

    private fun isMostlyChinese(text: String): Boolean {
        val cleaned = PLACEHOLDER_REGEX.replace(text, "")
        val cjkCount = cleaned.count { it in '\u4E00'..'\u9FFF' }
        return cjkCount >= 6 && cjkCount * 3 >= cleaned.length
    }

    private fun translatePreservingPlaceholders(text: String): String? {
        val paragraphs = text.split("\n\n")
        val out = mutableListOf<String>()
        val textBuffer = mutableListOf<String>()

        fun flushBuffer() {
            if (textBuffer.isEmpty()) return
            val joined = textBuffer.joinToString("\n\n")
            textBuffer.clear()
            val translated = translateViaGoogle(joined) ?: joined
            out.add(translated)
        }

        for (p in paragraphs) {
            if (PLACEHOLDER_REGEX.matches(p.trim())) {
                flushBuffer()
                out.add(p.trim())
            } else {
                textBuffer.add(p)
            }
        }
        flushBuffer()
        return out.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun translateViaGoogle(text: String): String? {
        val paragraphs = text.split("\n\n")
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (p in paragraphs) {
            if (current.isNotEmpty() && current.length + p.length + 2 > 1200) {
                chunks.add(current.toString())
                current.clear()
            }
            if (p.length > 1200) {
                if (current.isNotEmpty()) {
                    chunks.add(current.toString())
                    current.clear()
                }
                p.chunked(1200).forEach { chunks.add(it) }
            } else {
                if (current.isNotEmpty()) current.append("\n\n")
                current.append(p)
            }
        }
        if (current.isNotEmpty()) chunks.add(current.toString())

        val translatedParts = chunks.map { chunk ->
            translateSingleChunk(chunk) ?: chunk
        }
        return translatedParts.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    private fun translateSingleChunk(text: String): String? {
        return runCatching {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=$encoded"
            val body = getJsonWithUa(url) ?: return@runCatching null
            val root = JSONArray(body)
            val sentences = root.optJSONArray(0) ?: return@runCatching null
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                val part = sentences.optJSONArray(i)?.optString(0).orEmpty()
                sb.append(part)
            }
            sb.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun getJsonWithUa(apiUrl: String): String? {
        return runCatching {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "ShareToMemos/2.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use(BufferedReader::readText)
            } else {
                null
            }
        }.getOrNull()
    }

    private fun extractStandardMediaUrls(tweet: JSONObject): List<String> {
        val urls = mutableListOf<String>()
        val media = tweet.optJSONObject("media") ?: return urls
        val photos = media.optJSONArray("photos")
        if (photos != null) {
            for (i in 0 until photos.length()) {
                val url = photos.optJSONObject(i)?.optString("url").orEmpty()
                if (url.isNotBlank()) urls.add(url)
            }
        }
        if (urls.isEmpty()) {
            val all = media.optJSONArray("all")
            if (all != null) {
                for (i in 0 until all.length()) {
                    val item = all.optJSONObject(i) ?: continue
                    if (item.optString("type") == "photo") {
                        val url = item.optString("url")
                        if (url.isNotBlank()) urls.add(url)
                    }
                }
            }
        }
        return urls.distinct()
    }

    private fun uploadImagesForEndpoint(
        baseUrl: String,
        token: String,
        endpoint: String,
        imageUrls: List<String>
    ): List<UploadedMedia> {
        val results = mutableListOf<UploadedMedia>()
        imageUrls.forEachIndexed { i, url ->
            val imgIndex = i + 1
            val downloaded = downloadBytes(url) ?: return@forEachIndexed
            val (bytes, mimeType) = downloaded
            val ext = if (mimeType.contains("png")) "png" else "jpg"
            val filename = "x_image_$imgIndex.$ext"

            val uploaded = when (endpoint) {
                "/api/memos" -> uploadJsonAttachment("$baseUrl/api/attachments", token, imgIndex, filename, mimeType, bytes, isAttachmentApi = true)
                "/api/v1/memos" -> {
                    uploadJsonAttachment("$baseUrl/api/v1/attachments", token, imgIndex, filename, mimeType, bytes, isAttachmentApi = true)
                        ?: uploadJsonAttachment("$baseUrl/api/v1/resources", token, imgIndex, filename, mimeType, bytes, isAttachmentApi = false)
                }
                else -> uploadLegacyResourceBlob("$baseUrl/api/v1/resource/blob", token, imgIndex, filename, mimeType, bytes)
            }
            if (uploaded != null) {
                results.add(uploaded)
            }
        }
        return results
    }

    private fun downloadBytes(urlStr: String): Pair<ByteArray, String>? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "ShareToMemos/2.0")
            }
            if (conn.responseCode !in 200..299) return@runCatching null
            val mime = conn.contentType?.substringBefore(';')?.trim().orEmpty().ifEmpty { "image/jpeg" }
            val buffer = ByteArrayOutputStream()
            val tmp = ByteArray(8192)
            var total = 0
            conn.inputStream.use { input ->
                while (true) {
                    val read = input.read(tmp)
                    if (read == -1) break
                    total += read
                    if (total > 10 * 1024 * 1024) return@runCatching null
                    buffer.write(tmp, 0, read)
                }
            }
            buffer.toByteArray() to mime
        }.getOrNull()
    }

    private fun uploadJsonAttachment(
        urlStr: String,
        token: String,
        index: Int,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        isAttachmentApi: Boolean
    ): UploadedMedia? {
        val payload = JSONObject().apply {
            put("filename", filename)
            put("type", mimeType)
            put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }.toString()
        val res = sendJson("POST", urlStr, token, payload, useBearer = true)
        if (res.first !in 200..299) return null
        val json = runCatching { JSONObject(res.second) }.getOrNull() ?: return null
        val name = json.optString("name").takeIf { it.isNotBlank() }
        val returnedFilename = json.optString("filename").takeIf { it.isNotBlank() } ?: filename
        return if (name != null) {
            UploadedMedia(index = index, filename = returnedFilename, name = name, isAttachmentApi = isAttachmentApi)
        } else null
    }

    private fun uploadLegacyResourceBlob(
        urlStr: String,
        token: String,
        index: Int,
        filename: String,
        mimeType: String,
        bytes: ByteArray
    ): UploadedMedia? {
        val boundary = "----ShareToMemosBoundary${System.currentTimeMillis()}"
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n")
                out.writeBytes("Content-Type: $mimeType\r\n\r\n")
                out.write(bytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
            if (conn.responseCode !in 200..299) return@runCatching null
            val body = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val id = JSONObject(body).optLong("id", -1L)
            if (id > 0) UploadedMedia(index = index, filename = filename, legacyId = id, isAttachmentApi = false) else null
        }.getOrNull()
    }

    private fun linkAttachmentsIfNeeded(
        baseUrl: String,
        token: String,
        endpoint: String,
        createRespBody: String,
        uploaded: List<UploadedMedia>
    ) {
        if (endpoint == "/api/v1/memo") return
        val memoJson = runCatching { JSONObject(createRespBody) }.getOrNull() ?: return
        val memoName = memoJson.optString("name").takeIf { it.isNotBlank() } ?: return
        val existingAttachments = memoJson.optJSONArray("attachments")
        val existingResources = memoJson.optJSONArray("resources")
        if ((existingAttachments != null && existingAttachments.length() > 0) ||
            (existingResources != null && existingResources.length() > 0)
        ) {
            return
        }

        val usesAttachment = uploaded.first().isAttachmentApi
        val apiPrefix = if (endpoint == "/api/memos") "/api" else "/api/v1"
        val subPath = if (usesAttachment) "attachments" else "resources"
        val arr = JSONArray()
        uploaded.forEach { item ->
            item.name?.let { arr.put(JSONObject().put("name", it)) }
        }
        val body = JSONObject().put(subPath, arr).toString()
        sendJson("PATCH", "$baseUrl$apiPrefix/$memoName/$subPath", token, body, useBearer = true)
    }

    private fun buildEndpointOrder(prefs: MemosPrefs): List<String> {
        if (prefs.apiProfile != MemosApiProfile.AUTO) {
            return listOf(prefs.apiProfile.path)
        }
        val all = mutableListOf("/api/memos", "/api/v1/memos", "/api/v1/memo")
        val cached = prefs.cachedEndpoint
        if (cached.isNotEmpty() && cached in all) {
            all.remove(cached)
            all.add(0, cached)
        }
        return all
    }

    private fun buildRequestBody(
        endpoint: String,
        content: String,
        visibility: String,
        uploaded: List<UploadedMedia>
    ): String {
        val json = JSONObject()
        json.put("content", content)
        json.put("visibility", visibility)
        if (endpoint == "/api/memos") {
            json.put("state", "NORMAL")
        }
        if (uploaded.isNotEmpty()) {
            if (endpoint == "/api/v1/memo") {
                val ids = JSONArray()
                uploaded.forEach { it.legacyId?.let(ids::put) }
                if (ids.length() > 0) json.put("resourceIdList", ids)
            } else {
                val usesAttachment = uploaded.first().isAttachmentApi
                val key = if (usesAttachment) "attachments" else "resources"
                val arr = JSONArray()
                uploaded.forEach { it.name?.let { n -> arr.put(JSONObject().put("name", n)) } }
                if (arr.length() > 0) json.put(key, arr)
            }
        }
        return json.toString()
    }

    private fun sendJson(
        method: String,
        urlStr: String,
        token: String,
        jsonBody: String,
        useBearer: Boolean
    ): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (useBearer) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty().take(4096)
            code to text
        } catch (e: Exception) {
            -1 to (e.localizedMessage ?: "网络请求失败")
        }
    }

    private fun getJson(urlStr: String, token: String?): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                if (!token.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty().take(200)
            code to text
        } catch (e: Exception) {
            -1 to (e.localizedMessage ?: "网络请求失败")
        }
    }
}
