package com.sakshammittal.tidybyte.core.media.api

/** One decision in one swipe deck. Room stores it by name: never rename a constant. */
enum class DeckDecision { Keep, Skip, Album, Marked, Convert, KeepMotion }

/** App-wide swipe history ("Not Swiped Yet"). A mark never writes one. Room stores it by name: never rename a constant. */
enum class SwipeDecision { Deleted, AddedToAlbum, Skipped, Kept }

/** Blur cut-off on the Laplacian variance of a 512 px grey image. Stored by name, which is the iOS raw value. */
enum class BlurSensitivity(val varianceThreshold: Float) { Low(40f), Medium(70f), High(120f) }

/** Smart Categories label floor and text-coverage threshold. Stored by name, which is the iOS raw value. */
enum class CategorySensitivity(val confidenceFloor: Float, val textCoverage: Float) {
    Strict(0.30f, 0.18f),
    Balanced(0.20f, 0.12f),
    Broad(0.10f, 0.08f),
}
