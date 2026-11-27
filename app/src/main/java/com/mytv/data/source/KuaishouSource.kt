package com.mytv.data.source

import com.mytv.data.VideoInfo

/**
 * 快手数据源：Web GraphQL 推荐流，page 游标分页有效，一步返回直链。
 * 详情接口触发验证码，[resolveVideo] 返回失败，由仓库层用缓存 playUrl 兜底。
 */
class KuaishouSource : VideoSource {
    override val platform: Platform = Platform.KUAISHOU

    private val api = KuaishouFeedApi()

    private var pageCursor = 1

    override suspend fun loadFeed(page: Int, count: Int): Result<List<VideoInfo>> {
        // 使用内部游标递增，保证每次 loadMore 拿到不同批次
        val result = api.getFeed(page = pageCursor++)
        return result.map { videos ->
            val taken = if (count > 0) videos.take(count) else videos
            taken.withPlatform()
        }
    }

    /** 快手详情接口需验证码，按 ID 回源不可用 */
    override suspend fun resolveVideo(itemId: String): Result<VideoInfo> =
        api.resolveVideo(itemId).withPlatform()

    fun resetPage() { pageCursor = 1 }
}
