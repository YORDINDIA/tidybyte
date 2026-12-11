package com.sakshammittal.tidybyte.core.analysis.embed

import android.content.Context
import android.graphics.Bitmap
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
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
 *
 * Each channel is the `areaResize` of that channel (same cells, each rounded on its own), read straight from the packed
 * pixels, so no full-size channel copies are made.
 */
fun modelInput(argb: IntArray, width: Int, height: Int, side: Int): FloatArray {
    require(width > 0 && height > 0 && side > 0 && argb.size == width * height)
    val out = FloatArray(side * side * 3)
    for (oy in 0 until side) {
        val y0 = oy * height / side
        val y1 = maxOf(y0 + 1, (oy + 1) * height / side)
        for (ox in 0 until side) {
            val x0 = ox * width / side
            val x1 = maxOf(x0 + 1, (ox + 1) * width / side)
            var r = 0L
            var g = 0L
            var b = 0L
            for (y in y0 until y1) {
                val row = y * width
                for (x in x0 until x1) {
                    val pixel = argb[row + x]
                    r += (pixel shr 16) and 0xFF
                    g += (pixel shr 8) and 0xFF
                    b += pixel and 0xFF
                }
            }
            val count = (y1 - y0) * (x1 - x0)
            val at = 3 * (oy * side + ox)
            out[at] = ((r + count / 2) / count) / 255f
            out[at + 1] = ((g + count / 2) / count) / 255f
            out[at + 2] = ((b + count / 2) / count) / 255f
        }
    }
    return out
}

/** [vector] scaled to length 1. Null for a zero or non-finite vector, which only a failed run gives. */
fun l2Normalized(vector: FloatArray): FloatArray? {
    val norm = sqrt(vector.sumOf { it.toDouble() * it })
    if (norm == 0.0 || !norm.isFinite()) return null
    return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
}
