/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.viewmodels

import android.app.Application
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.SongItem
import com.music.spotify.Spotify
import com.music.spotify.SpotifyItem
import com.music.spotify.SpotifyLink
import com.music.spotify.SpotifyLinks
import com.music.spotify.SpotifyMapper
import com.music.vivi.R
import com.music.vivi.scanner.CodeReader
import com.music.vivi.scanner.ScannedCode
import com.music.vivi.utils.reportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ScanState {
    data object Scanning : ScanState
    data object Working : ScanState
    data class Failed(@param:StringRes val message: Int, val detail: String = "") : ScanState
    data class PlaylistFound(val name: String, val url: String) : ScanState
    data class PlaySong(val song: SongItem) : ScanState

    /** Leave the scanner for this screen of the app. */
    data class Open(val route: String) : ScanState
}

class SpotifyScanViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Scanning)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    fun scanAgain() {
        _state.value = ScanState.Scanning
    }

    /** Called from the camera thread; frames that arrive once a code is found are ignored. */
    fun onCode(code: ScannedCode) {
        if (!_state.compareAndSet(ScanState.Scanning, ScanState.Working)) return
        work { open(code) }
    }

    fun onImage(uri: Uri) {
        _state.value = ScanState.Working
        work {
            val code = withContext(Dispatchers.Default) { CodeReader.read(getApplication(), uri) }
            if (code == null) ScanState.Failed(R.string.scan_nothing_in_image) else open(code)
        }
    }

    private fun work(block: suspend () -> ScanState) {
        viewModelScope.launch {
            _state.value = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportException(e)
                val reason = (e as? Spotify.SpotifyException)?.statusCode?.toString() ?: e.javaClass.simpleName
                ScanState.Failed(R.string.scan_lookup_failed, reason)
            }
        }
    }

    private suspend fun open(code: ScannedCode): ScanState {
        val link = when (code) {
            is ScannedCode.SpotifyBars -> SpotifyLinks.resolveCode(code.mediaReference).getOrThrow()
            is ScannedCode.Qr -> {
                if (!SpotifyLinks.isSpotify(code.text)) return ScanState.Failed(R.string.scan_not_spotify)
                SpotifyLinks.resolve(code.text).getOrThrow()
            }
        }
        if (link.kind == SpotifyLink.Kind.EPISODE || link.kind == SpotifyLink.Kind.SHOW) {
            return ScanState.Failed(R.string.scan_podcast_unsupported)
        }
        val item = SpotifyLinks.item(link).getOrThrow()
        val query = (item.artists.take(1) + item.name).joinToString(" ")
        return when (link.kind) {
            SpotifyLink.Kind.TRACK -> findSong(item)
            SpotifyLink.Kind.PLAYLIST -> ScanState.PlaylistFound(item.name, link.url)
            SpotifyLink.Kind.ALBUM -> best<AlbumItem>(item, query, YouTube.SearchFilter.FILTER_ALBUM) { album ->
                album.title to album.artists.orEmpty().joinToString(" ") { it.name }
            }?.let { ScanState.Open("album/${it.browseId}") } ?: search(query)
            else -> best<ArtistItem>(item, query, YouTube.SearchFilter.FILTER_ARTIST) { it.title to "" }
                ?.let { ScanState.Open("artist/${it.id}") } ?: search(query)
        }
    }

    private suspend fun findSong(item: SpotifyItem): ScanState {
        val track = item.toTrack()
        val query = SpotifyMapper.buildSearchQuery(track.copy(name = Spotify.cleanTrackSearchQuery(track.name)))
        for (filter in listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO)) {
            val (song, score) = YouTube.search(query, filter).getOrThrow().items
                .filterIsInstance<SongItem>()
                .map { candidate ->
                    candidate to SpotifyMapper.matchScore(
                        spotifyTitle = item.name,
                        spotifyArtist = item.artists.joinToString(" "),
                        spotifyDurationMs = item.durationMs,
                        candidateTitle = candidate.title,
                        candidateArtist = candidate.artists.joinToString(" ") { it.name },
                        candidateDurationSec = candidate.duration,
                    )
                }
                .maxByOrNull { it.second } ?: continue
            if (score >= MIN_SCORE) return ScanState.PlaySong(song)
        }
        // Better to show the results than to play some other song
        return search(query)
    }

    private suspend inline fun <reified T> best(
        item: SpotifyItem,
        query: String,
        filter: YouTube.SearchFilter,
        crossinline titleAndArtist: (T) -> Pair<String, String>,
    ): T? = YouTube.search(query, filter).getOrThrow().items.filterIsInstance<T>()
        .map { candidate ->
            val (title, artist) = titleAndArtist(candidate)
            candidate to SpotifyMapper.matchScore(item.name, item.artists.joinToString(" "), 0, title, artist, null)
        }
        .maxByOrNull { it.second }
        ?.takeIf { it.second >= MIN_SCORE }
        ?.first

    private fun search(query: String) = ScanState.Open("search/${Uri.encode(query)}")

    private companion object {
        const val MIN_SCORE = 0.6
    }
}
