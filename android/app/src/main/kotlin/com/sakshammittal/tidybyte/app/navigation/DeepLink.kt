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
         * Parses `tidybyte://storage|activity|swipe|cleanup` and `tidybyte://cleanup/<CleanupTool.key>`, as iOS
         * `DeepLink.swift:15-30`: the path is ignored except the first segment after `cleanup`, and an unknown
         * tool opens the Cleanup home. Pass `intent.dataString`. Another scheme, an unknown host or a malformed URI returns null.
         */
        fun parse(uri: String?): DeepLink? {
            val parsed = try {
                URI(uri ?: return null)
            } catch (_: URISyntaxException) {
                return null
            }
            if (parsed.scheme != "tidybyte") return null
            return when (parsed.host) {
                "storage" -> Storage
                "activity" -> Activity
                "swipe" -> Swipe
                "cleanup" -> parsed.path.orEmpty().split('/').firstOrNull { it.isNotEmpty() }
                    ?.let(CleanupTool::fromKey)?.let(::Tool) ?: CleanupHome
                else -> null
            }
        }
    }
}
