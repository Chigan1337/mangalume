package com.mangalume.reader

import android.content.SharedPreferences
import com.mangalume.reader.data.ReaderColorMode
import com.mangalume.reader.data.ReaderPrefKeys
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.readingOrderChapters
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class ReaderMode(val label: String) {
    PAGED("Страницы"),
    VERTICAL("Вертикально"),
    WEBTOON("Вебтун");

    companion object {
        /** Parses a stored mode name (`PAGED` / `VERTICAL` / `WEBTOON`); missing or unknown → `null`. */
        fun fromKey(key: String?): ReaderMode? {
            val clean = key?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        }
    }
}

enum class ReadingDirection {
    LTR, RTL;

    companion object {
        /** Parses a stored direction name (`LTR` / `RTL`); missing or unknown → `null`. */
        fun fromKey(key: String?): ReadingDirection? {
            val clean = key?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        }
    }
}

sealed interface PageState {
    data object Loading : PageState
    data class Ready(val url: String? = null, val file: File? = null) : PageState
    data class Error(val message: String) : PageState
}

data class ReaderRequest(
    val title: TitleDto,
    val chapters: List<ChapterDto> = emptyList(),
    val startChapterKey: String? = null,
    val startIndex: Int = 0,
    val startPage: Int = 0,
    val fallbackChapter: ChapterDto? = null,
    val offlineOnly: Boolean = false,
)

data class ReaderUiState(
    val open: Boolean = false,
    val title: TitleDto? = null,
    val chapters: List<ChapterDto> = emptyList(),
    val chapterIndex: Int = 0,
    val chapter: ChapterDto? = null,
    val initialPage: Int = 0,
    val pages: List<PageState> = emptyList(),
    val pagesLoading: Boolean = true,
    val chapterError: String? = null,
    val offline: Boolean = false,
    val mode: ReaderMode = ReaderMode.PAGED,
    val direction: ReadingDirection = ReadingDirection.LTR,
    /** True while the title follows the global default from Settings → «Чтение» (no per-title override). */
    val usingDefaultLayout: Boolean = true,
    val toolbarVisible: Boolean = true,
    val currentPage: Int = 0,
    val chapterListVisible: Boolean = false,
    /** Bumped whenever the pager/list must be recreated from [currentPage] (chapter or mode change). */
    val viewEpoch: Int = 0,
    val colorMode: ReaderColorMode = ReaderColorMode.NORMAL,
    val brightness: Float = 1f,
    val volumeKeys: Boolean = true,
    val autoHideChrome: Boolean = true,
    val keepChrome: Boolean = false,
) {
    val hasPrevChapter: Boolean get() = chapterIndex > 0 && chapters.size > 1
    val hasNextChapter: Boolean get() = chapterIndex < chapters.lastIndex && chapters.size > 1
    val shouldAutoHideChrome: Boolean get() = autoHideChrome && !keepChrome
}

/**
 * Owns the reader pipeline: chapter loading, local-first page resolution, lazy URL resolution
 * around the current page, debounced progress persistence, the global default reading layout
 * (Settings → «Чтение») and per-title mode overrides (reader sheet).
 */
