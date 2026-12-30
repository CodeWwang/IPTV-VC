package com.fnos.iptv.tv.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** One playback request. No HEAD, test manifest or test segment before ExoPlayer. */
internal object LiveHttp {
    private val publicDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).filterNot {
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isSiteLocalAddress ||
                    it.isLinkLocalAddress || it.isMulticastAddress ||
                    (it.address.size == 16 && (it.address[0].toInt() and 254) == 252)
            }.ifEmpty { throw UnknownHostException(hostname) }
    }

    val client = OkHttpClient.Builder().dns(publicDns)
        .connectTimeout(9, TimeUnit.SECONDS).readTimeout(14, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.host == "localhost" || url.host.endsWith(".local")) throw IOException("Invalid stream host")
            chain.proceed(chain.request())
        }.build()

    fun hlsFirst(address: String): Boolean {
        val path = address.toHttpUrlOrNull()?.encodedPath.orEmpty().lowercase()
        return path.substringAfterLast('.', "") !in setOf("ts", "flv", "mp4", "m2ts", "mp3", "aac", "mkv", "webm")
    }

    fun reason(error: Throwable): String {
        for (e in generateSequence(error) { it.cause }.take(12)) {
            when (e) {
                is UnknownHostException -> return "域名解析失败（DNS）"
                is javax.net.ssl.SSLException -> return "HTTPS 连接或证书校验失败"
                is java.net.SocketTimeoutException -> return "连接或读取超时"
                is java.net.ConnectException -> return "无法连接到服务器"
                is java.net.NoRouteToHostException -> return "没有可用的网络路由"
                is java.net.ProtocolException -> return "重定向或 HTTP 协议异常"
                is java.io.InterruptedIOException -> return "请求超时或中断"
                is EOFException -> return "服务器提前断开连接"
                is FeedException -> return e.message.orEmpty()
            }
        }
        return error.javaClass.simpleName
    }
}

/** Keep the final URI for relative HLS segments and apply the feed's headers on every request. */
internal class LiveDataSource(
    private val headers: Map<String, String>,
    private val client: OkHttpClient = LiveHttp.client
) : BaseDataSource(true) {
    private var response: Response? = null
    private var input: InputStream? = null
    private var remaining = -1L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val url = dataSpec.uri.toString().toHttpUrlOrNull() ?: throw IOException("Invalid stream URL")
        val builder = Request.Builder().url(url)
        for ((name, value) in headers) builder.header(name, value)
        for ((name, value) in dataSpec.httpRequestHeaders) builder.header(name, value)
        if (dataSpec.position != 0L || dataSpec.length >= 0L) {
            val end = if (dataSpec.length >= 0L) (dataSpec.position + dataSpec.length - 1).toString() else ""
            builder.header("Range", "bytes=${dataSpec.position}-$end")
            builder.header("Accept-Encoding", "identity")
        }
        val r = client.newCall(builder.build()).execute()
        response = r
        try {
            if (!r.isSuccessful) {
                throw HttpDataSource.InvalidResponseCodeException(
                    r.code, r.message, null, r.headers.toMultimap(), dataSpec, byteArrayOf())
            }
            val body = r.body ?: throw EOFException()
            val stream = body.byteStream()
            var skip = if (r.code == 200) dataSpec.position else 0L
            remaining = when {
                dataSpec.length >= 0L -> dataSpec.length
                body.contentLength() >= 0 -> (body.contentLength() - skip).coerceAtLeast(0)
                else -> -1L
            }
            while (skip > 0L) {
                val n = stream.skip(skip)
                if (n > 0) skip -= n
                else if (stream.read() == -1) throw EOFException() else skip--
            }
            input = stream
            started = true
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val size = if (remaining < 0L) length else minOf(remaining, length.toLong()).toInt()
        val n = checkNotNull(input).read(buffer, offset, size)
        if (n < 0) {
            if (remaining > 0) throw EOFException()
            return C.RESULT_END_OF_INPUT
        }
        if (remaining >= 0) remaining -= n.toLong()
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = response?.request?.url?.let { Uri.parse(it.toString()) }
    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap().orEmpty()

    override fun close() {
        input = null
        response?.close()
        response = null
        if (started) {
            started = false
            transferEnded()
        }
    }
}
