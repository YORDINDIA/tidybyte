package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The switch shows only with a backend (PRD §8 Media source). The standard build's null backend is in `testStandard`. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp-xhdpi")
class GooglePhotosGateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun string(id: Int) = context.getString(id)

    @Test
    fun switchShowsWithABackendAndATapChangesTheSource() {
        var changed: MediaSource? = null
        composeRule.setContent {
            TidyTheme {
                MediaSourceGate(
                    backend = FakeGooglePhotosBackend(),
                    source = MediaSource.Device,
                    onSourceChange = { changed = it },
                    device = { Text("device content") },
                    googlePhotos = { Text("google content") },
                )
            }
        }
        composeRule.onNodeWithText(string(R.string.googlephotos_source_this_phone)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.google_photos)).performClick()
        assertEquals(MediaSource.GooglePhotos, changed)
    }

    @Test
    fun withABackendTheStoredSourceDecidesTheContent() {
        composeRule.setContent {
            TidyTheme {
                MediaSourceGate(FakeGooglePhotosBackend(), MediaSource.GooglePhotos, {}, { Text("device content") }, { Text("google content") })
            }
        }
        composeRule.onNodeWithText("google content").assertIsDisplayed()
    }

    @Test
    fun withoutABackendThereIsNoSwitchAndThePhoneContentShows() {
        composeRule.setContent {
            TidyTheme {
                MediaSourceGate(null, MediaSource.GooglePhotos, {}, { Text("device content") }, { Text("google content") })
            }
        }
        composeRule.onNodeWithText("device content").assertIsDisplayed()
        composeRule.onAllNodesWithText(string(R.string.googlephotos_source_this_phone)).assertCountEquals(0)
    }

    @Test
    fun anUnknownStoredValueMeansThisPhone() {
        assertEquals(MediaSource.Device, mediaSourceOf(null))
        assertEquals(MediaSource.Device, mediaSourceOf("iPhone"))
        assertEquals(MediaSource.GooglePhotos, mediaSourceOf("GooglePhotos"))
    }
}
