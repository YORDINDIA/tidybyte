package com.sakshammittal.tidybyte.spike

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.spike.Spike.ctx
import com.sakshammittal.tidybyte.spike.Spike.log
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * SP8: MobileNet-V3-small embedder on LiteRT. Prints cosine distributions for near duplicates,
 * hard negatives (same scene kind), distinct pairs and burst frames, plus 64-bit dHash distances.
 */
@RunWith(AndroidJUnit4::class)
class Sp8EmbedderTest {
    private class Img(val name: String, val group: String, val kind: String, val bmp: Bitmap)

    private data class Scored(val cls: String, val kind: String, val names: String, val cos: Double, val ham: Int) {
        override fun toString() = "$names cos=${"%.4f".format(cos)} ham=$ham"
    }

    @Test
    fun separation() {
        Spike.grantMediaRead()
        val model = ctx.assets.open("models/mobilenet_v3_small.tflite").use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(model.size).order(ByteOrder.nativeOrder()).put(model).apply { rewind() }
        val interp = Interpreter(buf, Interpreter.Options().setNumThreads(4))
        val inT = interp.getInputTensor(0)
        val outT = interp.getOutputTensor(0)
        log("SP8 model bytes=${model.size} input=${inT.shape().contentToString()} ${inT.dataType()} output=${outT.shape().contentToString()} ${outT.dataType()}")
        val side = inT.shape()[1]
        val dim = outT.shape().last()

        val imgs = load("Pictures/TBSeed/NearDuplicates/") { n -> n.split('_')[1] to KIND[n.split('_')[1].toInt() % 4] } +
            load("Pictures/TBSeed/Distinct/") { n -> n to n.split('_')[1] } +
            load("Pictures/TBSeed/Duplicates/") { n -> "dup" + n.split('_')[1] to "dup" } +
            load("DCIM/TBSeed/BurstsPixel/") { n -> (if ("BURST" in n) "burstB" else "burstA") to "burst" } +
            load("DCIM/TBSeed/BurstsSamsung/") { _ -> "burstS" to "burst" }
        log("SP8 images=${imgs.size}")

        val input = ByteBuffer.allocateDirect(4 * side * side * 3).order(ByteOrder.nativeOrder())
        val out = Array(1) { FloatArray(dim) }
        val pre = ArrayList<Double>()
        val inf = ArrayList<Double>()
        fun embed(b: Bitmap): FloatArray {
            val t0 = SystemClock.elapsedRealtimeNanos()
            // Metadata: NormalizationOptions mean 0, std 255 -> [0, 1]. Whole frame resized, no crop.
            val s = downscale(b, side, side)
            val px = IntArray(side * side).also { s.getPixels(it, 0, side, 0, 0, side, side) }
            input.rewind()
            for (p in px) {
                input.putFloat(((p shr 16) and 0xFF) / 255f)
                input.putFloat(((p shr 8) and 0xFF) / 255f)
                input.putFloat((p and 0xFF) / 255f)
            }
            input.rewind()
            val t1 = SystemClock.elapsedRealtimeNanos()
            interp.run(input, out)
            val t2 = SystemClock.elapsedRealtimeNanos()
            pre += (t1 - t0) / 1e6
            inf += (t2 - t1) / 1e6
            return out[0].copyOf()
        }
        repeat(3) { embed(imgs[0].bmp) }
        pre.clear()
        inf.clear()
        val emb = imgs.map { embed(it.bmp) }
        val hashes = imgs.map { dHash(it.bmp) }
        log("SP8 inference ms mean=${"%.2f".format(inf.average())} p95=${"%.2f".format(p(inf, 95.0))} max=${"%.2f".format(inf.max())}; preprocess ms mean=${"%.2f".format(pre.average())} p95=${"%.2f".format(p(pre, 95.0))}")

        val cos = linkedMapOf<String, MutableList<Double>>()
        val ham = linkedMapOf<String, MutableList<Double>>()
        val named = ArrayList<Scored>()
        for (i in imgs.indices) for (j in i + 1 until imgs.size) {
            val a = imgs[i]
            val b = imgs[j]
            val cls = when {
                a.kind == "dup" || b.kind == "dup" -> if (a.group == b.group) "exact" else continue
                a.kind == "burst" || b.kind == "burst" -> if (a.group == b.group) "burst" else continue
                a.group == b.group -> "near"
                // Near-duplicate variants of one base count once, through their "orig".
                !isBase(a) || !isBase(b) -> continue
                a.kind == b.kind -> "hardNegative"
                else -> "distinct"
            }
            val c = cosine(emb[i], emb[j])
            val h = java.lang.Long.bitCount(hashes[i] xor hashes[j])
            cos.getOrPut(cls) { ArrayList() } += c
            ham.getOrPut(cls) { ArrayList() } += h.toDouble()
            named += Scored(cls, a.kind, "${a.name}~${b.name}", c, h)
        }
        for ((k, v) in cos) log("SP8 cosine $k n=${v.size} ${stats(v)}")
        for ((k, v) in ham) log("SP8 dHash-hamming $k n=${v.size} ${stats(v)}")
        named.filter { it.cls == "near" }.sortedBy { it.cos }.take(6).forEach { log("SP8 low near $it") }
        named.filter { it.cls == "hardNegative" }.sortedByDescending { it.cos }.take(6).forEach { log("SP8 high hardNegative $it") }
        for (variant in listOf("resize", "reencode", "crop", "bright")) {
            val v = named.filter { it.cls == "near" && "_orig.jpg" in it.names && "_$variant.jpg" in it.names }
            log("SP8 near orig~$variant n=${v.size} cos ${stats(v.map { it.cos })} | ham ${stats(v.map { it.ham.toDouble() })}")
        }
        val negatives = named.filter { it.cls == "hardNegative" || it.cls == "distinct" }
        val nearAll = named.filter { it.cls == "near" }
        val nearNoCrop = nearAll.filter { "_crop.jpg" !in it.names }
        val bursts = named.filter { it.cls == "burst" }
        log("SP8 nearNoCrop min=${"%.4f".format(nearNoCrop.minOf { it.cos })} (${nearNoCrop.minBy { it.cos }})")
        for (t in listOf(0.80, 0.85, 0.88, 0.90, 0.92, 0.94, 0.96)) {
            log(
                "SP8 threshold cos>=$t nearNoCrop=${nearNoCrop.count { it.cos >= t }}/${nearNoCrop.size} " +
                    "nearAll=${nearAll.count { it.cos >= t }}/${nearAll.size} burst=${bursts.count { it.cos >= t }}/${bursts.size} " +
                    "falsePos=${negatives.count { it.cos >= t }}/${negatives.size}",
            )
        }
        for (t in listOf(6, 8, 10, 12, 14)) {
            log(
                "SP8 threshold ham<=$t nearNoCrop=${nearNoCrop.count { it.ham <= t }}/${nearNoCrop.size} " +
                    "nearAll=${nearAll.count { it.ham <= t }}/${nearAll.size} burst=${bursts.count { it.ham <= t }}/${bursts.size} " +
                    "falsePos=${negatives.count { it.ham <= t }}/${negatives.size}",
            )
        }
        for (kind in KIND) {
            val v = named.filter { it.cls == "hardNegative" && it.kind == kind }
            log("SP8 hardNegative kind=$kind n=${v.size} cos ${stats(v.map { it.cos })} | ham ${stats(v.map { it.ham.toDouble() })}")
            val n = named.filter { it.cls == "near" && it.kind == kind }
            log("SP8 near kind=$kind n=${n.size} cos ${stats(n.map { it.cos })} | ham ${stats(n.map { it.ham.toDouble() })}")
        }
        val nearMin = cos.getValue("near").min()
        val negMax = maxOf(cos.getValue("hardNegative").max(), cos.getValue("distinct").max())
        log("SP8 cosine margin = near.min ${"%.4f".format(nearMin)} - negatives.max ${"%.4f".format(negMax)} = ${"%.4f".format(nearMin - negMax)}; midpoint ${"%.4f".format((nearMin + negMax) / 2)}")
        val nearHam = ham.getValue("near").max()
        val negHam = minOf(ham.getValue("hardNegative").min(), ham.getValue("distinct").min())
        log("SP8 dHash margin = negatives.min $negHam - near.max $nearHam = ${negHam - nearHam}")
        for (cls in listOf("near", "hardNegative")) {
            val worst = if (cls == "near") cos.getValue(cls).min() else cos.getValue(cls).max()
            log("SP8 worst $cls cosine=${"%.4f".format(worst)}")
        }
        interp.close()
        assertTrue("exact duplicates must score ~1.0", cos.getValue("exact").min() > 0.999)
    }

