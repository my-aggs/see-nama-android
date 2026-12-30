package com.seenama.tv.data

import kotlinx.serialization.json.JsonElement

/**
 * 30nama offers many files for download before (or without ever) offering them as a stream. The
 * `download` action lists them as direct .mkv/.mp4/.avi links, which ExoPlayer plays as they are, so
 * they are mapped to ordinary [Episode]s whose [Source]s are the individual files.
 *
 * Movies:  download[] = {quality, size, resolution, encoder, tags: ["x265", "10bit", …], part, dl, …}
 * Series:  download{s1, s2, …}[] = {season_int, quality, encoder, tags, …, link[] = {episode, dl}}, one per quality.
 */
object Downloads {
    /** Above any real file id. Derived from season/episode, so it is the same on every fetch and for every file. */
    private const val ID_BASE = 7_000_000_000L
    /** Files above this are listed last: the TVs this app targets are 1080p. */
    private const val MAX_DEFAULT_HEIGHT = 1080

    private class DownloadFile(val url: String, val label: String, val height: Int, val tenBit: Boolean, val bytes: Double)

    private val order = compareBy<DownloadFile> { it.height > MAX_DEFAULT_HEIGHT }
        .thenByDescending { it.height }
        .thenBy { it.tenBit } // 8-bit video decodes on more devices
        .thenBy { it.bytes } // no adaptive bitrate here, so the lighter file is the safer start

    fun parse(j: JsonElement?): List<Episode> {
        val entries = j["download"].arr()
            .flatMap { if (it["quality"] != null) listOf(it) else it.arr() } // series are grouped by season
            .filterNot { it.tagged("3d") }
        val episodes = LinkedHashMap<Pair<Int, Int>?, MutableList<DownloadFile>>()
        for (e in entries) {
            val links = e["link"].arr()
            if (links.isEmpty()) {
                file(e, e, isSeries = false)?.let { episodes.getOrPut(null) { mutableListOf() } += it }
            } else {
                val season = e["season_int"].int() ?: e["season"].int() ?: 1
                for (l in links) {
                    // Usually "5"; double episodes may come as "5-6".
                    val number = l["episode"].str()?.let { Digits.find(it)?.value?.toIntOrNull() } ?: continue
                    file(e, l, isSeries = true)?.let { episodes.getOrPut(season to number) { mutableListOf() } += it }
                }
            }
        }
        return episodes.map { (key, files) ->
            Episode(
                fileId = ID_BASE + (key?.let { (s, n) -> s * 10_000L + n } ?: 0L),
                season = key?.first, episode = key?.second, episodeNumber = key?.second, name = null, token = null,
                introStartMs = null, introEndMs = null, recapStartMs = null, recapEndMs = null, creditsMs = null,
                sources = files.sortedWith(order).distinctBy { it.label }.map { Source(it.label, mapOf("default" to it.url)) },
                subtitles = emptyMap(),
                isDownload = true,
            )
        }.sortedWith(EpisodeOrder)
    }

    private fun file(info: JsonElement, link: JsonElement, isSeries: Boolean): DownloadFile? {
        val url = link.firstStr("dl", "ipdl")?.takeIf { it.startsWith("http") } ?: return null
        ServiceHosts.register(url)
        val quality = info["quality"].str().orEmpty()
        val height = height(quality, info["resolution"].str())
        val size = info["size"].str()
        val label = listOfNotNull(
            "${height}p",
            "x265".takeIf { info.tagged("x265") || quality.contains("x265", true) },
            "part ${info["part"].str()}".takeIf { info["part"].str() != null },
            size.takeIf { !isSeries }, // for series it isn't clear whether it's per episode
            info["encoder"].str(),
        ).joinToString(" · ")
        return DownloadFile(url, label, height, info.tagged("10bit"), bytes(size))
    }

    /** Tags are a list from the app API; the website's API has "x265 10bit" and flags instead. */
    private fun JsonElement.tagged(tag: String): Boolean =
        this["tags"].let { t -> t.arr().any { it.str().equals(tag, true) } || t.str()?.split(' ')?.any { it.equals(tag, true) } == true }

    /** "1080p" from the quality name, else from the frame size (DVDRips only have that). */
    private fun height(quality: String, resolution: String?): Int {
        Height.find(quality)?.let { return it.groupValues[1].toInt() }
        val (w, h) = resolution?.let { FrameSize.find(it) }?.destructured?.let { (w, h) -> w.toInt() to h.toInt() } ?: return 480
        return when {
            w > 1920 || h > 1080 -> 2160
            w > 1280 || h > 720 -> 1080
            w > 1024 || h > 576 -> 720
            else -> 480
        }
    }

    private fun bytes(size: String?): Double {
        val (n, unit) = size?.let { Size.find(it) }?.destructured ?: return Double.MAX_VALUE
        return (n.toDoubleOrNull() ?: return Double.MAX_VALUE) * if (unit.equals("GB", true)) 1024 else 1
    }

    private val Digits = Regex("""\d+""")
    private val Height = Regex("""(\d{3,4})p""")
    private val FrameSize = Regex("""(\d+)\s*[x×]\s*(\d+)""")
    private val Size = Regex("""(?i)([\d.]+)\s*(GB|MB)""")
}

private val EpisodeOrder = compareBy<Episode>({ it.season ?: 1 }, { it.number ?: 0 })

/** Adds the episodes that can only be downloaded so far; ones that also stream keep their stream. */
fun StreamInfo.withDownloads(downloads: List<Episode>): StreamInfo {
    val have = episodes.mapTo(HashSet()) { (it.season ?: 1) to it.number }
    val extra = downloads.filter { it.number != null && ((it.season ?: 1) to it.number) !in have }
    return if (extra.isEmpty()) this else copy(episodes = (episodes + extra).sortedWith(EpisodeOrder))
}
