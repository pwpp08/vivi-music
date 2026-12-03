/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.playback

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.MediaController
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.media3.session.legacy.MediaSessionCompat
import androidx.media3.session.legacy.VolumeProviderCompat
import timber.log.Timber

/**
 * Track skipping with a held volume key while the screen is off.
 *
 * With the screen off, Android hands volume keys to neither the app nor its accessibility service: the system sends
 * them to the playing media session's volume handler, or straight to the audio volume. It sends no key repeats then,
 * only one "adjust" call when the key goes down and one "adjust by zero" call when it comes back up. Media3's own
 * volume handler drops that second call, so it can't tell a held key from a tap. While the screen is off this class
 * puts its own volume handler on the session:
 *
 * - key down: the volume changes right away, as usual;
 * - still held after [LONG_PRESS_MS]: that volume step is undone and the track skips (up = next, down = previous);
 * - a release shorter than [RELEASE_GRACE_MS] followed by the same key again is contact bounce (pressing through
 *   fabric) and counts as one continuous hold.
 *
 * The audio keeps playing on the phone the whole time; only the volume key routing changes.
 */
@SuppressLint("RestrictedApi")
class PocketVolumeKeys(
    private val context: Context,
    private val sessionCompat: () -> MediaSessionCompat?,
    private val onSkipNext: () -> Unit,
    private val onSkipPrevious: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Until the system has once been seen sending the release call, a hold can't be measured, so no press may skip
    // (otherwise every press would skip on a phone that never sends it).
    private var releaseSeen = prefs.getBoolean(KEY_RELEASE_SEEN, false)

    private var provider: VolumeProviderCompat? = null

    var active = false
        private set

    fun setActive(enabled: Boolean) {
        if (enabled == active) {
            if (enabled) ensureApplied()
            return
        }
        val session = sessionCompat() ?: return
        resetPress()
        if (enabled) {
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val newProvider = object : VolumeProviderCompat(
                VOLUME_CONTROL_ABSOLUTE,
                maxVolume,
                audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
            ) {
                override fun onAdjustVolume(direction: Int) {
                    handler.post { onAdjust(direction) }
                }

                override fun onSetVolumeTo(volume: Int) {
                    handler.post {
                        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume.coerceIn(0, maxVolume), 0) }
                        syncVolume()
                    }
                }
            }
            provider = newProvider
            active = runCatching { session.setPlaybackToRemote(newProvider) }
                .onFailure { Timber.tag(TAG).w(it, "Could not take over volume keys") }
                .isSuccess
        } else {
            active = false
            provider = null
            runCatching { session.setPlaybackToLocal(AudioManager.STREAM_MUSIC) }
        }
        Timber.tag(TAG).d("Pocket volume keys active=$active (release seen: $releaseSeen)")
    }

    /** Media3 resets the session to local playback when the player or its audio settings change; take it back. */
    fun ensureApplied() {
        if (!active) return
        val session = sessionCompat() ?: return
        val currentProvider = provider ?: return
        val platform = session.mediaSession as? MediaSession ?: return
        val type = runCatching { platform.controller.playbackInfo.playbackType }.getOrNull()
        if (type != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            Timber.tag(TAG).d("Session went back to local volume; taking the volume keys again")
            runCatching { session.setPlaybackToRemote(currentProvider) }
        }
    }

    // --- Press tracking ---

    private var inPress = false // from key down until the release grace has run out
    private var pressed = false // key currently down
    private var pressUp = true
    private var skipped = false
    private var longPressDue = false // hold time reached while bouncing: skip when the key comes back
    private var volumeBeforePress = -1

    private val longPress = Runnable {
        if (!inPress || skipped) return@Runnable
        if (pressed) skip() else longPressDue = true
    }
    private val finishPress = Runnable { resetPress() }
    private val stuckPress = Runnable { resetPress() } // the release call never came

    private fun onAdjust(direction: Int) {
        when (direction) {
            AudioManager.ADJUST_RAISE -> keyDown(up = true)
            AudioManager.ADJUST_LOWER -> keyDown(up = false)
            AudioManager.ADJUST_SAME -> keyUp()
        }
    }

    private fun keyDown(up: Boolean) {
        if (!releaseSeen) {
            stepVolume(up)
            return
        }
        if (inPress && up == pressUp) {
            // Same key again before the release grace ran out: contact bounce, still the same hold.
            handler.removeCallbacks(finishPress)
            pressed = true
            if (longPressDue && !skipped) skip()
            return
        }
        resetPress()
        inPress = true
        pressed = true
        pressUp = up
        volumeBeforePress = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        stepVolume(up)
        handler.postDelayed(longPress, LONG_PRESS_MS)
        handler.postDelayed(stuckPress, STUCK_PRESS_MS)
    }

    private fun keyUp() {
        if (!releaseSeen) {
            releaseSeen = true
            prefs.edit().putBoolean(KEY_RELEASE_SEEN, true).apply()
            Timber.tag(TAG).d("System sends volume key releases: hold-to-skip enabled")
        }
        if (!inPress) return
        pressed = false
        handler.removeCallbacks(finishPress)
        handler.postDelayed(finishPress, RELEASE_GRACE_MS)
    }

    private fun skip() {
        skipped = true
        longPressDue = false
        if (volumeBeforePress >= 0) {
            runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBeforePress, 0) }
            syncVolume()
        }
        vibrate()
        Timber.tag(TAG).d("Pocket skip: ${if (pressUp) "next" else "previous"}")
        if (pressUp) onSkipNext() else onSkipPrevious()
    }

    private fun resetPress() {
        handler.removeCallbacks(longPress)
        handler.removeCallbacks(finishPress)
        handler.removeCallbacks(stuckPress)
        inPress = false
        pressed = false
        skipped = false
        longPressDue = false
        volumeBeforePress = -1
    }

    private fun stepVolume(up: Boolean) {
        val direction = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        runCatching { audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
        syncVolume()
    }

    private fun syncVolume() {
        provider?.currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    private fun vibrate() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else {
                vibrator?.vibrate(VibrationEffect.createOneShot(50L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Pocket skip vibration failed")
        }
    }

    private companion object {
        const val TAG = "PocketVolume"
        const val PREFS = "pocket_volume_keys"
        const val KEY_RELEASE_SEEN = "release_seen"

        // Held this long = skip.
        const val LONG_PRESS_MS = 450L

        // A release shorter than this followed by the same key is contact bounce.
        const val RELEASE_GRACE_MS = 150L

        // Give up on a press whose release never arrived.
        const val STUCK_PRESS_MS = 5_000L
    }
}
