package com.mytv.data

import com.mytv.data.history.WatchHistory
import com.mytv.data.source.DouyinSource
import com.mytv.data.source.Platform
import com.mytv.data.source.VideoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 视频流数据仓库（聚合版）。
 *
 * 职责：
 *  1. 持有当前 [VideoSource]，屏蔽三家平台接口差异；[setSource] 切换平台时清空流
 *  2. 分页拉取推荐流，按 awemeId 去重累积
 *  3. 影视横屏优先（可开关）：端上多轮拉候选池 + tvScore 加权排序
 *  4. 历史/收藏回源：按 ID 走 [VideoSource.resolveVideo]，失败时用缓存 playUrl 兜底
 */
class FeedRepository(private var source: VideoSource = DouyinSource()) {

    private val videos = mutableListOf<VideoInfo>()
    private val seenIds = mutableSetOf<String>()
    private var isLoading = false
    private var pageCursor = 1

    /** 当前平台 */
    val currentPlatform: Platform get() = source.platform

    /** 影视横屏优先模式（TV 大屏优化），默认关闭 */
    var landscapeOnly: Boolean = false

    /** 当前已加载的视频列表（只读快照） */
    fun currentList(): List<VideoInfo> = videos.toList()

    /** 是否正在加载 */
    fun isLoading(): Boolean = isLoading

    /**
     * 切换数据源。清空已加载列表与去重集合，重置分页游标。
     * @return 是否真正发生了切换
     */
    fun setSource(newSource: VideoSource): Boolean {
        if (newSource.platform.id == source.platform.id) return false
        source = newSource
        videos.clear()
        seenIds.clear()
        pageCursor = 1
        isLoading = false
        return true
    }

    /**
     * 加载更多视频（追加到列表尾部）。
     * 关闭横屏模式：按接口原顺序拉取，仅去重。
     * 开启横屏模式：多轮拉候选池按 tvScore 降序投放，高分优先、低分沉底。
     * @return 本次新增的视频数量
     */
    suspend fun loadMore(targetCount: Int = 5): Result<Int> = withContext(Dispatchers.IO) {
        if (isLoading) return@withContext Result.success(0)
        isLoading = true
        var lastError: Throwable? = null
        try {
            if (!landscapeOnly) {
                var added = 0
                var round = 0
                while (added < targetCount && round < 3) {
                    round++
                    val result = source.loadFeed(pageCursor++, targetCount * 2)
                    val batch = result.getOrNull()
                    if (batch == null) {
                        lastError = result.exceptionOrNull()
                        continue
                    }
                    for (video in batch) {
                        if (video.awemeId.isBlank() || !seenIds.add(video.awemeId)) continue
                        videos.add(video)
                        added++
                        if (added >= targetCount) break
                    }
                }
                if (added == 0 && lastError != null) {
                    return@withContext Result.failure(lastError!!)
                }
                return@withContext Result.success(added)
            }

            // 横屏优先：多轮拉候选池 + 加权排序
            val candidates = mutableMapOf<String, VideoInfo>()
            repeat(6) {
                val result = source.loadFeed(pageCursor++, 10)
                val batch = result.getOrNull()
                if (batch == null) {
                    lastError = result.exceptionOrNull()
                    return@repeat
                }
                for (video in batch) {
                    if (video.awemeId.isBlank() || video.awemeId in seenIds) continue
                    candidates.putIfAbsent(video.awemeId, video)
                }
            }
            if (candidates.isEmpty()) {
                if (lastError != null) return@withContext Result.failure(lastError!!)
                return@withContext Result.success(0)
            }
            val sorted = candidates.values.sortedWith(
                compareByDescending<VideoInfo> { it.tvScore() }
                    .thenBy { kotlin.random.Random.nextInt() }
            )
            var added = 0
            for (video in sorted) {
                if (added >= targetCount) break
                if (!seenIds.add(video.awemeId)) continue
                videos.add(video)
                added++
            }
            Result.success(added)
        } finally {
            isLoading = false
        }
    }

    /** 首次加载：清空后拉一批 */
    suspend fun loadInitial(): Result<Int> = withContext(Dispatchers.IO) {
        videos.clear()
        seenIds.clear()
        pageCursor = 1
        loadMore(8)
    }

    /** 按 ID 查找已加载的视频 */
    fun findById(id: String): VideoInfo? = videos.firstOrNull { it.awemeId == id }

    /**
     * 按 ID 从网络解析单个视频（历史/收藏回源）。委托当前平台的数据源。
     */
    suspend fun resolveById(id: String): Result<VideoInfo> = source.resolveVideo(id)

    /** 从本地观看历史缓存构造 VideoInfo（快手等按 ID 回源不可用的平台兜底） */
    fun resolveFromCache(history: WatchHistory): VideoInfo = VideoInfo(
        awemeId = history.awemeId,
        title = history.title,
        author = history.author,
        durationMs = history.durationMs,
        cover = history.cover,
        playUrl = history.playUrl,
        source = "local_cache",
        platformId = history.platformId,
    )

    /** 把指定视频放到流首位（已存在则移到首位，避免重复） */
    fun prepend(video: VideoInfo) {
        if (seenIds.contains(video.awemeId)) {
            val idx = videos.indexOfFirst { it.awemeId == video.awemeId }
            if (idx > 0) {
                val item = videos.removeAt(idx)
                videos.add(0, item)
            }
        } else {
            seenIds.add(video.awemeId)
            videos.add(0, video)
        }
    }
}
