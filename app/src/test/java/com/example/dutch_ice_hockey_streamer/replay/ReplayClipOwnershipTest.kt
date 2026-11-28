package com.example.dutch_ice_hockey_streamer.replay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayClipOwnershipTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun temporaryClipIsDeletedWhenReleased() {
        val file = files.newFile("temporary.mp4")
        val clip = ReplayClip(file, 0)
        assertTrue(clip.releaseFile())
        assertFalse(file.exists())
        assertTrue(clip.releaseFile())
    }

    @Test fun persistentClipSurvivesRepeatedRelease() {
        val file = files.newFile("saved.mp4")
        val clip = ReplayClip(file, 0, ownership = ReplayClipOwnership.PERSISTENT)
        assertTrue(clip.releaseFile())
        assertTrue(clip.releaseFile())
        assertTrue(file.exists())
    }
}
