package ru.ponos.music.data

import android.content.Context
import android.content.SharedPreferences

object AppSettings {

    private const val PREFS = "ponos_music"
    private const val KEY_CHECK_UPDATES = "check_updates"
    private const val KEY_SKIPPED_UPDATE = "skipped_update"
    private const val KEY_STYLIZED_COVERS = "ponos.stylizedCovers"
    private const val KEY_LANGUAGE = "ponos.language"
    private const val KEY_DEVICE_ID = "ponos.deviceId"
    private const val KEY_SHARE_LIBRARY = "ponos.shareLibrary"
    private const val KEY_PEER_SERVER_PORT = "ponos.peerServerPort"
    private const val KEY_SYNC_PEERS = "ponos.syncPeers"
    private const val KEY_PEER_PULLED = "ponos.peerPulled."

    private const val KEY_SLSK_USER = "slsk_user"
    private const val KEY_SLSK_PASSWORD = "slsk_password"

    private lateinit var prefs: SharedPreferences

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
            ru.ponos.music.i18n.I18n.apply(language)
        }
    }

    /** A language code, or empty for the system language. */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LANGUAGE, value).apply()
            ru.ponos.music.i18n.I18n.apply(value)
        }

    /** Стабильный идентификатор устройства для P2P-обнаружения; генерируется один раз. */
    val deviceId: String
        get() {
            val stored = prefs.getString(KEY_DEVICE_ID, null)
            if (!stored.isNullOrBlank()) {
                return stored
            }
            val generated = java.util.UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    /** Раздавать библиотеку другим пирам по локальной сети. */
    var shareLibrary: Boolean
        get() = prefs.getBoolean(KEY_SHARE_LIBRARY, true)
        set(value) = prefs.edit().putBoolean(KEY_SHARE_LIBRARY, value).apply()

    /** HTTP-порт собственного P2P-сервера; сохраняется при старте. */
    var peerServerPort: Int
        get() = prefs.getInt(KEY_PEER_SERVER_PORT, 8765)
        set(value) = prefs.edit().putInt(KEY_PEER_SERVER_PORT, value).apply()

    /** Устройства, с которыми включена синхронизация библиотеки (id пиров). */
    var syncPeers: Set<String>
        get() = prefs.getStringSet(KEY_SYNC_PEERS, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SYNC_PEERS, HashSet(value)).apply()

    /** Ключи треков, уже скачанных с пира: удалённое на телефоне повторно не скачивается. */
    fun peerPulled(peerId: String): Set<String> =
        prefs.getStringSet(KEY_PEER_PULLED + peerId, emptySet())?.toSet() ?: emptySet()

    fun addPeerPulled(peerId: String, key: String) {
        val keys = HashSet(peerPulled(peerId))
        if (keys.add(key)) {
            prefs.edit().putStringSet(KEY_PEER_PULLED + peerId, keys).apply()
        }
    }

    var checkUpdates: Boolean
        get() = prefs.getBoolean(KEY_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_CHECK_UPDATES, value).apply()

    var skippedUpdate: String
        get() = prefs.getString(KEY_SKIPPED_UPDATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SKIPPED_UPDATE, value).apply()

    private val stylizedState = androidx.compose.runtime.mutableStateOf<Boolean?>(null)

    var stylizedCovers: Boolean
        get() {
            val cached = stylizedState.value
            if (cached != null) {
                return cached
            }
            val stored = prefs.getBoolean(KEY_STYLIZED_COVERS, false)
            stylizedState.value = stored
            return stored
        }
        set(value) {
            stylizedState.value = value
            prefs.edit().putBoolean(KEY_STYLIZED_COVERS, value).apply()
        }
}
