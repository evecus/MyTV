package com.mytv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import com.mytv.data.history.WatchHistory
import com.mytv.data.settings.SettingsRepository
import com.mytv.data.source.Platform
import com.mytv.player.MyViewModel

/**
 * 「我的」页 —— 观看历史 / 我的收藏 / 播放设置。
 *
 * 遥控器（焦点可在「顶部导航栏」与「内容区」间切换）：
 *   上      -> 内容区到顶时跳到顶部导航栏（焦点落在当前 Tab）；否则内容区上移
 *   下      -> 从导航栏回到内容区顶部；或在内容区下移
 *   左/右   -> 导航栏内移动焦点 / 内容区：列表页左右移动卡片焦点、设置页调整数值（均不切 Tab）
 *   说明    -> Tab 只能通过顶部导航栏切换（左右移焦点 + OK 确认）；内容区四向键只移动焦点
 *   OK     -> 导航栏内确认：切到焦点所在 Tab 并显示内容，焦点留在导航栏原位 / 内容区播放或切换设置值
 *              设置页「视频平台」行按 OK：确认平台切换 -> 保存 -> 重启 App（左右键仅预览不生效）
 *   删除键  -> 删除选中项（历史/收藏页，仅内容区）
 *   返回键  -> 回到视频流
 */
