package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.animateFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastMap
import eu.kanade.presentation.components.MergeSourceChips
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.ChapterTranslationAction
import eu.kanade.presentation.manga.components.ExpandableMangaDescription
import eu.kanade.presentation.manga.components.MangaActionRow
import eu.kanade.presentation.manga.components.MangaBottomActionMenu
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.manga.components.MangaInfoBox
import eu.kanade.presentation.manga.components.MangaRecommendations
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.manga.components.MissingChapterCountListItem
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.presentation.util.formatEpisodeNumber
import eu.kanade.presentation.util.formatTime
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaViewModel
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.translation.model.Translation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.shouldExpandFAB
import tachiyomi.source.local.isLocal
import java.util.concurrent.TimeUnit
import kotlin.time.Instant

@Composable
fun MangaScreen(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onRecommendationClick: (Manga) -> Unit = {},
    onEditInfoClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cloudManager = remember { uy.kohesive.injekt.Injekt.get<eu.kanade.tachiyomi.data.telegram.TelegramCloudManager>() }
    val onCopyTagToClipboard: (tag: String) -> Unit = {
        if (it.isNotEmpty()) {
            context.copyToClipboard(it, it)
        }
    }

    var pendingCloudChapters by remember { mutableStateOf<List<Chapter>?>(null) }
    var pendingCloudPreview by remember { mutableStateOf<eu.kanade.tachiyomi.data.telegram.LocalBatchPreview?>(null) }

    val triggerLocalCloudUpload: (() -> Unit)? = if (state.manga.isLocal()) {
        {
            val selected = state.processedChapters.filter { it.selected }.map { it.chapter }
            val targets = if (selected.isNotEmpty()) selected else state.processedChapters.map { it.chapter }
            if (targets.isNotEmpty()) {
                scope.launch {
                    pendingCloudChapters = targets
                    pendingCloudPreview = cloudManager.previewLocalChaptersUpload(state.manga, targets)
                }
            }
        }
    } else {
        null
    }

    val previewSnapshot = pendingCloudPreview
    val chaptersSnapshot = pendingCloudChapters
    if (chaptersSnapshot != null && previewSnapshot != null) {
        val targets = chaptersSnapshot
        val preview = previewSnapshot
        val totalMb = String.format(java.util.Locale.US, "%.1f MB", preview.uploadableBytes / (1024.0 * 1024.0))
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                pendingCloudChapters = null
                pendingCloudPreview = null
            },
            title = { androidx.compose.material3.Text(stringResource(MR.strings.telegram_cloud_send_confirm_title)) },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text(
                        stringResource(
                            MR.strings.telegram_cloud_send_confirm_summary,
                            state.manga.title,
                            preview.uploadableCount,
                            totalMb,
                        ),
                    )
                    if (preview.duplicateCount > 0) {
                        androidx.compose.material3.Text(
                            text = stringResource(MR.strings.telegram_cloud_send_duplicates_hint, preview.duplicateCount),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (preview.over20MbCount > 0) {
                        androidx.compose.material3.Text(
                            text = stringResource(MR.strings.telegram_cloud_send_over20mb_notice, preview.over20MbCount),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    androidx.compose.material3.Text(
                        text = stringResource(MR.strings.telegram_cloud_local_safety_promise),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    enabled = preview.uploadableCount > 0,
                    onClick = {
                        pendingCloudChapters = null
                        pendingCloudPreview = null
                        scope.launch {
                            val queued = cloudManager.enqueueLocalChaptersUpload(state.manga, targets, skipDuplicates = true)
                            val count = queued.count { it.status == "PENDING" }
                            onAllChapterSelected(false)
                            snackbarHostState.showSnackbar(
                                context.ctxStringResource(MR.strings.telegram_cloud_send_queued_toast, count),
                            )
                        }
                    },
                ) {
                    androidx.compose.material3.Text(stringResource(MR.strings.telegram_cloud_send_action))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        pendingCloudChapters = null
                        pendingCloudPreview = null
                    },
                ) {
                    androidx.compose.material3.Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    if (!isTabletUi) {
        MangaScreenSmallImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            nextUpdate = nextUpdate,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onTranslateDownloadedClicked = onTranslateDownloadedClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onEditNotesClicked = onEditNotesClicked,
            onToggleAutomaticTranslation = onToggleAutomaticTranslation,
            onExportEpubClicked = onExportEpubClicked,
            onClickManageMergeSources = onClickManageMergeSources,
            onSelectMergeSource = onSelectMergeSource,
            onSplitMergeSource = onSplitMergeSource,
            onRecommendationClick = onRecommendationClick,
            onEditInfoClicked = onEditInfoClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            onTranslationChapter = onTranslationChapter,
            onClickUploadToTelegramCloud = triggerLocalCloudUpload,
        )
    } else {
        MangaScreenLargeImpl(
            state = state,
            snackbarHostState = snackbarHostState,
            chapterSwipeStartAction = chapterSwipeStartAction,
            chapterSwipeEndAction = chapterSwipeEndAction,
            nextUpdate = nextUpdate,
            navigateUp = navigateUp,
            onChapterClicked = onChapterClicked,
            onDownloadChapter = onDownloadChapter,
            onAddToLibraryClicked = onAddToLibraryClicked,
            onWebViewClicked = onWebViewClicked,
            onWebViewLongClicked = onWebViewLongClicked,
            onTrackingClicked = onTrackingClicked,
            onTagSearch = onTagSearch,
            onCopyTagToClipboard = onCopyTagToClipboard,
            onFilterButtonClicked = onFilterButtonClicked,
            onRefresh = onRefresh,
            onContinueReading = onContinueReading,
            onSearch = onSearch,
            onCoverClicked = onCoverClicked,
            onShareClicked = onShareClicked,
            onDownloadActionClicked = onDownloadActionClicked,
            onTranslateDownloadedClicked = onTranslateDownloadedClicked,
            onEditCategoryClicked = onEditCategoryClicked,
            onEditIntervalClicked = onEditFetchIntervalClicked,
            onMigrateClicked = onMigrateClicked,
            onEditNotesClicked = onEditNotesClicked,
            onToggleAutomaticTranslation = onToggleAutomaticTranslation,
            onExportEpubClicked = onExportEpubClicked,
            onClickManageMergeSources = onClickManageMergeSources,
            onSelectMergeSource = onSelectMergeSource,
            onSplitMergeSource = onSplitMergeSource,
            onRecommendationClick = onRecommendationClick,
            onEditInfoClicked = onEditInfoClicked,
            onMultiBookmarkClicked = onMultiBookmarkClicked,
            onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
            onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
            onMultiDeleteClicked = onMultiDeleteClicked,
            onChapterSwipe = onChapterSwipe,
            onChapterSelected = onChapterSelected,
            onAllChapterSelected = onAllChapterSelected,
            onInvertSelection = onInvertSelection,
            onTranslationChapter = onTranslationChapter,
            onClickUploadToTelegramCloud = triggerLocalCloudUpload,
        )
    }
}

@Composable
private fun MangaScreenSmallImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onEditNotesClicked: () -> Unit,
    onRecommendationClick: (Manga) -> Unit = {},
    onEditInfoClicked: (() -> Unit)? = null,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For chapter swipe
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onClickUploadToTelegramCloud: (() -> Unit)? = null,
) {
    val chapterListState = rememberLazyListState()

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val sourceMap = remember(state.mergeSources) {
        state.mergeSources.associate { it.id to it.sourceName }
    }

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    Scaffold(
        topBar = {
            val selectedChapterCount: Int = remember(chapters) {
                chapters.count { it.selected }
            }
            val isFirstItemVisible by remember {
                derivedStateOf { chapterListState.firstVisibleItemIndex == 0 }
            }
            val isFirstItemScrolled by remember {
                derivedStateOf { chapterListState.firstVisibleItemScrollOffset > 0 }
            }
            val titleAlpha by animateFloatAsState(
                if (!isFirstItemVisible) 1f else 0f,
                label = "Top Bar Title",
            )
            val backgroundAlpha by animateFloatAsState(
                if (!isFirstItemVisible || isFirstItemScrolled) 1f else 0f,
                label = "Top Bar Background",
            )
            MangaToolbar(
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickTranslateDownloaded = onTranslateDownloadedClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickManageMergeSources = onClickManageMergeSources,
                onClickEditNotes = onEditNotesClicked,
                onClickEditInfo = onEditInfoClicked,
                automaticTranslationEnabled = state.autoTranslateEnabled,
                onClickToggleAutomaticTranslation = onToggleAutomaticTranslation,
                onClickExportEpub = onExportEpubClicked,
                isAnime = state.isAnime,
                isLocalSource = state.manga.isLocal(),
                onClickUploadToTelegramCloud = onClickUploadToTelegramCloud,
                mangaDescription = state.manga.description.orEmpty(),
                mangaGenresText = state.manga.genre?.joinToString(", ").orEmpty(),
                actionModeCounter = selectedChapterCount,
                onCancelActionMode = { onAllChapterSelected(false) },
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                titleAlphaProvider = { titleAlpha },
                backgroundAlphaProvider = { backgroundAlpha },
            )
        },
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            SharedMangaBottomActionMenu(
                selected = selectedChapters,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onTranslationChapter = onTranslationChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                fillFraction = 1f,
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            SmallExtendedFloatingActionButton(
                text = {
                    val isReading = remember(state.chapters) {
                        state.chapters.fastAny { it.chapter.read }
                    }
                    Text(
                        text = if (state.isAnime) {
                            stringResource(AYMR.strings.action_watch)
                        } else {
                            stringResource(if (isReading) MR.strings.action_resume else MR.strings.action_start)
                        },
                    )
                },
                icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        val topPadding = contentPadding.calculateTopPadding()

        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(top = topPadding),
        ) {
            val layoutDirection = LocalLayoutDirection.current
            VerticalFastScroller(
                listState = chapterListState,
                topContentPadding = topPadding,
                endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(),
                    state = chapterListState,
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    ),
                ) {
                    item(
                        key = MangaScreenItem.INFO_BOX,
                        contentType = MangaScreenItem.INFO_BOX,
                    ) {
                        MangaInfoBox(
                            isTabletUi = false,
                            appBarPadding = topPadding,
                            manga = state.manga,
                            sourceName = remember(state.source) { state.source.getNameForMangaInfo() },
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                    }

                    item(
                        key = MangaScreenItem.ACTION_ROW,
                        contentType = MangaScreenItem.ACTION_ROW,
                    ) {
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = state.trackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                    }

                    item(
                        key = MangaScreenItem.DESCRIPTION_WITH_TAG,
                        contentType = MangaScreenItem.DESCRIPTION_WITH_TAG,
                    ) {
                        ExpandableMangaDescription(
                            defaultExpandState = state.isFromSource,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                    }

                    if (state.mergeSources.size > 1 && onSelectMergeSource != null && onSplitMergeSource != null) {
                        item(
                            key = "merge_source_chips",
                            contentType = "merge_source_chips",
                        ) {
                            MergeSourceChips(
                                sources = state.mergeSources,
                                selectedId = state.selectedMergeSource,
                                onSelect = onSelectMergeSource,
                                onSplitSource = onSplitMergeSource,
                            )
                        }
                    }

                    if (state.manga.favorite || state.isMerged) {
                        item(
                            key = "recommendations",
                            contentType = "recommendations",
                        ) {
                            MangaRecommendations(
                                entries = state.recommendations,
                                isLoading = state.isLoadingRecommendations,
                                onMangaClick = onRecommendationClick,
                                modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
                            )
                        }
                    }

                    item(
                        key = MangaScreenItem.CHAPTER_HEADER,
                        contentType = MangaScreenItem.CHAPTER_HEADER,
                    ) {
                        val missingChapterCount = remember(chapters) {
                            chapters.map { it.chapter.chapterNumber }.missingChaptersCount()
                        }
                        ChapterHeader(
                            enabled = !isAnySelected,
                            chapterCount = chapters.size,
                            missingChapterCount = missingChapterCount,
                            onClick = onFilterClicked,
                            isAnime = state.isAnime,
                        )
                    }

                    sharedChapterItems(
                        manga = state.manga,
                        chapters = listItem,
                        isAnyChapterSelected = chapters.fastAny { it.selected },
                        chapterSwipeStartAction = chapterSwipeStartAction,
                        chapterSwipeEndAction = chapterSwipeEndAction,
                        onChapterClicked = onChapterClicked,
                        onDownloadChapter = onDownloadChapter,
                        onChapterSelected = onChapterSelected,
                        onChapterSwipe = onChapterSwipe,
                        onTranslationChapter = onTranslationChapter,
                        isAnime = state.isAnime,
                        isNovel =
                        state.source is eu.kanade.tachiyomi.source.INovelSource ||
                            state.source is eu.kanade.tachiyomi.novelsource.NovelSource,
                        isMerged = state.isMerged,
                        selectedMergeSource = state.selectedMergeSource,
                        sourceMap = sourceMap,
                    )
                }
            }
        }
    }
}

@Composable
fun MangaScreenLargeImpl(
    state: MangaViewModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,

    // For tags menu
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,

    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,

    // For cover dialog
    onCoverClicked: () -> Unit,

    // For top action menu
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onTranslateDownloadedClicked: (() -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onClickManageMergeSources: (() -> Unit)? = null,
    onSelectMergeSource: ((Long?) -> Unit)? = null,
    onSplitMergeSource: ((Long) -> Unit)? = null,
    onEditNotesClicked: () -> Unit,
    onRecommendationClick: (Manga) -> Unit = {},
    onEditInfoClicked: (() -> Unit)? = null,
    onToggleAutomaticTranslation: (() -> Unit)? = null,
    onExportEpubClicked: (() -> Unit)? = null,

    // For bottom action menu
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,

    // For swipe actions
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,

    // Chapter selection
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onClickUploadToTelegramCloud: (() -> Unit)? = null,
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val sourceMap = remember(state.mergeSources) {
        state.mergeSources.associate { it.id to it.sourceName }
    }

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val chapterListState = rememberLazyListState()

    BackHandler(enabled = isAnySelected) {
        onAllChapterSelected(false)
    }

    Scaffold(
        topBar = {
            val selectedChapterCount = remember(chapters) {
                chapters.count { it.selected }
            }
            MangaToolbar(
                modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterButtonClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickTranslateDownloaded = onTranslateDownloadedClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickManageMergeSources = onClickManageMergeSources,
                onClickEditNotes = onEditNotesClicked,
                onClickEditInfo = onEditInfoClicked,
                automaticTranslationEnabled = state.autoTranslateEnabled,
                onClickToggleAutomaticTranslation = onToggleAutomaticTranslation,
                onClickExportEpub = onExportEpubClicked,
                isAnime = state.isAnime,
                isLocalSource = state.manga.isLocal(),
                onClickUploadToTelegramCloud = onClickUploadToTelegramCloud,
                mangaDescription = state.manga.description.orEmpty(),
                mangaGenresText = state.manga.genre?.joinToString(", ").orEmpty(),
                onCancelActionMode = { onAllChapterSelected(false) },
                actionModeCounter = selectedChapterCount,
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = { onInvertSelection() },
                titleAlphaProvider = { 1f },
                backgroundAlphaProvider = { 1f },
            )
        },
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            // Aligned by its own modifier: a wrapper would always be laid out, and the scaffold then drops the
            // navigation bar inset under the FAB
            SharedMangaBottomActionMenu(
                selected = selectedChapters,
                onMultiBookmarkClicked = onMultiBookmarkClicked,
                onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                onDownloadChapter = onDownloadChapter,
                onTranslationChapter = onTranslationChapter,
                onMultiDeleteClicked = onMultiDeleteClicked,
                fillFraction = 0.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentWidth(Alignment.End),
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            val isFABVisible = remember(chapters) {
                chapters.fastAny { !it.chapter.read } && !isAnySelected
            }
            SmallExtendedFloatingActionButton(
                text = {
                    val isReading = remember(state.chapters) {
                        state.chapters.fastAny { it.chapter.read }
                    }
                    Text(
                        text = if (state.isAnime) {
                            stringResource(AYMR.strings.action_watch)
                        } else {
                            stringResource(
                                if (isReading) MR.strings.action_resume else MR.strings.action_start,
                            )
                        },
                    )
                },
                icon = { Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null) },
                onClick = onContinueReading,
                expanded = chapterListState.shouldExpandFAB(),
                modifier = Modifier.animateFloatingActionButton(
                    visible = isFABVisible,
                    alignment = Alignment.BottomEnd,
                ),
            )
        },
    ) { contentPadding ->
        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(
                start = insetPadding.calculateStartPadding(layoutDirection),
                top = with(density) { topBarHeight.toDp() },
                end = insetPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            TwoPanelBox(
                modifier = Modifier.padding(
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
                startContent = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                    ) {
                        MangaInfoBox(
                            isTabletUi = true,
                            appBarPadding = contentPadding.calculateTopPadding(),
                            manga = state.manga,
                            sourceName = remember(state.source) { state.source.getNameForMangaInfo() },
                            isStubSource = remember(state.source) { state.source is StubSource },
                            onCoverClick = onCoverClicked,
                            doSearch = onSearch,
                        )
                        MangaActionRow(
                            favorite = state.manga.favorite,
                            trackingCount = state.trackingCount,
                            nextUpdate = nextUpdate,
                            isUserIntervalMode = state.manga.fetchInterval < 0,
                            onAddToLibraryClicked = onAddToLibraryClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onTrackingClicked = onTrackingClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditCategory = onEditCategoryClicked,
                        )
                        ExpandableMangaDescription(
                            defaultExpandState = true,
                            description = state.manga.description,
                            tagsProvider = { state.manga.genre },
                            notes = state.manga.notes,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onEditNotes = onEditNotesClicked,
                        )
                    }
                },
                endContent = {
                    VerticalFastScroller(
                        listState = chapterListState,
                        topContentPadding = contentPadding.calculateTopPadding(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxHeight(),
                            state = chapterListState,
                            contentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding(),
                            ),
                        ) {
                            if (state.mergeSources.size > 1 && onSelectMergeSource != null &&
                                onSplitMergeSource != null
                            ) {
                                item(
                                    key = "merge_source_chips",
                                    contentType = "merge_source_chips",
                                ) {
                                    MergeSourceChips(
                                        sources = state.mergeSources,
                                        selectedId = state.selectedMergeSource,
                                        onSelect = onSelectMergeSource,
                                        onSplitSource = onSplitMergeSource,
                                    )
                                }
                            }

                            if (state.manga.favorite || state.isMerged) {
                                item(
                                    key = "recommendations",
                                    contentType = "recommendations",
                                ) {
                                    MangaRecommendations(
                                        entries = state.recommendations,
                                        isLoading = state.isLoadingRecommendations,
                                        onMangaClick = onRecommendationClick,
                                        modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
                                    )
                                }
                            }

                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                val missingChapterCount = remember(chapters) {
                                    chapters.map { it.chapter.chapterNumber }.missingChaptersCount()
                                }
                                ChapterHeader(
                                    enabled = !isAnySelected,
                                    chapterCount = chapters.size,
                                    missingChapterCount = missingChapterCount,
                                    onClick = onFilterButtonClicked,
                                    isAnime = state.isAnime,
                                )
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                chapters = listItem,
                                isAnyChapterSelected = chapters.fastAny { it.selected },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                onChapterClicked = onChapterClicked,
                                onDownloadChapter = onDownloadChapter,
                                onChapterSelected = onChapterSelected,
                                onChapterSwipe = onChapterSwipe,
                                onTranslationChapter = onTranslationChapter,
                                isAnime = state.isAnime,
                                isNovel =
                                state.source is eu.kanade.tachiyomi.source.INovelSource ||
                                    state.source is eu.kanade.tachiyomi.novelsource.NovelSource,
                                isMerged = state.isMerged,
                                selectedMergeSource = state.selectedMergeSource,
                                sourceMap = sourceMap,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SharedMangaBottomActionMenu(
    selected: List<ChapterList.Item>,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    fillFraction: Float,
    modifier: Modifier = Modifier,
) {
    MangaBottomActionMenu(
        visible = selected.isNotEmpty(),
        modifier = modifier.fillMaxWidth(fillFraction),
        onBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.bookmark } },
        onRemoveBookmarkClicked = {
            onMultiBookmarkClicked.invoke(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAll { it.chapter.bookmark } },
        onMarkAsReadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, true)
        }.takeIf { selected.fastAny { !it.chapter.read } },
        onMarkAsUnreadClicked = {
            onMultiMarkAsReadClicked(selected.fastMap { it.chapter }, false)
        }.takeIf { selected.fastAny { it.chapter.read || it.chapter.lastPageRead > 0L } },
        onMarkPreviousAsReadClicked = {
            onMarkPreviousAsReadClicked(selected[0].chapter)
        }.takeIf { selected.size == 1 },
        onDownloadClicked = {
            onDownloadChapter!!(selected.toList(), ChapterDownloadAction.START)
        }.takeIf {
            onDownloadChapter != null && selected.fastAny { it.downloadState != Download.State.DOWNLOADED }
        },
        onTranslateClicked = {
            selected
                .filter {
                    it.downloadState == Download.State.DOWNLOADED &&
                        it.translationState == Translation.State.NOT_TRANSLATED
                }
                .forEach { onTranslationChapter?.invoke(it, ChapterTranslationAction.START) }
        }.takeIf {
            onTranslationChapter != null && selected.fastAny {
                it.downloadState == Download.State.DOWNLOADED &&
                    it.translationState == Translation.State.NOT_TRANSLATED
            }
        },
        onDeleteClicked = {
            onMultiDeleteClicked(selected.fastMap { it.chapter })
        }.takeIf {
            selected.fastAny { it.downloadState == Download.State.DOWNLOADED }
        },
    )
}

private fun LazyListScope.sharedChapterItems(
    manga: Manga,
    chapters: List<ChapterList>,
    isAnyChapterSelected: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    // TachiyomiAT
    onTranslationChapter: ((ChapterList.Item, ChapterTranslationAction) -> Unit)?,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    isAnime: Boolean = false,
    isNovel: Boolean = false,
    isMerged: Boolean = false,
    selectedMergeSource: Long? = null,
    sourceMap: Map<Long, String> = emptyMap(),
) {
    items(
        items = chapters,
        key = { item ->
            when (item) {
                is ChapterList.MissingCount -> "missing-count-${item.id}"
                is ChapterList.Item -> "chapter-${item.id}"
            }
        },
        contentType = { MangaScreenItem.CHAPTER },
    ) { item ->
        val haptic = LocalHapticFeedback.current

        when (item) {
            is ChapterList.MissingCount -> {
                MissingChapterCountListItem(count = item.count)
            }
            is ChapterList.Item -> {
                val sourceLabel = if (isMerged && selectedMergeSource == null) {
                    sourceMap[item.chapter.mangaId]
                } else {
                    null
                }
                val scanlator = listOfNotNull(
                    sourceLabel,
                    item.chapter.scanlator.takeIf { !it.isNullOrBlank() },
                ).joinToString(" • ").ifEmpty { null }
                val liveContext = LocalContext.current
                val canLiveTranslate = remember(manga.id, manga.source) {
                    !isAnime && !isNovel && !manga.isLocal() &&
                        eu.kanade.translation.live.LiveTranslateAvailability.canLiveTranslate(manga)
                }
                val openLive: () -> Unit = {
                    liveContext.startActivity(
                        eu.kanade.tachiyomi.ui.reader.ReaderActivity.newIntent(
                            liveContext,
                            item.chapter.mangaId,
                            item.chapter.id,
                            liveTranslate = true,
                        ),
                    )
                }
                val chapterTitle = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                    stringResource(MR.strings.display_mode_chapter, formatChapterNumber(item.chapter.chapterNumber))
                } else {
                    item.chapter.name
                }
                val wholeProgress by eu.kanade.translation.live.WholeChapterTranslations.progress.collectAsState()
                MangaChapterListItem(
                    onLiveTranslateClick = if (canLiveTranslate && !isAnyChapterSelected) openLive else null,
                    onLiveTranslateWhole = {
                        eu.kanade.translation.live.WholeChapterTranslations.start(manga, item.chapter)
                    },
                    liveTranslateProgress = wholeProgress[item.chapter.id],
                    onLiveTranslateStop = {
                        eu.kanade.translation.live.WholeChapterTranslations.stop(item.chapter.id)
                    },
                    // Fork: translations shared in the cloud for this chapter
                    cloudSlot = if (canLiveTranslate && !isAnyChapterSelected) {
                        {
                            eu.kanade.presentation.manga.components.ChapterCloudControl(
                                manga = manga,
                                chapterId = item.chapter.id,
                                chapterUrl = item.chapter.url,
                                chapterTitle = chapterTitle,
                                onOpenLive = openLive,
                            )
                        }
                    } else {
                        null
                    },
                    title = if (manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
                        stringResource(
                            if (isAnime) AYMR.strings.display_mode_episode else MR.strings.display_mode_chapter,
                            if (isAnime) {
                                formatEpisodeNumber(item.chapter.chapterNumber, item.chapter.name)
                            } else {
                                formatChapterNumber(item.chapter.chapterNumber)
                            },
                        )
                    } else {
                        item.chapter.name
                    },
                    date = relativeDateText(item.chapter.dateUpload),
                    readProgress = when {
                        isAnime -> {
                            item.chapter.lastPageRead
                                .takeIf { !item.chapter.read && it > 0L }
                                ?.let {
                                    if (item.chapter.totalSeconds > 0L) {
                                        stringResource(
                                            AYMR.strings.episode_progress,
                                            formatTime(it),
                                            formatTime(item.chapter.totalSeconds),
                                        )
                                    } else {
                                        stringResource(
                                            AYMR.strings.episode_progress_no_total,
                                            formatTime(it),
                                        )
                                    }
                                }
                        }
                        isNovel -> {
                            item.chapter.lastPageRead
                                .takeIf { !item.chapter.read && it in 1L..99L }
                                ?.let { "$it%" }
                        }
                        else -> {
                            item.chapter.lastPageRead
                                .takeIf { !item.chapter.read && it > 0L }
                                ?.let {
                                    stringResource(
                                        MR.strings.chapter_progress,
                                        it + 1,
                                    )
                                }
                        }
                    },
                    scanlator = scanlator,
                    read = item.chapter.read,
                    bookmark = item.chapter.bookmark,
                    selected = item.selected,
                    downloadIndicatorEnabled = !isAnyChapterSelected && !manga.isLocal(),
                    downloadStateProvider = { item.downloadState },
                    // TachiyomiAT
                    translationStateProvider = { item.translationState },
                    translationProgressProvider = { item.translationProgress },
                    downloadProgressProvider = { item.downloadProgress },
                    chapterSwipeStartAction = chapterSwipeStartAction,
                    chapterSwipeEndAction = chapterSwipeEndAction,
                    onLongClick = {
                        onChapterSelected(item, !item.selected, true)
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onClick = {
                        onChapterItemClick(
                            chapterItem = item,
                            isAnyChapterSelected = isAnyChapterSelected,
                            onToggleSelection = { onChapterSelected(item, !item.selected, false) },
                            onChapterClicked = onChapterClicked,
                        )
                    },
                    // TachiyomiAT
                    onTranslationClick = if (onTranslationChapter != null) {
                        { onTranslationChapter(item, it) }
                    } else {
                        null
                    },
                    onDownloadClick = if (onDownloadChapter != null) {
                        { onDownloadChapter(listOf(item), it) }
                    } else {
                        null
                    },
                    onChapterSwipe = {
                        onChapterSwipe(item, it)
                    },
                    fillermark = isAnime && item.chapter.fillermark,
                    previewUrl = item.chapter.previewUrl.takeIf { isAnime },
                    summary = item.chapter.summary.takeIf { isAnime },
                )
            }
        }
    }
}

private fun onChapterItemClick(
    chapterItem: ChapterList.Item,
    isAnyChapterSelected: Boolean,
    onToggleSelection: (Boolean) -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    when {
        chapterItem.selected -> onToggleSelection(false)
        isAnyChapterSelected -> onToggleSelection(true)
        else -> onChapterClicked(chapterItem.chapter)
    }
}
