package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.model.Channel
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/** Optional fast path. A missing, outdated or corrupt index falls back to the original M3U. */
internal class FeedIndex(private val file: File, private val source: File) {
    companion object {
        // Version 2 indexes exclude permanently filtered source groups.
        private const val VERSION = 2
        private const val MAX_INDEX_BYTES = 32L * 1024 * 1024
    }

    fun write(feed: Feed) {
        runCatching {
            val staging = File.createTempFile("feed-", ".idx", file.parentFile)
            try {
                val crc = CRC32()
                DataOutputStream(CheckedOutputStream(staging.outputStream().buffered(), crc)).use { out ->
                    out.writeInt(VERSION)
                    out.writeLong(feed.timestamp)
                    out.writeLong(source.length())
                    out.writeUTF(feed.host)
                    out.writeInt(feed.entries)
                    out.writeInt(feed.rejected)
                    out.writeInt(feed.channels.size)
                    val groups = mutableMapOf<String, Boolean>()
                    val (first, rest) = feed.channels.withIndex().partition { (_, ch) ->
                        groups.getOrPut(ch.group) { ChannelOrder.priorityGroup(ch.group) } ||
                            ch.name.startsWith("CCTV", true) || "卫视" in ch.name || "衛視" in ch.name
                    }
                    out.writeInt(first.size)
                    // Preserve the source position even though the preferred channels are stored first.
                    var written = 0
                    for ((position, ch) in first + rest) {
                        out.writeInt(position)
                        out.writeUTF(ch.id)
                        out.writeUTF(ch.name)
                        out.writeUTF(ch.group)
                        out.writeUTF(ch.tvgId)
                        out.writeUTF(ch.tvgName)
                        out.writeInt(ch.streams.size)
                        for (url in ch.streams) {
                            out.writeUTF(url)
                            val headers = ch.streamHeaders[url].orEmpty()
                            out.writeInt(headers.size)
                            for ((key, value) in headers) {
                                out.writeUTF(key)
                                out.writeUTF(value)
                            }
                        }
                        if (++written == first.size && rest.isNotEmpty()) out.writeLong(crc.value)
                    }
                    out.writeLong(crc.value)
                }
                check(staging.length() <= MAX_INDEX_BYTES)
                android.system.Os.rename(staging.absolutePath, file.absolutePath)
            } finally {
                staging.delete()
            }
        }
    }

    fun read(preview: ((Feed) -> Unit)?): Feed? = runCatching {
        check(file.length() in 1..MAX_INDEX_BYTES)
        val crc = CRC32()
        DataInputStream(CheckedInputStream(file.inputStream().buffered(), crc)).use { input ->
            check(input.readInt() == VERSION)
            val stamp = input.readLong()
            check(stamp == source.lastModified() && input.readLong() == source.length())
            val host = input.readUTF()
            val entries = input.readInt()
            val rejected = input.readInt()
            val size = input.readInt().also { check(it in 1..100_000 && it <= entries) }
            val priority = input.readInt().also { check(it in 0..size) }
            val channels = arrayOfNulls<Channel>(size)
            repeat(size) { row ->
                val position = input.readInt()
                check(channels[position] == null)
                val id = input.readUTF()
                val name = input.readUTF()
                val group = input.readUTF()
                val tvgId = input.readUTF()
                val tvgName = input.readUTF()
                val urls = mutableListOf<String>()
                val headers = mutableMapOf<String, Map<String, String>>()
                repeat(input.readInt().also { check(it in 1..10_000) }) {
                    val url = input.readUTF()
                    urls.add(url)
                    val count = input.readInt().also { check(it in 0..3) }
                    if (count > 0) headers[url] = buildMap {
                        repeat(count) { put(input.readUTF(), input.readUTF()) }
                    }
                }
                channels[position] = Channel(id, name, group, tvgId = tvgId, tvgName = tvgName,
                    streams = urls, streamHeaders = headers)
                if (row + 1 == priority && priority < size) {
                    check(crc.value == input.readLong())
                    preview?.invoke(Feed(channels.filterNotNull(), entries, rejected, host, stamp))
                }
            }
            check(crc.value == input.readLong() && input.read() == -1)
            Feed(channels.requireNoNulls().asList(), entries, rejected, host, stamp)
        }
    }.getOrNull()
}
