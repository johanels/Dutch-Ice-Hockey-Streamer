package com.example.dutch_ice_hockey_streamer.replay

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Writes one validated segment on the caller's worker thread. This is not a rolling buffer:
 * the caller must bound the input queue, own rotation, and register/prune the finalized file.
 */
internal object ReplaySegmentMuxer {
    data class Written(val file: File, val segment: ReplaySegmentIndex.Segment)

    fun write(
        directory: File,
        videoFormat: MediaFormat,
        audioFormat: MediaFormat,
        samples: ReplaySegmentSamples,
        maxFileBytes: Long
    ): Written {
        require(directory.isDirectory) { "Segment directory is unavailable" }
        require(maxFileBytes > 0)
        require(videoFormat.getString(MediaFormat.KEY_MIME) == "video/avc")
        require(audioFormat.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm")
        require(audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) == samples.sampleRate)
        require(samples.byteCount <= maxFileBytes) { "Segment samples exceed file size limit" }
        val temp = File.createTempFile("replay-segment-", ".partial", directory)
        val complete = File(directory, temp.name.removeSuffix(".partial") + ".mp4")
        var published = false
        try {
            val muxer = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var started = false
            try {
                val tracks = intArrayOf(muxer.addTrack(videoFormat), muxer.addTrack(audioFormat))
                muxer.start()
                started = true
                val info = MediaCodec.BufferInfo()
                samples.samples.forEach { sample ->
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Segment write cancelled")
                    info.set(
                        0, sample.bytes.size, sample.ptsUs - samples.originUs,
                        if (sample.keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    )
                    muxer.writeSampleData(tracks[sample.track], ByteBuffer.wrap(sample.bytes), info)
                    if (temp.length() > maxFileBytes) throw IOException("Segment exceeds file size limit")
                }
                muxer.stop()
                started = false
            } finally {
                if (started) {
                    try {
                        muxer.stop()
                    } catch (e: IllegalStateException) {
                        com.example.dutch_ice_hockey_streamer.logging.AppLog.w("ReplaySegmentMuxer", "Could not stop incomplete muxer", e)
                    }
                }
                muxer.release()
            }
            val size = temp.length()
            if (size !in 1..maxFileBytes) throw IOException("Segment exceeds file size limit or is empty")
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            if (complete.exists() || !temp.renameTo(complete)) throw IOException("Could not finalize replay segment")
            published = true
            return Written(
                complete,
                ReplaySegmentIndex.Segment(
                    id = complete.name,
                    startUs = samples.videoStartUs,
                    endUs = samples.videoEndUs,
                    audioStartUs = samples.audioStartUs,
                    audioEndUs = samples.audioEndUs,
                    bytes = size
                )
            )
        } finally {
            if (!published && temp.exists() && !temp.delete()) {
                com.example.dutch_ice_hockey_streamer.logging.AppLog.e("ReplaySegmentMuxer", "Could not remove incomplete replay segment: ${temp.name}")
            }
        }
    }
}
