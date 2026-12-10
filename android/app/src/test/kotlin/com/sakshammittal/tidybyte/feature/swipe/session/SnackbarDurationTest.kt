package com.sakshammittal.tidybyte.feature.swipe.session

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * W7-C bug 6: a snackbar with an action (Undo, Restore) must stay on screen long enough to read and tap. QA saw the
 * Undo toast time out on a `Short` duration. No notice in the app needs `Short`, so the guard bans it outright. Add a
 * case here, with a reason, before you add one.
 */
class SnackbarDurationTest {
    @Test
    fun noSnackbarUsesShortDuration() {
        val found = File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex().filter { "SnackbarDuration.Short" in it.value }.map { "${file.name}:${it.index + 1}" }
        }.toList()
        assertEquals(emptyList<String>(), found)
    }
}
