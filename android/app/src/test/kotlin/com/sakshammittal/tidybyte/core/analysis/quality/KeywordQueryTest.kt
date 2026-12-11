package com.sakshammittal.tidybyte.core.analysis.quality

import com.sakshammittal.tidybyte.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordQueryTest {
    private val vocabulary = setOf("dog", "beach", "hot_dog", "sky", "cat", "food", "pizza", "tree", "car", "bus", "boat")

    private fun terms(text: String) = KeywordQuery.parse(text, vocabulary)?.terms

    @Test
    fun everyUnsupportedWordRejectsTheSearch() {
        for (word in listOf("not", "no", "without", "excluding", "except", "or")) {
            val search = KeywordQuery.search("dog $word beach", vocabulary)
            assertNull(word, search.query)
            assertEquals(word, R.string.these_words_do_not_form_a_supported_label_search_try_visible, search.message)
        }
        assertNull(KeywordQuery.parse("dog -beach", vocabulary))
        assertNull(KeywordQuery.parse("NOT dog", vocabulary))
    }

    @Test
    fun connectorWordsAreRemoved() {
        assertEquals(listOf("dog", "beach"), terms("Show me photos of a dog on the beach"))
        assertEquals(listOf("dog", "beach"), terms("dog and beach, with pictures"))
    }

    @Test
    fun aWholePhraseInTheVocabularyIsOneTerm() {
        assertEquals(listOf("hot_dog"), terms("Hot dog"))
        assertEquals(listOf("hot_dog"), terms("hot-dog"))
    }

    @Test
    fun aWordOutsideTheVocabularyOrOnlyConnectorsFindNothing() {
        assertNull(KeywordQuery.parse("dog on the moon", vocabulary))
        assertNull(KeywordQuery.parse("show me the photos", vocabulary))
        assertNull(KeywordQuery.parse("   ", vocabulary))
    }

    @Test
    fun limitIsEightGroups() {
        val eight = "dog beach sky cat food pizza tree car"
        assertEquals(8, terms(eight)?.size)
        assertNull(KeywordQuery.parse("$eight bus", vocabulary))
    }

    @Test
    fun limitIs300Characters() {
        val padded = "dog" + " ".repeat(297)
        assertEquals(R.string.using_label_search_across_scanned_photos, KeywordQuery.search(padded, vocabulary).message)
        val tooLong = KeywordQuery.search("$padded ", vocabulary)
        assertNull(tooLong.query)
        assertEquals(R.string.use_300_characters_or_fewer, tooLong.message)
    }

    @Test
    fun matchesNeedEveryTerm() {
        val query = KeywordQuery(listOf("cat", "beach"))
        assertTrue(query.matches(setOf("Cat", "Beach", "Sky")))
        assertFalse(query.matches(setOf("cat")))
        assertTrue(checkNotNull(KeywordQuery.parse("hot dog", vocabulary)).matches(setOf("Hot dog")))
        assertFalse(KeywordQuery(emptyList()).matches(setOf("dog")))
    }
}
