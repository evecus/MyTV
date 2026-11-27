package com.mytv.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mytv.data.history.AppDatabase
import com.mytv.data.history.WatchHistory
import com.mytv.data.settings.SettingsRepository
import com.mytv.data.source.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 「我的」页 ViewModel —— 观看历史 + 收藏列表（按当前平台隔离）。
 *
 * 数据来自 Room（WatchHistory 表，联合主键 awemeId+platformId）。
 * 每次进入页面或切换平台时主动 refresh，保证列表为当前平台数据。
 */
class MyViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = AppDatabase.get(application).watchHistoryDao()
    private val settingsRepo = SettingsRepository.get(application)

    /** 播放设置（供设置页读写） */
    val settings = settingsRepo.settingsFlow

    /** 当前平台 ID（随设置变化） */
    private val _platformId = MutableStateFlow(Platform.DEFAULT_ID)
    val platformId: StateFlow<Int> = _platformId.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { _platformId.value = it.platform }
        }
    }

    fun setQualityMode(mode: Int) { viewModelScope.launch { settingsRepo.setQualityMode(mode) } }
    fun setSpeed(speed: Float) { viewModelScope.launch { settingsRepo.setSpeed(speed) } }
    fun setAutoNext(enabled: Boolean) { viewModelScope.launch { settingsRepo.setAutoNext(enabled) } }
    fun setLandscapeOnly(enabled: Boolean) { viewModelScope.launch { settingsRepo.setLandscapeOnly(enabled) } }
    /** 设置平台；onDone 在设置写入 DataStore 完成后回调（用于"确认后重启 App"保证时序） */
    fun setPlatform(platformId: Int, onDone: (() -> Unit)? = null) {
        viewModelScope.launch {
            settingsRepo.setPlatform(platformId)
            onDone?.invoke()
        }
    }

    private val _history = MutableStateFlow<List<WatchHistory>>(emptyList())
    val history: StateFlow<List<WatchHistory>> = _history.asStateFlow()

    private val _favorites = MutableStateFlow<List<WatchHistory>>(emptyList())
    val favorites: StateFlow<List<WatchHistory>> = _favorites.asStateFlow()

    /** 0=观看历史 1=我的收藏 2=播放设置 */
    private val _tab = MutableStateFlow(0)
    val tab: StateFlow<Int> = _tab.asStateFlow()

    fun refresh() {
        val pid = _platformId.value
        viewModelScope.launch {
            _history.value = dao.recent(pid, 200)
            _favorites.value = dao.favorites(pid, 200)
        }
    }

    fun setTab(index: Int) { _tab.value = index }

    fun delete(id: String) {
        val pid = _platformId.value
        viewModelScope.launch {
            dao.deleteById(id, pid)
            refresh()
        }
    }

    fun clearHistory() {
        val pid = _platformId.value
        viewModelScope.launch {
            dao.clearHistory(pid)
            refresh()
        }
    }
}
