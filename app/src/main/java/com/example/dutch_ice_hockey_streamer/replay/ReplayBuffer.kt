package com.example.dutch_ice_hockey_streamer.replay

import java.io.File
import java.util.ArrayDeque

/** Playback must discard [playbackOffsetUs] and stop after [durationUs], including audio. */
data class ReplayClip(
    val file: File,
    val playbackOffsetUs: Long,
    val durationUs: Long = 10_000_000,
    val ownership: ReplayClipOwnership = ReplayClipOwnership.TEMPORARY
) {
    val playbackEndUs get() = playbackOffsetUs + durationUs

    /** Persistent library files outlive playback, including rejection and cancellation paths. */
    fun releaseFile(): Boolean =
        ownership == ReplayClipOwnership.PERSISTENT || file.delete() || !file.exists()
}

enum class ReplayClipOwnership { TEMPORARY, PERSISTENT }

/** Pure rolling-window policy. Arrays become immutable once submitted. */
internal class ReplayBuffer(private val maxBytes: Long = ReplayWire.MAX_RING) {
    data class Sample(val track: Int, val ptsUs: Long, val flags: Int, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Sample

            if (track != other.track) return false
            if (ptsUs != other.ptsUs) return false
            if (flags != other.flags) return false
            if (!bytes.contentEquals(other.bytes)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = track
            result = 31 * result + ptsUs.hashCode()
            result = 31 * result + flags
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    data class Snapshot(
        val samples: List<Sample>, val keyframeUs: Long, val cutoffUs: Long, val endUs: Long,
        /** Mux time zero: the keyframe or an earlier AAC unit overlapping it. */
        val originUs: Long = keyframeUs
    ) {
        val playbackOffsetUs get() = cutoffUs - originUs
        val durationUs get() = endUs - cutoffUs
        val memoryBytes get() = samples.sumOf { it.bytes.size.toLong() + SAMPLE_OVERHEAD }
    }
    companion object { private const val SAMPLE_OVERHEAD = 128L }
    private val tracks = arrayOf(ArrayDeque<Sample>(), ArrayDeque<Sample>())
    private val last = longArrayOf(-1, -1)
    private var bytes = 0L
    private var reserved = 0L

    @Synchronized fun clear() {
        tracks.forEach { it.clear() }; last.fill(-1); bytes = 0
    }

    @Synchronized fun add(sample: Sample) {
        ReplayWire.check(sample.track in 0..1 && sample.ptsUs >= 0 &&
            sample.ptsUs > last[sample.track] && sample.bytes.size in 1..ReplayWire.MAX_PACKET - 14 &&
            sample.flags and ReplayWire.KEY_FRAME.inv() == 0, "Invalid or nonmonotonic sample")
        ReplayWire.check(last[sample.track] < 0 || sample.ptsUs - last[sample.track] <= 2_000_000,
            "Replay track has a discontinuity")
        last[sample.track] = sample.ptsUs
        tracks[sample.track].addLast(sample)
        bytes += sample.bytes.size + SAMPLE_OVERHEAD
        trim()
    }

    private fun trim() {
        val end = minOf(last[0], last[1])
        val horizon = (end - ReplayWire.RETAIN_US).coerceAtLeast(0)
        val key = tracks[0].lastOrNull {
            it.ptsUs <= horizon && it.flags and ReplayWire.KEY_FRAME != 0
        }?.ptsUs?.coerceAtLeast((horizon - ReplayWire.RETAIN_US).coerceAtLeast(0)) ?: horizon
        tracks.forEach { track ->
            while (track.isNotEmpty() && track.first.ptsUs < key) remove(track)
        }
        while (bytes + reserved > maxBytes) {
            val track = tracks.filter { it.isNotEmpty() }.minByOrNull { it.first.ptsUs } ?: break
            remove(track)
        }
    }

    private fun remove(track: ArrayDeque<Sample>) {
        bytes -= track.removeFirst().bytes.size + SAMPLE_OVERHEAD
    }

    private fun window(): Snapshot? {
        if (tracks.any { it.isEmpty() }) return null
        val end = minOf(last[0], last[1])
        if (end < ReplayWire.WINDOW_US) return null
        val cutoff = end - ReplayWire.WINDOW_US
        if (tracks.any { it.first.ptsUs > cutoff }) return null
        // An AAC access unit may straddle the cutoff. Keep that entire unit in pre-roll;
        // selecting a keyframe exactly at cutoff could otherwise lose its leading audio.
        val audioAtCutoff = tracks[1].lastOrNull { it.ptsUs <= cutoff } ?: return null
        val key = tracks[0].lastOrNull {
            it.ptsUs <= audioAtCutoff.ptsUs && it.flags and ReplayWire.KEY_FRAME != 0
        } ?: return null
        val audio = tracks[1].toList()
        // AAC decoders may hold back one unit and PTS rounding can leave a few samples short,
        // so keep one whole access unit of margin on both sides of the audio needed for
        // [cutoff, end): the unit overlapping the keyframe plus its predecessor, and the
        // first unit starting at or after end (when it has already arrived).
        val overlapping = audio.indexOfLast { it.ptsUs <= key.ptsUs }
        val first = if (overlapping < 0) audio.indexOfFirst { it.ptsUs >= key.ptsUs }
            else (overlapping - 1).coerceAtLeast(0)
        val after = audio.indexOfFirst { it.ptsUs >= end }
        val lastAudio = if (after < 0) audio.lastIndex else after
        if (first !in 0..lastAudio) return null
        val origin = minOf(key.ptsUs, audio[first].ptsUs)
        val samples = (tracks[0].filter { it.ptsUs >= key.ptsUs && it.ptsUs < end } +
            audio.subList(first, lastAudio + 1))
            .sortedWith(compareBy<Sample> { it.ptsUs }.thenBy { it.track })
        return Snapshot(samples, key.ptsUs, cutoff, end, origin).takeIf {
            it.memoryBytes <= maxBytes && it.playbackOffsetUs <= ReplayWire.RETAIN_US
        }
    }

    @Synchronized fun bufferedUs(): Long {
        if (window() != null) return ReplayWire.WINDOW_US
        if (tracks.any { it.isEmpty() }) return 0
        return (minOf(last[0], last[1]) - maxOf(tracks[0].first.ptsUs, tracks[1].first.ptsUs))
            .coerceIn(0, ReplayWire.WINDOW_US - 1)
    }

    @Synchronized fun snapshot(): Snapshot? {
        if (reserved != 0L) return null
        val snapshot = window() ?: return null
        // Reserve conservatively even while the snapshot and ring share the same arrays.
        reserved = snapshot.memoryBytes
        trim()
        return snapshot
    }

    @Synchronized fun releaseSnapshot() { reserved = 0; trim() }
    @Synchronized fun memoryBytes(): Long = bytes + reserved
}
