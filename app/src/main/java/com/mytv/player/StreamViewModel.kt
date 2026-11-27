package com.mytv.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.mytv.data.FeedRepository
import com.mytv.data.VideoInfo
import com.mytv.data.history.WatchHistory
import com.mytv.data.history.AppDatabase
import com.mytv.data.settings.SettingsRepository
import com.mytv.data.source.DouyinSource
import com.mytv.data.source.Platform
import com.mytv.data.source.VideoSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 视频流 UI 状态 */
sealed interface StreamUiState {
    data object Loading : StreamUiState
    data class Ready(val videos: List<VideoInfo>) : StreamUiState
    data class Error(val message: String) : StreamUiState
}

/**
 * 沉浸式视频流 ViewModel（播放器 + 续播 + 自动连播）。
 *
 * 播放队列策略：
 *  队列只放当前一个视频；切下一个统一走 onPageChanged -> playAt 重建，
 *  保证「播放器当前项 / 索引 / UI」一致。
 *  自动连播（开）：播完触发 STATE_ENDED -> 切下一个；到流末尾自动加载更多。
 *  自动连播（关）：repeatMode=ONE，当前视频循环播放。
 *
 * 进度记忆 —— Room：
 *  每 3 秒保存当前播放位置；切换视频前立即保存。
 *  切到某视频时查历史位置，未看完则续播。
 */
class StreamViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = FeedRepository()
    private val historyDao = AppDatabase.get(application).watchHistoryDao()
    private val settingsRepo = SettingsRepository.get(application)

    /** 当前播放设置（DataStore 收集） */
    private var currentSettings = SettingsRepository.Settings()
    private var settingsJob: Job? = null
    /** 上一次的横屏过滤偏好，用于检测变化后重建流 */
    private var lastLandscapeOnly: Boolean? = null
    /** 上一次的平台 ID，用于检测平台切换后换源重载 */
    private var lastPlatform: Int? = null

    /** 根据平台 ID 创建对应数据源 */
    private fun createSource(platformId: Int): VideoSource = when (Platform.fromId(platformId)) {
        Platform.DOUYIN -> DouyinSource()
        Platform.XIAOHONGSHU -> com.mytv.data.source.XiaohongshuSource()
        Platform.KUAISHOU -> com.mytv.data.source.KuaishouSource()
    }

    private val _uiState = MutableStateFlow<StreamUiState>(StreamUiState.Loading)
    val uiState: StateFlow<StreamUiState> = _uiState.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _controlsVisible = MutableStateFlow(false)
    val controlsVisible: StateFlow<Boolean> = _controlsVisible.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    val currentVideo: VideoInfo?
        get() = (uiState.value as? StreamUiState.Ready)?.videos?.getOrNull(currentIndex.value)

    /** 进度保存定时任务 */
    private var progressJob: Job? = null

    val exoPlayer: ExoPlayer by lazy {
        ExoPlayer.Builder(application).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    _isPlaying.value = playing
                }

                /** 自动连播：当前视频播完切到下一个（REPEAT_MODE_OFF 时触发） */
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && currentSettings.autoNext) {
                        val list = (uiState.value as? StreamUiState.Ready)?.videos ?: return
                        val next = _currentIndex.value + 1
                        if (next < list.size) {
                            onPageChanged(next)
                        } else {
                            // 流末尾：先加载更多，加载后再切（下方 loadMore 会扩展列表）
                            loadMore(thenPlayIndex = next)
                        }
                    }
                }
            })
        }
    }

    init {
        // 首屏加载由 collectSettings 首次收集到平台后触发，避免用错平台重复加载
        startProgressSaver()
        collectSettings()
    }

    /** 收集设置变更并即时应用到播放器 */
    private fun collectSettings() {
        settingsJob?.cancel()
        settingsJob = viewModelScope.launch {
            settingsRepo.settingsFlow.collect { settings ->
                val isFirstCollect = lastPlatform == null
                val qualityChanged = settings.qualityMode != currentSettings.qualityMode
                val landscapeChanged = !isFirstCollect &&
                    lastLandscapeOnly != settings.landscapeOnly
                val platformChanged = !isFirstCollect && lastPlatform != settings.platform

                lastLandscapeOnly = settings.landscapeOnly
                lastPlatform = settings.platform
                currentSettings = settings

                // 倍速与自动连播对所有场景即时生效（放在分支之前）
                exoPlayer.setPlaybackParameters(
                    androidx.media3.common.PlaybackParameters(settings.speed)
                )
                exoPlayer.repeatMode = if (settings.autoNext) {
                    Player.REPEAT_MODE_OFF
                } else {
                    Player.REPEAT_MODE_ONE
                }

                // 平台首屏/切换：换源并重新加载。首次收集也走这里（读取持久化平台）
                if (isFirstCollect || platformChanged) {
                    repository.setSource(createSource(settings.platform))
                    repository.landscapeOnly = settings.landscapeOnly
                    loadInitial()
                    return@collect
                }

                // 横屏过滤偏好变化：重建流
                if (landscapeChanged) {
                    repository.landscapeOnly = settings.landscapeOnly
                    loadInitial()
                    return@collect
                }

                // 清晰度变更：重新加载当前视频
                if (qualityChanged && uiState.value is StreamUiState.Ready) {
                    playAt(_currentIndex.value)
                }
            }
        }
    }

    /** 首次加载 */
    fun loadInitial() {
        viewModelScope.launch {
            _uiState.value = StreamUiState.Loading
            val result = repository.loadInitial()
            result.fold(
                onSuccess = {
                    val list = repository.currentList()
                    if (list.isEmpty()) {
                        _uiState.value = StreamUiState.Error("没有加载到视频")
                    } else {
                        _uiState.value = StreamUiState.Ready(list)
                        _currentIndex.value = 0
                        playAt(0)
                    }
                },
                onFailure = { _uiState.value = StreamUiState.Error(it.message ?: "加载失败") },
            )
        }
    }

    /**
     * 页面切换：统一重建队列播放，保证「播放器当前项 / 索引 / UI」三者一致。
     * 自动连播（STATE_ENDED）与手动上下滑都走这里。
     */
    fun onPageChanged(index: Int) {
        if (index == _currentIndex.value) return
        val list = (uiState.value as? StreamUiState.Ready)?.videos ?: return
        if (index !in list.indices) return

        // 切换前保存当前视频进度（此时 _currentIndex 仍是旧值）
        saveProgressNow()
        _currentIndex.value = index
        playAt(index)

        // 接近末尾时预加载更多数据（不影响当前播放）
        if (index >= list.size - 2) loadMore()
    }

    /** 重建播放队列并播放指定位置（带续播 + 清晰度偏好） */
    private fun playAt(index: Int) {
        val list = (uiState.value as? StreamUiState.Ready)?.videos ?: return
        val mode = currentSettings.qualityMode
        // 队列只放当前视频：自动连播由 STATE_ENDED 事件驱动切下一个。
        // 若预放下一个，REPEAT_MODE_OFF 会把它自动播掉且不更新索引，造成连播错位/重复。
        val url = list.getOrNull(index)?.playUrlFor(mode) ?: return
        exoPlayer.setMediaItems(listOf(MediaItem.fromUri(url)), 0, 0L)
        exoPlayer.prepare()
        exoPlayer.play()
        applyResumePosition(list[index])
    }

    /** 查询历史位置并续播 */
    private fun applyResumePosition(video: VideoInfo) {
        viewModelScope.launch {
            val pos = historyDao.resumePosition(video.awemeId, video.platformId) ?: 0L
            if (pos > 0L) {
                // 命中历史进度则续播（不再显示提示）
                exoPlayer.seekTo(pos)
            }
        }
    }

    /** 立即保存当前播放进度（保留已有收藏状态） */
    private fun saveProgressNow() {
        val video = currentVideo ?: return
        val pos = exoPlayer.currentPosition
        if (pos <= 0L) return
        viewModelScope.launch {
            val favorite = historyDao.findById(video.awemeId, video.platformId)?.isFavorite ?: false
            historyDao.save(
                WatchHistory(
                    awemeId = video.awemeId,
                    platformId = video.platformId,
                    title = video.title,
                    author = video.author,
                    cover = video.cover,
                    playUrl = video.bestPlayUrl(),
                    positionMs = pos,
                    durationMs = exoPlayer.duration.takeIf { it > 0 } ?: video.durationMs,
                    lastWatchAt = System.currentTimeMillis(),
                    isFavorite = favorite,
                )
            )
        }
    }

    /**
     * 切换当前视频收藏状态。
     * 若视频尚无历史记录，先构造一条再更新收藏标记。
     */
    fun toggleFavorite() {
        val video = currentVideo ?: return
        viewModelScope.launch {
            val existing = historyDao.findById(video.awemeId, video.platformId)
            val newState = !(existing?.isFavorite ?: false)
            historyDao.save(
                WatchHistory(
                    awemeId = video.awemeId,
                    platformId = video.platformId,
                    title = video.title,
                    author = video.author,
                    cover = video.cover,
                    playUrl = existing?.playUrl ?: video.bestPlayUrl(),
                    positionMs = existing?.positionMs ?: 0L,
                    durationMs = existing?.durationMs ?: video.durationMs,
                    lastWatchAt = System.currentTimeMillis(),
                    isFavorite = newState,
                )
            )
            _favoriteToast.value = if (newState) "已加入收藏" else "已取消收藏"
        }
    }

    /** 收藏操作提示（一次性事件，UI 消费后清空） */
    private val _favoriteToast = MutableStateFlow<String?>(null)
    val favoriteToast: StateFlow<String?> = _favoriteToast.asStateFlow()
    fun clearFavoriteToast() { _favoriteToast.value = null }

    /**
     * 从历史/收藏页按 ID 播放：解析直链后把该视频放到流首位并播放。
     * @return 是否成功发起
     */
    fun playById(id: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val pid = repository.currentPlatform.id
            // 先走网络回源；失败则用本地缓存的 playUrl 兜底（快手详情接口不可用）
            val video = repository.resolveById(id).getOrNull()
                ?: historyDao.findById(id, pid)?.let { repository.resolveFromCache(it) }
            if (video == null) {
                onResult(false)
                return@launch
            }
            repository.prepend(video)
            val list = repository.currentList()
            _uiState.value = StreamUiState.Ready(list)
            _currentIndex.value = 0
            playAt(0)
            onResult(true)
        }
    }

    /** 每 3 秒保存一次进度 */
    private fun startProgressSaver() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (isActive) {
                delay(3_000)
                if (exoPlayer.isPlaying) saveProgressNow()
            }
        }
    }

    private fun loadMore(thenPlayIndex: Int? = null) {
        viewModelScope.launch {
            val result = repository.loadMore()
            result.fold(
                onSuccess = { added ->
                    if (added > 0) {
                        _uiState.value = StreamUiState.Ready(repository.currentList())
                        // 自动连播到流末尾后，加载成功则切到下一个
                        if (thenPlayIndex != null && thenPlayIndex < repository.currentList().size) {
                            onPageChanged(thenPlayIndex)
                        }
                    }
                },
                onFailure = { /* 不影响当前播放 */ },
            )
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
            saveProgressNow()
        } else {
            exoPlayer.play()
        }
    }

    fun toggleControls() {
        _controlsVisible.value = !_controlsVisible.value
    }

    fun seekBy(deltaMs: Long) {
        val target = (exoPlayer.currentPosition + deltaMs)
            .coerceIn(0, exoPlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        exoPlayer.seekTo(target)
    }

    override fun onCleared() {
        progressJob?.cancel()
        settingsJob?.cancel()
        saveProgressNow()
        exoPlayer.release()
        super.onCleared()
    }
}
