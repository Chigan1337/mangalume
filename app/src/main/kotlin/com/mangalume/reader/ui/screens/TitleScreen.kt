package com.mangalume.reader.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.DownloadStatus
import com.mangalume.reader.DownloadTask
import com.mangalume.reader.MainTab
import com.mangalume.reader.TitleUiState
import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.bestCoverUrl
import com.mangalume.reader.data.buildAliasIndex
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.contentRatingLabel
import com.mangalume.reader.data.contentTypeLabel
import com.mangalume.reader.data.formatChapterNumber
import com.mangalume.reader.data.formatDate
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.sourceLabel
import com.mangalume.reader.data.stateLabel
import com.mangalume.reader.data.thumbCoverUrl
import com.mangalume.reader.ratings.averageSourcesPhrase
import com.mangalume.reader.ratings.formatAverageRating
import com.mangalume.reader.ratings.formatSourceRating
import com.mangalume.reader.ratings.hasAverageAcrossSources
import com.mangalume.reader.ratings.sourceRatingLabel
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.components.AverageRatingBadge
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.CoverImage
import com.mangalume.reader.ui.components.ErrorCard
import com.mangalume.reader.ui.components.LoadingShimmer
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.titleGenreChips
import com.mangalume.reader.titleShareText
import com.mangalume.reader.ui.components.RatingBadge
import com.mangalume.reader.ui.theme.Ml

