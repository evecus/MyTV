package com.mytv.data.source

import com.mytv.data.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 小红书数据源：Web SSR 两步链路。
 *  1. getFeedItems() 拉发现页卡片（含图文+视频），SSR 偶发空 feed，重试 3 次
 *  2. 过滤 type=video 后并发 getVideo() 逐条取 masterUrl 直链
 */
class XiaohongshuSource : VideoSource {
    override val platform: Platform = Platform.XIAOHONGSHU

    private val api = XhsFeedApi()

    override suspend fun loadFeed(page: Int, count: Int): Result<List<VideoInfo>> =
        withContext(Dispatchers.IO) {
            var items: List<XhsFeedApi.FeedItem>? = null
            var lastError: Throwable? = null
            repeat(3) { attempt ->
                val r = api.getFeedItems()
                val got = r.getOrNull()
                if (!got.isNullOrEmpty()) {
                    items = got
                    return@repeat
                }
                lastError = r.exceptionOrNull() ?: Exception("feed 返回空")
                if (attempt < 2) delay(500)
            }
            if (items == null) {
                return@withContext Result.failure(lastError ?: Exception("小红书 feed 拉取失败"))
            }

            // 多取一些候选（图文笔记会被过滤），再并发解析直链
            val candidates = items!!.filter { it.isVideo }.take((count * 3).coerceAtMost(18))
            if (candidates.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            val results = candidates.map { item ->
                async(Dispatchers.IO) { api.getVideo(item) }
            }.awaitAll()

            val videos = results.mapNotNull { it.getOrNull() }
                .filter { !it.playUrl.isNullOrBlank() }
            if (videos.isEmpty()) {
                val err = results.firstOrNull { it.isFailure }?.exceptionOrNull()
                return@withContext Result.failure(err ?: Exception("小红书直链解析失败"))
            }
            Result.success(videos.take(count).withPlatform())
        }

    override suspend fun resolveVideo(itemId: String): Result<VideoInfo> =
        api.resolveVideo(itemId).withPlatform()
}