@Composable
fun MyScreen(
    viewModel: MyViewModel,
    onPlay: (String) -> Unit,
    onBack: () -> Unit,
) {
    val tab by viewModel.tab.collectAsState()
    val history by viewModel.history.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val settings by viewModel.settings.collectAsState(SettingsRepository.Settings())
    val list = when (tab) {
        0 -> history
        1 -> favorites
        else -> emptyList()
    }

    val focusRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var selected by remember { mutableIntStateOf(0) }
    // 设置页当前选中项：0=平台 1=清晰度 2=倍速 3=自动连播 4=仅横屏
    var settingSelected by remember { mutableIntStateOf(0) }
    // 焦点区域：true=顶部导航栏，false=内容区。上键到顶进入导航，下键离开导航回到内容
    var navFocused by remember { mutableStateOf(false) }
    // 导航栏内的焦点索引（0=观看历史 1=我的收藏 2=播放设置），与当前显示的 tab 分离：
    // 左右键只移动这个焦点，按 OK 确认后才把内容 tab 切到它
    var navSelected by remember { mutableIntStateOf(0) }
    // 平台切换的暂存索引：左右键先改这里（仅预览），按 OK 才真正保存并重启 App
    var pendingPlatformIdx by remember { mutableIntStateOf(-1) }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.refresh()
        focusRequester.requestFocus()
    }
    // 生效平台变化时，暂存值复位到当前生效平台（重启后首次进入、或外部改动时）
    LaunchedEffect(settings.platform) {
        pendingPlatformIdx = -1
    }
    LaunchedEffect(tab, list.size) {
        if (selected >= list.size) selected = 0
    }
    LaunchedEffect(selected) {
        if (tab in 0..1 && selected in list.indices) gridState.animateScrollToItem(selected)
    }

    // 设置项当前值与可选数量
    val settingCount = 5
    val platformCount = Platform.entries.size
    val activePlatformIdx = Platform.fromId(settings.platform).ordinal
    // 预览用的平台索引：暂存优先，未暂存时用当前生效平台
    val previewPlatformIdx = if (pendingPlatformIdx >= 0) pendingPlatformIdx else activePlatformIdx
    val platformChanged = previewPlatformIdx != activePlatformIdx // 是否有未确认的切换
    val qualityCount = SettingsRepository.QUALITY_LABELS.size
    val speedCount = SettingsRepository.SPEEDS.size
    val currentQuality = settings.qualityMode.coerceIn(0, qualityCount - 1)
    val currentSpeedIdx = SettingsRepository.SPEEDS.indexOf(settings.speed).let { if (it < 0) 2 else it }

    /** 左右键：只改暂存平台预览，不生效、不重启 */
    fun previewPlatform(delta: Int) {
        pendingPlatformIdx = (previewPlatformIdx + delta + platformCount) % platformCount
    }

    /** 重启 App：从 launcher 拉起自身进程，让新设置彻底生效 */
    fun restartApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (intent != null) {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(intent)
            kotlin.system.exitProcess(0)
        }
    }

    /** OK 键：确认平台切换 -> 保存设置 -> 重启 App；无变化则只复位暂存 */
    fun confirmPlatform() {
        if (!platformChanged) {
            pendingPlatformIdx = -1
            return
        }
        val target = Platform.entries[previewPlatformIdx]
        viewModel.setPlatform(target.id, onDone = { restartApp() })
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E0E0E))
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionUp, Key(KeyEvent.KEYCODE_CHANNEL_UP) -> {
                        if (navFocused) {
                            // 已在导航栏：仍在导航栏内，不越界
                            true
                        } else {
                            // 内容区：到顶则进入导航栏，否则内容区上移
                            val atTop = if (tab == 2) settingSelected == 0 else selected < 3
                            if (atTop) {
                                navSelected = tab // 焦点先落在当前显示的 Tab 上
                                navFocused = true
                            } else if (tab == 2) {
                                settingSelected -= 1
                            } else {
                                selected -= 3
                            }
                            true
                        }
                    }
                    Key.DirectionDown, Key(KeyEvent.KEYCODE_CHANNEL_DOWN) -> {
                        if (navFocused) {
                            // 导航栏 -> 内容区顶部：仅移动焦点并归位到第一行，不切换 Tab（切 Tab 只在 OK 确认时发生）
                            if (tab == 2) settingSelected = 0 else selected = 0
                            navFocused = false
                            true
                        } else {
                            // 内容区下移
                            if (tab == 2) settingSelected = (settingSelected + 1).coerceAtMost(settingCount - 1)
                            else selected = (selected + 3).coerceAtMost((list.size - 1).coerceAtLeast(0))
                            true
                        }
                    }
                    Key.DirectionLeft -> {
                        if (navFocused) {
                            // 导航栏内：只移动焦点，不切换内容 Tab
                            navSelected = (navSelected - 1).coerceAtLeast(0)
                        } else if (tab == 2) {
                            // 设置页：减小当前项的值
                            when (settingSelected) {
                                0 -> previewPlatform(-1)
                                1 -> viewModel.setQualityMode((currentQuality - 1).coerceAtLeast(0))
                                2 -> viewModel.setSpeed(SettingsRepository.SPEEDS[(currentSpeedIdx - 1).coerceAtLeast(0)])
                                3 -> viewModel.setAutoNext(!settings.autoNext)
                                4 -> viewModel.setLandscapeOnly(!settings.landscapeOnly)
                            }
                        } else {
                            // 列表/收藏页：左右移动焦点（三列网格左移一格），不切 Tab
                            selected = (selected - 1).coerceAtLeast(0)
                        }
                        true
                    }
                    Key.DirectionRight -> {
                        if (navFocused) {
                            // 导航栏内：只移动焦点，不切换内容 Tab
                            navSelected = (navSelected + 1).coerceAtMost(2)
                        } else if (tab == 2) {
                            // 设置页：增大当前项的值
                            when (settingSelected) {
                                0 -> previewPlatform(1)
                                1 -> viewModel.setQualityMode((currentQuality + 1).coerceAtMost(qualityCount - 1))
                                2 -> viewModel.setSpeed(SettingsRepository.SPEEDS[(currentSpeedIdx + 1).coerceAtMost(speedCount - 1)])
                                3 -> viewModel.setAutoNext(!settings.autoNext)
                                4 -> viewModel.setLandscapeOnly(!settings.landscapeOnly)
                            }
                        } else {
                            // 列表/收藏页：左右移动焦点（三列网格右移一格），不切 Tab
                            selected = (selected + 1).coerceAtMost((list.size - 1).coerceAtLeast(0))
                        }
                        true
                    }
                    Key.Enter, Key.DirectionCenter -> {
                        if (navFocused) {
                            // 导航栏按 OK：确认切换到焦点所在 Tab，内容随之切换；焦点仍在导航栏原位
                            // （要进内容区需再按下键，避免焦点从导航栏突然弹走）
                            viewModel.setTab(navSelected)
                            selected = 0
                        } else {
                            when (tab) {
                                0, 1 -> list.getOrNull(selected)?.let { onPlay(it.awemeId) }
                                2 -> when (settingSelected) {
                                    0 -> confirmPlatform() // 确认平台切换 -> 保存 -> 重启 App
                                    1 -> viewModel.setQualityMode((currentQuality + 1) % qualityCount)
                                    2 -> viewModel.setSpeed(SettingsRepository.SPEEDS[(currentSpeedIdx + 1) % speedCount])
                                    3 -> viewModel.setAutoNext(!settings.autoNext)
                                    4 -> viewModel.setLandscapeOnly(!settings.landscapeOnly)
                                }
                            }
                        }
                        true
                    }
                    Key.Backspace, Key(KeyEvent.KEYCODE_FORWARD_DEL) -> {
                        if (!navFocused && tab in 0..1) list.getOrNull(selected)?.let { viewModel.delete(it.awemeId) }
                        true
                    }
                    Key.Escape, Key(KeyEvent.KEYCODE_BACK) -> { onBack(); true }
                    else -> false
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp)) {
            // 顶部标题 + Tab
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = "我的", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(16.dp))
                Text(
                    text = Platform.fromId(settings.platform).label,
                    color = Color(0xFF00E5D4),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color(0xFF1A3A38), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(16.dp))
                TabChip("观看历史 (${history.size})", active = tab == 0, focused = navFocused && navSelected == 0)
                Spacer(Modifier.width(14.dp))
                TabChip("我的收藏 (${favorites.size})", active = tab == 1, focused = navFocused && navSelected == 1)
                Spacer(Modifier.width(14.dp))
                TabChip("播放设置", active = tab == 2, focused = navFocused && navSelected == 2)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (navFocused) "【顶部导航】左右移动焦点 · OK 确认切换(焦点留原地) · 下键进入内容"
                       else if (tab == 2) "上键回到顶部导航 · 上下选择 · 左右调整数值 · OK确认(平台行确认后重启)"
                       else "上键回到顶部导航 · 上下左右移动焦点(不切Tab) · OK 播放 · 删除键移除",
                color = Color(0xFF888888),
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(20.dp))

            when (tab) {
                0, 1 -> ListContent(
                    tab = tab,
                    list = list,
                    selected = if (navFocused) -1 else selected, // 导航聚焦时内容区不高亮
                    gridState = gridState,
                    onPlay = onPlay,
                )
                2 -> SettingsContent(
                    settings = settings,
                    selected = if (navFocused) -1 else settingSelected,
                    previewPlatformIdx = previewPlatformIdx,
                    platformChanged = platformChanged,
                    qualityLabels = SettingsRepository.QUALITY_LABELS,
                    speeds = SettingsRepository.SPEEDS,
                )
            }
        }
    }
}

