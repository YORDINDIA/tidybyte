package com.sakshammittal.tidybyte.core.media.api

/** The 13 Cleanup tools, in iOS order. [key] is the iOS tool ID (`livePhotos` became `motionPhotos`) and the deep-link segment. */
enum class CleanupTool(val key: String, val category: ToolCategory) {
    Duplicates("duplicates", ToolCategory.FreeUpSpace),
    Similar("similar", ToolCategory.FreeUpSpace),
    Screenshots("screenshots", ToolCategory.Organize),
    TextPhotos("textPhotos", ToolCategory.Organize),
    ScreenRecordings("screenRecordings", ToolCategory.FreeUpSpace),
    ChatMedia("chatMedia", ToolCategory.Organize),
    Blurry("blurry", ToolCategory.FreeUpSpace),
    SmartCategories("smartCategories", ToolCategory.Organize),
    LargeFiles("largeFiles", ToolCategory.FreeUpSpace),
    Bursts("bursts", ToolCategory.FreeUpSpace),
    MotionPhotos("motionPhotos", ToolCategory.Shrink),
    VideoCompression("videoCompression", ToolCategory.Shrink),
    PhotoCompression("photoCompression", ToolCategory.Shrink);

    companion object {
        fun fromKey(key: String): CleanupTool? = entries.firstOrNull { it.key == key }
    }
}

/** The three Cleanup home groups. */
enum class ToolCategory { FreeUpSpace, Organize, Shrink }
