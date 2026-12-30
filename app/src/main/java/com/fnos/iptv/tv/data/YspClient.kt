package com.fnos.iptv.tv.data

import com.fnos.iptv.tv.crypto.CKeyManager
import com.fnos.iptv.tv.model.Channel
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class YspClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    private data class Cached(val url: String, val at: Long)
    private val cache = ConcurrentHashMap<String, Cached>()

    fun getPlayUrl(channel: Channel, forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh) cache[channel.id]?.takeIf { now - it.at < 60_000L }?.let { return it.url }

        val key = CKeyManager().generate(channel.cnlid)
        val flowId = UUID.randomUUID().toString().uppercase() + "_4330403"
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("bkliveinfo.ysp.cctv.cn")
            .apply {
                addQueryParameter("atime", "120")
                addQueryParameter("livepid", channel.livepid)
                addQueryParameter("cnlid", channel.cnlid)
                addQueryParameter("appVer", "V8.22.1035.3031")
                addQueryParameter("app_version", "300090")
                addQueryParameter("caplv", "1")
                addQueryParameter("cmd", "2")
                addQueryParameter("defn", channel.defn)
                addQueryParameter("device", "iPhone")
                addQueryParameter("encryptVer", "4.2")
                addQueryParameter("getpreviewinfo", "0")
                addQueryParameter("hevclv", "33")
                addQueryParameter("lang", "zh-Hans_JP")
                addQueryParameter("livequeue", "0")
                addQueryParameter("logintype", "1")
                addQueryParameter("nettype", "1")
                addQueryParameter("newnettype", "1")
                addQueryParameter("newplatform", "4330403")
                addQueryParameter("platform", "4330403")
                addQueryParameter("sdtfrom", "v3021")
                addQueryParameter("spacode", "23")
                addQueryParameter("spaudio", "1")
                addQueryParameter("spdemuxer", "6")
                addQueryParameter("spdrm", "2")
                addQueryParameter("spdynamicrange", "7")
                addQueryParameter("spflv", "1")
                addQueryParameter("spflvaudio", "1")
                addQueryParameter("sphdrfps", "60")
                addQueryParameter("sphttps", "0")
                addQueryParameter("spvcode", "MSgzMDoyMTYwLDYwOjIxNjB8MzA6MjE2MCw2MDoyMTYwKTsyKDMwOjIxNjAsNjA6MjE2MHwzMDoyMTYwLDYwOjIxNjAp")
                addQueryParameter("spvideo", "4")
                addQueryParameter("stream", "1")
                addQueryParameter("system", "1")
                addQueryParameter("sysver", "ios18.2.1")
                addQueryParameter("uhd_flag", "4")
                addQueryParameter("cKey", key.cKey)
                addQueryParameter("guid", key.guid)
                addQueryParameter("fntick", key.timestamp.toString())
                addQueryParameter("flowid", flowId)
                addQueryParameter("playbacktime", "0")
            }
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "qqlive")
            .header("Connection", "Keep-Alive")
            .header("Accept", "application/json")
            .build()

        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("取流接口 HTTP ${response.code}: ${body.take(180)}")
            val json = JSONObject(body)
            val code = json.optInt("iretcode", -1)
            if (code != 0) throw IllegalStateException("取流失败($code): ${json.optString("errinfo", "未知错误")}")
            val playUrl = json.optString("playurl")
            if (playUrl.isBlank()) throw IllegalStateException("取流接口未返回 playurl")
            cache[channel.id] = Cached(playUrl, now)
            return playUrl
        }
    }

    fun invalidate(channelId: String) { cache.remove(channelId) }
}