    private fun isBase(i: Img) = !i.name.startsWith("near_") || i.name.endsWith("_orig.jpg")

    private fun load(path: String, key: (String) -> Pair<String, String>): List<Img> =
        query(Spike.images, "relative_path=?", arrayOf(path)).also { assumeTrue("seed.py set missing: $path", it.isNotEmpty()) }.map { r ->
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(Spike.cr, r.uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = 512.0 / maxOf(info.size.width, info.size.height)
                if (scale < 1) d.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
            val (g, k) = key(r.name)
            Img(r.name, g, k, bmp)
        }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return dot / (sqrt(na) * sqrt(nb))
    }

    /** 9x8 grayscale, one bit per horizontal neighbour comparison. */
    private fun dHash(b: Bitmap): Long {
        val s = downscale(b, 9, 8)
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            if (luma(s.getPixel(x, y)) > luma(s.getPixel(x + 1, y))) h = h or (1L shl (y * 8 + x))
        }
        return h
    }

    /** Halve with bilinear filtering until close, then scale: one bilinear step from 512 px samples too few pixels. */
    private fun downscale(src: Bitmap, w: Int, h: Int): Bitmap {
        var b = src
        while (b.width >= 2 * w && b.height >= 2 * h) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        return Bitmap.createScaledBitmap(b, w, h, true)
    }

    private fun luma(p: Int) = 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)

    private fun p(v: List<Double>, q: Double): Double = v.sorted()[((q / 100) * (v.size - 1)).toInt()]

    private fun stats(v: List<Double>) =
        "min=${"%.4f".format(v.min())} p5=${"%.4f".format(p(v, 5.0))} median=${"%.4f".format(p(v, 50.0))} p95=${"%.4f".format(p(v, 95.0))} max=${"%.4f".format(v.max())}"

    companion object {
        private val KIND = listOf("landscape", "stilllife", "city", "texture")
    }
}
