package com.mangalume.reader

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.request.ImageRequest
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.QuickFilter
import com.mangalume.reader.data.SavedSearchDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.mergeTitle
import com.mangalume.reader.data.readingOrderChapters
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.data.toggleQuick
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class MainTab { LIBRARY, UPDATES, SEARCH, DOWNLOADS }

sealed interface Screen {
    data class Tab(val tab: MainTab) : Screen
    data class Title(val title: TitleDto, val fromTab: MainTab) : Screen
    data object Reader : Screen
    data object Sources : Screen
    data object Settings : Screen
}

data class UserMessage(
    val text: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

data class TitleUiState(
    val key: String? = null,
    val title: TitleDto? = null,
    val chapters: List<ChapterDto> = emptyList(), // reading order: first chapter first
    val detailsLoading: Boolean = false,
    val chaptersLoading: Boolean = false,
    val detailsError: String? = null,
    val chaptersError: String? = null,
    val loadedOnce: Boolean = false,
)

enum class UpdateSourceStatus { QUEUED, LOADING, DONE, EMPTY, ERROR }

data class UpdatesSourceState(
    val sourceId: String,
    val sourceName: String,
    val status: UpdateSourceStatus = UpdateSourceStatus.QUEUED,
    val count: Int = 0,
    val error: String? = null,
)

data class UpdatesState(
    val loading: Boolean = false,
    val loadedOnce: Boolean = false,
    val items: List<TitleDto> = emptyList(),
    val perSource: List<UpdatesSourceState> = emptyList(),
    val errorCount: Int = 0,
    val error: String? = null,
    val loadedAt: Long = 0L,
    val signature: String = "",
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app: MangaLumeApplication = application as MangaLumeApplication
    val container: AppContainer = app.container
    private val core: CoreRepository = container.core
    private val facade: SourcesFacade = container.facade
    private val sources: SourceRepository = container.sourceRepository
    private val coordinator: SearchCoordinator = container.searchCoordinator
    val downloads: DownloadManager = container.downloadManager
    private val imageLoader = container.imageLoader

    // ----------------------------------------------------------- preferences
    val onboardingDone: StateFlow<Boolean> = sources.onboardingDone
    val amoled: StateFlow<Boolean> = sources.amoled
    val adultEnabled: StateFlow<Boolean> = sources.adultEnabled
    val defaultScopeAll: StateFlow<Boolean> = sources.defaultScopeAll
    val sourcesState: StateFlow<SourcesUiState> = sources.state

    // ------------------------------------------------------------ navigation
    val backStack = MutableStateFlow<List<Screen>>(listOf(Screen.Tab(MainTab.LIBRARY)))

    // ---------------------------------------------------- library / history
    val library = MutableStateFlow<List<TitleDto>>(emptyList())
    val libraryLoading = MutableStateFlow(false)
    val libraryError = MutableStateFlow<String?>(null)
    val history = MutableStateFlow<List<HistoryEntryDto>>(emptyList())
    val historyLoading = MutableStateFlow(false)

    // -------------------------------------------------- saved / canonical tags
    val savedSearches = MutableStateFlow<List<SavedSearchDto>>(emptyList())
    val tags = MutableStateFlow<List<TagInfo>>(emptyList())
    val tagsError = MutableStateFlow<String?>(null)

    // ------------------------------------------------------------------ search
    val searchState: StateFlow<SearchState> = coordinator.state
    val searchQuery = MutableStateFlow("")
    val searchFilter = MutableStateFlow(FilterDto())
    val searchScope = MutableStateFlow(SearchScope.PINNED)

    // --------------------------------------------------- updates / title / etc
    val updates = MutableStateFlow(UpdatesState())
    val titleState = MutableStateFlow(TitleUiState())

    /** Downloads visible in the current 18+ mode; adult tasks stay on disk but are hidden when 18+ is off. */
    val downloadsState: StateFlow<List<DownloadTask>> =
        combine(downloads.tasks, sources.adultEnabled) { tasks, adult ->
            if (adult) tasks else tasks.filter { task -> task.title?.let { !it.isAdultContent() } ?: true }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val messages = Channel<UserMessage>(Channel.BUFFERED)

    val reader: ReaderController = ReaderController(
        scope = viewModelScope,
        facade = facade,
        downloads = downloads,
        prefs = container.prefs,
        prefetch = { url ->
            runCatching {
                imageLoader.enqueue(ImageRequest.Builder(app).data(url).build())
            }
        },
        onProgress = { title, chapter, page, totalPages, finished ->
            recordProgress(title, chapter, page, totalPages, finished)
        },
    )
    val readerState: StateFlow<ReaderUiState> = reader.state

    private var titleJob: Job? = null
    private var updatesJob: Job? = null
    private var progressErrorShown = false

    init {
        viewModelScope.launch { sources.load() }
        loadTags()
        refreshLibrary()
        refreshHistory()
        refreshSaved()
        viewModelScope.launch {
            val all = sources.defaultScopeAll.first()
            searchScope.value = if (all) SearchScope.ALL else SearchScope.PINNED
        }
        container.core.initError?.let { emit("Ядро недоступно: $it") }
        container.facadeError?.let { emit("Источники недоступны: $it") }
    }

    // ---------------------------------------------------------------- messages

    fun emit(text: String) {
        messages.trySend(UserMessage(text))
    }

    fun emitAction(text: String, actionLabel: String, onAction: () -> Unit) {
        messages.trySend(UserMessage(text, actionLabel, onAction))
    }

    // -------------------------------------------------------------- navigation

    fun selectTab(tab: MainTab) {
        val stack = backStack.value
        val top = stack.lastOrNull()
        if (top is Screen.Tab) {
            if (top.tab != tab) backStack.value = stack.dropLast(1) + Screen.Tab(tab)
        } else {
            backStack.value = stack + Screen.Tab(tab)
        }
    }

    fun openSources() {
        backStack.value = backStack.value + Screen.Sources
    }

    fun openSettings() {
        backStack.value = backStack.value + Screen.Settings
    }

    fun back() {
        val stack = backStack.value
        val top = stack.lastOrNull() ?: return
        when (top) {
            is Screen.Reader -> closeReader()
            is Screen.Tab -> {
                if (stack.size > 1) {
                    backStack.value = stack.dropLast(1)
                } else if (top.tab != MainTab.LIBRARY) {
                    backStack.value = listOf(Screen.Tab(MainTab.LIBRARY))
                }
            }
            else -> if (stack.size > 1) backStack.value = stack.dropLast(1)
        }
    }

    fun completeOnboarding(adult: Boolean) {
        sources.setOnboardingDone()
        if (adult) sources.setAdultEnabled(true)
        refreshLibrary()
        refreshHistory()
        refreshSaved()
        viewModelScope.launch { sources.load() }
    }

    // ----------------------------------------------------------------- library

    fun onLibraryTabEnter() {
        refreshLibrary()
        refreshHistory()
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            libraryLoading.value = true
            try {
                val items = withContext(Dispatchers.IO) { core.libraryList() }
                library.value = items
                libraryError.value = null
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                libraryError.value = t.friendlyMessage()
            } finally {
                libraryLoading.value = false
            }
        }
    }

    fun addToLibrary(title: TitleDto, silent: Boolean = false) {
        library.value = listOf(title) + library.value.filter { it.key != title.key }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.libraryAdd(title) }
                if (!silent) emit("Добавлено в библиотеку")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                library.value = library.value.filter { it.key != title.key }
                emit("Не удалось добавить в библиотеку: ${t.friendlyMessage()}")
            }
        }
    }

    fun removeFromLibrary(title: TitleDto, offerUndo: Boolean = true) {
        val prev = library.value
        library.value = prev.filter { it.key != title.key }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.libraryRemove(title.key) }
                if (offerUndo) {
                    emitAction("Удалено из библиотеки", "Вернуть") { addToLibrary(title) }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                library.value = prev
                emit("Не удалось удалить: ${t.friendlyMessage()}")
            }
        }
    }

    fun toggleLibrary(title: TitleDto) {
        if (library.value.any { it.key == title.key }) removeFromLibrary(title) else addToLibrary(title)
    }

    // ----------------------------------------------------------------- history

    fun refreshHistory() {
        viewModelScope.launch {
            historyLoading.value = true
            try {
                history.value = withContext(Dispatchers.IO) { core.historyList(50) }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            } finally {
                historyLoading.value = false
            }
        }
    }

    fun recordProgress(title: TitleDto, chapter: ChapterDto, page: Int, totalPages: Int, finished: Boolean) {
        val now = System.currentTimeMillis()
        val entry = HistoryEntryDto(
            title = title,
            chapter = chapter,
            page = page,
            totalPages = totalPages,
            finished = finished,
            readAt = now,
            updatedAt = now,
        )
        history.value = listOf(entry) + history.value.filter { it.title.key != title.key }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.historyUpdate(title, chapter, page, totalPages, finished, now) }
                progressErrorShown = false
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (!progressErrorShown) {
                    progressErrorShown = true
                    emit("Не удалось сохранить прогресс: ${t.friendlyMessage()}")
                }
            }
        }
    }

    fun deleteHistoryEntry(titleKey: String) {
        val prev = history.value
        history.value = prev.filter { it.title.key != titleKey }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.historyRemove(titleKey) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                history.value = prev
                emit("Не удалось удалить запись: ${t.friendlyMessage()}")
            }
        }
    }

    fun clearHistory() {
        val prev = history.value
        history.value = emptyList()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.historyClear() }
                emit("История очищена")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                history.value = prev
                emit("Не удалось очистить историю: ${t.friendlyMessage()}")
            }
        }
    }

    // -------------------------------------------------------------------- tags

    fun loadTags() {
        viewModelScope.launch {
            try {
                tags.value = withContext(Dispatchers.IO) { core.tagsAliases() }
                tagsError.value = null
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                tagsError.value = t.friendlyMessage()
            }
        }
    }

    // ------------------------------------------------------------ saved search

    fun refreshSaved() {
        viewModelScope.launch {
            try {
                savedSearches.value = withContext(Dispatchers.IO) { core.savedList() }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
    }

    fun saveCurrentSearch(name: String) {
        val query = searchQuery.value.trim()
        val filter = searchFilter.value
        val fallback = buildString {
            append(if (query.isNotBlank()) query.take(28) else "Поиск")
            if (filter.activeCount() > 0) append(" · фильтры")
        }
        val finalName = name.trim().ifBlank { fallback }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.savedSave(null, finalName, query, filter) }
                savedSearches.value = withContext(Dispatchers.IO) { core.savedList() }
                emit("Поиск сохранён: $finalName")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                emit("Не удалось сохранить поиск: ${t.friendlyMessage()}")
            }
        }
    }

    fun deleteSavedSearch(id: String) {
        val prev = savedSearches.value
        savedSearches.value = prev.filter { it.id != id }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.savedDelete(id) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                savedSearches.value = prev
                emit("Не удалось удалить поиск: ${t.friendlyMessage()}")
            }
        }
    }

    fun applySavedSearch(saved: SavedSearchDto) {
        val filter = saved.filter.sanitized(adultEnabled.value)
        searchQuery.value = saved.query
        searchFilter.value = filter
        runSearch(saved.query, filter, searchScope.value)
    }

    // ------------------------------------------------------------------ search

    fun onSearchTabEnter() {
        refreshSaved()
        if (tags.value.isEmpty() && tagsError.value == null) loadTags()
        val st = coordinator.state.value
        if (st.requestId == 0L && !st.active) {
            runSearch(searchQuery.value, searchFilter.value, searchScope.value)
        }
    }

    fun runSearch(
        query: String = searchQuery.value,
        filter: FilterDto = searchFilter.value,
        scope: SearchScope = searchScope.value,
    ) {
        coordinator.start(query, filter.sanitized(adultEnabled.value), scope)
    }

    fun submitSearch() {
        runSearch()
    }

    fun clearSearchQuery() {
        searchQuery.value = ""
        runSearch("", searchFilter.value, searchScope.value)
    }

    fun setSearchScope(scope: SearchScope) {
        if (searchScope.value == scope) return
        searchScope.value = scope
        runSearch(searchQuery.value, searchFilter.value, scope)
    }

    fun applySearchFilter(filter: FilterDto) {
        searchFilter.value = filter.sanitized(adultEnabled.value)
        runSearch(searchQuery.value, searchFilter.value, searchScope.value)
    }

    fun resetSearchFilters() {
        applySearchFilter(FilterDto())
    }

    fun refreshSearch() {
        runSearch()
    }

    fun toggleQuickFilter(quick: QuickFilter) {
        applySearchFilter(searchFilter.value.toggleQuick(quick))
    }

    suspend fun previewCacheCount(query: String, filter: FilterDto): Int? = try {
        withContext(Dispatchers.IO) {
            core.catalogSearch(query.trim(), filter.sanitized(adultEnabled.value), 1).total
        }
    } catch (c: CancellationException) {
        throw c
    } catch (_: Throwable) {
        null
    }

    fun searchOnOtherSources(title: TitleDto) {
        val filter = FilterDto()
        backStack.value = listOf(Screen.Tab(MainTab.SEARCH))
        searchQuery.value = title.title
        searchFilter.value = filter
        searchScope.value = SearchScope.ALL
        runSearch(title.title, filter, SearchScope.ALL)
    }

    // ----------------------------------------------------------------- sources

    private fun onSourcesChanged() {
        updates.update { it.copy(signature = "") }
    }

    fun setSourceEnabled(id: String, enabled: Boolean) {
        sources.setEnabled(id, enabled)
        onSourcesChanged()
    }

    fun toggleSourcePinned(id: String) {
        sources.togglePinned(id)
        onSourcesChanged()
    }

    fun enableAllSources() {
        sources.enableAll()
        onSourcesChanged()
    }

    fun disableAllSources() {
        sources.disableAll()
        onSourcesChanged()
    }

    fun reloadSources() {
        viewModelScope.launch {
            sources.reload()
            onSourcesChanged()
            val st = sources.state.value
            if (st.loaded) emit("Источников доступно: ${st.sources.size}")
            else emit("Не удалось загрузить источники: ${st.error ?: "неизвестная ошибка"}")
        }
    }

    fun setAmoled(enabled: Boolean) {
        sources.setAmoled(enabled)
    }

    fun setDefaultScopeAll(enabled: Boolean) {
        sources.setDefaultScopeAll(enabled)
        searchScope.value = if (enabled) SearchScope.ALL else SearchScope.PINNED
        if (coordinator.state.value.requestId != 0L) runSearch()
    }

    fun setAdultEnabled(enabled: Boolean) {
        if (sources.adultEnabled.value == enabled) return
        sources.setAdultEnabled(enabled)
        val sanitized = searchFilter.value.sanitized(enabled)
        searchFilter.value = sanitized
        if (coordinator.state.value.requestId != 0L) {
            runSearch(searchQuery.value, sanitized, searchScope.value)
        }
        if (!enabled) {
            // Stop any in-flight feed that could still publish adult titles, and leave adult-only screens.
            updatesJob?.cancel()
            val top = backStack.value.lastOrNull()
            val adultDetailOpen = (top is Screen.Title && (top.title.isAdultContent() || titleState.value.title?.isAdultContent() == true)) ||
                (top is Screen.Reader && titleState.value.title?.isAdultContent() == true)
            if (adultDetailOpen) {
                backStack.value = listOf(Screen.Tab(MainTab.LIBRARY))
                titleState.value = TitleUiState()
            }
            container.clearImageCache()
        }
        updates.update { st ->
            if (enabled) st.copy(signature = "", loadedAt = 0L)
            else st.copy(
                loading = false,
                items = st.items.filter { !it.isAdultContent() },
                perSource = emptyList(),
                errorCount = 0,
                signature = "",
                loadedAt = 0L,
            )
        }
        emit(if (enabled) "Источники 18+ включены" else "Контент 18+ скрыт")
    }

    // ----------------------------------------------------------------- updates

    private fun updateSelection(): Pair<List<SourceDto>, String> {
        val s = sources.state.value
        val adult = adultEnabled.value
        val visible = s.sources.filter { it.id in s.enabledIds && (adult || !it.isAdult) }
        val pinned = visible.filter { it.id in s.pinnedIds }
        val rest = visible.filter { it.id !in s.pinnedIds }
        val selected = (pinned + rest).take(MAX_UPDATE_SOURCES)
        val sig = selected.joinToString("|") { it.id } + "#" + adult + "#" + s.sources.size
        return selected to sig
    }

    fun onUpdatesTabEnter() {
        if (updates.value.loading) return
        if (!sources.state.value.loaded) {
            loadUpdates()
            return
        }
        val (_, sig) = updateSelection()
        val st = updates.value
        val fresh = st.loadedAt > 0L && System.currentTimeMillis() - st.loadedAt < UPDATE_FRESH_MS
        if (!st.loadedOnce || st.signature != sig || !fresh) loadUpdates()
    }

    fun loadUpdates() {
        updatesJob?.cancel()
        updatesJob = viewModelScope.launch {
            withTimeoutOrNull(15_000L) { sources.state.first { it.loaded || it.error != null } }
            val (selected, sig) = updateSelection()
            if (selected.isEmpty()) {
                val err = sources.state.value.error
                updates.value = UpdatesState(
                    loading = false,
                    loadedOnce = true,
                    items = emptyList(),
                    perSource = emptyList(),
                    errorCount = 0,
                    error = if (err != null) "Не удалось загрузить источники: $err"
                    else "Нет включённых источников. Включите источники в разделе «Источники».",
                    loadedAt = System.currentTimeMillis(),
                    signature = sig,
                )
                return@launch
            }
            val adult = adultEnabled.value
            updates.value = UpdatesState(
                loading = true,
                loadedOnce = true,
                perSource = selected.map { UpdatesSourceState(it.id, it.name.ifBlank { it.id }, UpdateSourceStatus.QUEUED) },
                signature = sig,
            )
            val results = ConcurrentHashMap<String, List<TitleDto>>()

            fun publish(loading: Boolean, loadedAt: Long = 0L) {
                val items = ArrayList<TitleDto>()
                val seen = HashSet<String>()
                val allowAdultNow = adultEnabled.value
                for (src in selected) {
                    results[src.id]?.forEach { t ->
                        if ((allowAdultNow || !t.isAdultContent()) && seen.add(t.key)) items.add(t)
                    }
                }
                val current = updates.value
                updates.value = current.copy(
                    loading = loading,
                    items = items,
                    errorCount = current.perSource.count { it.status == UpdateSourceStatus.ERROR },
                    loadedAt = if (loading) current.loadedAt else loadedAt,
                )
            }

            coroutineScope {
                val semaphore = Semaphore(4)
                for (src in selected) {
                    launch {
                        semaphore.withPermit {
                            updates.update { st ->
                                st.copy(perSource = st.perSource.map { if (it.sourceId == src.id) it.copy(status = UpdateSourceStatus.LOADING) else it })
                            }
                            try {
                                val raw = withContext(Dispatchers.IO) { facade.latest(src.id, 0) }
                                val filtered = if (adult) raw else raw.filter { !it.isAdultContent() }
                                results[src.id] = filtered
                                updates.update { st ->
                                    st.copy(perSource = st.perSource.map {
                                        if (it.sourceId == src.id) it.copy(
                                            status = if (filtered.isEmpty()) UpdateSourceStatus.EMPTY else UpdateSourceStatus.DONE,
                                            count = filtered.size,
                                            error = null,
                                        ) else it
                                    })
                                }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (t: Throwable) {
                                updates.update { st ->
                                    st.copy(perSource = st.perSource.map {
                                        if (it.sourceId == src.id) it.copy(status = UpdateSourceStatus.ERROR, error = t.friendlyMessage()) else it
                                    })
                                }
                            }
                            publish(loading = true)
                        }
                    }
                }
            }
            publish(loading = false, loadedAt = System.currentTimeMillis())
        }
    }

    // ------------------------------------------------------------------- title

    fun openTitle(title: TitleDto, fromTab: MainTab) {
        val stack = backStack.value
        val top = stack.lastOrNull()
        if (top is Screen.Title && top.title.key == title.key) return
        backStack.value = stack + Screen.Title(title, fromTab)
        loadTitle(title)
    }

    fun loadTitle(title: TitleDto) {
        titleJob?.cancel()
        val existing = titleState.value
        val cached = if (existing.key == title.key) existing else null
        val libraryEntry = library.value.firstOrNull { it.key == title.key }
        val base = if (libraryEntry != null && libraryEntry.updatedAt >= title.updatedAt) libraryEntry else title
        titleState.value = TitleUiState(
            key = title.key,
            title = base,
            chapters = cached?.chapters.orEmpty(),
            detailsLoading = true,
            chaptersLoading = true,
            detailsError = null,
            chaptersError = null,
            loadedOnce = false,
        )
        titleJob = viewModelScope.launch {
            coroutineScope {
                launch {
                    try {
                        val fresh = withContext(Dispatchers.IO) { facade.details(base.sourceId, base) }
                        val merged = mergeTitle(base, fresh)
                        titleState.update {
                            if (it.key == base.key) it.copy(title = merged, detailsLoading = false, detailsError = null) else it
                        }
                        if (library.value.any { it.key == base.key }) {
                            try {
                                withContext(Dispatchers.IO) { core.libraryAdd(merged) }
                                library.value = library.value.map { if (it.key == base.key) merged else it }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        titleState.update {
                            if (it.key == base.key) it.copy(detailsLoading = false, detailsError = t.friendlyMessage()) else it
                        }
                    }
                }
                launch {
                    try {
                        val raw = withContext(Dispatchers.IO) { facade.chapters(base.sourceId, base) }
                        val ordered = readingOrderChapters(raw)
                        titleState.update {
                            if (it.key == base.key) it.copy(chapters = ordered, chaptersLoading = false, chaptersError = null) else it
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        titleState.update {
                            if (it.key == base.key) it.copy(chaptersLoading = false, chaptersError = t.friendlyMessage()) else it
                        }
                    }
                }
            }
            titleState.update {
                if (it.key == base.key) it.copy(loadedOnce = true, detailsLoading = false, chaptersLoading = false) else it
            }
        }
    }

    fun retryTitle() {
        val t = titleState.value.title ?: return
        loadTitle(t)
    }

    // ------------------------------------------------------------------ reader

    fun closeReader() {
        reader.close()
        val stack = backStack.value
        if (stack.lastOrNull() is Screen.Reader) backStack.value = stack.dropLast(1)
        refreshHistory()
    }

    fun continueReading(entry: HistoryEntryDto) {
        if (backStack.value.lastOrNull() is Screen.Reader) return
        reader.open(
            ReaderRequest(
                title = entry.title,
                chapters = emptyList(),
                startChapterKey = entry.chapter.key,
                startPage = entry.page.coerceAtLeast(0),
                fallbackChapter = entry.chapter,
            )
        )
        backStack.value = backStack.value + Screen.Reader
    }

    fun openTitleReader(
        title: TitleDto,
        chapters: List<ChapterDto>,
        historyEntry: HistoryEntryDto?,
        chapterKey: String? = null,
    ) {
        if (chapters.isEmpty()) {
            emit("Главы ещё не загружены")
            return
        }
        if (backStack.value.lastOrNull() is Screen.Reader) return
        val startKey = chapterKey ?: historyEntry?.chapter?.key
        val startPage = if (chapterKey == null && historyEntry != null) historyEntry.page.coerceAtLeast(0) else 0
        reader.open(
            ReaderRequest(
                title = titleState.value.title ?: title,
                chapters = chapters,
                startChapterKey = startKey,
                startIndex = 0,
                startPage = startPage,
            )
        )
        backStack.value = backStack.value + Screen.Reader
    }

    fun openDownload(task: DownloadTask) {
        if (backStack.value.lastOrNull() is Screen.Reader) return
        val chapter = task.chapter ?: ChapterDto(
            key = task.chapterKey,
            id = task.chapterKey,
            sourceId = task.sourceId,
            title = task.chapterTitle,
            number = task.chapterNumber,
        )
        val title = task.title ?: TitleDto(
            key = task.titleKey,
            sourceId = task.sourceId,
            sourceName = "",
            title = task.titleName,
            chapterCount = 1,
        )
        reader.open(
            ReaderRequest(
                title = title,
                chapters = listOf(chapter),
                startChapterKey = chapter.key,
                startPage = 0,
                offlineOnly = true,
            )
        )
        backStack.value = backStack.value + Screen.Reader
    }

    // --------------------------------------------------------------- downloads

    fun enqueueDownload(title: TitleDto, chapter: ChapterDto, chapterIndex: Int) {
        downloads.enqueue(title, chapter, chapterIndex)
        emit("Глава «${chapterDisplayTitle(chapter)}» добавлена в загрузки")
    }

    fun cancelDownload(id: String) {
        downloads.cancel(id)
        emit("Загрузка отменена")
    }

    fun retryDownload(id: String) {
        downloads.retry(id)
    }

    fun deleteDownload(id: String) {
        downloads.delete(id)
        emit("Загрузка удалена")
    }

    fun isAdultSource(sourceId: String): Boolean = sources.isAdultSource(sourceId)

    // ------------------------------------------------------------------- cache

    suspend fun imageCacheBytes(): Long = withContext(Dispatchers.IO) {
        try {
            val dir = File(app.cacheDir, "image_cache")
            if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            0L
        }
    }

    fun clearImageCache() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { container.clearImageCache() }
                emit("Кэш обложек очищен")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                emit("Не удалось очистить кэш: ${t.friendlyMessage()}")
            }
        }
    }

    companion object {
        private const val MAX_UPDATE_SOURCES = 8
        private const val UPDATE_FRESH_MS = 10 * 60_000L
    }
}
