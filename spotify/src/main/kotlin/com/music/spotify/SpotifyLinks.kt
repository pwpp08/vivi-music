package com.music.spotify

import com.music.spotify.models.SpotifySimpleArtist
import com.music.spotify.models.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Something on Spotify that a link, QR code or Spotify Code points to. */
data class SpotifyLink(val kind: Kind, val id: String) {
    enum class Kind { TRACK, ALBUM, ARTIST, PLAYLIST, EPISODE, SHOW }

    val url get() = "https://open.spotify.com/${kind.name.lowercase()}/$id"
}

/** Name, artists and length, as the public embed page shows them. */
data class SpotifyItem(val link: SpotifyLink, val name: String, val artists: List<String>, val durationMs: Int) {
    fun toTrack() = SpotifyTrack(
        id = link.id,
        name = name,
        artists = artists.map { SpotifySimpleArtist(name = it) },
        durationMs = durationMs,
    )
}

object SpotifyLinks {
    private const val KINDS = "track|album|artist|playlist|episode|show"
    private val webLink = Regex("""^https?://(?:open|play)\.spotify\.com/(?:intl-[\w-]+/)?(?:embed/)?(?:user/[^/]+/)?($KINDS)/([A-Za-z0-9]{22})(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
    private val uriLink = Regex("""^spotify:(?:user:[^:]+:)?($KINDS):([A-Za-z0-9]{22})(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
    private val linkInPage = Regex("""https://open\.spotify\.com/(?:intl-[\w-]+/)?(?:$KINDS)/[A-Za-z0-9]{22}""")
    private val embedData = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val shortHosts = setOf("spotify.link", "spotify.app.link", "spoti.fi")
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): SpotifyLink? {
        val trimmed = text.trim()
        val match = webLink.find(trimmed) ?: uriLink.find(trimmed) ?: return null
        return SpotifyLink(SpotifyLink.Kind.valueOf(match.groupValues[1].uppercase()), match.groupValues[2])
    }

    private fun isShortLink(text: String): Boolean =
        runCatching { URI(text.trim()).host?.lowercase() in shortHosts }.getOrDefault(false)

    /** Whether [resolve] has something to work with; needs no network. */
    fun isSpotify(text: String): Boolean = parse(text) != null || isShortLink(text)

    /** Like [parse], and also follows Spotify's short share links. */
    suspend fun resolve(text: String): Result<SpotifyLink> = withContext(Dispatchers.IO) {
        runCatching {
            parse(text)?.let { return@runCatching it }
            if (!isShortLink(text)) throw Spotify.SpotifyException(400, "Not a Spotify link")
            var url = text.trim().replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            repeat(5) {
                val response = get(url)
                val next = response.location?.let { URI(url).resolve(it).toString() }
                if (next == null) {
                    return@runCatching linkInPage.find(response.body)?.let { parse(it.value) }
                        ?: throw Spotify.SpotifyException(404, "Short link leads nowhere")
                }
                parse(next)?.let { return@runCatching it }
                if (!isShortLink(next)) throw Spotify.SpotifyException(404, "Short link does not lead to Spotify")
                url = next.replaceFirst("http://", "https://")
            }
            throw Spotify.SpotifyException(404, "Too many redirects")
        }
    }

    /** Asks Spotify what a scanned Spotify Code stands for. */
    suspend fun resolveCode(mediaReference: Long): Result<SpotifyLink> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://spclient.wg.spotify.com/scannable-id/id/$mediaReference?format=json"
            var response = get(url, Spotify.ensureToken())
            if (response.status == 401) {
                Spotify.accessToken = null
                response = get(url, Spotify.ensureToken())
            }
            if (response.status != 200) throw Spotify.SpotifyException(response.status, "Code lookup failed (${response.status})")
            parseCodeTarget(response.body) ?: throw Spotify.SpotifyException(404, "Code has no usable target")
        }
    }

    internal fun parseCodeTarget(body: String): SpotifyLink? =
        json.parseToJsonElement(body).jsonObject["target"]?.jsonPrimitive?.contentOrNull?.let(::parse)

    /** Details from the public embed page, which needs no account or token. */
    suspend fun item(link: SpotifyLink): Result<SpotifyItem> = withContext(Dispatchers.IO) {
        runCatching {
            val response = get("https://open.spotify.com/embed/${link.kind.name.lowercase()}/${link.id}")
            if (response.status != 200) throw Spotify.SpotifyException(response.status, "Embed page failed (${response.status})")
            parseEmbed(link, response.body) ?: throw Spotify.SpotifyException(404, "Not found on Spotify")
        }
    }

    internal fun parseEmbed(link: SpotifyLink, html: String): SpotifyItem? {
        val data = embedData.find(html)?.groupValues?.get(1) ?: return null
        var node: JsonObject = json.parseToJsonElement(data).jsonObject
        for (key in listOf("props", "pageProps", "state", "data", "entity")) node = node[key] as? JsonObject ?: return null
        val name = node["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val artists = node["artists"]?.takeIf { it is kotlinx.serialization.json.JsonArray }?.jsonArray
            ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
            ?: listOfNotNull(node["subtitle"]?.jsonPrimitive?.contentOrNull.takeIf { link.kind == SpotifyLink.Kind.ALBUM })
        return SpotifyItem(link, name, artists, node["duration"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    private class Response(val status: Int, val location: String?, val body: String)

    private fun get(url: String, token: String? = null): Response {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (token != null) {
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Accept", "application/json")
            }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            return Response(
                status = status,
                location = connection.getHeaderField("Location").takeIf { status in 300..399 },
                body = stream?.bufferedReader()?.use { it.readText() }.orEmpty(),
            )
        } finally {
            connection.disconnect()
        }
    }
}
