package com.fnos.iptv.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.fnos.iptv.tv.R
import com.fnos.iptv.tv.model.EpgProgram
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EpgProgramAdapter : RecyclerView.Adapter<EpgProgramAdapter.Holder>() {
    private var items: List<EpgProgram> = emptyList()
    private var nowMs: Long = System.currentTimeMillis()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    init {
        setHasStableIds(true)
    }

    fun submit(programmes: List<EpgProgram>, now: Long = System.currentTimeMillis()) {
        items = programmes
        nowMs = now
        notifyDataSetChanged()
    }

    fun refreshNow(now: Long = System.currentTimeMillis()) {
        nowMs = now
        notifyDataSetChanged()
    }

    fun currentPosition(): Int = items.indexOfFirst { nowMs >= it.startMs && nowMs < it.stopMs }

    fun nearestPosition(): Int {
        val current = currentPosition()
        if (current >= 0) return current
        val upcoming = items.indexOfFirst { it.startMs > nowMs }
        return if (upcoming >= 0) upcoming else (items.size - 1).coerceAtLeast(0)
    }

    override fun getItemId(position: Int): Long {
        val p = items[position]
        return p.startMs xor p.stopMs xor p.channel.hashCode().toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_epg_program, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val current = nowMs >= item.startMs && nowMs < item.stopMs
        val past = item.stopMs <= nowMs

        holder.time.text = "${timeFormat.format(Date(item.startMs))} - ${timeFormat.format(Date(item.stopMs))}"
        holder.title.text = item.title.ifBlank { "未命名节目" }
        holder.status.visibility = if (current) View.VISIBLE else View.GONE
        holder.indicator.visibility = if (current) View.VISIBLE else View.INVISIBLE
        holder.itemView.setBackgroundResource(if (current) R.drawable.epg_item_current_bg else R.drawable.epg_item_bg)
        holder.itemView.alpha = if (past && !current) 0.68f else 1f
    }

    override fun getItemCount(): Int = items.size

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val time: TextView = view.findViewById(R.id.programTime)
        val title: TextView = view.findViewById(R.id.programTitle)
        val status: TextView = view.findViewById(R.id.programStatus)
        val indicator: View = view.findViewById(R.id.currentIndicator)
    }
}
