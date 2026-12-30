package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import java.text.Normalizer
import java.util.Locale

/** Display order only. Preserve group labels, channel IDs, URLs and order within each group. */
internal object ChannelOrder {
    private enum class Rank { CCTV, COMBINED, SATELLITE, LOCAL, OTHER, LIVE }

    private fun rank(group: String): Rank {
        val name = Normalizer.normalize(group, Normalizer.Form.NFKC)
            .uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }
            .replace('視', '视').replace('衛', '卫').replace('臺', '台')
            .replace('頻', '频').replace('電', '电').replace('級', '级')
        val central = "央视" in name || "CCTV" in name || "中央台" in name ||
            "中央电视" in name || "中央频道" in name || "中央广播" in name
        val satellite = "卫视" in name || "卫星频道" in name || "卫星电视" in name
        return when {
            "央卫" in name || (central && satellite) -> Rank.COMBINED
            central -> Rank.CCTV
            satellite -> Rank.SATELLITE
            "地方台" in name || "地方频道" in name || "地方电视" in name ||
                "省级" in name || "地面频道" in name || "本地台" in name -> Rank.LOCAL
            "直播" in name || name == "LIVE" || name.startsWith("LIVETV") -> Rank.LIVE
            else -> Rank.OTHER
        }
    }

    fun priorityGroup(group: String) = rank(group) <= Rank.SATELLITE

    // groupBy retains encounter order and sortedBy is stable for equal priorities.
    fun arrange(channels: List<Channel>): List<Channel> {
        val groups = channels.groupBy { it.group }
        val priorities = groups.keys.associateWith { rank(it) }
        return groups.keys.sortedBy { priorities.getValue(it) }.flatMap { groups.getValue(it) }
    }

    // Excluded source groups are removed before ordering; retain the remaining encounter order.
    fun tabKeys(groups: Collection<String>): List<String> =
        listOf("全部") + groups.filterNot { it == "全部" }

    // Keep the restore control reachable without placing it before the TV groups.
    fun hiddenTabIndex(groups: Collection<String>): Int =
        1 + groups.asSequence().filterNot { it == "全部" }.takeWhile { rank(it) < Rank.OTHER }.count()
}
