package com.sakshammittal.tidybyte.core.analysis.ml

import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries

/** Smart Categories buckets (iOS `PhotoCategory`, `PhotoCategorizationService.swift:8-17`). A photo can be in several. */
enum class PhotoCategory { Memes, Documents, Food, Pets, Nature, Selfies, SavedFromApps, Other }

/** What one 512 px analysis of a photo found (iOS `ContentClassificationResult`). */
data class ContentSignals(val labels: Map<String, Float>, val textCoverage: Float, val largestFaceFraction: Float)

/** The largest face covers this fraction of the image or more: a selfie (`PhotoCategorizationService.swift:152`). */
const val SELFIE_FACE_FRACTION = 0.10f

object LabelTaxonomy {
    /**
     * ML Kit base-model labels to buckets: the iOS taxonomy (`PhotoCategorizationService.swift:162-181`) rebuilt on the
     * ML Kit label list (https://developers.google.com/ml-kit/vision/image-labeling/label-map). Keys are normalised.
     * Labels with a second meaning (Boxer, Himalayan, Cavalier, Seal, Rock, Star, Ice) are left out.
     */
    internal val taxonomy: Map<String, PhotoCategory> = buildMap {
        fun put(category: PhotoCategory, vararg labels: String) = labels.forEach { put(it, category) }
        put(
            PhotoCategory.Food, "food", "fruit", "vegetable", "meal", "cuisine", "fast_food", "hot_dog", "cheeseburger",
            "pizza", "sushi", "bento", "couscous", "pho", "pasteles", "bread", "cake", "cookie", "pie", "gelato", "icing",
            "lunch", "supper", "juice", "coffee", "cappuccino", "cola", "wine",
        )
        put(
            PhotoCategory.Pets, "pet", "dog", "cat", "bird", "shetland_sheepdog", "cairn_terrier", "dalmatian",
            "basset_hound", "pixie_bob", "sphynx", "gerbil", "duck", "waterfowl", "penguin", "horse", "cattle", "turtle",
            "crocodile", "butterfly", "insect",
        )
        put(
            PhotoCategory.Nature, "plant", "flora", "flower", "petal", "branch", "twig", "mountain", "cliff", "canyon",
            "beach", "sky", "sunset", "rainbow", "aurora", "fog", "field", "prairie", "forest", "jungle", "swamp", "lake",
            "river", "waterfall", "glacier", "iceberg", "icicle", "desert", "dune", "volcano", "garden", "park",
        )
        put(PhotoCategory.Documents, "receipt", "paper", "menu", "whiteboard", "blackboard", "newspaper", "passport")
        put(PhotoCategory.Selfies, "selfie")
    }

    /** Lower case, trimmed, spaces and hyphens to underscores (`PhotoCategorizationService.swift:190-195`). */
    fun normalize(label: String): String = label.lowercase().trim().replace(' ', '_').replace('-', '_')

    fun category(label: String): PhotoCategory? = taxonomy[normalize(label)]

    /** Text coverage at or above the [sensitivity] threshold (`PhotoCategorizationService.swift:147`). */
    fun isTextHeavy(textCoverage: Float, sensitivity: CategorySensitivity): Boolean = textCoverage >= sensitivity.textCoverage

    /** A text-heavy screenshot is a meme; any other text-heavy photo is a document (:204-210). */
    fun textHeavyCategory(isScreenshot: Boolean): PhotoCategory = if (isScreenshot) PhotoCategory.Memes else PhotoCategory.Documents

    fun isSelfie(largestFaceFraction: Float): Boolean = largestFaceFraction >= SELFIE_FACE_FRACTION

    /**
     * The buckets of one photo (`PhotoCategorizationService.swift:76-97`). [content] is null when the image was not
     * analysed: then only the origin bucket applies, and the photo is not Other. Videos are not categorised.
     */
    fun categories(item: MediaItem, content: ContentSignals?, sensitivity: CategorySensitivity): Set<PhotoCategory> {
        if (item.isVideo) return emptySet()
        val set = mutableSetOf<PhotoCategory>()
        if (MediaQueries.isSavedFromApp(item)) set += PhotoCategory.SavedFromApps
        if (content == null) return set
        content.labels.keys.mapNotNullTo(set, ::category)
        if (isTextHeavy(content.textCoverage, sensitivity)) set += textHeavyCategory(MediaQueries.isScreenshot(item))
        if (isSelfie(content.largestFaceFraction)) set += PhotoCategory.Selfies
        if (set.isEmpty()) set += PhotoCategory.Other
        return set
    }
}
