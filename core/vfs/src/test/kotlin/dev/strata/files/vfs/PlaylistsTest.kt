package dev.strata.files.vfs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistsTest {
    private val list = VfsPath("smb", "nas1", "/Music/Mix/party.m3u8")
    private fun p(path: String) = VfsPath("smb", "nas1", path)

    @Test
    fun extendedM3u() {
        val text = "﻿#EXTM3U\n#EXTINF:215,Artist - Song\nsong.mp3\n\n#EXTINF:-1 tvg-id=\"x\",Radio\nhttps://radio.example/stream?x=1\n" +
            "..\\Old\\b.flac\r\n/Music/c.ogg\nsub/./d.mp3\n../../../../escape.mp3\nfile:///sdcard/a.mp3\nC:\\Users\\me\\a.mp3\n# comment\n"
        val items = Playlists.parse(text, list)
        assertEquals(
            listOf(
                PlaylistItem("Artist - Song", p("/Music/Mix/song.mp3"), null, 215),
                PlaylistItem("Radio", null, "https://radio.example/stream?x=1", -1),
                PlaylistItem(null, p("/Music/Old/b.flac"), null),
                PlaylistItem(null, p("/Music/c.ogg"), null),
                PlaylistItem(null, p("/Music/Mix/sub/d.mp3"), null),
            ),
            items,
        )
    }

    @Test
    fun pls() {
        val text = "[playlist]\nFile2=b.mp3\nFile1=http://x/live\nTitle1=Live\nLength1=-1\nTitle2=Bee\nLength2=61\nNumberOfEntries=2\nVersion=2"
        assertEquals(
            listOf(PlaylistItem("Live", null, "http://x/live", -1), PlaylistItem("Bee", p("/Music/Mix/b.mp3"), null, 61)),
            Playlists.parse(text, VfsPath("smb", "nas1", "/Music/Mix/r.pls")),
        )
    }

    @Test
    fun writesRelativeInsideAndAbsoluteOutside() {
        val items = listOf(
            PlaylistItem(null, p("/Music/Mix/a b.mp3"), null),
            PlaylistItem("Other", p("/Music/c.mp3"), null, 30),
            PlaylistItem(null, VfsPath("ftp", "srv", "/x.mp3"), null),
            PlaylistItem("Web", null, "https://x/y"),
        )
        val text = Playlists.writeM3u(items, list)
        assertEquals("#EXTM3U\n#EXTINF:-1,a b\na b.mp3\n#EXTINF:30,Other\n/Music/c.mp3\n#EXTINF:-1,Web\nhttps://x/y\n", text)
        // Round trip.
        assertEquals(listOf(items[0].copy(title = "a b"), items[1], items[3].copy(durationSeconds = -1)), Playlists.parse(text, list))
        assertTrue(Playlists.isPlaylist("A.M3U8") && !Playlists.isPlaylist("a.mp3"))
    }
}
