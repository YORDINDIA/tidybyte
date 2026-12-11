package com.sakshammittal.tidybyte.spike

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.TrafficStats
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.sakshammittal.tidybyte.spike.Spike.log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SP7: the three bundled ML Kit features return results with no network use (run on tb36aosp, standard flavor). */
@RunWith(AndroidJUnit4::class)
class Sp7NoNetworkTest {
    @Test
    fun mlKitOffline() {
        Spike.grantMediaRead()
        val uid = Process.myUid()
        val tx0 = TrafficStats.getUidTxBytes(uid)
        val rx0 = TrafficStats.getUidRxBytes(uid)
        log("SP7 uid=$uid before tx=$tx0 rx=$rx0")

        val doc = bitmap("Pictures/TBSeed/Text/", "IMG_document_0.jpg")
        val text = Tasks.await(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(doc, 0)))
        log("SP7 text blocks=${text.textBlocks.size} chars=${text.text.length} first='${text.text.lineSequence().firstOrNull()}'")

        val scene = bitmap("Pictures/TBSeed/Distinct/", "distinct_landscape_0.jpg")
        val faceImg = bitmap("Pictures/TBSeed/Faces/", "face_01.jpg")
        val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
        val labels = Tasks.await(labeler.process(InputImage.fromBitmap(scene, 0))) +
            Tasks.await(labeler.process(InputImage.fromBitmap(faceImg, 0)))
        log("SP7 labels n=${labels.size} ${labels.joinToString { "${it.text}:${"%.2f".format(it.confidence)}" }}")

        val faceOpts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .build()
        val detector = FaceDetection.getClient(faceOpts)
        val faces = listOf("face_01.jpg", "face_02.jpg").flatMap { n ->
            Tasks.await(detector.process(InputImage.fromBitmap(bitmap("Pictures/TBSeed/Faces/", n), 0)))
        }
        log("SP7 faces n=${faces.size} ${faces.joinToString { "box=${it.boundingBox} leftEyeOpen=${it.leftEyeOpenProbability} smile=${it.smilingProbability}" }}")

        log("SP7b telemetry bind from this process: ${telemetryBinds().ifEmpty { listOf("none") }}")

        val tx1 = TrafficStats.getUidTxBytes(uid)
        val rx1 = TrafficStats.getUidRxBytes(uid)
        log("SP7 after tx=$tx1 rx=$rx1 deltaTx=${tx1 - tx0} deltaRx=${rx1 - rx0}")

        assertTrue(text.text.contains("Quarterly", ignoreCase = true))
        assertTrue(labels.isNotEmpty())
        assertTrue(faces.isNotEmpty())
        assertEquals(0L, tx1 - tx0)
        assertEquals(0L, rx1 - rx0)
    }

    /**
     * ML Kit logs each detection through Play services ClientTelemetry (IPC, not our socket).
     * The bind exists only while the client is connected, so poll right after the detections.
     */
    private fun telemetryBinds(): List<String> {
        val pkg = Spike.ctx.packageName
        var clients = emptyList<String>()
        repeat(12) {
            var inTelemetry = false
            clients = Spike.shell("dumpsys activity services com.google.android.gms").lines().filter { line ->
                if ("IntentBindRecord" in line) inTelemetry = false
                if ("intent=" in line && "telemetry.service.START" in line) inTelemetry = true
                inTelemetry && "AppBindRecord" in line
            }.map { it.substringAfter("ProcessRecord{").substringBefore("}") }
            if (clients.any { pkg in it }) return clients.filter { pkg in it }
            Thread.sleep(250)
        }
        // Other clients, if any, show that the dump was readable when this process is absent.
        log("SP7b telemetry service clients (all processes) n=${clients.size} $clients")
        return emptyList()
    }

    private fun bitmap(path: String, name: String): Bitmap {
        val row = fixture(Spike.images, path, name)
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(Spike.cr, row.uri)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
}
