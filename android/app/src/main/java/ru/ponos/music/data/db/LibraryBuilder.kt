package ru.ponos.music.data.db

import android.content.ContentValues
import java.security.MessageDigest

object LibraryBuilder {

    private val LOSSLESS_FORMATS = setOf("flac", "wav", "ape", "wv", "alac", "aiff")
    private const val DUPLICATE_DURATION_TOLERANCE = 3.0
    private const val DUPLICATE_DURATION_RATIO = 0.25

    private val PROTECTED_NAMES = setOf(
        "simon & garfunkel",
        "earth, wind & fire",
        "tyler, the creator",
        "crosby, stills, nash & young",
        "crosby, stills & nash",
        "hall & oates",
        "daryl hall & john oates",
        "mumford & sons",
        "florence + the machine",
        "sly & the family stone",
        "kool & the gang",
        "ike & tina turner",
        "peter, paul and mary",
        "emerson, lake & palmer",
        "blood, sweat & tears",
        "nick cave & the bad seeds",
        "echo & the bunnymen",
        "siouxsie and the banshees",
        "tom petty and the heartbreakers",
        "bob marley & the wailers",
        "huey lewis & the news",
        "derek & the dominos",
        "prince & the revolution",
        "chase & status",
        "above & beyond",
        "brooke candy & friends",
        "god help the girl",
        "me & my monkey",
    )

    private val CREDIT_SPLIT_RE = Regex(
        "\\s*(?:,|;|\\s&\\s|\\s\\+\\s|\\s/\\s|\\s(?:feat\\.?|ft\\.?|featuring|при\\s+уч\\.?|при\\s+участии|x|×|vs\\.?|with)\\s)\\s*",
        RegexOption.IGNORE_CASE,
    )

    private val FEAT_WORDS = "(?:feat\\.?|ft\\.?|featuring|при\\s+уч\\.?|при\\s+участии|w/)"
    private val TITLE_FEAT_RE = Regex(
                "\\(\\s*" + FEAT_WORDS + "\\s+((?:[^()\\[\\]]|\\[[^\\]]*\\])+)\\)" +
            "|\\[\\s*" + FEAT_WORDS + "\\s+([^\\[\\]]+)\\]",
        RegexOption.IGNORE_CASE,
    )
    private val INNER_BRACKETS_RE = Regex("\\s*\\[[^\\]]*\\]")
    private val DISTINCT_WORDS_RE = Regex(
        "\\b(?:live|demo|remix|rmx|mix|acoustic|instrumental|edit|take|session|rehearsal|reprise|cover|karaoke|" +
            "sped up|slowed|nightcore|a cappella|acapella|unplugged|orchestral|piano|radio)\\b|" +
            "верси|ремикс|лайв|концерт|акустик|инструментал|демо|минус",
        RegexOption.IGNORE_CASE,
    )

    private val EDITION_WORDS =
        "remaster|remastered|deluxe|edition|anniversary|digital master|expanded|reissue|re-issue|maxicut|bonus|" +
            "version|mono|stereo|explicit|clean|special|collector|lp|vinyl|hi-?res|24[ -/]?bit|24[ -/]96|flac|mp3|web|" +
            "cd\\d?|disc \\d|pbthal|pressing|limited|super|legacy|restored|\\d{4}"
    private val EDITION_BRACKET_RE = Regex(
        "\\s*[(\\[][^)\\]]*\\b(?:$EDITION_WORDS)\\b[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val EDITION_SUFFIX_RE = Regex(
        "\\s+[-–:]\\s+[^-–:]*\\b(?:$EDITION_WORDS)\\b[^-–:]*$",
        RegexOption.IGNORE_CASE,
    )
    private val NON_WORD_RE = Regex("[\\W_]+")

    fun normalize(text: String): String = text.lowercase().replace('ё', 'е')

    fun compact(text: String): String = NON_WORD_RE.replace(normalize(text), "")

    fun albumBaseKey(title: String): String {
        val stripped = EDITION_SUFFIX_RE.replace(
            EDITION_BRACKET_RE.replace(title, ""),
            "",
        ).trim()
        return compact(stripped).ifEmpty { compact(title) }
    }

