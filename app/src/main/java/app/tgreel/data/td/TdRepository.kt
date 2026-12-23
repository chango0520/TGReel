package app.tgreel.data.td

import android.content.Context
import android.util.Log
import app.tgreel.data.model.AuthUiState
import app.tgreel.data.model.ChatFolderItem
import app.tgreel.data.model.MediaItem
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.model.ProxyMode
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class TdRepository(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val floodGate = FloodGate()

    @Volatile
    private var client: TdClient? = null
    private var initJobLaunched = false

    private val _authState = MutableStateFlow<AuthUiState>(AuthUiState.Loading)
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _authSubmitting = MutableStateFlow(false)
    val authSubmitting: StateFlow<Boolean> = _authSubmitting.asStateFlow()

    private val _proxyHint = MutableStateFlow<String?>(null)
    val proxyHint: StateFlow<String?> = _proxyHint.asStateFlow()

    private val _folders = MutableStateFlow<List<ChatFolderItem>>(listOf(ChatFolderItem(0, "全部")))
    val folders: StateFlow<List<ChatFolderItem>> = _folders.asStateFlow()

    private val _connectionLabel = MutableStateFlow("连接中")
    val connectionLabel: StateFlow<String> = _connectionLabel.asStateFlow()

    private val chatTitles = ConcurrentHashMap<Long, String>()
    private val chatMetaCache = ConcurrentHashMap<Long, ChatMeta>()
    private val folderChatsCache = ConcurrentHashMap<Int, Pair<Long, List<Long>>>()
    private val thumbPathCache = ConcurrentHashMap<Int, String>()

    private data class ChatMeta(
        val chatId: Long,
        val title: String,
        val isGroupOrChannel: Boolean,
        val isChannel: Boolean
    )

    data class ChatFetchResult(
        val items: List<MediaItem>,
        val nextCursor: Long,
        val succeeded: Boolean
    )

    @Volatile
    var myUserId: Long = 0L
        private set

    private var currentApiId: Int = 0
    private var currentApiHash: String = ""

    companion object {
        private const val TAG = "TdRepository"
        private const val FAMILY_HISTORY = "history"
        private const val FAMILY_CHATS = "chats"
        private const val TD_TIMEOUT_MS = 12_000L
        private const val AUTH_TIMEOUT_MS = 60_000L
        private const val FOLDER_CACHE_TTL_MS = 5 * 60_000L
        private const val LOCAL_PROBE_TIMEOUT_MS = 250
        private val LOCAL_PROXY_PROBE_PORTS = listOf(7890, 7897, 10808, 10809)

        @Volatile
        private var nativeLoaded = false

        private fun ensureNativeLoaded() {
            if (!nativeLoaded) {
                System.loadLibrary("tdjni")
                nativeLoaded = true
            }
        }

        private fun friendlyAuthError(e: Throwable, fallback: String, connLabel: String): String {
            val raw = e.message.orEmpty()
            val lower = raw.lowercase()
            return when {
                e is TimeoutCancellationException ->
                    "验证超时（当前状态：$connLabel）。请检查 Clash 节点/代理模式后重试"
                lower.contains("phone_code_invalid") -> "验证码错误，请重新核对"
                lower.contains("phone_code_expired") -> "验证码已过期，请点击「重新发送」"
                lower.contains("phone_number_invalid") -> "手机号格式不正确（需带区号，如 +86…）"
                lower.contains("password_hash_invalid") -> "两步验证密码错误"
                lower.contains("flood_wait") -> {
                    val sec = raw.substringAfter("FLOOD_WAIT_").trim().toIntOrNull()
                    if (sec != null) "操作太频繁，请 ${sec} 秒后再试" else "操作太频繁，请稍后再试"
                }
                raw.isNotBlank() -> raw
                else -> fallback
            }
        }
    }

    @Synchronized
    fun start(apiId: Int, apiHash: String, initialProxy: ProxyConfig) {
        if (apiId <= 0 || apiHash.isBlank()) {
            _authState.value = AuthUiState.NeedsApiCredentials()
            return
        }
        if (initJobLaunched && currentApiId == apiId && currentApiHash == apiHash) {
            return
        }
        // Tear down old client if credentials changed
        client?.close()
        client = null
        currentApiId = apiId
        currentApiHash = apiHash.trim()
        initJobLaunched = true
        _authSubmitting.value = false
        _proxyHint.value = null
        _authState.value = AuthUiState.Loading

        ensureNativeLoaded()
        val tdDir = File(context.filesDir, "tdlib").apply { mkdirs() }.absolutePath
        val newClient = TdClient(
            filesDir = tdDir,
            verbosityLevel = 1,
            apiId = currentApiId,
            apiHash = currentApiHash
        )
        client = newClient

        scope.launch {
            newClient.updates.collect { update -> handleUpdate(update) }
        }
        scope.launch {
            newClient.errors.collect { err ->
                Log.e(TAG, "TDLib init error", err)
                _authSubmitting.value = false
                _authState.value = AuthUiState.NeedsApiCredentials(err.message ?: "初始化失败")
            }
        }
        newClient.init()

        scope.launch {
            runCatching {
                newClient.awaitInit()
                // Avoid hangs caused by broken/blackholed IPv6 routes under Android VPN/Clash
                runCatching {
                    newClient.send(TdApi.SetOption("prefer_ipv6", TdApi.OptionValueBoolean(false)))
                }
                if (initialProxy.mode != ProxyMode.NONE) {
                    applyProxy(initialProxy)
                } else {
                    probeAndApplyLocalProxy()
                }
            }
        }
    }

    /**
     * TDLib ignores Android's system HTTP proxy. When no explicit proxy is set,
     * briefly probe common local Clash/v2rayNG ports and auto-attach if listening.
     */
    suspend fun probeAndApplyLocalProxy(): ProxyConfig? {
        val detectedPort = LOCAL_PROXY_PROBE_PORTS.firstOrNull { port ->
            runCatching {
                java.net.Socket().use { s ->
                    s.connect(java.net.InetSocketAddress("127.0.0.1", port), LOCAL_PROBE_TIMEOUT_MS)
                }
                true
            }.getOrDefault(false)
        }
        return if (detectedPort != null) {
            val cfg = ProxyConfig(mode = ProxyMode.SOCKS5, host = "127.0.0.1", port = detectedPort)
            applyProxy(cfg).onSuccess {
                _proxyHint.value = "已自动检测到本机代理 127.0.0.1:$detectedPort"
                Log.i(TAG, "Auto-detected local proxy 127.0.0.1:$detectedPort")
            }
            cfg
        } else {
            _proxyHint.value = "未检测到本机代理端口，当前走直连 / 系统 VPN（TUN）"
            null
        }
    }

    private suspend fun handleUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> {
                when (val s = update.authorizationState) {
                    is TdApi.AuthorizationStateWaitPhoneNumber -> {
                        _authSubmitting.value = false
                        _authState.value = AuthUiState.NeedsPhone()
                    }
                    is TdApi.AuthorizationStateWaitCode -> {
                        _authSubmitting.value = false
                        val phone = s.codeInfo?.phoneNumber.orEmpty()
                        _authState.value = AuthUiState.NeedsCode(phone)
                    }
                    is TdApi.AuthorizationStateWaitPassword -> {
                        _authSubmitting.value = false
                        _authState.value = AuthUiState.NeedsPassword(s.passwordHint.orEmpty())
                    }
                    is TdApi.AuthorizationStateReady -> {
                        _authSubmitting.value = false
                        _authState.value = AuthUiState.Ready
                        scope.launch { loadMyUser() }
                    }
                    is TdApi.AuthorizationStateClosed -> {
                        _authSubmitting.value = false
                        if (currentApiId > 0 && currentApiHash.isNotBlank()) {
                            initJobLaunched = false
                        }
                    }
                    else -> Unit
                }
            }

            is TdApi.UpdateChatFolders -> {
                val list = mutableListOf(ChatFolderItem(0, "全部"))
                update.chatFolders.forEach { info ->
                    val title = info.name?.text?.text.orEmpty()
                    if (title.isNotBlank()) {
                        list.add(ChatFolderItem(info.id, title))
                    }
                }
                _folders.value = list
            }

            is TdApi.UpdateNewChat -> {
                val chat = update.chat
                val title = chat.title.orEmpty()
                chatTitles[chat.id] = title
                val isGroupOrChannel = chat.type is TdApi.ChatTypeSupergroup || chat.type is TdApi.ChatTypeBasicGroup
                val isChannel = (chat.type as? TdApi.ChatTypeSupergroup)?.isChannel == true
                chatMetaCache[chat.id] = ChatMeta(chat.id, title, isGroupOrChannel, isChannel)
            }

            is TdApi.UpdateChatTitle -> {
                chatTitles[update.chatId] = update.title.orEmpty()
                chatMetaCache[update.chatId]?.let { old ->
                    chatMetaCache[update.chatId] = old.copy(title = update.title.orEmpty())
                }
            }

            is TdApi.UpdateConnectionState -> {
                _connectionLabel.value = when (update.state) {
                    is TdApi.ConnectionStateReady -> "已连接"
                    is TdApi.ConnectionStateConnecting -> "连接中"
                    is TdApi.ConnectionStateConnectingToProxy -> "代理连接中"
                    is TdApi.ConnectionStateWaitingForNetwork -> "等待网络"
                    is TdApi.ConnectionStateUpdating -> "同步中"
                    else -> "连接中"
                }
            }

            else -> Unit
        }
    }

    private suspend fun loadMyUser() {
        runCatching {
            val me = send(TdApi.GetMe())
            myUserId = me.id
        }
    }

    fun getChatTitleMap(): Map<Long, String> = HashMap(chatTitles)

    fun fileUpdates(fileId: Int): Flow<TdApi.File>? {
        return client?.updates
            ?.filterIsInstance<TdApi.UpdateFile>()
            ?.map { it.file }
            ?.filter { it.id == fileId }
    }

    suspend fun <T : TdApi.Object> send(
        fn: TdApi.Function<T>,
        family: String? = null,
        timeoutMs: Long = TD_TIMEOUT_MS
    ): T {
        val c = client ?: throw IllegalStateException("TDLib 尚未初始化")
        if (family != null && !floodGate.canSend(family)) {
            throw TdException(429, "触发限流退避，稍后再试")
        }
        return try {
            val result = withTimeout(timeoutMs) { c.send(fn) }
            if (family != null) floodGate.reportSuccess(family)
            result
        } catch (e: TimeoutCancellationException) {
            if (family != null) floodGate.reportTimeout(family)
            throw e
        } catch (e: TdException) {
            if (family != null && e.isFloodWait) {
                floodGate.reportFloodWait(family, e.floodWaitSeconds)
            }
            throw e
        } catch (e: CancellationException) {
            throw e
        }
    }

    // ---- Auth ----

    suspend fun submitPhone(phone: String) {
        if (_authSubmitting.value) return
        _authSubmitting.value = true
        try {
            send(
                TdApi.SetAuthenticationPhoneNumber(phone.trim(), null),
                timeoutMs = AUTH_TIMEOUT_MS
            )
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("another authorization", ignoreCase = true)) {
                return
            }
            if (_authState.value is AuthUiState.NeedsPhone) {
                _authState.value = AuthUiState.NeedsPhone(
                    friendlyAuthError(e, "发送验证码失败", _connectionLabel.value)
                )
            }
        } finally {
            _authSubmitting.value = false
        }
    }

    suspend fun submitCode(code: String) {
        if (_authSubmitting.value) return
        val currentPhone = (_authState.value as? AuthUiState.NeedsCode)?.phone.orEmpty()
        _authSubmitting.value = true
        try {
            send(
                TdApi.CheckAuthenticationCode(code.trim()),
                timeoutMs = AUTH_TIMEOUT_MS
            )
        } catch (e: Exception) {
            // Do not overwrite if TDLib already transitioned to NeedsPassword or Ready.
            if (_authState.value is AuthUiState.NeedsCode) {
                _authState.value = AuthUiState.NeedsCode(
                    currentPhone,
                    friendlyAuthError(e, "验证码校验失败", _connectionLabel.value)
                )
            }
        } finally {
            _authSubmitting.value = false
        }
    }

    suspend fun resendCode() {
        if (_authSubmitting.value) return
        val currentPhone = (_authState.value as? AuthUiState.NeedsCode)?.phone.orEmpty()
        _authSubmitting.value = true
        try {
            send(TdApi.ResendAuthenticationCode(null), timeoutMs = AUTH_TIMEOUT_MS)
        } catch (e: Exception) {
            if (_authState.value is AuthUiState.NeedsCode) {
                _authState.value = AuthUiState.NeedsCode(
                    currentPhone,
                    friendlyAuthError(e, "重新发送失败", _connectionLabel.value)
                )
            }
        } finally {
            _authSubmitting.value = false
        }
    }

    suspend fun submitPassword(password: String) {
        if (_authSubmitting.value) return
        val hint = (_authState.value as? AuthUiState.NeedsPassword)?.hint.orEmpty()
        _authSubmitting.value = true
        try {
            send(
                TdApi.CheckAuthenticationPassword(password),
                timeoutMs = AUTH_TIMEOUT_MS
            )
        } catch (e: Exception) {
            if (_authState.value is AuthUiState.NeedsPassword) {
                _authState.value = AuthUiState.NeedsPassword(
                    hint,
                    friendlyAuthError(e, "两步验证失败", _connectionLabel.value)
                )
            }
        } finally {
            _authSubmitting.value = false
        }
    }

    suspend fun logout() {
        runCatching { send(TdApi.LogOut()) }
        myUserId = 0L
        chatTitles.clear()
        chatMetaCache.clear()
        folderChatsCache.clear()
        thumbPathCache.clear()
        _folders.value = listOf(ChatFolderItem(0, "全部"))
    }

    // ---- Proxy (optional; default is system VPN / Clash TUN) ----

    suspend fun applyProxy(config: ProxyConfig): Result<Unit> = runCatching {
        val c = client ?: return@runCatching
        if (config.mode == ProxyMode.NONE) {
            c.send(TdApi.DisableProxy())
            _proxyHint.value = "当前直连 / 系统 VPN（TUN）"
            return@runCatching
        }
        val type = when (config.mode) {
            ProxyMode.SOCKS5 -> TdApi.ProxyTypeSocks5(config.username, config.password)
            ProxyMode.HTTP -> TdApi.ProxyTypeHttp(config.username, config.password, false)
            ProxyMode.NONE -> return@runCatching
        }
        // Keep proxy list clean: remove old TGReel proxies before adding the new one.
        runCatching {
            val existing = c.send(TdApi.GetProxies())
            existing.proxies.filter { it.comment == "TGReel" }.forEach {
                runCatching { c.send(TdApi.RemoveProxy(it.id)) }
            }
        }
        c.send(
            TdApi.AddProxy(
                TdApi.Proxy(config.host.trim(), config.port, type),
                true,
                "TGReel"
            )
        )
        _proxyHint.value = "当前代理 ${config.mode.name} ${config.host.trim()}:${config.port}"
    }

    // ---- Chats & Media Fetching ----

    private suspend fun getChatMeta(chatId: Long): ChatMeta? {
        chatMetaCache[chatId]?.let { return it }
        val chat = runCatching { send(TdApi.GetChat(chatId)) }.getOrNull() ?: return null
        val title = chat.title.orEmpty()
        chatTitles[chatId] = title
        val isGroupOrChannel = chat.type is TdApi.ChatTypeSupergroup || chat.type is TdApi.ChatTypeBasicGroup
        val isChannel = (chat.type as? TdApi.ChatTypeSupergroup)?.isChannel == true
        return ChatMeta(chatId, title, isGroupOrChannel, isChannel).also {
            chatMetaCache[chatId] = it
        }
    }

    private suspend fun ensureChatsLoaded(chatList: TdApi.ChatList, targetCount: Int = 150) {
        repeat(4) {
            try {
                send(TdApi.LoadChats(chatList, targetCount), FAMILY_CHATS)
            } catch (e: TdException) {
                // 404 means the entire chat list is already loaded
                if (e.code == 404) return
                return
            } catch (_: Exception) {
                return
            }
        }
    }

    suspend fun getAllChatSources(limit: Int = 200): List<app.tgreel.data.model.ChatSourceItem> {
        ensureChatsLoaded(TdApi.ChatListMain(), limit)
        return try {
            val chats = send(TdApi.GetChats(TdApi.ChatListMain(), limit), FAMILY_CHATS)
            val result = ArrayList<app.tgreel.data.model.ChatSourceItem>()
            for (chatId in chats.chatIds) {
                val meta = getChatMeta(chatId) ?: continue
                if (!meta.isGroupOrChannel || meta.title.isBlank()) continue
                result.add(
                    app.tgreel.data.model.ChatSourceItem(
                        chatId = meta.chatId,
                        title = meta.title,
                        isChannel = meta.isChannel
                    )
                )
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "getAllChatSources failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun getChatsForFolder(
        folderId: Int,
        limit: Int = 200,
        forceRefresh: Boolean = false
    ): List<Long> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            folderChatsCache[folderId]?.let { (cachedAt, cachedIds) ->
                if (cachedIds.isNotEmpty() && now - cachedAt < FOLDER_CACHE_TTL_MS) {
                    return cachedIds
                }
            }
        }

        val chatList = if (folderId == 0) {
            TdApi.ChatListMain()
        } else {
            TdApi.ChatListFolder(folderId)
        }
        ensureChatsLoaded(chatList, limit)
        return try {
            val chats = send(TdApi.GetChats(chatList, limit), FAMILY_CHATS)
            val filtered = ArrayList<Long>()
            for (chatId in chats.chatIds) {
                val meta = getChatMeta(chatId) ?: continue
                if (meta.isGroupOrChannel) {
                    filtered.add(chatId)
                }
            }
            if (filtered.isNotEmpty()) {
                folderChatsCache[folderId] = now to filtered
            }
            filtered
        } catch (e: Exception) {
            Log.w(TAG, "getChatsForFolder($folderId) failed: ${e.message}")
            folderChatsCache[folderId]?.second.orEmpty()
        }
    }

    suspend fun fetchMediaFromChat(
        chatId: Long,
        fromMessageId: Long = 0L,
        limit: Int = 35
    ): ChatFetchResult {
        val found = try {
            send(
                TdApi.SearchChatMessages(
                    chatId,
                    null,
                    "",
                    null,
                    fromMessageId,
                    0,
                    limit,
                    TdApi.SearchMessagesFilterPhotoAndVideo()
                ),
                FAMILY_HISTORY
            )
        } catch (e: Exception) {
            Log.w(TAG, "fetchMediaFromChat($chatId, from=$fromMessageId) failed: ${e.message}")
            return ChatFetchResult(emptyList(), fromMessageId, succeeded = false)
        }

        val messages = found.messages ?: return ChatFetchResult(emptyList(), found.nextFromMessageId, succeeded = true)
        val mapped = messages.mapNotNull { TdMessageMapper.mapMessage(it) }
        return ChatFetchResult(mapped, found.nextFromMessageId, succeeded = true)
    }

    /** Loads existing videos and photos directly from Telegram "Saved Messages". */
    suspend fun fetchSavedMessagesMedia(
        fromMessageId: Long = 0L,
        limit: Int = 60
    ): Pair<List<MediaItem>, Long> {
        if (myUserId == 0L) loadMyUser()
        if (myUserId == 0L) return emptyList<MediaItem>() to 0L
        val res = fetchMediaFromChat(myUserId, fromMessageId, limit)
        return res.items to res.nextCursor
    }

    // ---- File Streaming & Prefix Preload ----

    suspend fun getFile(fileId: Int): TdApi.File? {
        return runCatching { send(TdApi.GetFile(fileId)) }.getOrNull()
    }

    fun getCachedThumbPath(fileId: Int): String? {
        val path = thumbPathCache[fileId] ?: return null
        return if (File(path).exists()) path else {
            thumbPathCache.remove(fileId)
            null
        }
    }

    @Volatile
    private var activeStreamFileId: Int = -1

    fun isActiveStreamFile(fileId: Int): Boolean = fileId > 0 && fileId == activeStreamFileId

    fun setActiveStreamFile(fileId: Int) {
        val prev = activeStreamFileId
        activeStreamFileId = fileId
        if (prev > 0 && prev != fileId) {
            cancelDownload(prev, onlyIfPending = false)
        }
    }

    fun cancelDownload(fileId: Int, onlyIfPending: Boolean = false) {
        if (fileId <= 0) return
        scope.launch {
            runCatching {
                send(TdApi.CancelDownloadFile(fileId, onlyIfPending))
            }
        }
    }

    fun requestDownloadAsync(fileId: Int, priority: Int, offset: Long, limit: Long) {
        scope.launch {
            runCatching {
                send(TdApi.DownloadFile(fileId, priority, offset, limit, false))
            }
        }
    }

    suspend fun downloadFileChunkSync(
        fileId: Int,
        priority: Int,
        offset: Long,
        limit: Long
    ): TdApi.File? {
        return runCatching {
            send(TdApi.DownloadFile(fileId, priority, offset, limit, true))
        }.getOrNull()
    }

    suspend fun awaitFileDownloaded(fileId: Int, timeoutMs: Long = 15_000L): TdApi.File? {
        val current = getFile(fileId)
        if (current?.local?.isDownloadingCompleted == true && current.local.path.isNotBlank()) {
            return current
        }
        requestDownloadAsync(fileId, priority = 24, offset = 0L, limit = 0L)
        val updates = fileUpdates(fileId) ?: return current
        return runCatching {
            withTimeout(timeoutMs) {
                updates.first { it.local.isDownloadingCompleted && it.local.path.isNotBlank() }
            }
        }.getOrNull() ?: getFile(fileId)
    }

    suspend fun awaitThumbnailFile(fileId: Int, timeoutMs: Long = 8_000L): String? {
        getCachedThumbPath(fileId)?.let { return it }
        val current = getFile(fileId)
        if (current?.local?.isDownloadingCompleted == true && current.local.path.isNotBlank()) {
            thumbPathCache[fileId] = current.local.path
            return current.local.path
        }
        requestDownloadAsync(fileId, priority = 28, offset = 0L, limit = 0L)
        val updates = fileUpdates(fileId) ?: return current?.local?.path?.takeIf { it.isNotBlank() }
        val file = runCatching {
            withTimeout(timeoutMs) {
                updates.first { it.local.isDownloadingCompleted && it.local.path.isNotBlank() }
            }
        }.getOrNull() ?: getFile(fileId)
        val path = file?.local?.path?.takeIf { it.isNotBlank() }
        if (path != null) {
            thumbPathCache[fileId] = path
        }
        return path
    }

    // ---- Saved Messages (Favorites) ----

    suspend fun forwardToSavedMessages(fromChatId: Long, messageIds: LongArray): Result<Long> = runCatching {
        if (myUserId == 0L) loadMyUser()
        require(myUserId != 0L) { "无法获取当前账号 ID" }
        val result = send(
            TdApi.ForwardMessages(
                myUserId,
                null,
                fromChatId,
                messageIds,
                null,
                false,
                false
            )
        )
        result.messages.firstOrNull()?.id ?: 0L
    }

    /** Fallback for protected chats: save a neat link message into Saved Messages. */
    suspend fun sendLinkToSavedMessages(title: String, caption: String, link: String): Result<Long> = runCatching {
        if (myUserId == 0L) loadMyUser()
        require(myUserId != 0L) { "无法获取当前账号 ID" }
        val snippet = caption.trim().take(80).let { if (it.isNotBlank()) "\n$it" else "" }
        val text = "[$title]$snippet\n$link"
        val content = TdApi.InputMessageText(
            TdApi.FormattedText(text, emptyArray()),
            TdApi.LinkPreviewOptions(false, link, false, false, false),
            true
        )
        val msg = send(TdApi.SendMessage(myUserId, null, null, null, null, content))
        msg.id
    }

    suspend fun deleteFromSavedMessages(savedMessageId: Long): Result<Unit> = runCatching {
        if (myUserId == 0L || savedMessageId == 0L) return@runCatching
        send(TdApi.DeleteMessages(myUserId, longArrayOf(savedMessageId), true))
    }

    // ---- Jump back to original message ----

    suspend fun getMessageLink(chatId: Long, messageId: Long, isAlbum: Boolean): String? {
        return runCatching {
            val link = send(
                TdApi.GetMessageLink(chatId, messageId, 0, 0, "", isAlbum, false)
            )
            link.link.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // ---- Storage Governance ----

    suspend fun optimizeStorage(maxMb: Int, forceClear: Boolean = false): Result<Long> = runCatching {
        val limitBytes = if (forceClear) 0L else maxMb.coerceAtLeast(100).toLong() * 1024L * 1024L
        val ttlSec = if (forceClear) 0 else 7 * 24 * 3600
        val stats = send(
            TdApi.OptimizeStorage(
                limitBytes,
                ttlSec,
                -1,
                0,
                arrayOf(
                    TdApi.FileTypeVideo(),
                    TdApi.FileTypeAnimation(),
                    TdApi.FileTypePhoto()
                ),
                null,
                null,
                true,
                50
            )
        )
        stats.size
    }

    fun close() {
        client?.close()
        client = null
    }
}
