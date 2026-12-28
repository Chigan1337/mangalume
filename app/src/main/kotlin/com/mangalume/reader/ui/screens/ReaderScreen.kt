package com.mangalume.reader.ui.screens

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mangalume.reader.AppViewModel
import com.mangalume.reader.PageState
import com.mangalume.reader.ReaderController
import com.mangalume.reader.ReaderMode
import com.mangalume.reader.ReaderUiState
import com.mangalume.reader.ReadingDirection
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.formatChapterNumber
import com.mangalume.reader.data.formatDate
import com.mangalume.reader.data.pluralChapters
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.LocalAppImageLoader
import com.mangalume.reader.ui.theme.Ml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ReaderScreen(vm: AppViewModel, activity: ComponentActivity) {
    val state by vm.readerState.collectAsStateWithLifecycle()
    val controller = vm.reader
    val scope = rememberCoroutineScope()

    // Keep the screen on while reading. System bars are hidden only together with the chrome
    // (never on first entry), so Android's one-time full-screen tutorial never covers the page.
    DisposableEffect(Unit) {
        val window = activity.window
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(state.toolbarVisible) {
        val window = activity.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (state.toolbarVisible) {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { }
    }

    // Chapter sheet takes precedence over closing the reader.
    BackHandler(enabled = state.chapterListVisible) { controller.toggleChapterList() }
    BackHandler(enabled = !state.chapterListVisible) { vm.closeReader() }

    Box(Modifier.fillMaxSize().background(Ml.ReaderBlack)) {
        val chapterKey = state.chapter?.key
        when {
            state.pagesLoading -> ReaderStatusView(
                title = state.title?.title,
                subtitle = state.chapter?.let { chapterDisplayTitle(it) } ?: "Загрузка главы…",
                loading = true,
                onBack = { vm.closeReader() },
                onRetry = null,
            )
            state.chapterError != null -> ReaderStatusView(
                title = state.title?.title,
                subtitle = state.chapterError ?: "Ошибка",
                loading = false,
                onBack = { vm.closeReader() },
                onRetry = { controller.retry() },
            )
            state.pages.isNotEmpty() && chapterKey != null -> {
                key(chapterKey, state.mode, state.viewEpoch) {
                    ReaderStage(
                        state = state,
                        controller = controller,
                        scope = scope,
                        onExit = { vm.closeReader() },
                    )
                }
            }
            else -> ReaderStatusView(
                title = state.title?.title,
                subtitle = "Нет страниц для отображения",
                loading = false,
                onBack = { vm.closeReader() },
                onRetry = { controller.retry() },
            )
        }

        if (state.chapterListVisible) {
            ChapterListOverlay(
                state = state,
                onDismiss = { controller.toggleChapterList() },
                onSelect = { controller.jumpToChapter(it) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReaderStage(
    state: ReaderUiState,
    controller: ReaderController,
    scope: CoroutineScope,
    onExit: () -> Unit,
) {
    val pages = state.pages
    val lastIndex = pages.lastIndex
    val startPage = state.currentPage.coerceIn(0, lastIndex.coerceAtLeast(0))
    val isWebtoon = state.mode == ReaderMode.WEBTOON
    val pagerState: PagerState? = if (!isWebtoon) {
        rememberPagerState(initialPage = startPage, pageCount = { pages.size })
    } else {
        null
    }
    val listState: LazyListState? = if (isWebtoon) {
        rememberLazyListState(initialFirstVisibleItemIndex = startPage)
    } else {
        null
    }

    // Report the page under the reader's focus to the controller (progress + URL prefetch window).
    LaunchedEffect(pagerState, listState) {
        if (pagerState != null) {
            snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { controller.onPageChanged(it) }
        } else if (listState != null) {
            snapshotFlow { listState.firstVisibleItemIndex }.distinctUntilChanged().collect {
                controller.onPageChanged(it.coerceIn(0, lastIndex.coerceAtLeast(0)))
            }
        }
    }

    val currentPage = state.currentPage.coerceIn(0, lastIndex.coerceAtLeast(0))
    val atEnd = currentPage >= lastIndex
    var modeMenuOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Ml.ReaderBlack)) {
        // Pages with tap zones: left / right thirds turn pages (mirrored for RTL), center toggles chrome.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state.mode, state.direction, pages.size) {
                    detectTapGestures { offset ->
                        val width = size.width.toFloat()
                        val x = offset.x
                        if (pagerState != null) {
                            when {
                                x < width / 3f -> {
                                    val target = if (state.direction == ReadingDirection.RTL) pagerState.currentPage + 1 else pagerState.currentPage - 1
                                    if (target in pages.indices) scope.launch { pagerState.animateScrollToPage(target) }
                                }
                                x > width * 2f / 3f -> {
                                    val target = if (state.direction == ReadingDirection.RTL) pagerState.currentPage - 1 else pagerState.currentPage + 1
                                    if (target in pages.indices) scope.launch { pagerState.animateScrollToPage(target) }
                                }
                                else -> controller.toggleChrome()
                            }
                        } else {
                            controller.toggleChrome()
                        }
                    }
                }
        ) {
            when {
                pagerState != null && state.mode == ReaderMode.PAGED -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        reverseLayout = state.direction == ReadingDirection.RTL,
                        beyondViewportPageCount = 1,
                        key = { it },
                    ) { page ->
                        PagedViewerPage(
                            view = pages.getOrNull(page) ?: PageState.Loading,
                            pageNumber = page + 1,
                            onRetry = { controller.retryPage(page) },
                        )
                    }
                }
                pagerState != null -> {
                    VerticalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        beyondViewportPageCount = 1,
                        key = { it },
                    ) { page ->
                        PagedViewerPage(
                            view = pages.getOrNull(page) ?: PageState.Loading,
                            pageNumber = page + 1,
                            onRetry = { controller.retryPage(page) },
                        )
                    }
                }
                listState != null -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 64.dp),
                    ) {
                        items(count = pages.size, key = { it }) { index ->
                            WebtoonPage(
                                view = pages.getOrNull(index) ?: PageState.Loading,
                                pageNumber = index + 1,
                                onRetry = { controller.retryPage(index) },
                            )
                        }
                        item(key = "webtoon_end") {
                            WebtoonEndCard(
                                hasNext = state.hasNextChapter,
                                onNext = { controller.nextChapter() },
                                onExit = onExit,
                            )
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ Top chrome
        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { -it },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            ReaderTopBar(
                state = state,
                onBack = onExit,
                modeMenuOpen = modeMenuOpen,
                onModeMenuChange = { modeMenuOpen = it },
                onSelectMode = { mode, dir ->
                    modeMenuOpen = false
                    controller.setReadingMode(mode, dir)
                },
                onOpenChapters = {
                    modeMenuOpen = false
                    controller.toggleChapterList()
                },
            )
        }

        // --------------------------------------------------------- Bottom chrome
        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ReaderBottomBar(
                state = state,
                pageCount = pages.size,
                onScrub = { target ->
                    scope.launch {
                        if (pagerState != null) pagerState.scrollToPage(target) else listState?.scrollToItem(target)
                    }
                },
                onPrev = { controller.prevChapter() },
                onNext = { controller.nextChapter() },
            )
        }

        // ------------------------------------------- End-of-chapter pill (paged)
        if (!isWebtoon) {
            AnimatedVisibility(
                visible = atEnd,
                enter = fadeIn(tween(200)) + slideInVertically(tween(240)) { it },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = if (state.toolbarVisible) 136.dp else 24.dp),
            ) {
                EndOfChapterPill(
                    hasNext = state.hasNextChapter,
                    onNext = { controller.nextChapter() },
                    onExit = onExit,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Chrome
// ---------------------------------------------------------------------------

@Composable
private fun ReaderTopBar(
    state: ReaderUiState,
    onBack: () -> Unit,
    modeMenuOpen: Boolean,
    onModeMenuChange: (Boolean) -> Unit,
    onSelectMode: (ReaderMode, ReadingDirection?) -> Unit,
    onOpenChapters: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Swallow taps on the chrome background so they don't fall through to the page tap zones.
            .pointerInput(Unit) { detectTapGestures { } }
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.Black.copy(alpha = 0.94f),
                        Color.Black.copy(alpha = 0.62f),
                        Color.Transparent,
                    )
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Назад",
                onClick = onBack,
                containerColor = Color.White.copy(alpha = 0.12f),
                tint = Color.White,
                size = 42.dp,
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    text = state.title?.title ?: "",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = state.chapter?.let { chapterDisplayTitle(it) } ?: "",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.66f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CircleIconButton(
                icon = Icons.Rounded.MenuBook,
                contentDescription = "Список глав",
                onClick = onOpenChapters,
                containerColor = Color.White.copy(alpha = 0.12f),
                tint = Color.White,
                size = 42.dp,
            )
            Spacer(Modifier.width(4.dp))
            Box {
                CircleIconButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "Режим чтения",
                    onClick = { onModeMenuChange(true) },
                    containerColor = Color.White.copy(alpha = 0.12f),
                    tint = Color.White,
                    size = 42.dp,
                )
                DropdownMenu(
                    expanded = modeMenuOpen,
                    onDismissRequest = { onModeMenuChange(false) },
                ) {
                    val paged = state.mode == ReaderMode.PAGED
                    ModeMenuItem(
                        title = "Страницы →",
                        subtitle = "Слева направо",
                        selected = paged && state.direction == ReadingDirection.LTR,
                        onClick = { onSelectMode(ReaderMode.PAGED, ReadingDirection.LTR) },
                    )
                    ModeMenuItem(
                        title = "Страницы ←",
                        subtitle = "Справа налево (манга)",
                        selected = paged && state.direction == ReadingDirection.RTL,
                        onClick = { onSelectMode(ReaderMode.PAGED, ReadingDirection.RTL) },
                    )
                    ModeMenuItem(
                        title = "Вертикально",
                        subtitle = "По одной странице",
                        selected = state.mode == ReaderMode.VERTICAL,
                        onClick = { onSelectMode(ReaderMode.VERTICAL, null) },
                    )
                    ModeMenuItem(
                        title = "Вебтун",
                        subtitle = "Непрерывная лента",
                        selected = state.mode == ReaderMode.WEBTOON,
                        onClick = { onSelectMode(ReaderMode.WEBTOON, null) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Список глав") },
                        onClick = onOpenChapters,
                        leadingIcon = { Icon(Icons.Rounded.MenuBook, contentDescription = null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeMenuItem(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val trailing: (@Composable () -> Unit)? = if (selected) {
        { Icon(Icons.Rounded.Check, contentDescription = "Выбрано", tint = MaterialTheme.colorScheme.primary) }
    } else {
        null
    }
    DropdownMenuItem(
        text = {
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        onClick = onClick,
        trailingIcon = trailing,
    )
}

@Composable
private fun ReaderBottomBar(
    state: ReaderUiState,
    pageCount: Int,
    onScrub: (Int) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val current = state.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    var sliderPos by remember(state.chapter?.key) { mutableStateOf(current.toFloat()) }
    LaunchedEffect(current, pageCount) { sliderPos = current.toFloat() }
    val maxValue = (pageCount - 1).coerceAtLeast(1).toFloat()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) { detectTapGestures { } }
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.82f),
                        Color.Black.copy(alpha = 0.96f),
                    )
                )
            )
            .navigationBarsPadding()
            .padding(horizontal = 14.dp)
            .padding(top = 22.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = state.chapter?.let { chapterDisplayTitle(it) } ?: "",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "${current + 1} / $pageCount",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Slider(
            value = sliderPos.coerceIn(0f, maxValue),
            onValueChange = { sliderPos = it },
            onValueChangeFinished = {
                onScrub(sliderPos.roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0)))
            },
            valueRange = 0f..maxValue,
            enabled = pageCount > 1,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = Color.White.copy(alpha = 0.22f),
            ),
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onPrev,
                enabled = state.hasPrevChapter,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = Color.White,
                    disabledContentColor = Color.White.copy(alpha = 0.3f),
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Предыдущая", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onNext,
                enabled = state.hasNextChapter,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = Color.White,
                    disabledContentColor = Color.White.copy(alpha = 0.3f),
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Text("Следующая", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                Spacer(Modifier.width(4.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun EndOfChapterPill(hasNext: Boolean, onNext: () -> Unit, onExit: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Конец главы",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.75f),
            )
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = if (hasNext) onNext else onExit)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (hasNext) "Следующая глава" else "К списку глав",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (hasNext) Icons.AutoMirrored.Rounded.ArrowForward else Icons.Rounded.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun WebtoonEndCard(hasNext: Boolean, onNext: () -> Unit, onExit: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Конец главы", style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (hasNext) "Можно переходить к следующей главе" else "Это была последняя глава в списке",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.6f),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        if (hasNext) {
            Button(
                onClick = onNext,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
            ) {
                Text("Следующая глава", fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(6.dp))
        }
        TextButton(onClick = onExit) {
            Text(if (hasNext) "К списку глав" else "Закрыть читалку", color = Color.White.copy(alpha = 0.8f))
        }
    }
}

// ---------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------

@Composable
private fun PagedViewerPage(view: PageState, pageNumber: Int, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().background(Ml.ReaderBlack),
        contentAlignment = Alignment.Center,
    ) {
        when (view) {
            PageState.Loading -> CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(34.dp),
            )
            is PageState.Error -> PageErrorView(
                message = view.message,
                pageNumber = pageNumber,
                onRetry = onRetry,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            )
            is PageState.Ready -> PagedReaderImage(
                view = view,
                onRetry = onRetry,
            )
        }
    }
}

/**
 * Paged image with aspect-aware fitting: regular pages are fitted to the screen, while very tall
 * strips (common in webtoons published as "manga") switch to fit-width and scroll vertically
 * instead of shrinking into an unreadable thumbnail.
 */
@Composable
private fun PagedReaderImage(
    view: PageState.Ready,
    onRetry: () -> Unit,
) {
    val context = LocalPlatformContext.current
    val loader = LocalAppImageLoader.current
    var failed by remember(view) { mutableStateOf(false) }
    var ratio by remember(view) { mutableStateOf<Float?>(null) }
    val model: Any? = remember(view) {
        val url = view.url
        val file = view.file
        when {
            !url.isNullOrBlank() -> ImageRequest.Builder(context).data(url).crossfade(true).build()
            file != null -> Uri.fromFile(file)
            else -> null
        }
    }
    val tall = ratio?.let { it > 0f && it < 0.62f } == true
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize().background(Ml.ReaderBlack), contentAlignment = Alignment.Center) {
        when {
            model == null -> Text(
                text = "Нет изображения",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.6f),
            )
            failed -> PageErrorView(
                message = "Не удалось загрузить изображение",
                pageNumber = null,
                onRetry = {
                    failed = false
                    onRetry()
                },
                modifier = Modifier.fillMaxWidth().padding(24.dp),
            )
            tall -> Box(
                modifier = Modifier.fillMaxSize().verticalScroll(scroll),
                contentAlignment = Alignment.TopCenter,
            ) {
                AsyncImage(
                    model = model,
                    contentDescription = "Страница",
                    imageLoader = loader,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.5f),
                    onError = { failed = true },
                )
            }
            else -> AsyncImage(
                model = model,
                contentDescription = "Страница",
                imageLoader = loader,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { success ->
                    val size = success.painter.intrinsicSize
                    if (size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f) {
                        ratio = size.width / size.height
                    }
                },
                onError = { failed = true },
            )
        }
    }
}

@Composable
private fun WebtoonPage(view: PageState, pageNumber: Int, onRetry: () -> Unit) {
    when (view) {
        PageState.Loading -> Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(0.68f).background(Color(0xFF0B0A12)),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(30.dp),
            )
        }
        is PageState.Error -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 220.dp)
                .background(Color(0xFF0B0A12))
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            PageErrorView(
                message = view.message,
                pageNumber = pageNumber,
                onRetry = onRetry,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is PageState.Ready -> ReaderImage(
            view = view,
            contentScale = ContentScale.FillWidth,
            webtoon = true,
            onRetry = onRetry,
        )
    }
}

