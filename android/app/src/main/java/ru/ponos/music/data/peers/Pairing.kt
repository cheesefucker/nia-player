package ru.ponos.music.data.peers

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import ru.ponos.music.App
import ru.ponos.music.data.AppSettings
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Спаривание устройств: обмен ключами ECDH P-256, код сверки из 6 цифр и общий секрет,
 * которым подписываются запросы к спаренному устройству. Протокол совпадает с ponos-server/src/pairing.rs.
 */
object Pairing {
    const val AUTH_HEADER = "X-Ponos-Auth"
    val PERMISSIONS = listOf("listen", "download", "upload", "delete")

    private const val PREFS = "ponos_pairing"
    private const val KEY_DEVICES = "devices"
    private const val REQUEST_TTL_MS = 180_000L
    private const val TOKEN_MAX_AGE_SECS = 7L * 24 * 3600
    private const val TOKEN_MAX_SKEW_SECS = 24L * 3600

    data class Device(
        val id: String,
        val name: String,
        val url: String,
        val secret: String,
        val permissions: List<String>,
        val pairedAt: Long,
        val proposed: List<String>? = null,
        val offered: List<String>? = null,
    ) {
        fun grants(permission: String): Boolean = permission in permissions
        fun receives(permission: String): Boolean = permission in permissions
    }

    data class Incoming(
        val requestId: String,
        val id: String,
        val name: String,
        val url: String,
        val code: String,
        val offered: List<String>,
        val created: Long,
        val secret: ByteArray,
        var state: String = "pending",
        var grant: List<String> = emptyList(),
        var proof: String = "",
    )

    data class Outgoing(
        val pairingId: String,
        val name: String,
        val url: String,
        val code: String,
        val state: String,
        val error: String? = null,
    )

    /** Увеличивается при любом изменении спаренных устройств, входящих и исходящих запросов. */
    val revision = mutableIntStateOf(0)

    private lateinit var prefs: SharedPreferences
    private val devices = ConcurrentHashMap<String, Device>()
    private val incoming = ConcurrentHashMap<String, Incoming>()
    private val outgoing = ConcurrentHashMap<String, Outgoing>()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val random = SecureRandom()
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun init(context: Context) {
        if (::prefs.isInitialized) {
            return
        }
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val array = runCatching { JSONArray(prefs.getString(KEY_DEVICES, "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val device = Device(
                id = item.optString("id"),
                name = item.optString("name"),
                url = item.optString("url"),
                secret = item.optString("secret"),
                permissions = if (item.has("permissions")) {
                    clean(strings(item.optJSONArray("permissions")))
                } else {
                    intersect(strings(item.optJSONArray("granted")), strings(item.optJSONArray("received")))
                },
                pairedAt = item.optLong("paired_at"),
                proposed = item.optJSONArray("proposed")?.let { clean(strings(it)) },
                offered = item.optJSONArray("offered")?.let { clean(strings(it)) },
            )
            if (device.id.isNotEmpty() && device.secret.isNotEmpty()) {
                devices[device.id] = device
            }
        }
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) {
            return emptyList()
        }
        return (0 until array.length()).map { array.optString(it) }.filter { it.isNotEmpty() }
    }

    private fun changed() {
        main.post { revision.intValue++ }
    }

    private fun save() {
        val array = JSONArray()
        for (device in devices.values) {
            array.put(
                JSONObject()
                    .put("id", device.id)
                    .put("name", device.name)
                    .put("url", device.url)
                    .put("secret", device.secret)
                    .put("permissions", JSONArray(device.permissions))
                    .put("proposed", device.proposed?.let { JSONArray(it) })
                    .put("offered", device.offered?.let { JSONArray(it) })
                    .put("paired_at", device.pairedAt),
            )
        }
        prefs.edit().putString(KEY_DEVICES, array.toString()).apply()
        changed()
    }

    fun clean(grant: Collection<String>): List<String> = PERMISSIONS.filter { it in grant }

