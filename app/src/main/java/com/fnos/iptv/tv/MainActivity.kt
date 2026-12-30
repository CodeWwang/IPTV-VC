package com.fnos.iptv.tv

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import com.fnos.iptv.tv.data.LiveDataSource
import com.fnos.iptv.tv.data.LiveHttp
import com.fnos.iptv.tv.data.Feed
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.recyclerview.widget.LinearLayoutManager
import com.fnos.iptv.tv.data.ChannelRepository
import com.fnos.iptv.tv.data.ChannelVisibility
import com.fnos.iptv.tv.data.ChannelOrder
import com.fnos.iptv.tv.data.ChannelNavigation
import androidx.core.view.doOnNextLayout
import androidx.media3.common.Tracks
import com.fnos.iptv.tv.data.EpgRepository
import com.fnos.iptv.tv.data.LiveSources
import com.fnos.iptv.tv.data.M3uPlaylist
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.fnos.iptv.tv.databinding.ActivityMainBinding
import com.fnos.iptv.tv.model.Channel
import com.fnos.iptv.tv.ui.ChannelAdapter
import com.fnos.iptv.tv.ui.EpgProgramAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {
    companion object {
        private const val TAG = "FnosIptvTV"
        private const val STALL_CHECK_MS = 3_000L
        private const val STALL_RECOVER_MS = 9_000L
        private const val TOUCH_CONTROLS_HIDE_MS = 5_000L
    }

    private lateinit var b: ActivityMainBinding
    private lateinit var player: ExoPlayer
    private lateinit var adapter: ChannelAdapter
    private lateinit var epgAdapter: EpgProgramAdapter
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var sources: LiveSources
    private val attempted = mutableSetOf<String>()
    private lateinit var epg: EpgRepository

    private var allChannels: List<Channel> = emptyList()
    private var filteredChannels: List<Channel> = emptyList()
    private var playing: Channel? = null
    private var category = "全部"
    private val navigation = ChannelNavigation()
    private var indexedGuide = false
    private var manualRefresh = false
    private var refreshing = false
    private var completeFeed = false
    private var visibilityRevision = 0
    private var searchQuery = ""
    private var userBrowsed = false
    private var drawerVisible = true
    private var epgDrawerVisible = false
    private var playJob: Job? = null
    private var epgJob: Job? = null
    private var epgLoadStarted = false
    private var retryCount = 0
    private var playGeneration = 0L
    private var currentQuality = ""
    private var lastHttpFailure: Pair<InvalidResponseCodeException, String>? = null
    private var firstFailure: String? = null
    private var readySince = 0L
    private var touchUi = false
    private var touchControlsVisible = false
    private lateinit var touchGestureDetector: GestureDetector

    // 直播卡顿监测：有些 CDN/临时播放地址失效时 ExoPlayer 会长时间停在 BUFFERING，
    // 不一定立刻回调 onPlayerError。这里用播放进度作为第二层自愈机制。
    private var lastPlayerPositionMs = 0L
    private var lastProgressAtMs = 0L
    private var recoveringFromStall = false

    private val hideOverlay = Runnable { b.channelOverlay.isVisible = false }
    private val hideDrawer = Runnable { if (drawerVisible) setDrawer(false) }
    private val hideTouchControls = Runnable { hideTouchControls() }
    private val refreshEpgLabels = object : Runnable {
        override fun run() {
            // EPG lookups stay indexed, so refreshing visible labels is cheap on TV hardware.
            if (epg.isReady) {
                adapter.notifyDataSetChanged()
                playing?.let { updateOverlay(it, false) }
                if (epgDrawerVisible) refreshEpgDrawer(focusCurrent = false)
            }
            handler.postDelayed(this, 60_000L)
        }
    }

    private val stallWatchdog = object : Runnable {
        override fun run() {
            if (::player.isInitialized && player.playWhenReady && playing != null) {
                val now = SystemClock.elapsedRealtime()
                val pos = player.currentPosition
                val progressed = abs(pos - lastPlayerPositionMs) >= 250L

                if (progressed) {
                    if (readySince > 0 && now - readySince >= 30000L) {
                        retryCount = 0
                        firstFailure = null
                    }
                    lastPlayerPositionMs = pos
                    lastProgressAtMs = now
                    recoveringFromStall = false
                    evaluateRoute(now)
                } else if (lastProgressAtMs == 0L) {
                    lastProgressAtMs = now
                } else {
                    val stalledFor = now - lastProgressAtMs
                    val stateCanStall = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
                    val threshold = if (player.playbackState == Player.STATE_BUFFERING) 20_000L else STALL_RECOVER_MS
                    if (stateCanStall && stalledFor >= threshold && !recoveringFromStall) {
                        recoverLiveStream("播放进度 ${stalledFor / 1000}s 未推进")
                    }
                }
            }
            handler.postDelayed(this, STALL_CHECK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )

        val isTvDevice =
            resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
                packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        touchUi = !isTvDevice && packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        epg = EpgRepository(this)
        sources = LiveSources(applicationContext)

        setupPlayer()
        setupDrawer()
        setupEpgDrawer()
        setupSearch()
        setupTouchUi()
        setupBackNavigation()
        positionLoading(animate = false)
        b.loading.setLoading(true)
        if (!touchUi) b.root.requestFocus()
        startChannels()
        handler.post(stallWatchdog)
    }

    private val refreshNow = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var feed: Feed? = null
    private var feedState = "正在请求订阅"
    private var mediaState = "等待选台"
    private var lastRefreshAt = 0L
    private var currentHls = true
    private var alternateFormatTried = false

    private fun updateFeedStatus(state: String) {
        feedState = state
        val count = feed?.let { " · ${allChannels.size} 台" }.orEmpty()
        b.feedStatus.text = "${BuildConfig.VERSION_NAME} · $state$count"
    }

    private fun showDiagnostics() {
        handler.removeCallbacks(hideDrawer)
        val detail = buildString {
            appendLine(ChannelRepository.SUBSCRIPTION)
            appendLine("状态  $feedState")
            feed?.let {
                val stamp = if (it.timestamp > 0L) SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(it.timestamp))
                    else "分批加载中"
                appendLine("清单  ${it.host} · $stamp")
                appendLine("原始 ${it.entries} 条，跳过 ${it.rejected} 条")
                appendLine("合并后 ${it.channels.size} 个频道，${it.routes} 条线路")
                appendLine("本机显示 ${allChannels.size} 台，已隐藏 ${hiddenChannels.size} 台")
            }
            playing?.let {
                appendLine()
                appendLine("${it.name} · ${it.group} · ${it.streams.size} 条线路")
                activeRoute?.let { url ->
                    val host = android.net.Uri.parse(url).host.orEmpty()
                    val mode = if (currentHls) "HLS" else "直连"
                    appendLine("$mode · $host")
                    val keys = it.streamHeaders[url]?.keys.orEmpty()
                    if (keys.isNotEmpty()) appendLine("播放参数  ${keys.joinToString()}")
                }
                appendLine(mediaState)
            }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("${getString(R.string.app_name)} · 订阅诊断")
            .setMessage(detail)
            .setPositiveButton("刷新订阅") { _, _ -> requestRefresh() }
            .setNegativeButton("关闭", null)
            .apply { if (playing != null) setNeutralButton("重播") { _, _ ->
                playing?.let { play(it) }
            } }
            .show()
    }

    private fun showAbout() {
        handler.removeCallbacks(hideDrawer)
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.about_title)
            .setMessage(getString(R.string.about_message, BuildConfig.VERSION_NAME))
            .setPositiveButton(R.string.about_confirm, null)
            .show()
    }

    private var hiddenChannels: List<Channel> = emptyList()
    private val channelPrefs by lazy { getSharedPreferences("channel_visibility_445569", MODE_PRIVATE) }

    private fun confirmHide(channel: Channel) {
        handler.removeCallbacks(hideDrawer)
        android.app.AlertDialog.Builder(this)
            .setTitle("隐藏「${channel.name}」？")
            .setMessage("仅在本机隐藏。刷新订阅后仍然生效，可在「已隐藏」中恢复。")
            .setPositiveButton("隐藏") { _, _ -> changeVisibility(channel, true) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showHidden() {
        handler.removeCallbacks(hideDrawer)
        val snapshot = hiddenChannels
        if (snapshot.isEmpty()) return
        val labels = snapshot.map { "${it.name}  ·  ${it.group}" }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("已隐藏 · 选择频道恢复")
            .setItems(labels) { _, index -> changeVisibility(snapshot[index], false) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun changeVisibility(channel: Channel, hide: Boolean) {
        val data = feed ?: return
        val hidden = channelPrefs.getStringSet("hidden", emptySet()).orEmpty().toMutableSet()
        val restored = channelPrefs.getStringSet("restored", emptySet()).orEmpty().toMutableSet()
        if (hide) {
            hidden.add(channel.id)
            restored.remove(channel.id)
        } else {
            hidden.remove(channel.id)
            restored.add(channel.id)
        }
        channelPrefs.edit().putStringSet("hidden", hidden).putStringSet("restored", restored).apply()
        val oldPosition = adapter.positionOf(channel.id)
        visibilityRevision++
        val (visible, suppressed) = splitChannels(data)
        displayFeed(data, visible, suppressed, partial = !completeFeed, manual = false)
        val message = if (hide) "已隐藏 ${channel.name}" else "已恢复 ${channel.name}"
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
        if (drawerVisible && filteredChannels.isNotEmpty()) {
            val pos = if (hide) oldPosition.coerceIn(0, filteredChannels.lastIndex)
                else adapter.positionOf(channel.id).coerceAtLeast(0)
            focusChannel(pos)
        }
    }

    private fun splitChannels(data: Feed) = ChannelVisibility.split(data.channels,
        channelPrefs.getStringSet("hidden", emptySet()).orEmpty(),
        channelPrefs.getStringSet("restored", emptySet()).orEmpty())

    private fun displayFeed(
        data: Feed, visible: List<Channel>, suppressed: List<Channel>, partial: Boolean, manual: Boolean
    ) {
        val firstLoad = allChannels.isEmpty()
        val waitingForInitial = playing == null && !userBrowsed
        val focusId = focusedChannelId()
        val focusInList = b.channelList.hasFocus()
        val focusInTabs = b.categories.hasFocus()
        feed = data
        hiddenChannels = suppressed
        allChannels = visible
        updateFeedStatus(feedState)
        if (category != "全部" && visible.none { it.group == category }) category = "全部"
        buildTabs()
        updateTabs()
        applyFilter()
        if (visible.isEmpty()) {
            cancelZap()
            playJob?.cancel()
            playGeneration++
            playing = null
            updateAudioButton(Tracks.EMPTY)
            activeRoute = null
            player.stop()
            player.clearMediaItems()
            adapter.setPlaying(null)
            b.channelOverlay.isVisible = false
            showError("所有频道已隐藏，请在频道栏选择「已隐藏」恢复")
            setDrawer(true)
            return
        }
        val current = visible.firstOrNull { it.id == playing?.id }
        if (current == null) {
            val saved = getPreferences(MODE_PRIVATE).getString("last_channel", null)
            // Never replace a remembered station just because its group hasn't arrived yet.
            if (!partial || saved == null || visible.any { it.id == saved }) {
                val initial = M3uPlaylist.initial(visible, saved)
                if (playing != null) {
                    navigation.reset()
                    if (!drawerVisible) restoreSelection()
                } else if (waitingForInitial && saved == initial.id &&
                    getPreferences(MODE_PRIVATE).getString("last_group", null) == initial.group) {
                    navigation.commit(initial.group, "", initial)
                    restoreSelection()
                }
                play(initial)
            }
        } else {
            // Keep a working stream connected while metadata and routes change in the background.
            val changed = current.streamHeaders != playing?.streamHeaders || current.streams != playing?.streams
            playing = current
            updateAudioButton()
            if ((changed || manual) && player.playbackState == Player.STATE_IDLE && playJob?.isActive != true) {
                play(current)
            }
        }
        if (drawerVisible && waitingForInitial && (firstLoad || playing != null)) {
            focusChannel(adapter.positionOf(playing?.id).coerceAtLeast(0))
            if (playing != null) handler.postDelayed(hideDrawer, 6_000L)
        } else if (drawerVisible && focusInList) {
            focusChannel(adapter.positionOf(focusId).coerceAtLeast(0))
        } else if (drawerVisible && focusInTabs) {
            tabs[category]?.requestFocus()
        }
    }

    private fun toast(text: String) =
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun requestRefresh() {
        handler.removeCallbacks(hideDrawer)
        if (manualRefresh) {
            toast("正在刷新订阅，请稍候")
            return
        }
        manualRefresh = true
        toast("正在刷新订阅")
        b.feedRefresh.text = "刷新中"
        if (!refreshing) refreshNow.trySend(Unit)
    }

    private suspend fun publish(data: Feed, partial: Boolean): Boolean {
        val revision = visibilityRevision
        val previous = feed
        val (ordered, lists, changed) = withContext(Dispatchers.Default) {
            val ordered = data.copy(channels = ChannelOrder.arrange(data.channels))
            Triple(ordered, splitChannels(ordered), ordered.channels != previous?.channels)
        }
        val (visible, suppressed) = if (revision == visibilityRevision) lists else splitChannels(ordered)
        if (partial && (visible.isEmpty() || visible.size < allChannels.size)) return false
        if (changed || !completeFeed) {
            displayFeed(ordered, visible, suppressed, partial, !partial && manualRefresh)
        } else {
            feed = ordered
            if (manualRefresh && player.playbackState == Player.STATE_IDLE && playJob?.isActive != true)
                playing?.let { play(it) }
        }
        if (!partial) {
            completeFeed = true
            if (!indexedGuide || changed) {
                val guideChanged = withContext(Dispatchers.Default) { epg.setChannels(data.channels) }
                indexedGuide = true
                if (guideChanged && epgLoadStarted) {
                    epgJob?.cancel()
                    epgLoadStarted = false
                    startEpgLoad()
                } else if (!epgLoadStarted) {
                    handler.postDelayed({ startEpgLoad() }, if (player.isPlaying) 1500L else 15_000L)
                }
            }
        }
        return changed
    }

    // Only startup uses previews. A refresh never replaces a complete list with a partial one.
    private suspend fun loadFeed(repository: ChannelRepository, local: Boolean): Feed? =
        kotlinx.coroutines.coroutineScope {
            val previews = kotlinx.coroutines.channels.Channel<Feed>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val consumer = launch {
                for (part in previews) {
                    updateFeedStatus(if (local) "读取缓存中" else "继续加载中")
                    publish(part, true)
                }
            }
            val preview: ((Feed) -> Unit)? = if (feed == null) ({ part -> previews.trySend(part); Unit }) else null
            try {
                withContext(Dispatchers.IO) {
                    if (local) repository.cachedFeed(preview) else repository.refreshFeed(preview)
                }
            } finally {
                previews.close()
                consumer.join()
            }
        }

    private fun startChannels() {
        val repository = ChannelRepository(applicationContext)
        b.feedDetails.setOnClickListener { showDiagnostics() }
        b.feedRefresh.setOnClickListener { requestRefresh() }
        b.aboutButton.setOnClickListener { showAbout() }
        lifecycleScope.launch {
            updateFeedStatus("读取缓存")
            val cached = loadFeed(repository, local = true)
            if (cached != null) {
                publish(cached, false)
                updateFeedStatus("本地缓存")
            }
            var wait = cached?.refreshDelay(System.currentTimeMillis()) ?: 0L
            while (isActive) {
                if (wait > 0) kotlinx.coroutines.withTimeoutOrNull(wait) { refreshNow.receive() }
                // A button press during cache loading can join the initial network request.
                refreshNow.tryReceive()
                refreshing = true
                b.feedRefresh.text = "刷新中"
                updateFeedStatus(if (feed == null) "获取订阅" else "刷新中")
                if (feed == null) {
                    b.loading.setLoading(true)
                    b.errorText.isVisible = false
                }
                lastRefreshAt = SystemClock.elapsedRealtime()
                try {
                    val online = checkNotNull(loadFeed(repository, local = false))
                    val changed = publish(online, false)
                    val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(online.timestamp))
                    updateFeedStatus(if (changed) "已更新 $time" else "已是最新 $time")
                    if (manualRefresh) toast(if (changed) "刷新完成，共 ${allChannels.size} 台" else "频道没有变化，共 ${allChannels.size} 台")
                    wait = ChannelRepository.REFRESH_MS
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = LiveHttp.reason(e)
                    wait = if (completeFeed) 5 * 60_000L else 30_000L
                    if (feed == null) {
                        updateFeedStatus(reason)
                        showError("订阅加载失败\n$reason\n30 秒后重试，也可在频道栏点「刷新」")
                        if (drawerVisible) b.feedRefresh.requestFocus()
                    } else {
                        updateFeedStatus(if (completeFeed) "保留原清单 · $reason" else "部分加载 · $reason")
                        if (playing == null && allChannels.isNotEmpty()) play(allChannels.first())
                    }
                    if (manualRefresh) toast("刷新失败，$reason" + if (feed != null) "，保留现有频道" else "")
                } finally {
                    manualRefresh = false
                    refreshing = false
                    b.feedRefresh.text = "刷新"
                }
            }
        }
    }

    private fun setupPlayer() {
        // TV 只有 2GB 内存时没必要缓存 50 秒以上的直播数据；控制在约 25 秒可降低峰值内存，
        // 同时保留足够的网络抖动余量。这不是“修内存泄漏”，而是主动压低播放器缓存占用。
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                12_000,  // minBufferMs
                25_000,  // maxBufferMs
                1_000,   // bufferForPlaybackMs
                3_500    // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(androidx.media3.exoplayer.audio.TeeAudioProcessor(audioMonitor)))
                    .build()
        }.setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            .build()
            .also { exo ->
                b.playerView.player = exo
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setPreferredAudioMimeTypes("audio/mp4a-latm", "audio/mpeg")
                    .setMaxAudioChannelCount(2)
                    .build()
                exo.addAnalyticsListener(object : AnalyticsListener {
                    override fun onLoadError(
                        eventTime: AnalyticsListener.EventTime,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                        error: java.io.IOException,
                        wasCanceled: Boolean
                    ) {
                        if (wasCanceled) return
                        val http = generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<InvalidResponseCodeException>().firstOrNull() ?: return
                        val stage = when (mediaLoadData.dataType) {
                            C.DATA_TYPE_MANIFEST -> "播放列表"
                            C.DATA_TYPE_MEDIA -> "视频分片"
                            C.DATA_TYPE_MEDIA_INITIALIZATION -> "初始化分片"
                            C.DATA_TYPE_DRM -> "密钥请求"
                            else -> "媒体请求"
                        }
                        lastHttpFailure = http to stage
                        Log.w(TAG, "$stage HTTP ${http.responseCode} host=${loadEventInfo.uri.host}")
                    }
                })
                exo.addListener(object : Player.Listener {
                    override fun onTracksChanged(tracks: Tracks) {
                        updateAudioButton(tracks)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_BUFFERING && readySince > 0 && activeRoute != null) {
                            val now = SystemClock.elapsedRealtime()
                            rebuffers.removeAll { now - it > 60000L }
                            rebuffers.add(now)
                            if (rebuffers.size >= 3) {
                                val generation = playGeneration
                                handler.post {
                                    if (generation == playGeneration && activeRoute != null) recoverLiveStream("一分钟内多次缓冲")
                                }
                            }
                        }
                        readySince = if (playbackState == Player.STATE_READY) SystemClock.elapsedRealtime() else 0L
                        b.loading.setLoading(playbackState == Player.STATE_BUFFERING)
                        if (playbackState == Player.STATE_READY) {
                            checkAudio()
                            mediaState = "$currentQuality · 播放就绪"
                            b.errorText.isVisible = false
                            lastPlayerPositionMs = exo.currentPosition
                            lastProgressAtMs = SystemClock.elapsedRealtime()
                            recoveringFromStall = false
                            // Give video startup priority. EPG is background work and starts only after picture is ready.
                            handler.postDelayed({ startEpgLoad() }, 1_500L)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val ch = playing ?: return
                        val http = generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<InvalidResponseCodeException>().firstOrNull()
                        val code = http?.responseCode
                        val stage = lastHttpFailure?.takeIf { it.first === http }?.second
                            ?: when (http?.dataSpec?.uri?.lastPathSegment?.substringAfterLast(".")?.lowercase()) {
                                "m3u8" -> "播放列表"
                                "ts", "m4s" -> "视频分片"
                                else -> "媒体请求"
                            }
                        val formatError = error.errorCode in setOf(
                            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        )
                        val detail = if (http == null) {
                            val cause = LiveHttp.reason(error)
                            if (cause == error.javaClass.simpleName) error.errorCodeName
                            else "$cause · ${error.errorCodeName}"
                        } else "$stage HTTP $code · $currentQuality\n${http.dataSpec.uri.host.orEmpty()}"
                        mediaState = detail
                        if (firstFailure == null) firstFailure = detail
                        val failed = activeRoute
                        if (formatError && !alternateFormatTried && failed != null) {
                            alternateFormatTried = true
                            val mode = !currentHls
                            val generation = playGeneration
                            handler.post {
                                if (generation == playGeneration) play(ch, true, failed, mode)
                            }
                            return
                        }
                        sources.reject(failed)
                        if (code in listOf(401, 403, 404, 410) &&
                            !refreshing && (lastRefreshAt == 0L || SystemClock.elapsedRealtime() - lastRefreshAt > 60_000L)) {
                            refreshNow.trySend(Unit)
                        }
                        val untried = ch.streams.any { it !in attempted }
                        val limit = when {
                            code == 429 || code == 451 -> 0
                            untried -> 3
                            code in listOf(400, 401, 403, 404, 410) || formatError -> 0
                            else -> 2
                        }
                        if (retryCount < limit) {
                            retryCount++
                            val generation = playGeneration
                            showError("${ch.name}  $detail\n正在重新取流（$retryCount/$limit）")
                            handler.postDelayed({
                                if (generation == playGeneration && playing?.id == ch.id)
                                    playing?.let { play(it, fromRetry = true) }
                            }, 1000L shl (retryCount - 1))
                        } else {
                            val hint = when (code) {
                                401, 403 -> "服务器拒绝访问，请检查账号权限或联系服务方"
                                429 -> "请求过于频繁，请稍后再试"
                                404, 410 -> "播放资源不存在或已过期"
                                in 500..599 -> "上游服务异常，请稍后再试"
                                else -> "打开频道栏，点「诊断」查看详情"
                            }
                            val previous = firstFailure?.takeIf { it != detail }?.let { "\n首次：$it" }.orEmpty()
                            showError("${ch.name} 播放失败\n$detail$previous\n$hint")
                        }
                    }
                })
            }
    }

    private fun setupDrawer() {
        b.drawerPanel.layoutParams = b.drawerPanel.layoutParams.apply { this.width = drawerWidthPx() }
        b.channelList.layoutManager = LinearLayoutManager(this)
        b.channelList.itemAnimator = null
        b.remoteHint.isVisible = !touchUi
        adapter = ChannelAdapter(onHide = ::confirmHide) { ch ->
            navigation.commit(category, searchQuery, ch)
            getPreferences(MODE_PRIVATE).edit().putString("last_group", category).apply()
            if (playing?.id != ch.id || (player.playbackState == Player.STATE_IDLE && playJob?.isActive != true)) play(ch)
            setDrawer(false)
        }
        adapter.setProgrammeProvider { epg.currentProgram(it)?.title.orEmpty() }
        adapter.setEpgState(ChannelAdapter.EpgState.LOADING)
        b.channelList.adapter = adapter

        b.audioOptions.setOnClickListener { audioOptions() }
    }

    private fun setupEpgDrawer() {
        b.epgPanel.layoutParams = b.epgPanel.layoutParams.apply { this.width = drawerWidthPx() }
        b.epgList.layoutManager = LinearLayoutManager(this)
        epgAdapter = EpgProgramAdapter()
        b.epgList.adapter = epgAdapter
    }

    private fun setupSearch() {
        fun search() {
            handler.removeCallbacks(hideDrawer)
            searchQuery = b.searchBox.text.toString().trim()
            applyFilter()
            focusChannel(0)
        }
        b.searchBox.setOnEditorActionListener { _, _, _ -> search(); true }
        b.searchBox.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP && (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER)) {
                search()
                true
            } else false
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (drawerVisible && event.actionMasked == MotionEvent.ACTION_DOWN) {
            userBrowsed = true
            handler.removeCallbacks(hideDrawer)
        }
        return super.dispatchTouchEvent(event)
    }

    private fun setupTouchUi() {
        if (!touchUi) {
            // Android TV / TV box: touch handles must never be shown. Remote control keeps
            // the existing LEFT=channels / RIGHT=EPG behaviour.
            touchControlsVisible = false
            b.leftTouchHandle.isVisible = false
            b.rightTouchHandle.isVisible = false
            return
        }

        // Phone/tablet: handles are intentionally hidden by default. They are only revealed
        // after the user taps the centre of the video, then auto-hide after a short timeout.
        hideTouchControls()

        b.leftTouchHandle.setOnClickListener {
            hideTouchControls()
            setDrawer(true)
        }
        b.rightTouchHandle.setOnClickListener {
            hideTouchControls()
            setEpgDrawer(true)
        }

        touchGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // When a drawer is open, tapping the exposed video closes it. Do not
                // immediately reveal the touch handles again; keep the picture clean.
                if (drawerVisible) {
                    setDrawer(false)
                    return true
                }
                if (epgDrawerVisible) {
                    setEpgDrawer(false)
                    return true
                }

                val width = b.playerView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val centreTap = e.x in (width * 0.28f)..(width * 0.72f)
                if (centreTap) {
                    if (touchControlsVisible) {
                        hideTouchControls()
                    } else {
                        showTouchControls()
                        playing?.let { updateOverlay(it, true) }
                    }
                    return true
                }

                // Side taps no longer leave permanent controls on screen. Keep them quiet;
                // edge swipes below are still available as a shortcut.
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) < dp(72) || abs(dx) < abs(dy) * 1.2f || abs(velocityX) < 350f) return false

                hideTouchControls()

                if (drawerVisible && dx < 0) {
                    setDrawer(false)
                    return true
                }
                if (epgDrawerVisible && dx > 0) {
                    setEpgDrawer(false)
                    return true
                }

                val width = b.playerView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                if (!drawerVisible && !epgDrawerVisible && dx > 0 && e1.x <= width * 0.32f) {
                    setDrawer(true)
                    return true
                }
                if (!drawerVisible && !epgDrawerVisible && dx < 0 && e1.x >= width * 0.68f) {
                    setEpgDrawer(true)
                    return true
                }
                return false
            }
        })

        b.playerView.setOnTouchListener { _, event ->
            touchGestureDetector.onTouchEvent(event)
        }
        updateTouchHandles()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    epgDrawerVisible -> setEpgDrawer(false)
                    drawerVisible -> setDrawer(false)
                    touchControlsVisible -> hideTouchControls()
                    else -> finish()
                }
            }
        })
    }

    private fun showTouchControls() {
        if (!touchUi || drawerVisible || epgDrawerVisible) return
        touchControlsVisible = true
        updateTouchHandles()
        handler.removeCallbacks(hideTouchControls)
        handler.postDelayed(hideTouchControls, TOUCH_CONTROLS_HIDE_MS)
    }

    private fun hideTouchControls() {
        touchControlsVisible = false
        handler.removeCallbacks(hideTouchControls)
        updateTouchHandles()
    }

    private fun updateTouchHandles() {
        val showHandles = touchUi && touchControlsVisible && !drawerVisible && !epgDrawerVisible
        b.leftTouchHandle.isVisible = showHandles
        b.rightTouchHandle.isVisible = showHandles
    }

    private fun drawerWidthPx(): Int {
        val screen = resources.displayMetrics.widthPixels
        if (!touchUi) return (screen * 0.285f).toInt().coerceAtLeast(dp(420)).coerceAtMost(screen)

        // Phones/tablets are much denser than TVs. 420dp can otherwise cover most of a phone screen.
        val minWidth = dp(300).coerceAtMost((screen * 0.65f).toInt())
        val maxWidth = (screen * 0.70f).toInt().coerceAtLeast(minWidth)
        return (screen * 0.46f).toInt().coerceIn(minWidth, maxWidth)
    }

    private val tabs = mutableMapOf<String, TextView>()

    private var categoryScroll: android.widget.HorizontalScrollView? = null
    private var restoreTab: TextView? = null

    private fun buildTabs() {
        val counts = allChannels.groupingBy { it.group }.eachCount()
        val keys = ChannelOrder.tabKeys(counts.keys)
        if (tabs.keys.toList() == keys && (restoreTab != null) == hiddenChannels.isNotEmpty()) {
            tabs.forEach { (key, tab) ->
                tab.text = "$key  " + if (key == "全部") allChannels.size else counts.getValue(key)
            }
            restoreTab?.text = "已隐藏  ${hiddenChannels.size}"
            return
        }
        restoreTab = null
        tabs.clear()
        b.categories.removeAllViews()
        val bar = android.widget.LinearLayout(this)
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(24))
            addView(bar)
        }
        categoryScroll = scroll
        scroll.isFocusable = false
        b.categories.addView(scroll, -1, dp(48))
        for (key in keys) {
            val tab = TextView(this).apply {
                val count = if (key == "全部") allChannels.size else counts.getValue(key)
                text = "$key  $count"
                textSize = 13f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = android.view.Gravity.CENTER
                isFocusable = true
                setSingleLine()
                setPadding(dp(15), 0, dp(15), 0)
                setBackgroundResource(R.drawable.tab_bg)
                setOnClickListener {
                    handler.removeCallbacks(hideDrawer)
                    changeCategory(key, enterList = true)
                }
            }
            tabs[key] = tab
            bar.addView(tab, android.widget.LinearLayout.LayoutParams(-2, dp(37)).apply {
                topMargin = dp(6)
                marginEnd = dp(6)
            })
        }
        if (hiddenChannels.isNotEmpty()) {
            val hiddenTab = TextView(this).apply {
                text = "已隐藏  ${hiddenChannels.size}"
                textSize = 13f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = android.view.Gravity.CENTER
                isFocusable = true
                setSingleLine()
                setPadding(dp(15), 0, dp(15), 0)
                setTextColor(getColor(R.color.accent_soft))
                setBackgroundResource(R.drawable.tab_bg)
                setOnClickListener { showHidden() }
            }
            restoreTab = hiddenTab
            bar.addView(hiddenTab, ChannelOrder.hiddenTabIndex(keys),
                android.widget.LinearLayout.LayoutParams(-2, dp(37)).apply {
                topMargin = dp(6)
                marginEnd = dp(6)
            })
            if (allChannels.isEmpty()) hiddenTab.post { if (drawerVisible) hiddenTab.requestFocus() }
        }
    }

    private fun updateTabs() {
        tabs.forEach { (key, tab) ->
            tab.isSelected = category == key
            tab.setTextColor(if (tab.isSelected) getColor(R.color.white) else getColor(R.color.text_primary))
        }
        val scroll = categoryScroll ?: return
        val tab = tabs[category] ?: return
        scroll.post {
            if (tabs[category] !== tab || restoreTab?.hasFocus() == true) return@post
            scroll.scrollTo((tab.left - (scroll.width - tab.width) / 2).coerceAtLeast(0), 0)
        }
    }

    private fun updateAudioButton(tracks: Tracks = player.currentTracks) {
        val title = AudioSelection.title(tracks, playing?.streams?.size ?: 0)
        if (title == null && b.audioOptions.hasFocus()) b.feedRefresh.requestFocus()
        b.audioOptions.isVisible = title != null
        b.audioOptions.text = title.orEmpty()
    }

    private fun audioOptions() {
        val channel = playing ?: return
        handler.removeCallbacks(hideDrawer)
        val generation = playGeneration
        val tracks = AudioSelection.supported(player.currentTracks)
        val routes = channel.streams.size > 1
        if (!routes && tracks.size < 2) {
            toast("当前频道没有可切换的音轨或线路")
            return
        }
        val items = mutableListOf<String>()
        if (routes) items.add("切换播放线路 · $currentQuality")
        if (tracks.size > 1) {
            items.add("自动选择音轨")
            tracks.forEachIndexed { i, (group, n) ->
                val f = group.getTrackFormat(n)
                val mark = if (group.isTrackSelected(n)) "✓ " else ""
                val count = if (f.channelCount > 0) " · ${f.channelCount} 声道" else ""
                val label = f.label ?: f.language ?: "默认"
                items.add("${mark}音轨 ${i + 1} · $label · ${f.sampleMimeType?.substringAfter('/') ?: "音频"}$count")
            }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("${channel.name} · ${b.audioOptions.text}")
            .setItems(items.toTypedArray()) { _, index ->
                if (generation != playGeneration) return@setItems
                val current = playing ?: return@setItems
                if (index == 0 && routes) {
                    val next = (current.streams.indexOf(activeRoute) + 1) % current.streams.size
                    play(current, forcedUrl = current.streams[next])
                    toast("正在切换到线路 ${next + 1}")
                } else {
                    val selected = index - (if (routes) 2 else 1)
                    val params = AudioSelection.select(player.trackSelectionParameters, player.currentTracks,
                        tracks.getOrNull(selected))
                    if (params == null) {
                        toast("音轨已更新，请重新选择")
                        return@setItems
                    }
                    player.trackSelectionParameters = params
                    toast(if (selected < 0) "已恢复自动选择音轨" else "已选择音轨 ${selected + 1}")
                }
                setDrawer(false)
            }.setNegativeButton("取消", null).show()
    }

    private var silentSwitches = 0
    private val audioMonitor = AudioMonitor()
    private var activeRoute: String? = null
    private var savedRoute = false
    private val rebuffers = mutableListOf<Long>()

    private fun evaluateRoute(now: Long) {
        val ch = playing ?: return
        val url = activeRoute ?: return
        if (!player.isPlaying || readySince <= 0) return
        val elapsed = now - readySince
        if (elapsed >= 22000 && audioMonitor.silent && silentSwitches < 2 && ch.streams.any { it !in attempted }) {
            silentSwitches++
            sources.reject(url)
            android.widget.Toast.makeText(this, "线路持续静音，正在换线", android.widget.Toast.LENGTH_SHORT).show()
            play(ch, fromRetry = true)
        } else if (!savedRoute && elapsed >= 30000 && audioMonitor.heard && !audioMonitor.silent) {
            savedRoute = true
            sources.remember(ch.id, url)
        }
    }

    private fun checkAudio() {
        val generation = playGeneration
        handler.postDelayed({
            if (playGeneration != generation || player.playbackState != Player.STATE_READY ||
                !player.playWhenReady || player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return@postDelayed
            val ch = playing ?: return@postDelayed
            if (silentSwitches < 2 && ch.streams.any { it !in attempted }) {
                silentSwitches++
                sources.reject(activeRoute)
                android.widget.Toast.makeText(this, "未找到可用音轨，正在换线", android.widget.Toast.LENGTH_SHORT).show()
                play(ch, fromRetry = true)
            } else {
                toast(if (ch.streams.size > 1) "无可用音轨，可在频道栏换线" else "当前线路未检测到可用音轨")
            }
        }, 4500L)
    }

    private fun applyFilter() {
        filteredChannels = navigation.filter(allChannels, category, searchQuery)
        b.noChannels.isVisible = allChannels.isNotEmpty() && filteredChannels.isEmpty()
        adapter.submit(filteredChannels)
        adapter.setPlaying(playing?.id)
    }

    private fun play(channel: Channel, fromRetry: Boolean = false, forcedUrl: String? = null, forceHls: Boolean? = null) {
        playJob?.cancel()
        playGeneration++
        activeRoute = null
        savedRoute = false
        readySince = 0L
        rebuffers.clear()
        player.stop()
        audioMonitor.reset()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
        recoveringFromStall = false
        playing = channel
        updateAudioButton(Tracks.EMPTY)
        adapter.setPlaying(channel.id)
        if (epgDrawerVisible) refreshEpgDrawer(focusCurrent = true)
        getPreferences(MODE_PRIVATE).edit().putString("last_channel", channel.id).apply()
        updateOverlay(channel, true)
        b.loading.setLoading(true)
        b.errorText.isVisible = false
        if (!fromRetry) {
            silentSwitches = 0
            attempted.clear()
            retryCount = 0
            firstFailure = null
        }
        lastHttpFailure = null
        val excluded = attempted.toSet()
        lastPlayerPositionMs = 0L
        lastProgressAtMs = SystemClock.elapsedRealtime()

        val generation = playGeneration
        playJob = lifecycleScope.launch {
            val url = forcedUrl ?: withContext(Dispatchers.IO) { sources.choose(channel, excluded) }
            if (generation != playGeneration) return@launch
            if (url == null) {
                mediaState = "频道没有可用的 HTTP 地址"
                showError("${channel.name}  $mediaState")
                return@launch
            }
            if (!fromRetry || forcedUrl == null) alternateFormatTried = false
            currentHls = forceHls ?: LiveHttp.hlsFirst(url)
            val headers = channel.streamHeaders[url].orEmpty()
            val factory = DataSource.Factory { LiveDataSource(headers) }
            lastProgressAtMs = SystemClock.elapsedRealtime()
            activeRoute = url
            attempted.add(url)
            currentQuality = "线路 ${channel.streams.indexOf(url) + 1}/${channel.streams.size}"
            mediaState = "$currentQuality · 正在连接"
            val item = MediaItem.fromUri(url)
            val mediaSource = if (currentHls) {
                HlsMediaSource.Factory(factory).createMediaSource(item)
            } else {
                ProgressiveMediaSource.Factory(factory).createMediaSource(item)
            }
            player.setMediaSource(mediaSource)
            player.prepare()
            player.playWhenReady = true
        }
    }

    private fun recoverLiveStream(reason: String) {
        val ch = playing ?: return
        sources.reject(activeRoute)
        if (retryCount >= 3) {
            player.stop()
            mediaState = "播放持续卡顿 · $currentQuality"
            showError("$mediaState，请重新选择频道")
            return
        }
        retryCount++
        recoveringFromStall = true
        lastProgressAtMs = SystemClock.elapsedRealtime()
        Log.w(TAG, "Recover ${ch.id}: $reason")
        play(ch, fromRetry = true)
    }

    private fun updateOverlay(channel: Channel, show: Boolean) {
        b.overlayChannelName.text = channel.name
        val current = epg.currentProgram(channel)
        val next = epg.nextProgram(channel)
        b.overlayProgram.text = when {
            current != null && next != null -> "${current.title}  ·  接下来：${next.title}"
            current != null -> current.title
            epg.lastError != null -> "节目单获取失败"
            epg.isReady -> "暂无节目单"
            else -> "节目单加载中…"
        }
        if (show) {
            b.channelOverlay.isVisible = true
            handler.removeCallbacks(hideOverlay)
            handler.postDelayed(hideOverlay, 4_000L)
        }
    }

    private fun startEpgLoad() {
        if (!indexedGuide || allChannels.isEmpty() || epgLoadStarted || isFinishing || isDestroyed) return
        epgLoadStarted = true
        Log.i(TAG, "Start EPG load after video startup")

        epgJob = lifecycleScope.launch {
            fun display() {
                adapter.setEpgState(if (epg.isReady) ChannelAdapter.EpgState.READY else ChannelAdapter.EpgState.ERROR)
                adapter.notifyDataSetChanged()
                playing?.let { updateOverlay(it, false) }
                if (epgDrawerVisible) refreshEpgDrawer(focusCurrent = false)
                handler.removeCallbacks(refreshEpgLabels)
                handler.postDelayed(refreshEpgLabels, 60_000L)
            }
            val fresh = withContext(Dispatchers.IO) { epg.loadCache() }
            if (epg.isReady) display()
            if (fresh) kotlinx.coroutines.delay(3600000L)
            var backoff = 30000L
            while (true) {
                val result = withContext(Dispatchers.IO) { runCatching { epg.refresh() } }
                display()
                if (result.isSuccess) {
                    backoff = 30000L
                    kotlinx.coroutines.delay(6 * 3600000L)
                } else {
                    kotlinx.coroutines.delay(backoff)
                    backoff = minOf(backoff * 2, 900000L)
                }
            }
        }
    }
    private fun showError(message: String) {
        b.loading.setLoading(false)
        b.errorText.text = message
        b.errorText.isVisible = true
    }

    private var focusVersion = 0

    private fun focusedPosition(): Int {
        val view = b.channelList.focusedChild ?: return -1
        return b.channelList.getChildAdapterPosition(view)
    }

    private fun focusedChannelId() = adapter.itemAt(focusedPosition())?.id

    private fun focusChannel(position: Int) {
        val version = ++focusVersion
        if (!drawerVisible) return
        if (filteredChannels.isEmpty()) {
            (if (allChannels.isEmpty()) restoreTab else tabs[category])?.requestFocus() ?: b.feedRefresh.requestFocus()
            return
        }
        val pos = position.coerceIn(0, filteredChannels.lastIndex)
        val list = b.channelList
        val target = list.findViewHolderForAdapterPosition(pos)?.itemView
        if (target != null && !list.hasPendingAdapterUpdates() && target.requestFocus()) return
        list.doOnNextLayout {
            if (version == focusVersion && drawerVisible) {
                list.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() ?: list.requestFocus()
            }
        }
        list.scrollToPosition(pos)
        list.requestLayout()
    }

    private fun browsePosition(): Int {
        val remembered = adapter.positionOf(navigation.remembered(category))
        return if (remembered >= 0) remembered else adapter.positionOf(playing?.id).coerceAtLeast(0)
    }

    private fun changeCategory(key: String, enterList: Boolean) {
        navigation.remember(category, focusedChannelId())
        category = key
        updateTabs()
        applyFilter()
        val pos = browsePosition()
        if (enterList) focusChannel(pos)
        else {
            focusVersion++
            tabs[key]?.requestFocus()
            if (filteredChannels.isNotEmpty()) b.channelList.scrollToPosition(pos)
        }
    }

    private fun restoreSelection() {
        if (navigation.selectedGroup !in tabs || playing?.let {
                navigation.selectedGroup != "全部" && it.group != navigation.selectedGroup
            } == true) navigation.reset()
        if (searchQuery != navigation.selectedQuery || category != navigation.selectedGroup) {
            searchQuery = navigation.selectedQuery
            category = navigation.selectedGroup
            updateTabs()
            applyFilter()
        }
        if (b.searchBox.text.toString() != searchQuery) b.searchBox.setText(searchQuery)
    }

    // Keep the indicator centred in the unobscured part of the picture.
    private fun positionLoading(animate: Boolean = true) {
        val offset = when {
            drawerVisible -> b.drawerPanel.layoutParams.width / 2f
            epgDrawerVisible -> -b.epgPanel.layoutParams.width / 2f
            else -> 0f
        }
        b.loading.animate().cancel()
        if (animate && b.loading.isVisible) {
            b.loading.animate().translationX(offset).setDuration(160L).start()
        } else b.loading.translationX = offset
    }

    private fun setDrawer(show: Boolean, returnFocus: Boolean = true) {
        if (show) hideTouchControls()
        if (show && epgDrawerVisible) setEpgDrawer(false, returnFocus = false)
        drawerVisible = show
        positionLoading()
        handler.removeCallbacks(hideDrawer)
        b.drawerPanel.animate().cancel()
        if (show) {
            b.drawerPanel.visibility = View.VISIBLE
            b.drawerPanel.translationX = -b.drawerPanel.width.toFloat()
            b.drawerPanel.animate().translationX(0f).setDuration(150).start()
            focusChannel(adapter.positionOf(playing?.id).coerceAtLeast(0))
            updateTouchHandles()
        } else {
            focusVersion++
            restoreSelection()
            b.drawerPanel.animate().translationX(-b.drawerPanel.width.toFloat()).setDuration(150).withEndAction {
                if (!drawerVisible) {
                    b.drawerPanel.visibility = View.GONE
                    if (returnFocus && !epgDrawerVisible) b.root.requestFocus()
                    updateTouchHandles()
                }
            }.start()
        }
    }

    private fun setEpgDrawer(show: Boolean, returnFocus: Boolean = true) {
        if (show) hideTouchControls()
        if (show && drawerVisible) setDrawer(false, returnFocus = false)
        epgDrawerVisible = show
        positionLoading()
        handler.removeCallbacks(hideDrawer)

        if (show) {
            refreshEpgDrawer(focusCurrent = true)
            b.epgPanel.visibility = View.VISIBLE
            val slideDistance = b.epgPanel.layoutParams.width.toFloat().coerceAtLeast(b.epgPanel.width.toFloat())
            b.epgPanel.translationX = slideDistance
            b.epgPanel.animate().translationX(0f).setDuration(200).start()
            updateTouchHandles()
        } else {
            val slideDistance = b.epgPanel.layoutParams.width.toFloat().coerceAtLeast(b.epgPanel.width.toFloat())
            b.epgPanel.animate().translationX(slideDistance).setDuration(200).withEndAction {
                b.epgPanel.visibility = View.GONE
                if (returnFocus && !drawerVisible) b.root.requestFocus()
                updateTouchHandles()
            }.start()
        }
    }

    private fun refreshEpgDrawer(focusCurrent: Boolean) {
        val channel = playing ?: return
        val now = System.currentTimeMillis()
        b.epgPanelTitle.text = channel.name
        val day = SimpleDateFormat("MM月dd日 EEEE", Locale.CHINA).format(Date(now))
        b.epgPanelSubtitle.text = "今日节目单 · $day"

        if (!epg.isReady) {
            epgAdapter.submit(emptyList(), now)
            b.epgList.isVisible = false
            b.epgStatus.isVisible = true
            b.epgStatus.text = if (epg.lastError != null) "节目单获取失败\n${epg.lastError}" else "节目单加载中…"
            return
        }

        val programmes = epg.programmesForToday(channel, now)
        epgAdapter.submit(programmes, now)
        if (programmes.isEmpty()) {
            b.epgList.isVisible = false
            b.epgStatus.isVisible = true
            b.epgStatus.text = "今日暂无节目单"
            return
        }

        b.epgStatus.isVisible = false
        b.epgList.isVisible = true
        if (focusCurrent) {
            val target = epgAdapter.nearestPosition().coerceIn(0, programmes.lastIndex)
            val lm = b.epgList.layoutManager as LinearLayoutManager
            b.epgList.post {
                lm.scrollToPositionWithOffset(target, dp(110))
                b.epgList.post {
                    b.epgList.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                        ?: b.epgList.requestFocus()
                }
            }
        }
    }

    private var pendingZap: String? = null
    private var lastStep = 0L
    private val commitZap = Runnable {
        val id = pendingZap ?: return@Runnable
        pendingZap = null
        val target = adapter.itemAt(adapter.positionOf(id))
        if (target != null && target.id != playing?.id) play(target)
        else playing?.let { updateOverlay(it, true) }
    }

    private fun cancelZap() {
        handler.removeCallbacks(commitZap)
        pendingZap = null
    }

    private fun previewZap(delta: Int, event: KeyEvent) {
        if (filteredChannels.isEmpty()) return
        if (event.repeatCount > 0 && event.eventTime - lastStep < 85L) return
        lastStep = event.eventTime
        val pos = adapter.positionOf(pendingZap ?: playing?.id)
        val next = navigation.step(pos, filteredChannels.size, delta)
        val target = filteredChannels[next]
        pendingZap = target.id
        b.overlayChannelName.text = target.name
        b.overlayProgram.text = "${target.group}   ·   ${next + 1} / ${filteredChannels.size}"
        b.channelOverlay.isVisible = true
        handler.removeCallbacks(hideOverlay)
        handler.removeCallbacks(commitZap)
        // Some remotes only report DOWN. A normal UP commits much sooner.
        handler.postDelayed(commitZap, if (event.repeatCount == 0) 650L else 300L)
    }

    private fun drawerKey(key: Int, repeat: Int): Boolean {
        val list = b.channelList.hasFocus()
        val bar = b.categories.hasFocus()
        val top = b.feedRefresh.hasFocus() || b.feedDetails.hasFocus() || b.aboutButton.hasFocus()
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val delta = if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (list || bar) {
                    if (tabs.isEmpty()) return true
                    if (repeat > 0 && SystemClock.uptimeMillis() - lastStep < 150L) return true
                    lastStep = SystemClock.uptimeMillis()
                    if (bar) {
                        val row = tabs.values.first().parent as android.view.ViewGroup
                        val pos = row.indexOfChild(currentFocus)
                        val target = row.getChildAt(navigation.step(pos, row.childCount, delta))
                        val group = tabs.entries.firstOrNull { it.value === target }?.key
                        if (group == null) target.requestFocus() else changeCategory(group, false)
                    } else {
                        val groups = tabs.keys.toList()
                        val next = navigation.step(groups.indexOf(category), groups.size, delta)
                        changeCategory(groups[next], true)
                    }
                    return true
                }
                if (top) {
                    val actions = listOf(b.feedDetails, b.feedRefresh, b.aboutButton)
                    val current = actions.indexOfFirst { it.hasFocus() }
                    val next = (current + delta).coerceIn(0, actions.lastIndex)
                    actions[next].requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (list && focusedPosition() == 0) {
                    if (repeat == 0) {
                        navigation.remember(category, focusedChannelId())
                        tabs[category]?.requestFocus()
                    }
                    return true
                }
                if (bar) {
                    if (repeat == 0) b.feedRefresh.requestFocus()
                    return true
                }
                if (top) {
                    (if ((b.feedRefresh.hasFocus() || b.aboutButton.hasFocus()) && b.audioOptions.isVisible)
                        b.audioOptions else b.searchBox).requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (bar) {
                    focusChannel(browsePosition())
                    return true
                }
                if (top) {
                    tabs[category]?.requestFocus()
                    return true
                }
                if (b.searchBox.hasFocus() || b.audioOptions.hasFocus()) {
                    b.feedRefresh.requestFocus()
                    return true
                }
                if (list && focusedPosition() == filteredChannels.lastIndex) {
                    if (repeat == 0) focusChannel(0)
                    return true
                }
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN -> if (list) {
                val delta = if (key == KeyEvent.KEYCODE_PAGE_DOWN) 8 else -8
                focusChannel(focusedPosition() + delta)
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (repeat == 0) {
                    if (list) {
                        navigation.remember(category, focusedChannelId())
                        tabs[category]?.requestFocus()
                    } else setDrawer(false)
                }
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (repeat == 0) setDrawer(false)
                return true
            }
        }
        return false
    }

    private val handledKeys = mutableSetOf<Int>()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        val channelKey = key == KeyEvent.KEYCODE_CHANNEL_UP || key == KeyEvent.KEYCODE_CHANNEL_DOWN
        val vertical = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
        if (event.action == KeyEvent.ACTION_UP && handledKeys.remove(key)) {
            if ((vertical || channelKey) && pendingZap != null) {
                handler.removeCallbacks(commitZap)
                if (event.isCanceled) cancelZap() else handler.postDelayed(commitZap, 65L)
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (drawerVisible) {
            userBrowsed = true
            handler.removeCallbacks(hideDrawer)
        }
        val repeat = event.repeatCount
        if (repeat > 0 && key in handledKeys && !vertical && !channelKey &&
            key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT &&
            key != KeyEvent.KEYCODE_PAGE_UP && key != KeyEvent.KEYCODE_PAGE_DOWN) return true

        val tuning = channelKey || (vertical && !drawerVisible && !epgDrawerVisible)
        if (tuning) {
            if (drawerVisible) setDrawer(false)
            if (epgDrawerVisible) setEpgDrawer(false)
            val up = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_CHANNEL_UP
            previewZap(if (up) -1 else 1, event)
        } else {
            if (pendingZap != null) {
                handler.removeCallbacks(commitZap)
                commitZap.run()
            }
            when {
                key == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> if (repeat == 0) audioOptions()
                drawerVisible -> if (!drawerKey(key, repeat)) return super.dispatchKeyEvent(event)
                key == KeyEvent.KEYCODE_MENU -> if (repeat == 0) setDrawer(true)
                epgDrawerVisible -> when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK -> if (repeat == 0) setEpgDrawer(false)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                    else -> return super.dispatchKeyEvent(event)
                }
                key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_CENTER ||
                    key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (repeat == 0) setDrawer(true)
                key == KeyEvent.KEYCODE_DPAD_RIGHT -> if (repeat == 0) setEpgDrawer(true)
                else -> return super.dispatchKeyEvent(event)
            }
        }
        handledKeys.add(key)
        return true
    }

    override fun onDestroy() {
        if (::b.isInitialized) b.loading.setLoading(false)
        handler.removeCallbacksAndMessages(null)
        playJob?.cancel()
        epgJob?.cancel()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