@Composable
private fun ListContent(
    tab: Int,
    list: List<WatchHistory>,
    selected: Int,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    onPlay: (String) -> Unit,
) {
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = if (tab == 0) "还没有观看记录\n去播放一个视频吧" else "还没有收藏\n播放时按菜单键收藏",
                color = Color(0xFF777777),
                fontSize = 20.sp,
                textAlign = TextAlign.Center,
                lineHeight = 32.sp,
            )
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            itemsIndexed(list) { index, item ->
                HistoryCard(item = item, selected = index == selected, onClick = { onPlay(item.awemeId) })
            }
        }
    }
}

@Composable
private fun SettingsContent(
    settings: SettingsRepository.Settings,
    selected: Int,
    previewPlatformIdx: Int,
    platformChanged: Boolean,
    qualityLabels: List<String>,
    speeds: List<Float>,
) {
    val quality = settings.qualityMode.coerceIn(0, qualityLabels.size - 1)
    val speedIdx = speeds.indexOf(settings.speed).let { if (it < 0) 2 else it }
    val activePlatform = Platform.fromId(settings.platform)
    val previewPlatform = Platform.entries[previewPlatformIdx.coerceIn(0, Platform.entries.size - 1)]
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingRow(
            label = "视频平台",
            value = if (platformChanged) "◀ ${previewPlatform.label} ▶  按OK确认并重启" else "◀ ${activePlatform.label} ▶",
            selected = selected == 0,
            highlight = platformChanged,
        )
        SettingRow(
            label = "清晰度",
            value = qualityLabels[quality] + if (previewPlatform != Platform.DOUYIN) "（该平台单一直链）" else "",
            selected = selected == 1,
        )
        SettingRow(
            label = "播放倍速",
            value = "${speeds[speedIdx]}x",
            selected = selected == 2,
        )
        SettingRow(
            label = "自动连播",
            value = if (settings.autoNext) "开（播完切下一个）" else "关（单集循环）",
            selected = selected == 3,
        )
        SettingRow(
            label = "影视横屏优先",
            value = if (settings.landscapeOnly) "开（横屏影视长视频排前面）" else "关（默认推荐流）",
            selected = selected == 4,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "视频平台：左右选择抖音/小红书/快手（仅预览），按 OK 确认并重启 App 后生效\n清晰度：抖音多档可选，小红书/快手为单一直链\n倍速：播放在线生效\n自动连播：开启后视频播完自动切到下一个；关闭则单个视频循环播放\n影视横屏优先：按「横屏+长视频+影视解说」加权排序（切换时重建视频流）",
            color = Color(0xFF888888),
            fontSize = 13.sp,
            lineHeight = 22.sp,
        )
    }
}

