package com.sakshammittal.tidybyte.core.media.thumbnail

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThumbnailLoaderTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val calls: MutableList<Pair<Uri, Size>> = Collections.synchronizedList(ArrayList())
    private val bitmaps = ThumbnailSource { uri, size, _ ->
        calls += uri to size
        Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    }

    private fun loader(source: ThumbnailSource = bitmaps) = LruThumbnailLoader(resolver, 64 * 1024 * 1024, Dispatchers.IO, source)

    @Test
    fun cacheKeyChangesWithGenerationModified() = runBlocking {
        val loader = loader()
        val item = mediaItem(1)
        val first = loader.load(item, 200)
        assertSame(first, loader.load(item, 200))
        // 200 px rounds up to the 256 px bucket, so 250 px shares the entry.
        assertSame(first, loader.load(item, 250))
        assertEquals(listOf(item.uri to Size(256, 256)), calls.toList())

        loader.load(item.copy(generationModified = 2), 200)
        assertEquals(2, calls.size)
        loader.load(item, 300)
        assertEquals(Size(384, 384), calls.last().second)
    }

    @Test
    fun evictDropsEverySizeOfTheKeyOnly() = runBlocking {
        val loader = loader()
        val a = mediaItem(1)
        val b = mediaItem(2)
        loader.load(a, 128)
        loader.load(a, 512)
        loader.load(b, 128)
        loader.evict(listOf(a.key))
        loader.load(b, 128)
        assertEquals(3, calls.size)
        loader.load(a, 128)
        loader.load(a, 512)
        assertEquals(5, calls.size)
    }

    @Test
    fun clearAndBackgroundTrimDropEverything() = runBlocking {
        val loader = loader()
        val item = mediaItem(1)
        loader.load(item, 128)
        loader.clear()
        loader.load(item, 128)
        loader.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        loader.load(item, 128)
        assertEquals(3, calls.size)
    }

    @Test
    fun aFailedLoadIsNotCached() = runBlocking {
        var fail = true
        val loader = loader { uri, size, signal ->
            if (fail) throw IOException("not yet") else bitmaps.load(uri, size, signal)
        }
        assertNull(loader.load(mediaItem(1), 128))
        fail = false
        assertNotNull(loader.load(mediaItem(1), 128))
        assertNotNull(loader.load(mediaItem(1), 128))
        assertEquals(1, calls.size)
    }

    @Test
    fun anyFailureIsNullAndNeverHangs() = runBlocking {
        val loader = loader { _, _, _ -> throw IllegalStateException("provider died") }
        assertNull(withTimeout(5_000) { loader.load(mediaItem(1), 128) })
    }

    @Test
    fun cancellationReleasesTheSignal() = runBlocking {
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        var signal: CancellationSignal? = null
        val loader = loader { _, _, s ->
            signal = s
            val cancelled = CountDownLatch(1)
            s.setOnCancelListener { cancelled.countDown() }
            entered.countDown()
            // Blocks like MediaProvider until the signal fires.
            cancelled.await(5, TimeUnit.SECONDS)
            released.countDown()
            s.throwIfCanceled()
            error("not cancelled")
        }
        val job = launch(Dispatchers.Default) { loader.load(mediaItem(1), 128) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(signal!!.isCanceled)
        assertTrue("the blocked load must return", released.await(5, TimeUnit.SECONDS))
    }
}
