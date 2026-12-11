package com.sakshammittal.tidybyte.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** PRD §2.6: "Move now" and "Retry" on the Swipe home banner tell the user what the batch could not do. */
@RunWith(AndroidJUnit4::class)
class MoveNoticeTest {
    private val res = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun droppedRowsGetOneNoticeForTheBatch() {
        val result = MutationResult(setOf("a"), setOf("a"), declined = false, dropped = setOf("b", "c"))
        assertEquals(res.getQuantityString(R.plurals.swipe_n_changed_not_moved, 2, 2), moveNotice(res, result))
    }

    @Test
    fun aFailedBatchSaysSo() {
        val result = MutationResult(emptySet(), emptySet(), declined = false, error = IllegalStateException())
        assertEquals(res.getString(R.string.couldn_t_modify_the_album_please_try_again), moveNotice(res, result))
    }

    @Test
    fun aCleanBatchOrADeclineSaysNothing() {
        assertNull(moveNotice(res, MutationResult(setOf("a"), setOf("a"), declined = false)))
        assertNull(moveNotice(res, MutationResult(setOf("a"), emptySet(), declined = true)))
    }
}
