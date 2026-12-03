package ru.ponos.music.data

import android.content.Context
import android.content.SharedPreferences

object AppSettings {
    const val DEFAULT_SERVER = "http://192.168.1.50:8765"

    private const val PREFS = "ponos_music"
    private const val KEY_SERVER = "server_url"
    private const val KEY_QUALITY = "stream_quality"
    private const val KEY_AUTO_SYNC = "auto_sync"
    private const val KEY_LAST_PULL = "last_pull"
    private const val KEY_LAST_PUSH = "last_push"
    private const val KEY_STYLIZED_COVERS = "ponos.stylizedCovers"

    private const val KEY_DOWNLOAD_TARGET = "download_target"
    private const val KEY_SLSK_USER = "slsk_user"
    private const val KEY_SLSK_PASSWORD = "slsk_password"

    private lateinit var prefs: SharedPreferences
    private val targetState = androidx.compose.runtime.mutableStateOf<String?>(null)

    var downloadTarget: String
        get() {
            val cached = targetState.value
            if (cached != null) {
                return cached
            }
            val stored = prefs.getString(KEY_DOWNLOAD_TARGET, "pc") ?: "pc"
            targetState.value = stored
            return stored
        }
        set(value) {
            targetState.value = value
            prefs.edit().putString(KEY_DOWNLOAD_TARGET, value).apply()
        }

    fun soulseekCredentials(): Pair<String, String> {
        val user = prefs.getString(KEY_SLSK_USER, null)
        val password = prefs.getString(KEY_SLSK_PASSWORD, null)
        if (!user.isNullOrBlank() && !password.isNullOrEmpty()) {
            return user to password
        }
        val random = java.security.SecureRandom()
        val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
        val nick = "ponos_" + (1..6).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        val secret = (1..14).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        setSoulseekCredentials(nick, secret)
        return nick to secret
    }

    fun setSoulseekCredentials(user: String, password: String) {
        prefs.edit().putString(KEY_SLSK_USER, user).putString(KEY_SLSK_PASSWORD, password).apply()
    }

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString(KEY_SERVER, value).apply()

    var streamQuality: String
        get() = prefs.getString(KEY_QUALITY, "original") ?: "original"
        set(value) = prefs.edit().putString(KEY_QUALITY, value).apply()

    var autoSync: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SYNC, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SYNC, value).apply()

    var lastPull: Long
        get() = prefs.getLong(KEY_LAST_PULL, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_PULL, value).apply()

    var lastPush: Long
        get() = prefs.getLong(KEY_LAST_PUSH, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_PUSH, value).apply()

    private val stylizedState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)

    var stylizedCovers: Boolean
        get() {
            val cached = stylizedState.value
            if (cached != null) {
                return cached
            }
            val stored = prefs.getBoolean(KEY_STYLIZED_COVERS, true)
            stylizedState.value = stored
            return stored
        }
        set(value) {
            stylizedState.value = value
            prefs.edit().putBoolean(KEY_STYLIZED_COVERS, value).apply()
        }
}
