package com.sakshammittal.tidybyte.app.localization

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * What one or more passes over the composed tree found: the text that clips, and every text seen. A clip is text
 * that does not fit at the font scale the pass expects. [texts] lets a test prove that each string it means to check
 * was on screen, so an empty clip list cannot pass by showing nothing.
 */
class ClipScan(private val expectedScale: Float) {
    val clips = linkedSetOf<String>()
    val texts = linkedSetOf<String>()

    /**
     * Fails when any text clips, or when a key has no text on screen. A key maps to the templates it may show: one for
     * a string, one per CLDR category for a plural. A key is on screen when a seen text matches one of its templates.
     *
     * [known] lists text that clips for a reason outside the strings (a fixed-height row in feature code). Each known
     * text must still clip, so the list cannot go stale: when the code is fixed, the check fails until the entry is removed.
     */
    fun assertFits(expected: Map<String, Set<String>>, known: Set<String> = emptySet()) {
        fun isKnown(clip: String) = known.any { clip.startsWith("\"$it\":") }
        assertEquals("clipped text", emptyList<String>(), clips.filterNot(::isKnown))
        val fixed = known.filterNot { k -> clips.any { it.startsWith("\"$k\":") } }
        assertTrue("known clip no longer clips, remove it from the list: $fixed", fixed.isEmpty())
        // A node can merge a row's title, value and supporting text: each line of a node is matched on its own.
        val lines = texts.flatMap { it.lines() }
        val missing = expected.filterValues { templates -> templates.none { t -> lines.any { matches(t, it) } } }.keys
        assertTrue("never on screen: $missing", missing.isEmpty())
    }

    /** Records every composed text node of [rule]: its text, and a clip line when it does not fit. */
    internal fun record(rule: ComposeTestRule) {
        rule.onAllNodesWithLayout().forEach { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
            if (text.isNotEmpty()) texts += text
            clipOf(node, text, expectedScale)?.let { clips += it }
        }
    }
}

/** Scans every composed text node, including dialogs and sheets (unmerged). Off-screen lazy rows are not composed. */
fun ComposeTestRule.scanComposed(expectedScale: Float): ClipScan = ClipScan(expectedScale).also { it.record(this) }

/**
 * Scrolls the lazy list with [tag] one row at a time, so every row is composed once, and scans each step. The list's
 * collection info sets the number of rows.
 */
fun ComposeTestRule.scanEveryRow(tag: String, expectedScale: Float): ClipScan {
    val scan = ClipScan(expectedScale)
    val list = onNodeWithTag(tag)
    val rows = list.fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount
    check(rows > 0) { "$tag has no rows to scroll" }
    for (row in 0 until rows) {
        list.performScrollToIndex(row)
        waitForIdle()
        scan.record(this)
    }
    return scan
}

private fun ComposeTestRule.onAllNodesWithLayout() =
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes()

/**
 * A node clips when it exceeds its maxLines (an ellipsis or a cut), when one line is wider than its box (a single
 * word, or a label with no wrap), or when the paragraph is taller than its box. The `didOverflow*` flags are not used:
 * they report a 300 dp box as overflowing for a two-letter label, and `getLineEnd` does not report an ellipsized line
 * as shorter than the text. The font scale is checked too, so a dialog or sheet that drops the scale fails.
 */
private fun clipOf(node: SemanticsNode, text: String, expectedScale: Float): String? {
    val layout = layoutOf(node) ?: return null
    val paragraph = layout.multiParagraph
    val reasons = buildList {
        if (paragraph.didExceedMaxLines) add("exceeds maxLines")
        if (layout.lineCount == 1 && paragraph.maxIntrinsicWidth > layout.size.width + 0.5f) add("wider than its box")
        if (paragraph.height > layout.size.height + 0.5f) {
            add("taller than its box: ${layout.lineCount} lines in ${layout.size.height}px high, ${layout.size.width}px wide, unwrapped ${paragraph.maxIntrinsicWidth.toInt()}px")
        }
        val scale = layout.layoutInput.density.fontScale
        if (scale != expectedScale) add("font scale $scale, expected $expectedScale")
    }
    return if (reasons.isEmpty()) null else "\"$text\": ${reasons.joinToString(", ")}"
}

private val placeholder = Regex("%(\\d+\\$)?[a-zA-Z@]")

/** True when [text] is [template] with its placeholders filled in, in order. A template with no words never matches. */
private fun matches(template: String, text: String): Boolean {
    val pieces = template.split(placeholder)
    if (pieces.all { it.isBlank() }) return false
    return Regex(pieces.joinToString(".*") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL).matchEntire(text.trim()) != null
}

internal fun layoutOf(node: SemanticsNode): TextLayoutResult? {
    val out = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
    return out.firstOrNull()
}
