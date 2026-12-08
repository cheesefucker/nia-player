package ru.ponos.music.data.peers

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import ru.ponos.music.data.ServerDiscovery
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.SyncManifest
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.db.LibraryBuilder
import java.util.concurrent.TimeUnit

data class PeerTrack(val track: Track, val peerUrl: String, val peerName: String)

data class PeerAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val year: Int?,
    val trackCount: Int,
    val duration: Double,
    val hasCover: Boolean,
    val peerId: String,
    val peerName: String,
    val peerUrl: String,
)

object PeerCatalog {
    private const val manifestTtlMs = 5 * 60 * 1000L

    /** Спаренные устройства, которые сейчас в сети. */
    val peers = mutableStateListOf<ServerDiscovery.FoundPeer>()

    /** Найденные в сети, но не спаренные устройства. */
    val nearby = mutableStateListOf<ServerDiscovery.FoundPeer>()
    val revision = mutableStateOf(0)
    val searching = mutableStateOf(false)

    private val errorsByPeer = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val albumsByPeer = java.util.concurrent.ConcurrentHashMap<String, List<PeerAlbum>>()
    private val manifestsByPeer = java.util.concurrent.ConcurrentHashMap<String, SyncManifest>()
    private val loadedAtByPeer = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val refreshing = HashSet<String>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor { chain ->
            val request = chain.request()
            val device = Pairing.deviceForUrl(request.url.toString())
            if (device == null || request.header(Pairing.AUTH_HEADER) != null) {
                chain.proceed(request)
            } else {
                chain.proceed(request.newBuilder().header(Pairing.AUTH_HEADER, Pairing.token(device)).build())
            }
        }
        .build()

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun errorOf(peerUrl: String): String? = errorsByPeer[peerUrl]

    fun isOnline(id: String): Boolean = peers.toList().any { it.id == id }

    fun peerById(id: String): ServerDiscovery.FoundPeer? = peers.toList().firstOrNull { it.id == id }

    fun dropPeer(id: String) {
        if (id.isEmpty()) {
            return
        }
        val gone = peers.toList().filter { it.id == id }
        for (peer in gone) {
            albumsByPeer.remove(peer.url)
            manifestsByPeer.remove(peer.url)
            loadedAtByPeer.remove(peer.url)
            errorsByPeer.remove(peer.url)
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            peers.removeAll { it.id == id }
            revision.value = revision.value + 1
        }
    }

