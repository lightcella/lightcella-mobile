package com.lightcella.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderPathTest {
    @Test
    fun relativePathLosesItsSlash() {
        assertEquals("DCIM/Camera", MediaScanner.folderPath("DCIM/Camera/"))
    }

    @Test
    fun fullPathLosesTheVolumeAndTheFile() {
        assertEquals("DCIM/Camera", MediaScanner.folderPath("/storage/emulated/0/DCIM/Camera/IMG_1.jpg"))
        assertEquals("DCIM/Camera", MediaScanner.folderPath("/storage/1A2B-3C4D/DCIM/Camera/IMG_1.jpg"))
        assertEquals("", MediaScanner.folderPath("/storage/emulated/0/IMG_1.jpg"))
    }

    @Test
    fun aFullPathTellsTheVolume() {
        assertEquals("external", MediaScanner.legacyVolume("/storage/emulated/0/DCIM/Camera/IMG_1.jpg"))
        assertEquals("1a2b-3c4d", MediaScanner.legacyVolume("/storage/1A2B-3C4D/DCIM/Camera/IMG_1.jpg"))
        assertEquals("external", MediaScanner.legacyVolume("/sdcard/DCIM/IMG_1.jpg"))
    }
}