@Composable
private fun SettingRow(label: String, value: String, selected: Boolean, highlight: Boolean = false) {
    val accent = if (highlight) Color(0xFFFFB300) else Color(0xFF00E5D4) // 待确认用橙色强调
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0xFF1A1A1A) else Color(0xFF141414))
            .then(
                if (selected) Modifier.border(3.dp, accent, RoundedCornerShape(12.dp))
                else Modifier.border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(12.dp))
            )
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = Color.White, fontSize = 20.sp, modifier = Modifier.width(200.dp))
        Text(text = value, color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TabChip(text: String, active: Boolean, focused: Boolean) {
    Text(
        text = text,
        color = if (active) Color(0xFF000000) else Color(0xFFCCCCCC),
        fontSize = 18.sp,
        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .background(
                color = if (active) Color(0xFF00E5D4) else Color(0xFF2A2A2A),
                shape = RoundedCornerShape(20.dp),
            )
            .then(
                if (focused) Modifier.border(3.dp, Color(0xFFFFFFFF), RoundedCornerShape(20.dp))
                else Modifier
            )
            .padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
private fun HistoryCard(item: WatchHistory, selected: Boolean, onClick: () -> Unit) {
    val progress = if (item.durationMs > 0) {
        (item.positionMs.toFloat() / item.durationMs).coerceIn(0f, 1f)
    } else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1A1A1A))
            .then(
                if (selected) Modifier.border(3.dp, Color(0xFF00E5D4), RoundedCornerShape(12.dp))
                else Modifier.border(1.dp, Color(0xFF333333), RoundedCornerShape(12.dp))
            )
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF2A2A2A)),
        ) {
            if (!item.cover.isNullOrBlank()) {
                AsyncImage(
                    model = item.cover,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (item.isFavorite) {
                Text(text = "★", color = Color(0xFFFFC107), fontSize = 22.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(text = item.title.ifBlank { "（无标题）" }, color = Color.White, fontSize = 15.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text(text = "@${item.author}", color = Color(0xFF999999), fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        if (progress > 0f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Color(0xFF00E5D4),
                trackColor = Color(0xFF333333),
            )
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}
