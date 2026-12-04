package com.sakshammittal.tidybyte.core.designsystem

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Blurry
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Bursts
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.ChatMedia
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Duplicates
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.LargeFiles
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.MotionPhotos
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.PhotoCompression
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.ScreenRecordings
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Screenshots
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.Similar
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.SmartCategories
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.TextPhotos
import com.sakshammittal.tidybyte.core.media.api.CleanupTool.VideoCompression
import com.sakshammittal.tidybyte.core.media.api.ToolCategory

/** iOS `CleanupTool.name`. */
@get:StringRes
val CleanupTool.titleRes: Int
    get() = when (this) {
        Duplicates -> R.string.duplicates
        Similar -> R.string.similar_photos
        Screenshots -> R.string.screenshots
        TextPhotos -> R.string.text_photos
        ScreenRecordings -> R.string.screen_recordings
        ChatMedia -> R.string.chat_media
        Blurry -> R.string.blurry_photos
        SmartCategories -> R.string.smart_categories
        LargeFiles -> R.string.large_files
        Bursts -> R.string.burst_photos
        MotionPhotos -> R.string.platform_live_photos
        VideoCompression -> R.string.video_compression
        PhotoCompression -> R.string.photo_compression
    }

/** Material Symbols for the iOS SF Symbols (report 02, "Brand kit for Android"). */
@get:DrawableRes
val CleanupTool.iconRes: Int
    get() = when (this) {
        Duplicates -> R.drawable.ic_content_copy
        Similar -> R.drawable.ic_filter_none
        Screenshots -> R.drawable.ic_screenshot
        TextPhotos -> R.drawable.ic_document_scanner
        ScreenRecordings -> R.drawable.ic_radio_button_checked
        ChatMedia -> R.drawable.ic_forum
        Blurry -> R.drawable.ic_blur_on
        SmartCategories -> R.drawable.ic_auto_awesome_mosaic
        LargeFiles -> R.drawable.ic_hard_drive
        Bursts -> R.drawable.ic_burst_mode
        MotionPhotos -> R.drawable.ic_motion_photos_on
        VideoCompression -> R.drawable.ic_video_settings
        PhotoCompression -> R.drawable.ic_photo_size_select_large
    }

/** iOS `CleanupToolCategory.title`. */
@get:StringRes
val ToolCategory.titleRes: Int
    get() = when (this) {
        ToolCategory.FreeUpSpace -> R.string.free_up_space
        ToolCategory.Organize -> R.string.review_organize
        ToolCategory.Shrink -> R.string.reclaim_without_deleting
    }
