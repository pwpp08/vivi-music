/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.music.spotify.SpotifyCodeDetector

sealed interface ScannedCode {
    data class Qr(val text: String) : ScannedCode
    data class SpotifyBars(val mediaReference: Long) : ScannedCode
}

/** Reads QR codes and Spotify Codes from camera frames and pictures, on the device. */
object CodeReader {
    private const val MAX_IMAGE_SIDE = 1600

    fun read(image: ImageProxy): ScannedCode? {
        val (luma, width, height) = upright(image)
        return read(luma, width, height, thorough = false)
    }

    /** Screenshots are often large and the code small in them, or the other way round, so two sizes are tried. */
    fun read(context: Context, uri: Uri): ScannedCode? {
        var bitmap = load(context, uri)
        repeat(2) {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val luma = ByteArray(pixels.size) {
                val p = pixels[it]
                (((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8).toByte()
            }
            read(luma, width, height, thorough = true)?.let { return it }
            bitmap = Bitmap.createScaledBitmap(bitmap, maxOf(1, width / 2), maxOf(1, height / 2), true)
        }
        return null
    }

    private fun read(luma: ByteArray, width: Int, height: Int, thorough: Boolean): ScannedCode? =
        SpotifyCodeDetector.detect(luma, width, height)?.let { ScannedCode.SpotifyBars(it) }
            ?: readQr(luma, width, height, thorough)?.let { ScannedCode.Qr(it) }

    private fun readQr(luma: ByteArray, width: Int, height: Int, thorough: Boolean): String? {
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        val hints = if (thorough) mapOf(DecodeHintType.TRY_HARDER to true) else null
        for (candidate in if (thorough) listOf(source, source.invert()) else listOf(source)) {
            try {
                return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(candidate)), hints).text
            } catch (_: ReaderException) {
                // no QR code here
            }
        }
        return null
    }

    /** Brightness of the frame without row padding, turned the way the phone is held. */
    private fun upright(image: ImageProxy): Triple<ByteArray, Int, Int> {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val w = image.width
        val h = image.height
        val stride = plane.rowStride
        val raw = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val rotation = image.imageInfo.rotationDegrees
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val row = y * stride
            when (rotation) {
                90 -> for (x in 0 until w) out[x * h + (h - 1 - y)] = raw[row + x]
                180 -> for (x in 0 until w) out[(h - 1 - y) * w + (w - 1 - x)] = raw[row + x]
                270 -> for (x in 0 until w) out[(w - 1 - x) * h + y] = raw[row + x]
                else -> System.arraycopy(raw, row, out, y * w, w)
            }
        }
        return if (rotation == 90 || rotation == 270) Triple(out, h, w) else Triple(out, w, h)
    }

    private fun load(context: Context, uri: Uri): Bitmap {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = MAX_IMAGE_SIDE.toFloat() / maxOf(info.size.width, info.size.height)
                if (scale < 1) {
                    decoder.setTargetSize(
                        maxOf(1, (info.size.width * scale).toInt()),
                        maxOf(1, (info.size.height * scale).toInt()),
                    )
                }
            }
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
        }
        val scale = MAX_IMAGE_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)
        if (scale >= 1) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            maxOf(1, (bitmap.width * scale).toInt()),
            maxOf(1, (bitmap.height * scale).toInt()),
            true,
        )
    }
}
