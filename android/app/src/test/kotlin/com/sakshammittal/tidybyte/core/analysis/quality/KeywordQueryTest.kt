package com.sakshammittal.tidybyte.core.analysis.quality

import com.sakshammittal.tidybyte.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordQueryTest {
    private val vocabulary = setOf("dog", "beach", "hot_dog", "sky", "cat", "food", "pizza", "tree", "car", "bus", "boat")

    private fun groups(text: String) = KeywordQuery.parse(text, vocabulary)?.requiredGroups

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
        assertEquals(listOf(setOf("dog"), setOf("beach")), groups("Show me photos of a dog on the beach"))
        assertEquals(listOf(setOf("dog"), setOf("beach")), groups("dog and beach, with pictures"))
    }

    @Test
    fun aWholePhraseInTheVocabularyIsOneTerm() {
        assertEquals(listOf(setOf("hot_dog")), groups("Hot dog"))
        assertEquals(listOf(setOf("hot_dog")), groups("hot-dog"))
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
        assertEquals(8, groups(eight)?.size)
        assertNull(KeywordQuery.parse("$eight bus", vocabulary))
    }

    @Test
    fun limitIsSixteenExclusionsAndEightAlternatives() {
        val dog = listOf(setOf("dog"))
        assertEquals(16, KeywordQuery(dog, (1..16).map { "x$it" }.toSet()).validated(vocabulary)?.excludedLabels?.size)
        assertNull(KeywordQuery(dog, (1..17).map { "x$it" }.toSet()).validated(vocabulary))
        assertEquals(dog, KeywordQuery(listOf((1..7).map { "x$it" }.toSet() + "dog")).validated(vocabulary)?.requiredGroups)
        assertNull(KeywordQuery(listOf((1..8).map { "x$it" }.toSet() + "dog")).validated(vocabulary))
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
    fun matchesNeedEveryGroupAndNoExclusion() {
        val query = KeywordQuery(listOf(setOf("dog", "cat"), setOf("beach")), setOf("car"))
        assertTrue(query.matches(setOf("Cat", "Beach", "Sky")))
        assertFalse(query.matches(setOf("dog")))
        assertFalse(query.matches(setOf("dog", "beach", "car")))
        assertTrue(checkNotNull(KeywordQuery.parse("hot dog", vocabulary)).matches(setOf("Hot dog")))
        assertFalse(KeywordQuery(emptyList()).matches(setOf("dog")))
    }
}
