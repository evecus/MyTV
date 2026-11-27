package com.mytv.data.source

import com.mytv.data.VideoInfo

/**
 * 统一数据源接口 —— 屏蔽抖音 / 小红书 / 快手三家接口差异。
 *
 * 三个实现：
 *  - [DouyinSource]  抖音移动 Feed（一步返回直链，多档清晰度，支持按 ID 回源）
 *  - [XiaohongshuSource] 小红书 Web SSR（两步：列表卡片 → 详情取直链，支持按 ID 回源）
 *  - [KuaishouSource] 快手 Web GraphQL（一步返回直链，详情需验证码，回源走缓存兜底）
 *
 * 设计要点：
 *  - [loadFeed] 统一返回已解析好直链的 VideoInfo 列表，分页语义由各实现自行处理
 *    （抖音用随机 ticket、小红书每次返回整批、快手用 page 游标）。
 *  - [resolveVideo] 用于历史/收藏按 ID 重新解析；快手实现返回失败，
 *    由 FeedRepository 用本地缓存的 playUrl 兜底。
 *  - 每个实现自己管 OkHttpClient / 解析细节，互不影响。
 */
interface VideoSource {
    val platform: Platform

    /**
     * 拉取推荐流。
     * @param page 分页游标（从 1 开始），快手真正使用；抖音/小红书忽略或用于扰动
     * @param count 期望返回条数
     * @return 已解析直链的 VideoInfo 列表
     */
    suspend fun loadFeed(page: Int, count: Int): Result<List<VideoInfo>>

    /**
     * 按视频 ID 重新解析直链（历史/收藏回源）。
     * 快手返回 failure，调用方应改用缓存 playUrl。
     */
    suspend fun resolveVideo(itemId: String): Result<VideoInfo>

    /** 把平台 ID 注入到解析结果里，供历史/收藏按平台隔离 */
    fun List<VideoInfo>.withPlatform(): List<VideoInfo> =
        map { if (it.platformId == platform.id) it else it.copy(platformId = platform.id) }

    /** 单个结果的平台注入 */
    fun Result<VideoInfo>.withPlatform(): Result<VideoInfo> =
        mapCatching { if (it.platformId == platform.id) it else it.copy(platformId = platform.id) }
}
