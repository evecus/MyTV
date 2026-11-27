package com.mytv.data.history

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * 观看历史 DAO —— 所有查询按 platformId 隔离，确保切换平台后只看当前平台的数据。
 */
@Dao
interface WatchHistoryDao {

    /** 保存/更新播放进度（联合主键：同平台同 ID 覆盖） */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(history: WatchHistory)

    /** 查询单个视频的观看记录（按平台 + ID） */
    @Query("SELECT * FROM watch_history WHERE awemeId = :id AND platformId = :platformId LIMIT 1")
    suspend fun findById(id: String, platformId: Int): WatchHistory?

    /** 最近观看列表（按时间倒序，限定平台） */
    @Query("SELECT * FROM watch_history WHERE platformId = :platformId ORDER BY lastWatchAt DESC LIMIT :limit")
    suspend fun recent(platformId: Int, limit: Int = 50): List<WatchHistory>

    /** 获取续播位置：未看完的视频返回 positionMs，看完的返回 0 */
    @Query("SELECT CASE WHEN durationMs > 0 AND positionMs >= durationMs * 0.95 THEN 0 ELSE positionMs END FROM watch_history WHERE awemeId = :id AND platformId = :platformId LIMIT 1")
    suspend fun resumePosition(id: String, platformId: Int): Long?

    /** 收藏列表（限定平台，按收藏/观看时间倒序） */
    @Query("SELECT * FROM watch_history WHERE platformId = :platformId AND isFavorite = 1 ORDER BY lastWatchAt DESC LIMIT :limit")
    suspend fun favorites(platformId: Int, limit: Int = 100): List<WatchHistory>

    /** 删除单条记录（按平台 + ID） */
    @Query("DELETE FROM watch_history WHERE awemeId = :id AND platformId = :platformId")
    suspend fun deleteById(id: String, platformId: Int)

    /** 清空历史（保留收藏，限定平台） */
    @Query("DELETE FROM watch_history WHERE platformId = :platformId AND isFavorite = 0")
    suspend fun clearHistory(platformId: Int)

    /** 清空全部（不限平台） */
    @Query("DELETE FROM watch_history")
    suspend fun clearAll()
}
