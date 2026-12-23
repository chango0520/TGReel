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
import app.tgreel.data.model.ChatSourceItem
import app.tgreel.data.model.FeedPost
import app.tgreel.data.model.MediaFilter
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.repo.SaveResult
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

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    private val _hasMore = MutableStateFlow(true)
    val hasMore: StateFlow<Boolean> = _hasMore.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    /** Bumped only when user switches folder or explicitly refreshes — never on tab return! */
    private val _scrollToTopToken = MutableStateFlow(0)
    val scrollToTopToken: StateFlow<Int> = _scrollToTopToken.asStateFlow()

    /** Tracks the active feed postKey that has already decoded its first frame so prewarm waits. */
    private val _firstFramePostKey = MutableStateFlow<String?>(null)
    val firstFramePostKey: StateFlow<String?> = _firstFramePostKey.asStateFlow()

    private val _availableChats = MutableStateFlow<List<ChatSourceItem>>(emptyList())
    val availableChats: StateFlow<List<ChatSourceItem>> = _availableChats.asStateFlow()

    private val _chatsLoading = MutableStateFlow(false)
    val chatsLoading: StateFlow<Boolean> = _chatsLoading.asStateFlow()

    private val _savedPosts = MutableStateFlow<List<FeedPost>>(emptyList())
    val savedPosts: StateFlow<List<FeedPost>> = _savedPosts.asStateFlow()

    private val _savedLoading = MutableStateFlow(false)
    val savedLoading: StateFlow<Boolean> = _savedLoading.asStateFlow()

    private var savedCursor = 0L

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

    /** Persisted index for tab switching / state preservation (zero jumps back to 0). */
    var currentFeedIndex: Int = 0
        private set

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
                    loadInitialFeed()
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

    private fun loadInitialFeed() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            _firstFramePostKey.value = null
            runCatching {
                val first = repo.loadNextBatch(_activeFolderId.value, settings.value, emptySet(), resetCursors = false)
                val batch = if (first.posts.isNotEmpty()) first else {
                    repo.loadNextBatch(_activeFolderId.value, settings.value, emptySet(), resetCursors = true)
                }
                _rawPosts.value = batch.posts
                _hasMore.value = batch.hasMore
                currentFeedIndex = 0
                if (batch.posts.firstOrNull()?.leadItem?.isVideoLike == false) {
                    preloadScheduler.schedule(batch.posts, 0, settings.value.cellularAutoPlayMaxMb)
                }
                // Auto top-up if a folder only returned a few items so user doesn't stall immediately
                if (batch.posts.size < 12 && batch.hasMore) {
                    appendMoreInternal()
                }
            }.onFailure {
                _events.tryEmit(FeedEvent.Toast("拉取失败：${it.message ?: "请检查网络/Clash"}"))
            }
            _loading.value = false
        }
    }

    fun refresh() {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            _firstFramePostKey.value = null
            runCatching {
                val res = repo.loadNextBatch(_activeFolderId.value, settings.value, emptySet(), resetCursors = true)
                _rawPosts.value = res.posts
                _hasMore.value = res.hasMore
                currentFeedIndex = 0
                _scrollToTopToken.update { it + 1 }
                if (res.posts.firstOrNull()?.leadItem?.isVideoLike == false) {
                    preloadScheduler.schedule(res.posts, 0, settings.value.cellularAutoPlayMaxMb)
                }
                if (res.posts.size < 12 && res.hasMore) {
                    appendMoreInternal()
                }
            }.onFailure {
                _events.tryEmit(FeedEvent.Toast("拉取失败：${it.message ?: "请检查网络/Clash"}"))
            }
            _loading.value = false
        }
    }

    /** Called by VideoSurface once active video decodes its first frame (marks active stream). */
    fun onActiveFirstFrame(postKey: String) {
        _firstFramePostKey.value = postKey
        val list = _rawPosts.value
        val idx = list.indexOfFirst { it.postKey == postKey }
        if (idx >= 0) {
            val lead = list[idx].leadItem
            if (lead.isVideoLike && lead.fileId > 0) {
                td.setActiveStreamFile(lead.fileId)
            }
        }
    }

    /** Called once active video starts smoothly (1.2s after first frame or >=2s buffer). */
    fun onActiveReadyToPreload(postKey: String) {
        val list = _rawPosts.value
        val idx = list.indexOfFirst { it.postKey == postKey }
        if (idx >= 0) {
            val nextVideo = list.drop(idx + 1).take(4).firstOrNull { it.leadItem.isVideoLike }
            var prewarmedFileId = -1
            if (nextVideo != null && nextVideo.leadItem.fileId > 0) {
                val onWifi = preloadScheduler.isUnmeteredNetwork()
                val maxBytes = settings.value.cellularAutoPlayMaxMb.toLong() * 1024L * 1024L
                if (onWifi || nextVideo.leadItem.fileSizeBytes <= maxBytes) {
                    prewarmedFileId = nextVideo.leadItem.fileId
                    playerPool.prewarm(
                        key = nextVideo.leadItem.messageKey,
                        fileId = nextVideo.leadItem.fileId,
                        fileSizeBytes = nextVideo.leadItem.fileSizeBytes,
                        activeKey = list[idx].leadItem.messageKey
                    )
                }
            }
            preloadScheduler.schedule(
                posts = list,
                currentIndex = idx,
                cellularMaxMb = settings.value.cellularAutoPlayMaxMb,
                prewarmedFileId = prewarmedFileId
            )
        }
    }

    fun onPageSettled(index: Int, isFeedVisible: Boolean) {
        if (!isFeedVisible) return
        currentFeedIndex = index
        val list = _rawPosts.value
        if (list.isNotEmpty() && index in list.indices) {
            val post = list[index]
            viewModelScope.launch { repo.markSeen(post) }
            if (post.leadItem.isVideoLike && post.leadItem.fileId > 0) {
                // Immediately cancel previous active download so the new video gets 100% proxy bandwidth
                td.setActiveStreamFile(post.leadItem.fileId)
            } else {
                _firstFramePostKey.value = post.postKey
                preloadScheduler.schedule(list, index, settings.value.cellularAutoPlayMaxMb)
            }
        }
        if (!_loading.value && !_loadingMore.value && _hasMore.value && index >= list.size - 6) {
            viewModelScope.launch { appendMoreInternal() }
        }
    }

    fun retryLoadMore() {
        if (_loading.value || _loadingMore.value) return
        viewModelScope.launch { appendMoreInternal() }
    }

    private suspend fun appendMoreInternal() {
        if (_loadingMore.value) return
        _loadingMore.value = true
        runCatching {
            val existingKeys = _rawPosts.value.map { it.postKey }.toSet()
            val res = repo.loadNextBatch(
                folderId = _activeFolderId.value,
                settings = settings.value,
                existingPostKeys = existingKeys,
                resetCursors = false
            )
            _hasMore.value = res.hasMore
            if (res.posts.isNotEmpty()) {
                val fresh = res.posts.filter { it.postKey !in existingKeys }
                if (fresh.isNotEmpty()) {
                    _rawPosts.update { it + fresh }
                }
            }
        }
        _loadingMore.value = false
    }

    // ---- Saved Messages (existing TG media + link bookmarks) ----
    fun refreshSavedMessages() {
        if (_savedLoading.value) return
        viewModelScope.launch {
            _savedLoading.value = true
            savedCursor = 0L
            runCatching {
                val (posts, next) = repo.loadSavedMessagesPosts(0L)
                _savedPosts.value = posts
                savedCursor = next
            }.onFailure {
                _events.tryEmit(FeedEvent.Toast("读取 Telegram 收藏夹失败：${it.message}"))
            }
            _savedLoading.value = false
        }
    }

    fun loadMoreSavedMessages() {
        if (_savedLoading.value || savedCursor == 0L) return
        viewModelScope.launch {
            _savedLoading.value = true
            runCatching {
                val (more, next) = repo.loadSavedMessagesPosts(savedCursor)
                val existing = _savedPosts.value.map { it.postKey }.toSet()
                _savedPosts.update { it + more.filter { p -> p.postKey !in existing } }
                savedCursor = next
            }
            _savedLoading.value = false
        }
    }

    // ---- Channel Whitelist & Filters ----
    fun loadAvailableChats() {
        if (_chatsLoading.value) return
        viewModelScope.launch {
            _chatsLoading.value = true
            runCatching {
                _availableChats.value = repo.getAllChatSources()
            }
            _chatsLoading.value = false
        }
    }

    fun updateSelectedChats(ids: Set<Long>) {
        viewModelScope.launch {
            prefs.setSelectedChatIds(ids)
            _events.tryEmit(FeedEvent.Toast("频道来源已更新，正在刷新"))
            refresh()
        }
    }

    fun setMediaFilter(filter: MediaFilter) {
        viewModelScope.launch {
            prefs.setMediaFilter(filter)
            refresh()
        }
    }

    fun setMaxDurationSec(seconds: Int) {
        viewModelScope.launch {
            prefs.setMaxDurationSec(seconds)
            refresh()
        }
    }

    fun setMutedKeywords(keywords: String) {
        viewModelScope.launch {
            prefs.setMutedKeywords(keywords)
            _events.tryEmit(FeedEvent.Toast("屏蔽词已保存"))
            refresh()
        }
    }

    fun resetTasteWeights() {
        viewModelScope.launch {
            repo.resetTasteWeights()
            _events.tryEmit(FeedEvent.Toast("已重置本地口味权重"))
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
                .onSuccess { res ->
                    val msg = when (res) {
                        SaveResult.Removed -> "已从收藏夹移除"
                        SaveResult.ForwardedToSaved -> "已收藏到 Telegram「我的收藏夹」"
                        SaveResult.SavedAsLinkInTelegram -> "该群禁止转发，已存链接到「我的收藏夹」"
                        SaveResult.SavedLocallyOnly -> "该群受限无法生成链接，已仅存本地书签"
                    }
                    _events.tryEmit(FeedEvent.Toast(msg))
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
                val insertAt = currentFeedIndex.coerceIn(0, list.size)
                list.toMutableList().apply { add(insertAt, post) }
            }
        }
    }

    fun toggleMute() {
        _isMuted.value = !_isMuted.value
    }

    fun openUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }.onFailure {
            _events.tryEmit(FeedEvent.Toast("未找到可打开链接的应用"))
        }
    }

    fun openOriginalMessage(chatId: Long, messageId: Long, isAlbum: Boolean) {
        viewModelScope.launch {
            val link = td.getMessageLink(chatId, messageId, isAlbum)
            if (link != null) {
                openUrl(link)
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
            _savedPosts.value = emptyList()
            _availableChats.value = emptyList()
            currentFeedIndex = 0
        }
    }

    override fun onCleared() {
        super.onCleared()
        preloadScheduler.cancel()
        playerPool.releaseAll()
    }
}
