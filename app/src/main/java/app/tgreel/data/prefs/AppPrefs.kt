package app.tgreel.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.tgreel.data.model.AppSettings
import app.tgreel.data.model.MediaFilter
import app.tgreel.data.model.ProxyConfig
import app.tgreel.data.model.ProxyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "tgreel_prefs")

class AppPrefs(private val context: Context) {

    private object Keys {
        val API_ID = intPreferencesKey("api_id")
        val API_HASH = stringPreferencesKey("api_hash")
        val PROXY_MODE = stringPreferencesKey("proxy_mode")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = intPreferencesKey("proxy_port")
        val PROXY_USER = stringPreferencesKey("proxy_user")
        val PROXY_PASS = stringPreferencesKey("proxy_pass")
        val DEFAULT_MUTED = booleanPreferencesKey("default_muted")
        val CELLULAR_MAX_MB = intPreferencesKey("cellular_max_mb")
        val CACHE_LIMIT_MB = intPreferencesKey("cache_limit_mb")
        val SELECTED_CHAT_IDS = stringSetPreferencesKey("selected_chat_ids")
        val MEDIA_FILTER = stringPreferencesKey("media_filter")
        val MAX_DURATION_SEC = intPreferencesKey("max_duration_sec")
        val MUTED_KEYWORDS = stringPreferencesKey("muted_keywords")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val modeName = prefs[Keys.PROXY_MODE] ?: ProxyMode.NONE.name
        val mode = runCatching { ProxyMode.valueOf(modeName) }.getOrDefault(ProxyMode.NONE)
        val filterName = prefs[Keys.MEDIA_FILTER] ?: MediaFilter.ALL.name
        val filter = runCatching { MediaFilter.valueOf(filterName) }.getOrDefault(MediaFilter.ALL)
        val selectedIds = prefs[Keys.SELECTED_CHAT_IDS]
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet()
            ?: emptySet()

        AppSettings(
            apiId = prefs[Keys.API_ID] ?: 0,
            apiHash = prefs[Keys.API_HASH] ?: "",
            proxy = ProxyConfig(
                mode = mode,
                host = prefs[Keys.PROXY_HOST] ?: "127.0.0.1",
                port = prefs[Keys.PROXY_PORT] ?: 7890,
                username = prefs[Keys.PROXY_USER] ?: "",
                password = prefs[Keys.PROXY_PASS] ?: ""
            ),
            defaultMuted = prefs[Keys.DEFAULT_MUTED] ?: false,
            cellularAutoPlayMaxMb = prefs[Keys.CELLULAR_MAX_MB] ?: 30,
            cacheLimitMb = prefs[Keys.CACHE_LIMIT_MB] ?: 1024,
            selectedChatIds = selectedIds,
            mediaFilter = filter,
            maxDurationSec = prefs[Keys.MAX_DURATION_SEC] ?: 0,
            mutedKeywords = prefs[Keys.MUTED_KEYWORDS] ?: ""
        )
    }

    suspend fun saveApiCredentials(apiId: Int, apiHash: String) {
        context.dataStore.edit {
            it[Keys.API_ID] = apiId
            it[Keys.API_HASH] = apiHash.trim()
        }
    }

    suspend fun saveProxy(config: ProxyConfig) {
        context.dataStore.edit {
            it[Keys.PROXY_MODE] = config.mode.name
            it[Keys.PROXY_HOST] = config.host.trim()
            it[Keys.PROXY_PORT] = config.port
            it[Keys.PROXY_USER] = config.username.trim()
            it[Keys.PROXY_PASS] = config.password
        }
    }

    suspend fun setDefaultMuted(muted: Boolean) {
        context.dataStore.edit { it[Keys.DEFAULT_MUTED] = muted }
    }

    suspend fun setCellularMaxMb(maxMb: Int) {
        context.dataStore.edit { it[Keys.CELLULAR_MAX_MB] = maxMb }
    }

    suspend fun setCacheLimitMb(limitMb: Int) {
        context.dataStore.edit { it[Keys.CACHE_LIMIT_MB] = limitMb }
    }

    suspend fun setSelectedChatIds(ids: Set<Long>) {
        context.dataStore.edit {
            it[Keys.SELECTED_CHAT_IDS] = ids.map(Long::toString).toSet()
        }
    }

    suspend fun setMediaFilter(filter: MediaFilter) {
        context.dataStore.edit { it[Keys.MEDIA_FILTER] = filter.name }
    }

    suspend fun setMaxDurationSec(seconds: Int) {
        context.dataStore.edit { it[Keys.MAX_DURATION_SEC] = seconds.coerceAtLeast(0) }
    }

    suspend fun setMutedKeywords(keywords: String) {
        context.dataStore.edit { it[Keys.MUTED_KEYWORDS] = keywords.trim() }
    }
}
