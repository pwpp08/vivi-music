/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:SuppressLint("RestrictedApi")

package androidx.media3.session

import android.annotation.SuppressLint
import androidx.media3.session.legacy.MediaSessionCompat

/**
 * Media3 keeps the platform media session behind a package-private getter. Pocket skip needs it to install its own
 * volume provider, because Media3's provider drops the "key released" volume call that tells a held key from a tap.
 */
object ViviSessionAccess {
    fun sessionCompat(session: MediaSession): MediaSessionCompat = session.sessionCompat
}
