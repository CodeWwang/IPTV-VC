package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM tests for the group ranking / display order logic. */
class ChannelOrderTest {

    private fun ch(group: String, name: String) = Channel("m3u:$group:$name", name, group)

    @Test
    fun `arranges groups by priority rank`() {
        val ordered = ChannelOrder.arrange(
            listOf(
                ch("直播", "L1"),
                ch("地方台", "L2"),
                ch("卫视频道", "W1"),
                ch("杂项", "O1"),
                ch("央视频道", "C1"),
                ch("央卫混合", "M1")
            )
        ).map { it.group }
        // Rank enum order: CCTV, COMBINED, SATELLITE, LOCAL, OTHER, LIVE.
        assertEquals(listOf("央视频道", "央卫混合", "卫视频道", "地方台", "杂项", "直播"), ordered)
    }

    @Test
    fun `traditional chinese group names are normalized`() {
        val ordered = ChannelOrder.arrange(listOf(ch("衛視", "W"), ch("央視", "C"))).map { it.group }
        assertEquals(listOf("央視", "衛視"), ordered)
    }

    @Test
    fun `same rank groups keep encounter order`() {
        val ordered = ChannelOrder.arrange(listOf(ch("地方A", "1"), ch("地方B", "2"))).map { it.group }
        assertEquals(listOf("地方A", "地方B"), ordered)
    }

    @Test
    fun `priority groups cover cctv combined and satellite`() {
        assertEquals(true, ChannelOrder.priorityGroup("央视"))
        assertEquals(true, ChannelOrder.priorityGroup("央卫"))
        assertEquals(true, ChannelOrder.priorityGroup("卫视"))
        assertEquals(false, ChannelOrder.priorityGroup("地方台"))
        assertEquals(false, ChannelOrder.priorityGroup("直播"))
    }

    @Test
    fun `tab keys put all first`() {
        assertEquals(listOf("全部", "央视", "卫视"), ChannelOrder.tabKeys(listOf("央视", "卫视")))
        assertEquals(listOf("全部"), ChannelOrder.tabKeys(listOf("全部")))
    }

    @Test
    fun `hidden tab index lands after priority groups`() {
        // 1 ("全部") + number of leading groups ranked before OTHER: 央视, 卫视 → 3.
        assertEquals(3, ChannelOrder.hiddenTabIndex(listOf("全部", "央视", "卫视", "杂项")))
    }
}