@Composable
private fun ReaderImage(
    view: PageState.Ready,
    contentScale: ContentScale,
    webtoon: Boolean,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
) {
    val context = LocalPlatformContext.current
    val loader = LocalAppImageLoader.current
    var failed by remember(view) { mutableStateOf(false) }
    var ratio by remember(view) { mutableStateOf<Float?>(null) }
    val model: Any? = remember(view) {
        val url = view.url
        val file = view.file
        when {
            !url.isNullOrBlank() -> ImageRequest.Builder(context).data(url).crossfade(true).build()
            file != null -> Uri.fromFile(file)
            else -> null
        }
    }
    val boxModifier = if (webtoon) {
        Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.68f)
    } else {
        modifier
    }
    val imageModifier = if (webtoon) {
        Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.68f)
    } else {
        Modifier.fillMaxSize()
    }

    Box(
        modifier = boxModifier.background(if (webtoon) Color(0xFF0B0A12) else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        when {
            model == null -> Text(
                text = "Нет изображения",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.6f),
            )
            failed -> PageErrorView(
                message = "Не удалось загрузить изображение",
                pageNumber = null,
                onRetry = {
                    failed = false
                    onRetry()
                },
                modifier = Modifier.fillMaxWidth().padding(24.dp),
            )
            else -> AsyncImage(
                model = model,
                contentDescription = "Страница",
                imageLoader = loader,
                contentScale = contentScale,
                modifier = imageModifier,
                onSuccess = { success ->
                    if (webtoon) {
                        val size = success.painter.intrinsicSize
                        if (size.width.isFinite() && size.height.isFinite() && size.width > 0f && size.height > 0f) {
                            ratio = size.width / size.height
                        }
                    }
                },
                onError = { failed = true },
            )
        }
    }
}

