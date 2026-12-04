package com.sakshammittal.tidybyte.core.data.smoke

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmokeDaoTest {
    private lateinit var db: SmokeDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SmokeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun insertThenRead() = runTest {
        db.smokeDao().insert(SmokeEntity(1, "one"))
        assertEquals(SmokeEntity(1, "one"), db.smokeDao().get(1))
        assertNull(db.smokeDao().get(2))
    }
}