@Composable
fun TitleScreen(vm: AppViewModel, title: TitleDto, fromTab: MainTab) {
    val state by vm.titleState.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val downloads by vm.downloadsState.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val categoryAssignments by vm.categoryAssignments.collectAsStateWithLifecycle()
    val adult by vm.adultEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val ui: TitleUiState = if (state.key == title.key) state else TitleUiState(key = title.key, title = title)
    val current = ui.title ?: title
    val chapters = ui.chapters
    val readKeys = ui.readChapterKeys
    val readCount = remember(chapters, readKeys) { chapters.count { it.key in readKeys } }
    val allRead = chapters.isNotEmpty() && readCount >= chapters.size
    // O(1) lookups inside the chapter rows (previously indexOfFirst / firstOrNull per row on every recomposition).
    val chapterIndexByKey = remember(chapters) {
        chapters.withIndex().associate { (index, chapter) -> chapter.key to index }
    }
    val downloadsByChapter = remember(downloads, title.key) {
        val map = HashMap<String, DownloadTask>()
        downloads.forEach { task ->
            if (task.titleKey == title.key && task.chapterKey !in map) map[task.chapterKey] = task
        }
        map
    }
    val inLibrary = library.any { it.key == title.key }
    val historyEntry = history.firstOrNull { it.title.key == title.key }
    val aliasIndex = remember(tags) { buildAliasIndex(tags) }
    // Genre chips: canonical labels, junk placeholders such as "Unknown"/"null"/"#" hidden. A chip is
    // clickable (opens Search filtered by that canonical tag) only when the tag resolves to a dictionary id
    // and it is not adult-only while 18+ is off; unknown/unresolved tags stay non-clickable.
    val resolvedGenres = remember(current.key, current.tags, aliasIndex, adult) {
        titleGenreChips(current, aliasIndex, adult)
    }
    var descExpanded by rememberSaveable(title.key) { mutableStateOf(false) }
    var newestFirst by rememberSaveable(title.key) { mutableStateOf(true) }
    // Reversed chapter order is cached instead of being rebuilt on every download-progress recomposition.
    val displayedChapters = remember(chapters, newestFirst) {
        if (newestFirst) chapters.reversed() else chapters
    }
    val listState = rememberLazyListState()
    // «Полки»: shelves assigned to this title, inline error for the last failed shelf action, and the
    // «Новая полка» dialog flag.
    val assignedShelfIds = remember(categoryAssignments, title.key) {
        categoryAssignments[title.key].orEmpty().toSet()
    }
    var shelfError by remember(title.key) { mutableStateOf<String?>(null) }
    var showNewShelfDialog by remember(title.key) { mutableStateOf(false) }

    LaunchedEffect(title.key) {
        if (vm.titleState.value.key != title.key) vm.loadTitle(title)
        // Shelves are needed for the «Полки» block even when the Library tab was never opened.
        if (vm.categories.value.isEmpty()) vm.loadCategories()
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp),
    ) {
        // ----------------------------------------------------------- Header
        item(key = "title_header") {
            // 360dp (was 400dp): the backdrop stays cinematic while actions and chapters sit higher.
            Box(Modifier.fillMaxWidth().heightIn(min = 360.dp)) {
                Box(Modifier.matchParentSize()) {
                    CoverImage(
                        url = current.bestCoverUrl(),
                        title = current.title,
                        modifier = Modifier.matchParentSize(),
                        shape = RectangleShape,
                        contentScale = ContentScale.Crop,
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color(0x77000000),
                                        0.30f to Color(0x22000000),
                                        0.58f to MaterialTheme.colorScheme.background.copy(alpha = 0.74f),
                                        0.86f to MaterialTheme.colorScheme.background,
                                        1.0f to MaterialTheme.colorScheme.background,
                                    )
                                )
                            )
                    )
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 120.dp)
                ) {
                    ChipFlow {
                        stateLabel(current.state)?.let { label ->
                            Pill(
                                text = label,
                                containerColor = Color(0xCC15131E),
                                contentColor = Color.White,
                                leadingIcon = null,
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                        contentTypeLabel(current.contentType)?.let { label ->
                            Pill(
                                text = label,
                                containerColor = Color(0xCC15131E),
                                contentColor = Color.White.copy(alpha = 0.9f),
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                        contentRatingLabel(current.contentRating)?.takeIf { current.contentRating.equals("ADULT", true) }?.let { label ->
                            Pill(
                                text = label,
                                containerColor = Ml.Rose.copy(alpha = 0.92f),
                                contentColor = Color.White,
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Pill(
                            text = current.sourceLabel(),
                            containerColor = Color(0xCC15131E),
                            contentColor = Ml.LavenderSoft,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = current.title,
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    val alt = current.altTitles
                        .filter { it.isNotBlank() && !it.equals(current.title, ignoreCase = true) }
                        .take(2)
                    alt.forEach { altTitle ->
                        Text(
                            text = altTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    val authors = current.authors.filter { it.isNotBlank() }
                    if (authors.isNotEmpty()) {
                        Text(
                            text = "Автор: ${authors.take(3).joinToString(", ")}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val aggregate = ui.ratingAggregate
                        if (aggregate != null && aggregate.hasAverageAcrossSources()) {
                            // Single header rating: the cross-source average replaces the own-source
                            // rating (this source stays visible in the RatingSummaryCard breakdown).
                            AverageRatingBadge(aggregate = aggregate, large = true, showCount = true)
                        } else {
                            RatingBadge(rating = current.rating, large = true)
                        }
                    }
                }
                CircleIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Назад",
                    onClick = vm::back,
                    containerColor = Color(0xB30B0A12),
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 14.dp, top = 10.dp),
                )
                // v0.9.0: share the title (public link → source link → source name).
                CircleIconButton(
                    icon = Icons.Rounded.Share,
                    contentDescription = "Поделиться",
                    onClick = { shareTitle(context, current) },
                    containerColor = Color(0xB30B0A12),
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 14.dp, top = 10.dp),
                )
            }
        }

        // ---------------------------------------------------------- Actions
        item(key = "title_actions") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val primaryLabel = when {
                        chapters.isEmpty() && ui.chaptersLoading -> "Загрузка…"
                        historyEntry != null -> "Продолжить"
                        else -> "Читать"
                    }
                    Button(
                        onClick = {
                            if (historyEntry != null && historyEntry.finished && chapters.isNotEmpty()) {
                                // A finished history entry must not trap the reader on the last chapter:
                                // continue with the first unread chapter (or the first chapter if all read).
                                val target = chapters.firstOrNull { it.key !in readKeys } ?: chapters.first()
                                vm.openTitleReader(current, chapters, historyEntry = null, chapterKey = target.key)
                            } else {
                                vm.openTitleReader(current, chapters, historyEntry)
                            }
                        },
                        enabled = chapters.isNotEmpty() && !ui.chaptersLoading,
                        // 1.1 : 1 (was 1.25 : 1) so the longer «В библиотеке» label never ellipsizes on narrow screens.
                        modifier = Modifier.weight(1.1f).height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        if (ui.chaptersLoading && chapters.isEmpty()) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(
                                imageVector = if (historyEntry != null) Icons.Rounded.PlayArrow else Icons.Rounded.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = primaryLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FilledTonalButton(
                        onClick = { vm.toggleLibrary(current) },
                        modifier = Modifier.weight(1f).height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (inLibrary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (inLibrary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Icon(
                            imageVector = if (inLibrary) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (inLibrary) "В библиотеке" else "В библиотеку",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OutlinedButton(
                    onClick = { vm.findAlternatives() },
                    enabled = !ui.alternativesLoading,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    if (ui.alternativesLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(Icons.Rounded.Public, contentDescription = null, modifier = Modifier.size(17.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (ui.alternativesLoading) "Ищу на других источниках…" else "Найти на других источниках",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // ---------------------------------------------------- Полки
                TitleShelvesBlock(
                    inLibrary = inLibrary,
                    categories = categories,
                    assignedIds = assignedShelfIds,
                    error = shelfError,
                    onToggle = { category ->
                        shelfError = null
                        // Auto-add to the library on the first shelf toggle: category.assign accepts any title
                        // key and library.add never touches shelf links, so both calls are order-independent.
                        if (!vm.library.value.any { it.key == title.key }) vm.addToLibrary(current, silent = true)
                        val currentIds = vm.categoryAssignments.value[title.key].orEmpty().toSet()
                        val nextIds = if (category.id in currentIds) currentIds - category.id else currentIds + category.id
                        vm.setTitleCategories(title.key, nextIds) { result ->
                            result.onFailure { shelfError = it.friendlyMessage() }
                        }
                    },
                    onNewShelf = {
                        shelfError = null
                        showNewShelfDialog = true
                    },
                )
            }
        }

        // ------------------------------------------ Average across sources
        val ratingAggregate = ui.ratingAggregate
        if (ratingAggregate != null && ratingAggregate.hasAverageAcrossSources()) {
            item(key = "title_ratings") {
                RatingSummaryCard(
                    aggregate = ratingAggregate,
                    currentSourceId = current.sourceId,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp),
                )
            }
        }

        // -------------------------------------------------- Other sources
        if (ui.alternativesLoading || ui.alternativesSearched || ui.alternatives.isNotEmpty()) {
            item(key = "title_alternatives") {
                AlternativesSection(
                    alternatives = ui.alternatives,
                    loading = ui.alternativesLoading,
                    migratingKey = ui.migratingKey,
                    onMigrate = { vm.migrateTitle(it) },
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 14.dp),
                )
            }
        }

        // -------------------------------------------------- Details error
        if (ui.detailsError != null) {
            item(key = "title_details_error") {
                ErrorCard(
                    message = ui.detailsError ?: "",
                    title = "Не удалось обновить данные тайтла",
                    onRetry = vm::retryTitle,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 12.dp),
                )
            }
        }

        // -------------------------------------------------------- Description
        val description = current.description?.trim().orEmpty()
        if (description.isNotEmpty()) {
            item(key = "title_description") {
                // «Читать далее» appears only when the 4-line clamp really hides text (the old
                // `length > 160` guess showed it for descriptions that already fit and hid it for
                // narrow screens where < 160 chars still overflowed).
                var descOverflowing by remember(title.key) { mutableStateOf(false) }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 16.dp)) {
                    Text("Описание", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (descExpanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout ->
                            if (!descExpanded) descOverflowing = layout.hasVisualOverflow
                        },
                        modifier = Modifier.animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
                    )
                    if (descExpanded || descOverflowing) {
                        TextButton(
                            onClick = { descExpanded = !descExpanded },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                        ) {
                            Text(if (descExpanded) "Свернуть" else "Читать далее")
                        }
                    }
                }
            }
        }

        // --------------------------------------------------------------- Tags
        item(key = "title_tags") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp)) {
                Text("Жанры и темы", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.height(8.dp))
                if (resolvedGenres.isEmpty()) {
                    Text(
                        text = "Жанры не указаны",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    ChipFlow {
                        resolvedGenres.forEach { genre ->
                            val tagId = genre.tagId
                            if (tagId != null) {
                                // Clickable genre: opens Search filtered to this canonical tag.
                                Pill(
                                    text = genre.label,
                                    modifier = Modifier.heightIn(min = 44.dp),
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                    textStyle = MaterialTheme.typography.labelMedium,
                                    onClick = { vm.searchByTag(tagId) },
                                )
                            } else {
                                // Unknown canonical id or adult-only tag while 18+ is off: disabled look, no action.
                                Pill(
                                    text = genre.label,
                                    modifier = Modifier.heightIn(min = 44.dp),
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textStyle = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ Similar
        if (ui.similar.isNotEmpty()) {
            item(key = "title_similar") {
                Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    Text(
                        text = "Похожее",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(items = ui.similar, key = { "similar_${it.key}" }) { item ->
                            SimilarTitleCard(title = item, onClick = { vm.openTitle(item, fromTab) })
                        }
                    }
                }
            }
        }

        // --------------------------------------------------- Chapters header
        item(key = "chapters_header") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 20.dp, bottom = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Главы", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                        Text(
                            text = when {
                                ui.chaptersLoading && chapters.isEmpty() -> "Загружаю список глав…"
                                chapters.isEmpty() -> "Глав пока нет"
                                else -> "Прочитано $readCount из ${chapters.size} · ${if (newestFirst) "сначала новые" else "сначала старые"}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (chapters.size > 1) {
                        TextButton(
                            onClick = { newestFirst = !newestFirst },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (newestFirst) "Сначала старые" else "Сначала новые", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (chapters.isNotEmpty()) {
                    TextButton(
                        onClick = { vm.markAllChaptersRead(current, chapters, read = !allRead) },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = if (allRead) Icons.Rounded.RadioButtonUnchecked else Icons.Rounded.DoneAll,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (allRead) "Снять отметки о прочтении" else "Отметить все прочитанными",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        if (ui.chaptersError != null && chapters.isEmpty()) {
            item(key = "chapters_error") {
                ErrorCard(
                    message = ui.chaptersError ?: "",
                    title = "Не удалось загрузить главы",
                    onRetry = vm::retryTitle,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp),
                )
            }
        } else if (ui.chaptersLoading && chapters.isEmpty()) {
            item(key = "chapters_shimmer") {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(5) {
                        LoadingShimmer(Modifier.fillMaxWidth().height(58.dp), RoundedCornerShape(18.dp))
                    }
                }
            }
        } else if (chapters.isEmpty() && ui.loadedOnce) {
            item(key = "chapters_empty") {
                Text(
                    text = "В этом тайтле пока нет глав.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }

        val displayed: List<ChapterDto> = displayedChapters
        items(
            count = displayed.size,
            key = { idx -> "chapter_${displayed[idx].key}" },
            contentType = { "chapter" },
        ) { idx ->
            val chapter = displayed[idx]
            val readingIndex = chapterIndexByKey[chapter.key] ?: 0
            val isCurrent = historyEntry?.chapter?.key == chapter.key
            val isRead = chapter.key in readKeys
            ChapterRow(
                chapter = chapter,
                position = readingIndex + 1,
                isCurrent = isCurrent,
                isRead = isRead,
                isHistoryFinished = isCurrent && historyEntry?.finished == true,
                task = downloadsByChapter[chapter.key],
                onClick = { vm.openTitleReader(current, chapters, historyEntry, chapter.key) },
                onDownload = { vm.enqueueDownload(current, chapter, readingIndex) },
                onCancelDownload = { vm.cancelDownload(it) },
                onRetryDownload = { vm.retryDownload(it) },
                onToggleRead = { vm.toggleChapterRead(current, chapter, !isRead) },
            )
        }
    }

    if (showNewShelfDialog) {
        NewShelfDialog(
            onDismiss = { showNewShelfDialog = false },
            onCreate = { name, onResult -> vm.createCategory(name, onResult) },
            onCreated = { created ->
                showNewShelfDialog = false
                shelfError = null
                if (!vm.library.value.any { it.key == title.key }) vm.addToLibrary(current, silent = true)
                // A freshly created shelf is auto-assigned to this title.
                val nextIds = vm.categoryAssignments.value[title.key].orEmpty().toSet() + created.id
                vm.setTitleCategories(title.key, nextIds) { result ->
                    result.onFailure { shelfError = it.friendlyMessage() }
                }
            },
        )
    }
}

/**
 * Compact «Полки» block on the title screen: one toggleable chip per shelf plus «Новая полка».
 * When the title is not in the library yet, the first assignment auto-adds it (see the caller),
 * and the header hints at that.
 */
@Composable
private fun TitleShelvesBlock(
    inLibrary: Boolean,
    categories: List<CategoryDto>,
    assignedIds: Set<String>,
    error: String?,
    onToggle: (CategoryDto) -> Unit,
    onNewShelf: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Bookmarks,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Полки",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (!inLibrary) {
                Text(
                    text = "· первый выбор добавит в библиотеку",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        ChipFlow {
            // 44dp chips: shelf toggles are primary actions on this screen and used to be only 30dp tall.
            categories.forEach { category ->
                val selected = category.id in assignedIds
                Pill(
                    text = category.name,
                    modifier = Modifier.heightIn(min = 44.dp),
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    borderColor = if (selected) null else MaterialTheme.colorScheme.outlineVariant,
                    leadingIcon = if (selected) Icons.Rounded.Check else null,
                    onClick = { onToggle(category) },
                    textStyle = MaterialTheme.typography.labelMedium,
                    isSelected = selected,
                )
            }
            Pill(
                text = "Новая полка",
                modifier = Modifier.heightIn(min = 44.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.primary,
                borderColor = MaterialTheme.colorScheme.outlineVariant,
                leadingIcon = Icons.Rounded.Add,
                onClick = onNewShelf,
                textStyle = MaterialTheme.typography.labelMedium,
            )
        }
        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Average rating across sources (v0.3.0)
// ---------------------------------------------------------------------------

/**
 * Detail-screen block «Средний рейтинг по источникам»: big average, phrase
 * «среднее по N источникам», score spread and a per-source breakdown with the
 * currently opened source highlighted. Only rendered when count >= 2.
 */
@Composable
private fun RatingSummaryCard(
    aggregate: RatingAggregateDto,
    currentSourceId: String,
    modifier: Modifier = Modifier,
) {
    val averageText = formatAverageRating(aggregate.average) ?: return
    val rows = aggregate.sources.filter { formatSourceRating(it.rating) != null }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = Ml.Amber,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Средний рейтинг по источникам",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = averageText,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = Ml.AmberSoft,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.padding(bottom = 3.dp)) {
                    Text(
                        text = averageSourcesPhrase(aggregate.count),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val min = formatSourceRating(aggregate.min)
                    val max = formatSourceRating(aggregate.max)
                    if (min != null && max != null && min != max) {
                        Text(
                            text = "оценки от $min до $max",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            )
            Spacer(Modifier.height(6.dp))
            rows.forEach { source ->
                val isCurrent = source.sourceId == currentSourceId
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sourceRatingLabel(source),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (isCurrent) {
                        Text(
                            text = "этот источник",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    Text(
                        text = formatSourceRating(source.rating).orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        color = Ml.AmberSoft,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Other sources (alternatives)
// ---------------------------------------------------------------------------

@Composable
private fun AlternativesSection(
    alternatives: List<TitleDto>,
    loading: Boolean,
    migratingKey: String?,
    onMigrate: (TitleDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Другие источники",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        when {
            loading && alternatives.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Ищу этот тайтл на других источниках…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            alternatives.isEmpty() && !loading -> Text(
                text = "Другие источники не найдены",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                alternatives.forEach { alt ->
                    AlternativeRow(
                        alt = alt,
                        migrating = migratingKey == alt.key,
                        enabled = migratingKey == null,
                        onMigrate = { onMigrate(alt) },
                    )
                }
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Продолжаю поиск…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlternativeRow(
    alt: TitleDto,
    migrating: Boolean,
    enabled: Boolean,
    onMigrate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
            CoverImage(
                url = alt.thumbCoverUrl(),
                title = alt.title,
                modifier = Modifier.width(56.dp).height(80.dp),
                shape = RoundedCornerShape(12.dp),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = alt.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = alt.sourceLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onMigrate,
                    enabled = enabled,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(44.dp),
                ) {
                    if (migrating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Переношу…", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    } else {
                        Text("Сделать основным", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Similar titles
// ---------------------------------------------------------------------------

@Composable
private fun SimilarTitleCard(title: TitleDto, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(112.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        CoverImage(
            url = title.bestCoverUrl(),
            title = title.title,
            modifier = Modifier.width(112.dp).height(160.dp),
            shape = RoundedCornerShape(18.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = title.title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = title.sourceLabel(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ---------------------------------------------------------------------------
// Chapter row
// ---------------------------------------------------------------------------

@Composable
private fun ChapterRow(
    chapter: ChapterDto,
    position: Int,
    isCurrent: Boolean,
    isRead: Boolean,
    isHistoryFinished: Boolean,
    task: DownloadTask?,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: (String) -> Unit,
    onRetryDownload: (String) -> Unit,
    onToggleRead: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp)
            .clip(shape)
            .background(if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (isRead) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = Ml.Mint, modifier = Modifier.size(18.dp))
                } else {
                    Text(
                        text = formatChapterNumber(chapter.number).ifBlank { position.toString() },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = chapterDisplayTitle(chapter),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = ArrayList<String>(3)
                if (!chapter.scanlator.isNullOrBlank()) meta.add(chapter.scanlator ?: "")
                if (chapter.volume > 0) meta.add("Том ${chapter.volume}")
                if (chapter.uploadDate > 0L) meta.add(formatDate(chapter.uploadDate))
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isCurrent) {
                    Text(
                        text = if (isHistoryFinished) "Последняя прочитанная · дочитана" else "Последняя прочитанная",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            when {
                task != null && task.status == DownloadStatus.DONE -> {
                    Icon(
                        imageVector = Icons.Rounded.DownloadDone,
                        contentDescription = "Глава скачана",
                        tint = Ml.Mint,
                        modifier = Modifier.padding(11.dp).size(22.dp),
                    )
                }
                task != null && task.status.isActive -> {
                    Box(
                        modifier = Modifier.size(48.dp).clip(CircleShape).clickable { onCancelDownload(task.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            progress = { task.progress },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        )
                    }
                }
                task != null && task.status == DownloadStatus.ERROR -> {
                    Box(
                        modifier = Modifier.size(48.dp).clip(CircleShape).clickable { onRetryDownload(task.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = "Ошибка загрузки — повторить",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                else -> {
                    Box(
                        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onDownload),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "Скачать главу",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onToggleRead),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isRead) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = if (isRead) "Отметить непрочитанной" else "Отметить прочитанной",
                    tint = if (isRead) Ml.Mint else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/**
 * Opens the system share sheet with [titleShareText] (`"<title> — <publicUrl | url | sourceName>"`).
 * Never throws: a missing share target or non-Activity context is swallowed and the user stays on the screen.
 */
private fun shareTitle(context: Context, title: TitleDto) {
    val text = titleShareText(title)
    if (text.isBlank()) return
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, "Поделиться тайтлом")
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
}