@Composable
private fun PageErrorView(
    message: String,
    pageNumber: Int?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (pageNumber != null) "Не удалось открыть страницу $pageNumber" else "Не удалось загрузить изображение",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onRetry,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Повторить")
            }
        }
    }
}

@Composable
private fun ReaderStatusView(
    title: String?,
    subtitle: String,
    loading: Boolean,
    onBack: () -> Unit,
    onRetry: (() -> Unit)?,
) {
    Box(Modifier.fillMaxSize().background(Ml.ReaderBlack)) {
        CircleIconButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Назад",
            onClick = onBack,
            containerColor = Color.White.copy(alpha = 0.12f),
            tint = Color.White,
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
            }
            if (loading) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.65f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.82f),
                    textAlign = TextAlign.Center,
                )
                if (onRetry != null) {
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Повторить")
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Chapter list overlay
// ---------------------------------------------------------------------------

@Composable
private fun ChapterListOverlay(
    state: ReaderUiState,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val chapters = state.chapters
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (state.chapterIndex - 2).coerceAtLeast(0))
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(onClick = onDismiss)
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.74f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Главы", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = "${chapters.size} ${pluralChapters(chapters.size)} · нажмите, чтобы перейти",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    CircleIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Закрыть",
                        onClick = onDismiss,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tint = MaterialTheme.colorScheme.onSurface,
                        size = 40.dp,
                    )
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    items(count = chapters.size, key = { idx -> "cl_${chapters[idx].key}" }) { idx ->
                        val ch = chapters[idx]
                        val current = idx == state.chapterIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (current) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent)
                                .clickable { onSelect(idx) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (current) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (current) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(17.dp),
                                    )
                                } else {
                                    Text(
                                        text = formatChapterNumber(ch.number).ifBlank { (idx + 1).toString() },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(
                                    text = chapterDisplayTitle(ch),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = ArrayList<String>(2)
                                if (!ch.scanlator.isNullOrBlank()) meta.add(ch.scanlator ?: "")
                                if (ch.uploadDate > 0L) meta.add(formatDate(ch.uploadDate))
                                if (meta.isNotEmpty()) {
                                    Text(
                                        text = meta.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (current) {
                                Text("Читаете", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
