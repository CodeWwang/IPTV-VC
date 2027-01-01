package com.fnos.iptv.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.fnos.iptv.tv.R
import com.fnos.iptv.tv.databinding.ItemChannelBinding
import com.fnos.iptv.tv.model.Channel

class ChannelAdapter(
    private val onHide: (Channel) -> Unit,
    private val onPlay: (Channel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {
    enum class EpgState { LOADING, READY, ERROR }

    private var channels: List<Channel> = emptyList()
    private var playingId: String? = null
    private var programmeProvider: (Channel) -> String = { "" }
    private var epgState: EpgState = EpgState.LOADING

    private val positions = HashMap<String, Int>()

    fun submit(list: List<Channel>) {
        if (channels === list) return
        val oldSize = channels.size
        val append = oldSize <= list.size && channels.indices.all { channels[it] == list[it] }
        channels = list
        if (!append) positions.clear()
        for (i in (if (append) oldSize else 0) until list.size) positions[list[i].id] = i
        if (!append) notifyDataSetChanged()
        else if (oldSize < list.size) notifyItemRangeInserted(oldSize, list.size - oldSize)
    }
    fun setPlaying(id: String?) {
        val old = playingId
        playingId = id
        if (old == id) return
        old?.let { positions[it] }?.let { notifyItemChanged(it, "playing") }
        id?.let { positions[it] }?.let { notifyItemChanged(it, "playing") }
    }
    fun setProgrammeProvider(provider: (Channel) -> String) { programmeProvider = provider }
    fun setEpgState(state: EpgState) {
        if (epgState != state) {
            epgState = state
            notifyDataSetChanged()
        }
    }
    fun positionOf(id: String?): Int = if (id == null) -1 else positions[id] ?: -1
    fun itemAt(position: Int): Channel? = channels.getOrNull(position)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun getItemCount() = channels.size

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(channels[position])
    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == "playing" }) holder.showPlaying(channels[position])
        else holder.bind(channels[position])
    }

    inner class Holder(private val b: ItemChannelBinding) : RecyclerView.ViewHolder(b.root) {
        fun showPlaying(ch: Channel) {
            val playing = ch.id == playingId
            b.activeBar.visibility = if (playing) View.VISIBLE else View.INVISIBLE
            b.root.isActivated = playing
            b.channelName.setTextColor(b.root.context.getColor(
                if (playing) R.color.accent_soft else R.color.text_primary
            ))
            b.channelChevron.alpha = if (playing) 1f else 0.72f
        }
        fun bind(ch: Channel) {
            b.channelName.text = ch.name
            val programme = programmeProvider(ch)
            b.programName.text = when {
                programme.isNotBlank() -> programme
                epgState == EpgState.LOADING -> "节目单加载中…"
                epgState == EpgState.ERROR -> "节目单获取失败"
                else -> "暂无节目单"
            }
            b.logoText.text = logoLabel(ch)
            showPlaying(ch)
            b.root.setOnClickListener { onPlay(ch) }
            b.root.setOnLongClickListener { onHide(ch); true }
            b.root.setOnFocusChangeListener { v, focused ->
                val lift = if (focused) 5f * v.resources.displayMetrics.density else 0f
                if (focused) {
                    v.animate().scaleX(1.012f).scaleY(1.012f).translationZ(lift).setDuration(90).start()
                } else {
                    v.animate().scaleX(1f).scaleY(1f).translationZ(lift).setDuration(90).start()
                }
            }
        }

        // Channel ids are always generated as "m3u:<group>:<name>", so match on the display name.
        private fun logoLabel(ch: Channel): String = when {
            ch.name.startsWith("CCTV", ignoreCase = true) -> ch.name.substringBefore(' ').replace("-", "\n", ignoreCase = false)
            ch.name.startsWith("CGTN", ignoreCase = true) -> "CGTN"
            else -> ch.name.take(4)
        }
    }
}
