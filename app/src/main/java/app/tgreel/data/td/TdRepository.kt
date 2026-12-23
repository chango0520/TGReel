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

    private val _folders = MutableStateFlow<List<ChatFolderItem>>(listOf(ChatFolderItem(0, "全部")))
    val folders: StateFlow<List<ChatFolderItem>> = _folders.asStateFlow()

    private val _connectionLabel = MutableStateFlow("连接中")
    val connectionLabel: StateFlow<String> = _connectionLabel.asStateFlow()

    private val chatTitles = ConcurrentHashMap<Long, String>()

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

        @Volatile
        private var nativeLoaded = false

        private fun ensureNativeLoaded() {
            if (!nativeLoaded) {
                System.loadLibrary("tdjni")
                nativeLoaded = true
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
                _authState.value = AuthUiState.NeedsApiCredentials(err.message ?: "初始化失败")
            }
        }
        newClient.init()

        // Apply custom proxy only if explicitly enabled; otherwise default system/Clash TUN works directly.
        if (initialProxy.mode != ProxyMode.NONE) {
            scope.launch {
                runCatching {
                    newClient.awaitInit()
                    applyProxy(initialProxy)
                }
            }
        }
    }

    private suspend fun handleUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> {
                when (val s = update.authorizationState) {
                    is TdApi.AuthorizationStateWaitPhoneNumber -> {
                        _authState.value = AuthUiState.NeedsPhone()
                    }
                    is TdApi.AuthorizationStateWaitCode -> {
                        val phone = s.codeInfo?.phoneNumber.orEmpty()
                        _authState.value = AuthUiState.NeedsCode(phone)
                    }
                    is TdApi.AuthorizationStateWaitPassword -> {
                        _authState.value = AuthUiState.NeedsPassword(s.passwordHint.orEmpty())
                    }
                    is TdApi.AuthorizationStateReady -> {
                        _authState.value = AuthUiState.Ready
                        scope.launch { loadMyUser() }
                    }
                    is TdApi.AuthorizationStateClosed -> {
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
                chatTitles[update.chat.id] = update.chat.title.orEmpty()
            }

            is TdApi.UpdateChatTitle -> {
                chatTitles[update.chatId] = update.title.orEmpty()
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

    suspend fun <T : TdApi.Object> send(fn: TdApi.Function<T>, family: String? = null): T {
        val c = client ?: throw IllegalStateException("TDLib 尚未初始化")
        if (family != null && !floodGate.canSend(family)) {
            throw TdException(429, "触发限流退避，稍后再试")
        }
        return try {
            val result = withTimeout(TD_TIMEOUT_MS) { c.send(fn) }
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
        try {
            send(TdApi.SetAuthenticationPhoneNumber(phone.trim(), null))
        } catch (e: Exception) {
            _authState.value = AuthUiState.NeedsPhone(e.message ?: "发送验证码失败")
        }
    }

    suspend fun submitCode(code: String) {
        val currentPhone = (_authState.value as? AuthUiState.NeedsCode)?.phone.orEmpty()
        try {
            send(TdApi.CheckAuthenticationCode(code.trim()))
        } catch (e: Exception) {
            _authState.value = AuthUiState.NeedsCode(currentPhone, e.message ?: "验证码错误")
        }
    }

    suspend fun submitPassword(password: String) {
        val hint = (_authState.value as? AuthUiState.NeedsPassword)?.hint.orEmpty()
        try {
            send(TdApi.CheckAuthenticationPassword(password))
        } catch (e: Exception) {
            _authState.value = AuthUiState.NeedsPassword(hint, e.message ?: "密码错误")
        }
    }

    suspend fun logout() {
        runCatching { send(TdApi.LogOut()) }
        myUserId = 0L
        chatTitles.clear()
        _folders.value = listOf(ChatFolderItem(0, "全部"))
    }

    // ---- Proxy (optional; default is system VPN / Clash TUN) ----

    suspend fun applyProxy(config: ProxyConfig): Result<Unit> = runCatching {
        val c = client ?: return@runCatching
        if (config.mode == ProxyMode.NONE) {
            c.send(TdApi.DisableProxy())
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
    }

    // ---- Chats & Media Fetching ----

    suspend fun getChatsForFolder(folderId: Int, limit: Int = 30): List<Long> {
        val chatList = if (folderId == 0) {
            TdApi.ChatListMain()
        } else {
            TdApi.ChatListFolder(folderId)
        }
        return runCatching {
            val chats = send(TdApi.GetChats(chatList, limit), FAMILY_CHATS)
            chats.chatIds.filter { chatId ->
                val title = chatTitles[chatId]
                if (title == null) {
                    runCatching {
                        val chat = send(TdApi.GetChat(chatId))
                        chatTitles[chatId] = chat.title.orEmpty()
                        // Skip Saved Messages / secret chats / empty direct chats? Keep groups & channels & chats with titles
                        chat.type is TdApi.ChatTypeSupergroup || chat.type is TdApi.ChatTypeBasicGroup
                    }.getOrDefault(false)
                } else {
                    val chat = runCatching { send(TdApi.GetChat(chatId)) }.getOrNull()
                    chat == null || chat.type is TdApi.ChatTypeSupergroup || chat.type is TdApi.ChatTypeBasicGroup
                }
            }
        }.getOrElse {
            Log.w(TAG, "getChatsForFolder($folderId) failed: ${it.message}")
            emptyList()
        }
    }

    suspend fun fetchMediaFromChat(
        chatId: Long,
        fromMessageId: Long = 0L,
        limit: Int = 25
    ): Pair<List<MediaItem>, Long> {
        val found = runCatching {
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
        }.getOrNull()

        val messages = found?.messages ?: return emptyList<MediaItem>() to fromMessageId
        val nextCursor = found.nextFromMessageId
        val mapped = messages.mapNotNull { TdMessageMapper.mapMessage(it) }
        return mapped to nextCursor
    }

    // ---- File Streaming & Prefix Preload ----

    suspend fun getFile(fileId: Int): TdApi.File? {
        return runCatching { send(TdApi.GetFile(fileId)) }.getOrNull()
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
        requestDownloadAsync(fileId, priority = 20, offset = 0L, limit = 0L)
        val updates = fileUpdates(fileId) ?: return current
        return runCatching {
            withTimeout(timeoutMs) {
                updates.first { it.local.isDownloadingCompleted && it.local.path.isNotBlank() }
            }
        }.getOrNull() ?: getFile(fileId)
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
