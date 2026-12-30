package com.fnos.iptv.tv.data

import android.content.Context
import android.util.Log
import android.util.Xml
import com.fnos.iptv.tv.model.Channel
import com.fnos.iptv.tv.model.EpgProgram
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * XMLTV EPG repository.
 *
 * v0.1.2 changes:
 * 1) Parse from a file stream instead of response.body.string(), avoiding a large temporary XML String.
 * 2) Resolve <programme channel="raw-id"> through <channel id="raw-id"><display-name>...</display-name>,
 *    matching the behaviour of the original fnOS project.
 * 3) Build a normalized channel index after parsing so UI lookups are O(programmes of one channel),
 *    not O(all programmes). This is important on low-end Android TV devices.
 * 4) Reuse one SimpleDateFormat during a parse instead of constructing regex/date objects per programme.
 */
class EpgRepository(private val context: Context) {
    companion object {
        private const val TAG = "FnosIptvTV.EPG"
        const val DEFAULT_EPG = "https://epg.136605.xyz/3days.xml"
        private const val CACHE_MS = 6 * 60 * 60 * 1000L
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile private var programmes: List<EpgProgram> = emptyList()
    @Volatile private var programmeIndex: Map<String, List<EpgProgram>> = emptyMap()
    @Volatile var lastError: String? = null
        private set

    val isReady: Boolean get() = programmeIndex.isNotEmpty()
    val programmeCount: Int get() = programmes.size

    private val cacheFile get() = File(context.cacheDir, "epg_guide_v2.xml")
    @Volatile private var keys: Set<String> = emptySet()

    fun setChannels(channels: List<Channel>): Boolean {
        val next = channels.flatMapTo(hashSetOf()) { candidateKeys(it) }
        if (keys == next) return false
        keys = next
        return true
    }

    private fun readGuide(file: File): List<EpgProgram> {
        val data = file.inputStream().buffered(65536).use { parse(it) }

        val now = System.currentTimeMillis()
        check(data.any { it.stopMs > now && it.startMs < now + 86400000L }) { "节目单已过期或频道不匹配" }
        return data
    }

    private fun publish(data: List<EpgProgram>) {
        programmeIndex = buildIndex(data)
        programmes = data
        lastError = null
    }

    fun loadCache(): Boolean {
        if (!cacheFile.exists()) return false
        return runCatching {
            publish(readGuide(cacheFile))
            System.currentTimeMillis() - cacheFile.lastModified() in 0L until CACHE_MS
        }.getOrDefault(false)
    }

    fun refresh() {
        for (url in listOf("https://epg.pw/xmltv/epg_CN.xml.gz", "$DEFAULT_EPG.gz", DEFAULT_EPG)) {
            val tmp = File.createTempFile("epg", ".xml", context.cacheDir)
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                downloadTo(tmp, url)
                val data = readGuide(tmp)
                android.system.Os.rename(tmp.absolutePath, cacheFile.absolutePath)
                publish(data)
                Log.i(TAG, "EPG $url: ${data.size} entries in ${android.os.SystemClock.elapsedRealtime()-start} ms")
                return
            } catch (e: Exception) {
                lastError = e.message
                Log.w(TAG, "EPG failed: $url", e)
            } finally {
                tmp.delete()
            }
        }
        error(lastError ?: "节目单下载失败")
    }
    fun currentProgram(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgram? {
        val index = programmeIndex
        if (index.isEmpty()) return null
        for (key in candidateKeys(channel)) {
            val list = index[key] ?: continue
            // Usually only tens/hundreds of programmes per channel for a 3-day XMLTV file.
            for (p in list) {
                if (nowMs >= p.startMs && nowMs < p.stopMs) return p
                if (p.startMs > nowMs) break
            }
        }
        return null
    }

    fun nextProgram(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgram? {
        val index = programmeIndex
        if (index.isEmpty()) return null
        for (key in candidateKeys(channel)) {
            val list = index[key] ?: continue
            list.firstOrNull { it.startMs > nowMs }?.let { return it }
        }
        return null
    }

    fun programmesFor(channel: Channel): List<EpgProgram> {
        val index = programmeIndex
        for (key in candidateKeys(channel)) {
            index[key]?.let { return it }
        }
        return emptyList()
    }

    /** Return only programmes that overlap the device's current local day. */
    fun programmesForToday(channel: Channel, nowMs: Long = System.currentTimeMillis()): List<EpgProgram> {
        val all = programmesFor(channel)
        if (all.isEmpty()) return emptyList()

        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = calendar.timeInMillis
        calendar.add(Calendar.DAY_OF_MONTH, 1)
        val dayEnd = calendar.timeInMillis

        return all.filter { it.startMs < dayEnd && it.stopMs > dayStart }
    }

    private fun downloadTo(tmp: File, url: String) {
        val req = Request.Builder()
            .url(url)
            // Keep the same broad UA policy used by the original fnOS backend.
            .header("User-Agent", "Mozilla/5.0 (Android TV; IPTV/${com.fnos.iptv.tv.BuildConfig.VERSION_NAME})")
            .build()

        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("EPG HTTP ${r.code}")
            val body = r.body ?: throw IllegalStateException("EPG 返回空响应")
            tmp.outputStream().buffered(64 * 1024).use { out ->
                val raw = body.byteStream().buffered()
                raw.mark(2)
                val gzip = raw.read() == 31 && raw.read() == 139
                raw.reset()
                (if (gzip) java.util.zip.GZIPInputStream(raw) else raw).use { input ->
                    val buffer = ByteArray(65536)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= 24 * 1024 * 1024) { "EPG too large" }
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
        if (tmp.length() <= 0L) throw IllegalStateException("EPG 下载内容为空")
    }

    private fun parse(input: InputStream): List<EpgProgram> {
        val parser = Xml.newPullParser()
        parser.setInput(input, "UTF-8")

        // Original fnOS index.cgi first maps XMLTV channel id -> first display-name and then
        // uses that display-name for programme matching. v0.1.1 omitted this mapping.
        val wanted = keys
        val channelNames = HashMap<String, String>(256)
        val rawProgrammes = ArrayList<EpgProgram>(12_000)
        val dateParser = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { isLenient = false }

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "channel" -> {
                        val id = parser.getAttributeValue(null, "id").orEmpty()
                        var firstDisplayName = ""
                        var inner = parser.next()
                        while (!(inner == XmlPullParser.END_TAG && parser.name == "channel")) {
                            if (inner == XmlPullParser.START_TAG && parser.name == "display-name") {
                                val value = parser.nextText().trim()
                                if (firstDisplayName.isBlank() && value.isNotBlank()) firstDisplayName = value
                            }
                            inner = parser.next()
                        }
                        if (id.isNotBlank() && firstDisplayName.isNotBlank()) {
                            // XMLTV providers can use a different display name for the same tvg-id.
                            channelNames[id] = if (normalize(firstDisplayName) !in wanted && normalize(id) in wanted)
                                id else firstDisplayName
                        }
                    }

                    "programme" -> {
                        val rawChannel = parser.getAttributeValue(null, "channel").orEmpty()
                        val start = parseXmlTvTime(parser.getAttributeValue(null, "start"), dateParser)
                        val stop = parseXmlTvTime(parser.getAttributeValue(null, "stop"), dateParser)
                        var title = ""
                        var desc = ""
                        var inner = parser.next()
                        while (!(inner == XmlPullParser.END_TAG && parser.name == "programme")) {
                            if (inner == XmlPullParser.START_TAG && parser.name == "title") {
                                title = parser.nextText().trim()
                            } else if (inner == XmlPullParser.START_TAG && parser.name == "desc") {
                                desc = parser.nextText().trim()
                            }
                            inner = parser.next()
                        }
                        if (rawChannel.isNotBlank() && start > 0 && stop > start) {
                            // If the XML follows normal XMLTV ordering, channelNames is already populated.
                            // If not, the post-pass below fixes any raw ids we saw early.
                            rawProgrammes += EpgProgram(
                                channel = channelNames[rawChannel] ?: rawChannel,
                                startMs = start,
                                stopMs = stop,
                                title = title,
                                desc = desc
                            )
                        }
                    }
                }
            }
            event = parser.next()
        }

        // Multiple providers can list the same station. Select one timeline per name.
        val now = System.currentTimeMillis()
        return rawProgrammes.groupBy { it.channel }.entries
            .groupBy { normalize(channelNames[it.key] ?: it.key) }
            .filterKeys { it in wanted }
            .flatMap { (name, feeds) ->
                feeds.maxByOrNull { feed ->
                    feed.value.count { it.stopMs > now && it.startMs < now + 86400000L } +
                        if (feed.value.any { now >= it.startMs && now < it.stopMs }) 10000 else 0
                }!!.value.distinctBy { it.startMs }.map { it.copy(channel = name) }
            }
    }

