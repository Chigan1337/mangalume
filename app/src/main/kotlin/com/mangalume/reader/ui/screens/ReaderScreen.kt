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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import com.mangalume.reader.ReaderTapZone
import com.mangalume.reader.ReaderUiState
import com.mangalume.reader.ReadingDirection
import com.mangalume.reader.ReadingLayout
import com.mangalume.reader.data.ReaderColorMode
import com.mangalume.reader.data.ReaderPrefKeys
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.colorFilterFor
import com.mangalume.reader.data.formatChapterNumber
import com.mangalume.reader.data.formatDate
import com.mangalume.reader.data.pluralChapters
import com.mangalume.reader.readerPageGapDp
import com.mangalume.reader.readerScrollDistancePx
import com.mangalume.reader.readerTapZone
import com.mangalume.reader.readerUsesContinuousScroll
import com.mangalume.reader.ui.components.ChipFlow
import com.mangalume.reader.ui.components.CircleIconButton
import com.mangalume.reader.ui.components.LocalAppImageLoader
import com.mangalume.reader.ui.components.NoOverscroll
import com.mangalume.reader.ui.components.Pill
import com.mangalume.reader.ui.theme.Ml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ReaderScreen(vm: AppViewModel, activity: ComponentActivity) {
    val state by vm.readerState.collectAsStateWithLifecycle()
    val controller = vm.reader
    val scope = rememberCoroutineScope()

    // Preferences may have been changed in Settings since the last reader session.
    LaunchedEffect(Unit) { controller.syncPrefs() }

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
    // PAGED snaps one page per screen in a pager; VERTICAL and WEBTOON share the continuous strip.
    val isContinuous = readerUsesContinuousScroll(state.mode)
    val pagerState: PagerState? = if (!isContinuous) {
        rememberPagerState(initialPage = startPage, pageCount = { pages.size })
    } else {
        null
    }
    // ReaderStage lives inside key(chapterKey, mode, viewEpoch) in ReaderScreen, so every chapter or
    // mode change recreates the list anchored at startPage (the saved/last visible page).
    val listState: LazyListState? = if (isContinuous) {
        rememberLazyListState(initialFirstVisibleItemIndex = startPage)
    } else {
        null
    }

    // Shared zoom for the current page: 1x..4x, offsets clamped to the scaled bounds.
    val zoom = remember { ZoomState() }
    val pageColorFilter = remember(state.colorMode) { colorFilterFor(state.colorMode) }
    var sheetOpen by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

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
    // Reset zoom whenever the visible page changes (page turn, chapter or mode change).
    LaunchedEffect(currentPage, state.viewEpoch) { zoom.reset() }

    // Auto-hide chrome: 3 seconds without interaction while reading; suspended under sheets/overlays.
    val autoHide = state.shouldAutoHideChrome
    LaunchedEffect(state.toolbarVisible, state.currentPage, state.viewEpoch, autoHide, sheetOpen, state.chapterListVisible) {
        if (state.toolbarVisible && autoHide && !sheetOpen && !state.chapterListVisible) {
            delay(3000L)
            controller.hideChrome()
        }
    }

    // Hardware keys need window focus on the reader root; re-request it after overlays close.
    LaunchedEffect(state.viewEpoch, state.mode, sheetOpen, state.chapterListVisible) {
        if (!sheetOpen && !state.chapterListVisible) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    fun handleVolumeKey(event: KeyEvent): Boolean {
        if (!state.volumeKeys) return false
        val code = event.key
        if (code != Key.VolumeDown && code != Key.VolumeUp) return false
        if (event.type == KeyEventType.KeyUp) return true
        if (event.type != KeyEventType.KeyDown) return false
        if (event.nativeKeyEvent.repeatCount > 0) return true
        if (pages.isEmpty()) return true
        val forward = code == Key.VolumeDown
        if (pagerState != null) {
            val current = pagerState.currentPage.coerceIn(0, pages.lastIndex)
            val target = (current + if (forward) 1 else -1).coerceIn(0, pages.lastIndex)
            if (target != current) {
                scope.launch { pagerState.animateScrollToPage(target) }
            }
        } else if (listState != null) {
            val distance = readerScrollDistancePx(listState.layoutInfo.viewportSize.height, forward)
            scope.launch {
                listState.animateScrollBy(distance)
            }
        }
        return true
    }

    val atEnd = currentPage >= lastIndex

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Ml.ReaderBlack)
            .focusRequester(focusRequester)
            .onPreviewKeyEvent { event -> handleVolumeKey(event) }
            .focusable()
    ) {
        // Tap zones: left / right thirds move one step (turn a page in PAGED, mirrored for RTL; glide
        // ~85% of the viewport up/down in the continuous strip), center toggles chrome. Side zones are
        // disabled while zoomed. Double tap toggles 1x <-> 2.5x zoom around the screen center.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state.mode, state.direction, pages.size, state.viewEpoch) {
                    detectTapGestures(
                        onDoubleTap = { zoom.toggle() },
                        onTap = { offset ->
                            val zone = readerTapZone(offset.x, size.width.toFloat())
                            if (pagerState != null) {
                                if (zoom.scale > 1.5f) {
                                    // Zoomed in: page-turn zones are disabled, only the middle toggles chrome.
                                    if (zone == ReaderTapZone.CENTER) controller.toggleChrome()
                                } else {
                                    when (zone) {
                                        ReaderTapZone.LEFT -> {
                                            val target = if (state.direction == ReadingDirection.RTL) pagerState.currentPage + 1 else pagerState.currentPage - 1
                                            if (target in pages.indices) scope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                        ReaderTapZone.RIGHT -> {
                                            val target = if (state.direction == ReadingDirection.RTL) pagerState.currentPage - 1 else pagerState.currentPage + 1
                                            if (target in pages.indices) scope.launch { pagerState.animateScrollToPage(target) }
                                        }
                                        ReaderTapZone.CENTER -> controller.toggleChrome()
                                    }
                                }
                            } else if (listState != null) {
                                when {
                                    zone == ReaderTapZone.CENTER -> controller.toggleChrome()
                                    // Zoomed: pan owns the drags, side zones stay inert.
                                    zoom.zoomed -> Unit
                                    else -> {
                                        val forward = zone == ReaderTapZone.RIGHT
                                        val distance = readerScrollDistancePx(listState.layoutInfo.viewportSize.height, forward)
                                        scope.launch { listState.animateScrollBy(distance) }
                                    }
                                }
                            } else {
                                controller.toggleChrome()
                            }
                        },
                    )
                }
        ) {
            when {
                pagerState != null -> {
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
                            zoom = zoom,
                            colorFilter = pageColorFilter,
                        )
                    }
                }
                listState != null -> {
                    // Continuous strip (VERTICAL and WEBTOON): pages stack in one LazyColumn and the
                    // reader drags/flings freely, stopping anywhere between pages. VERTICAL inserts a
                    // subtle separator between pages; WEBTOON stays full-bleed with no gaps.
                    // Zoom applies to the visible viewport (so content stays centered on what the
                    // reader sees). Gesture scrolling pauses while zoomed; pan moves the zoomed page.
                    val continuousZoomed = zoom.zoomed
                    val pageGap = readerPageGapDp(state.mode).dp
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zoomGestures(zoom)
                            .graphicsLayer {
                                scaleX = zoom.scale
                                scaleY = zoom.scale
                                translationX = zoom.offset.x
                                translationY = zoom.offset.y
                            }
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 64.dp),
                            userScrollEnabled = !continuousZoomed,
                        ) {
                            items(count = pages.size, key = { it }) { index ->
                                ContinuousStripItem(
                                    view = pages.getOrNull(index) ?: PageState.Loading,
                                    pageNumber = index + 1,
                                    onRetry = { controller.retryPage(index) },
                                    colorFilter = pageColorFilter,
                                    separatorBelow = if (index < pages.lastIndex) pageGap else 0.dp,
                                )
                            }
                            item(key = "continuous_end") {
                                ContinuousEndCard(
                                    hasNext = state.hasNextChapter,
                                    onNext = { controller.nextChapter() },
                                    onExit = onExit,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Brightness overlay: dims the page layer only, below the chrome and without intercepting touches.
        val dimAlpha = ((1f - state.brightness) * 0.70f).coerceIn(0f, 0.70f)
        if (dimAlpha > 0.001f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimAlpha)))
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
                onOpenChapters = { controller.toggleChapterList() },
                onOpenSettings = { sheetOpen = true },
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

        // ------------------------------- End-of-chapter pill (paged only; continuous modes end with the in-list card)
        if (!isContinuous) {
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

    if (sheetOpen) {
        ReaderSettingsSheet(
            state = state,
            controller = controller,
            onDismiss = { sheetOpen = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Chrome
// ---------------------------------------------------------------------------

@Composable
private fun ReaderTopBar(
    state: ReaderUiState,
    onBack: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenSettings: () -> Unit,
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
            CircleIconButton(
                icon = Icons.Rounded.Tune,
                contentDescription = "Настройки чтения",
                onClick = onOpenSettings,
                containerColor = Color.White.copy(alpha = 0.12f),
                tint = Color.White,
                size = 42.dp,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Reader settings sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderSettingsSheet(
    state: ReaderUiState,
    controller: ReaderController,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismissSheet: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            if (!sheetState.isVisible) onDismiss()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // Sliders and long content: sheet drag gestures are off so dragging the brightness slider or
        // scrolling to the edge cannot wobble/dismiss the sheet; X, scrim tap and Back still close it.
        sheetGesturesEnabled = false,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        NoOverscroll {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Настройки чтения",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = dismissSheet,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Закрыть",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))

                // Brightness
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Яркость",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${(state.brightness * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Slider(
                    value = state.brightness.coerceIn(ReaderPrefKeys.BRIGHTNESS_MIN, 1f),
                    onValueChange = { controller.setBrightness(it) },
                    valueRange = ReaderPrefKeys.BRIGHTNESS_MIN..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Цвет страниц",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                ChipFlow {
                    ReaderColorMode.entries.forEach { mode ->
                        ReaderChoiceChip(
                            label = mode.label,
                            selected = state.colorMode == mode,
                            onClick = { controller.setColorMode(mode) },
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Для этого тайтла",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val activeLayout = ReadingLayout.of(state.mode, state.direction)
                Text(
                    text = if (state.usingDefaultLayout) {
                        "Сейчас как в настройках: «${activeLayout.title}». Выберите вариант ниже, чтобы переопределить только для этого тайтла."
                    } else {
                        "Свой режим только для этого тайтла. «Как в настройках» вернёт общий выбор из «Настройки → Чтение»."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(8.dp))
                ChipFlow {
                    ReaderChoiceChip(
                        label = "Как в настройках",
                        selected = state.usingDefaultLayout,
                        onClick = { controller.clearReadingModeOverride() },
                    )
                    ReaderChoiceChip(
                        label = "Свайп влево",
                        selected = !state.usingDefaultLayout && activeLayout == ReadingLayout.PAGED_LTR,
                        onClick = { controller.setReadingMode(ReaderMode.PAGED, ReadingDirection.LTR) },
                    )
                    ReaderChoiceChip(
                        label = "Свайп вправо (манга)",
                        selected = !state.usingDefaultLayout && activeLayout == ReadingLayout.PAGED_RTL,
                        onClick = { controller.setReadingMode(ReaderMode.PAGED, ReadingDirection.RTL) },
                    )
                    ReaderChoiceChip(
                        label = "Вертикально",
                        selected = !state.usingDefaultLayout && activeLayout == ReadingLayout.VERTICAL,
                        onClick = { controller.setReadingMode(ReaderMode.VERTICAL, null) },
                    )
                    ReaderChoiceChip(
                        label = "Вебтун",
                        selected = !state.usingDefaultLayout && activeLayout == ReadingLayout.WEBTOON,
                        onClick = { controller.setReadingMode(ReaderMode.WEBTOON, null) },
                    )
                }

                Spacer(Modifier.height(14.dp))
                ReaderSwitchRow(
                    title = "Кнопки громкости",
                    subtitle = "Громкость вниз — следующая страница, вверх — предыдущая",
                    checked = state.volumeKeys,
                    onCheckedChange = { controller.setVolumeKeys(it) },
                )
                ReaderSwitchRow(
                    title = "Автоскрытие интерфейса",
                    subtitle = "Скрывать панели через 3 секунды и при перелистывании",
                    checked = state.autoHideChrome && !state.keepChrome,
                    onCheckedChange = { enabled ->
                        controller.setAutoHideChrome(enabled)
                        if (enabled) controller.setKeepChrome(false)
                    },
                )
                ReaderSwitchRow(
                    title = "Не скрывать интерфейс",
                    subtitle = "Оставлять панели на экране во время чтения",
                    checked = state.keepChrome,
                    onCheckedChange = { controller.setKeepChrome(it) },
                )
            }
        }
    }
}

@Composable
private fun ReaderChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Pill(
        text = label,
        onClick = onClick,
        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        borderColor = if (selected) MaterialTheme.colorScheme.primary else null,
        textStyle = MaterialTheme.typography.labelMedium,
        isSelected = selected,
    )
}

@Composable
private fun ReaderSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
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
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = if (hasNext) onNext else onExit)
                    .padding(horizontal = 16.dp),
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

/** End-of-chapter card shown at the bottom of the continuous strip (VERTICAL and WEBTOON). */
@Composable
private fun ContinuousEndCard(hasNext: Boolean, onNext: () -> Unit, onExit: () -> Unit) {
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
// Zoom
// ---------------------------------------------------------------------------

@Stable
private class ZoomState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    /** Only flips when crossing the zoomed threshold, so page composables don't recompose per frame. */
    val zoomed: Boolean by derivedStateOf { scale > 1.01f }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    fun toggle() {
        if (scale > 1.05f) {
            reset()
        } else {
            scale = 2.5f
            offset = Offset.Zero
        }
    }
}

/**
 * Pinch-to-zoom + pan that cooperates with surrounding scrollables: at 1x a single-finger drag is
 * left unconsumed so pagers/lists keep scrolling; once zoomed (or when a pinch starts) the gesture
 * is consumed and pans the scaled image inside its bounds.
 */
private fun Modifier.zoomGestures(zoom: ZoomState): Modifier = pointerInput(zoom) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var handling = zoom.scale > 1.01f
        var finished = false
        while (!finished) {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed == 0) {
                finished = true
                continue
            }
            val zoomChange = event.calculateZoom()
            val panChange = event.calculatePan()
            // A pinch always wins over surrounding scrollables so zoom can start from 1x.
            if (!handling && pressed > 1 && abs(1f - zoomChange) > 0.001f) {
                handling = true
            }
            if (!handling && event.changes.any { it.isConsumed }) {
                // A surrounding pager/list claimed this single-finger gesture before zoom started.
                finished = true
                continue
            }
            if (handling) {
                val newScale = (zoom.scale * zoomChange).coerceIn(1f, 4f)
                val maxX = size.width * (newScale - 1f) / 2f
                val maxY = size.height * (newScale - 1f) / 2f
                zoom.scale = newScale
                if (newScale <= 1.001f) {
                    zoom.offset = Offset.Zero
                } else {
                    zoom.offset = Offset(
                        x = (zoom.offset.x + panChange.x).coerceIn(-maxX, maxX),
                        y = (zoom.offset.y + panChange.y).coerceIn(-maxY, maxY),
                    )
                }
                event.changes.forEach { change -> if (change.position != change.previousPosition) change.consume() }
            }
        }
    }
}

@Composable
private fun ZoomablePageBox(
    zoom: ZoomState,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .zoomGestures(zoom)
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        contentAlignment = contentAlignment,
        content = content,
    )
}

