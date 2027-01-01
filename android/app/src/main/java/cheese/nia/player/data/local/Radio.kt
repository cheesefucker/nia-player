package cheese.nia.player.data.local

import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.api.RadioMood
import cheese.nia.player.data.api.RadioPage
import cheese.nia.player.data.api.RadioResult
import cheese.nia.player.data.api.Track
import cheese.nia.player.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

object Radio {
    const val MOOD_DISCOVER = "Discover"

    private const val LIMIT = 50
    private const val SOURCE_LIMIT = 50
    private const val NEIGHBOURS = 6
    private const val MIN_VOTES = 2

    private val ARTIST_CUT = Regex(""",|&| feat\.?| ft\.?| x """, RegexOption.IGNORE_CASE)

    suspend fun build(videoId: String?, title: String?, artist: String?, mood: RadioMood?, known: List<RadioMood>): RadioResult = withContext(Dispatchers.IO) {
        val seed = videoId ?: LocalYoutube.findSong(title.orEmpty(), artist.orEmpty()) ?: throw IllegalStateException(tr("трек не найден на YouTube"))
        var moods = known
        val chosen: RadioMood?
        val main: RadioPage
        if (mood == null) {
            val base = LocalYtMusic.radio(seed, SOURCE_LIMIT, null)
            moods = base.moods
            chosen = moods.firstOrNull { it.id == AppSettings.radioMood && it.id != LocalYtMusic.MOOD_ALL }
            main = if (chosen == null) base else runCatching { LocalYtMusic.radio(seed, SOURCE_LIMIT, chosen) }.getOrDefault(base)
        } else {
            chosen = mood.takeIf { it.id != LocalYtMusic.MOOD_ALL }
            main = LocalYtMusic.radio(seed, SOURCE_LIMIT, chosen)
            if (moods.isEmpty()) {
                moods = main.moods
            }
        }
        val lists = coroutineScope {
            val neighbours = if (chosen == null) neighbourSeeds(main.tracks).map { async { fetch(it, null) } } else emptyList()
            val discover = moods.firstOrNull { it.id == MOOD_DISCOVER }
            val blend = if (chosen == null && discover != null && AppSettings.radioBlend) async { fetch(seed, discover) } else null
            val jobs = ArrayList<kotlinx.coroutines.Deferred<List<Track>>>()
            if (AppSettings.radioDrift) {
                for (driftSeed in driftSeeds(main.tracks)) {
                    jobs.add(async { fetch(driftSeed, chosen) })
                }
            }
            if (chosen == null) {
                val votes = ArtistVotes(main.tracks, neighbours.awaitAll())
                val (supported, rest) = main.tracks.partition { votes.supports(it) }
                val fresh = blend?.await().orEmpty().filter { votes.supports(it) }
                listOf(supported + rest, fresh) + jobs.awaitAll()
            } else {
                listOf(main.tracks) + jobs.awaitAll()
            }
        }
        val tracks = diversify(lists, AppSettings.radioArtistLimit, AppSettings.radioSpread)
        RadioResult(seed, tracks, moods, chosen?.id ?: LocalYtMusic.MOOD_ALL)
    }

    private fun fetch(seed: String, mood: RadioMood?): List<Track> {
        return runCatching { LocalYtMusic.radio(seed, SOURCE_LIMIT, mood).tracks }.getOrDefault(emptyList())
    }

    private fun neighbourSeeds(tracks: List<Track>): List<String> {
        val used = tracks.firstOrNull()?.let { artistKeys(it) }.orEmpty().toHashSet()
        val seeds = ArrayList<String>()
        for (track in tracks.drop(1)) {
            val artists = artistKeys(track)
            val videoId = track.video_id
            if (seeds.size < NEIGHBOURS && videoId != null && artists.isNotEmpty() && artists.none { it in used }) {
                seeds.add(videoId)
                used.addAll(artists)
            }
        }
        return seeds
    }

    private fun driftSeeds(tracks: List<Track>): List<String> {
        val rest = tracks.drop(1)
        if (rest.size < 3) {
            return emptyList()
        }
        return listOf(rest[rest.size / 3], rest[rest.size * 2 / 3]).mapNotNull { it.video_id }
    }

    private fun diversify(lists: List<List<Track>>, artistLimit: Int, spread: Boolean): List<Track> {
        val merged = ArrayList<Track>()
        val seenIds = HashSet<String>()
        val seenSongs = HashSet<String>()
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (position in 0 until longest) {
            for (list in lists) {
                val track = list.getOrNull(position) ?: continue
                val song = artistKey(track) + "|" + LocalYtMusic.cleanTitle(track.title)
                if (seenIds.add(track.video_id.orEmpty()) && seenSongs.add(song)) {
                    merged.add(track)
                }
            }
        }
        val counts = HashMap<String, Int>()
        val capped = merged.filterIndexed { index, track ->
            val key = artistKey(track)
            val count = counts.getOrDefault(key, 0)
            val keep = index == 0 || artistLimit <= 0 || count < artistLimit
            if (keep) {
                counts[key] = count + 1
            }
            keep
        }
        if (!spread || capped.size < 3) {
            return capped.take(LIMIT)
        }
        val pending = ArrayList(capped.drop(1))
        val result = arrayListOf(capped.first())
        while (pending.isNotEmpty() && result.size < LIMIT) {
            val last = artistKey(result.last())
            val next = pending.indexOfFirst { artistKey(it) != last }.coerceAtLeast(0)
            result.add(pending.removeAt(next))
        }
        return result
    }

    private fun artistKey(track: Track): String {
        return ARTIST_CUT.split(track.artist).first().trim().lowercase()
    }

    private fun artistKeys(track: Track): List<String> {
        return ARTIST_CUT.split(track.artist).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    }

    private class ArtistVotes(main: List<Track>, neighbours: List<List<Track>>) {
        private val seed = main.firstOrNull()?.let { artistKeys(it) }.orEmpty().toSet()
        private val votes = HashMap<String, Int>()
        private val required: Int

        init {
            val voters = (listOf(main) + neighbours).filter { it.isNotEmpty() }
            for (list in voters) {
                for (name in list.flatMap { artistKeys(it) }.toSet()) {
                    votes[name] = votes.getOrDefault(name, 0) + 1
                }
            }
            required = minOf(MIN_VOTES, voters.size)
        }

        fun supports(track: Track): Boolean {
            val artists = artistKeys(track)
            return artists.any { it in seed } || artists.firstOrNull()?.let { votes.getOrDefault(it, 0) >= required } == true
        }
    }
}
