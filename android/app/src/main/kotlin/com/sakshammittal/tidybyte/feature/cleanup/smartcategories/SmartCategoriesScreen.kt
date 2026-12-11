package com.sakshammittal.tidybyte.feature.cleanup.smartcategories

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemGrid
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope

/** The Swipe deck of [keys]; [deckKey] is null while a search is on (PRD §2.1). */
fun smartCategoriesDeck(handoff: IdHandoff, keys: List<String>, deckKey: String?) =
    Route.SwipeSession(SwipeFilter.Custom(handoff.put(keys)), deckKey)

/**
 * Smart Categories (AND-31). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes.
 * [onReviewInSwipe] gets the open category's photos, or the search results, as a [smartCategoriesDeck].
 */
@Composable
fun SmartCategoriesScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    analysis: AnalysisEngine,
    deleteFlow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    preferences: Preferences,
    handoff: IdHandoff,
    onBack: () -> Unit,
    onReviewInSwipe: (Route.SwipeSession) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel {
        SmartCategoriesViewModel(
            createSavedStateHandle(), scans, media, access, deleteFlow, appScope, preferences, SmartCategoriesScanner.of(analysis, thumbnails),
        )
    }
    SmartCategoriesScreen(vm, scans, thumbnails, onBack, { keys, deck -> onReviewInSwipe(smartCategoriesDeck(handoff, keys, deck)) }, partialAccess, onSelectMore)
}

@Composable
internal fun SmartCategoriesScreen(
    vm: SmartCategoriesViewModel,
    scans: ScanRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onReviewInSwipe: (keys: List<String>, deckKey: String?) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val phase = rememberToolPhase(scans, SmartCategoriesViewModel.TOOL, vm.resultCount)
    val visible by vm.visible.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val skipped by vm.skipped.collectAsStateWithLifecycle()
    val deckKey by vm.deckKey.collectAsStateWithLifecycle()
    val shown = visible.orEmpty()
    ItemToolScreen(
        model = vm,
        tool = SmartCategoriesViewModel.TOOL,
        explainer = stringResource(R.string.group_photos_into_memes_documents_food_pets_nature_selfies_a),
        emptyBody = stringResource(R.string.we_couldn_t_sort_any_photos_into_categories),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = if (shown.isEmpty()) null else ({ onReviewInSwipe(shown.map { it.key }, deckKey) }),
        phase = phase,
        onCancel = vm::cancel,
        skipped = skipped,
        actions = { if (phase == ToolPhase.Results) SortMenu(sort, SmartCategoriesViewModel.SORTS, { it.label }, vm::setSort) },
    ) { rows, _ -> SmartResults(vm, rows, thumbnails) }
}

@get:StringRes
internal val PhotoCategory.label: Int
    get() = when (this) {
        PhotoCategory.Memes -> R.string.memes_social
        PhotoCategory.Documents -> R.string.documents
        PhotoCategory.Food -> R.string.food
        PhotoCategory.Pets -> R.string.pets
        PhotoCategory.Nature -> R.string.nature
        PhotoCategory.Selfies -> R.string.selfies
        PhotoCategory.SavedFromApps -> R.string.saved_from_apps
        PhotoCategory.Other -> R.string.other
    }

private val CategorySensitivity.label: Int
    get() = when (this) {
        CategorySensitivity.Strict -> R.string.strict
        CategorySensitivity.Balanced -> R.string.balanced
        CategorySensitivity.Broad -> R.string.broad
    }

/** The search field, its message, the category chips (hidden while searching), then the grid or No Matching Photos. */
@Composable
private fun SmartResults(vm: SmartCategoriesViewModel, rows: List<MediaItem>, thumbnails: ThumbnailLoader) {
    val query by vm.query.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        SearchField(query, vm::search)
        search?.let {
            Text(
                stringResource(it.message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.sm),
            )
        }
        if (search == null) CategoryChips(categories, category, counts, vm::setCategory)
        if (rows.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Notes(vm)
                Text(stringResource(R.string.no_matching_photos), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.submit_a_content_search_or_try_different_words),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            ItemGrid(
                summary = pluralStringResource(R.plurals.n_photos_x, rows.size, rows.size, sizeText(rows)),
                items = rows,
                loader = thumbnails,
                selection = selection,
                onToggle = vm::toggle,
                onSelectAll = { vm.selectAll(rows) },
                onDeselectAll = { vm.deselectAll(rows) },
                onDelete = { vm.delete.request(listOf(it)) },
                modifier = Modifier.weight(1f),
                top = { Notes(vm) },
            )
        }
    }
}

