package com.example.sharetomemos.network

import com.example.sharetomemos.data.MemosApiProfile
import com.example.sharetomemos.data.MemosPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class MemosResult(
    val success: Boolean,
    val message: String,
    val usedEndpoint: String? = null
)

object MemosClient {

    suspend fun createMemo(
        prefs: MemosPrefs,
        content: String,
        visibility: String = prefs.defaultVisibility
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
            val bodyJson = buildRequestBody(endpoint, content, visibility)

            val attempt = postJson("$baseUrl$endpoint", token, bodyJson, useBearer = true)
            if (attempt.first in 200..299) {
                if (prefs.apiProfile == MemosApiProfile.AUTO) {
                    prefs.cachedEndpoint = endpoint
                }
                return@withContext MemosResult(true, "已保存到 Memos ($endpoint)", endpoint)
            }

            if (endpoint == "/api/v1/memo" && attempt.first in listOf(401, 403)) {
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val openIdAttempt = postJson("$baseUrl$endpoint?openId=$encodedToken", token, bodyJson, useBearer = false)
                if (openIdAttempt.first in 200..299) {
                    if (prefs.apiProfile == MemosApiProfile.AUTO) {
                        prefs.cachedEndpoint = endpoint
                    }
                    return@withContext MemosResult(true, "已保存到 Memos (openId 模式)", endpoint)
                }
            }

            lastError = "HTTP ${attempt.first}: ${attempt.second}"
            if (attempt.first !in listOf(404, 405, 410)) {
                return@withContext MemosResult(false, lastError)
            }
        }

        MemosResult(false, "所有 API 版本均未匹配：$lastError")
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

    suspend fun tryExpandXPost(rawText: String): String? = withContext(Dispatchers.IO) {
        val regex = Regex("https?://(?:x\\.com|twitter\\.com)/([A-Za-z0-9_]+)/status/(\\d+)")
        val match = regex.find(rawText) ?: return@withContext null
        val user = match.groupValues[1]
        val statusId = match.groupValues[2]
        val apiUrl = "https://api.fxtwitter.com/$user/status/$statusId"

        runCatching {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", "ShareToMemos/1.0")
            }
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val tweet = JSONObject(body).optJSONObject("tweet") ?: return@runCatching null
                val author = tweet.optJSONObject("author")?.optString("name").orEmpty()
                val handle = tweet.optJSONObject("author")?.optString("screen_name").orEmpty()
                val text = tweet.optString("text").orEmpty()
                val tweetUrl = "https://x.com/$user/status/$statusId"
                if (text.isNotBlank()) {
                    buildString {
                        append(text)
                        append("\n\n")
                        if (author.isNotBlank()) {
                            append("**$author** (@$handle)\n")
                        }
                        append(tweetUrl)
                    }
                } else null
            } else null
        }.getOrNull()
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

    private fun buildRequestBody(endpoint: String, content: String, visibility: String): String {
        val json = JSONObject()
        json.put("content", content)
        json.put("visibility", visibility)
        if (endpoint == "/api/memos") {
            json.put("state", "NORMAL")
        }
        return json.toString()
    }

    private fun postJson(
        urlStr: String,
        token: String,
        jsonBody: String,
        useBearer: Boolean
    ): Pair<Int, String> {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (useBearer) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty().take(200)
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
