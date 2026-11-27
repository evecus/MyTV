package com.mytv.data.source
import com.mytv.data.VideoInfo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 小红书 Web SSR 数据链路 —— 2026 实测可用（免签名 / 免 Cookie / 免登录）。
 *
 * 关键发现：发现页 SSR 的 window.__INITIAL_STATE__ 默认返回空 feed，
 * 但带上 `Accept-Language: zh-CN` 请求头后会返回 28~32 条真实 feed！
 * 这是反爬的隐性开关，实测稳定命中。
 *
 * 链路：
 *  1. GET /explore  (Accept-Language: zh-CN)
 *     → SSR JSON 的 feed.feeds[]：id / xsecToken / noteCard(type,title,user)
 *  2. GET /explore/{id}?xsec_token=...&xsec_source=pc_feed
 *     → SSR 的 note.noteDetailMap[].note.video.media.stream.h264[].masterUrl
 *     → 直链 video/mp4，支持 HTTP Range
 *
 * 补充：JS 对象字面量里含 undefined / NaN，需替换为 null 才能按 JSON 解析。
 */
class XhsFeedApi {

    /** 内存 Cookie 持久化：让 a1 设备标识在 feed→详情多次请求间保持稳定，降低风控命中 */
    private val cookieJar = object : CookieJar {
        private val store = mutableMapOf<String, List<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            store[url.host] = cookies
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host] ?: emptyList()
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        // 小红书把 Accept-Encoding 只有 gzip 的请求判为非浏览器 → 302 到登录页(空feed)。
        // 必须在 network 层注入完整浏览器声明 "gzip, deflate, br" 才能拿到真实 feed。
        // 用 networkInterceptor(而非应用层 header)可保留 OkHttp 对 gzip 的透明解压。
        .addNetworkInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("Accept-Encoding", "gzip, deflate, br")
                .build()
            chain.proceed(req)
        }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val BASE_URL = "https://www.xiaohongshu.com"
        private const val EXPLORE_URL = "$BASE_URL/explore"
        private const val PC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        /** 从 HTML 里提取 window.__INITIAL_STATE__={...} 并修复 undefined/NaN */
        private val INITIAL_STATE_REGEX =
            Regex("""window\.__INITIAL_STATE__=(\{.*?\})</script>""", RegexOption.DOT_MATCHES_ALL)
    }

    /** feed 条目：笔记 ID + xsecToken + 卡片元数据 */
    data class FeedItem(
        val id: String,
        val xsecToken: String,
        val title: String,
        val author: String,
        val cover: String?,
        val isVideo: Boolean,
    )

    /**
     * 拉取推荐 feed（只解析卡片，视频直链在 getVideo 里按需取）。
     */
    suspend fun getFeedItems(): Result<List<FeedItem>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(EXPLORE_URL)
                .header("User-Agent", PC_UA)
                .header("Accept-Language", "zh-CN,zh;q=0.9") // 关键：触发 SSR 返回 feed
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()
            val html = client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("发现页 HTTP ${resp.code}"))
                }
                resp.body?.string()
            } ?: return@withContext Result.failure(Exception("发现页无响应"))

            val state = parseInitialState(html)
                ?: return@withContext Result.failure(Exception("SSR 数据缺失"))
            val feeds = state.obj("feed")?.arr("feeds")
            if (feeds == null || feeds.isEmpty()) {
                return@withContext Result.failure(
                    Exception("SSR无feed(html=${html.length}B,可能IP受限)")
                )
            }

            val items = feeds.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj.str("id")
                if (id.isBlank()) return@mapNotNull null
                val card = obj.obj("noteCard") ?: return@mapNotNull null
                FeedItem(
                    id = id,
                    xsecToken = obj.str("xsecToken"),
                    title = card.str("displayTitle").ifBlank { card.str("title") },
                    author = card.obj("user")?.str("nickname") ?: "",
                    cover = card.obj("cover")?.let { c ->
                        c.obj("urlInfo")?.str("url")
                            ?: c.obj("urlPre")?.str("url")
                            ?: c.str("url")
                    },
                    isVideo = card.str("type").equals("video", ignoreCase = true),
                )
            }
            Result.success(items)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 获取视频笔记详情：提取 h264 直链。
     */
    suspend fun getVideo(item: FeedItem): Result<VideoInfo> = withContext(Dispatchers.IO) {
        try {
            val tokenPart = if (item.xsecToken.isNotBlank()) {
                "?xsec_token=${item.xsecToken}&xsec_source=pc_feed"
            } else ""
            val url = "$EXPLORE_URL/${item.id}$tokenPart"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", PC_UA)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            val html = client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("详情页 HTTP ${resp.code}"))
                }
                resp.body?.string()
            } ?: return@withContext Result.failure(Exception("详情页无响应"))

            val state = parseInitialState(html)
                ?: return@withContext Result.failure(Exception("详情 SSR 缺失"))
            val ndm = state.obj("note")?.obj("noteDetailMap")
                ?: return@withContext Result.failure(Exception("noteDetailMap 为空"))
            val note = ndm.values.firstOrNull()?.let { it as? JsonObject }?.obj("note")
                ?: return@withContext Result.failure(Exception("笔记详情为空"))

            val video = note.obj("video") ?: return@withContext Result.failure(Exception("非视频笔记"))
            val stream = video.obj("media")?.obj("stream")
                ?: return@withContext Result.failure(Exception("视频流为空"))
            // 优先 h264（TV 兼容性最好），其次 av1/h265
            val track = listOf("h264", "av1", "h265", "h266")
                .firstNotNullOfOrNull { key ->
                    stream.arr(key)?.firstOrNull()?.let { it as? JsonObject }
                }
                ?: return@withContext Result.failure(Exception("无可用视频流"))

            val masterUrl = track.str("masterUrl")
            val backups = (track.arr("backupUrls") ?: JsonArray(emptyList()))
                .mapNotNull { el ->
                    when (el) {
                        is JsonPrimitive -> el.content
                        is JsonObject -> el.str("url")
                        else -> null
                    }
                }.filter { it.isNotBlank() }

            if (masterUrl.isBlank() && backups.isEmpty()) {
                return@withContext Result.failure(Exception("视频直链为空"))
            }

            Result.success(VideoInfo(
                awemeId = item.id,
                title = item.title.ifBlank { note.str("title").ifBlank { note.str("desc") } },
                author = item.author,
                durationMs = track.str("duration").toLongOrNull()
                    ?: note.str("duration").toLongOrNull() ?: 0L,
                width = track.str("width").toIntOrNull() ?: 0,
                height = track.str("height").toIntOrNull() ?: 0,
                cover = item.cover,
                playUrl = masterUrl.ifBlank { backups.firstOrNull() },
                backupUrls = backups,
                source = Platform.XIAOHONGSHU.sourceTag,
            ))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** 网络单视频解析（历史/收藏回源）：裸 ID 取详情，SSR 通常无需 xsecToken */
    suspend fun resolveVideo(itemId: String): Result<VideoInfo> = withContext(Dispatchers.IO) {
        getVideo(FeedItem(itemId, "", "", "", null, true))
    }

    /** 解析 HTML 中的 __INITIAL_STATE__ JSON */
    private fun parseInitialState(html: String): JsonObject? {
        val match = INITIAL_STATE_REGEX.find(html) ?: return null
        val raw = match.groupValues[1]
            .replace(Regex("""\bundefined\b"""), "null")
            .replace(Regex("""\bNaN\b"""), "null")
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    // ---- JsonObject 安全取值扩展 ----
    private fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject

    private fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray

    private fun JsonObject?.str(key: String): String =
        (this?.get(key) as? JsonPrimitive)?.content ?: ""
}
