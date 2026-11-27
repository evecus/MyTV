package com.mytv.data.history

import androidx.room.Entity

/**
 * 观看历史实体。
 * 每个视频一条记录，保存播放进度与累计观看信息，用于续播。
 *
 * 聚合版改动：
 *  - 联合主键 [awemeId] + [platformId]：不同平台的视频 ID 可能重复，必须按平台隔离。
 *  - [playUrl]：缓存的播放直链，快手详情接口不可用，历史/收藏回源时靠它兜底。
 */
@Entity(
    tableName = "watch_history",
    primaryKeys = ["awemeId", "platformId"],
)
data class WatchHistory(
    val awemeId: String,
    /** 所属平台 ID（Platform.id），默认抖音 */
    val platformId: Int = 0,
    val title: String = "",
    val author: String = "",
    val cover: String? = null,
    /** 缓存的播放直链（快手回源用；直链有时效，失效时会自动尝试重新拉取流） */
    val playUrl: String? = null,
    /** 上次播放位置（毫秒） */
    val positionMs: Long = 0L,
    /** 视频总时长（毫秒） */
    val durationMs: Long = 0L,
    /** 最后观看时间戳（毫秒） */
    val lastWatchAt: Long = 0L,
    /** 是否已收藏 */
    val isFavorite: Boolean = false,
) {
    /** 是否已看完（进度超过 95%） */
    val isFinished: Boolean
        get() = durationMs > 0 && positionMs >= durationMs * 0.95
}
