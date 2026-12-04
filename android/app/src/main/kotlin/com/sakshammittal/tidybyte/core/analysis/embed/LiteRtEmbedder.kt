package com.sakshammittal.tidybyte.core.analysis.embed

import android.content.Context
import android.graphics.Bitmap
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.areaResize
import com.sakshammittal.tidybyte.core.analysis.image.argbPixels
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.sqrt
import org.tensorflow.lite.Interpreter

/** SP8: cosine at or above this = near duplicate (resize, re-encode, brightness). Synthetic fixtures; recheck on real libraries. */
const val NEAR_DUPLICATE_COSINE = 0.94f

/** SP8: cosine at or above this = similar (burst frames). */
const val SIMILAR_COSINE = 0.90f

/** SP8: the dHash fallback when the embedder is unavailable. Hamming distance at or below this = a match. */
const val DHASH_MAX_DISTANCE = 10

/**
 * The MobileNet-V3-small image embedder on LiteRT 1.4.2 (SP8). One interpreter; runs take turns on its lock, and
 * preprocessing runs outside it. Each run is about 1.5 ms, so a pool is not worth its memory.
 */
class LiteRtEmbedder internal constructor(private val interpreter: Interpreter) : Closeable {
    private val side = interpreter.getInputTensor(0).shape()[1]
    private val input = ByteBuffer.allocateDirect(4 * side * side * 3).order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(interpreter.getOutputTensor(0).shape().last()) }
    private var closed = false

    /** An L2-normalised embedding of [bitmap] (a software bitmap). Null after [close] or when the run fails. */
    fun embed(bitmap: Bitmap): FloatArray? {
        val pixels = argbPixels(bitmap, ANALYSIS_EDGE)
        val values = modelInput(pixels.argb, pixels.width, pixels.height, side)
        val raw = synchronized(this) {
            if (closed) return null
            input.rewind()
            input.asFloatBuffer().put(values)
            try {
                interpreter.run(input, output)
            } catch (_: IllegalArgumentException) {
                return null
            } catch (_: IllegalStateException) {
                return null
            }
            output[0].copyOf()
        }
        return l2Normalized(raw)
    }

    /** Waits for a run in progress, then frees the interpreter. */
    override fun close() = synchronized(this) {
        if (!closed) {
            closed = true
            interpreter.close()
        }
    }

    companion object {
        const val MODEL_ASSET = "models/mobilenet_v3_small.tflite"
        private const val THREADS = 4

        /** Maps the model (stored uncompressed) and builds the interpreter. Throws when the asset or the native library is missing. */
        fun open(context: Context): LiteRtEmbedder {
            val model = context.assets.openFd(MODEL_ASSET).use { fd ->
                FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
            }
            return LiteRtEmbedder(Interpreter(model, Interpreter.Options().setNumThreads(THREADS)))
        }
    }
}

/**
 * The model input for one image (SP8 preprocessing): the whole frame, no crop, resized to [side] x [side], RGB
 * interleaved, each value `pixel / 255` (model metadata: mean 0, std 255). SP8 halved with bilinear filtering; the
 * area average here is the same low-pass, and `EmbedderCalibrationTest` measures the thresholds through it.
 */
fun modelInput(argb: IntArray, width: Int, height: Int, side: Int): FloatArray {
    val channels = intArrayOf(16, 8, 0).map { shift ->
        areaResize(IntArray(argb.size) { (argb[it] shr shift) and 0xFF }, width, height, side, side)
    }
    return FloatArray(side * side * 3) { channels[it % 3][it / 3] / 255f }
}

/** [vector] scaled to length 1. Null for a zero or non-finite vector, which only a failed run gives. */
fun l2Normalized(vector: FloatArray): FloatArray? {
    val norm = sqrt(vector.sumOf { it.toDouble() * it })
    if (norm == 0.0 || !norm.isFinite()) return null
    return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
}
