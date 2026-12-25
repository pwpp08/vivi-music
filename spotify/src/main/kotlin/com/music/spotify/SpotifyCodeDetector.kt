package com.music.spotify

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Finds a Spotify Code (the row of bars) in a greyscale picture, light on dark or dark on light. */
object SpotifyCodeDetector {
    /** Pixel must differ from its surroundings by this much to belong to a bar. */
    private const val CONTRAST = 12
    private const val MAX_BLOBS = 600

    private class Blob(val left: Int, val top: Int, val right: Int, val bottom: Int, val label: Int) {
        val x = (left + right) / 2.0
        val y = (top + bottom) / 2.0
        val width = right - left + 1
        val height = bottom - top + 1
    }

    /**
     * @param luma one byte per pixel, row by row without padding
     * @return the media reference, or null when there is no readable code
     */
    fun detect(luma: ByteArray, width: Int, height: Int): Long? {
        if (width < 100 || height < 20 || luma.size < width * height) return null
        val sums = integral(luma, width, height)
        val mask = ByteArray(width * height)
        threshold(luma, sums, width, height, mask)
        val labels = IntArray(width * height)
        for (polarity in 1..2) {
            val blobs = blobs(mask, polarity.toByte(), width, height, labels)
            if (blobs.size < SpotifyCode.BARS) continue
            read(blobs, labels, width)?.let { return it }
        }
        return null
    }

