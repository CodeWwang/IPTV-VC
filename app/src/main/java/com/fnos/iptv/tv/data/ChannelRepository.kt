package com.fnos.iptv.tv.data

import android.content.Context
import com.fnos.iptv.tv.model.Channel
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.io.Reader
import java.util.concurrent.TimeUnit

class FeedException(message: String) : IOException(message)

data class Feed(
    val channels: List<Channel>,
    val entries: Int,
    val rejected: Int,
    val host: String,
    val timestamp: Long = 0
) {
    val routes = channels.sumOf { it.streams.size }

    fun refreshDelay(now: Long): Long {
        val age = now - timestamp
        return if (timestamp > 0 && age in 0 until ChannelRepository.REFRESH_MS)
            ChannelRepository.REFRESH_MS - age else 0L
    }
}

class ChannelRepository(private val context: Context) {
    companion object {
        const val SUBSCRIPTION = "https://iptv.445569.xyz/live.m3u"
        const val REFRESH_MS = 6 * 60 * 60 * 1000L
        private const val MAX_BYTES = 16L * 1024 * 1024
    }

    // Keep the 1.0.1 file readable. The decoded index is disposable.
    private val cache = File(context.filesDir, "subscription-445569-v2.m3u")
    private val index = FeedIndex(File(context.cacheDir, "channels-445569.idx"), cache)
    private val client = LiveHttp.client.newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    private fun read(file: File, preview: ((Feed) -> Unit)?): Feed = file.bufferedReader().use { reader ->
        val base = reader.readLine()?.toHttpUrlOrNull() ?: throw FeedException("缺少订阅地址")
        M3uPlaylist.parseFeed(reader, base, preview).copy(timestamp = file.lastModified())
    }

    @JvmOverloads
    fun cachedFeed(preview: ((Feed) -> Unit)? = null): Feed? = runCatching {
        check(cache.length() in 1..(MAX_BYTES + 8192))
        val loaded = index.read(preview) ?: read(cache, preview).also { index.write(it) }
        ChannelVisibility.filterFeed(loaded)
    }.getOrNull()

    @JvmOverloads
    fun refreshFeed(preview: ((Feed) -> Unit)? = null): Feed {
        val tmp = File.createTempFile("channels-", ".tmp", context.filesDir)
        try {
            val request = Request.Builder().url(SUBSCRIPTION)
                .header("Cache-Control", "no-cache")
                .header("Accept", "application/x-mpegURL, audio/x-mpegurl, text/plain, */*").build()
            val parsed = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw FeedException("订阅 HTTP ${response.code}")
                if (response.code == 206) throw FeedException("订阅下载不完整")
                val stream = response.body?.byteStream()?.buffered() ?: throw FeedException("订阅为空")
                stream.mark(2)
                val compressed = stream.read() == 31 && stream.read() == 139
                stream.reset()
                val input = if (compressed) java.util.zip.GZIPInputStream(stream) else stream
                val base = response.request.url.newBuilder().query(null).fragment(null).build()
                tmp.outputStream().buffered().use { out ->
                    out.write((base.toString() + "\n").toByteArray())
                    val reader = CopyingInput(input, out, MAX_BYTES).bufferedReader()
                    M3uPlaylist.parseFeed(reader, base, preview)
                }
            }
            val result = parsed.copy(timestamp = tmp.lastModified())
            android.system.Os.rename(tmp.absolutePath, cache.absolutePath)
            index.write(result)
            return result
        } finally {
            tmp.delete()
        }
    }
}

/** Tee the decompressed bytes into the staging file while parsing the first channels. */
private class CopyingInput(
    val input: InputStream, val out: OutputStream, val limit: Long
) : InputStream() {
    private var size = 0L
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        val n = input.read(bytes, offset, length)
        if (n > 0) {
            size += n
            if (size > limit) throw FeedException("订阅超过 16 MB")
            out.write(bytes, offset, n)
        }
        return n
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one) < 0) -1 else one[0].toInt() and 255
    }
}

