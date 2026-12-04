package com.sakshammittal.tidybyte.core.analysis.hash

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Sha256StreamTest {
    @Test
    fun knownVectors() = runTest {
        // FIPS 180-2 examples.
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hash(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash("abc"))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
    }

    @Test
    fun tenMegabytesMatchTheOneShotDigest() = runTest {
        // Not a multiple of 64 KB, so the last read is short.
        val bytes = Random(1).nextBytes(10_000_003)
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, sha256(ByteArrayInputStream(bytes)))
    }

    @Test
    fun cancellationStopsBetweenReads() = runBlocking {
        val reads = AtomicInteger()
        val reading = CompletableDeferred<Unit>()
        val endless = object : InputStream() {
            override fun read() = 0

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (reads.incrementAndGet() == 3) reading.complete(Unit)
                return len
            }
        }
        val job = launch(Dispatchers.Default) { sha256(endless) }
        reading.await()
        job.cancelAndJoin()
        val afterCancel = reads.get()
        delay(50)
        assertTrue(job.isCancelled)
        assertEquals(afterCancel, reads.get())
    }

    private suspend fun hash(text: String) = sha256(ByteArrayInputStream(text.toByteArray()))
}