// ---------------------------------------------------------------------------
// Pages
// ---------------------------------------------------------------------------

@Composable
private fun PagedViewerPage(
    view: PageState,
    pageNumber: Int,
    onRetry: () -> Unit,
    zoom: ZoomState,
    colorFilter: ColorFilter?,
) {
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
                zoom = zoom,
                colorFilter = colorFilter,
            )
        }
    }
}

/**
 * Paged image with aspect-aware fitting: regular pages are fitted to the screen, while very tall
 * strips (common in webtoons published as "manga") switch to fit-width and scroll vertically
 * instead of shrinking into an unreadable thumbnail. Both support pinch/double-tap zoom.
 */
@Composable
private fun PagedReaderImage(
    view: PageState.Ready,
    onRetry: () -> Unit,
    zoom: ZoomState,
    colorFilter: ColorFilter?,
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
    val zoomedIn = zoom.zoomed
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
            tall -> ZoomablePageBox(
                zoom = zoom,
                modifier = Modifier.fillMaxSize().verticalScroll(scroll, enabled = !zoomedIn),
                contentAlignment = Alignment.TopCenter,
            ) {
                AsyncImage(
                    model = model,
                    contentDescription = "Страница",
                    imageLoader = loader,
                    contentScale = ContentScale.FillWidth,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.5f),
                    onError = { failed = true },
                )
            }
            else -> ZoomablePageBox(
                zoom = zoom,
                modifier = Modifier.fillMaxSize(),
            ) {
                AsyncImage(
                    model = model,
                    contentDescription = "Страница",
                    imageLoader = loader,
                    contentScale = ContentScale.Fit,
                    colorFilter = colorFilter,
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
}

/**
 * One item of the continuous strip. [separatorBelow] > 0 adds a thin divider under the page
 * (VERTICAL mode); at 0.dp the page is rendered exactly as before with no extra spacing (WEBTOON).
 */
@Composable
private fun ContinuousStripItem(
    view: PageState,
    pageNumber: Int,
    onRetry: () -> Unit,
    colorFilter: ColorFilter?,
    separatorBelow: Dp,
) {
    if (separatorBelow > 0.dp) {
        Column(Modifier.fillMaxWidth()) {
            ContinuousPage(
                view = view,
                pageNumber = pageNumber,
                onRetry = onRetry,
                colorFilter = colorFilter,
            )
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(separatorBelow)
                    .background(Color.White.copy(alpha = 0.12f))
            )
        }
    } else {
        ContinuousPage(
            view = view,
            pageNumber = pageNumber,
            onRetry = onRetry,
            colorFilter = colorFilter,
        )
    }
}

/** A fit-width page for the continuous vertical strip (shared by VERTICAL and WEBTOON). */
@Composable
private fun ContinuousPage(
    view: PageState,
    pageNumber: Int,
    onRetry: () -> Unit,
    colorFilter: ColorFilter?,
) {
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
            fillWidth = true,
            onRetry = onRetry,
            colorFilter = colorFilter,
        )
    }
}

@Composable
private fun ReaderImage(
    view: PageState.Ready,
    contentScale: ContentScale,
    fillWidth: Boolean,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    colorFilter: ColorFilter?,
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
    val boxModifier = if (fillWidth) {
        Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.68f)
    } else {
        modifier
    }
    val imageModifier = if (fillWidth) {
        Modifier.fillMaxWidth().aspectRatio(ratio ?: 0.68f)
    } else {
        Modifier.fillMaxSize()
    }

    Box(
        modifier = boxModifier.background(if (fillWidth) Color(0xFF0B0A12) else Color.Transparent),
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
                colorFilter = colorFilter,
                modifier = imageModifier,
                onSuccess = { success ->
                    if (fillWidth) {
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