    fun devices(): List<Device> = devices.values.sortedBy { it.name.lowercase() }

    fun device(id: String): Device? = devices[id]

    fun isPaired(id: String): Boolean = id.isNotEmpty() && devices.containsKey(id)

    fun deviceForUrl(url: String): Device? {
        val normalized = url.trimEnd('/')
        return devices.values.firstOrNull { it.url.isNotEmpty() && (normalized == it.url.trimEnd('/') || normalized.startsWith(it.url.trimEnd('/') + "/")) }
    }

    fun updateAddress(id: String, url: String, name: String) {
        val device = devices[id] ?: return
        if (device.url == url && (name.isEmpty() || device.name == name)) {
            return
        }
        devices[id] = device.copy(url = url, name = name.ifEmpty { device.name })
        save()
    }

    fun intersect(left: Collection<String>, right: Collection<String>): List<String> = clean(left.filter { it in right })

    private fun union(left: Collection<String>, right: Collection<String>): List<String> = clean(left + right)

    private fun subset(part: Collection<String>, whole: Collection<String>): Boolean = whole.containsAll(part)

    /** Устройства, которые предлагают расширить общие права и ждут решения. */
    fun offers(): List<Device> = devices().filter { it.offered != null }

    private fun update(id: String, change: (Device) -> Device): Device? {
        val device = devices[id] ?: return null
        val next = change(device)
        if (next != device) {
            devices[id] = next
            save()
        }
        return next
    }

    /**
     * Права, присланные спаренным устройством: сужение и согласие на наше предложение применяются сразу,
     * расширение сверх общих прав ждёт решения пользователя.
     */
    fun applyRemote(id: String, permissions: List<String>): Boolean {
        val wanted = clean(permissions)
        var applied = false
        update(id) { device ->
            val agreed = device.proposed?.let { subset(wanted, union(it, device.permissions)) } == true
            if (agreed || subset(wanted, device.permissions)) {
                applied = true
                device.copy(permissions = wanted, proposed = null, offered = null)
            } else {
                device.copy(permissions = intersect(device.permissions, wanted), offered = wanted)
            }
        }
        return applied
    }

    /**
     * Изменение прав на этом телефоне: отзыв действует сразу на обе стороны,
     * новые права уходят второму устройству предложением.
     */
    fun changePermissions(id: String, permissions: List<String>) {
        val wanted = clean(permissions)
        val device = update(id) { device ->
            val acceptsOffer = device.offered?.let { subset(wanted, union(it, device.permissions)) } == true
            if (acceptsOffer || subset(wanted, device.permissions)) {
                device.copy(permissions = wanted, proposed = null, offered = null)
            } else {
                device.copy(permissions = intersect(device.permissions, wanted), proposed = wanted)
            }
        } ?: return
        scope.launch { notify(device, wanted) }
    }

    fun rejectOffer(id: String) {
        val device = update(id) { it.copy(offered = null) } ?: return
        changePermissions(id, device.permissions)
    }

    private fun notify(device: Device, permissions: List<String>) {
        val answer = runCatching {
            val request = Request.Builder()
                .url("${device.url.trimEnd('/')}/api/pair/permissions")
                .header(AUTH_HEADER, token(device))
                .post(JSONObject().put("permissions", JSONArray(permissions)).toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                JSONObject(response.body?.string().orEmpty())
            }
        }.getOrNull() ?: return
        if (answer.optString("state") == "applied") {
            update(device.id) { stored -> if (stored.proposed == permissions) stored.copy(permissions = permissions, proposed = null) else stored }
        }
    }

