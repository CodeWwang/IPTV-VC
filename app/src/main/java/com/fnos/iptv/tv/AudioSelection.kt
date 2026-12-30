package com.fnos.iptv.tv

import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters

internal object AudioSelection {
    fun supported(tracks: Tracks) = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        .flatMap { group -> (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it } }

    fun title(tracks: Tracks, routeCount: Int): String? {
        val audio = supported(tracks).size > 1
        return when {
            audio && routeCount > 1 -> "音轨 / 换线"
            audio -> "音轨"
            routeCount > 1 -> "换线"
            else -> null
        }
    }

    // null selection restores automatic audio without changing video/subtitle overrides.
    fun select(parameters: TrackSelectionParameters, tracks: Tracks, choice: Pair<Tracks.Group, Int>?): TrackSelectionParameters? {
        val builder = parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
        if (choice != null) {
            val (group, track) = choice
            if (tracks.groups.none { it.type == C.TRACK_TYPE_AUDIO && it.mediaTrackGroup == group.mediaTrackGroup &&
                        track in 0 until it.length && it.isTrackSupported(track) }) return null
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track))
        }
        return builder.build()
    }
}
