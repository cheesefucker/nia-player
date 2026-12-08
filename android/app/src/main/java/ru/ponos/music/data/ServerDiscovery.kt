package ru.ponos.music.data

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object ServerDiscovery {
    private const val DEFAULT_PORT = 8765
    private const val DISCOVERY_PORT = 8766
    private const val MAGIC = "PONOS-DISCOVER"
    private const val PARALLEL = 64
    private val LAN_PREFIXES = listOf("wlan", "eth", "swlan", "ap", "wifi")

    data class FoundPeer(val id: String, val name: String, val url: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2500, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun localSubnets(): List<String> {
        val all = subnets { true }
        val lan = subnets { name -> LAN_PREFIXES.any { name.startsWith(it) } }
        return lan.ifEmpty { all }
    }

    /** IPv4-адрес телефона в локальной сети (Wi‑Fi/Ethernet), если есть. */
    fun localAddress(): String? {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
        val candidates = interfaces.filter { it.isUp && !it.isLoopback }
        val ordered = candidates.filter { network -> LAN_PREFIXES.any { network.name.orEmpty().startsWith(it) } } + candidates
        for (network in ordered) {
            for (address in network.interfaceAddresses) {
                val ip = address.address
                if (ip is Inet4Address && ip.isSiteLocalAddress) {
                    return ip.hostAddress
                }
            }
        }
        return null
    }

    private fun subnets(accept: (String) -> Boolean): List<String> {
        val result = LinkedHashSet<String>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
        for (network in interfaces) {
            if (!network.isUp || network.isLoopback || !accept(network.name.orEmpty())) {
                continue
            }
            for (address in network.interfaceAddresses) {
                val ip = address.address
                if (ip is Inet4Address && ip.isSiteLocalAddress) {
                    result.add(ip.hostAddress.orEmpty().substringBeforeLast('.'))
                }
            }
        }
        return result.toList()
    }

    suspend fun scan(onProgress: (Int, Int) -> Unit): List<String> = withContext(Dispatchers.IO) {
        val ports = linkedSetOf(DEFAULT_PORT)
        runCatching { java.net.URI(AppSettings.serverUrl).port }.getOrNull()?.takeIf { it > 0 }?.let { ports.add(it) }
        val targets = localSubnets().flatMap { subnet -> (1..254).flatMap { host -> ports.map { port -> "http://$subnet.$host:$port" } } }
        val done = AtomicInteger(0)
        val gate = Semaphore(PARALLEL)
        coroutineScope {
            targets.map { base ->
                async {
                    gate.withPermit {
                        val found = probe(base)
                        onProgress(done.incrementAndGet(), targets.size)
                        if (found) base else null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun probe(base: String): Boolean {
        return runCatching {
            client.newCall(Request.Builder().url("$base/api/health").build()).execute().use { response ->
                response.isSuccessful && response.body?.string().orEmpty().contains("music_dir")
            }
        }.getOrDefault(false)
    }

    /** UDP-обнаружение по контракту Ponos: запрос MAGIC, ответ {"id","name","port"}. */
    fun scanUdp(timeoutMillis: Long = 2500L): List<FoundPeer> {
        val found = LinkedHashMap<String, FoundPeer>()
        runCatching {
            val socket = DatagramSocket().apply {
                broadcast = true
                reuseAddress = true
                soTimeout = 300
            }
            try {
                socket.send(
                    DatagramPacket(
                        MAGIC.toByteArray(),
                        MAGIC.length,
                        InetAddress.getByName("255.255.255.255"),
                        DISCOVERY_PORT,
                    ),
                )
                val own = AppSettings.deviceId
                val deadline = System.currentTimeMillis() + timeoutMillis
                val buffer = ByteArray(512)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    if (runCatching { socket.receive(packet) }.isFailure) {
                        continue
                    }
                    val answer = runCatching { JSONObject(String(packet.data, 0, packet.length)) }.getOrNull() ?: continue
                    val id = answer.optString("id", "")
                    val port = answer.optInt("port", 0)
                    val host = packet.address.hostAddress ?: continue
                    if (port <= 0 || host.startsWith("127.") || host == "0.0.0.0") {
                        continue
                    }
                    if (id.isNotEmpty() && id == own) {
                        continue
                    }
                    val url = "http://$host:$port"
                    val key = id.ifEmpty { url }
                    if (!found.containsKey(key)) {
                        found[key] = FoundPeer(key, answer.optString("name", ""), url)
                    }
                }
            } finally {
                socket.close()
            }
        }
        return found.values.sortedWith(compareBy({ it.name.lowercase() }, { it.url }))
    }

    private var responderThread: Thread? = null
    private var responderSocket: DatagramSocket? = null
    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    /**
     * Без MulticastLock многие телефоны отбрасывают входящие broadcast-пакеты Wi-Fi,
     * и другие устройства не находят телефон.
     */
    fun acquireMulticast(context: android.content.Context) {
        if (multicastLock?.isHeld == true) {
            return
        }
        val wifi = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager ?: return
        multicastLock = runCatching {
            wifi.createMulticastLock("ponos-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { android.util.Log.w("ponos-discovery", "multicast lock failed: $it") }.getOrNull()
    }

    fun releaseMulticast() {
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    /** Резпондер discovery: отвечает на MAGIC своим id, именем устройства и HTTP-портом. */
    @Synchronized
    fun startResponder(httpPort: Int) {
        if (responderThread != null) {
            return
        }
        val socket = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(DISCOVERY_PORT))
            }
        }.onFailure { android.util.Log.w("ponos-discovery", "responder bind failed: $it") }.getOrNull() ?: return
        responderSocket = socket
        val thread = Thread({
            val name = Build.MODEL ?: "android"
            val answer = JSONObject()
                .put("id", AppSettings.deviceId)
                .put("name", name)
                .put("port", httpPort)
                .toString()
                .toByteArray()
            val buffer = ByteArray(64)
            runCatching {
                while (!socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    if (String(packet.data, 0, packet.length) == MAGIC) {
                        socket.send(DatagramPacket(answer, answer.size, packet.address, packet.port))
                    }
                }
            }.onFailure {
                if (!socket.isClosed) {
                    android.util.Log.w("ponos-discovery", "responder failed: $it")
                }
            }
        }, "ponos-discovery")
        thread.isDaemon = true
        responderThread = thread
        thread.start()
    }

    @Synchronized
    fun stopResponder() {
        runCatching { responderSocket?.close() }
        responderSocket = null
        responderThread = null
    }
}
