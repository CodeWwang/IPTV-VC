package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the M3U/TXT playlist parser. No Android runtime required. */
class M3uPlaylistTest {

    private val base = "https://example.com/live/playlist.m3u".toHttpUrl()

    private fun parse(text: String, preview: ((Feed) -> Unit)? = null): Feed =
        M3uPlaylist.parseFeed(text.reader(), base, preview)

    @Test
    fun `parses basic extinf entry`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视",CCTV-1 综合
            http://stream.example.com/cctv1.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        val ch = feed.channels.single()
        assertEquals("CCTV-1 综合", ch.name)
        assertEquals("央视", ch.group)
        assertEquals("cctv1", ch.tvgId)
        assertEquals("CCTV-1", ch.tvgName)
        // Document the id format: "m3u:<group>:<normalized name>" (basis of the logoLabel fix).
        assertEquals("m3u:央视:cctv1综合", ch.id)
        assertEquals(listOf("http://stream.example.com/cctv1.m3u8"), ch.streams)
        assertEquals("example.com", feed.host)
        assertEquals(1, feed.entries)
        assertEquals(0, feed.rejected)
    }

    @Test
    fun `merges multiple urls separated by hash`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试",频道A
            http://a.example.com/1.m3u8#http://b.example.com/2.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        assertEquals(
            listOf("http://a.example.com/1.m3u8", "http://b.example.com/2.m3u8"),
            feed.channels.single().streams
        )
    }

    @Test
    fun `merges same channel across lines`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试",频道B
            http://a.example.com/1.m3u8
            #EXTINF:-1 group-title="测试",频道B
            http://b.example.com/2.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        assertEquals(2, feed.channels.single().streams.size)
        assertEquals(2, feed.entries)
        assertEquals(0, feed.rejected)
    }

    @Test
    fun `extgrp overrides group title`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="旧分组",频道C
            #EXTGRP:新分组
            http://a.example.com/3.m3u8
            """.trimIndent()
        )
        assertEquals("新分组", feed.channels.single().group)
    }

    @Test
    fun `extinf header attribute applies to stream`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试" http-user-agent="TestUA/1.0",频道D
            http://a.example.com/4.m3u8
            """.trimIndent()
        )
        val headers = feed.channels.single().streamHeaders.values.single()
        assertEquals("TestUA/1.0", headers["User-Agent"])
    }

    @Test
    fun `pipe params override extinf headers`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试" http-user-agent="TestUA/1.0",频道D
            http://a.example.com/4.m3u8|referer=https://example.com/&user-agent=PipeUA
            """.trimIndent()
        )
        val headers = feed.channels.single().streamHeaders.values.single()
        assertEquals("PipeUA", headers["User-Agent"])
        assertEquals("https://example.com/", headers["Referer"])
    }

    @Test
    fun `parses txt genre format`() {
        val feed = parse(
            """
            地方台,#genre#
            频道E,http://a.example.com/5.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        assertEquals("地方台", feed.channels.single().group)
        assertEquals("频道E", feed.channels.single().name)
    }

    @Test
    fun `rejects unsafe urls but keeps valid ones`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试",频道F
            http://127.0.0.1/live.m3u8
            #EXTINF:-1 group-title="测试",频道G
            http://user:***@a.example.com/x.m3u8
            #EXTINF:-1 group-title="测试",频道H
            http://ok.example.com/h.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        assertEquals("频道H", feed.channels.single().name)
        assertEquals(3, feed.entries)
        assertEquals(2, feed.rejected)
    }

    @Test
    fun `resolves relative urls against base`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="测试",频道I
            /streams/i.m3u8
            """.trimIndent()
        )
        assertEquals("https://example.com/streams/i.m3u8", feed.channels.single().streams.single())
    }

    @Test
    fun `excluded groups are dropped`() {
        val feed = parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="tg频道@stymei",广告频道
            http://a.example.com/ad.m3u8
            #EXTINF:-1 group-title="央视",CCTV-1 综合
            http://a.example.com/cctv1.m3u8
            """.trimIndent()
        )
        assertEquals(1, feed.channels.size)
        assertEquals("CCTV-1 综合", feed.channels.single().name)
    }

    @Test
    fun `preview publishes priority channels first`() {
        val previews = mutableListOf<Feed>()
        val text = buildString {
            appendLine("#EXTM3U")
            repeat(200) { i ->
                appendLine("#EXTINF:-1 group-title=\"杂项\",普通$i")
                appendLine("http://a.example.com/n$i.m3u8")
            }
            repeat(3) { i ->
                appendLine("#EXTINF:-1 group-title=\"央视\",CCTV-$i 综合")
                appendLine("http://a.example.com/c$i.m3u8")
            }
        }
        M3uPlaylist.parseFeed(text.reader(), base) { previews.add(it) }
        assertTrue("expected at least one preview batch", previews.isNotEmpty())
        assertTrue(
            "first preview should contain priority CCTV channels",
            previews.first().channels.any { it.name.startsWith("CCTV") }
        )
    }

    @Test
    fun `html response throws feed exception`() {
        val e = assertThrows(FeedException::class.java) {
            parse("<html><body>not a playlist</body></html>")
        }
        assertTrue(e.message!!.contains("网页"))
    }

    @Test
    fun `playlist without usable routes throws`() {
        assertThrows(FeedException::class.java) {
            parse(
                """
                #EXTM3U
                #EXTINF:-1,空频道
                """.trimIndent()
            )
        }
    }

    @Test
    fun `initial prefers saved channel then falls back`() {
        val channels = listOf(
            Channel("1", "CCTV-2", "央视"),
            Channel("2", "浙江卫视", "卫视")
        )
        assertEquals("2", M3uPlaylist.initial(channels, "2").id)
        assertEquals("2", M3uPlaylist.initial(channels, "m3u:卫视:浙江卫视").id)
        assertEquals("1", M3uPlaylist.initial(channels, null).id)
        assertEquals("1", M3uPlaylist.initial(channels, "m3u:不存在:gone").id)
    }
}