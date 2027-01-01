package com.mangalume.reader

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.request.ImageRequest
import com.mangalume.reader.ai.AiConfig
import com.mangalume.reader.ai.AiConnectionCheck
import com.mangalume.reader.ai.AiCurator
import com.mangalume.reader.ai.AiSearchState
import com.mangalume.reader.ai.CuratorPick
import com.mangalume.reader.ai.CuratorProfileInput
import com.mangalume.reader.ai.curatorProfileHash
import com.mangalume.reader.ai.isCuratorTitleVisible
import com.mangalume.reader.catalog.CatalogIndexProgress
import com.mangalume.reader.catalog.CatalogIndexer
import com.mangalume.reader.core.CoreRepository
import com.mangalume.reader.data.ADULT_FILTER_TAG_IDS
import com.mangalume.reader.data.BackupImportResult
import com.mangalume.reader.data.CategoryDto
import com.mangalume.reader.data.CategoryListResponse
import com.mangalume.reader.data.FilterDto
import com.mangalume.reader.data.HistoryEntryDto
import com.mangalume.reader.data.QuickFilter
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.SavedSearchDto
import com.mangalume.reader.data.StatsOverview
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.UpdatesInboxItem
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.data.friendlyMessage
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.mergeTitle
import com.mangalume.reader.data.normalizeTag
import com.mangalume.reader.data.pluralSources
import com.mangalume.reader.data.pluralTitles
import com.mangalume.reader.data.ratingValue
import com.mangalume.reader.data.readingOrderChapters
import com.mangalume.reader.data.resolveTag
import com.mangalume.reader.data.sanitized
import com.mangalume.reader.data.sourceLabel
import com.mangalume.reader.data.toggleQuick
import com.mangalume.reader.lang.LANGUAGE_ALL
import com.mangalume.reader.lang.LanguagePreferences
import com.mangalume.reader.privacy.PrivacyPolicy
import com.mangalume.reader.privacy.PrivacyStore
import com.mangalume.reader.ratings.RATINGS_AGGREGATE_MAX_BATCH
import com.mangalume.reader.ratings.hasAverageAcrossSources
import com.mangalume.reader.ratings.toRatingQuery
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.NativeFilterRequest
import com.mangalume.reader.sources.SourceDto
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.isJunkTagLabel
import com.mangalume.reader.update.ChapterNotifier
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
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
    data object AiSearch : Screen
    /** v0.9.0: reading statistics screen (`stats.overview` from the core). */
    data object Stats : Screen
}

/** State of the «Статистика чтения» screen (loaded on [AppViewModel.openStats]). */
data class StatsUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val overview: StatsOverview? = null,
)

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
    val readChapterKeys: Set<String> = emptySet(),
    val similar: List<TitleDto> = emptyList(),
    val similarLoading: Boolean = false,
    val alternatives: List<TitleDto> = emptyList(),
    val alternativesLoading: Boolean = false,
    val alternativesSearched: Boolean = false,
    val migratingKey: String? = null,
    /** v0.3.0: average rating across all sources for the opened title (`ratings.aggregate`). */
    val ratingAggregate: RatingAggregateDto? = null,
    val ratingLoading: Boolean = false,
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
    val inbox: List<UpdatesInboxItem> = emptyList(),
    val inboxLoading: Boolean = false,
    val inboxError: String? = null,
    val inboxChecked: Int = 0,
    val inboxTotal: Int = 0,
)

/**
 * True when the search currently on screen must be re-run after a source-set change: a search is present as
 * soon as the coordinator has assigned a non-zero requestId (same signal used by the catalog/adult refreshes).
 */
