/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/**
 * Reads one download as a series of bounded HTTP range requests.
 *
 * Many YouTube stream clients only serve audio in bounded ranges: a single open-ended request is cut off with HTTP
 * 403 after about 1 MiB. Playback already asks for small ranges, but a download is one long read, so songs that only
 * have such streams (most explicit tracks) failed to download. The resolver marks those requests with
 * [CHUNK_SIZE_HEADER]; this source strips the marker and fetches the file piece by piece, while the caller still sees
 * one continuous stream. Requests without the marker pass straight through.
 */
@UnstableApi
internal class RangeChunkingDataSource(
    private val upstream: HttpDataSource,
    private val onStreamRejected: (key: String?) -> Unit,
) : DataSource {

    private var chunkSize = 0L
    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var endPosition = C.LENGTH_UNSET.toLong() // exclusive, when known
    private var chunkRequested = 0L
    private var chunkRead = 0L
    private var upstreamOpen = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val requestedChunk = dataSpec.httpRequestHeaders[CHUNK_SIZE_HEADER]?.toLongOrNull() ?: 0L
        val knownTotal = dataSpec.httpRequestHeaders[TOTAL_LENGTH_HEADER]?.toLongOrNull() ?: 0L
        val headers = dataSpec.httpRequestHeaders - CHUNK_SIZE_HEADER - TOTAL_LENGTH_HEADER
        val spec = dataSpec.buildUpon().setHttpRequestHeaders(headers).build()
        if (requestedChunk <= 0L) {
            chunkSize = 0L
            upstreamOpen = true
            return wrap(spec) { upstream.open(spec) }
        }

        chunkSize = requestedChunk
        baseSpec = spec
        position = spec.position
        endPosition = when {
            spec.length != C.LENGTH_UNSET.toLong() -> spec.position + spec.length
            knownTotal > 0L -> knownTotal
            else -> C.LENGTH_UNSET.toLong()
        }
        openChunk()
        return if (endPosition != C.LENGTH_UNSET.toLong()) endPosition - spec.position else C.LENGTH_UNSET.toLong()
    }

    private fun openChunk() {
        val spec = baseSpec ?: return
        val length = if (endPosition != C.LENGTH_UNSET.toLong()) minOf(chunkSize, endPosition - position) else chunkSize
        val chunkSpec = spec.buildUpon().setPosition(position).setLength(length).build()
        wrap(spec) { upstream.open(chunkSpec) }
        upstreamOpen = true
        chunkRequested = length
        chunkRead = 0L
        if (endPosition == C.LENGTH_UNSET.toLong()) {
            // "Content-Range: bytes 0-1048575/3456789" tells the full size.
            upstream.responseHeaders.entries
                .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                ?.value?.firstOrNull()
                ?.substringAfterLast('/')
                ?.trim()
                ?.toLongOrNull()
                ?.let { endPosition = it }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (chunkSize <= 0L) return upstream.read(buffer, offset, length)
        while (true) {
            if (endPosition != C.LENGTH_UNSET.toLong() && position >= endPosition) return C.RESULT_END_OF_INPUT
            val read = wrap(baseSpec) { upstream.read(buffer, offset, length) }
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRead += read
                return read
            }
            // This range is used up. A short range means the file really ended.
            if (chunkRead < chunkRequested || chunkRead == 0L) return C.RESULT_END_OF_INPUT
            upstream.close()
            upstreamOpen = false
            try {
                openChunk()
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode == 416) return C.RESULT_END_OF_INPUT // asked past the end
                throw e
            }
        }
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        if (upstreamOpen) {
            upstreamOpen = false
            upstream.close()
        }
        baseSpec = null
    }

    private inline fun <T> wrap(spec: DataSpec?, block: () -> T): T =
        try {
            block()
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 || e.responseCode == 410) onStreamRejected(spec?.key)
            throw e
        }

    companion object {
        const val CHUNK_SIZE_HEADER = "X-Vivi-Range-Chunk"
        const val TOTAL_LENGTH_HEADER = "X-Vivi-Total-Length"

        // Requests stay below the ~1 MiB point where unbounded YouTube streams get cut off.
        const val DEFAULT_CHUNK_SIZE = 512L * 1024L
    }
}
