package com.music.spotify

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class SpotifyCodeTest {
    /** Published codes with the reference Spotify's own app looks up for them. */
    private val known = mapOf(
        57639171874L to intArrayOf(0, 5, 7, 4, 1, 4, 6, 6, 0, 2, 4, 7, 3, 4, 6, 7, 5, 5, 6, 0, 5, 0, 0),
        26560102031L to intArrayOf(0, 6, 6, 0, 7, 6, 0, 2, 2, 3, 1, 7, 0, 7, 6, 4, 6, 1, 4, 7, 4, 1, 0),
        67775490487L to intArrayOf(0, 2, 6, 7, 1, 7, 0, 0, 0, 0, 4, 7, 1, 7, 3, 4, 2, 7, 5, 6, 5, 6, 0),
    )

    private fun levels(bars: IntArray) = DoubleArray(bars.size) { bars[it].toDouble() }

    @Test
    fun knownCodes() = known.forEach { (reference, bars) ->
        assertArrayEquals(bars, SpotifyCode.encode(reference))
        assertEquals(reference, SpotifyCode.decode(levels(bars)))
    }

    @Test
    fun oneMisreadBarIsCorrected() = known.forEach { (reference, bars) ->
        for (i in 1..21) if (i != 11) {
            val measured = levels(bars)
            measured[i] += if (bars[i] < 7) 0.7 else -0.7
            assertEquals("bar $i", reference, SpotifyCode.decode(measured))
        }
    }

    @Test
    fun randomBarsAreRejected() {
        val random = Random(1)
        val hits = (1..3000).count {
            SpotifyCode.decode(DoubleArray(23) { i -> if (i == 0 || i == 22) 0.0 else if (i == 11) 7.0 else random.nextInt(8).toDouble() }) != null
        }
        assertEquals(0, hits)
    }

    /** Draws a code the way Spotify does (400 x 100 units), rotated and with sensor noise. */
    private fun draw(bars: IntArray, w: Int, h: Int, scale: Double, degrees: Double, bar: Int, back: Int, noise: Double, keystone: Double = 0.0): ByteArray {
        val random = Random(7)
        val c = cos(Math.toRadians(degrees))
        val s = sin(Math.toRadians(degrees))
        return ByteArray(w * h) { p ->
            var ink = 0
            for (sub in 0 until 4) {
                val dx = p % w + 0.25 + 0.5 * (sub % 2) - w / 2.0
                val dy = p / w + 0.25 + 0.5 * (sub / 2) - h / 2.0
                val rx = (dx * c + dy * s) / scale
                val depth = 1 / (1 - keystone * rx / 200)
                val x = rx * depth + 200
                val y = (-dx * s + dy * c) / scale * depth
                val i = ((x - 100) / 12.4224).toInt()
                val inBar = x >= 100 && i in 0..22 && run {
                    val half = 5.5 + 3.5 * bars[i]
                    hypot(x - (100 + i * 12.4224 + 3.355), maxOf(0.0, abs(y) - (half - 3.355))) <= 3.355
                }
                if (inBar || hypot(x - 50, y) <= 30) ink++
            }
            val shade = back + (bar - back) * ink / 4.0 + random.nextGaussian() * noise + 20.0 * (p % w) / w
            shade.toInt().coerceIn(0, 255).toByte()
        }
    }

    @Test
    fun readsPictures() {
        for ((reference, bars) in known) for (degrees in listOf(0.0, 4.0, -9.0, 15.0, 180.0)) for (scale in listOf(1.0, 1.7)) {
            val light = draw(bars, 720, 480, scale, degrees, 230, 40, 6.0)
            assertEquals("light $degrees $scale", reference, SpotifyCodeDetector.detect(light, 720, 480))
            val dark = draw(bars, 720, 480, scale, degrees, 20, 150, 6.0)
            assertEquals("dark $degrees $scale", reference, SpotifyCodeDetector.detect(dark, 720, 480))
        }
    }

    @Test
    fun readsPicturesTakenFromTheSide() = known.forEach { (reference, bars) ->
        for (keystone in listOf(-0.15, 0.15)) {
            assertEquals(reference, SpotifyCodeDetector.detect(draw(bars, 720, 480, 1.6, 3.0, 230, 40, 4.0, keystone), 720, 480))
        }
    }

    @Test
    fun noiseIsNotACode() {
        val random = Random(3)
        assertNull(SpotifyCodeDetector.detect(ByteArray(720 * 1280) { random.nextInt(256).toByte() }, 720, 1280))
        assertNull(SpotifyCodeDetector.detect(ByteArray(720 * 1280) { if (it % 720 / 9 % 2 == 0) 0 else -1 }, 720, 1280))
    }
}
