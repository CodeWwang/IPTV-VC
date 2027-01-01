package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for hidden-channel and promotion-name filtering. */
class ChannelVisibilityTest {

    private fun ch(id: String, name: String, group: String = "杂项") = Channel(id, name, group)

    @Test
    fun `excluded group matches normalized variants`() {
        assertTrue(ChannelVisibility.isExcludedGroup("tg频道@stymei"))
        assertTrue(ChannelVisibility.isExcludedGroup("TG频道@STYMEI"))
        assertTrue(ChannelVisibility.isExcludedGroup(" tg 频道 @stymei "))
        assertFalse(ChannelVisibility.isExcludedGroup("央视"))
    }

    @Test
    fun `detects promotion channel names`() {
        assertTrue(ChannelVisibility.isPromotion("欢迎加入TG群123456"))
        assertTrue(ChannelVisibility.isPromotion("TG群123456"))
        assertTrue(ChannelVisibility.isPromotion("https://t.me/somechannel"))
        assertTrue(ChannelVisibility.isPromotion("tg群@somehandle"))
        assertFalse(ChannelVisibility.isPromotion("CCTV-1 综合"))
        assertFalse(ChannelVisibility.isPromotion("浙江卫视"))
    }

    @Test
    fun `split suppresses promotions and honors hidden and restored`() {
        val channels = listOf(
            ch("1", "CCTV-1 综合", "央视"),
            ch("2", "TG群123456"), // promotion → auto-suppressed
            ch("3", "正常频道")     // hidden by user → suppressed
        )
        val (visible, suppressed) =
            ChannelVisibility.split(channels, hidden = setOf("3"), restored = emptySet())
        assertEquals(listOf("1"), visible.map { it.id })
        assertEquals(listOf("2", "3"), suppressed.map { it.id })
    }

    @Test
    fun `restored promotion channel becomes visible`() {
        val channels = listOf(ch("2", "TG群123456"))
        val (visible, suppressed) =
            ChannelVisibility.split(channels, hidden = emptySet(), restored = setOf("2"))
        assertEquals(listOf("2"), visible.map { it.id })
        assertTrue(suppressed.isEmpty())
    }
}