/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.music.vivi.utils

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import com.music.vivi.constants.*
import com.music.vivi.ui.screens.settings.DarkMode
import com.music.vivi.ui.screens.settings.LyricsPosition
import com.music.vivi.ui.screens.settings.NavigationTab

/**
 * Writes the app's preferred look and playback settings into the settings store, once per [VERSION].
 *
 * Only settings that have no stored value are filled in, so nothing a person chose is ever overwritten. It runs before
 * the first read of the store, so these values win over the `defaultValue`s at the places that read the settings.
 *
 * Keep accounts, tokens, history, region, storage limits and anything else that belongs to one person or phone out of
 * this list. After adding a setting here, raise [VERSION] so that existing installs get it too.
 */
object AppDefaultsMigration : DataMigration<Preferences> {
    private const val VERSION = 1
    private val AppDefaultsVersionKey = intPreferencesKey("app_defaults_version")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        (currentData[AppDefaultsVersionKey] ?: 0) < VERSION

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            applyTheme()
            applyLayout()
            applyPlayerLook()
            applyLyrics()
            applyPlayback()
            applyContent()
            this[AppDefaultsVersionKey] = VERSION
        }.toPreferences()

    override suspend fun cleanUp() = Unit

    private fun MutablePreferences.applyTheme() {
        default(DarkModeKey, DarkMode.ON.name)
        default(DynamicThemeKey, false)
        default(SelectedThemeColorKey, 0xFF7CB342.toInt())
        default(SelectedFontKey, AppFont.GOOGLE_SANS.value)
    }

    private fun MutablePreferences.applyLayout() {
        default(FloatingNavBarKey, true)
        default(DefaultOpenTabKey, NavigationTab.LIBRARY.name)
        default(ChipSortTypeKey, LibraryFilter.PLAYLISTS.name)
        default(EnableSettingsPopupKey, true)
        default(UseExpressiveAlbumDesignKey, false)
        default(AlbumCanvasEnabledKey, true)
        default(SwipeToSongKey, true)
        default(ShowLikedPlaylistKey, false)
        default(ShowTopPlaylistKey, false)
        default(ShowCachedPlaylistKey, false)
        default(ShowUploadedPlaylistKey, false)
    }

    private fun MutablePreferences.applyPlayerLook() {
        default(UseNewPlayerDesignKey, true)
        default(PlayerBackgroundStyleKey, PlayerBackgroundStyle.GLOW_ANIMATED.name)
        default(SliderStyleKey, SliderStyle.DEFAULT.name)
        default(CropAlbumArtKey, true)
        default(ThumbnailCornerRadiusKey, 8f)
        default(CanvasThumbnailAnimationKey, false)
        default(ShowCommentButtonKey, false)
        default(
            CustomPlayerButtonsKey,
            PlayerActionButton.serialize(
                listOf(
                    PlayerActionButton.QUEUE,
                    PlayerActionButton.LYRICS,
                    PlayerActionButton.SHUFFLE,
                    PlayerActionButton.AUDIO_DEVICE,
                    PlayerActionButton.VIDEO,
                    PlayerActionButton.MORE_OPTIONS,
                ),
            ),
        )
    }

    private fun MutablePreferences.applyLyrics() {
        default(LyricsAnimationStyleKey, LyricsAnimationStyle.APPLE_V2.name)
        default(LyricsTextPositionKey, LyricsPosition.CENTER.name)
        default(LyricsTextSizeKey, 25f)
        default(LyricsLineSpacingKey, 1.2f)
        default(LyricsGlowEffectKey, true)
        default(LyricsStandardBlurKey, true)
        default(EnableLyricsThumbnailPlayPauseKey, true)
    }

    private fun MutablePreferences.applyPlayback() {
        default(CrossfadeEnabledKey, true)
        default(CrossfadeDurationKey, 1.9333334f)
        default(SkipSilenceKey, true)
        default(AudioOffload, true)
        default(EnableSaavnStreamingKey, true)
        default(AutoLoadMoreKey, false)
        default(SimilarContent, false)
        default(AutoSkipNextOnErrorKey, true)
        default(PersistentShuffleAcrossQueuesKey, true)
        default(PauseOnMute, true)
        default(ScreenOffVolumeSkipKey, true)
        default(BluetoothBaseVolumeKey, 30)
        default(HistoryDuration, 60f)
        default(SponsorBlockSkipNonMusicKey, false)
        default(SponsorBlockShowToastKey, false)
    }

    private fun MutablePreferences.applyContent() {
        default(HideYoutubeShortsKey, true)
        default(NewReleaseNotificationsKey, false)
    }

    private fun <T> MutablePreferences.default(key: Preferences.Key<T>, value: T) {
        if (key !in this) this[key] = value
    }
}