class ReaderController(
    private val scope: CoroutineScope,
    private val facade: SourcesFacade,
    private val downloads: DownloadManager,
    private val prefs: SharedPreferences,
    private val prefetch: (String) -> Unit,
    private val onProgress: (TitleDto, ChapterDto, Int, Int, Boolean) -> Unit,
    /** Incognito gate: per-title reading-mode overrides (keys contain the title key) are not persisted. */
    private val shouldPersist: () -> Boolean = { true },
) {
    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var loadToken = 0
    private var chapterJob: Job? = null
    private var progressJob: Job? = null
    private var rawPages: List<com.mangalume.reader.sources.PageDto> = emptyList()
    private val pageJobs = HashMap<Int, Job>()
    private val resolveSemaphore = Semaphore(3)
    private var request: ReaderRequest? = null
    private var nextPrefetchJob: Job? = null
    private var prefetchedChapterKey: String? = null

    // ------------------------------------------------------------ lifecycle

    fun open(req: ReaderRequest) {
        request = req
        progressJob?.cancel()
        loadToken++
        chapterJob?.cancel()
        cancelPageJobs()
        nextPrefetchJob?.cancel()
        nextPrefetchJob = null
        prefetchedChapterKey = null
        rawPages = emptyList()
        val title = req.title
        val layout = resolveLayout(title)
        if (req.chapters.isNotEmpty()) {
            val idx = resolveIndex(req, req.chapters)
            val chapter = req.chapters[idx]
            val startPage = if (req.startChapterKey == null || req.startChapterKey == chapter.key) req.startPage else 0
            _state.value = applyPrefs(
                ReaderUiState(
                    open = true,
                    title = title,
                    chapters = req.chapters,
                    chapterIndex = idx,
                    chapter = chapter,
                    initialPage = startPage.coerceAtLeast(0),
                    currentPage = startPage.coerceAtLeast(0),
                    pagesLoading = true,
                    pages = emptyList(),
                    mode = layout.mode,
                    direction = layout.direction,
                    usingDefaultLayout = !layout.fromTitleOverride,
                )
            )
            loadChapterInternal(idx, startPage, savePrevious = false)
        } else {
            _state.value = applyPrefs(
                ReaderUiState(
                    open = true,
                    title = title,
                    chapters = emptyList(),
                    pagesLoading = true,
                    pages = emptyList(),
                    mode = layout.mode,
                    direction = layout.direction,
                    usingDefaultLayout = !layout.fromTitleOverride,
                )
            )
            val token = loadToken
            chapterJob = scope.launch {
                val loaded: List<ChapterDto> = try {
                    withContext(Dispatchers.IO) { facade.chapters(title.sourceId, title) }.let { readingOrderChapters(it) }
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (token != loadToken) return@launch
                    val fallback = req.fallbackChapter
                    if (fallback != null) {
                        listOf(fallback)
                    } else {
                        _state.update {
                            if (token == loadToken) it.copy(
                                pagesLoading = false,
                                chapterError = "Не удалось загрузить список глав: ${t.friendlyMessage()}",
                            ) else it
                        }
                        return@launch
                    }
                }
                if (token != loadToken) return@launch
                if (loaded.isEmpty()) {
                    _state.update {
                        if (token == loadToken) it.copy(pagesLoading = false, chapterError = "В этом тайтле пока нет глав") else it
                    }
                    return@launch
                }
                val idx = resolveIndex(req, loaded)
                val chapter = loaded[idx]
                val startPage = if (req.startChapterKey == null || req.startChapterKey == chapter.key) req.startPage else 0
                _state.update {
                    if (token == loadToken) it.copy(chapters = loaded, chapterIndex = idx, chapter = chapter) else it
                }
                loadChapterInternal(idx, startPage, savePrevious = false)
            }
        }
    }

    fun close() {
        val s = _state.value
        saveProgressNow(s)
        progressJob?.cancel()
        loadToken++
        chapterJob?.cancel()
        cancelPageJobs()
        nextPrefetchJob?.cancel()
        nextPrefetchJob = null
        prefetchedChapterKey = null
        rawPages = emptyList()
        request = null
        _state.value = ReaderUiState()
    }

    // ------------------------------------------------------------- chapters

    fun nextChapter() {
        val s = _state.value
        if (s.chapterIndex + 1 < s.chapters.size) loadChapterInternal(s.chapterIndex + 1, 0, savePrevious = true)
    }

    fun prevChapter() {
        val s = _state.value
        if (s.chapterIndex > 0) loadChapterInternal(s.chapterIndex - 1, 0, savePrevious = true)
    }

    fun jumpToChapter(index: Int) {
        val s = _state.value
        if (index in s.chapters.indices && index != s.chapterIndex) {
            loadChapterInternal(index, 0, savePrevious = true)
        } else {
            _state.update { it.copy(chapterListVisible = false) }
        }
    }

    fun retry() {
        val s = _state.value
        if (s.chapters.isEmpty()) {
            request?.let { open(it) }
        } else {
            loadChapterInternal(s.chapterIndex, if (s.chapterError != null) s.initialPage else s.currentPage, savePrevious = false)
        }
    }

    private fun loadChapterInternal(index: Int, startPage: Int, savePrevious: Boolean) {
        val s = _state.value
        val title = s.title ?: return
        val chapters = s.chapters
        if (chapters.isEmpty()) return
        if (savePrevious) saveProgressNow(s)
        progressJob?.cancel()
        loadToken++
        val token = loadToken
        chapterJob?.cancel()
        cancelPageJobs()
        nextPrefetchJob?.cancel()
        nextPrefetchJob = null
        prefetchedChapterKey = null
        rawPages = emptyList()
        val idx = index.coerceIn(0, chapters.lastIndex)
        val chapter = chapters[idx]
        val start = startPage.coerceAtLeast(0)
        _state.update {
            it.copy(
                chapterIndex = idx,
                chapter = chapter,
                pages = emptyList(),
                pagesLoading = true,
                chapterError = null,
                offline = false,
                initialPage = start,
                currentPage = start,
                chapterListVisible = false,
                toolbarVisible = true,
                viewEpoch = it.viewEpoch + 1,
            )
        }
        chapterJob = scope.launch {
            val offlineOnly = request?.offlineOnly == true

            // 1) local download first
            val local = withContext(Dispatchers.IO) { downloads.localPages(title.sourceId, chapter.key) }
            if (token != loadToken) return@launch
            if (!local.isNullOrEmpty()) {
                val pages = local.map { PageState.Ready(file = File(it)) }
                val clamped = start.coerceIn(0, pages.lastIndex)
                _state.update {
                    if (token == loadToken) it.copy(
                        pages = pages,
                        pagesLoading = false,
                        offline = true,
                        initialPage = clamped,
                        currentPage = clamped,
                        chapterError = null,
                    ) else it
                }
                scheduleProgress(clamped)
                return@launch
            }
            if (offlineOnly) {
                _state.update {
                    if (token == loadToken) it.copy(pagesLoading = false, chapterError = "Файлы главы не найдены на устройстве") else it
                }
                return@launch
            }

            // 2) network pages
            val fetched = try {
                withContext(Dispatchers.IO) { facade.pages(title.sourceId, chapter) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (token == loadToken) {
                    _state.update { it.copy(pagesLoading = false, chapterError = "Не удалось получить страницы: ${t.friendlyMessage()}") }
                }
                return@launch
            }
            if (token != loadToken) return@launch
            if (fetched.isEmpty()) {
                _state.update {
                    if (token == loadToken) it.copy(pagesLoading = false, chapterError = "В этой главе нет страниц") else it
                }
                return@launch
            }
            rawPages = fetched
            val clamped = start.coerceIn(0, fetched.lastIndex)
            _state.update {
                if (token == loadToken) it.copy(
                    pages = List(fetched.size) { PageState.Loading },
                    pagesLoading = false,
                    initialPage = clamped,
                    currentPage = clamped,
                    chapterError = null,
                    offline = false,
                ) else it
            }
            requestWindow(clamped)
            scheduleProgress(clamped)
            maybePrefetchNextChapter(_state.value, clamped)
        }
    }

    // ---------------------------------------------------------------- pages

    fun onPageChanged(page: Int) {
        val s = _state.value
        val chapterKey = s.chapter?.key
        if (!s.open || chapterKey == null || s.pages.isEmpty()) return
        val clamped = page.coerceIn(0, s.pages.lastIndex)
        if (s.currentPage != clamped) {
            // A page turn is an explicit reading interaction: hide chrome when auto-hide is active.
            val hideChrome = s.autoHideChrome && !s.keepChrome
            _state.update {
                if (it.open && it.chapter?.key == chapterKey) it.copy(
                    currentPage = clamped,
                    toolbarVisible = if (hideChrome) false else it.toolbarVisible,
                ) else it
            }
            requestWindow(clamped)
            scheduleProgress(clamped)
            maybePrefetchNextChapter(_state.value, clamped)
        } else {
            requestWindow(clamped)
            if (progressJob?.isActive != true) scheduleProgress(clamped)
            maybePrefetchNextChapter(s, clamped)
        }
    }

    fun retryPage(index: Int) {
        val s = _state.value
        if (!s.open) return
        if (s.offline) {
            retry()
            return
        }
        val title = s.title ?: return
        val chapter = s.chapter ?: return
        if (index !in rawPages.indices) return
        if (pageJobs[index]?.isActive == true) return
        _state.update { st ->
            if (!st.open) st else st.copy(pages = st.pages.mapIndexed { i, old -> if (i == index) PageState.Loading else old })
        }
        val token = loadToken
        pageJobs[index] = scope.launch { resolvePage(token, title, chapter, index) }
    }

    private fun requestWindow(center: Int) {
        if (rawPages.isEmpty()) return
        val s = _state.value
        val title = s.title ?: return
        val chapter = s.chapter ?: return
        val token = loadToken
        val from = (center - 1).coerceAtLeast(0)
        val to = (center + 3).coerceAtMost(rawPages.lastIndex)
        if (from > to) return
        for (i in from..to) {
            val pageState = s.pages.getOrNull(i) ?: continue
            if (pageState is PageState.Loading && pageJobs[i]?.isActive != true) {
                pageJobs[i] = scope.launch { resolvePage(token, title, chapter, i) }
            }
        }
    }

    private suspend fun resolvePage(token: Int, title: TitleDto, chapter: ChapterDto, index: Int) {
        val page = rawPages.getOrNull(index) ?: return
        val result: PageState = try {
            val url = resolveSemaphore.withPermit {
                withContext(Dispatchers.IO) { facade.pageUrl(title.sourceId, chapter, page) }
            }
            if (url.isBlank()) PageState.Error("Источник вернул пустую ссылку на изображение")
            else PageState.Ready(url = url)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            PageState.Error(t.friendlyMessage())
        }
        if (token != loadToken) return
        pageJobs.remove(index)
        _state.update { st ->
            if (token != loadToken || !st.open) st
            else st.copy(pages = st.pages.mapIndexed { i, old -> if (i == index) result else old })
        }
        val readyUrl = (result as? PageState.Ready)?.url
        if (!readyUrl.isNullOrEmpty()) {
            runCatching { prefetch(readyUrl) }
        }
    }

    private fun cancelPageJobs() {
        pageJobs.values.forEach { it.cancel() }
        pageJobs.clear()
    }

    // ------------------------------------------------------------- progress

    private fun scheduleProgress(page: Int) {
        progressJob?.cancel()
        progressJob = scope.launch {
            delay(700L)
            val s = _state.value
            if (s.open && s.chapter != null && s.pages.isNotEmpty() && s.currentPage == page) {
                saveProgressNow(s)
            }
        }
    }

    private fun saveProgressNow(s: ReaderUiState) {
        val title = s.title ?: return
        val chapter = s.chapter ?: return
        if (!s.open || s.pages.isEmpty()) return
        val page = s.currentPage.coerceIn(0, s.pages.lastIndex)
        onProgress(title, chapter, page, s.pages.size, page >= s.pages.lastIndex)
    }

    // ------------------------------------------------------- next prefetch

    /**
     * When the reader approaches the end of a chapter, resolves the first few page URLs of the
     * next chapter and warms them through the [prefetch] callback. Runs once per chapter
     * transition, never touches the current chapter state and ignores every failure.
     */
    private fun maybePrefetchNextChapter(s: ReaderUiState, page: Int) {
        if (!s.open || s.pages.isEmpty() || s.offline) return
        if (page < s.pages.lastIndex - NEXT_PREFETCH_THRESHOLD) return
        if (!s.hasNextChapter) return
        val title = s.title ?: return
        val next = s.chapters.getOrNull(s.chapterIndex + 1) ?: return
        if (next.key == s.chapter?.key) return
        if (prefetchedChapterKey == next.key) return
        prefetchedChapterKey = next.key
        val token = loadToken
        nextPrefetchJob?.cancel()
        nextPrefetchJob = scope.launch {
            try {
                val pages = withContext(Dispatchers.IO) { facade.pages(title.sourceId, next) }
                if (pages.isEmpty() || token != loadToken) return@launch
                val urls = ArrayList<String>(NEXT_PREFETCH_PAGES)
                for (p in pages.take(NEXT_PREFETCH_PAGES)) {
                    if (token != loadToken) return@launch
                    val url = try {
                        resolveSemaphore.withPermit {
                            withContext(Dispatchers.IO) { facade.pageUrl(title.sourceId, next, p) }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        null
                    }
                    if (!url.isNullOrBlank()) urls.add(url)
                }
                if (token != loadToken) return@launch
                urls.forEach { url -> runCatching { prefetch(url) } }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                // Allow a later attempt when the next chapter is still within reach.
                if (prefetchedChapterKey == next.key) prefetchedChapterKey = null
            }
        }
    }

    // ---------------------------------------------------------- reader prefs

    private fun applyPrefs(s: ReaderUiState): ReaderUiState = s.copy(
        colorMode = ReaderColorMode.fromKey(
            runCatching { prefs.getString(ReaderPrefKeys.COLOR_MODE, null) }.getOrNull()
        ),
        brightness = runCatching {
            prefs.getFloat(ReaderPrefKeys.BRIGHTNESS, ReaderPrefKeys.BRIGHTNESS_DEFAULT)
        }.getOrDefault(ReaderPrefKeys.BRIGHTNESS_DEFAULT)
            .coerceIn(ReaderPrefKeys.BRIGHTNESS_MIN, 1f),
        volumeKeys = runCatching { prefs.getBoolean(ReaderPrefKeys.VOLUME_KEYS, true) }.getOrDefault(true),
        autoHideChrome = runCatching { prefs.getBoolean(ReaderPrefKeys.AUTO_HIDE_CHROME, true) }.getOrDefault(true),
        keepChrome = runCatching { prefs.getBoolean(ReaderPrefKeys.KEEP_CHROME, false) }.getOrDefault(false),
    )

    /** Re-reads preference values (they may have been changed in Settings) while the reader is open. */
    fun syncPrefs() {
        _state.update { s ->
            if (!s.open) return@update s
            val withPrefs = applyPrefs(s)
            // A title without its own override follows the global default from Settings → «Чтение».
            val title = s.title
            if (title != null && s.usingDefaultLayout) {
                val layout = resolveLayout(title)
                if (withPrefs.mode != layout.mode || withPrefs.direction != layout.direction) {
                    withPrefs.copy(
                        mode = layout.mode,
                        direction = layout.direction,
                        viewEpoch = withPrefs.viewEpoch + 1,
                    )
                } else {
                    withPrefs
                }
            } else {
                withPrefs
            }
        }
    }

    /** Global default layout for titles without a per-title override (Settings → «Чтение»). */
    fun defaultLayout(): ReadingLayout = readDefaultLayout { key -> prefString(key) }

    /**
     * Persists the global default layout. Only titles without their own override follow it; per-title
     * keys (`reader_mode_<key>` / `reader_dir_<key>`) are never written from Settings. When such a
     * title is currently open, it switches to the new layout live.
     */
    fun setDefaultLayout(layout: ReadingLayout) {
        runCatching { prefs.edit().putString(ReaderPrefKeys.DEFAULT_LAYOUT, layout.prefKey).apply() }
        _state.update { s ->
            if (!s.open || !s.usingDefaultLayout) return@update s
            if (s.mode == layout.mode && s.direction == layout.direction) return@update s
            s.copy(
                mode = layout.mode,
                direction = layout.direction,
                viewEpoch = s.viewEpoch + 1,
            )
        }
    }

    fun setColorMode(mode: ReaderColorMode) {
        prefs.edit().putString(ReaderPrefKeys.COLOR_MODE, mode.prefKey).apply()
        _state.update { if (it.open) it.copy(colorMode = mode) else it }
    }

    fun setBrightness(value: Float) {
        val clamped = value.coerceIn(ReaderPrefKeys.BRIGHTNESS_MIN, 1f)
        prefs.edit().putFloat(ReaderPrefKeys.BRIGHTNESS, clamped).apply()
        _state.update { if (it.open) it.copy(brightness = clamped) else it }
    }

    fun setVolumeKeys(enabled: Boolean) {
        prefs.edit().putBoolean(ReaderPrefKeys.VOLUME_KEYS, enabled).apply()
        _state.update { if (it.open) it.copy(volumeKeys = enabled) else it }
    }

    fun setAutoHideChrome(enabled: Boolean) {
        prefs.edit().putBoolean(ReaderPrefKeys.AUTO_HIDE_CHROME, enabled).apply()
        _state.update { if (it.open) it.copy(autoHideChrome = enabled) else it }
    }

    fun setKeepChrome(enabled: Boolean) {
        prefs.edit().putBoolean(ReaderPrefKeys.KEEP_CHROME, enabled).apply()
        _state.update { if (it.open) it.copy(keepChrome = enabled) else it }
    }

    // ---------------------------------------------------------- ui controls

    fun toggleChrome() {
        _state.update { if (it.open) it.copy(toolbarVisible = !it.toolbarVisible) else it }
    }

    fun showChrome() {
        _state.update { if (it.open && !it.toolbarVisible) it.copy(toolbarVisible = true) else it }
    }

    fun hideChrome() {
        _state.update { if (it.open && it.toolbarVisible) it.copy(toolbarVisible = false) else it }
    }

    fun toggleChapterList() {
        _state.update { if (it.open) it.copy(chapterListVisible = !it.chapterListVisible) else it }
    }

    /**
     * Per-title override chosen in the reader sheet: writes only `reader_mode_<key>` / `reader_dir_<key>`,
     * the global default stays untouched. `direction = null` keeps the current direction in PAGED mode;
     * vertical/webtoon always normalize to LTR because direction has no meaning there.
     */
    fun setReadingMode(mode: ReaderMode, direction: ReadingDirection? = null) {
        val s = _state.value
        val title = s.title ?: return
        val newDirection = when {
            mode != ReaderMode.PAGED -> ReadingDirection.LTR
            direction != null -> direction
            else -> s.direction
        }
        // Incognito: keep the chosen mode for this session only; never write title-keyed prefs.
        if (shouldPersist()) {
            runCatching {
                prefs.edit()
                    .putString(titleModeKey(title.key), mode.name)
                    .putString(titleDirectionKey(title.key), newDirection.name)
                    .apply()
            }
        }
        _state.update {
            if (!it.open || it.title?.key != title.key) return@update it
            it.copy(
                mode = mode,
                direction = newDirection,
                usingDefaultLayout = false,
                chapterListVisible = false,
                toolbarVisible = true,
                viewEpoch = it.viewEpoch + 1,
            )
        }
    }

    /** Drops this title's per-title override so it follows Settings → «Чтение» again. */
    fun clearReadingModeOverride() {
        val s = _state.value
        val title = s.title ?: return
        val persist = shouldPersist()
        if (persist) {
            runCatching {
                prefs.edit()
                    .remove(titleModeKey(title.key))
                    .remove(titleDirectionKey(title.key))
                    .apply()
            }
        }
        val layoutMode: ReaderMode
        val layoutDirection: ReadingDirection
        if (persist) {
            val resolved = resolveLayout(title)
            layoutMode = resolved.mode
            layoutDirection = resolved.direction
        } else {
            val global = defaultLayout()
            layoutMode = global.mode
            layoutDirection = global.direction
        }
        _state.update {
            if (!it.open || it.title?.key != title.key) return@update it
            it.copy(
                mode = layoutMode,
                direction = layoutDirection,
                usingDefaultLayout = true,
                chapterListVisible = false,
                toolbarVisible = true,
                viewEpoch = it.viewEpoch + 1,
            )
        }
    }

    // -------------------------------------------------------------- helpers

    private fun resolveIndex(req: ReaderRequest, chapters: List<ChapterDto>): Int {
        if (chapters.isEmpty()) return 0
        val byKey = req.startChapterKey?.let { key -> chapters.indexOfFirst { it.key == key } } ?: -1
        val idx = if (byKey >= 0) byKey else req.startIndex
        return idx.coerceIn(0, chapters.lastIndex)
    }

    private fun prefString(key: String): String? = runCatching { prefs.getString(key, null) }.getOrNull()

    /** Per-title override wins, otherwise the global default from Settings → «Чтение» (else PAGED + LTR). */
    private fun resolveLayout(title: TitleDto): ResolvedReadingLayout =
        resolveReadingLayout(title.key) { key -> prefString(key) }

    private companion object {
        const val NEXT_PREFETCH_PAGES = 3
        const val NEXT_PREFETCH_THRESHOLD = 2
    }
}
