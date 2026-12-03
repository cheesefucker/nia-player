package ru.ponos.music.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object ServerDiscovery {
    private const val DEFAULT_PORT = 8765
    private const val PARALLEL = 64
    private val LAN_PREFIXES = listOf("wlan", "eth", "swlan", "ap", "wifi")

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
}
