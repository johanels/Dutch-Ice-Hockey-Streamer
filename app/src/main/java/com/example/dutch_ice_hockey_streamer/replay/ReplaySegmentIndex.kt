package com.example.dutch_ice_hockey_streamer.replay

/**
 * Index for finalized, independently decodable segments. The writer owns the files and must
 * report the actual audio coverage, not just the first and last AAC packet timestamps.
 */
internal class ReplaySegmentIndex(
    private val windowUs: Long = 30_000_000L,
    private val durationUs: Long = 10_000_000L,
    private val maxBytes: Long,
    private val maxSegments: Int = 256,
    private val maxLeases: Int = 2
) {
    data class Segment(
        val id: String,
        val startUs: Long,
        val endUs: Long,
        val audioStartUs: Long,
        val audioEndUs: Long,
        val bytes: Long
    ) {
        init {
            require(id.isNotBlank() && id.length <= 256)
            require(startUs in 0..<endUs)
            require(audioStartUs in 0..<audioEndUs)
            require(bytes > 0)
        }
    }

    data class Selection(
        val segments: List<Segment>,
        val cutoffUs: Long,
        val endUs: Long,
        val originUs: Long
    ) {
        val playbackOffsetUs: Long get() = cutoffUs - originUs
        val durationUs: Long get() = endUs - cutoffUs
    }

    inner class Lease internal constructor(val selection: Selection) : AutoCloseable {
        private var closed = false

        override fun close() = synchronized(this@ReplaySegmentIndex) {
            if (!closed) {
                closed = true
                activeLeases--
                selection.segments.forEach { segment ->
                    val remaining = requireNotNull(pins[segment.id]) - 1
                    if (remaining == 0) pins.remove(segment.id) else pins[segment.id] = remaining
                }
            }
        }
    }

    private val segments = ArrayList<Segment>()
    private val pins = HashMap<String, Int>()
    private val evicting = HashSet<String>()
    private var bytes = 0L
    private var activeLeases = 0

    init {
        require(durationUs in 1..windowUs)
        require(maxBytes > 0 && maxSegments > 0 && maxLeases > 0)
    }

    /** A rejection leaves the index untouched; the writer must dispose of the new file. */
    @Synchronized fun add(segment: Segment) {
        require(segments.none { it.id == segment.id }) { "Duplicate segment ID" }
        require(segments.lastOrNull()?.endUs?.let { it <= segment.startUs } != false) {
            "Overlapping or nonmonotonic video segments"
        }
        check(segments.size < maxSegments && segment.bytes <= maxBytes - bytes) {
            "Replay segment capacity exhausted"
        }
        segments += segment
        bytes += segment.bytes
    }

    /**
     * Select only closed segments. Their video intervals and audio coverage must be continuous.
     * A preceding segment is included when audio covering the cutoff predates its keyframe.
     */
    @Synchronized fun pin(endUs: Long): Lease? {
        if (endUs < durationUs || activeLeases >= maxLeases) return null
        val cutoff = endUs - durationUs
        val last = segments.indexOfFirst { it.startUs < endUs && it.endUs >= endUs }
        if (last < 0) return null
        var first = segments.indexOfLast { it.startUs <= cutoff }
        if (first !in 0..last) return null
        if (segments[first].audioStartUs > cutoff) first--
        if (first < 0) return null
        val selected = segments.subList(first, last + 1).toList()
        if (selected.any { it.id in evicting }) return null
        if (selected.first().startUs > cutoff || selected.first().audioStartUs > cutoff) return null
        if (selected.zipWithNext().any { (a, b) ->
                a.endUs != b.startUs || a.audioEndUs < b.audioStartUs
            }) return null
        if (selected.last().audioEndUs < endUs) return null
        val origin = minOf(selected.first().startUs, selected.first().audioStartUs)
        val selection = Selection(selected, cutoff, endUs, origin)
        selected.forEach { pins[it.id] = (pins[it.id] ?: 0) + 1 }
        activeLeases++
        return Lease(selection)
    }

    /**
     * Reserve expired, unpinned files for deletion. Reserved files cannot be selected until the
     * caller confirms deletion or cancels eviction. Keep one old segment for decoder/audio pre-roll.
     */
    @Synchronized fun reserveExpired(nowUs: Long): List<Segment> {
        require(nowUs >= 0)
        val horizon = (nowUs - windowUs).coerceAtLeast(0)
        val expired = segments.filter { it.endUs <= horizon }
        val keep = expired.lastOrNull()
        return expired.filter { it !== keep && it.id !in pins && it.id !in evicting }
            .onEach { evicting.add(it.id) }
    }

    /** Report each deletion separately; a failed deletion remains accounted for and retryable. */
    @Synchronized fun finishEviction(id: String, deleted: Boolean) {
        require(evicting.remove(id)) { "Segment is not reserved for eviction" }
        if (deleted) {
            val index = segments.indexOfFirst { it.id == id }
            check(index >= 0)
            bytes -= segments.removeAt(index).bytes
        }
    }

    @Synchronized fun storedBytes(): Long = bytes
}
