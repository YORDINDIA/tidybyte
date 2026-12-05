package com.sakshammittal.tidybyte.core.analysis.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelMapTest {
    private val mlKitLabels: List<String> = checkNotNull(javaClass.getResourceAsStream("mlkit_base_labels.txt"))
        .bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }

    @Test
    fun theListIsTheWholeBaseModel() {
        assertEquals(430, mlKitLabels.toSet().size)
    }

    @Test
    fun everyTaxonomyKeyIsAnMlKitLabel() {
        val unknown = LabelTaxonomy.taxonomy.keys - mlKitLabels.map(LabelTaxonomy::normalize).toSet()
        assertTrue("Not ML Kit base labels: $unknown", unknown.isEmpty())
    }

    @Test
    fun everyKeyIsStoredNormalised() {
        LabelTaxonomy.taxonomy.keys.forEach { assertEquals(it, LabelTaxonomy.normalize(it)) }
    }

    @Test
    fun everyLabelBucketHasAnMlKitLabel() {
        val reached = mlKitLabels.mapNotNull(LabelTaxonomy::category).toSet()
        val expected = setOf(PhotoCategory.Food, PhotoCategory.Pets, PhotoCategory.Nature, PhotoCategory.Documents, PhotoCategory.Selfies)
        assertEquals(expected, reached)
    }

    @Test
    fun mlKitTextResolvesAfterNormalisation() {
        assertEquals(PhotoCategory.Food, LabelTaxonomy.category("Hot dog"))
        assertEquals(PhotoCategory.Pets, LabelTaxonomy.category("Pixie-bob"))
        assertEquals(PhotoCategory.Documents, LabelTaxonomy.category(" Receipt\n"))
        assertNull(LabelTaxonomy.category("Boxer"))
        assertNull(LabelTaxonomy.category("Team"))
    }

    @Test
    fun normalisationMatchesIos() {
        // `PhotoCategorizationService.swift:190-195`
        assertEquals("baked_goods", LabelTaxonomy.normalize(" Baked Goods "))
        assertEquals("baked_goods", LabelTaxonomy.normalize("baked-goods"))
        assertEquals("baked_goods", LabelTaxonomy.normalize("BAKED_GOODS"))
    }
}
