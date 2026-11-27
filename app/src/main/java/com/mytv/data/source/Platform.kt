package com.mytv.data.source

/**
 * 聚合短视频支持的平台。
 *
 * @param id 持久化用整数值（DataStore / Room），顺序稳定，不随显示名变化
 * @param label UI 显示的平台名
 * @param sourceTag 写入 VideoInfo.source 的标记
 */
enum class Platform(
    val id: Int,
    val label: String,
    val sourceTag: String,
) {
    DOUYIN(0, "抖音", "douyin_feed"),
    XIAOHONGSHU(1, "小红书", "xiaohongshu_ssr"),
    KUAISHOU(2, "快手", "kuaishou_graphql"),
    ;

    companion object {
        /** 默认平台：抖音 */
        const val DEFAULT_ID = 0

        fun fromId(id: Int): Platform = entries.firstOrNull { it.id == id } ?: DOUYIN
    }
}