/** iOS keeps a draft and searches on submit: the keyboard's Search key or the Search button. Clear ends the search. */
@Composable
private fun SearchField(query: String, onSearch: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(query) }
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        keyboard?.hide()
        onSearch(draft)
    }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        label = { Text(stringResource(R.string.search_scanned_photos)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (draft.isNotBlank()) submit() }),
        trailingIcon = {
            Row {
                if (draft.isNotBlank()) {
                    IconButton(onClick = submit) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
                }
                if (draft.isNotEmpty() || query.isNotEmpty()) {
                    IconButton(onClick = {
                        draft = ""
                        onSearch("")
                    }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear)) }
                }
            }
        },
    )
}

/** One chip per category with photos, with its count. The row scrolls sideways. */
@Composable
private fun CategoryChips(categories: List<PhotoCategory>, open: PhotoCategory?, counts: Map<PhotoCategory, Int>, onSelect: (PhotoCategory) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        val gutter = with(LocalDensity.current) { Spacing.lg.toPx() }
        categories.forEach { category ->
            // The open chip scrolls into view with the row's gutter, for example after a restore or when its category empties.
            val requester = remember { BringIntoViewRequester() }
            var size by remember { mutableStateOf(IntSize.Zero) }
            if (category == open && size != IntSize.Zero) {
                LaunchedEffect(size) { requester.bringIntoView(Rect(-gutter, 0f, size.width + gutter, size.height.toFloat())) }
            }
            FilterChip(
                selected = category == open,
                onClick = { onSelect(category) },
                label = { Text(stringResource(R.string.x_n, stringResource(category.label), counts[category] ?: 0)) },
                modifier = Modifier.bringIntoViewRequester(requester).onSizeChanged { size = it },
            )
        }
    }
}

/** The Saved from Apps note, the rescan offer when the setting changed since the scan, and Scan Again. */
@Composable
private fun Notes(vm: SmartCategoriesViewModel) {
    val scannedWith by vm.scannedWith.collectAsStateWithLifecycle()
    val sensitivity by vm.sensitivity.collectAsStateWithLifecycle()
    val guess by vm.savedFromAppsIsAGuess.collectAsStateWithLifecycle()
    val note = MaterialTheme.typography.bodyMedium
    Column(Modifier.padding(top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        val scanned = scannedWith
        if (scanned != null && scanned != sensitivity) {
            Text(stringResource(R.string.cleanup_blurry_sensitivity_changed, stringResource(scanned.label), stringResource(sensitivity.label)), style = note)
        }
        // The heuristics note shares its row with Scan Again, so the grid starts one row higher.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (guess) {
                Text(
                    stringResource(R.string.detected_by_file_name_heuristics_may_include_some_camera_pho),
                    style = note,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            TextButton(onClick = vm::scan) { Text(stringResource(R.string.scan_again)) }
        }
    }
}

@ThemePreviews
@Composable
private fun SmartCategoriesIdlePreview() = TidyTheme {
    CleanupToolScreen(
        title = stringResource(SmartCategoriesViewModel.TOOL.titleRes),
        icon = SmartCategoriesViewModel.TOOL.iconRes,
        explainer = stringResource(R.string.group_photos_into_memes_documents_food_pets_nature_selfies_a),
        emptyBody = stringResource(R.string.we_couldn_t_sort_any_photos_into_categories),
        phase = ToolPhase.Idle,
        selected = emptyList(),
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
    ) {}
}

@ThemePreviews
@Composable
private fun SmartCategoriesSearchAndChipsPreview() = TidyTheme {
    Column {
        SearchField("") {}
        CategoryChips(
            listOf(PhotoCategory.Memes, PhotoCategory.Documents, PhotoCategory.SavedFromApps),
            PhotoCategory.Documents,
            mapOf(PhotoCategory.Memes to 4, PhotoCategory.Documents to 12, PhotoCategory.SavedFromApps to 230),
        ) {}
    }
}
