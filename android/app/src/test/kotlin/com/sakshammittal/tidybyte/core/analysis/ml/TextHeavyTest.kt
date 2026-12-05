package com.sakshammittal.tidybyte.core.analysis.ml

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The `TextAmount` rule (`TextPhotosViewModel.swift:38`) and the element confidence filter, on synthetic ML Kit output. */
@RunWith(AndroidJUnit4::class)
class TextHeavyTest {
    private fun line(vararg elements: Pair<String, Float>, box: Rect? = null) = OcrLine(box, elements.toList())

    private fun word(length: Int, confidence: Float = 0.9f) = "a".repeat(length) to confidence

    @Test
    fun eightyCharactersIsTextHeavy() {
        assertTrue(TextAmount(characterCount = 80, lineCount = 1, coverage = 0f).isTextHeavy)
        assertFalse(TextAmount(characterCount = 79, lineCount = 3, coverage = 0f).isTextHeavy)
    }

    @Test
    fun fourLinesNeedFortyCharacters() {
        assertTrue(TextAmount(characterCount = 40, lineCount = 4, coverage = 0f).isTextHeavy)
        assertFalse(TextAmount(characterCount = 39, lineCount = 4, coverage = 0f).isTextHeavy)
    }

    @Test
    fun aFailedRecognitionIsNeverTextHeavy() {
        assertFalse(TextAmount(characterCount = 500, lineCount = 20, coverage = 1f, succeeded = false).isTextHeavy)
    }

    @Test
    fun elementsBelowHalfConfidenceDoNotCount() {
        val amount = textAmount(listOf(line(word(10, 0.5f), word(10, 0.49f), word(10, Float.NaN))), 100, 100)
        assertEquals(20, amount.characterCount)
        assertEquals(1, amount.lineCount)
    }

    @Test
    fun aLineWithNoConfidentCharacterIsNotALine() {
        val amount = textAmount(listOf(line(word(30, 0.2f)), line("--" to 0.9f, "!?" to 0.9f), line(word(5))), 100, 100)
        assertEquals(5, amount.characterCount)
        assertEquals(1, amount.lineCount)
    }

    @Test
    fun onlyLettersAndDigitsCount() {
        assertEquals(6, textAmount(listOf(line("Café" to 0.9f, "12," to 0.9f, "$" to 0.9f)), 10, 10).characterCount)
    }

    @Test
    fun fourShortConfidentLinesMakeATextPhoto() {
        val lines = List(4) { line(word(10)) } + line(word(60, 0.3f))
        val amount = textAmount(lines, 100, 100)
        assertEquals(40, amount.characterCount)
        assertEquals(4, amount.lineCount)
        assertTrue(amount.isTextHeavy)
    }

    @Test
    fun coverageAddsEveryLineBoxClippedToTheImage() {
        val lines = listOf(
            line(word(3, 0.1f), box = Rect(0, 0, 50, 10)), // 500 px, counted although not confident
            line(word(3), box = Rect(-10, 90, 30, 110)), // 30 x 10 inside the image
        )
        assertEquals(0.08f, textAmount(lines, 100, 100).coverage, 1e-6f)
    }

    @Test
    fun coverageIsCappedAtOne() {
        val lines = List(3) { line(word(3), box = Rect(0, 0, 100, 100)) }
        assertEquals(1f, textAmount(lines, 100, 100).coverage)
    }
}
