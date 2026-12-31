package io.github.grapedjuice.ytmrs.player

import android.content.Context
import android.util.Base64
import io.github.grapedjuice.ytmrs.innertube.Resolved
import io.github.grapedjuice.ytmrs.innertube.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESKeySpec
import kotlin.math.abs

/**
 * Built-in JioSaavn audio provider registered in front of YouTube Music on [YtmServices.audio].
 * Supports:
 * - Primary search via `search.getResults` (up to `AAC 320 kbps`)
 * - Toggleable fallback via `autocomplete.get` -> `content.getAlbumDetails`
 * - Strict title/variant/artist/duration matching so wrong versions are never played
 * - Automatic fallback to YouTube Music whenever JioSaavn misses or fails
 */
class JioSaavnProvider(
    context: Context,
    baseHttp: OkHttpClient,
) {

    internal val provider: AudioProvider = object : AudioProvider {
        override val id: String = ID
        override fun mayHave(track: Track): Boolean = this@JioSaavnProvider.mayHave(track)
        override suspend fun find(request: AudioRequest): Resolved.External? = this@JioSaavnProvider.find(request)
        override fun failed(track: Track, audio: Resolved.External, error: Throwable) = this@JioSaavnProvider.failed(track, audio, error)
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled

    private val _albumFallback = MutableStateFlow(prefs.getBoolean(KEY_ALBUM_FALLBACK, true))
    val albumFallback: StateFlow<Boolean> = _albumFallback

    private val http: OkHttpClient = baseHttp.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .build()

    private val resolvedCache = ConcurrentHashMap<String, Resolved.External>()
    private val missCache = ConcurrentHashMap<String, Long>()

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
        if (!value) resolvedCache.clear()
        DevLog.add("JioSaavn", "Primary source ${if (value) "enabled" else "disabled"}")
    }

    fun setAlbumFallback(value: Boolean) {
        prefs.edit().putBoolean(KEY_ALBUM_FALLBACK, value).apply()
        _albumFallback.value = value
        if (value) missCache.clear()
        DevLog.add("JioSaavn", "Album fallback ${if (value) "enabled" else "disabled"}")
    }

    internal fun mayHave(track: Track): Boolean {
        if (!_enabled.value) return false
        if (track.uploaded || track.musicVideo) return false
        val missAt = missCache[track.id]
        if (missAt != null && System.currentTimeMillis() - missAt < MISS_TTL_MS) return false
        return track.title.isNotBlank()
    }

    internal suspend fun find(request: AudioRequest): Resolved.External? {
        if (!_enabled.value || request.track.uploaded || request.track.musicVideo) return null
        val track = request.track
        val now = System.currentTimeMillis()
        val cacheKey = "${track.id}|${request.quality.name}"
        resolvedCache[cacheKey]?.takeIf { !it.expired(now) }?.let { return it }

        val missAt = missCache[track.id]
        if (missAt != null && now - missAt < MISS_TTL_MS) return null

        val match = withContext(Dispatchers.IO) { resolveTrack(track) } ?: run {
            missCache[track.id] = System.currentTimeMillis()
            DevLog.add("JioSaavn", "miss id=${track.id} title='${track.title}'")
            return null
        }

        val rawUrl = decryptMediaUrl(match.encryptedUrl) ?: return null
        val targetBitrate = when (request.quality) {
            Quality.High -> if (match.has320) 320 else 160
            Quality.Standard -> 160
            Quality.Saver -> 96
        }
        val finalUrl = applyBitrate(rawUrl, targetBitrate)
        val ext = Resolved.External(
            provider = ID,
            key = "js_${match.id}_$targetBitrate",
            url = finalUrl,
            kind = Resolved.External.Kind.File,
            headers = mapOf(
                "User-Agent" to USER_AGENT,
                "Referer" to "https://www.jiosaavn.com/",
            ),
            codec = "mp4a.40.2",
            container = "mp4",
            bitrate = targetBitrate,
            expiresAt = now + URL_TTL_MS,
        )
        resolvedCache[cacheKey] = ext
        DevLog.add("JioSaavn", "hit id=${track.id} js=${match.id} q=${request.quality.name} bitrate=${targetBitrate}k via=${match.via}")
        return ext
    }

    internal fun failed(track: Track, audio: Resolved.External, error: Throwable) {
        resolvedCache.keys.filter { it.startsWith("${track.id}|") }.forEach { resolvedCache.remove(it) }
        missCache[track.id] = System.currentTimeMillis()
        DevLog.add("JioSaavn", "failed id=${track.id} err=${error.javaClass.simpleName}")
    }

    private fun resolveTrack(track: Track): Candidate? {
        val cleanTitle = cleanTitle(track.title)
        if (cleanTitle.isBlank()) return null
        val primaryArtist = track.artistLine
            .replace(" - Topic", "", ignoreCase = true)
            .split(',', '&', ';', '/')
            .firstOrNull()
            ?.trim()
            .orEmpty()
        val query = listOf(cleanTitle, primaryArtist).filter { it.isNotBlank() }.joinToString(" ")
        val encoded = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrNull() ?: return null

        val searchBody = fetchJson(SEARCH_URL + encoded)
        if (searchBody != null) {
            val arr = runCatching { JSONObject(searchBody).optJSONArray("results") }.getOrNull()
            if (arr != null && arr.length() > 0) {
                pickBest(arr, track, via = "search")?.let { return it }
            }
        }

        if (!_albumFallback.value) return null
        return resolveViaAlbums(cleanTitle, encoded, track)
    }

    private fun resolveViaAlbums(cleanTitle: String, encodedQuery: String, track: Track): Candidate? {
        val titleEncoded = runCatching { URLEncoder.encode(cleanTitle, "UTF-8") }.getOrNull()
        val queries = listOfNotNull(titleEncoded, encodedQuery).distinct()
        val albumIds = LinkedHashSet<String>()
        for (q in queries) {
            if (albumIds.size >= 3) break
            val body = fetchJson(AUTOCOMPLETE_URL + q) ?: continue
            val root = runCatching { JSONObject(body) }.getOrNull() ?: continue
            val top = root.optJSONObject("topquery")?.optJSONArray("data")
            if (top != null) {
                for (i in 0 until top.length()) {
                    val obj = top.optJSONObject(i) ?: continue
                    if (obj.optString("type") == "album") {
                        obj.optString("id").takeIf { it.isNotBlank() }?.let { albumIds += it }
                    }
                }
            }
            val albums = root.optJSONObject("albums")?.optJSONArray("data")
            if (albums != null) {
                for (i in 0 until albums.length()) {
                    if (albumIds.size >= 3) break
                    albums.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let { albumIds += it }
                }
            }
            if (albumIds.isNotEmpty()) break
        }
        if (albumIds.isEmpty()) return null

        val combined = JSONArray()
        for (albumId in albumIds) {
            val body = fetchJson(ALBUM_DETAILS_URL + albumId) ?: continue
            val list = runCatching { JSONObject(body).optJSONArray("list") }.getOrNull() ?: continue
            for (i in 0 until list.length()) {
                list.optJSONObject(i)?.let { combined.put(it) }
            }
        }
        if (combined.length() == 0) return null
        return pickBest(combined, track, via = "album")
    }

    private fun fetchJson(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Referer", "https://www.jiosaavn.com/")
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body.string() else null
            }
        }.getOrNull()
    }

    private data class Candidate(
        val id: String,
        val encryptedUrl: String,
        val has320: Boolean,
        val via: String,
    )

    private fun pickBest(results: JSONArray, track: Track, via: String): Candidate? {
        val wantedTitleNorm = normalize(cleanTitle(track.title))
        if (wantedTitleNorm.isBlank()) return null
        val wantedTitleTokens = wantedTitleNorm.split(' ').filter { it.length >= 2 }.toSet()
        val wantedArtistTokens = normalize(track.artistLine.replace(" - Topic", "", ignoreCase = true))
            .split(' ').filter { it.length >= 2 }.toSet()
        val wantedVariants = wantedTitleTokens.intersect(VARIANT_TOKENS)
        val wantedDur = track.duration ?: 0

        var best: Candidate? = null
        var bestScore = -1.0

        for (i in 0 until results.length()) {
            val obj = results.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val candTitle = decodeHtml(obj.optString("title"))
            val more = obj.optJSONObject("more_info") ?: continue
            val enc = more.optString("encrypted_media_url").takeIf { it.isNotBlank() } ?: continue
            val dur = more.optString("duration").toIntOrNull() ?: more.optInt("duration", 0)
            val has320 = more.optString("320kbps").equals("true", ignoreCase = true)
            val candArtists = extractArtists(more, obj)

            val candTitleNorm = normalize(cleanTitle(candTitle))
            val candTitleTokens = candTitleNorm.split(' ').filter { it.length >= 2 }.toSet()
            if (candTitleTokens.intersect(VARIANT_TOKENS) != wantedVariants) continue

            val titleOverlap = if (wantedTitleTokens.isEmpty()) 0.0 else {
                wantedTitleTokens.intersect(candTitleTokens).size.toDouble() / wantedTitleTokens.size.toDouble()
            }
            val exactTitle = candTitleNorm == wantedTitleNorm
            if (!exactTitle && titleOverlap < 0.70) continue

            val candArtistTokens = normalize(candArtists).split(' ').filter { it.length >= 2 }.toSet()
            val artistOverlap = if (wantedArtistTokens.isEmpty()) 0.5 else {
                val common = wantedArtistTokens.intersect(candArtistTokens).size
                if (common == 0) 0.0 else common.toDouble() / minOf(wantedArtistTokens.size, 2).toDouble()
            }
            val maxDurDiff = if (exactTitle && artistOverlap >= 0.5) 22 else 10
            if (wantedDur > 0 && dur > 0 && abs(dur - wantedDur) > maxDurDiff) continue
            if (wantedArtistTokens.isNotEmpty() && artistOverlap == 0.0 && !(exactTitle && wantedDur > 0 && abs(dur - wantedDur) <= 4)) continue

            val durScore = if (wantedDur > 0 && dur > 0) (1.0 - (abs(dur - wantedDur) / maxDurDiff.toDouble())).coerceIn(0.0, 1.0) else 0.5
            val score = (if (exactTitle) 0.5 else 0.35 * titleOverlap) + (0.35 * artistOverlap.coerceAtMost(1.0)) + (0.15 * durScore) + (if (has320) 0.05 else 0.0)
            if (score > bestScore) {
                bestScore = score
                best = Candidate(id = id, encryptedUrl = enc, has320 = has320, via = via)
            }
        }
        return best
    }

    private fun extractArtists(more: JSONObject, obj: JSONObject): String {
        val primary = more.optJSONObject("artistMap")?.optJSONArray("primary_artists")
        if (primary != null && primary.length() > 0) {
            val names = (0 until primary.length()).mapNotNull { primary.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
            if (names.isNotEmpty()) return names.joinToString(", ")
        }
        return decodeHtml(obj.optString("subtitle"))
    }

    private fun cleanTitle(raw: String): String =
        raw.replace(NOISE_REGEX, " ").replace(SPACE_REGEX, " ").trim()

    private fun normalize(raw: String): String =
        Normalizer.normalize(decodeHtml(raw).lowercase(), Normalizer.Form.NFD)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(SPACE_REGEX, " ")
            .trim()

    private fun decodeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&apos;", "'")

    private fun decryptMediaUrl(encryptedBase64: String): String? = runCatching {
        val bytes = Base64.decode(encryptedBase64.trim(), Base64.DEFAULT)
        val keySpec = DESKeySpec(DES_KEY.toByteArray(Charsets.UTF_8))
        val secretKey = SecretKeyFactory.getInstance("DES").generateSecret(keySpec)
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey)
        val decrypted = String(cipher.doFinal(bytes), Charsets.UTF_8).trim()
        decrypted.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?.replaceFirst("http://", "https://")
    }.getOrNull()

    private fun applyBitrate(url: String, kbps: Int): String =
        url.replace(BITRATE_REGEX, "_${kbps}.")

    companion object {
        const val ID = "jiosaavn"
        private const val PREFS_NAME = "jiosaavn_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ALBUM_FALLBACK = "album_fallback"
        private const val SEARCH_URL =
            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&n=6&q="
        private const val AUTOCOMPLETE_URL =
            "https://www.jiosaavn.com/api.php?__call=autocomplete.get&_format=json&_marker=0&api_version=4&ctx=web6dot0&query="
        private const val ALBUM_DETAILS_URL =
            "https://www.jiosaavn.com/api.php?__call=content.getAlbumDetails&_format=json&_marker=0&api_version=4&ctx=web6dot0&albumid="
        private const val DES_KEY = "38346591"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val URL_TTL_MS = 6L * 60L * 60L * 1000L
        private const val MISS_TTL_MS = 10L * 60L * 1000L

        private val VARIANT_TOKENS = setOf("remix", "slowed", "reverb", "lofi", "karaoke", "instrumental", "live", "cover", "acoustic", "mashup", "8d")
        private val NOISE_REGEX = Regex("""\s*[\(\[](?:from\s+[^\)\]]+|official\s+(?:music\s+)?video|lyric(?:s|\s+video)?|audio|hd|4k|full\s+song)[\)\]]""", RegexOption.IGNORE_CASE)
        private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\p{M}\s]+""")
        private val SPACE_REGEX = Regex("""\s+""")
        private val BITRATE_REGEX = Regex("""_(?:96|160|320)\.""")
    }
}