    fun splitCredit(credit: String?): List<String> {
        if (credit.isNullOrBlank()) return emptyList()
        val trimmed = credit.trim()
        if (normalize(trimmed) in PROTECTED_NAMES) return listOf(trimmed)
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        for (part in CREDIT_SPLIT_RE.split(trimmed)) {
            val name = part.trim(' ', '.', '-')
            if (name.isNotEmpty() && seen.add(normalize(name))) {
                parts.add(name)
            }
        }
        return parts.ifEmpty { listOf(trimmed) }
    }

    fun titleFeatures(title: String): List<String> {
        val names = ArrayList<String>()
        for (match in TITLE_FEAT_RE.findAll(title)) {
            val credit = INNER_BRACKETS_RE.replace(match.groupValues[1].ifEmpty { match.groupValues[2] }, "")
            names.addAll(splitCredit(credit))
        }
        return names
    }

    private fun trackTitleKey(title: String): String {
        fun stripNoise(match: MatchResult): String {
            val text = match.value
            return if (DISTINCT_WORDS_RE.containsMatchIn(text)) text else ""
        }
        val withoutFeat = TITLE_FEAT_RE.replace(title, "")
        val stripped = EDITION_SUFFIX_RE.replace(EDITION_BRACKET_RE.replace(withoutFeat, ::stripNoise), ::stripNoise).trim()
        return compact(stripped).ifEmpty { compact(title) }
    }

    private fun nameKey(name: String): String = "n:" + (compact(name).ifEmpty { normalize(name) })

