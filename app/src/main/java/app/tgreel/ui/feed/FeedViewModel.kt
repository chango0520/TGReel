package app.tgreel.ui.feed

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tgreel.TGReelApp
import app.tgreel.data.db.SavedItemEntity
import app.tgreel.data.model.AppSettings
import app.tgreel.data.model.AuthUiState
import app.tgreel.data.model.ChatFolderItem
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.ProxyConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface FeedEvent {
    data class Toast(val message: String) : FeedEvent
    data class DislikedWithUndo(val post: FeedPost) : FeedEvent
}

class FeedViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TGReelApp
    val td = app.tdRepository
    val repo = app.feedRepository
    val prefs = app.prefs
    val playerPool = app.playerPool
    val preloadScheduler = app.preloadScheduler

    val authState: StateFlow<AuthUiState> = td.authState
    val authSubmitting: StateFlow<Boolean> = td.authSubmitting
    val proxyHint: StateFlow<String?> = td.proxyHint
    val folders: StateFlow<List<ChatFolderItem>> = td.folders
    val connectionLabel: StateFlow<String> = td.connectionLabel
    val savedItems: StateFlow<List<SavedItemEntity>> = repo.savedItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<AppSettings> = prefs.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _activeFolderId = MutableStateFlow(0)
    val activeFolderId: StateFlow<Int> = _activeFolderId.asStateFlow()

    private val _rawPosts = MutableStateFlow<List<FeedPost>>(emptyList())
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _events = MutableSharedFlow<FeedEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    val posts: StateFlow<List<FeedPost>> = combine(
        _rawPosts,
        repo.likedKeys,
        repo.savedPostKeys
    ) { list, liked, saved ->
        val likedSet = liked.toSet()
        val savedSet = saved.toSet()
        list.map { post ->
            post.copy(
                isLiked = post.items.any { it.contentKey in likedSet },
                isSaved = post.postKey in savedSet
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var currentIndex = 0
    private var startedTd = false

    init {
        viewModelScope.launch {
            prefs.settings.collect { s ->
                if (!startedTd) {
                    startedTd = true
                    _isMuted.value = s.defaultMuted
                    td.start(s.apiId, s.apiHash, s.proxy)
                }
            }
        }
        viewModelScope.launch {
            td.authState.collect { state ->
                if (state is AuthUiState.Ready && _rawPosts.value.isEmpty()) {
                    refresh()
                    // Gentle automatic storage governance on startup
                    launch { td.optimizeStorage(settings.value.cacheLimitMb, forceClear = false) }
                }
            }
        }
    }

    // ---- Auth actions ----
    fun saveApiCredentials(apiId: Int, apiHash: String) {
        viewModelScope.launch {
            prefs.saveApiCredentials(apiId, apiHash)
            td.start(apiId, apiHash, settings.value.proxy)
        }
    }

    fun submitPhone(phone: String) {
        if (td.authSubmitting.value) return
        viewModelScope.launch { td.submitPhone(phone) }
    }

    fun submitCode(code: String) {
        if (td.authSubmitting.value) return
        viewModelScope.launch { td.submitCode(code) }
    }

    fun resendCode() {
        if (td.authSubmitting.value) return
        viewModelScope.launch { td.resendCode() }
    }

    fun submitPassword(password: String) {
        if (td.authSubmitting.value) return
        viewModelScope.launch { td.submitPassword(password) }
    }

    fun probeLocalProxy() {
        viewModelScope.launch {
            val detected = td.probeAndApplyLocalProxy()
            if (detected != null) {
                prefs.saveProxy(detected)
            }
        }
    }

    // ---- Feed loading ----
    fun selectFolder(folderId: Int) {
        if (_activeFolderId.value == folderId) {
            refresh()
            return
        }
        _activeFolderId.value = folderId
        refresh()
    }

    fun refresh() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            runCatching {
                val batch = repo.loadNextBatch(_activeFolderId.value, resetCursors = true)
                _rawPosts.value = batch
                currentIndex = 0
                if (batch.isNotEmpty()) {
                    preloadScheduler.schedule(batch, 0, settings.value.cellularAutoPlayMaxMb)
                }
            }.onFailure {
                _events.tryEmit(FeedEvent.Toast("拉取失败：${it.message ?: "请检查网络/Clash"}"))
            }
            _loading.value = false
        }
    }

    fun loadMoreIfNeeded(index: Int) {
        currentIndex = index
        val list = _rawPosts.value
        if (list.isNotEmpty()) {
            preloadScheduler.schedule(list, index, settings.value.cellularAutoPlayMaxMb)
            viewModelScope.launch { repo.markSeen(list[index]) }
        }
        if (!_loading.value && index >= list.size - 4) {
            viewModelScope.launch {
                _loading.value = true
                runCatching {
                    val more = repo.loadNextBatch(_activeFolderId.value, resetCursors = false)
                    val existingKeys = _rawPosts.value.map { it.postKey }.toSet()
                    val fresh = more.filter { it.postKey !in existingKeys }
                    if (fresh.isNotEmpty()) {
                        _rawPosts.update { it + fresh }
                    }
                }
                _loading.value = false
            }
        }
    }

    // ---- Post actions ----
    fun toggleLike(post: FeedPost) {
        viewModelScope.launch {
            repo.toggleLike(post, !post.isLiked)
        }
    }

    fun forceLike(post: FeedPost) {
        if (post.isLiked) return
        viewModelScope.launch {
            repo.toggleLike(post, true)
        }
    }

    fun toggleSave(post: FeedPost) {
        val target = !post.isSaved
        viewModelScope.launch {
            repo.toggleSaveToSavedMessages(post, target)
                .onSuccess { saved ->
                    _events.tryEmit(
                        FeedEvent.Toast(if (saved) "已收藏到 Telegram 我的收藏夹" else "已从收藏夹移除")
                    )
                }
                .onFailure {
                    _events.tryEmit(FeedEvent.Toast(it.message ?: "收藏失败"))
                }
        }
    }

    fun dislike(post: FeedPost) {
        viewModelScope.launch {
            repo.dislike(post)
            _rawPosts.update { list -> list.filterNot { it.postKey == post.postKey } }
            _events.tryEmit(FeedEvent.DislikedWithUndo(post))
        }
    }

    fun undoDislike(post: FeedPost) {
        viewModelScope.launch {
            repo.undoDislike(post)
            _rawPosts.update { list ->
                val insertAt = currentIndex.coerceIn(0, list.size)
                list.toMutableList().apply { add(insertAt, post) }
            }
        }
    }

    fun toggleMute() {
        _isMuted.value = !_isMuted.value
    }

    fun openOriginalMessage(chatId: Long, messageId: Long, isAlbum: Boolean) {
        viewModelScope.launch {
            val link = td.getMessageLink(chatId, messageId, isAlbum)
            if (link != null) {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    app.startActivity(intent)
                }.onFailure {
                    _events.tryEmit(FeedEvent.Toast("未找到可打开的 Telegram 客户端"))
                }
            } else {
                _events.tryEmit(FeedEvent.Toast("该消息暂无法生成直达链接"))
            }
        }
    }

    suspend fun loadInitialPosition(item: MediaItem): Long = repo.getSavedPosition(item)

    fun savePosition(item: MediaItem, positionMs: Long) {
        viewModelScope.launch { repo.savePosition(item, positionMs) }
    }

    // ---- Saved & Settings ----
    fun removeSaved(item: SavedItemEntity) {
        viewModelScope.launch {
            repo.removeSavedRecord(item)
            _events.tryEmit(FeedEvent.Toast("已移除"))
        }
    }

    fun saveProxy(config: ProxyConfig) {
        viewModelScope.launch {
            prefs.saveProxy(config)
            td.applyProxy(config)
                .onSuccess {
                    _events.tryEmit(
                        FeedEvent.Toast(if (config.mode.name == "NONE") "已切换为直连 / Clash TUN" else "代理已应用")
                    )
                }
                .onFailure {
                    _events.tryEmit(FeedEvent.Toast("代理设置失败：${it.message}"))
                }
        }
    }

    fun setDefaultMuted(muted: Boolean) {
        viewModelScope.launch {
            prefs.setDefaultMuted(muted)
            _isMuted.value = muted
        }
    }

    fun setCellularMaxMb(maxMb: Int) {
        viewModelScope.launch { prefs.setCellularMaxMb(maxMb) }
    }

    fun setCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { prefs.setCacheLimitMb(limitMb) }
    }

    fun clearCacheNow() {
        viewModelScope.launch {
            td.optimizeStorage(settings.value.cacheLimitMb, forceClear = true)
                .onSuccess { _events.tryEmit(FeedEvent.Toast("已清理临时缓存")) }
                .onFailure { _events.tryEmit(FeedEvent.Toast("清理失败：${it.message}")) }
        }
    }

    fun logout() {
        viewModelScope.launch {
            playerPool.releaseAll()
            td.logout()
            _rawPosts.value = emptyList()
        }
    }

    override fun onCleared() {
        super.onCleared()
        preloadScheduler.cancel()
        playerPool.releaseAll()
    }
}
