package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class SavedCaptureStorageTest {
    @Test fun deletionIsRestrictedToTheSelectedPackage() {
        // Disposable fixtures in cache: never touch actual files/scan_* packages.
        val cache=InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val fixture=Files.createTempDirectory(cache.toPath(),"capture-delete-test-").toFile()
        val root=File(fixture,"packages").apply { mkdirs() }
        val chosen=File(root,"scan_20990101_000001").apply { mkdirs() }
        val survivor=File(root,"scan_20990101_000002").apply { mkdirs() }
        val outside=File(fixture,"outside.txt").apply { writeText("keep") }
        val rootLink=File(root,"scan_20990101_000003").toPath()
        try {
            File(chosen,"rgb").mkdirs()
            File(chosen,"rgb/frame_00000.jpg").writeText("synthetic")
            File(chosen,"reconstruction_123").mkdirs()
            File(chosen,"reconstruction_123/photo_mesh.stm1").writeText("synthetic")
            File(survivor,"keep.txt").writeText("keep")
            SavedCaptureStorage.saveName(root,chosen.name,"  باکس آبی  ")
            assertEquals("باکس آبی",SavedCaptureStorage.name(chosen))
            assertEquals(survivor.name,SavedCaptureStorage.name(survivor))
            Files.createSymbolicLink(File(chosen,"external-link").toPath(),outside.toPath())
            Files.createSymbolicLink(rootLink,survivor.toPath())
            for(id in listOf("../outside.txt","scan_20990101_000003")) {
                try { SavedCaptureStorage.delete(root,id);fail("Invalid path must be rejected") }
                catch(expected: IllegalArgumentException) { /* bounded deletion */ }
            }
            SavedCaptureStorage.delete(root,chosen.name)
            assertFalse(chosen.exists())
            assertEquals("keep",File(survivor,"keep.txt").readText())
            assertEquals("keep",outside.readText())
            assertTrue(root.isDirectory)
        } finally {
            Files.deleteIfExists(rootLink)
            Files.deleteIfExists(File(chosen,"external-link").toPath())
            fixture.deleteRecursively()
        }
    }
}