    private fun buildIndex(list: List<EpgProgram>): Map<String, List<EpgProgram>> {
        val mutable = HashMap<String, MutableList<EpgProgram>>(256)
        for (p in list) {
            val key = normalize(p.channel)
            if (key.isBlank()) continue
            mutable.getOrPut(key) { ArrayList(128) }.add(p)
        }
        return mutable.mapValues { (_, v) -> v.sortedBy { it.startMs } }
    }

    private val cctvNumber = Regex("^cctv[0-9]+[+]?(?:4k|8k)?")

    private fun candidateKeys(channel: Channel): Set<String> = LinkedHashSet<String>(6).apply {
        add(normalize(channel.tvgName))
        add(normalize(channel.name))
        if (channel.tvgId.isNotBlank()) add(normalize(channel.tvgId))
        val prefix = channel.name.substringBefore(' ')
        if (prefix != "CCTV" && prefix != "CGTN") add(normalize(prefix))
        if (prefix == "CCTV") add(normalize(channel.name.substringAfter(' ')))
        when (channel.name) {
            "福建东南卫视" -> add("东南卫视")
            "CGTN 阿拉伯语" -> add("cgtn阿语")
            "CGTN 西班牙语" -> add("cgtn西语")
        }
        listOf(channel.name, channel.tvgName).forEach { name ->
            cctvNumber.find(normalize(name))?.value?.let { add(it) }
        }
    }.filterTo(LinkedHashSet()) { it.isNotBlank() }

    /**
     * Keep '+' because CCTV-5 and CCTV-5+ are different channels.
     * Remove only cosmetic separators/descriptors used by XMLTV/channel names.
     */
    private fun normalize(value: String): String {
        var s = value.lowercase(Locale.ROOT)
            .replace("超高清", "")
            .replace("高清", "")
            .replace("频道", "")
            .replace("（", "")
            .replace("）", "")
            .replace("(", "")
            .replace(")", "")
            .replace("·", "")
            .replace("-", "")
            .replace("_", "")
        s = s.filterNot { it.isWhitespace() }
        return s
    }

    private fun parseXmlTvTime(value: String?, parser: SimpleDateFormat): Long {
        if (value.isNullOrBlank() || value.length < 14) return 0L
        return try {
            val date = value.substring(0, 14)
            var zone = "+0800"
            var i = 14
            while (i < value.length) {
                val c = value[i]
                if ((c == '+' || c == '-') && i + 4 < value.length) {
                    zone = value.substring(i, i + 5)
                    break
                }
                i++
            }
            parser.parse("$date $zone")?.time ?: 0L
        } catch (_: Throwable) {
            0L
        }
    }
}
