package com.mytv.data.source
import com.mytv.data.VideoInfo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 小红书 Web SSR 数据链路 —— 免签名 / 免 Cookie / 免登录。
 *
 * 链路：
 *  1. 发现页/首页 SSR 的 window.__INITIAL_STATE__.feed.feeds[] 拿 id / xsecToken / 卡片
 *  2. 详情页 SSR 的 note.noteDetailMap[].note.video.media.stream.h264[].masterUrl 拿直链
 *
 * 风控对抗（2026）：
 *  - 多入口降级：/explore → / → /explore?channel_id=...
 *  - 指纹头对齐真实 Chrome（Sec-Fetch-* / sec-ch-ua / Accept-Encoding），避免被判为非浏览器
 *  - a1 设备标识稳定：CookieJar 按 name 合并，空响应不清空
 */
class XhsFeedApi {

    /** 内存 Cookie：按 name 合并保存，空响应不清空，保证 a1 在多次请求间稳定 */
    private val cookieJar = object : CookieJar {
        private val store = mutableMapOf<String, MutableMap<String, Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val jar = store.getOrPut(url.host) { mutableMapOf() }
            cookies.forEach { jar[it.name] = it }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host]?.values?.toList() ?: emptyList()
    }

    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        // 小红书把 Accept-Encoding 只有 gzip 的请求判为非浏览器 → 空 feed。
        // networkInterceptor 注入完整浏览器声明，同时保留 OkHttp 对 gzip 的透明解压。
        .addNetworkInterceptor { chain ->
            chain.proceed(chain.request().newBuilder()
                .header("Accept-Encoding", "gzip, deflate, br")
                .build())
        }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val BASE_URL = "https://www.xiaohongshu.com"
        private const val PC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        /** 入口降级顺序：发现页 → 首页 → 带频道参数的发现页 */
        private val FEED_URLS = listOf(
            "$BASE_URL/explore",
            "$BASE_URL/",
            "$BASE_URL/explore?channel_id=homefeed.fashion_v3",
        )

        /** 非贪婪：命中 __INITIAL_STATE__ 对象结束后的第一个 </script>，避免吞掉后续 script */
        private val INITIAL_STATE_REGEX =
            Regex("""window\.__INITIAL_STATE__=(\{.*?\})</script>""", RegexOption.DOT_MATCHES_ALL)
    }

    data class FeedItem(
        val id: String,
        val xsecToken: String,
        val title: String,
        val author: String,
        val cover: String?,
        val isVideo: Boolean,
    )

    /** 构造带完整浏览器指纹头的 GET 请求 */
    private fun browserGet(url: String): Request = Request.Builder()
        .url(url)
        .header("User-Agent", PC_UA)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        .header("Accept-Language", "zh-CN,zh;q=0.9")
        .header("Referer", "$BASE_URL/")
        .header("Upgrade-Insecure-Requests", "1")
        .header("Sec-Fetch-Dest", "document")
        .header("Sec-Fetch-Mode", "navigate")
        .header("Sec-Fetch-Site", "none")
        .header("Sec-Fetch-User", "?1")
        .header("sec-ch-ua", "\"Not)A;Brand\";v=\"99\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"")
        .header("sec-ch-ua-mobile", "?0")
        .header("sec-ch-ua-platform", "\"Windows\"")
        .header("Cache-Control", "max-age=0")
        .header("Priority", "u=0, i")
        .build()

    /**
     * 拉取推荐 feed：按 FEED_URLS 顺序降级，任一入口拿到 feed 即返回。
     * 失败时把每个入口的状态汇总进异常，便于判断是"解析失败"还是"风控空 feed"。
     */
    suspend fun getFeedItems(): Result<List<FeedItem>> = withContext(Dispatchers.IO) {
        val diagnostics = mutableListOf<String>()
        for ((idx, url) in FEED_URLS.withIndex()) {
            try {
                val html = client.newCall(browserGet(url)).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        diagnostics += "入口$idx:HTTP${resp.code}"
                        return@use null
                    }
                    resp.body?.string()
                } ?: continue

                val state = parseInitialState(html)
                if (state == null) {
                    diagnostics += "入口$idx:SSR解析失败(${html.length}B)"
                    continue
                }
                val feeds = state.feedFeeds()
                if (feeds.isNullOrEmpty()) {
                    diagnostics += "入口$idx:空feed(${html.length}B)"
                    continue
                }
                val items = feeds.mapNotNull { it.asFeedItem() }
                if (items.isEmpty()) {
                    diagnostics += "入口$idx:feed项无效"
                    continue
                }
                return@withContext Result.success(items)
            } catch (e: Exception) {
                diagnostics += "入口$idx:异常(${e.message?.take(40) ?: "?"})"
            }
        }
        Result.failure(Exception("SSR无feed[${diagnostics.joinToString("; ")}]"))
    }

    /**
     * 获取视频笔记详情：提取 h264 直链。
     */
    suspend fun getVideo(item: FeedItem): Result<VideoInfo> = withContext(Dispatchers.IO) {
        try {
            val tokenPart = if (item.xsecToken.isNotBlank()) {
                "?xsec_token=${item.xsecToken}&xsec_source=pc_feed"
            } else ""
            val url = "$BASE_URL/explore/${item.id}$tokenPart"
            val html = client.newCall(browserGet(url)).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("详情页 HTTP ${resp.code}"))
                }
                resp.body?.string()
            } ?: return@withContext Result.failure(Exception("详情页无响应"))

            val state = parseInitialState(html)
                ?: return@withContext Result.failure(Exception("详情 SSR 缺失(${html.length}B)"))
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

    /** 解析 HTML 中的 __INITIAL_STATE__ JSON，清洗非标准 JS 字面量 */
    private fun parseInitialState(html: String): JsonObject? {
        val match = INITIAL_STATE_REGEX.find(html) ?: return null
        val raw = match.groupValues[1]
            .replace(Regex("""\bundefined\b"""), "null")
            .replace(Regex("""\bNaN\b"""), "null")
            .replace(Regex("""\bInfinity\b"""), "null")
            .replace(Regex("""new Map\([^)]*\)"""), "{}")
            .replace(Regex("""new Set\([^)]*\)"""), "[]")
            .replace(Regex("""new Date\([^)]*\)"""), "null")
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    /** feed.feeds 可能是数组，或被序列化成 {value:[]} / {_value:[]} 包装 */
    private fun JsonObject?.feedFeeds(): JsonArray? {
        val node = this?.obj("feed")?.get("feeds") ?: return null
        return when (node) {
            is JsonArray -> node
            is JsonObject -> (node["value"] as? JsonArray) ?: (node["_value"] as? JsonArray)
            else -> null
        }
    }

    /** 单条 feed → FeedItem */
    private fun JsonElement.asFeedItem(): FeedItem? {
        val obj = this as? JsonObject ?: return null
        val id = obj.str("id")
        if (id.isBlank()) return null
        val card = obj.obj("noteCard") ?: return null
        return FeedItem(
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

    // ---- JsonObject 安全取值扩展 ----
    private fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject

    private fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray

    private fun JsonObject?.str(key: String): String =
        (this?.get(key) as? JsonPrimitive)?.content ?: ""
}
