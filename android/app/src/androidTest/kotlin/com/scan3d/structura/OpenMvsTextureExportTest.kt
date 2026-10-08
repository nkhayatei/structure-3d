package com.scan3d.structura

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OpenMvsTextureExportTest {
    @Test fun implicitSingleAtlasAndMultipleAtlasesExportWithoutCrashing() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"texture-export-${System.nanoTime()}")
        check(root.mkdir())
        try {
            OpenMvsReconstructor.verifyTextureExportNative(root.absolutePath)
            for(count in 1..2) {
                val obj=File(root,"atlas$count.obj").readText()
                assertEquals(2,obj.lineSequence().count {it.startsWith("f ")})
                val glb=File(root,"atlas$count.glb").readBytes()
                assertTrue(glb.size>100)
                assertEquals("glTF",String(glb,0,4,Charsets.US_ASCII))
            }
        }finally {
            require(root.canonicalFile.parentFile==context.cacheDir.canonicalFile)
            root.deleteRecursively()
        }
    }
}
