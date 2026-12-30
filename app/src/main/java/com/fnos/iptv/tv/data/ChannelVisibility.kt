package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import java.text.Normalizer
import java.util.Locale

/** Only classify the displayed name. Never scan the group, EPG, or stream address. */
internal object ChannelVisibility {
    private val separators = Regex("""[\s\p{Z}\p{Cf}\uFE0F]+""")
    private val heading = Regex("""^[^\p{L}\p{N}@]+""")
    private val groupAd = Regex(
        """^(?:欢迎(?:加入|加)?|加入|加|官方|本源|交流)?(?:tg|telegram|电报)(?:官方|聊天|交流|讨论|反馈|通知|粉丝|用户)?群(?:组|聊)?(?:id|号|号码|地址|链接)?(?:$|[:：=@#_\-→👉/|,，.0-9a-z])"""
    )
    private val invite = Regex(
        """^(?:(?:tg|telegram|电报)(?:群|频道)?[:=]?)?(?:https?://)?(?:t\.me|telegram\.me)/[a-z0-9_+\-]{3,}(?:/.*)?$"""
    )
    private val handle = Regex("""^(?:tg|telegram|电报)(?:id|群id|群|交流群)?[:=]?@[a-z0-9_]{3,}$""")
    private val excludedGroups = setOf("tg频道@stymei")

    private fun groupKey(group: String): String =
        Normalizer.normalize(group, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(separators, "")
            .replace('視', '视').replace('衛', '卫').replace('臺', '台')
            .replace('頻', '频').replace('電', '电').replace('級', '级')
            .replaceFirst(heading, "")

    /** Permanently excluded source categories. Decoration, case, width and spacing are ignored. */
    fun isExcludedGroup(group: String): Boolean = groupKey(group) in excludedGroups

    fun filterGroups(channels: List<Channel>): List<Channel> = channels.filterNot { isExcludedGroup(it.group) }

    fun filterFeed(feed: Feed): Feed {
        val visible = filterGroups(feed.channels)
        return if (visible.size == feed.channels.size) feed else feed.copy(channels = visible)
    }

    fun isPromotion(name: String): Boolean {
        val value = Normalizer.normalize(name, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(separators, "").replaceFirst(heading, "")
        return groupAd.containsMatchIn(value) || invite.matches(value) || handle.matches(value)
    }

    fun split(channels: List<Channel>, hidden: Set<String>, restored: Set<String>) =
        filterGroups(channels).partition { channel ->
            channel.id !in hidden && (channel.id in restored || !isPromotion(channel.name))
        }
}
