package com.mytv.data.source

import com.mytv.data.VideoInfo

/** 抖音数据源：移动 Feed，一步返回直链，多档清晰度，支持按 ID 回源。 */
class DouyinSource : VideoSource {
    override val platform: Platform = Platform.DOUYIN

    private val api = DouyinFeedApi()

    override suspend fun loadFeed(page: Int, count: Int): Result<List<VideoInfo>> =
        // 抖音 Feed 无服务端分页，接口内部用随机 ticket 扰动批次
        api.getFeed(count = count).map { it.withPlatform() }

    override suspend fun resolveVideo(itemId: String): Result<VideoInfo> =
        api.resolveVideo(itemId).withPlatform()
}
