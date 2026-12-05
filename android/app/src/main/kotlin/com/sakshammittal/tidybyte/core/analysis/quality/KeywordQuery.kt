package com.sakshammittal.tidybyte.core.analysis.quality

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.ml.LabelTaxonomy

/**
 * A label search over the labels a Smart Categories scan stored (iOS `PhotoSearchQuery`,
 * `LocalPhotoIntelligence.swift:6-41`). Every required group must share a label with the photo, and no excluded label
 * may match. Android has no local language model, so [search] (the iOS label search) is the only way to build one.
 */
data class KeywordQuery(val requiredGroups: List<Set<String>>, val excludedLabels: Set<String> = emptySet()) {
    /** [labels] are the photo's stored labels, in any form. */
    fun matches(labels: Set<String>): Boolean {
        val available = labels.mapTo(HashSet(), LabelTaxonomy::normalize)
        return (requiredGroups.isNotEmpty() || excludedLabels.isNotEmpty()) &&
            requiredGroups.all { group -> group.any { it in available } } &&
            excludedLabels.none { it in available }
    }

    /** Normalised; null when a limit is broken or a required concept is not in [vocabulary] (:17-29). */
    internal fun validated(vocabulary: Set<String>): KeywordQuery? {
        if (requiredGroups.isEmpty() && excludedLabels.isEmpty()) return null
        if (requiredGroups.size > MAX_GROUPS || excludedLabels.size > MAX_EXCLUSIONS) return null
        if (requiredGroups.any { it.isEmpty() || it.size > MAX_ALTERNATIVES }) return null
        val groups = requiredGroups.map { group -> group.map(LabelTaxonomy::normalize).filterTo(LinkedHashSet()) { it in vocabulary } }
        val excluded = excludedLabels.mapTo(LinkedHashSet(), LabelTaxonomy::normalize)
        // An excluded label absent from the scan stays: it matches nothing, and an exclusion-only query is valid.
        if (groups.any { it.isEmpty() } || excluded.any { it.isEmpty() }) return null
        return KeywordQuery(groups, excluded)
    }

    companion object {
        const val MAX_CHARACTERS = 300
        const val MAX_GROUPS = 8
        const val MAX_ALTERNATIVES = 8
        const val MAX_EXCLUSIONS = 16

        private val unsupported = setOf("not", "no", "without", "excluding", "except", "or")
        private val connectors = setOf(
            "a", "an", "the", "and", "with", "on", "in", "of", "photo", "photos", "picture", "pictures", "show", "me",
        )

        // A word is letters, marks, digits, `_` and `-`, as iOS `CharacterSet.alphanumerics` plus "_-".
        private val wordBreak = Regex("[^\\p{L}\\p{M}\\p{N}_-]+")

        /**
         * The label search for [text] and the message to show (`LocalPhotoIntelligence.swift:149-151`, :187-196).
         * [vocabulary] is the set of normalised labels the scan stored.
         */
        fun search(text: String, vocabulary: Set<String>): KeywordSearch {
            if (text.codePointCount(0, text.length) > MAX_CHARACTERS) return KeywordSearch(null, R.string.use_300_characters_or_fewer)
            val query = parse(text, vocabulary)
            val message = if (query == null) {
                R.string.these_words_do_not_form_a_supported_label_search_try_visible
            } else {
                R.string.using_label_search_across_scanned_photos
            }
            return KeywordSearch(query, message)
        }

        /** iOS `keywords` (:31-41): null for an unsupported word, a `-` prefix, or a word not in [vocabulary]. */
        fun parse(text: String, vocabulary: Set<String>): KeywordQuery? {
            val words = text.lowercase().split(wordBreak).filter { it.isNotEmpty() }
            if (words.any { it in unsupported || it.startsWith("-") }) return null
            val normalized = LabelTaxonomy.normalize(words.joinToString(" "))
            val terms = if (normalized in vocabulary) {
                listOf(normalized)
            } else {
                normalized.split('_').filter { it.isNotEmpty() && it !in connectors }
            }
            return KeywordQuery(terms.map { setOf(it) }).validated(vocabulary)
        }
    }
}

/** A search result: the query, or null when there is none, and the message under the search field. */
data class KeywordSearch(val query: KeywordQuery?, @StringRes val message: Int)
