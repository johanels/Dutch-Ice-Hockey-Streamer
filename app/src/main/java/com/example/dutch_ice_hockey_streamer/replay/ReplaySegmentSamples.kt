package com.example.dutch_ice_hockey_streamer.replay

/**
 * An already-bounded batch, assembled by a future replay writer worker. PTS values use the same
 * time base for both tracks. The caller must establish AAC-LC 1024-frame access units;
 * audio coverage cannot be inferred safely for other AAC profiles or frame sizes.
 */
internal class ReplaySegmentSamples(
    val samples: List<Sample>,
    val videoEndUs: Long,
    val sampleRate: Int,
    maxBytes: Long
) {
    data class Sample(val track: Int, val ptsUs: Long, val keyFrame: Boolean, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Sample

            if (track != other.track) return false
            if (ptsUs != other.ptsUs) return false
            if (keyFrame != other.keyFrame) return false
            if (!bytes.contentEquals(other.bytes)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = track
            result = 31 * result + ptsUs.hashCode()
            result = 31 * result + keyFrame.hashCode()
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    val videoStartUs: Long
    val audioStartUs: Long
    val audioEndUs: Long
    val originUs: Long
    val byteCount: Long

    init {
        require(sampleRate in 8_000..192_000 && maxBytes > 0)
        require(samples.size in 2..MAX_SAMPLES) { "Invalid segment sample count" }
        var byteCount = 0L
        val lastPts = longArrayOf(-1, -1)
        var firstVideo: Sample? = null
        var firstAudio: Sample? = null
        var lastAudio: Sample? = null
        // Two microseconds cover independently rounded PTS values at all supported sample rates.
        val audioUnitUs = (1024L * 1_000_000 + sampleRate - 1) / sampleRate
        val minAudioUnitUs = 1024L * 1_000_000 / sampleRate
        samples.forEach { sample ->
            require(sample.track in 0..1 && sample.ptsUs >= 0 && sample.bytes.isNotEmpty())
            require(sample.bytes.size <= ReplayWire.MAX_PACKET - 14)
            require(sample.ptsUs > lastPts[sample.track]) { "Nonmonotonic segment track" }
            require(sample.track == ReplayWire.VIDEO || !sample.keyFrame)
            require(sample.bytes.size.toLong() <= maxBytes - byteCount) { "Segment exceeds byte limit" }
            byteCount += sample.bytes.size
            lastPts[sample.track] = sample.ptsUs
            if (sample.track == ReplayWire.VIDEO) {
                if (firstVideo == null) firstVideo = sample
                require(sample.ptsUs < videoEndUs)
            } else {
                if (firstAudio == null) firstAudio = sample
                lastAudio?.let {
                    require(sample.ptsUs - it.ptsUs in (minAudioUnitUs - 2)..(audioUnitUs + 2)) {
                        "Discontinuous segment audio"
                    }
                }
                lastAudio = sample
            }
        }
        val video = requireNotNull(firstVideo) { "Segment has no video" }
        val audio = requireNotNull(firstAudio) { "Segment has no audio" }
        require(video.keyFrame) { "Segment must begin with a video keyframe" }
        require(videoEndUs > video.ptsUs && videoEndUs > lastPts[ReplayWire.VIDEO])
        require(lastPts[ReplayWire.AUDIO] <= Long.MAX_VALUE - audioUnitUs)
        videoStartUs = video.ptsUs
        audioStartUs = audio.ptsUs
        audioEndUs = lastPts[ReplayWire.AUDIO] + audioUnitUs
        originUs = minOf(videoStartUs, audioStartUs)
        this.byteCount = byteCount
        require(audioStartUs <= videoStartUs && audioEndUs >= videoEndUs) {
            "Segment audio must cover its video interval"
        }
    }

    companion object { private const val MAX_SAMPLES = 20_000 }
}