internal object M3uPlaylist {
    private val attributes = Regex("""(?i)(tvg-id|tvg-name|group-title|(?:http-)?user-agent|(?:http-)?referrer|(?:http-)?referer|(?:http-)?origin)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")
    private val jsonHeader = Regex("""(?i)"(user-agent|referer|referrer|origin)"\s*:\s*"([^"]*)"""")
    private val privateV4 = Regex("""(127|10|0|169\.254|192\.168|172\.(1[6-9]|2\d|3[01]))\..*""")
    private val separators = Regex("""[\s\-·•]+""")
    private val multi = Regex("""#(?=https?://)""",RegexOption.IGNORE_CASE)
    private fun key(s: String) = s.lowercase().replace(separators, "")
    private data class Entry(val channel: Channel, val urls: MutableMap<String, Map<String,String>> = linkedMapOf())

    private fun header(out: MutableMap<String,String>, raw: String, value: String) {
        val name = when (raw.trim().lowercase().removePrefix("http-")) {
            "user-agent" -> "User-Agent"
            "referrer", "referer" -> "Referer"
            "origin" -> "Origin"
            else -> return
        }
        val clean = value.trim().trim('"', '\'')
        if (clean.isEmpty() || clean.length > 1024 || clean.any { it.code !in 32..126 }) return
        if (name != "User-Agent") {
            val url = clean.toHttpUrlOrNull() ?: return
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return
        }
        out[name] = clean
    }

    private fun pairs(out: MutableMap<String,String>, raw: String) {
        for (pair in raw.split('&')) {
            val value = pair.substringAfter('=', "")
            val decoded = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            header(out, pair.substringBefore('='), decoded)
        }
    }

    private fun metadata(line: String, headers: MutableMap<String,String>): Channel? {
        var quote: Char? = null
        val comma = line.indexOfFirst { ch ->
            if (quote == null && (ch == '"' || ch == '\'')) quote = ch
            else if (ch == quote) quote = null
            quote == null && ch == ','
        }
        if (comma < 0) return null
        val attrs = attributes.findAll(line.substring(0, comma)).associate { match ->
            match.groupValues[1].lowercase() to match.groupValues.drop(2).joinToString("").trim()
        }
        attrs.forEach { (k,v) -> header(headers, k, v) }
        val tvgName = attrs["tvg-name"].orEmpty()
        val name = line.substring(comma + 1).trim().ifBlank { tvgName }
        if (name.isBlank()) return null
        return Channel("", name, attrs["group-title"].orEmpty(),
            tvgId = attrs["tvg-id"].orEmpty(), tvgName = tvgName)
    }

    private fun stream(line: String, base: HttpUrl): String? {
        if (line.any { it == '<' || it == '>' } || line.startsWith("?")) return null
        if ('/' !in line && '.' !in line) return null
        val url = base.resolve(line) ?: return null
        val host = url.host
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            host == "localhost" || host.endsWith(".local") || host.matches(privateV4) ||
            (host.contains(':') && !host.startsWith("2"))) return null
        return url.toString()
    }

    fun parse(reader: Reader): List<Channel> = parseFeed(reader, ChannelRepository.SUBSCRIPTION.toHttpUrl()).channels

    @JvmOverloads
    fun parseFeed(reader: Reader, base: HttpUrl, preview: ((Feed) -> Unit)? = null): Feed {
        val entries = linkedMapOf<String, Entry>()
        var pending: Channel? = null
        var count = 0
        var accepted = 0
        var txtGroup = ""
        val common = linkedMapOf<String,String>()
        val options = linkedMapOf<String,String>()
        var html = false
        val priorityGroups = mutableMapOf<String, Boolean>()
        val priorityIds = linkedSetOf<String>()
        var nextBatch = 256
        fun snapshot(items: Collection<Entry>) = Feed(items.map { e ->
            e.channel.copy(streams = e.urls.keys.toList(), streamHeaders = e.urls.filterValues { it.isNotEmpty() })
        }, count, count - accepted, base.host)

        fun add(ch: Channel, raw: String) {
            val group = ch.group.ifBlank { "未分组" }
            if (ChannelVisibility.isExcludedGroup(group)) return
            val id = "m3u:${key(group)}:${key(ch.name)}"
            var included = false
            for (part in raw.split(multi)) {
                val address = part.substringBefore('|').trim()
                val url = stream(address, base) ?: continue
                val headers = options.toMutableMap()
                pairs(headers, part.substringAfter('|', ""))
                val entry = entries.getOrPut(id) { Entry(ch.copy(id = id, group = group)) }
                if (url !in entry.urls || headers.isNotEmpty()) entry.urls[url] = headers
                included = true
            }
            if (!included) return
            accepted++
            if (preview == null || html) return
            val priority = priorityGroups.getOrPut(group) { ChannelOrder.priorityGroup(group) } ||
                ch.name.startsWith("CCTV", true) || "卫视" in ch.name || "衛視" in ch.name
            val newPriority = priority && priorityIds.add(id)
            // Immutable snapshots. Never publish a shrinking subset after a general batch.
            if (priorityIds.size <= 96 && newPriority &&
                (priorityIds.size == 1 || priorityIds.size == 12 || priorityIds.size == 40 || priorityIds.size == 96)) {
                preview(snapshot(if (nextBatch > 256) entries.values else priorityIds.map { entries.getValue(it) }))
            } else if (entries.size >= nextBatch && priorityIds.isNotEmpty()) {
                preview(snapshot(entries.values))
                nextBatch = entries.size * 2
            }
        }
        reader.forEachLine { raw ->
            val line = raw.trim().removePrefix("\uFEFF").trim()
            when {
                line.startsWith("<html", true) || line.startsWith("<!doctype html", true) -> html = true
                line.startsWith("#EXTM3U", true) -> attributes.findAll(line).forEach {
                    header(common,it.groupValues[1],it.groupValues.drop(2).joinToString(""))
                }
                line.startsWith("#EXTINF:", true) -> {
                    count++
                    options.clear()
                    options.putAll(common)
                    pending = metadata(line, options)
                }
                line.startsWith("#EXTGRP:", true) -> pending = pending?.copy(group = line.substringAfter(':').trim())
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val option = line.substringAfter(':')
                    header(options, option.substringBefore('='), option.substringAfter('=', ""))
                }
                line.startsWith("#EXTHTTP:", true) -> jsonHeader.findAll(line).forEach {
                    header(options, it.groupValues[1], it.groupValues[2].replace("\\/", "/"))
                }
                line.startsWith("#KODIPROP:inputstream.adaptive.", true) &&
                    line.substringBefore('=').endsWith("_headers", true) -> pairs(options,line.substringAfter('=',""))
                line.isEmpty() || line.startsWith('#') -> Unit
                pending != null -> {
                    add(checkNotNull(pending),line)
                    pending = null
                }
                line.endsWith(",#genre#", true) -> txtGroup = line.substringBefore(',').trim()
                txtGroup.isNotBlank() && line.substringAfter(',', "").trim().startsWith("http", true) -> {
                    count++
                    options.clear()
                    add(Channel("",line.substringBefore(',').trim(),txtGroup), line.substringAfter(',').trim())
                }
            }
        }
        if (html) throw FeedException("订阅返回网页，未收到频道清单")
        if (entries.isEmpty()) throw FeedException("收到 $count 条记录，没有可解析的 HTTP 线路")
        return snapshot(entries.values)
    }

    fun initial(channels: List<Channel>, savedId: String?): Channel {
        channels.firstOrNull { it.id == savedId }?.let { return it }
        val previous = savedId?.substringAfterLast(':')
        val names = listOfNotNull(previous, previous?.let { Regex("^cctv[0-9]+[+]?").find(it)?.value }, "cctv1")
        for (name in names) {
            channels.firstOrNull { key(it.name) == name || key(it.tvgName) == name ||
                key(it.name.substringBefore(' ')) == name }?.let { return it }
        }
        return channels.first()
    }
}
