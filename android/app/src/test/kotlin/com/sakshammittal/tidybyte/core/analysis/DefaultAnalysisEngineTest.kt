package com.sakshammittal.tidybyte.core.analysis

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitFaces
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitLabels
import com.sakshammittal.tidybyte.core.analysis.ml.MlKitText
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class DefaultAnalysisEngineTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val noModel = DefaultAnalysisEngine(app) { error("no model in this test") }

    @Test
    fun sha256ReadsTheRedactedBytesWithoutMediaLocation() = runTest {
        val item = mediaItem(7)
        shadowOf(app.contentResolver).registerInputStream(item.uri, ByteArrayInputStream("abc".toByteArray()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", noModel.sha256(item))
    }

    @Test
    fun sha256ReadsTheOriginalBytesWithMediaLocation() = runTest {
        val item = mediaItem(8)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
        shadowOf(app.contentResolver).registerInputStream(item.uri, ByteArrayInputStream("redacted".toByteArray()))
        shadowOf(app.contentResolver)
            .registerInputStream(MediaStore.setRequireOriginal(item.uri), ByteArrayInputStream("abc".toByteArray()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", noModel.sha256(item))
    }

    @Test
    fun sha256IsNullWhenTheFileCannotBeRead() = runTest {
        val item = mediaItem(9)
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("gone")
        }
        shadowOf(app.contentResolver).registerInputStream(item.uri, broken)
        assertNull(noModel.sha256(item))
    }

    @Test
    fun embeddingIsNullWhenTheModelFailsAndLoadsOnce() = runTest {
        var opens = 0
        val engine = DefaultAnalysisEngine(app) {
            opens++
            throw UnsatisfiedLinkError("no libtensorflowlite_jni")
        }
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        assertNull(engine.embedding(bitmap))
        assertNull(engine.embedding(bitmap))
        assertEquals(1, opens)
        engine.close()
    }

    @Test
    fun closeBeforeUseLoadsNothing() {
        var opens = 0
        DefaultAnalysisEngine(
            app,
            MlKitText { opens++; error("unused") },
            MlKitLabels { opens++; error("unused") },
            MlKitFaces { opens++; error("unused") },
        ) { opens++; error("unused") }.close()
        assertEquals(0, opens)
    }

    @Test
    fun mlKitFailuresReadAsFailedTextNoLabelsAndNoFace() = runTest {
        val engine = DefaultAnalysisEngine(
            app,
            MlKitText { error("no ML Kit") },
            MlKitLabels { error("no ML Kit") },
            MlKitFaces { error("no ML Kit") },
        ) { error("no model in this test") }
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val text = engine.text(bitmap)
        assertFalse(text.succeeded)
        assertFalse(text.isTextHeavy)
        assertTrue(engine.labels(bitmap, 0.1f).isEmpty())
        val faces = engine.faces(bitmap)
        assertEquals(0, faces.count)
        assertNull(faces.minEyeOpenProbability)
        assertNull(engine.motionPhoto(mediaItem(1)))
        engine.close()
    }
}
