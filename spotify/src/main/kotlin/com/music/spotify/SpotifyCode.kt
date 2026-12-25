package com.music.spotify

import kotlin.math.abs

/**
 * The bar format of Spotify Codes: 23 rounded bars, each with one of 8 heights.
 *
 * Bars 0 and 22 are always the lowest and bar 11 the highest, so they serve as the ruler. The other 20
 * bars are 3 bits each (Gray coded): a shuffled, punctured convolutional code over a 37-bit "media
 * reference" and its CRC-8. The reference is only an id; Spotify's server knows what it points to.
 *
 * Format notes: https://boonepeter.github.io/posts/spotify-codes-part-2
 */
object SpotifyCode {
    const val BARS = 23
    const val MIDDLE_BAR = 11
    const val MAX_LEVEL = 7

    private const val REFERENCE_BITS = 37
    private const val DATA_BITS = 45
    private const val CODED_BITS = 60
    private const val STATES = 64
    private const val MAX_SQUARED_ERROR = 1.9
    private const val POLY_A = 0b1101101
    private const val POLY_B = 0b1001111
    private val GRAY = intArrayOf(0, 1, 3, 2, 6, 7, 5, 4)

    /** Position in the coded stream of data bit i's two parity bits, or -1 where it was punctured. */
    private val slotA = IntArray(DATA_BITS) { -1 }
    private val slotB = IntArray(DATA_BITS) { -1 }

    init {
        var next = 0
        for (i in 0 until DATA_BITS) {
            if (i % 3 != 1) slotA[i] = next++
            if (i % 3 != 2) slotB[i] = next++
        }
    }

    /** The media reference for measured bar levels (0.0 to 7.0, need not be whole), or null if it is no valid code. */
    fun decode(levels: DoubleArray): Long? {
        if (levels.size != BARS) return null
        if (abs(levels[0]) > 1 || abs(levels[BARS - 1]) > 1 || abs(levels[MIDDLE_BAR] - MAX_LEVEL) > 1) return null

        // How much more a 1 costs than a 0 for every coded bit
        val cost = DoubleArray(CODED_BITS)
        var position = 0
        for (bar in 1 until BARS - 1) {
            if (bar == MIDDLE_BAR) continue
            for (bit in 2 downTo 0) {
                var zero = Double.MAX_VALUE
                var one = Double.MAX_VALUE
                for (level in 0..MAX_LEVEL) {
                    val d = (levels[bar] - level) * (levels[bar] - level)
                    if ((GRAY[level] shr bit) and 1 == 0) zero = minOf(zero, d) else one = minOf(one, d)
                }
                cost[(position++ * 7) % CODED_BITS] = one - zero
            }
        }

        val data = viterbi(cost)
        val reference = data and ((1L shl REFERENCE_BITS) - 1)
        if ((data ushr REFERENCE_BITS).toInt() != checksum(reference)) return null

        // The CRC alone lets 1 in 256 random patterns through; the bars must also fit what the code should look like
        val expected = encode(reference)
        val error = (0 until BARS).sumOf { (levels[it] - expected[it]) * (levels[it] - expected[it]) }
        return reference.takeIf { error < MAX_SQUARED_ERROR }
    }

    /** Bar levels of a media reference. */
    fun encode(reference: Long): IntArray {
        val data = reference or (checksum(reference).toLong() shl REFERENCE_BITS)
        val coded = IntArray(CODED_BITS)
        var register = 0
        for (i in DATA_BITS - 6 until DATA_BITS) register = (register shl 1) or ((data ushr i) and 1).toInt()
        for (i in 0 until DATA_BITS) {
            register = ((register shl 1) or ((data ushr i) and 1).toInt()) and 0x7F
            if (slotA[i] >= 0) coded[slotA[i]] = parity(register and POLY_A)
            if (slotB[i] >= 0) coded[slotB[i]] = parity(register and POLY_B)
        }
        val levels = IntArray(BARS)
        levels[MIDDLE_BAR] = MAX_LEVEL
        var position = 0
        for (bar in 1 until BARS - 1) {
            if (bar == MIDDLE_BAR) continue
            var symbol = 0
            repeat(3) { symbol = (symbol shl 1) or coded[(position++ * 7) % CODED_BITS] }
            levels[bar] = GRAY.indexOf(symbol)
        }
        return levels
    }

    /** Tail-biting: the encoder ends in the state it started in, so every start state is tried. */
    private fun viterbi(cost: DoubleArray): Long {
        var bestCost = Double.MAX_VALUE
        var best = 0L
        for (start in 0 until STATES) {
            var costs = DoubleArray(STATES) { Double.POSITIVE_INFINITY }
            var paths = LongArray(STATES)
            costs[start] = 0.0
            for (i in 0 until DATA_BITS) {
                val nextCosts = DoubleArray(STATES) { Double.POSITIVE_INFINITY }
                val nextPaths = LongArray(STATES)
                for (state in 0 until STATES) {
                    if (costs[state] == Double.POSITIVE_INFINITY) continue
                    for (bit in 0..1) {
                        val register = (state shl 1) or bit
                        var c = costs[state]
                        if (slotA[i] >= 0 && parity(register and POLY_A) == 1) c += cost[slotA[i]]
                        if (slotB[i] >= 0 && parity(register and POLY_B) == 1) c += cost[slotB[i]]
                        val to = register and (STATES - 1)
                        if (c < nextCosts[to]) {
                            nextCosts[to] = c
                            nextPaths[to] = paths[state] or (bit.toLong() shl i)
                        }
                    }
                }
                costs = nextCosts
                paths = nextPaths
            }
            if (costs[start] < bestCost) {
                bestCost = costs[start]
                best = paths[start]
            }
        }
        return best
    }

    private fun parity(value: Int) = Integer.bitCount(value) and 1

    /** CRC-8 (x^8 + x^2 + x + 1) over the little-endian bytes, sent inverted with its lowest bit first. */
    private fun checksum(reference: Long): Int {
        var crc = 0
        for (i in 0 until 5) {
            crc = crc xor ((reference ushr (8 * i)) and 0xFF).toInt()
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else crc shl 1 }
        }
        return crc xor 0xFF
    }
}