    fun albumKey(credit: String, title: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val data = (credit + "" + title).toByteArray()
        digest.update(data)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun albumMergeKey(artist: String, title: String): String =
        compact(artist) + "\u001F" + compact(title)

    fun artistMergeKey(name: String): String =
        compact(name).ifEmpty { normalize(name) }

    fun trackQuality(track: TrackInfo): Double {
        val fmt = (track.format ?: "").lowercase()
        if (fmt in LOSSLESS_FORMATS) {
            return 2000 + (track.bitDepth ?: 16) * 10 + (track.sampleRate ?: 44100) / 1000.0
        }
        var bitrate = (track.bitrate ?: 128).toDouble()
        if (fmt == "opus" || fmt == "ogg") {
            bitrate *= 1.4
        }
        return minOf(bitrate, 1500.0)
    }

    class TrackInfo(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String?,
        val year: Int?,
        val duration: Double?,
        val format: String?,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val addedAt: Long,
        val isLocal: Boolean,
        val remoteId: Long?,
        val path: String,
        val albumDir: String,
    ) {
        fun albumArtistCredit(): String = albumArtist ?: artist
    }

    data class RebuildResult(
        val albums: Int,
        val groups: Int,
        val artists: Int,
        val duplicates: Int,
    )

    class Builder(private val db: LocalDb) {

        private class Draft(
            val key: String,
            val dir: String,
            var title: String,
            var credit: String,
            var year: Int?,
            var addedAt: Long,
            val tracks: MutableList<TrackInfo> = ArrayList(),
            var artistKeys: List<String> = emptyList(),
            var displayCredit: String = "",
            var groupKey: String = "",
            var quality: Double = 0.0,
        )

        fun rebuild(): RebuildResult {
            val tracks = readTracks()
            val drafts = LinkedHashMap<String, Draft>()
            for (track in tracks) {
                val credit = track.albumArtistCredit()
                val key = albumKey(track.albumDir, track.album)
                var draft = drafts[key]
                if (draft == null) {
                    draft = Draft(
                        key = key,
                        dir = track.albumDir,
                        title = track.album,
                        credit = credit,
                        year = track.year,
                        addedAt = track.addedAt,
                    )
                    drafts[key] = draft
                }
                draft.tracks.add(track)
                if (track.addedAt < draft.addedAt) draft.addedAt = track.addedAt
                if (draft.year == null && track.year != null) draft.year = track.year
            }

            val artistNames = HashMap<String, HashMap<String, Int>>()

            for (draft in drafts.values) {
                val credits = HashMap<String, Int>()
                for (track in draft.tracks) {
                    credits.merge(track.albumArtistCredit(), 1, Int::plus)
                }
                draft.credit = credits.entries.maxByOrNull { it.value }?.key ?: draft.credit
                val years = draft.tracks.mapNotNull { it.year }
                draft.year = years.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            }

            for (draft in drafts.values) {
                val names = splitCredit(draft.credit)
                val keys = ArrayList<String>()
                for (name in names) {
                    val key = nameKey(name)
                    if (key !in keys) {
                        keys.add(key)
                    }
                    val counts = artistNames.getOrPut(key) { HashMap() }
                    counts[name] = (counts[name] ?: 0) + draft.tracks.size
                }
                draft.artistKeys = keys
                draft.displayCredit = draft.credit
            }

            val trackArtistKeys = HashMap<Long, List<String>>()
            for (track in tracks) {
                val names = splitCredit(track.artist) + titleFeatures(track.title)
                val keys = ArrayList<String>()
                for (name in names) {
                    val key = nameKey(name)
                    if (key !in keys) {
                        keys.add(key)
                    }
                    val counts = artistNames.getOrPut(key) { HashMap() }
                    counts[name] = (counts[name] ?: 0) + 1
                }
                trackArtistKeys[track.id] = keys
            }

            val parent = HashMap<String, String>()
            fun find(item: String): String {
                var current = item
                while (true) {
                    val link = parent[current]
                    if (link == null || link == current) break
                    val grand = parent[link] ?: link
                    parent[current] = grand
                    current = grand
                }
                return current
            }
            fun union(first: String, second: String) {
                val rootFirst = find(first)
                val rootSecond = find(second)
                if (rootFirst != rootSecond) {
                    parent[if (rootFirst > rootSecond) rootFirst else rootSecond] = if (rootFirst < rootSecond) rootFirst else rootSecond
                }
            }

            for (draft in drafts.values) {
                draft.quality = draft.tracks.maxByOrNull { trackQuality(it) }?.let { trackQuality(it) } ?: 0.0
                val primary = if (draft.artistKeys.isNotEmpty()) draft.artistKeys[0] else "n:unknown"
                val baseNode = "b:" + primary + ":" + albumBaseKey(draft.title)
                union("album:" + draft.key, baseNode)
            }
            for (draft in drafts.values) {
                val group = find("album:" + draft.key)
                draft.groupKey = if (group.startsWith("album:")) "g:" + group.substring(6) else group
            }

            writeArtists(artistNames)
            val albumIds = writeAlbums(drafts)
            val artistIds = db.artistIds()
            writeAlbumArtists(drafts, albumIds, artistIds)
            writeTrackArtists(trackArtistKeys, artistIds)
            writeTrackAlbumIds(drafts, albumIds)

            val trackAlbum = HashMap<Long, String>()
            for (draft in drafts.values) {
                for (track in draft.tracks) {
                    trackAlbum[track.id] = draft.key
                }
            }
            val groups = HashMap<String, MutableList<Draft>>()
            for (draft in drafts.values) {
                groups.getOrPut(draft.groupKey) { ArrayList() }.add(draft)
            }
            val primaryUpdates = ArrayList<Pair<Int, Long>>()
            val duplicateUpdates = ArrayList<Pair<Long?, Long>>()
            var duplicates = 0
            for (group in groups.values) {
                val best = group.maxWithOrNull(
                    compareByDescending<Draft> { it.quality }
                        .thenComparing { it.tracks.size }
                        .thenComparing { -albumIds[it.key]!! },
                ) ?: group.first()
                for (draft in group) {
                    primaryUpdates.add(Pair(if (draft === best) 1 else 0, albumIds[draft.key]!!))
                }
                val clusters = HashMap<String, MutableList<MutableList<TrackInfo>>>()
                val ordered = group.flatMap { d -> d.tracks }.sortedWith(
                    compareByDescending<TrackInfo> { trackQuality(it) }
                        .thenBy { if (trackAlbum[it.id] == best.key) 0 else 1 }
                        .thenBy { it.id },
                )
                for (track in ordered) {
                    val titleKey = trackTitleKey(track.title)
                    val list = clusters[titleKey]
                    if (list != null) {
                        var placed = false
                        for (cluster in list) {
                            val head = cluster[0]
                            if (cluster.any { trackAlbum[it.id] == trackAlbum[track.id] }) continue
                            if (head.duration == null || track.duration == null ||
                                kotlin.math.abs(head.duration - track.duration) <=
                                maxOf(DUPLICATE_DURATION_TOLERANCE, DUPLICATE_DURATION_RATIO * maxOf(head.duration, track.duration))
                            ) {
                                cluster.add(track)
                                placed = true
                                break
                            }
                        }
                        if (!placed) {
                            list.add(arrayListOf(track))
                        }
                    } else {
                        clusters[titleKey] = arrayListOf(arrayListOf(track))
                    }
                }
                for (clusterList in clusters.values) {
                    for (cluster in clusterList) {
                        duplicateUpdates.add(Pair(null, cluster[0].id))
                        for (i in 1 until cluster.size) {
                            duplicateUpdates.add(Pair(cluster[0].id, cluster[i].id))
                            duplicates++
                        }
                    }
                }
            }
            db.applyPrimaryUpdates(primaryUpdates)
            db.applyDuplicateUpdates(duplicateUpdates)
            db.setAlbumHasLocal(drafts.values.filter { d -> d.tracks.any { it.isLocal } }.map { albumIds[it.key]!! })
            db.setAlbumHasRemote(drafts.values.filter { d -> d.tracks.any { !it.isLocal } }.map { albumIds[it.key]!! })
            return RebuildResult(
                albums = drafts.size,
                groups = groups.size,
                artists = artistNames.size,
                duplicates = duplicates,
            )
        }

        private fun writeArtists(artistNames: Map<String, Map<String, Int>>) {
            val existing = db.artistIds()
            val inserts = ArrayList<ContentValues>()
            for ((key, names) in artistNames) {
                val name = names.entries.maxByOrNull { it.value }?.key ?: key
                val values = ContentValues().apply {
                    put("key", key)
                    put("name", name)
                    put("search", normalize(name))
                }
                val id = existing[key]
                if (id != null) {
                    db.writableDatabase.update("artists", values, "id = ?", arrayOf(id.toString()))
                } else {
                    inserts.add(values)
                }
            }
            db.insertAll("artists", inserts)
            for ((key, id) in existing) {
                if (key !in artistNames) {
                    db.writableDatabase.delete("artists", "id = ?", arrayOf(id.toString()))
                }
            }
        }

        private fun writeAlbums(drafts: Map<String, Draft>): Map<String, Long> {
            val ids = HashMap<String, Long>()
            val existing = db.albumIdsByKey()
            val pcCovers = db.pcCoverIndex()
            for ((key, draft) in drafts) {
                val credit = draft.displayCredit.ifEmpty { draft.credit }
                val cover = resolveCover(draft, pcCovers)
                val values = ContentValues().apply {
                    put("title", draft.title)
                    put("artist_credit", credit)
                    if (draft.year != null) put("year", draft.year) else putNull("year")
                    put("group_key", draft.groupKey)
                    put("quality", draft.quality)
                    put("search", normalize(draft.title + " " + credit))
                    if (cover != null) put("cover_path", cover) else putNull("cover_path")
                }
                val found = existing[key]
                if (found != null) {
                    db.writableDatabase.update("albums", values, "id = ?", arrayOf(found.toString()))
                    ids[key] = found
                } else {
                    values.put("key", key)
                    values.put("added_at", draft.addedAt)
                    ids[key] = db.insertRow("albums", values)
                }
            }
            db.deleteAlbums(existing.keys.filter { it !in ids }.toSet())
            ru.ponos.music.data.scan.CoverExtractor.pruneCache(db.appContext, drafts.keys)
            return ids
        }

        private fun resolveCover(draft: Draft, pcCovers: Map<String, String>): String? {
            val sample = draft.tracks.firstOrNull { java.io.File(it.path).exists() }?.let { java.io.File(it.path) }
            val legacy = draft.tracks.map { albumKey(it.albumArtistCredit(), it.album) }.distinct()
            val found = ru.ponos.music.data.scan.CoverExtractor.resolve(db.appContext, draft.key, legacy, sample, java.io.File(draft.dir))
            if (found != null) {
                return found
            }
            val pc = pcCovers[albumMergeKey(draft.credit, draft.title)] ?: pcCovers[compact(draft.title)]
            return pc?.takeIf { java.io.File(it).exists() }
        }

        private fun writeAlbumArtists(
            drafts: Map<String, Draft>,
            albumIds: Map<String, Long>,
            artistIds: Map<String, Long>,
        ) {
            db.deleteTableRows("album_artists")
            val values = ArrayList<ContentValues>()
            for ((key, draft) in drafts) {
                val albumId = albumIds[key] ?: continue
                for ((position, artistKey) in draft.artistKeys.withIndex()) {
                    val artistId = artistIds[artistKey] ?: continue
                    values.add(
                        ContentValues().apply {
                            put("album_id", albumId)
                            put("artist_id", artistId)
                            put("position", position)
                        }
                    )
                }
            }
            db.insertAll("album_artists", values)
        }

        private fun writeTrackArtists(
            trackArtistKeys: Map<Long, List<String>>,
            artistIds: Map<String, Long>,
        ) {
            db.deleteTableRows("track_artists")
            val values = ArrayList<ContentValues>()
            for ((trackId, keys) in trackArtistKeys) {
                for (key in keys) {
                    val artistId = artistIds[key] ?: continue
                    values.add(
                        ContentValues().apply {
                            put("track_id", trackId)
                            put("artist_id", artistId)
                        }
                    )
                }
            }
            db.insertAll("track_artists", values)
        }

        private fun writeTrackAlbumIds(drafts: Map<String, Draft>, albumIds: Map<String, Long>) {
            for ((key, draft) in drafts) {
                val albumId = albumIds[key] ?: continue
                for (track in draft.tracks) {
                    db.updateTrackField(track.id, "album_id", albumId)
                    db.updateTrackField(track.id, "album_key", key)
                }
            }
        }

        private fun readTracks(): List<TrackInfo> {
            return db.rawQuery(
                "SELECT id, title, artist, album, album_artist, year, duration, format, bitrate, sample_rate, bit_depth, added_at, is_local, remote_id, path, album_dir FROM tracks",
            ).use { c ->
                val result = ArrayList<TrackInfo>()
                while (c.moveToNext()) {
                    val path = c.getString(14) ?: ""
                    val albumDir = if (c.isNull(15)) {
                        java.io.File(path).parentFile?.let { ru.ponos.music.data.scan.LocalScanner.albumDirOf(it).absolutePath } ?: ""
                    } else {
                        c.getString(15)
                    }
                    result.add(
                        TrackInfo(
                            id = c.getLong(0),
                            title = c.getString(1) ?: "",
                            artist = ru.ponos.music.data.scan.TextFix.cleanArtist(c.getString(2)) ?: "",
                            album = ru.ponos.music.data.scan.TextFix.clean(c.getString(3)) ?: "",
                            albumArtist = ru.ponos.music.data.scan.TextFix.cleanArtist(if (c.isNull(4)) null else c.getString(4)),
                            year = if (c.isNull(5)) null else c.getInt(5),
                            duration = if (c.isNull(6)) null else c.getDouble(6),
                            format = if (c.isNull(7)) null else c.getString(7),
                            bitrate = if (c.isNull(8)) null else c.getInt(8),
                            sampleRate = if (c.isNull(9)) null else c.getInt(9),
                            bitDepth = if (c.isNull(10)) null else c.getInt(10),
                            addedAt = c.getLong(11),
                            isLocal = c.getInt(12) == 1,
                            remoteId = if (c.isNull(13)) null else c.getLong(13),
                            path = path,
                            albumDir = albumDir,
                        )
                    )
                }
                result
            }
        }
    }
}
