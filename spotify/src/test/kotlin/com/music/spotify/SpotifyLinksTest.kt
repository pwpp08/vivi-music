package com.music.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyLinksTest {
    private val id = "1ykrctzPhcSS9GS3aHdtMt"
    private val track = SpotifyLink(SpotifyLink.Kind.TRACK, id)

    @Test
    fun parsesEveryLinkForm() {
        for (text in listOf(
            "https://open.spotify.com/track/$id", "https://open.spotify.com/track/$id?si=abc", " spotify:track:$id\n",
            "https://open.spotify.com/intl-de/track/$id", "http://open.spotify.com/embed/track/$id",
        )) assertEquals(text, track, SpotifyLinks.parse(text))
        assertEquals(SpotifyLink.Kind.PLAYLIST, SpotifyLinks.parse("spotify:user:someone:playlist:$id")?.kind)
    }

    @Test
    fun rejectsEverythingElse() {
        for (text in listOf("", "hello", "https://evil.com/https://open.spotify.com/track/$id", "https://open.spotify.com.evil.com/track/$id", "spotify:track:short", "WIFI:S:x;;"))
            assertNull(text, SpotifyLinks.parse(text))
        assertTrue(SpotifyLinks.isSpotify("https://spotify.link/abc"))
        assertFalse(SpotifyLinks.isSpotify("https://spotify.link.evil.com/abc"))
    }

    @Test
    fun readsServerAnswers() {
        assertEquals(track, SpotifyLinks.parseCodeTarget("""{"target":"spotify:track:$id"}"""))
        assertNull(SpotifyLinks.parseCodeTarget("{}"))
        val page = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"name":"These Are the Days","artists":[{"name":"Zak Abel"}],"duration":205714}}}}}}</script>"""
        assertEquals(SpotifyItem(track, "These Are the Days", listOf("Zak Abel"), 205714), SpotifyLinks.parseEmbed(track, page))
        assertNull(SpotifyLinks.parseEmbed(track, "<html></html>"))
    }
}
