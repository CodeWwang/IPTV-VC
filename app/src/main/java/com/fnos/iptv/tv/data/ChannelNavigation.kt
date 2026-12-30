package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel

/** Browsing does not change the full-screen zap list until a station is selected. */
internal class ChannelNavigation {
    var selectedGroup = "全部"
        private set
    var selectedQuery = ""
        private set
    private val lastFocus = mutableMapOf<String, String>()

    fun remember(group: String, id: String?) {
        if (id != null) lastFocus[group] = id
    }

    fun remembered(group: String) = lastFocus[group]

    fun commit(group: String, query: String, channel: Channel) {
        selectedGroup = group
        selectedQuery = query
        remember(group, channel.id)
    }

    fun reset() {
        selectedGroup = "全部"
        selectedQuery = ""
    }

    fun filter(all: List<Channel>, group: String, query: String): List<Channel> {
        if (query.isBlank() && group == "全部") return all
        val compact = query.replace("-", "").replace(" ", "")
        return all.filter { ch ->
            (group == "全部" || ch.group == group) &&
                (query.isBlank() || ch.name.contains(query, true) || ch.tvgName.contains(query, true) ||
                    ch.tvgId.contains(query, true) || ch.group.contains(query, true) ||
                    (compact.isNotEmpty() && ch.name.replace("-", "").replace(" ", "").contains(compact, true)))
        }
    }

    fun step(position: Int, size: Int, delta: Int): Int {
        if (size <= 0) return -1
        if (position !in 0 until size) return if (delta > 0) 0 else size - 1
        return ((position + delta) % size + size) % size
    }
}