    private fun reachable(url: String): Boolean = runCatching {
        probeClient.newCall(Request.Builder().url("${url.trimEnd('/')}/api/pair/info").get().build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    fun peerAlbums(): List<PeerAlbum> {
        return albumsByPeer.values.flatten().sortedWith(compareBy({ it.peerName.lowercase() }, { it.artist.lowercase() }, { it.title.lowercase() }))
    }

    fun coverUrl(peerUrl: String, albumId: Long): String {
        return Pairing.sign("${peerUrl.trimEnd('/')}/api/sync/album/$albumId/cover")
    }

    /**
     * UDP-поиск устройств: спаренные попадают в [peers] (их манифесты кэшируются), остальные — в [nearby].
     * Спаренные устройства, не ответившие на широковещательный запрос, проверяются по последнему адресу.
     * Возвращает true, если набор устройств или альбомов изменился.
     */
    suspend fun refresh(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        withContext(Dispatchers.Main) { searching.value = true }
        val found = ServerDiscovery.scanUdp()
        val paired = ArrayList<ServerDiscovery.FoundPeer>()
        val unpaired = ArrayList<ServerDiscovery.FoundPeer>()
        for (peer in found) {
            if (Pairing.isPaired(peer.id)) {
                Pairing.updateAddress(peer.id, peer.url, peer.name)
                paired.add(peer)
            } else {
                unpaired.add(peer)
            }
        }
        for (device in Pairing.devices()) {
            if (paired.any { it.id == device.id } || device.url.isEmpty()) {
                continue
            }
            if (reachable(device.url)) {
                paired.add(ServerDiscovery.FoundPeer(device.id, device.name, device.url))
            }
        }
        var changed = peers.toList() != paired || nearby.toList() != unpaired
        val currentUrls = paired.map { it.url }.toSet()
        for (peer in paired) {
            val loadedAt = loadedAtByPeer[peer.url] ?: 0L
            if (!force && System.currentTimeMillis() - loadedAt < manifestTtlMs) {
                continue
            }
            synchronized(refreshing) {
                if (!refreshing.add(peer.url)) {
                    continue
                }
            }
            try {
                val albums = fetchAlbums(peer)
                val previous = albumsByPeer[peer.url]
                if (previous == null || previous != albums) {
                    albumsByPeer[peer.url] = albums
                    changed = true
                }
                errorsByPeer.remove(peer.url)
                loadedAtByPeer[peer.url] = System.currentTimeMillis()
            } catch (e: Exception) {
                errorsByPeer[peer.url] = e.message ?: e.toString()
                albumsByPeer.remove(peer.url)
                manifestsByPeer.remove(peer.url)
                loadedAtByPeer.remove(peer.url)
                changed = true
            } finally {
                synchronized(refreshing) {
                    refreshing.remove(peer.url)
                }
            }
        }
        val gone = albumsByPeer.keys.toList().filter { it !in currentUrls }
        for (url in gone) {
            albumsByPeer.remove(url)
            manifestsByPeer.remove(url)
            loadedAtByPeer.remove(url)
            changed = true
        }
        withContext(Dispatchers.Main) {
            peers.clear()
            peers.addAll(paired)
            nearby.clear()
            nearby.addAll(unpaired)
            searching.value = false
            if (changed) {
                revision.value = revision.value + 1
            }
        }
        PeerSync.schedule(paired)
        changed
    }

    private fun readManifest(peerUrl: String): String {
        val request = Request.Builder().url("${peerUrl.trimEnd('/')}/api/sync/manifest").get().build()
        return client.newCall(request).execute().use { response ->
            when (response.code) {
                401 -> throw IllegalStateException("the device does not recognize this pairing; remove it and pair again")
                403 -> throw IllegalStateException("the device does not allow listening to its library")
            }
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            response.body?.string().orEmpty()
        }
    }

    fun fetchManifest(peerUrl: String): SyncManifest {
        val manifest = Api.json.decodeFromString<SyncManifest>(readManifest(peerUrl))
        manifestsByPeer[peerUrl] = manifest
        Pairing.deviceForUrl(peerUrl)?.let { device -> manifest.permissions?.let { Pairing.setReceived(device.id, it) } }
        return manifest
    }

    fun trackCount(peerUrl: String): Int? = manifestsByPeer[peerUrl]?.tracks?.count { it.duplicate_of == null }

    fun albumsOf(peerUrl: String): List<PeerAlbum> =
        (albumsByPeer[peerUrl] ?: emptyList()).sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))

    fun peerByUrl(peerUrl: String): ServerDiscovery.FoundPeer? = peers.toList().firstOrNull { it.url.trimEnd('/') == peerUrl.trimEnd('/') }