    private fun integral(luma: ByteArray, w: Int, h: Int): IntArray {
        val sums = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0
            val above = y * (w + 1)
            val here = above + w + 1
            for (x in 0 until w) {
                row += luma[y * w + x].toInt() and 0xFF
                sums[here + x + 1] = sums[above + x + 1] + row
            }
        }
        return sums
    }

    /** 1 = brighter than its surroundings, 2 = darker, 0 = neither. */
    private fun threshold(luma: ByteArray, sums: IntArray, w: Int, h: Int, mask: ByteArray) {
        val radius = maxOf(8, w / 16)
        val stride = w + 1
        for (y in 0 until h) {
            val top = maxOf(0, y - radius) * stride
            val bottom = minOf(h, y + radius + 1) * stride
            val rows = (bottom - top) / stride
            for (x in 0 until w) {
                val left = maxOf(0, x - radius)
                val right = minOf(w, x + radius + 1)
                val area = rows * (right - left)
                val sum = sums[bottom + right] - sums[bottom + left] - sums[top + right] + sums[top + left]
                val difference = (luma[y * w + x].toInt() and 0xFF) * area - sum
                mask[y * w + x] = when {
                    difference > CONTRAST * area -> 1
                    difference < -CONTRAST * area -> 2
                    else -> 0
                }
            }
        }
    }

    /** Connected areas shaped like a bar: narrow, and at most a little wider than tall when tilted. */
    private fun blobs(mask: ByteArray, wanted: Byte, w: Int, h: Int, labels: IntArray): List<Blob> {
        labels.fill(0)
        val stack = IntArray(w * h)
        val found = ArrayList<Blob>()
        var label = 0
        val maxWidth = w / 12
        for (start in 0 until w * h) {
            if (mask[start] != wanted || labels[start] != 0) continue
            label++
            var size = 1
            stack[0] = start
            labels[start] = label
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            var area = 0
            while (size > 0) {
                val p = stack[--size]
                val x = p % w
                val y = p / w
                area++
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
                if (x > 0 && mask[p - 1] == wanted && labels[p - 1] == 0) { labels[p - 1] = label; stack[size++] = p - 1 }
                if (x < w - 1 && mask[p + 1] == wanted && labels[p + 1] == 0) { labels[p + 1] = label; stack[size++] = p + 1 }
                if (y > 0 && mask[p - w] == wanted && labels[p - w] == 0) { labels[p - w] = label; stack[size++] = p - w }
                if (y < h - 1 && mask[p + w] == wanted && labels[p + w] == 0) { labels[p + w] = label; stack[size++] = p + w }
            }
            val blob = Blob(left, top, right, bottom, label)
            if (area >= 10 && blob.width in 2..maxWidth && blob.height >= blob.width * 0.8) found += blob
        }
        // A busy background gives thousands of specks; bars are among the biggest of them
        val kept = if (found.size > MAX_BLOBS) found.sortedByDescending { it.height * it.width }.take(MAX_BLOBS) else found
        return kept.sortedBy { it.x }
    }

    private fun read(blobs: List<Blob>, labels: IntArray, w: Int): Long? {
        val chain = arrayOfNulls<Blob>(SpotifyCode.BARS)
        for (i in blobs.indices) {
            val first = blobs[i]
            for (j in i + 1 until blobs.size) {
                val second = blobs[j]
                val dx = second.x - first.x
                if (dx > first.width * 4 + 4) break
                val dy = second.y - first.y
                if (dx < first.width * 1.1 || abs(dy) > dx * 0.5) continue
                chain[0] = first
                chain[1] = second
                if (!follow(blobs, j, chain, dx, dy)) continue
                @Suppress("UNCHECKED_CAST")
                val levels = levels(chain as Array<Blob>, labels, w) ?: continue
                SpotifyCode.decode(levels)?.let { return it }
                levels.reverse() // held upside down
                SpotifyCode.decode(levels)?.let { return it }
            }
        }
        return null
    }

    /** Fills the chain with evenly spaced bars on one line, starting from its first two. */
    private fun follow(blobs: List<Blob>, from: Int, chain: Array<Blob?>, dx: Double, dy: Double): Boolean {
        var stepX = dx
        var stepY = dy
        var index = from
        for (bar in 2 until SpotifyCode.BARS) {
            val last = chain[bar - 1]!!
            val x = last.x + stepX
            val y = last.y + stepY
            var best = -1
            var bestDistance = stepX * 0.35
            var k = index + 1
            while (k < blobs.size && blobs[k].x <= x + bestDistance) {
                val distance = hypot(blobs[k].x - x, blobs[k].y - y)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = k
                }
                k++
            }
            if (best < 0) return false
            index = best
            chain[bar] = blobs[best]
            // Average over a few bars, so that one off-centre bar does not bend the line
            val back = maxOf(0, bar - 5)
            stepX = (blobs[best].x - chain[back]!!.x) / (bar - back)
            stepY = (blobs[best].y - chain[back]!!.y) / (bar - back)
        }
        return true
    }

    private fun levels(bars: Array<Blob>, labels: IntArray, w: Int): DoubleArray? {
        val last = SpotifyCode.BARS - 1
        val length = hypot(bars[last].x - bars[0].x, bars[last].y - bars[0].y)
        val ux = (bars[last].x - bars[0].x) / length
        val uy = (bars[last].y - bars[0].y) / length

        // Seen from the side, bars further away are shorter by some factor and closer together by its square
        val half = SpotifyCode.MIDDLE_BAR
        val leftPitch = hypot(bars[half].x - bars[0].x, bars[half].y - bars[0].y) / half
        val rightPitch = hypot(bars[last].x - bars[half].x, bars[last].y - bars[half].y) / half
        val slope = (rightPitch - leftPitch) / half

        val sizes = DoubleArray(SpotifyCode.BARS) { i ->
            val pitch = leftPitch + slope * (i - half / 2.0)
            if (pitch <= 0) return null
            extent(bars[i], labels, w, ux, uy) / sqrt(pitch)
        }
        val low = (sizes[0] + sizes[last]) / 2
        val high = sizes[half]
        if (high < low * 2.5) return null
        return DoubleArray(SpotifyCode.BARS) { SpotifyCode.MAX_LEVEL * (sizes[it] - low) / (high - low) }
    }

    /** Length of a bar measured across the row, which is not its bounding box when the row is tilted. */
    private fun extent(bar: Blob, labels: IntArray, w: Int, ux: Double, uy: Double): Double {
        var min = Double.MAX_VALUE
        var max = -Double.MAX_VALUE
        for (y in bar.top..bar.bottom) {
            for (x in bar.left..bar.right) {
                if (labels[y * w + x] != bar.label) continue
                val d = y * ux - x * uy
                if (d < min) min = d
                if (d > max) max = d
            }
        }
        return max - min + 1
    }
}
