package com.seenama.tv.player

import android.util.LruCache
import com.seenama.tv.data.AppJson
import com.seenama.tv.data.await
import com.seenama.tv.data.arr
import com.seenama.tv.data.get
import com.seenama.tv.data.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * Finds German subtitles while a title plays; 30nama only has Persian and English.
 *
 * Files come from OpenSubtitles (through Stremio's key-less mirror, then OpenSubtitles' own
 * search), matched by IMDb id. They are made for many different releases, so each candidate is
 * compared with 30nama's own subtitle, which is in sync with the video: the best match wins
 * and its timing is corrected (see [SubtitleSync]).
 */
class GermanSubtitles(private val http: OkHttpClient) {
    private class Candidate(val name: String, val url: String)

    private val cache = LruCache<String, List<Cue>>(4)

    /**
     * [season]/[episode] are null for films. Returns null when there is no German subtitle;
     * throws [IOException] when no source could be reached.
     */
    suspend fun find(imdbId: String, season: Int?, episode: Int?, reference: List<Cue>?): List<Cue>? {
        val ref = reference?.takeIf { it.size >= MIN_CUES }
        val key = "$imdbId:$season:$episode:${ref?.size}:${ref?.first()?.startMs}"
        cache[key]?.let { return it }

        var failure: IOException? = null
        var best: SubtitleSync.Match? = null
        for (source in listOf(::stremio, ::openSubtitles)) {
            val match = try {
                bestOf(source(imdbId, season, episode), ref)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Subtitles", "German lookup failed: $e")
                failure = e as? IOException ?: IOException(e)
                null
            }
            if (match != null && match.score > (best?.score ?: -1f)) best = match
            if (best != null && (ref == null || best.score >= GOOD_SCORE)) break
        }
        if (best == null) { failure?.let { throw it }; return null }
        android.util.Log.i("Subtitles", "German: score ${best.score}, offset ${best.offsetMs} ms, speed ${best.speed}")
        return best.cues.also { cache.put(key, it) }
    }

    private suspend fun bestOf(candidates: List<Candidate>, ref: List<Cue>?): SubtitleSync.Match? = coroutineScope {
        val usable = candidates.filterNot { Unusable.containsMatchIn(it.name) }.distinctBy { it.url }.take(MAX_FILES)
        val matches = usable.map { c ->
            async(Dispatchers.IO) {
                val cues = try {
                    SubtitleParser.parse(decode(getBytes(c.url))).filterNot { Advert.containsMatchIn(it.text) }
                } catch (e: IOException) {
                    return@async null
                }
                // "Forced" files only translate signs and foreign dialogue.
                if (cues.size < maxOf(MIN_CUES, (ref?.size ?: 0) / 4)) return@async null
                withContext(Dispatchers.Default) {
                    if (ref == null) SubtitleSync.Match(cues, 0f, 0, 1.0) else SubtitleSync.match(cues, ref)
                }
            }
        }.awaitAll().filterNotNull()
        matches.maxByOrNull { it.score } // first one when there is nothing to compare with
    }

    private suspend fun stremio(imdbId: String, season: Int?, episode: Int?): List<Candidate> {
        val path = if (episode != null) "series/$imdbId:${season ?: 1}:$episode" else "movie/$imdbId"
        return getJson("https://opensubtitles-v3.strem.io/subtitles/$path.json")["subtitles"].arr().mapNotNull { s ->
            if (s["lang"].str() !in setOf("deu", "ger", "de")) return@mapNotNull null
            Candidate(s["subtitleFileName"].str().orEmpty(), s["url"].str() ?: return@mapNotNull null)
        }
    }

    private suspend fun openSubtitles(imdbId: String, season: Int?, episode: Int?): List<Candidate> {
        val id = imdbId.removePrefix("tt")
        // The API wants its parameters in alphabetical order.
        val path = if (episode != null) "episode-$episode/imdbid-$id/season-${season ?: 1}" else "imdbid-$id"
        return getJson("https://rest.opensubtitles.org/search/$path/sublanguageid-ger").arr()
            .filter { it["SubForeignPartsOnly"].str() != "1" && it["SubBad"].str() != "1" && it["SubSumCD"].str() == "1" }
            .sortedByDescending { it["SubDownloadsCnt"].str()?.toIntOrNull() ?: 0 }
            .mapNotNull { s -> Candidate(s["SubFileName"].str().orEmpty(), s["SubDownloadLink"].str() ?: return@mapNotNull null) }
    }

    private suspend fun getJson(url: String): JsonElement = AppJson.parseToJsonElement(getBytes(url).toString(Charsets.UTF_8))

    private suspend fun getBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body!!.bytes()
        }
    }

    /** OpenSubtitles serves .gz files; older German files are Windows-1252, not UTF-8. */
    private fun decode(raw: ByteArray): String {
        val gzip = raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
        val bytes = if (gzip) GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
        val utf8 = bytes.toString(Charsets.UTF_8)
        return if ('\uFFFD' in utf8) String(bytes, charset("windows-1252")) else utf8
    }

    private companion object {
        const val MIN_CUES = 40
        const val MAX_FILES = 8
        const val GOOD_SCORE = 0.6f
        /** Partial translations, and cinema recordings whose timing fits no real release. */
        val Unusable = Regex("""\b(forced|hdts|hdcam|camrip|telesync|cam)\b""", RegexOption.IGNORE_CASE)
        val Advert = Regex("""opensubtitles|osdb\.link|subtitles?\s+downloaded""", RegexOption.IGNORE_CASE)
    }
}
