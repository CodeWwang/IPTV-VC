package com.fnos.iptv.tv.model

data class Channel(
    val id: String,
    val name: String,
    val group: String,
    val cnlid: String = "",
    val livepid: String = "",
    val defn: String = "fhd",
    val tvgId: String = "",
    val tvgName: String = "",
    val streams: List<String> = emptyList(),
    val streamHeaders: Map<String, Map<String, String>> = emptyMap()
)