    /** Сверка с тем, что о паре знает второе устройство: догоняет пропущенные отзывы, согласия и предложения. */
    fun syncPermissions(id: String) {
        val device = devices[id] ?: return
        val answer = runCatching {
            val request = Request.Builder().url("${device.url.trimEnd('/')}/api/pair/permissions").header(AUTH_HEADER, token(device)).get().build()
            client.newCall(request).execute().use { response ->
                if (response.code == 401) {
                    throw IllegalStateException("the device does not recognize this pairing; remove it and pair again")
                }
                if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty())
            }
        }.getOrElse { if (it is IllegalStateException) throw it else null } ?: return
        if (!answer.has("permissions")) {
            return
        }
        val remote = clean(strings(answer.optJSONArray("permissions")))
        val remoteProposed = answer.optJSONArray("proposed")?.let { clean(strings(it)) }
        var pushBack: Device? = null
        update(id) { current ->
            var next = current
            if (remote != current.permissions) {
                val agreed = current.proposed?.let { subset(remote, union(it, current.permissions)) } == true
                if (agreed || subset(remote, current.permissions)) {
                    next = next.copy(permissions = remote, proposed = null)
                } else {
                    pushBack = current
                }
            }
            val offered = remoteProposed?.takeIf { !subset(it, next.permissions) }
            next.copy(offered = offered)
        }
        pushBack?.let { notify(it, it.permissions) }
    }

    fun forget(id: String) {
        if (devices.remove(id) != null) {
            save()
        }
        PeerSync.forget(id)
    }

    /** Разрывает пару: сообщает устройству (если оно доступно) и удаляет его локально. */
    fun unpair(id: String) {
        val device = devices[id] ?: return
        scope.launch {
            runCatching {
                val request = Request.Builder()
                    .url("${device.url.trimEnd('/')}/api/pair/remove")
                    .header(AUTH_HEADER, token(device))
                    .post(ByteArray(0).toRequestBody(null))
                    .build()
                client.newCall(request).execute().close()
            }
            forget(id)
            PeerCatalog.dropPeer(id)
        }
    }

    // --- криптография ---

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0) {
            return null
        }
        return runCatching { ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
    }

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            digest.update(part)
        }
        return digest.digest()
    }

    private fun hmac(key: ByteArray, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    private fun unsigned(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        val result = ByteArray(size)
        val start = maxOf(0, raw.size - size)
        val length = raw.size - start
        System.arraycopy(raw, start, result, size - length, length)
        return result
    }

    private class KeyPairData(val private: java.security.PrivateKey, val public: ByteArray, val params: ECParameterSpec)

    private fun generateKey(): KeyPairData {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = generator.generateKeyPair()
        val public = pair.public as ECPublicKey
        val encoded = ByteArray(65)
        encoded[0] = 4
        unsigned(public.w.affineX, 32).copyInto(encoded, 1)
        unsigned(public.w.affineY, 32).copyInto(encoded, 33)
        return KeyPairData(pair.private, encoded, public.params)
    }

    private fun decodePublic(bytes: ByteArray, params: ECParameterSpec): PublicKey {
        require(bytes.size == 65 && bytes[0] == 4.toByte()) { "invalid public key" }
        val point = ECPoint(BigInteger(1, bytes.copyOfRange(1, 33)), BigInteger(1, bytes.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
    }

    private fun deriveSecret(own: KeyPairData, peer: ByteArray, requester: ByteArray, acceptor: ByteArray): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(own.private)
        agreement.doPhase(decodePublic(peer, own.params), true)
        val shared = agreement.generateSecret()
        return sha256("ponos-pair-v1".toByteArray(), shared, requester, acceptor)
    }

    fun pairingCode(requester: ByteArray, acceptor: ByteArray): String {
        val hash = sha256("ponos-code-v1".toByteArray(), requester, acceptor)
        val number = ((hash[0].toLong() and 0xff) shl 24) or ((hash[1].toLong() and 0xff) shl 16) or ((hash[2].toLong() and 0xff) shl 8) or (hash[3].toLong() and 0xff)
        return "%06d".format(number % 1_000_000)
    }

    private fun proof(secret: ByteArray, requestId: String, grant: List<String>): String =
        hex(hmac(secret, "accepted.$requestId.${grant.joinToString(",")}"))

    private fun randomId(): String {
        val bytes = ByteArray(12)
        random.nextBytes(bytes)
        return hex(bytes)
    }

    fun token(device: Device): String {
        val secret = unhex(device.secret) ?: return ""
        val timestamp = System.currentTimeMillis() / 1000 / 3600 * 3600
        val message = "${AppSettings.deviceId}.$timestamp"
        return "$message.${hex(hmac(secret, message))}"
    }

    fun tokenFor(id: String): String? = devices[id]?.let { token(it) }

    /** Добавляет к URL спаренного устройства параметр авторизации (для плеера и загрузки картинок). */
    fun sign(url: String): String {
        val device = deviceForUrl(url) ?: return url
        val separator = if (url.contains('?')) '&' else '?'
        return "$url${separator}pa=${java.net.URLEncoder.encode(token(device), "UTF-8")}"
    }

    fun verify(token: String): Device? {
        val tagAt = token.lastIndexOf('.')
        if (tagAt <= 0) {
            return null
        }
        val timeAt = token.lastIndexOf('.', tagAt - 1)
        if (timeAt <= 0) {
            return null
        }
        val id = token.substring(0, timeAt)
        val timestamp = token.substring(timeAt + 1, tagAt).toLongOrNull() ?: return null
        val now = System.currentTimeMillis() / 1000
        if (timestamp + TOKEN_MAX_AGE_SECS < now || timestamp > now + TOKEN_MAX_SKEW_SECS) {
            return null
        }
        val device = devices[id] ?: return null
        val secret = unhex(device.secret) ?: return null
        val expected = hmac(secret, "$id.$timestamp")
        val actual = unhex(token.substring(tagAt + 1)) ?: return null
        if (!MessageDigest.isEqual(expected, actual)) {
            return null
        }
        return device
    }

    // --- входящие запросы (вызываются из PeerServer) ---

    fun handleRequest(body: JSONObject, remoteHost: String): JSONObject {
        val id = body.optString("id")
        require(id.isNotBlank() && id != AppSettings.deviceId) { "invalid device id" }
        val requester = unhex(body.optString("pub")) ?: throw IllegalArgumentException("invalid public key")
        val own = generateKey()
        val secret = deriveSecret(own, requester, requester, own.public)
        val now = System.currentTimeMillis()
        incoming.values.removeAll { now - it.created > REQUEST_TTL_MS || it.id == id }
        require(incoming.size < 16) { "too many pairing requests" }
        val requestId = randomId()
        val name = body.optString("name").trim().ifEmpty { remoteHost }
        incoming[requestId] = Incoming(
            requestId = requestId,
            id = id,
            name = name,
            url = "http://$remoteHost:${body.optInt("port")}",
            code = pairingCode(requester, own.public),
            offered = clean(strings(body.optJSONArray("grant"))),
            created = now,
            secret = secret,
        )
        changed()
        return JSONObject()
            .put("request_id", requestId)
            .put("id", AppSettings.deviceId)
            .put("name", ownName())
            .put("pub", hex(own.public))
    }

    fun requestStatus(requestId: String): JSONObject {
        val entry = incoming[requestId] ?: return JSONObject().put("state", "expired")
        if (entry.state == "pending" && System.currentTimeMillis() - entry.created > REQUEST_TTL_MS) {
            return JSONObject().put("state", "expired")
        }
        val result = JSONObject().put("state", entry.state)
        if (entry.state == "accepted") {
            result.put("grant", JSONArray(entry.grant)).put("proof", entry.proof)
        }
        return result
    }

    fun pending(): List<Incoming> {
        val now = System.currentTimeMillis()
        return incoming.values.filter { it.state == "pending" && now - it.created < REQUEST_TTL_MS }.sortedBy { it.created }
    }

    fun accept(requestId: String, grant: List<String>) {
        val entry = incoming[requestId] ?: return
        val cleaned = intersect(grant, entry.offered)
        entry.grant = cleaned
        entry.proof = proof(entry.secret, entry.requestId, cleaned)
        entry.state = "accepted"
        devices[entry.id] = Device(entry.id, entry.name, entry.url, hex(entry.secret), cleaned, System.currentTimeMillis())
        save()
        scope.launch { PeerCatalog.refresh(force = true) }
    }

    fun reject(requestId: String) {
        incoming[requestId]?.state = "rejected"
        changed()
    }

    // --- исходящие запросы ---

    fun outgoing(pairingId: String): Outgoing? = outgoing[pairingId]

    fun dismiss(pairingId: String) {
        outgoing.remove(pairingId)
        changed()
    }

    fun ownName(): String = android.os.Build.MODEL ?: "android"

    private fun getJson(url: String): JSONObject {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            JSONObject(response.body?.string().orEmpty())
        }
    }

    /** Отправляет запрос на спаривание; дальше ответ ждётся в фоне, состояние — в [outgoing]. */
    suspend fun start(rawUrl: String, grant: List<String>): Outgoing = withContext(Dispatchers.IO) {
        val url = rawUrl.trim().trimEnd('/')
        val info = runCatching { getJson("$url/api/pair/info") }.getOrElse { throw IllegalStateException("device does not support pairing, update ponos on it") }
        val peerId = info.optString("id")
        check(peerId.isNotEmpty() && peerId != AppSettings.deviceId) { "invalid device" }
        val own = generateKey()
        val cleaned = clean(grant)
        val payload = JSONObject()
            .put("id", AppSettings.deviceId)
            .put("name", ownName())
            .put("port", if (App.peerServer.isRunning) App.peerServer.port else AppSettings.peerServerPort)
            .put("pub", hex(own.public))
            .put("grant", JSONArray(cleaned))
        val request = Request.Builder()
            .url("$url/api/pair/request")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val answer = client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "pairing request failed: HTTP ${response.code}" }
            JSONObject(response.body?.string().orEmpty())
        }
        val acceptor = unhex(answer.optString("pub")) ?: throw IllegalStateException("invalid answer")
        val requestId = answer.optString("request_id")
        val secret = deriveSecret(own, acceptor, own.public, acceptor)
        val name = answer.optString("name").ifEmpty { info.optString("name") }.ifEmpty { url }
        val state = Outgoing(randomId(), name, url, pairingCode(own.public, acceptor), "waiting")
        outgoing[state.pairingId] = state
        changed()
        scope.launch { poll(state, peerId, requestId, secret, cleaned) }
        state
    }

    private fun finish(state: Outgoing, result: String, error: String? = null) {
        if (outgoing.containsKey(state.pairingId)) {
            outgoing[state.pairingId] = state.copy(state = result, error = error)
            changed()
        }
    }

    private suspend fun poll(state: Outgoing, peerId: String, requestId: String, secret: ByteArray, grant: List<String>) {
        val deadline = System.currentTimeMillis() + REQUEST_TTL_MS + 10_000L
        while (System.currentTimeMillis() < deadline) {
            delay(1500)
            if (outgoing[state.pairingId]?.state != "waiting") {
                return
            }
            val status = runCatching { getJson("${state.url}/api/pair/request/$requestId") }.getOrNull() ?: continue
            when (status.optString("state")) {
                "accepted" -> {
                    val received = strings(status.optJSONArray("grant"))
                    if (proof(secret, requestId, received) != status.optString("proof") || !subset(received, grant)) {
                        finish(state, "failed", "verification failed")
                        return
                    }
                    devices[peerId] = Device(peerId, state.name, state.url, hex(secret), clean(received), System.currentTimeMillis())
                    save()
                    finish(state, "accepted")
                    PeerCatalog.refresh(force = true)
                    return
                }
                "rejected", "expired" -> {
                    finish(state, status.optString("state"))
                    return
                }
            }
        }
        finish(state, "expired")
    }
}
