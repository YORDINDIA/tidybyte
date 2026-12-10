package com.sakshammittal.tidybyte.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageWidgetLayoutTest {
    @Test
    fun twoCellWidgetDoesNotAttemptToShowThreeMoreRowsAtLargeFontScale() {
        assertEquals(StorageWidgetLayout(false, true, false), StorageWidgetLayout.forSize(StorageWidget.SMALL, 1f))
        assertEquals(StorageWidgetLayout(false, false, true), StorageWidgetLayout.forSize(StorageWidget.SMALL, 2f))
        assertEquals(StorageWidgetLayout(true, false, false), StorageWidgetLayout.forSize(StorageWidget.MEDIUM, 1f))
        assertEquals(StorageWidgetLayout(false, false, true), StorageWidgetLayout.forSize(StorageWidget.MEDIUM, 2f))
        assertEquals(StorageWidgetLayout(true, true, true), StorageWidgetLayout.forSize(StorageWidget.TALL, 2f))
    }
}