internal fun shouldRefreshSearchOnSourcesChanged(requestId: Long): Boolean = requestId != 0L

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app: MangaLumeApplication = application as MangaLumeApplication
    val container: AppContainer = app.container
    private val core: CoreRepository = container.core
    private val facade: SourcesFacade = container.facade
    private val sources: SourceRepository = container.sourceRepository
    private val coordinator: SearchCoordinator = container.searchCoordinator
    val downloads: DownloadManager = container.downloadManager
    private val imageLoader = container.imageLoader
    private val healthStore: SourceHealthStore = sources.healthStore
    private val catalogIndexer = container.catalogIndexer

    // ----------------------------------------------------------- preferences
    val onboardingDone: StateFlow<Boolean> = sources.onboardingDone
    val amoled: StateFlow<Boolean> = sources.amoled
    val adultEnabled: StateFlow<Boolean> = sources.adultEnabled
    val defaultScopeAll: StateFlow<Boolean> = sources.defaultScopeAll
    val sourcesState: StateFlow<SourcesUiState> = sources.state
    val languageFilter: StateFlow<String?> = sources.languageFilter

    /** Live per-source health (verified/failures/cooldown/latency); collected by the Sources screen. */
    val sourceHealth: StateFlow<Map<String, SourceHealthInfo>> = healthStore.health

    // ------------------------------------------------------------- privacy mode
    /** Persisted privacy preferences + in-memory incognito session flag (not persisted across process death). */
    val privacyStore: PrivacyStore = container.privacyStore
    val incognito: StateFlow<Boolean> = privacyStore.incognito
    val privacyBlurCovers: StateFlow<Boolean> = privacyStore.blurCovers
    val privacyRequirePin: StateFlow<Boolean> = privacyStore.requirePin
    val privacyHasPin: StateFlow<Boolean> = privacyStore.hasPinFlow
    val privacyLockArmed: StateFlow<Boolean> = privacyStore.lockArmed
    private val isIncognito: Boolean get() = privacyStore.isIncognito

    // ------------------------------------------------------------ navigation
    val backStack = MutableStateFlow<List<Screen>>(listOf(Screen.Tab(MainTab.LIBRARY)))

    // ---------------------------------------------------- library / history
    val library = MutableStateFlow<List<TitleDto>>(emptyList())
    val libraryLoading = MutableStateFlow(false)
    val libraryError = MutableStateFlow<String?>(null)
    val history = MutableStateFlow<List<HistoryEntryDto>>(emptyList())
    val historyLoading = MutableStateFlow(false)

    // ------------------------------------------------------ library shelves (полки)
    /** v0.8.0: user-defined library shelves in the core order (sortOrder, name). */
    val categories = MutableStateFlow<List<CategoryDto>>(emptyList())
    /** v0.8.0: `titleKey -> [categoryId]` links for every stored shelf assignment (`category.list`). */
    val categoryAssignments = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Last `category.list` failure (`null` after a successful load); the UI never blocks on shelf loading. */
    val categoriesError = MutableStateFlow<String?>(null)

    // -------------------------------------------------- saved / canonical tags
    val savedSearches = MutableStateFlow<List<SavedSearchDto>>(emptyList())
    val tags = MutableStateFlow<List<TagInfo>>(emptyList())
    val tagsError = MutableStateFlow<String?>(null)

    // ------------------------------------------------------------------ search
    val searchState: StateFlow<SearchState> = coordinator.state
    val searchQuery = MutableStateFlow("")
    val searchFilter = MutableStateFlow(FilterDto())
    val searchScope = MutableStateFlow(SearchScope.PINNED)

    /** Progress of the deep background catalog indexer (active/phase/doneSources/totalSources/indexedTitles). */
    val catalogIndexState: StateFlow<CatalogIndexProgress> = catalogIndexer.state

    // ----------------------------------------------------------------- AI search
    /** Live AI search state (plan → catalog/live/web → synthesis) owned by [AppContainer.aiSearch]. */
    val aiState: StateFlow<AiSearchState> = container.aiSearch.state
    val aiConfig: StateFlow<AiConfig> = container.aiSearch.config
    val aiHistory: StateFlow<List<String>> = container.aiSearch.history

    // ---------------------------------------------------------------- AI curator
    /**
     * v0.9.0: ИИ-куратор «Что почитать дальше». Opt-in (prefs [PREF_AI_CURATOR_ENABLED], default false):
     * enabling only reads a valid persisted cache; the LLM is called exclusively by an explicit
     * [loadCurator] with `force = true` (the «Подобрать»/«Обновить» buttons in the Library card).
     */
    private val _aiCuratorEnabled = MutableStateFlow(readAiCuratorEnabled())
    val aiCuratorEnabled: StateFlow<Boolean> = _aiCuratorEnabled.asStateFlow()
    val curatorPicks = MutableStateFlow<List<CuratorPick>>(emptyList())
    val curatorLoading = MutableStateFlow(false)
    val curatorError = MutableStateFlow<String?>(null)
    /** `CuratorCache.createdAt` (epoch millis) of the picks currently shown; 0 when none. */
    val curatorUpdatedAt = MutableStateFlow(0L)
    private var curatorJob: Job? = null
    private val curatorSeq = AtomicInteger(0)

    // --------------------------------------------------- updates / title / etc
    val updates = MutableStateFlow(UpdatesState())
    val titleState = MutableStateFlow(TitleUiState())
    /** v0.9.0: «Статистика чтения» screen state (`core.statsOverview()`). */
    val statsState = MutableStateFlow(StatsUiState())

    /** v0.3.0: cross-source rating aggregates for current search results (title key → aggregate, count ≥ 2). */
    val searchRatings = MutableStateFlow<Map<String, RatingAggregateDto>>(emptyMap())
    private var searchRatingsJob: Job? = null

    /** Downloads visible in the current 18+ mode; adult tasks stay on disk but are hidden when 18+ is off. */
    val downloadsState: StateFlow<List<DownloadTask>> =
        combine(downloads.tasks, sources.adultEnabled, sources.state) { tasks, adult, srcState ->
            if (adult) {
                tasks
            } else {
                tasks.filter { task ->
                    val title = task.title
                    val contentOk = title?.let { !it.isAdultContent() } ?: true
                    contentOk && !srcState.isAdultSource(task.sourceId) &&
                        (title == null || !srcState.isAdultSource(title.sourceId))
                }
            }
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
        shouldPersist = { !isIncognito },
    )
    val readerState: StateFlow<ReaderUiState> = reader.state

    private var titleJob: Job? = null
    private var updatesJob: Job? = null
    private var inboxJob: Job? = null
    private var statsJob: Job? = null
    private var progressErrorShown = false
    private var catalogWasActive = false
    private var catalogHandledKey: Pair<Long, Int>? = null
    private var suppressIndexMessageOnce = false

    init {
        container.aiSearch.setPrivateMode(privacyStore.isIncognito)
        viewModelScope.launch { sources.load() }
        loadTags()
        refreshLibrary()
        refreshHistory()
        refreshSaved()
        observeCatalogIndexer()
        // Startup incremental refresh: after a full catalog exists, only refresh sources the user has read.
        viewModelScope.launch {
            delay(AUTO_REFRESH_START_DELAY_MS)
            autoRefreshReadSources()
        }
        viewModelScope.launch {
            val all = sources.defaultScopeAll.first()
            searchScope.value = if (all) SearchScope.ALL else SearchScope.PINNED
        }
        // The coordinator may transparently widen PINNED -> ALL when PINNED has no visible sources but enabled
        // sources exist (e.g. only unpinned 18+ sources are left); keep the scope chips in sync with it.
        viewModelScope.launch {
            coordinator.state.collect { st ->
                if (st.requestId != 0L && st.scope != searchScope.value) {
                    searchScope.value = st.scope
                }
            }
        }
        container.core.initError?.let { emit("Ядро недоступно: $it") }
        container.facadeError?.let { emit("Источники недоступны: $it") }
    }

    /**
     * Watches the deep catalog indexer: when a run finishes successfully, refresh the current search so
     * freshly indexed titles appear as cached catalog matches, and tell the user how many titles were added.
     * Searching never starts the indexer, so re-running the search cannot loop.
     */
    private fun observeCatalogIndexer() {
        viewModelScope.launch {
            catalogIndexer.state.collect { progress ->
                val wasActive = catalogWasActive
                catalogWasActive = progress.active
                val key = progress.lastIndexedAt to progress.indexedTitles
                if (catalogHandledKey == null) {
                    // First observation: remember what was already there before this ViewModel existed. If a run is
                    // already active, zero its count so its completion (active -> false) still notifies below.
                    catalogHandledKey = if (progress.active) (progress.lastIndexedAt to 0) else key
                    return@collect
                }
                if (progress.active) return@collect
                val finishedNow = wasActive
                val keyChanged = key != catalogHandledKey
                // Notify only a successful PHASE_DONE run: a cancelled/errored run must not show "Каталог обновлён".
                val completedOk = progress.phase == CatalogIndexer.PHASE_DONE
                if ((finishedNow || keyChanged) && progress.indexedTitles > 0 && completedOk) {
                    catalogHandledKey = key
                    val count = progress.indexedTitles
                    // Silent startup refresh: skip the snackbar, but still refresh the active search below.
                    val silent = suppressIndexMessageOnce
                    suppressIndexMessageOnce = false
                    if (!silent) emit("Каталог обновлён: +$count ${pluralTitles(count)}")
                    if (coordinator.state.value.requestId != 0L) {
                        runSearch(searchQuery.value, searchFilter.value, searchScope.value)
                    }
                } else {
                    // Remember idle states (including empty/failed runs) so they never trigger later.
                    catalogHandledKey = key
                    if (finishedNow || keyChanged) suppressIndexMessageOnce = false
                }
            }
        }
    }

    // ---------------------------------------------------------------- messages

    fun emit(text: String) {
        messages.trySend(UserMessage(text))
    }

    fun emitAction(text: String, actionLabel: String, onAction: () -> Unit) {
        messages.trySend(UserMessage(text, actionLabel, onAction))
    }

    // ------------------------------------------------------------ privacy mode

    /** Turns on incognito: nothing about reading/searching is persisted until [exitIncognito]. Never touches 18+. */
    fun enterIncognito() {
        if (privacyStore.isIncognito) return
        privacyStore.enterIncognito()
        container.aiSearch.setPrivateMode(true)
        // AI curator is unavailable in incognito: drop any in-flight request and picks currently on screen.
        cancelCuratorJob()
        curatorPicks.value = emptyList()
        curatorLoading.value = false
        curatorError.value = null
        curatorUpdatedAt.value = 0L
        emit("Режим инкогнито включён — история и прогресс не сохраняются")
    }

    /** Turns off incognito. Nothing was persisted while it was active; normal history/library stay untouched. */
    fun exitIncognito() {
        if (!privacyStore.isIncognito) return
        privacyStore.exitIncognito()
        container.aiSearch.setPrivateMode(false)
        // Restore cached curator picks (cache only — never calls the LLM) when the curator is enabled.
        if (_aiCuratorEnabled.value) loadCurator(force = false)
        emit("Инкогнито выключен")
    }

    fun setIncognitoBlurCovers(enabled: Boolean) {
        privacyStore.setBlurCovers(enabled)
    }

    /** Enables/disables PIN on return; enabling requires a stored PIN (use [setIncognitoPin] first). */
    fun setIncognitoRequirePin(enabled: Boolean) {
        if (enabled && !privacyStore.hasPin()) {
            emit("Сначала установите PIN")
            return
        }
        privacyStore.setRequirePin(enabled)
    }

    /** Sets a new 4-digit PIN; fails without writing when [pin] is not exactly 4 digits. */
    fun setIncognitoPin(pin: String): Result<Unit> {
        if (!privacyStore.setPin(pin)) {
            return Result.failure(IllegalArgumentException("PIN должен состоять из 4 цифр"))
        }
        emit("PIN установлен")
        return Result.success(Unit)
    }

    /** Removes the PIN hash and turns off "require PIN on return". */
    fun clearIncognitoPin() {
        privacyStore.clearPin()
        emit("PIN отключён")
    }

    fun verifyIncognitoPin(pin: String): Boolean = privacyStore.verifyPin(pin)

    /** Arms the PIN gate on ON_STOP (persisted so a fresh launch after backgrounding still asks for PIN). */
    fun armIncognitoLock() {
        privacyStore.armLock()
    }

    /** Clears the pending PIN gate after a successful unlock (or when PIN-on-return is disabled). */
    fun disarmIncognitoLock() {
        privacyStore.disarmLock()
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

    /** Opens the dedicated full-screen AI search route (existing Search stays untouched). */
    fun openAiSearch() {
        if (backStack.value.lastOrNull() is Screen.AiSearch) return
        backStack.value = backStack.value + Screen.AiSearch
    }

    /** v0.9.0: opens «Статистика чтения» and loads `stats.overview` from the core. */
    fun openStats() {
        val stack = backStack.value
        if (stack.lastOrNull() !is Screen.Stats) backStack.value = stack + Screen.Stats
        loadStats()
    }

    /** Loads `stats.overview` on [Dispatchers.IO]; keeps the previous overview on refresh errors. */
    fun loadStats() {
        statsJob?.cancel()
        statsJob = viewModelScope.launch {
            statsState.update { it.copy(loading = true, error = null) }
            try {
                // Make sure adult-source flags are known before asking the core to exclude hidden content.
                if (!sources.state.value.loaded) {
                    withTimeoutOrNull(2_000L) { sources.state.first { it.loaded || it.error != null } }
                }
                val adult = adultEnabled.value
                val adultSourceIds = if (adult) {
                    emptyList()
                } else {
                    sources.state.value.sources.filter { it.isAdult }.map { it.id }
                }
                val overview = withContext(Dispatchers.IO) {
                    core.statsOverview(includeAdult = adult, adultSourceIds = adultSourceIds)
                }
                statsState.value = StatsUiState(loading = false, error = null, overview = overview)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                statsState.update { it.copy(loading = false, error = t.friendlyMessage()) }
            }
        }
    }

    /**
     * v0.9.0: handles a tap on a new-chapter notification (cold start and warm `onNewIntent`).
     * Always opens the Updates tab; when the notification carried a `title_key` and the title is found in the
     * library, the updates inbox/feed or the core (and visible in the current 18+ mode), opens that title on
     * top of Updates. Unknown/hidden titles simply leave the user on the Updates tab; never throws.
     */
    fun handleNotificationIntent(intent: Intent) {
        try {
            val openTab = intent.getStringExtra(ChapterNotifier.EXTRA_OPEN_TAB)
            if (openTab != ChapterNotifier.EXTRA_OPEN_VALUE_UPDATES) return
            selectTab(MainTab.UPDATES)
            val titleKey = intent.getStringExtra(ChapterNotifier.EXTRA_TITLE_KEY)?.trim().orEmpty()
            if (titleKey.isEmpty()) return
            viewModelScope.launch {
                try {
                    // Wait (bounded) for the parser catalogue so adult-source flags are known before the
                    // visibility check on a cold start; otherwise an adult-source title could slip through.
                    if (!sources.state.value.loaded) {
                        withTimeoutOrNull(5_000L) { sources.state.first { it.loaded || it.error != null } }
                    }
                    val title = findTitleForKey(titleKey) ?: return@launch
                    val visible = adultEnabled.value ||
                        (!title.isAdultContent() && !sources.isAdultSource(title.sourceId))
                    if (visible) openTitle(title, MainTab.UPDATES)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    // Stay on the Updates tab.
                }
            }
        } catch (_: Throwable) {
            // A malformed intent must never crash the app.
        }
    }

    private suspend fun findTitleForKey(key: String): TitleDto? {
        library.value.firstOrNull { it.key == key }?.let { return it }
        updates.value.inbox.firstOrNull { it.title.key == key }?.let { return it.title }
        updates.value.items.firstOrNull { it.key == key }?.let { return it }
        return try {
            withContext(Dispatchers.IO) {
                core.updatesList().firstOrNull { it.title.key == key }?.title
                    ?: core.libraryList().firstOrNull { it.key == key }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
    }

    /** Opens AI settings from the AI screen; cancels any in-flight AI request first. */
    fun openAiSearchSettings() {
        container.aiSearch.resetToIdle(keepQuery = true)
        openSettings()
    }

    fun back() {
        val stack = backStack.value
        val top = stack.lastOrNull() ?: return
        // Leaving the AI screen cancels its in-flight LLM/web/source calls and returns to the hero input.
        if (top is Screen.AiSearch) container.aiSearch.resetToIdle(keepQuery = true)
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

    /** Applies the language picked in onboarding: syncs the Sources filter and enables verified sources. */
    fun applyOnboardingLanguage(language: String) {
        val normalized = com.mangalume.reader.lang.normalizeSearchLanguage(language)
        if (normalized == com.mangalume.reader.lang.LANGUAGE_ALL) {
            setLanguageFilter(null)
        } else {
            setLanguageFilter(normalized)
            if (normalized != com.mangalume.reader.lang.LANGUAGE_RU) enableLanguage(normalized)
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
            // Shelves and title links refresh in the same pass so shelf chips never show stale membership.
            loadCategories()
            // Keep shown curator picks in sync with the refreshed library (cache-only, never calls the LLM).
            syncCuratorCacheIfIdle()
        }
    }

    fun addToLibrary(title: TitleDto, silent: Boolean = false) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit("В инкогнито библиотека не изменяется")
            return
        }
        library.value = listOf(title) + library.value.filter { it.key != title.key }
        updates.update { it.copy(signature = "") }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.libraryAdd(title) }
                indexTitlesQuietly(title)
                if (!silent) emit("Добавлено в библиотеку")
                syncCuratorCacheIfIdle()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                library.value = library.value.filter { it.key != title.key }
                emit("Не удалось добавить в библиотеку: ${t.friendlyMessage()}")
            }
        }
    }

    fun removeFromLibrary(title: TitleDto, offerUndo: Boolean = true) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit("В инкогнито библиотека не изменяется")
            return
        }
        val prev = library.value
        library.value = prev.filter { it.key != title.key }
        updates.update { it.copy(signature = "") }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.libraryRemove(title.key) }
                // The core drops the title's shelf links together with the library row; mirror that locally.
                categoryAssignments.update { it - title.key }
                syncCuratorCacheIfIdle()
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

    /**
     * Best-effort catalog index upsert; never lets indexing failures break user flows.
     * Uses `preserveEnriched = true`: these are card-like rows from live search/details/library, so an existing
     * deep-indexed or AI-enriched row (description, tags, rating) must never be replaced by the sparse card.
     */
    private suspend fun indexTitlesQuietly(vararg titles: TitleDto) {
        // Incognito: viewed/searched titles are never written into the local catalog either.
        if (isIncognito) return
        val clean = titles.filter { it.key.isNotBlank() }
        if (clean.isEmpty()) return
        try {
            withContext(Dispatchers.IO) { core.catalogIndex(clean, preserveEnriched = true) }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
        }
    }

    fun toggleLibrary(title: TitleDto) {
        if (library.value.any { it.key == title.key }) removeFromLibrary(title) else addToLibrary(title)
    }

    // ------------------------------------------------------ library shelves (полки)

    /**
     * v0.8.0: loads shelves + `titleKey -> [categoryId]` links from the core (`category.list`) on
     * [Dispatchers.IO]. Keeps the previous state and records [categoriesError] silently on failure.
     */
    suspend fun loadCategories() {
        try {
            val response = withContext(Dispatchers.IO) { core.categoryList() }
            applyCategoryList(response)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            categoriesError.value = t.friendlyMessage()
        }
    }

    private fun applyCategoryList(response: CategoryListResponse) {
        categories.value = response.categories
        categoryAssignments.value = response.assignments
        categoriesError.value = null
    }

    /**
     * Runs a shelf mutation on [Dispatchers.IO], then reloads the authoritative `category.list` snapshot
     * so the local copy matches the core (ordering, trimmed names, ignored unknown ids). Core validation
     * errors (blank/duplicate name, >60 chars, >100 shelves) come back as [Result.failure] carrying the
     * Russian core message, so the UI can show it inline inside the dialog.
     */
    private suspend fun <T> categoryMutation(block: suspend () -> T): Result<T> {
        return try {
            withContext(Dispatchers.IO) {
                val value = block()
                try {
                    applyCategoryList(core.categoryList())
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    // The mutation itself succeeded; the next refresh reconciles the local snapshot.
                }
                Result.success(value)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** Creates a shelf (`category.upsert`, no id); [onResult] runs on Main with the created shelf or the core error. */
    fun createCategory(name: String, onResult: (Result<CategoryDto>) -> Unit = {}) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit(LIBRARY_LOCKED_MESSAGE)
            onResult(Result.failure(IllegalStateException(LIBRARY_LOCKED_MESSAGE)))
            return
        }
        viewModelScope.launch {
            val result = categoryMutation { core.categoryUpsert(id = null, name = name) }
            onResult(result)
            if (result.isSuccess) syncCuratorCacheIfIdle()
        }
    }

    /** Renames the shelf [id]; [onResult] runs on Main with the updated shelf or the core error (blank/duplicate). */
    fun renameCategory(id: String, name: String, onResult: (Result<CategoryDto>) -> Unit = {}) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit(LIBRARY_LOCKED_MESSAGE)
            onResult(Result.failure(IllegalStateException(LIBRARY_LOCKED_MESSAGE)))
            return
        }
        viewModelScope.launch {
            val result = categoryMutation { core.categoryUpsert(id = id, name = name) }
            onResult(result)
            if (result.isSuccess) syncCuratorCacheIfIdle()
        }
    }

    /** Deletes the shelf [id]; titles stay in the library, only their links to that shelf are dropped. */
    fun deleteCategory(id: String, onResult: (Result<Boolean>) -> Unit = {}) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit(LIBRARY_LOCKED_MESSAGE)
            onResult(Result.failure(IllegalStateException(LIBRARY_LOCKED_MESSAGE)))
            return
        }
        viewModelScope.launch {
            val result = categoryMutation { core.categoryDelete(id) }
            if (result.isSuccess) {
                // Mirror the cascade locally in case the post-mutation reload failed.
                categories.update { prev -> prev.filterNot { it.id == id } }
                categoryAssignments.update { map ->
                    map.mapValues { (_, ids) -> ids.filter { it != id } }.filterValues { it.isNotEmpty() }
                }
            }
            onResult(result)
            if (result.isSuccess) syncCuratorCacheIfIdle()
        }
    }

    /**
     * Replaces the set of shelves of [titleKey] (`category.assign`; empty set clears). Optimistically
     * updates [categoryAssignments] so toggle chips respond immediately and restores just that title's
     * previous entry if the core call fails; [onResult] on Main receives the failure for inline display.
     */
    fun setTitleCategories(titleKey: String, categoryIds: Set<String>, onResult: (Result<Unit>) -> Unit = {}) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit(LIBRARY_LOCKED_MESSAGE)
            onResult(Result.failure(IllegalStateException(LIBRARY_LOCKED_MESSAGE)))
            return
        }
        val key = titleKey.trim()
        if (key.isEmpty()) {
            onResult(Result.failure(IllegalArgumentException("Не указан ключ тайтла")))
            return
        }
        val requested = categoryIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val previousIds = categoryAssignments.value[key]
        categoryAssignments.update { map ->
            if (requested.isEmpty()) map - key else map + (key to requested)
        }
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val response = core.categoryAssign(key, requested)
                    categoryAssignments.update { map ->
                        val storedKey = response.titleKey.ifBlank { key }
                        val storedIds = response.categoryIds
                        if (storedIds.isEmpty()) map - storedKey else map + (storedKey to storedIds)
                    }
                }
                Result.success(Unit)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                categoryAssignments.update { map ->
                    if (previousIds == null) map - key else map + (key to previousIds)
                }
                Result.failure(t)
            }
            onResult(result)
            if (result.isSuccess) syncCuratorCacheIfIdle()
        }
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
            // Reading history is part of the curator taste profile: re-validate cached picks (no LLM call).
            syncCuratorCacheIfIdle()
        }
    }

    fun recordProgress(title: TitleDto, chapter: ChapterDto, page: Int, totalPages: Int, finished: Boolean) {
        // Incognito: no history row, no read mark, no in-memory history leak after exit.
        if (!PrivacyPolicy.shouldPersistProgress(isIncognito)) return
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
        if (finished) {
            // Reaching the last page persists the read mark immediately (optimistic UI below).
            titleState.update { st ->
                if (st.key == title.key) st.copy(readChapterKeys = st.readChapterKeys + chapter.key) else st
            }
        }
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
            if (finished) {
                try {
                    withContext(Dispatchers.IO) { core.readSet(title.key, chapter.key, true) }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun deleteHistoryEntry(titleKey: String) {
        if (isIncognito) {
            emit("В инкогнито история не изменяется")
            return
        }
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
        if (isIncognito) {
            emit("В инкогнито история не изменяется")
            return
        }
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
        if (!PrivacyPolicy.shouldPersistSavedSearches(isIncognito)) {
            emit("В инкогнито поиски не сохраняются")
            return
        }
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
        if (!PrivacyPolicy.shouldPersistSavedSearches(isIncognito)) {
            emit("В инкогнито сохранённые поиски не изменяются")
            return
        }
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
        // One-time, non-blocking deep catalog build once the sources are loaded and the user opens Search.
        if (!container.prefs.getBoolean(PREF_AUTO_CATALOG, false)) {
            viewModelScope.launch {
                if (!sources.state.value.loaded) {
                    withTimeoutOrNull(10_000L) { sources.state.first { it.loaded || it.error != null } }
                }
                // A startup incremental refresh (or manual run) may be using the indexer right now: wait for it
                // (bounded) so the one-time full build is neither mistaken for "already indexed" nor dropped.
                if (catalogIndexState.value.active) {
                    withTimeoutOrNull(INCREMENTAL_WAIT_MS) { catalogIndexState.first { !it.active } }
                }
                maybeAutoBuildCatalog()
            }
        }
    }

    /**
     * Starts the one-time full catalog index after the sources load, unless [PREF_AUTO_CATALOG] is already set
     * (full build already launched or cancelled earlier), English is the active language filter, an indexer run
     * is still active, or a full index already exists according to per-source SQLite metadata
     * (`indexStatus().any { lastFullAt > 0 }`). An incremental refresh of read sources does NOT count as a full
     * index (`lastFullAt` stays 0), so it can never cause the one-time full build to be skipped. When busy,
     * returns without consuming the one-time pref so a later Search tab entry can still run it.
     */
    private suspend fun maybeAutoBuildCatalog() {
        if (container.prefs.getBoolean(PREF_AUTO_CATALOG, false)) return
        val srcState = sources.state.value
        if (!srcState.loaded) return
        val lang = languageFilter.value
        if (lang == "en") return
        if (catalogIndexState.value.active) return
        val fullIndexExists = try {
            withContext(Dispatchers.IO) { core.indexStatus().any { it.lastFullAt > 0L } }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        }
        if (fullIndexExists) {
            container.prefs.edit().putBoolean(PREF_AUTO_CATALOG, true).apply()
            return
        }
        // Mark before starting so a failed, cancelled or empty full build never retries on every tab entry.
        container.prefs.edit().putBoolean(PREF_AUTO_CATALOG, true).apply()
        buildCatalogIndex(lang ?: "ru")
    }

    /**
     * Builds the local deep catalog index over healthy sources visible in the current 18+ mode, restricted to
     * [language] (null = all languages, default "ru"). Uses the active include-tags plus [DEFAULT_INDEX_TAGS].
     */
    fun buildCatalogIndex(language: String? = "ru") {
        val srcState = sources.state.value
        if (!srcState.loaded) {
            emit("Список источников ещё загружается")
            return
        }
        val lang = normalizeLanguageFilter(language)
        val selected = srcState.visibleSources(adultEnabled.value)
            .filter { !it.isBroken && healthStore.isHealthy(it.id) && (lang == null || it.languageCode() == lang) }
        if (selected.isEmpty()) {
            emit("Нет проверенных источников для каталога")
            return
        }
        val tagIds = (searchFilter.value.includeTags + DEFAULT_INDEX_TAGS).distinct()
        try {
            val started = catalogIndexer.start(selected, deep = true, tagIds = tagIds)
            if (started) {
                // An explicit full build also satisfies the one-time auto build.
                container.prefs.edit().putBoolean(PREF_AUTO_CATALOG, true).apply()
                emit("Индексация каталога: ${selected.size} ${pluralSources(selected.size)}")
            } else {
                emit("Индексация каталога уже идёт")
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            emit("Не удалось запустить индексацию: ${t.friendlyMessage()}")
        }
    }

    /**
     * Refreshes the catalog: incrementally (2 newest pages per source) when any selected source already has a
     * full index, otherwise a full deep build. [forceFull] always runs the deep rebuild (e.g. "Пересобрать").
     */
    fun refreshCatalogIndex(language: String? = "ru", forceFull: Boolean = false) {
        val srcState = sources.state.value
        if (!srcState.loaded) {
            emit("Список источников ещё загружается")
            return
        }
        val lang = normalizeLanguageFilter(language)
        val selected = srcState.visibleSources(adultEnabled.value)
            .filter { !it.isBroken && healthStore.isHealthy(it.id) && (lang == null || it.languageCode() == lang) }
        if (selected.isEmpty()) {
            emit("Нет проверенных источников для каталога")
            return
        }
        val tagIds = (searchFilter.value.includeTags + DEFAULT_INDEX_TAGS).distinct()
        try {
            val started = catalogIndexer.startRefreshOrFull(selected, tagIds = tagIds, forceFull = forceFull)
            if (started) {
                container.prefs.edit().putBoolean(PREF_AUTO_CATALOG, true).apply()
                emit(
                    (if (forceFull) "Пересборка каталога: " else "Обновление каталога: ") +
                        "${selected.size} ${pluralSources(selected.size)}"
                )
            } else {
                emit("Индексация каталога уже идёт")
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            emit("Не удалось запустить индексацию: ${t.friendlyMessage()}")
        }
    }

    /** Stops an in-flight deep catalog indexing pass; already indexed titles stay in the catalog. */
    fun cancelCatalogIndex() {
        try {
            catalogIndexer.cancel()
        } catch (_: Throwable) {
        }
    }

    /** Stops the active live source search and keeps already found items on screen. */
    fun cancelSearch() {
        coordinator.cancel()
    }

    /**
     * Incremental startup refresh of the catalog: only sources that contain titles from the user's reading
     * history are refreshed (`deep = false`, up to two latest pages per source). Runs at most once per app
     * process, is throttled across launches via [PREF_AUTO_REFRESH_AT] (15 min), skips when the indexer is busy
     * (without touching the throttle), filters sources by loaded/healthy/enabled/18+ state (no language filter),
     * caps at [AUTO_REFRESH_MAX_SOURCES] most recent distinct sources, and never crashes startup. The completion
     * is silent (no snackbar) but still refreshes an already started search.
     */
    fun autoRefreshReadSources() {
        if (autoRefreshProcessHandled) return
        autoRefreshProcessHandled = true
        viewModelScope.launch { runAutoRefreshReadSources() }
    }

    private suspend fun runAutoRefreshReadSources() {
        try {
            val now = System.currentTimeMillis()
            val last = container.prefs.getLong(PREF_AUTO_REFRESH_AT, 0L)
            if (last > 0L && now >= last && now - last < AUTO_REFRESH_MIN_INTERVAL_MS) return
            if (!sources.state.value.loaded) {
                withTimeoutOrNull(10_000L) { sources.state.first { it.loaded || it.error != null } }
            }
            if (!sources.state.value.loaded) return
            // If a full-index build or another run is already active, skip this launch without marking throttle.
            if (catalogIndexer.state.value.active) return
            val entries = try {
                withContext(Dispatchers.IO) { core.historyList(50) }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyList()
            }
            val historySourceIds = entries.map { it.title.sourceId }.filter { it.isNotBlank() }
            if (historySourceIds.isEmpty()) return
            val srcState = sources.state.value
            val adult = adultEnabled.value
            val selected = selectReadRefreshSources(
                historySourceIds = historySourceIds,
                sources = srcState.sources,
                enabledIds = srcState.enabledIds,
                isHealthy = { healthStore.isHealthy(it) },
                adultAllowed = { adult || !it.isAdult },
                max = AUTO_REFRESH_MAX_SOURCES,
            )
            if (selected.isEmpty()) return
            if (catalogIndexer.state.value.active) return
            suppressIndexMessageOnce = true
            val started = try {
                catalogIndexer.start(selected, deep = false)
            } catch (c: CancellationException) {
                suppressIndexMessageOnce = false
                throw c
            } catch (_: Throwable) {
                suppressIndexMessageOnce = false
                false
            }
            if (started) {
                container.prefs.edit().putLong(PREF_AUTO_REFRESH_AT, System.currentTimeMillis()).apply()
            } else {
                suppressIndexMessageOnce = false
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // Startup refresh is best-effort and must never crash or block the app.
        }
    }

    fun runSearch(
        query: String = searchQuery.value,
        filter: FilterDto = searchFilter.value,
        scope: SearchScope = searchScope.value,
    ) {
        val adult = adultEnabled.value
        val srcState = sources.state.value
        // Same PINNED -> ALL fallback as the coordinator, applied synchronously when sources are already loaded
        // so the scope chips immediately show the scope that is actually searched.
        val effectiveScope = if (srcState.loaded) {
            resolveScopeSources(
                selectedScope = scope,
                pinnedVisible = srcState.pinnedVisible(adult),
                allVisible = srcState.enabledVisible(adult),
            ).effectiveScope
        } else {
            scope
        }
        if (effectiveScope != scope) searchScope.value = effectiveScope
        coordinator.start(query, filter.sanitized(adult), effectiveScope)
    }

    /** Switches the persisted search language to "all" and re-runs the current search (fallback notice action). */
    fun searchAllLanguages() {
        LanguagePreferences.setSearchLanguage(container.prefs, LANGUAGE_ALL)
        refreshSearchIfPresent()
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
        val adult = adultEnabled.value
        withContext(Dispatchers.IO) {
            // includeAdult keeps the preview count consistent with the adult filter applied by search.
            core.catalogSearch(
                query = query.trim(),
                filter = filter.sanitized(adult),
                limit = 1,
                includeAdult = adult,
            ).total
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

    /**
     * v0.9.0: opens the Search tab filtered to one canonical genre tag (clickable genre chips on the title
     * screen). Adult-only tags are rejected while 18+ is off; the current search scope is kept.
     */
    fun searchByTag(tagId: String) {
        val id = tagId.trim()
        if (id.isEmpty()) return
        if (!adultEnabled.value && id.lowercase(Locale.ROOT) in ADULT_FILTER_TAG_IDS) {
            emit("Жанр 18+ скрыт: включите контент 18+ в настройках")
            return
        }
        val filter = FilterDto(includeTags = listOf(id)).sanitized(adultEnabled.value)
        if (filter.includeTags.isEmpty()) return
        backStack.value = listOf(Screen.Tab(MainTab.SEARCH))
        searchQuery.value = ""
        searchFilter.value = filter
        runSearch("", filter, searchScope.value)
    }

    // ---------------------------------------------------------------- AI search

    /** Starts (or restarts) the agent-style AI search for [query]; respects 18+ and language settings. */
    fun runAiSearch(query: String, forceRefresh: Boolean = false) {
        container.aiSearch.search(
            rawQuery = query,
            adultAllowed = adultEnabled.value,
            language = LanguagePreferences.searchSettings(container.prefs).language,
            forcePlanRefresh = forceRefresh,
            providedTags = tags.value,
        )
    }

    fun cancelAiSearch() {
        container.aiSearch.cancel()
    }

    /** «Изменить запрос»: back to the hero input, keeping the last query for editing. */
    fun resetAiToIdle(keepQuery: Boolean = true) {
        container.aiSearch.resetToIdle(keepQuery)
    }

    fun removeAiHistory(query: String) {
        container.aiSearch.removeHistory(query)
    }

    fun clearAiHistory() {
        container.aiSearch.clearHistory()
    }

    /** Persists AI settings (empty/default values fall back to BuildConfig defaults). */
    fun saveAiConfig(config: AiConfig) {
        container.aiSearch.updateConfig(config)
        emit("Настройки ИИ сохранены")
    }

    fun resetAiConfig() {
        container.aiSearch.resetConfigToDefaults()
        emit("Настройки ИИ сброшены к значениям по умолчанию")
    }

    /** Checks the given draft config (base URL / key / model) against GET /models with a tiny-chat fallback. */
    suspend fun testAiConnection(config: AiConfig): AiConnectionCheck = container.aiSearch.testConnection(config)

    // ---------------------------------------------------------------- AI curator

    private fun readAiCuratorEnabled(): Boolean = runCatching {
        container.prefs.getBoolean(PREF_AI_CURATOR_ENABLED, false)
    }.getOrDefault(false)

    /** Persists the opt-in flag; disabling cancels in-flight work and clears the screen state (cache is kept). */
    fun setAiCuratorEnabled(enabled: Boolean) {
        val current = _aiCuratorEnabled.value
        if (current != enabled) {
            container.prefs.edit().putBoolean(PREF_AI_CURATOR_ENABLED, enabled).apply()
            _aiCuratorEnabled.value = enabled
        }
        if (!enabled) {
            cancelCuratorJob()
            curatorPicks.value = emptyList()
            curatorLoading.value = false
            curatorError.value = null
            curatorUpdatedAt.value = 0L
        } else {
            // Cache-only: enabling shows valid cached picks if any; the LLM runs only on an explicit refresh.
            loadCurator(force = false)
        }
    }

    /**
     * Loads curator picks.
     * - `force = false`: cache-only. Never calls the LLM; validates the persisted cache against the current
     *   taste profile hash, 18+ mode, language and 7-day TTL, and clears stale picks otherwise.
     * - `force = true`: explicit user action («Подобрать»/«Обновить»): builds the profile and calls the LLM
     *   via [AiCurator.refresh]. Blocked in incognito and when the AI config is not configured.
     */
    fun loadCurator(force: Boolean = false) {
        if (!_aiCuratorEnabled.value) {
            clearCuratorState()
            return
        }
        if (privacyStore.isIncognito) {
            cancelCuratorJob()
            curatorPicks.value = emptyList()
            curatorLoading.value = false
            curatorUpdatedAt.value = 0L
            curatorError.value = "В инкогнито ИИ-куратор недоступен"
            return
        }
        val adult = adultEnabled.value
        val adultSourceIds = curatorAdultSourceIds(adult)
        // Hidden 18+ titles/sources/shelves must never reach buildCuratorProfile (and thus the LLM prompt).
        val visibleLibrary = curatorVisibleLibrary(adult, adultSourceIds)
        if (visibleLibrary.isEmpty()) {
            clearCuratorState()
            return
        }
        val language = LanguagePreferences.searchSettings(container.prefs).language
        val visibleCategories = if (adult) {
            categories.value
        } else {
            curatorVisibleShelves(visibleLibrary)
        }
        val profile = buildCuratorProfile(
            library = visibleLibrary,
            history = history.value,
            categories = visibleCategories,
            adultAllowed = adult,
            language = language,
            adultSourceIds = adultSourceIds,
        )
        if (!force) {
            // Do not disturb an in-flight explicit refresh: its result (or error) owns the state.
            if (curatorLoading.value && curatorJob?.isActive == true) return
            val cache = runCatching { container.aiCurator.cached(adult, language, adultSourceIds) }.getOrNull()
                ?.takeIf { it.profileHash == curatorProfileHash(profile) }
            if (cache != null) {
                curatorPicks.value = cache.picks
                curatorUpdatedAt.value = cache.createdAt
                curatorError.value = if (cache.picks.isEmpty()) AiCurator.EMPTY_HINT else null
            } else {
                curatorPicks.value = emptyList()
                curatorUpdatedAt.value = 0L
                curatorError.value = null
            }
            return
        }
        if (!container.aiSearch.config.value.isConfigured) {
            cancelCuratorJob()
            curatorLoading.value = false
            curatorError.value = "ИИ не настроен: укажите ключ в настройках ИИ"
            return
        }
        cancelCuratorJob()
        val seq = curatorSeq.incrementAndGet()
        curatorLoading.value = true
        curatorError.value = null
        curatorJob = viewModelScope.launch {
            try {
                val result = container.aiCurator.refresh(profile, adultSourceIds = adultSourceIds)
                if (seq != curatorSeq.get()) return@launch
                val cache = result.getOrNull()
                if (result.isSuccess && cache != null) {
                    if (_aiCuratorEnabled.value && !privacyStore.isIncognito && adultEnabled.value == adult) {
                        curatorPicks.value = cache.picks
                        curatorUpdatedAt.value = cache.createdAt
                        curatorError.value = if (cache.picks.isEmpty()) AiCurator.EMPTY_HINT else null
                    }
                } else {
                    val failure = result.exceptionOrNull()
                    curatorError.value = failure?.message?.takeIf { it.isNotBlank() }
                        ?: "Не удалось получить рекомендации"
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (seq == curatorSeq.get()) {
                    curatorError.value = t.message?.takeIf { it.isNotBlank() } ?: "Не удалось получить рекомендации"
                }
            } finally {
                if (seq == curatorSeq.get()) curatorLoading.value = false
            }
        }
    }

    /** Explicit «Подобрать»/«Обновить»: calls the LLM with the current taste profile. */
    fun refreshCurator() {
        loadCurator(force = true)
    }

    /** Deletes the persisted curator cache and clears the screen state. */
    fun clearCurator() {
        cancelCuratorJob()
        runCatching { container.aiCurator.clearCache() }
        curatorPicks.value = emptyList()
        curatorLoading.value = false
        curatorError.value = null
        curatorUpdatedAt.value = 0L
    }

    private fun cancelCuratorJob() {
        curatorSeq.incrementAndGet()
        curatorJob?.cancel()
        curatorJob = null
    }

    private fun clearCuratorState() {
        cancelCuratorJob()
        curatorPicks.value = emptyList()
        curatorLoading.value = false
        curatorError.value = null
        curatorUpdatedAt.value = 0L
    }

    /** Adult source ids known from the loaded parser catalogue; empty when 18+ mode is on. */
    private fun curatorAdultSourceIds(adultAllowed: Boolean): Set<String> =
        if (adultAllowed) emptySet()
        else sources.state.value.sources.asSequence().filter { it.isAdult }.map { it.id }.toSet()

    private fun curatorVisibleLibrary(adultAllowed: Boolean, adultSourceIds: Set<String>): List<TitleDto> =
        if (adultAllowed) library.value
        else library.value.filter { isCuratorTitleVisible(it, adultAllowed = false, adultSourceIds = adultSourceIds) }

    /** While 18+ is off, only shelves linked to at least one visible library title are sent to the curator. */
    private fun curatorVisibleShelves(visibleLibrary: List<TitleDto>): List<CategoryDto> {
        if (visibleLibrary.isEmpty()) return emptyList()
        val visibleKeys = visibleLibrary.asSequence().map { it.key }.toSet()
        val visibleShelfIds = categoryAssignments.value.asSequence()
            .filter { it.key in visibleKeys }
            .flatMap { it.value.asSequence() }
            .toSet()
        return categories.value.filter { it.id in visibleShelfIds }
    }

    /** Re-validates persisted picks against the refreshed library/history without calling the LLM. */
    private fun syncCuratorCacheIfIdle() {
        if (!_aiCuratorEnabled.value) return
        if (curatorLoading.value && curatorJob?.isActive == true) return
        loadCurator(force = false)
    }

    override fun onCleared() {
        cancelCuratorJob()
        container.aiSearch.setPrivateMode(false)
        container.aiSearch.cancel()
        super.onCleared()
    }

    // ----------------------------------------------------------------- sources

    private fun onSourcesChanged() {
        updates.update { it.copy(signature = "") }
        // Never leave stale search results (or a stale "no sources" message) after enabled/pinned/adult source
        // changes: if a search is already on screen, re-run it with the new source set.
        refreshSearchIfPresent()
    }

    /** Re-runs the current search only when one has already been started; no-op before the first search. */
    private fun refreshSearchIfPresent() {
        if (shouldRefreshSearchOnSourcesChanged(coordinator.state.value.requestId)) {
            runSearch(searchQuery.value, searchFilter.value, searchScope.value)
        }
    }

    fun setSourceEnabled(id: String, enabled: Boolean) {
        sources.setEnabled(id, enabled)
        onSourcesChanged()
    }

    fun toggleSourcePinned(id: String) {
        sources.togglePinned(id)
        onSourcesChanged()
    }

    /** Enables only healthy sources (audit-verified or proven by live successes) for the current language/18+ mode. */
    fun enableAllSources() {
        sources.enableAll()
        onSourcesChanged()
    }

    /** Legacy advanced action: enables every non-broken source including unverified ones. */
    fun enableAllIncludingUnverified() {
        sources.enableAllIncludingUnverified()
        onSourcesChanged()
    }

    /** Clears runtime health stats (failures, cooldown, latency) for one source; verified ids stay verified. */
    fun resetSourceHealth(sourceId: String) {
        healthStore.resetSource(sourceId)
        emit("Здоровье источника сброшено")
        refreshSearchIfPresent()
    }

    /** Clears runtime health stats for every source (verified seed is kept). */
    fun resetAllSourceHealth() {
        healthStore.resetAll()
        emit("Здоровье источников сброшено")
        refreshSearchIfPresent()
    }

    /** Whether the source is currently healthy/searchable; collect [sourceHealth] for recomposition. */
    fun isSourceHealthy(sourceId: String): Boolean = healthStore.isHealthy(sourceId)

    /** Number of enabled visible sources that are healthy right now. */
    fun enabledHealthyCount(): Int = sources.enabledHealthyCount()

    /** Filters the Sources screen and scopes "Включить все" to a single language; null = all languages. */
    fun setLanguageFilter(code: String?) {
        sources.setLanguageFilter(code)
    }

    /** Selects a language, enables its healthy sources and pins verified defaults for it. */
    fun enableLanguage(code: String) {
        sources.enableLanguage(code)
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
        // 18+ mode is part of the curator taste profile (hash includes adultAllowed): drop picks/errors and
        // cancel any in-flight request; nothing auto-calls the LLM (the user refreshes on demand).
        cancelCuratorJob()
        curatorPicks.value = emptyList()
        curatorLoading.value = false
        curatorError.value = null
        curatorUpdatedAt.value = 0L
        val sanitized = searchFilter.value.sanitized(enabled)
        searchFilter.value = sanitized
        if (coordinator.state.value.requestId != 0L) {
            runSearch(searchQuery.value, sanitized, searchScope.value)
        }
        if (!enabled) {
            // Stop any in-flight feed that could still publish adult titles, and leave adult-only screens.
            updatesJob?.cancel()
            inboxJob?.cancel()
            container.aiSearch.onAdultDisabled()
            // Privacy gate: drop a curator cache created in 18+ mode (or unreadable).
            container.aiCurator.onAdultDisabled()
            // Posted chapter notifications may contain adult titles (even neutral ones reveal activity):
            // clear them when 18+ is turned off; the checker also excludes adult titles on future runs.
            runCatching { ChapterNotifier.cancelAll(app) }
            if (backStack.value.lastOrNull() is Screen.Stats) loadStats()
            val top = backStack.value.lastOrNull()
            val adultDetailOpen = (top is Screen.Title && (top.title.isAdultContent() || titleState.value.title?.isAdultContent() == true)) ||
                (top is Screen.Reader && titleState.value.title?.isAdultContent() == true)
            if (adultDetailOpen) {
                backStack.value = listOf(Screen.Tab(MainTab.LIBRARY))
                titleState.value = TitleUiState()
            } else {
                titleState.update { st ->
                    st.copy(
                        similar = st.similar.filter { !it.isAdultContent() && !sources.isAdultSource(it.sourceId) },
                        alternatives = st.alternatives.filter { !it.isAdultContent() && !sources.isAdultSource(it.sourceId) },
                    )
                }
            }
            // Disk cache clearing can touch hundreds of files: never block the main thread on it.
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { container.clearImageCache() }
            }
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
                inbox = filterInboxItems(st.inbox, adult = false),
                inboxLoading = false,
                inboxError = null,
                inboxChecked = 0,
                inboxTotal = 0,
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
        // Library keys are part of the signature so adding/removing a title triggers a fresh inbox check.
        val librarySig = library.value.joinToString(",") { it.key }
        val sig = selected.joinToString("|") { it.id } + "#" + adult + "#" + s.sources.size + "#" + librarySig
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
        inboxJob?.cancel()
        updatesJob = viewModelScope.launch {
            withTimeoutOrNull(15_000L) { sources.state.first { it.loaded || it.error != null } }
            val (selected, sig) = updateSelection()
            val prevInbox = updates.value.inbox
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
                    inbox = prevInbox,
                    inboxLoading = false,
                    inboxError = null,
                )
                return@launch
            }
            val adult = adultEnabled.value
            updates.value = UpdatesState(
                loading = true,
                loadedOnce = true,
                perSource = selected.map { UpdatesSourceState(it.id, it.name.ifBlank { it.id }, UpdateSourceStatus.QUEUED) },
                signature = sig,
                inbox = prevInbox,
                inboxLoading = true,
                inboxError = null,
                inboxChecked = 0,
                inboxTotal = 0,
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
                // 1) Latest feed from the selected sources (max 4 concurrent).
                launch {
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
                    // Runs after all feed source jobs above have completed (structured concurrency).
                    publish(loading = false, loadedAt = System.currentTimeMillis())
                }
                // 2) Library inbox: snapshot chapters for a bounded set of library titles, in parallel.
                launch {
                    try {
                        syncLibraryInbox()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        updates.update { st ->
                            st.copy(
                                inboxLoading = false,
                                inboxError = "Не удалось проверить библиотеку: ${t.friendlyMessage()}",
                            )
                        }
                    }
                }
            }
        }
    }

    /** Retry hook for the inbox card; refreshes only the library inbox without reloading the feed. */
    fun refreshLibraryInbox() {
        if (inboxJob?.isActive == true || updates.value.inboxLoading) return
        if (!sources.state.value.loaded) {
            loadUpdates()
            return
        }
        inboxJob = viewModelScope.launch {
            try {
                syncLibraryInbox()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                updates.update { st ->
                    st.copy(inboxLoading = false, inboxError = "Не удалось проверить библиотеку: ${t.friendlyMessage()}")
                }
            }
        }
    }

    /** Acknowledges all new chapters of one library title and removes it from the inbox. */
    fun ackInboxItem(titleKey: String) {
        if (isIncognito) {
            emit("В инкогнито обновления не изменяются")
            return
        }
        val prev = updates.value.inbox
        if (prev.none { it.title.key == titleKey }) return
        updates.update { st -> st.copy(inbox = st.inbox.filterNot { it.title.key == titleKey }) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.updatesAck(titleKey) }
                val fresh = try {
                    withContext(Dispatchers.IO) { core.updatesList() }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                if (fresh != null) {
                    updates.update { st -> st.copy(inbox = filterInboxItems(fresh, adultEnabled.value)) }
                }
                emit("Отмечено")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                updates.update { st -> st.copy(inbox = prev) }
                emit("Не удалось отметить: ${t.friendlyMessage()}")
            }
        }
    }

    private fun filterInboxItems(items: List<UpdatesInboxItem>, adult: Boolean): List<UpdatesInboxItem> = items.filter { item ->
        val title = item.title
        title.key.isNotBlank() && item.newChapters.isNotEmpty() &&
            (adult || (!title.isAdultContent() && !sources.isAdultSource(title.sourceId)))
    }

    /**
     * Snapshots chapters for up to [MAX_INBOX_TITLES] visible library titles (3 at a time, overall
     * budget [INBOX_BUDGET_MS]) and records newly appeared chapters in the core inbox. The first
     * sync of a title is a silent baseline; source failures skip only that title.
     */
    private suspend fun syncLibraryInbox() {
        val adult = adultEnabled.value
        val snapshot = library.value
            .filter { adult || (!it.isAdultContent() && !sources.isAdultSource(it.sourceId)) }
            .distinctBy { it.key }
            .take(MAX_INBOX_TITLES)
        updates.update {
            it.copy(inboxLoading = true, inboxError = null, inboxChecked = 0, inboxTotal = snapshot.size)
        }
        if (snapshot.isEmpty()) {
            val listed = try {
                withContext(Dispatchers.IO) { core.updatesList() }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            updates.update { st ->
                st.copy(
                    inbox = if (listed != null) filterInboxItems(listed, adultEnabled.value) else st.inbox,
                    inboxLoading = false,
                    inboxError = if (listed == null) "Не удалось получить список обновлений" else null,
                    inboxChecked = 0,
                    inboxTotal = 0,
                )
            }
            return
        }
        val checked = AtomicInteger(0)
        val timedOut = withTimeoutOrNull(INBOX_BUDGET_MS) {
            coroutineScope {
                val semaphore = Semaphore(3)
                for (title in snapshot) {
                    launch {
                        semaphore.withPermit {
                            try {
                                val raw = withContext(Dispatchers.IO) { facade.chapters(title.sourceId, title) }
                                withContext(Dispatchers.IO) { core.updatesSync(title, readingOrderChapters(raw)) }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                                // One broken source must never abort the whole inbox check.
                            } finally {
                                val done = checked.incrementAndGet()
                                updates.update { st -> st.copy(inboxChecked = done.coerceAtMost(snapshot.size)) }
                            }
                        }
                    }
                }
            }
        } == null
        val listed = try {
            withContext(Dispatchers.IO) { core.updatesList() }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        val allowAdult = adultEnabled.value
        updates.update { st ->
            val checkedCount = if (timedOut) checked.get().coerceAtMost(snapshot.size) else snapshot.size
            st.copy(
                inbox = if (listed != null) filterInboxItems(listed, allowAdult) else st.inbox,
                inboxLoading = false,
                inboxError = when {
                    timedOut -> "Проверка заняла слишком много времени — часть тайтлов не проверена"
                    listed == null -> "Не удалось получить список обновлений"
                    else -> null
                },
                inboxChecked = checkedCount,
                inboxTotal = snapshot.size,
            )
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
            readChapterKeys = cached?.readChapterKeys.orEmpty(),
            similar = emptyList(),
            similarLoading = true,
            alternatives = emptyList(),
            alternativesLoading = false,
            alternativesSearched = false,
            migratingKey = null,
            ratingAggregate = null,
            ratingLoading = true,
        )
        titleJob = viewModelScope.launch {
            val resolvedTitle = CompletableDeferred<TitleDto>()
            coroutineScope {
                launch {
                    try {
                        val fresh = withContext(Dispatchers.IO) { facade.details(base.sourceId, base) }
                        val merged = mergeTitle(base, fresh)
                        titleState.update {
                            if (it.key == base.key) it.copy(title = merged, detailsLoading = false, detailsError = null) else it
                        }
                        if (!isIncognito && library.value.any { it.key == base.key }) {
                            try {
                                withContext(Dispatchers.IO) { core.libraryAdd(merged) }
                                library.value = library.value.map { if (it.key == base.key) merged else it }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                            }
                        }
                        resolvedTitle.complete(merged)
                    } catch (c: CancellationException) {
                        resolvedTitle.cancel(c)
                        throw c
                    } catch (t: Throwable) {
                        titleState.update {
                            if (it.key == base.key) it.copy(detailsLoading = false, detailsError = t.friendlyMessage()) else it
                        }
                        resolvedTitle.complete(base)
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
                launch {
                    // Read marks; a finished history entry from older builds also counts as read.
                    try {
                        val marks = withContext(Dispatchers.IO) { core.readList(base.key) }
                        val keys = LinkedHashSet<String>()
                        marks.forEach { mark -> if (mark.chapterKey.isNotBlank()) keys.add(mark.chapterKey) }
                        history.value.firstOrNull { it.title.key == base.key && it.finished }?.let { entry -> keys.add(entry.chapter.key) }
                        titleState.update {
                            if (it.key == base.key) it.copy(readChapterKeys = keys) else it
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                    }
                }
                launch {
                    // v0.3.0: average rating across sources. Ask the core right away with the title we
                    // have, then re-ask once details bring a fresher rating/authors/alt titles. Optional:
                    // any failure leaves the aggregate block hidden.
                    try {
                        var aggregate = withContext(Dispatchers.IO) {
                            core.ratingsAggregate(listOf(base.toRatingQuery())).firstOrNull()
                        }
                        titleState.update {
                            if (it.key == base.key) it.copy(ratingAggregate = aggregate, ratingLoading = false) else it
                        }
                        val fresh = resolvedTitle.await()
                        val changed = fresh.title != base.title || fresh.rating != base.rating ||
                            fresh.authors != base.authors || fresh.altTitles != base.altTitles
                        if (changed) {
                            aggregate = withContext(Dispatchers.IO) {
                                core.ratingsAggregate(listOf(fresh.toRatingQuery())).firstOrNull()
                            }
                            titleState.update {
                                if (it.key == base.key) it.copy(ratingAggregate = aggregate, ratingLoading = false) else it
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        titleState.update {
                            if (it.key == base.key) it.copy(ratingLoading = false) else it
                        }
                    }
                }
                launch {
                    // Similar titles: seed the catalog with the resolved title first, then ask the core.
                    try {
                        val seed = resolvedTitle.await()
                        indexTitlesQuietly(seed)
                        val response = withContext(Dispatchers.IO) { core.catalogSimilar(base.key, 12) }
                        val allowAdult = adultEnabled.value
                        val items = response.items
                            .filter { it.key != base.key && (allowAdult || (!it.isAdultContent() && !sources.isAdultSource(it.sourceId))) }
                            .distinctBy { it.key }
                        titleState.update {
                            if (it.key == base.key) it.copy(similar = items, similarLoading = false) else it
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        titleState.update {
                            if (it.key == base.key) it.copy(similarLoading = false) else it
                        }
                    }
                }
            }
            titleState.update {
                if (it.key == base.key) it.copy(loadedOnce = true, detailsLoading = false, chaptersLoading = false, similarLoading = false) else it
            }
        }
    }

    fun retryTitle() {
        val t = titleState.value.title ?: return
        loadTitle(t)
    }

    // ------------------------------------------------------- search ratings

    /**
     * v0.3.0: batch-loads averaged ratings across sources for the visible search results
     * (`ratings.aggregate`, one JNI call per chunk of [RATINGS_AGGREGATE_MAX_BATCH] titles).
     * Non-blocking and optional: failures just leave [searchRatings] empty.
     */
    fun refreshSearchRatings(items: List<TitleDto>) {
        searchRatingsJob?.cancel()
        val titles = items.distinctBy { it.key }
        if (titles.isEmpty()) {
            searchRatings.value = emptyMap()
            return
        }
        searchRatingsJob = viewModelScope.launch {
            try {
                val aggregates = ArrayList<RatingAggregateDto>(titles.size)
                withContext(Dispatchers.IO) {
                    titles.chunked(RATINGS_AGGREGATE_MAX_BATCH).forEach { chunk ->
                        aggregates.addAll(core.ratingsAggregate(chunk.map { it.toRatingQuery() }))
                    }
                }
                searchRatings.value = aggregates
                    .filter { it.hasAverageAcrossSources() }
                    .associateBy { it.key }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                searchRatings.value = emptyMap()
            }
        }
    }

    // ------------------------------------------------------------- read marks

    fun toggleChapterRead(title: TitleDto, chapter: ChapterDto, read: Boolean) {
        val key = title.key
        titleState.update { st ->
            if (st.key != key) st
            else st.copy(readChapterKeys = if (read) st.readChapterKeys + chapter.key else st.readChapterKeys - chapter.key)
        }
        // Incognito: the mark lives only in the in-memory title state for this session, never in the core.
        if (!PrivacyPolicy.shouldPersistReadMarks(isIncognito)) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.readSet(key, chapter.key, read) }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                titleState.update { st ->
                    if (st.key != key) st
                    else st.copy(readChapterKeys = if (read) st.readChapterKeys - chapter.key else st.readChapterKeys + chapter.key)
                }
                emit("Не удалось сохранить отметку: ${t.friendlyMessage()}")
            }
        }
    }

    fun markAllChaptersRead(title: TitleDto, chapters: List<ChapterDto>, read: Boolean) {
        if (chapters.isEmpty()) return
        val key = title.key
        val chapterKeys = chapters.map { it.key }.distinct()
        val previous = titleState.value.readChapterKeys.takeIf { titleState.value.key == key }
        titleState.update { st ->
            if (st.key != key) st
            else st.copy(
                readChapterKeys = if (read) st.readChapterKeys + chapterKeys else st.readChapterKeys - chapterKeys.toSet(),
            )
        }
        // Incognito: session-only marks in the UI state, nothing written to the core.
        if (!PrivacyPolicy.shouldPersistReadMarks(isIncognito)) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { core.readMarkAll(key, chapterKeys, read) }
                emit(if (read) "Все главы отмечены прочитанными" else "Отметки о прочтении сняты")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (previous != null) {
                    titleState.update { st -> if (st.key == key) st.copy(readChapterKeys = previous) else st }
                }
                emit("Не удалось обновить отметки: ${t.friendlyMessage()}")
            }
        }
    }

    // --------------------------------------------- alternatives / migration

    /** Looks for the same title on other enabled sources (pinned first, up to 6) and in the local catalog. */
    fun findAlternatives() {
        val st = titleState.value
        val current = st.title ?: return
        if (st.alternativesLoading) return
        titleState.update {
            if (it.key == current.key) it.copy(alternativesLoading = true, alternativesSearched = true) else it
        }
        viewModelScope.launch {
            try {
                indexTitlesQuietly(current)
                val catalogAlts = try {
                    withContext(Dispatchers.IO) { core.catalogAlternatives(current.key, 8) }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    emptyList()
                }
                val srcState = sources.state.value
                val adult = adultEnabled.value
                // Never suggest 18+ lookalikes for a safe title, even when 18+ mode is enabled.
                val allowAdultAlts = adult && (current.isAdultContent() || sources.isAdultSource(current.sourceId))
                val visible = srcState.enabledVisible(adult).filter { it.id != current.sourceId }
                val pinned = visible.filter { it.id in srcState.pinnedIds }
                val rest = visible.filter { it.id !in srcState.pinnedIds }
                val selected = (pinned + rest).take(MAX_ALTERNATIVE_SOURCES)
                val query = current.title.trim()
                val found = ConcurrentHashMap<String, List<TitleDto>>()
                if (query.isNotBlank() && selected.isNotEmpty()) {
                    withTimeoutOrNull(12_000L) {
                        coroutineScope {
                            val semaphore = Semaphore(3)
                            for (src in selected) {
                                launch {
                                    semaphore.withPermit {
                                        val result = try {
                                            withContext(Dispatchers.IO) {
                                                facade.search(
                                                    src.id,
                                                    query,
                                                    NativeFilterRequest(query = query, sort = "relevance"),
                                                    0,
                                                )
                                            }
                                        } catch (c: CancellationException) {
                                            throw c
                                        } catch (_: Throwable) {
                                            null
                                        }
                                        if (result != null) {
                                            val titles = result.titles.filter { t ->
                                                t.key != current.key && t.sourceId != current.sourceId &&
                                                    (allowAdultAlts || (!t.isAdultContent() && !src.isAdult)) &&
                                                    isRelevantAlternativeTitle(query, t.title)
                                            }
                                            if (titles.isNotEmpty()) found[src.id] = titles
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val merged = ArrayList<TitleDto>()
                val seen = HashSet<String>()
                seen.add(current.key)
                val normalizedQuery = normalizeTag(query)
                val searchHits = selected.flatMap { found[it.id].orEmpty() }
                // Exact normalized-title matches first, then the rest of the search hits (max 8).
                val orderedHits = if (normalizedQuery.isEmpty()) {
                    searchHits
                } else {
                    val (exact, other) = searchHits.partition { normalizeTag(it.title) == normalizedQuery }
                    exact + other
                }
                for (t in orderedHits) {
                    if (merged.size >= MAX_SEARCH_ALTERNATIVES) break
                    if (t.sourceId == current.sourceId) continue
                    if (seen.add(t.key)) merged.add(t)
                }
                for (t in catalogAlts) {
                    if (merged.size >= MAX_TOTAL_ALTERNATIVES) break
                    if (t.sourceId == current.sourceId) continue
                    if (!allowAdultAlts && (t.isAdultContent() || sources.isAdultSource(t.sourceId))) continue
                    if (seen.add(t.key)) merged.add(t)
                }
                titleState.update { s ->
                    if (s.key == current.key) s.copy(alternatives = merged, alternativesLoading = false, alternativesSearched = true) else s
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                titleState.update { s ->
                    if (s.key == current.key) s.copy(alternativesLoading = false, alternativesSearched = true) else s
                }
            }
        }
    }

    /** Moves library/history/progress from the current title to [alt] and navigates to it. */
    fun migrateTitle(alt: TitleDto) {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            emit(LIBRARY_LOCKED_MESSAGE)
            return
        }
        val st = titleState.value
        val current = st.title ?: return
        if (st.migratingKey != null || alt.key == current.key) return
        titleState.update { if (it.key == current.key) it.copy(migratingKey = alt.key) else it }
        viewModelScope.launch {
            try {
                indexTitlesQuietly(current, alt)
                val entry = history.value.firstOrNull { it.title.key == current.key }
                withContext(Dispatchers.IO) {
                    core.libraryMigrate(
                        fromKey = current.key,
                        toTitle = alt,
                        chapter = entry?.chapter,
                        page = entry?.page ?: 0,
                        totalPages = entry?.totalPages ?: 0,
                        finished = entry?.finished ?: false,
                    )
                }
                // Mirror the core migration locally: the title moves in library/history, old entries disappear.
                // The core always upserts the new title into the library, so do the same locally.
                val hadCurrentInLibrary = library.value.any { it.key == current.key }
                library.value = (
                    if (hadCurrentInLibrary) library.value.map { if (it.key == current.key) alt else it }
                    else listOf(alt) + library.value
                    ).distinctBy { it.key }
                history.value = history.value
                    .map { if (it.title.key == current.key) it.copy(title = alt) else it }
                    .distinctBy { it.title.key }
                val stack = backStack.value
                val top = stack.lastOrNull()
                val fromTab = (top as? Screen.Title)?.fromTab ?: MainTab.LIBRARY
                backStack.value = if (top is Screen.Title) {
                    stack.dropLast(1) + Screen.Title(alt, fromTab)
                } else {
                    stack + Screen.Title(alt, fromTab)
                }
                loadTitle(alt)
                emit("Тайтл перенесён на источник ${alt.sourceLabel()}")
                // The core moves the old title's shelf links to the new key; reload them for the «Полки» block.
                loadCategories()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                titleState.update { if (it.key == current.key) it.copy(migratingKey = null) else it }
                emit("Не удалось перенести тайтл: ${t.friendlyMessage()}")
            }
        }
    }

    // ------------------------------------------------------------------ reader

    fun closeReader() {
        reader.close()
        val stack = backStack.value
        if (stack.lastOrNull() is Screen.Reader) backStack.value = stack.dropLast(1)
        // Do not refreshHistory() here: recordProgress already updated `history` optimistically, while the
        // async history.update write may not be committed yet — reloading now could overwrite it with stale data.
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
        if (!PrivacyPolicy.shouldPersistDownloads(isIncognito)) {
            emit("В инкогнито загрузки отключены")
            return
        }
        downloads.enqueue(title, chapter, chapterIndex)
        emit("Глава «${chapterDisplayTitle(chapter)}» добавлена в загрузки")
    }

    fun cancelDownload(id: String) {
        downloads.cancel(id)
        emit("Загрузка отменена")
    }

    fun retryDownload(id: String) {
        if (!PrivacyPolicy.shouldPersistDownloads(isIncognito)) {
            emit("В инкогнито загрузки отключены")
            return
        }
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

    // ------------------------------------------------------------------- backup

    /**
     * Exports the backup JSON (library, history, saved searches, read marks) through the core `backup.export`
     * call on [Dispatchers.IO]. Failures (including an unavailable core) are returned as [Result.failure].
     */
    suspend fun exportBackup(): Result<String> = withContext(Dispatchers.IO) {
        runCatching { core.backupExport().data }
    }

    /**
     * Imports a backup JSON produced by [exportBackup] through the core `backup.import` call on
     * [Dispatchers.IO]. On success the in-memory state replaced by the backup is reloaded (library, history,
     * saved searches, shelves + title links, stored updates inbox) before the call returns, and the library
     * inbox check is triggered;
     * [Result.failure] leaves the current state untouched.
     */
    suspend fun importBackup(json: String): Result<BackupImportResult> {
        if (!PrivacyPolicy.shouldPersistLibrary(isIncognito)) {
            return Result.failure(IllegalStateException("В инкогнито импорт бэкапа недоступен"))
        }
        val result = withContext(Dispatchers.IO) {
            runCatching { core.backupImport(json) }
        }
        if (result.isFailure) return result
        withContext(Dispatchers.IO) {
            reloadOrNull { core.libraryList() }?.let { library.value = it }
            reloadOrNull { core.historyList(50) }?.let { history.value = it }
            reloadOrNull { core.savedList() }?.let { savedSearches.value = it }
            // Backups carry shelves and their title links too; refresh them together with the library.
            reloadOrNull { core.categoryList() }?.let { applyCategoryList(it) }
            val inbox = reloadOrNull { core.updatesList() }
            if (inbox != null) {
                val allowAdult = adultEnabled.value
                updates.update { st -> st.copy(inbox = filterInboxItems(inbox, allowAdult)) }
            }
        }
        // The library flow now holds the imported titles, so the inbox refresh works on the imported library.
        refreshLibraryInbox()
        // Restored library/history changes the curator taste profile: re-validate cached picks (no LLM call).
        syncCuratorCacheIfIdle()
        return result
    }

    /** Runs a core read during backup restore; rethrows cancellation, returns null for ordinary failures. */
    private suspend fun <T> reloadOrNull(block: suspend () -> T): T? = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Throwable) {
        null
    }

    companion object {
        private const val LIBRARY_LOCKED_MESSAGE = "В инкогнито библиотека не изменяется"
        private const val MAX_UPDATE_SOURCES = 8
        private const val UPDATE_FRESH_MS = 10 * 60_000L
        private const val MAX_INBOX_TITLES = 12
        private const val INBOX_BUDGET_MS = 35_000L
        private const val MAX_ALTERNATIVE_SOURCES = 6
        private const val MAX_SEARCH_ALTERNATIVES = 8
        private const val MAX_TOTAL_ALTERNATIVES = 16
        private const val PREF_AUTO_CATALOG = "auto_catalog_v1"
        private const val PREF_AUTO_REFRESH_AT = "auto_refresh_read_sources_at"
        private const val AUTO_REFRESH_MIN_INTERVAL_MS = 15 * 60_000L
        private const val AUTO_REFRESH_START_DELAY_MS = 2_500L
        private const val AUTO_REFRESH_MAX_SOURCES = 8
        private const val INCREMENTAL_WAIT_MS = 45_000L

        /** Process-wide guard: the startup read-source refresh runs at most once per app process. */
        @Volatile
        private var autoRefreshProcessHandled = false

        /**
         * Popular canonical tags requested from every source when building the deep catalog index.
         * Single source of truth: [CatalogIndexer.DEFAULT_TAG_IDS] (includes erotica since the dictionary
         * update so «Эротика» tag passes run on every source that exposes the genre natively).
         */
        val DEFAULT_INDEX_TAGS: List<String> = CatalogIndexer.DEFAULT_TAG_IDS
    }
}

/**
 * Pure selection for the startup read-source refresh: walks [historySourceIds] in history order (most recent
 * first), keeps just the ids present in [sources] (non-broken), enabled, healthy and allowed by the 18+ mode,
 * dedupes and returns at most [max] sources. Unknown, disabled, broken, unhealthy and disallowed sources are
 * skipped; no language filter is applied.
 */
internal fun selectReadRefreshSources(
    historySourceIds: List<String>,
    sources: List<SourceDto>,
    enabledIds: Set<String>,
    isHealthy: (String) -> Boolean,
    adultAllowed: (SourceDto) -> Boolean,
    max: Int = 8,
): List<SourceDto> {
    if (historySourceIds.isEmpty() || max <= 0) return emptyList()
    val byId = sources.filter { !it.isBroken }.distinctBy { it.id }.associateBy { it.id }
    if (byId.isEmpty()) return emptyList()
    val out = ArrayList<SourceDto>(minOf(max, historySourceIds.size))
    val seen = HashSet<String>()
    for (raw in historySourceIds) {
        val id = raw.trim()
        if (id.isEmpty()) continue
        if (!seen.add(id)) continue
        if (id !in enabledIds) continue
        val src = byId[id] ?: continue
        if (!adultAllowed(src)) continue
        if (!isHealthy(id)) continue
        out.add(src)
        if (out.size >= max) break
    }
    return out
}

private val ALT_WORD_REGEX = Regex("[^\\p{L}\\p{N}]+")
private val ALT_STOP_WORDS = setOf(
    "the", "and", "of", "a", "an", "to", "in", "on", "for", "with", "no", "wa", "ga",
    "в", "и", "во", "на", "с", "со", "по", "для", "не", "из", "от", "до",
)

/** Loose title relevance for source alternatives: exact/normalized containment or strong token overlap. */
private fun isRelevantAlternativeTitle(query: String, candidate: String): Boolean {
    val q = normalizeTag(query)
    val c = normalizeTag(candidate)
    if (q.isEmpty() || c.isEmpty()) return false
    if (q == c || c.contains(q) || q.contains(c)) return true
    fun tokens(text: String): Set<String> = text.lowercase(java.util.Locale.ROOT)
        .split(ALT_WORD_REGEX)
        .filter { it.length >= 3 && it !in ALT_STOP_WORDS }
        .toSet()
    val qTokens = tokens(query)
    val cTokens = tokens(candidate)
    if (qTokens.isEmpty() || cTokens.isEmpty()) return false
    val common = qTokens.count { it in cTokens }
    if (common == 0) return false
    val coverage = common.toFloat() / qTokens.size.toFloat()
    val overlap = common.toFloat() / minOf(qTokens.size, cTokens.size).toFloat()
    return coverage >= 0.75f || (common >= 2 && overlap >= 0.6f)
}

// ---------------------------------------------------------------------------
// v0.9.0 pure helpers: AI curator taste profile, title share text, genre chips
// (top-level + Android-free so they run in plain JVM JUnit tests)
// ---------------------------------------------------------------------------

/** SharedPreferences key of the opt-in AI curator switch (`mangalume_prefs`, Boolean, default false). */
internal const val PREF_AI_CURATOR_ENABLED = "ai_curator_enabled"

/** Maximum number of recently read titles sent to the curator prompt / hash. */
internal const val CURATOR_RECENT_LIMIT = 15

/** Maximum number of favorite genre labels in the curator taste profile. */
internal const val CURATOR_TOP_TAGS_LIMIT = 12

/** Maximum number of top-rated library titles in the curator taste profile. */
internal const val CURATOR_TOP_RATED_LIMIT = 10

private val CURATOR_LABEL_WHITESPACE = Regex("\\s+")

private fun curatorTitleKey(raw: String): String =
    normalizeTag(raw).ifEmpty { raw.trim().lowercase(Locale.ROOT) }

/**
 * Builds the AI curator taste profile from the user's own data (nothing leaves the device here; only
 * [AiCurator.refresh] sends the compact prompt to the configured LLM):
 * - `libraryTitles`: library + history titles (deduped by normalized title, case/punctuation-insensitive) so
 *   anything already in the library or recently read is hard-excluded from recommendations;
 * - `recentTitles`: up to [CURATOR_RECENT_LIMIT] most recent history titles (newest first, deduped, no blanks);
 * - `topTags`: up to [CURATOR_TOP_TAGS_LIMIT] most frequent genre labels across distinct library + history
 *   titles (raw `key`/`title` normalized via [normalizeTag], junk placeholders skipped, count desc, stable);
 * - `topRatedTitles`: up to [CURATOR_TOP_RATED_LIMIT] library titles sorted by [ratingValue] desc
 *   (unrated last, ties keep library order, deduped by normalized title);
 * - `shelfNames`: trimmed, non-blank, distinct shelf names in core order;
 * - `adultAllowed` and `language` passed through unchanged.
 */
internal fun buildCuratorProfile(
    library: List<TitleDto>,
    history: List<HistoryEntryDto>,
    categories: List<CategoryDto>,
    adultAllowed: Boolean,
    language: String,
    adultSourceIds: Set<String> = emptySet(),
): CuratorProfileInput {
    // Privacy gate: while 18+ mode is off, titles hidden by the gate (adult rating/type/tags or an adult
    // source) must never leak into the taste profile sent to the LLM (titles, tags, shelf names, hash).
    val visibleLibrary = if (adultAllowed) {
        library
    } else {
        library.filter { isCuratorTitleVisible(it, adultAllowed = false, adultSourceIds = adultSourceIds) }
    }
    val visibleHistory = if (adultAllowed) {
        history
    } else {
        history.filter { isCuratorTitleVisible(it.title, adultAllowed = false, adultSourceIds = adultSourceIds) }
    }

    // Hard-exclude list: library titles first, then history-only titles, deduped by normalized title.
    val excluded = LinkedHashMap<String, String>()
    fun addExcluded(raw: String) {
        val clean = raw.trim()
        if (clean.isEmpty()) return
        val key = curatorTitleKey(clean)
        if (key !in excluded) excluded[key] = clean
    }
    visibleLibrary.forEach { addExcluded(it.title) }
    visibleHistory.forEach { addExcluded(it.title.title) }

    // Recent titles: history is already newest-first; cap after dedupe/blanks so empty rows never eat a slot.
    val recent = ArrayList<String>(minOf(visibleHistory.size, CURATOR_RECENT_LIMIT))
    val seenRecent = HashSet<String>()
    for (entry in visibleHistory) {
        if (recent.size >= CURATOR_RECENT_LIMIT) break
        val clean = entry.title.title.trim()
        if (clean.isEmpty()) continue
        if (seenRecent.add(curatorTitleKey(clean))) recent.add(clean)
    }

    // Favorite genres: frequency across distinct library + history titles (a tag counts once per title).
    val combined = LinkedHashMap<String, TitleDto>()
    visibleLibrary.forEach { title ->
        val key = title.key.trim().ifEmpty { curatorTitleKey(title.title) }
        if (key.isNotEmpty() && key !in combined) combined[key] = title
    }
    visibleHistory.forEach { entry ->
        val title = entry.title
        val key = title.key.trim().ifEmpty { curatorTitleKey(title.title) }
        if (key.isNotEmpty() && key !in combined) combined[key] = title
    }
    val tagCounts = LinkedHashMap<String, Int>()
    val tagLabels = HashMap<String, String>()
    for (title in combined.values) {
        val seenOnTitle = HashSet<String>()
        for (raw in title.tags) {
            val label = CURATOR_LABEL_WHITESPACE.replace(raw.title.trim().ifEmpty { raw.key.trim() }, " ")
            if (label.isEmpty() || isJunkTagLabel(label)) continue
            val tagKey = normalizeTag(raw.key).ifEmpty { normalizeTag(label) }
            if (tagKey.isEmpty() || !seenOnTitle.add(tagKey)) continue
            tagCounts[tagKey] = (tagCounts[tagKey] ?: 0) + 1
            if (tagKey !in tagLabels) tagLabels[tagKey] = label
        }
    }
    val topTags = tagCounts.entries
        .sortedByDescending { it.value }
        .take(CURATOR_TOP_TAGS_LIMIT)
        .mapNotNull { tagLabels[it.key] }

    // Top-rated library titles: rated first (0..1 ratings normalized by ratingValue), unrated last;
    // the sort is stable, so ties keep the library order.
    val topRated = visibleLibrary
        .filter { it.title.isNotBlank() }
        .sortedByDescending { ratingValue(it.rating) ?: -1f }
        .distinctBy { curatorTitleKey(it.title) }
        .take(CURATOR_TOP_RATED_LIMIT)
        .map { it.title.trim() }

    val shelves = categories.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct()

    return CuratorProfileInput(
        libraryTitles = excluded.values.toList(),
        recentTitles = recent,
        topTags = topTags,
        topRatedTitles = topRated,
        shelfNames = shelves,
        adultAllowed = adultAllowed,
        language = language,
    )
}

/**
 * Share text for a title: `"<title> — <publicUrl | url | sourceName>"`. A blank primary title yields just
 * the link/source, a blank link yields just the title, and both blank yields an empty string.
 */
internal fun titleShareText(title: TitleDto): String {
    val name = title.title.trim()
    val link = title.publicUrl.trim()
        .ifBlank { title.url.trim() }
        .ifBlank { title.sourceName.trim() }
    return when {
        name.isEmpty() -> link
        link.isEmpty() -> name
        else -> "$name — $link"
    }
}

/** One genre chip on the title screen; [tagId] is a canonical tag id when the chip is clickable, else null. */
internal data class TitleGenreChip(val label: String, val tagId: String?)

/**
 * Resolves the genre chips of [title] in raw tag order: junk placeholders removed, labels deduped by
 * canonical id (or normalized label when unresolved). A chip is clickable ([TitleGenreChip.tagId] != null)
 * only when the tag resolves to a canonical dictionary id via [aliasIndex] AND it is not an adult-only tag
 * while [adultEnabled] is false.
 */
internal fun titleGenreChips(
    title: TitleDto,
    aliasIndex: Map<String, TagInfo>,
    adultEnabled: Boolean,
): List<TitleGenreChip> {
    if (title.tags.isEmpty()) return emptyList()
    val out = ArrayList<TitleGenreChip>(title.tags.size)
    val seen = HashSet<String>()
    for (raw in title.tags) {
        val canonical = resolveTag(raw, aliasIndex)
        val rawLabel = CURATOR_LABEL_WHITESPACE.replace(raw.title.ifBlank { raw.key }.trim(), " ")
        val label = canonical?.label?.trim()?.takeIf { it.isNotEmpty() } ?: rawLabel
        if (label.isEmpty() || isJunkTagLabel(label)) continue
        val dedupeKey = canonical?.id?.takeIf { it.isNotBlank() }
            ?: label.lowercase(Locale.ROOT).replace('ё', 'е')
        if (!seen.add(dedupeKey)) continue
        val id = canonical?.id?.trim()?.takeIf { it.isNotEmpty() }
        val clickable = id != null && (adultEnabled || id.lowercase(Locale.ROOT) !in ADULT_FILTER_TAG_IDS)
        out.add(TitleGenreChip(label = label, tagId = if (clickable) id else null))
    }
    return out
}
