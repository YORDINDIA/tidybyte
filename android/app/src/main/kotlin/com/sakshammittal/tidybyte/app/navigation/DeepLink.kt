package com.sakshammittal.tidybyte.app.navigation

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import java.net.URI
import java.net.URISyntaxException

/** A target reachable from outside the app: widget, shortcut or `tidybyte://` intent (iOS `App/DeepLink.swift`). */
sealed interface DeepLink {
    data object Storage : DeepLink

    data object Activity : DeepLink

    data object Swipe : DeepLink

    data object CleanupHome : DeepLink

    data class Tool(val tool: CleanupTool) : DeepLink

    companion object {
        /**
         * Parses `tidybyte://storage|activity|swipe|cleanup` and `tidybyte://cleanup/<CleanupTool.key>`.
         * Pass `intent.dataString`. A trailing slash is allowed; anything else unknown or malformed returns null.
         */
        fun parse(uri: String?): DeepLink? {
            val parsed = try {
                URI(uri ?: return null)
            } catch (_: URISyntaxException) {
                return null
            }
            if (parsed.scheme != "tidybyte") return null
            val segments = parsed.path.orEmpty().split('/').filter { it.isNotEmpty() }
            return when (parsed.host) {
                "storage" -> Storage.takeIf { segments.isEmpty() }
                "activity" -> Activity.takeIf { segments.isEmpty() }
                "swipe" -> Swipe.takeIf { segments.isEmpty() }
                "cleanup" -> when (segments.size) {
                    0 -> CleanupHome
                    1 -> CleanupTool.fromKey(segments[0])?.let(::Tool)
                    else -> null
                }
                else -> null
            }
        }
    }
}
