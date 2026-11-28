package com.example.dutch_ice_hockey_streamer.replay

enum class ReplayLocation { THIS_DEVICE, SECOND_PHONE }
enum class ReplaySaveStatus { PENDING, READY, FAILED }
enum class ReplayPreparationStatus { NOT_PREPARED, PREPARING, READY, FAILED }

/** One physical copy of a capture. Copies on different devices share the capture ID. */
data class ReplayRecord(
    val captureId: String,
    val capturedAtMs: Long,
    val durationUs: Long,
    val location: ReplayLocation,
    val locationId: String,
    val localUri: String? = null,
    val remoteClipId: String? = null,
    val playbackOffsetUs: Long = 0,
    val thumbnailUri: String? = null,
    val saveStatus: ReplaySaveStatus,
    val preparationStatus: ReplayPreparationStatus = ReplayPreparationStatus.NOT_PREPARED,
    val available: Boolean = false
) {
    init {
        require(captureId.isNotBlank() && captureId.length <= 128)
        require(locationId.isNotBlank() && locationId.length <= 256)
        require(capturedAtMs >= 0 && durationUs > 0 && playbackOffsetUs >= 0)
        require(playbackOffsetUs <= Long.MAX_VALUE - durationUs)
        require(localUri == null || localUri.length in 1..4096)
        require(remoteClipId == null || remoteClipId.length in 1..256)
        require(thumbnailUri == null || thumbnailUri.length in 1..4096)
        if (saveStatus == ReplaySaveStatus.READY) {
            require(if (location == ReplayLocation.THIS_DEVICE) localUri != null else remoteClipId != null)
        }
    }
}
