package com.sakshammittal.tidybyte.feature.swipe.album

import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItem
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** d25e6f9: the album picker's chat labels agree with the Cleanup chat rule for every item and folder choice. */
class ChatAppPropertyTest {
    @Test
    fun chatAppIsSetExactlyWhenTheChatRuleMatches() = forAll { random, _ ->
        val item = random.nextMediaItem(1)
        val choices = listOf("Download/", "WhatsApp Images", "Telegram", "Pictures/Signal/", "Signal", "Camera")
        val folders = if (random.nextInt(3) == 0) null else choices.filter { random.nextBoolean() }.toSet()
        val expected = MediaQueries.chatBucket(item, folders ?: MediaQueries.DEFAULT_CHAT_BUCKETS) != null
        assertEquals("${item.relativePath} with $folders", expected, chatApp(item, folders) != null)
    }
}