    private fun fetchAlbums(peer: ServerDiscovery.FoundPeer): List<PeerAlbum> {
        val text = readManifest(peer.url)
        val manifest = Api.json.decodeFromString<SyncManifest>(text)
        manifestsByPeer[peer.url] = manifest
        manifest.permissions?.let { Pairing.setReceived(peer.id, it) }
        val root = JSONObject(text)
        val stats = HashMap<Long, DoubleArray>()
        val tracks = root.optJSONArray("tracks") ?: org.json.JSONArray()
        for (i in 0 until tracks.length()) {
            val track = tracks.optJSONObject(i) ?: continue
            if (!track.isNull("duplicate_of")) {
                continue
            }
            val albumId = track.optLong("album_id")
            if (albumId <= 0) {
                continue
            }
            val entry = stats.getOrPut(albumId) { DoubleArray(2) }
            entry[0] += 1
            entry[1] += track.optDouble("duration", 0.0)
        }
        val result = ArrayList<PeerAlbum>()
        val albums = root.optJSONArray("albums") ?: org.json.JSONArray()
        for (i in 0 until albums.length()) {
            val album = albums.optJSONObject(i) ?: continue
            if (album.optInt("is_primary") != 1) {
                continue
            }
            val id = album.optLong("id")
            val trackStats = stats[id]
            val hasCover = album.optInt("has_cover") == 1
            result.add(
                PeerAlbum(
                    id = id,
                    title = album.optString("title", ""),
                    artist = album.optString("artist", ""),
                    year = if (album.isNull("year")) null else album.optInt("year"),
                    trackCount = trackStats?.get(0)?.toInt() ?: album.optInt("track_count"),
                    duration = trackStats?.get(1) ?: album.optDouble("duration", 0.0),
                    hasCover = hasCover,
                    peerId = peer.id,
                    peerName = peer.name,
                    peerUrl = peer.url,
                ),
            )
        }
        return result
    }

    /** Треки альбома с пира: свежий манифест пира, отфильтрованный по album_id. */
    suspend fun albumTracks(peerUrl: String, albumId: Long): List<Track> = withContext(Dispatchers.IO) {
        val manifest = fetchManifest(peerUrl)
        return@withContext manifest.tracks
            .filter { it.album_id == albumId && it.duplicate_of == null }
            .sortedWith(compareBy({ it.disc_no ?: 1 }, { it.track_no ?: Int.MAX_VALUE }, { it.title.lowercase() }))
    }

    /** Треки всех пиров, подходящие под запрос; дедуп по (альбом, название, длительность), приоритет — порядок пиров. */
    fun searchTracks(query: String, limit: Int = 50): List<PeerTrack> {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        val result = ArrayList<PeerTrack>()
        val seen = HashSet<String>()
        for (peer in peers.toList()) {
            val manifest = manifestsByPeer[peer.url] ?: continue
            for (track in manifest.tracks) {
                if (track.duplicate_of != null) {
                    continue
                }
                val normalized = LibraryBuilder.normalize("${track.title} ${track.artist} ${track.album.orEmpty()}")
                if (!words.all { normalized.contains(it) }) {
                    continue
                }
                val duration = Math.round(track.duration ?: 0.0) / 3
                if (!seen.add(LibraryBuilder.albumMergeKey(track.artist, track.album.orEmpty()) + "|" + LibraryBuilder.normalize(track.title) + "|" + duration)) {
                    continue
                }
                result.add(PeerTrack(track, peer.url, peer.name))
                if (result.size >= limit) {
                    return result
                }
            }
        }
        return result
    }

    /** Артисты пиров (имя + число альбомов); дедуп по имени, приоритет — порядок пиров. */
    fun searchArtists(query: String): List<PeerArtist> {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        val result = ArrayList<PeerArtist>()
        val seen = HashSet<String>()
        for (peer in peers.toList()) {
            val manifest = manifestsByPeer[peer.url] ?: continue
            val counts = HashMap<String, Int>()
            for (album in manifest.albums) {
                if (album.is_primary != 1) {
                    continue
                }
                counts[album.artist] = (counts[album.artist] ?: 0) + 1
            }
            for ((artist, count) in counts) {
                if (artist.isBlank() || !seen.add(LibraryBuilder.artistMergeKey(artist))) {
                    continue
                }
                if (words.isNotEmpty() && !words.all { LibraryBuilder.normalize(artist).contains(it) }) {
                    continue
                }
                result.add(PeerArtist(artist, count, peer.id, peer.name, peer.url))
            }
        }
        return result
    }
}

data class PeerArtist(val name: String, val albumCount: Int, val peerId: String, val peerName: String, val peerUrl: String)