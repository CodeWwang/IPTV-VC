package com.fnos.iptv.tv.data

import android.content.Context
import com.fnos.iptv.tv.model.Channel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class LiveSources(private val context: Context) {
    private val health by lazy { context.getSharedPreferences("routes_v2", Context.MODE_PRIVATE) }
    private val cooldown = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun token(url: String) = java.util.UUID.nameUUIDFromBytes(url.toByteArray()).toString()

    fun reject(url: String?) {
        if (url == null) return
        val until = System.currentTimeMillis() + 1800000L
        cooldown[url] = until
        health.edit().putLong(token(url), until).apply()
    }

    fun remember(id: String, url: String) {
        health.edit().putString("best_$id", token(url)).remove(token(url)).apply()
        cooldown.remove(url)
    }

    fun choose(channel: Channel, excluded: Set<String>): String? {
        val id = channel.id
        val now = System.currentTimeMillis()
        val preferred = health.getString("best_$id", null)
        val choices = untriedOrRetry(channel.streams, excluded)
        val available = choices.filterNot {
            (cooldown[it] ?: 0L) > now ||
                health.getLong(token(it), 0L) - now in 1L..1800000L
        }.ifEmpty { choices }.sortedBy {
            val u = it.toHttpUrlOrNull()!!
            when {
                token(it) == preferred -> 0
                u.host.endsWith(".cgtn.com") || u.host.endsWith(".cztv.com") -> 1
                u.isHttps -> 2
                else -> 3
            }
        }
        return available.firstOrNull()
    }
}

// A one-route channel must remain retryable after a timeout or format mismatch.
internal fun untriedOrRetry(routes: List<String>, attempted: Set<String>): List<String> =
    routes.filterNot { it in attempted }.ifEmpty { routes }
