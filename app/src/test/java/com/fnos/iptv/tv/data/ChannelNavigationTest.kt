package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JVM tests for browsing filter and zap stepping state. */
class ChannelNavigationTest {

    private val all = listOf(
        Channel("1", "CCTV-1", "央视", tvgId = "cctv1", tvgName = "CCTV-1"),
        Channel("2", "浙江卫视", "卫视"),
        Channel("3", "北京冬奥", "央视")
    )

    @Test
    fun `filter by group with empty query`() {
        val nav = ChannelNavigation()
        assertEquals(3, nav.filter(all, "全部", "").size)
        assertEquals(2, nav.filter(all, "央视", "").size)
        assertEquals(listOf("2"), nav.filter(all, "卫视", "").map { it.id })
    }

    @Test
    fun `search matches name tvg fields and group`() {
        val nav = ChannelNavigation()
        assertEquals(listOf("1"), nav.filter(all, "全部", "cctv1").map { it.id }) // tvgId
        assertEquals(listOf("3"), nav.filter(all, "全部", "北京").map { it.id })   // name
        assertEquals(listOf("2"), nav.filter(all, "全部", "卫视").map { it.id })   // group + name
    }

    @Test
    fun `search ignores dashes and spaces via compact match`() {
        val nav = ChannelNavigation()
        // "CCTV 1" does not appear literally in "CCTV-1", but the compact form matches.
        assertEquals(listOf("1"), nav.filter(all, "全部", "CCTV 1").map { it.id })
    }

    @Test
    fun `step wraps around in both directions`() {
        val nav = ChannelNavigation()
        assertEquals(1, nav.step(0, 3, 1))
        assertEquals(0, nav.step(2, 3, 1))
        assertEquals(2, nav.step(0, 3, -1))
        assertEquals(0, nav.step(-1, 3, 1))
        assertEquals(2, nav.step(5, 3, -1))
        assertEquals(-1, nav.step(0, 0, 1))
    }

    @Test
    fun `commit remembers selection and reset clears it`() {
        val nav = ChannelNavigation()
        nav.commit("央视", "cctv", all[0])
        assertEquals("央视", nav.selectedGroup)
        assertEquals("cctv", nav.selectedQuery)
        assertEquals("1", nav.remembered("央视"))
        nav.reset()
        assertEquals("全部", nav.selectedGroup)
        assertEquals("", nav.selectedQuery)
    }
}