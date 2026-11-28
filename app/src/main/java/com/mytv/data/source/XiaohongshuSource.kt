package com.mytv.data.source

import com.mytv.data.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/**
 * 小红书数据源：Web SSR 两步链路。
 *  1. getFeedItems() 内部已做 3 入口降级（发现页 → 首页 → 频道页），此处不再重复重试，
 *     避免最坏 9 次请求反而触发风控
 *  2. 过滤 type=video 后并发 getVideo() 逐条取 masterUrl 直链
 */
class XiaohongshuSource : VideoSource {
    override val platform: Platform = Platform.XIAOHONGSHU

    private val api = XhsFeedApi()

    override suspend fun loadFeed(page: Int, count: Int): Result<List<VideoInfo>> =
        withContext(Dispatchers.IO) {
            val items = api.getFeedItems().getOrElse {
                return@withContext Result.failure(it)
            }
            if (items.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            // 多取一些候选（图文笔记会被过滤），再并发解析直链
            val candidates = items.filter { it.isVideo }.take((count * 3).coerceAtMost(18))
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
