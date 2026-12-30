package com.fnos.iptv.tv.model

data class EpgProgram(
    val channel: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val desc: String = ""
)
