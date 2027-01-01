# MangaLume internal contracts (v0.1)

This file is the single source of truth shared by the Rust core, the Kotlin parser bridge and the Compose UI.

Project root: `C:\Users\Administrator\projects\mangalume`

```
app/                 Compose UI, Kotlin, Android 16 (minSdk 34, targetSdk 36)
parsers-bridge/      Kotlin bridge to com.github.clquwu:kotatsu-parsers-redo (GPL-3.0)
rust/                Rust core -> libmangalume_core.so (JNI + JSON facade)
docs/                contracts and notes
```

## 1. Rust core <-> Kotlin

Kotlin:

```kotlin
package com.mangalume.reader.core
object NativeCore {
    init { System.loadLibrary("mangalume_core") }
    @JvmStatic external fun call(method: String, paramsJson: String): String
}
```

- Exported JNI symbol: `Java_com_mangalume_reader_core_NativeCore_call` (static).
- Every response is a JSON envelope: `{"ok":true,"data":{...}}` or `{"ok":false,"error":"human readable"}`.
- First call must be `init` with `{"dbPath":"<absolute path to app files dir>/core/mangalume.db"}`. Create parent dirs. Other methods before `init` return an error.
- Rust panics must never cross FFI: catch them and turn them into an error envelope.
- All JSON keys are camelCase.

### Shared DTOs (identical JSON for Kotlin and Rust)

`RawTagDto`: `{"key":"...","title":"..."}`

`TitleDto`:
```json
{
  "key": "SOURCE_NAME:parserMangaId",
  "sourceId": "SOURCE_NAME",
  "sourceName": "Source Title",
  "title": "...",
  "altTitles": ["..."],
  "url": "https://...",
  "publicUrl": "https://...",
  "rating": 0.0,
  "contentRating": "SAFE|SUGGESTIVE|ADULT|null",
  "contentType": "MANGA|MANHWA|HENTAI|DOUJINSHI|...|null",
  "coverUrl": "https://...|null",
  "largeCoverUrl": "https://...|null",
  "tags": [{"key":"...","title":"..."}],
  "state": "ONGOING|FINISHED|ABANDONED|PAUSED|UPCOMING|RESTRICTED|null",
  "authors": ["..."],
  "description": "...|null",
  "chapterCount": 0,
  "updatedAt": 0,
  "sourceOrder": 0
}
```
All list/optional fields may be omitted on input; Rust must deserialize with `#[serde(default)]`.

`ChapterDto`:
```json
{"key":"SOURCE:chapterId","id":"chapterId","sourceId":"SOURCE","title":"...","number":1.0,"volume":0,"url":"...","scanlator":null,"uploadDate":0,"branch":null}
```

`FilterDto`:
```json
{
  "includeTags": ["isekai", "fantasy"],
  "excludeTags": ["harem"],
  "tagMode": "all",
  "states": ["ONGOING"],
  "types": [],
  "contentRatings": ["SAFE", "SUGGESTIVE"],
  "yearFrom": null,
  "yearTo": null,
  "sort": "relevance"
}
```
Semantics:
- **Every active group is ANDed**: includeTags, excludeTags, states, types, contentRatings, year range.
- Inside includeTags: `tagMode=all` (default) means ALL canonical tags must be present; `tagMode=any` means at least one.
- Inside states / types / contentRatings: OR within the group (empty = group inactive).
- excludeTags: NONE of them may be present.
- yearFrom/yearTo: inclusive; item year must be present and inside the range.
- `sort`: `relevance|popularity|updated|rating|newest|alphabetical`.
- Query text is NOT evaluated by `filter.evaluate` (the remote source handles text search); `catalog.search` handles it with FTS5.

### Canonical tags

- Curated at least 45 popular tags with Russian labels, `id` (lowercase latin slug), `label` (Russian), and `aliases` (English, Russian, romaji, common spellings; e.g. isekai: `Isekai`, `Исекай`, `異世界`, `isekai`).
- Must include at least: isekai, fantasy, romance, adventure, action, comedy, drama, slice-of-life, harem, ecchi, adult, hentai, yaoi, yuri, shounen, shoujo, seinen, josei, supernatural, mystery, horror, sci-fi, mecha, school, magic, demons, monsters, reincarnation, system, martial-arts, historical, psychological, thriller, sports, music, cooking, villainess, time-travel, military, post-apocalyptic, vampire, supernatural, detective, tragedy, gender-bender, webtoon, manhwa, manhua, oneshot, mature.
- Normalization: lowercase, `ё` -> `е`, keep only Unicode alphanumeric characters (drop spaces, `_`, `-`, punctuation). `canonicalizeTag(rawTitle, rawKey)` checks both normalized title and key against aliases.
- `tags.aliases` returns the full curated list so Kotlin can render the filter sheet and compile native filter requests.
- Dictionary update (89 tags): added `erotica` («Эротика», aliases `Эротика`, `Erotica`, `Эротикa`, `Эротический`, `Эротическое`, `Smut`, `Смут`; separate from `ecchi` «Этти»), plus `parody`, `noir`, `crime`, `doujinshi`, `yonkoma`, `murim`, `magical-girls`, `superhero`, `super-power`, `dementia`, `steampunk`, `dystopia`, `kodomo`, `colored`, `mafia`, `revenge`, `gyaru` and aliases for native RU spellings (`Постапокалиптика`, `Героическое фэнтези`, `Дзёсей`, `Сейнен`, `Обратный гарем`, `Сёдзё-ай`, `Сёнэн-ай`, `18 плюс`, `Веб`, `ЛитРПГ`, ...).
- On `open_db` / `init`, `meta.tag_dictionary_fingerprint` is compared with the current dictionary; when it differs, `series_tags` is rebuilt from stored raw tags in one transaction (so new tags/aliases work on an existing catalog without a full re-index). `MIGRATION_4` creates `meta(key, value)`.

### Methods

| method | params | data |
|---|---|---|
| `ping` | `{}` | `{"version":"0.1.0"}` (works before `init`) |
| `init` | `{"dbPath":"..."}` | `{"version":"0.1.0","dbPath":"..."}`; idempotent; runs migrations |
| `tags.aliases` | `{}` | `{"tags":[{"id":"isekai","label":"Исекай","aliases":["Isekai","Исекай","異世界"]}]}` |
| `library.list` | `{}` | `{"items":[TitleDto...]}` newest added first |
| `library.add` | `{"title":TitleDto}` | `{"added":true}` (upsert) |
| `library.remove` | `{"key":"..."}` | `{"removed":true}` |
| `library.contains` | `{"key":"..."}` | `{"contains":true|false}` |
| `history.update` | `{"title":TitleDto,"chapter":ChapterDto,"page":0,"totalPages":0,"finished":false,"readAt":1767000000000}` | `{"ok":true}` upsert by title key |
| `history.list` | `{"limit":50}` | `{"items":[{"title":TitleDto,"chapter":ChapterDto,"page":0,"totalPages":0,"finished":false,"readAt":0,"updatedAt":0}]}` latest first |
| `history.remove` | `{"key":"..."}` | `{"ok":true}` |
| `history.clear` | `{}` | `{"ok":true}` |
| `catalog.index` | `{"titles":[TitleDto...]}` | `{"indexed":N}` upsert into index + FTS5 |
| `catalog.search` | `{"query":"","filter":FilterDto,"limit":100}` | `{"items":[TitleDto...],"total":N,"indexSize":M}` |
| `filter.evaluate` | `{"items":[TitleDto...],"filter":FilterDto}` | `{"items":[{"title":TitleDto,"status":"matched|rejected|unverified","failed":["tag:fantasy"],"unknown":["state"]}]}` |
| `saved.list` | `{}` | `{"items":[SavedSearchDto...]}` |
| `saved.save` | `{"id":null|"uuid","name":"...","query":"","filter":FilterDto}` | `{"item":SavedSearchDto}` |
| `saved.delete` | `{"id":"..."}` | `{"ok":true}` |

`SavedSearchDto`: `{"id":"uuid","name":"...","query":"","filter":FilterDto,"createdAt":0,"updatedAt":0}`.

### Filter verification rules (`filter.evaluate`)

For each item and each active condition:
- Tag conditions: canonicalize the item's raw tags (`tags[].title` and `tags[].key`).
  - item has no tags at all and include/exclude tags are active -> tag condition is **unknown** (not rejected).
  - includeTags all/any: missing canonical tag(s) -> **failed** (`"tag:<id>"`).
  - excludeTags: excluded tag present -> **failed** (`"tag:!<id>"`).
- `states` active: item.state null/empty -> unknown (`"state"`); not in set -> failed (`"state"`).
- `types` active: item.contentType null/empty -> unknown (`"type"`); not in set -> failed (`"type"`).
- `contentRatings` active: item.contentRating null/empty -> unknown (`"contentRating"`); not in set -> failed (`"contentRating"`).
- Year range active: item year missing -> unknown (`"year"`); outside range -> failed (`"year"`). `TitleDto` has no top-level year: parse a 4-digit year from `description` only if unambiguous? Simpler: treat missing year as unknown always; items added later may carry `year` optional field. Add optional `"year": null` to TitleDto; UI may populate it when known.
- Result: if any failed -> `rejected` (failed list); else if any unknown -> `unverified` (unknown list); else `matched`.
- `failed`/`unknown` string arrays must be `[]` when empty. `canonicalTags` optional field may be added to returned title.

### `catalog.search` rules

- SQLite tables for series + canonical tag links + FTS5 external-content table (unicode61 remove_diacritics 2; title, altTitles, authors, raw tags, description).
- Empty query: list indexed series matching filter, ordered by sort (relevance -> popularity/rating desc, tie title).
- Non-empty query: FTS5 MATCH (tokenize/quote user input, never concatenate raw FTS syntax), then apply the same filter semantics strictly (matched only); if FTS returns nothing try LIKE prefix fallback on title/alt titles. Order: relevance (bm25) unless another sort is chosen.
- `total` = number of matches before limit, `indexSize` = number of series in index.
- Sorting: `newest` = indexedAt/updatedAt desc; `updated` = updatedAt desc; `rating` = rating desc; `popularity` = rating desc then title; `alphabetical` = title COLLATE NOCASE asc.

### SQLite

- WAL mode, foreign keys on, busy_timeout 5000, app-private file only.
- Migrations append-only via `PRAGMA user_version`.
- Tables: `series` (index), `series_tags`, `series_fts`, `library`, `history`, `saved_searches` (+ `meta` if needed).
- Library/history store the full TitleDto as JSON plus indexed columns for ordering.

## 2. Parser bridge <-> App

Contract file: `parsers-bridge/src/main/kotlin/com/mangalume/reader/sources/SourcesContract.kt` (do not change it without updating this doc).

Implementation class: `com.mangalume.reader.sources.KotatsuSourcesFacade(context: Context) : SourcesFacade` in the same module.

- Uses `com.github.clquwu:kotatsu-parsers-redo:df7873874d` and `ParsersBundleImpl` (opt-in `DirectParsersAccess`).
- Must implement `MangaLoaderContext` fully enough for real sources: OkHttp client with cookie jar and browser UA, `ParsersBundleImpl`, `getConfig` returning defaults, JS evaluation via a main-thread WebView, bitmap redraw/create using Android Bitmap, base64 via `android.util.Base64`.
- All network/parser work on `Dispatchers.IO`; never block the main thread.
- `search` builds `MangaListFilter` from [NativeFilterRequest] by matching alias groups to the source's `getFilterOptions()` tags, applies states/types/contentRatings/year and nearest available sort order. If the parser has no native filters and query is empty, fetch popular as candidates. If the query is non-empty and the parser does not support search, return empty with a Russian error message. Exceptions are returned in `SourcePageResult.errors` (rethrow `CancellationException`).
- `details`/`chapters`/`pages`/`pageUrl` reconstruct parser model objects (`Manga`, `MangaChapter`, `MangaPage`) from the DTOs and call the parser. `chapterCount` in the returned details title is filled from chapters size; `largeCoverUrl`/description/tags updated from details.
- `SourceDto.isAdult`: true for content types `HENTAI`, `DOUJINSHI`, `GAME_CG`, `ARTIST_CG`; per-title adult flag comes from `contentRating == "ADULT"` or source adult.
- `imageHttpClient()` returns the same OkHttp client used by parsers (shared cookies/UA).

## 3. App behavior contract

- Single-activity Compose app, package `com.mangalume.reader`. `MangaLumeApplication` initializes `NativeCore.call("init", ...)`, builds `AppContainer` (bridge + core + repositories) lazily.
- Russian UI only, dark Material 3 Expressive theme by default (deep violet/ink background, lavender primary, warm amber secondary/accent, large rounded shapes, springy motion, cover-forward). AMOLED toggle optional.
- Bottom navigation: Библиотека · Обновления · Поиск · Загрузки; top-right overflow/settings gives История/Источники/Настройки.
- Search is the hero feature: query field, active filter chips, filter sheet with canonical tags (from `tags.aliases`), include ✓ / exclude ⊖ tri-state, status/type/rating filters, sort, scope (закреплённые/все включённые источники), streaming results with per-source progress and honest coverage, saved searches (`saved.*`), zero-result relaxations, local cached results fallback from `catalog.search`.
- 18+ off by default: adult sources and ADULT content rating hidden until the user enables 18+ in settings with a confirmation dialog. No 18+ covers/titles in Updates/notifications when off.
- Library/History/progress persisted through Rust core. Reader calls `history.update` on page/chapter changes (debounced). Adding/removing library through core.
- Reader: paged LTR (default, swipe left = next) / RTL (swipe right = next), vertical, webtoon; global default in Settings → «Чтение» + per-title override in the reader sheet (see §6.4); prefetch next pages; dark chrome; page counter; progress bar; tap zones; chapter list/jump; loads page URLs from bridge and images via Coil using `facade.imageHttpClient()`.
- Sources screen: real list from `listSources()`, search/filter, enable/disable persisted locally (SharedPreferences), "Включить все" action, 18+ sources hidden until enabled, per-source health/last error when available.
- Downloads screen: at least queue UI for current chapter downloads? If full download manager is not ready, show a working offline-cache/state screen with local downloads directory and clear message. Do not fake data.
- Errors from sources must be shown non-blockingly (snackbar/banners), never crash. No hardcoded demo catalog data in release flows.

## 4. v0.2.0 additive core methods

Migration #2 appends tables `chapter_read(title_key, chapter_key, read_at)`, `title_chapters(title_key, chapter_key, title_json, upload_date, number, snapshot_at)` and `update_inbox(title_key, chapter_key, chapter_json, detected_at)`. Existing methods are unchanged.

| method | params | data |
|---|---|---|
| `read.set` | `{"titleKey":"...","chapterKey":"...","read":true,"readAt"?:1767000000000}` | `{"ok":true}`; `read=false` deletes the row; `read=true` upserts (`readAt<=0`/absent = now) |
| `read.list` | `{"titleKey"?: "..."}` | `{"items":[{"titleKey":"...","chapterKey":"...","readAt":0}]}` ordered titleKey, chapterKey; absent/blank titleKey = all |
| `read.markAll` | `{"titleKey":"...","chapterKeys":["..."],"read":true,"readAt"?:0}` | `{"ok":true}` |
| `updates.sync` | `{"title":TitleDto,"chapters":[ChapterDto],"baseline"?:false}` | `{"isBaseline":bool,"newChapters":[ChapterDto],"total":N}`; first sync or `baseline=true` replaces snapshot and clears inbox; otherwise new keys are diffed, inbox-deduped and returned in input order |
| `updates.list` | `{}` | `{"items":[{"title":TitleDto,"newChapters":[ChapterDto],"checkedAt":0}]}`; only library titles with inbox rows, checkedAt = max snapshot_at, sorted checkedAt desc; prunes inbox/snapshot rows of titles no longer in library |
| `updates.ack` | `{"titleKey":"...","chapterKeys"?:["..."]}` | `{"ok":true}`; absent chapterKeys clears the whole title inbox |
| `catalog.alternatives` | `{"titleKey":"...","limit"?:12}` | `{"items":[TitleDto]}`; other indexed keys matching by normalized title equality, shared normalized alt title, or shared author + title-token Jaccard >= 0.6; ranked title match, alt-title match, token score, rating desc |
| `library.migrate` | `{"fromKey":"...","toTitle":TitleDto,"chapter"?:ChapterDto,"page"?:int,"totalPages"?:int,"finished"?:bool}` | `{"ok":true,"movedHistory":bool}`; one transaction: upserts toTitle, moves/remaps history (default chapter `key = toTitle.sourceId + ":" + oldChapter.id`, sourceId = toTitle.sourceId, progress overrides only when provided, readAt = now), removes fromKey from library/history; files untouched |
| `catalog.similar` | `{"titleKey":"...","limit"?:12}` | `{"items":[TitleDto],"reasonTags":["tagId"]}`; IDF-weighted shared canonical tags over indexed series + 0.25 same-primary-author bonus, deduped per normalized title choosing the highest score, limit clamped 1..50, top 6 reason tags by summed contribution; unknown seed returns empty lists |
| `backup.export` | `{}` | `{"data":"<compact JSON string>","exportedAt":0}`; `data` = `{"schema":1,"exportedAt":0,"library":[TitleDto],"history":[HistoryEntryDto],"saved":[SavedSearchDto],"read":[ReadMarkDto]}`; no catalog index/downloads/cookies |
| `backup.import` | `{"data":"<json string>"}` | `{"library":N,"history":N,"saved":N,"read":N}`; parses/validates schema==1 before one transaction that replaces library, history, saved_searches, title_chapters, update_inbox, chapter_read (catalog `series` and FTS stay); errors roll back |
| `stats.overview` | `{}` | `{"libraryCount":0,"historyCount":0,"chaptersRead":0,"finishedChapters":0,"savedSearches":0,"topTags":[{"id":"...","count":0}],"topSources":[{"sourceId":"...","count":0}]}`; `chaptersRead` counts all `chapter_read` rows, `finishedChapters` = history finished, topTags/topSources = top 8 of library titles |

Kotlin models live in `data/CoreFeatureModels.kt`; `CoreRepository.libraryMigrate` omits page/totalPages/finished when they are the typed defaults (`0`/`0`/`false`) so existing progress is preserved unless non-default overrides are passed.

## 5. v0.3.0 additions: deep catalog, pagination, index persistence

### 5.1 Rust core (additive; existing methods unchanged)

Migration #3 (append-only) creates:

```sql
CREATE TABLE IF NOT EXISTS source_index_state (
    source_id TEXT PRIMARY KEY NOT NULL,
    last_full_at INTEGER NOT NULL DEFAULT 0,
    last_refresh_at INTEGER NOT NULL DEFAULT 0,
    indexed_count INTEGER NOT NULL DEFAULT 0,
    last_error TEXT
);
```

| method | params | data |
|---|---|---|
| `catalog.search` | `{"query":"","filter":FilterDto,"limit":100,"offset":0,"includeAdult":true}` | `{"items":[TitleDto...],"total":N,"indexSize":M}`; `limit` clamped `0..=2000` (was 10 000), `offset` default `0` (negative behaves like 0); `total` is the match count before limit/offset; works for empty query, FTS and LIKE fallback; optional `includeAdult=false` excludes `contentRating=ADULT` and adult content types (`HENTAI`, `DOUJINSHI`, `GAME_CG`, `ARTIST_CG`) in SQL before `total`/LIMIT/OFFSET (omitted/`true` = old behaviour) |
| `catalog.stats` | `{}` | `{"total":N,"bySource":[{"sourceId":"...","sourceName":"...","count":N}]}` sorted `count` desc, ties `sourceId` asc; `sourceId`/`sourceName` come from stored TitleDto JSON (missing sourceId falls back to the `SOURCE:` prefix of `series.key`) |
| `index.status` | `{}` | `{"items":[{"sourceId":"...","lastFullAt":0,"lastRefreshAt":0,"indexedCount":0,"lastError":null}]}` sorted `sourceId` asc |
| `index.mark` | `{"sourceId":"...","mode":"full"\|"refresh","success":true,"indexedCount"?:int,"at"?:i64,"error"?:string\|null}` | `{"ok":true}` |

`index.mark` semantics:
- `success && mode=="full"`: `last_full_at = last_refresh_at = at`, `indexed_count = indexedCount ?? existing` (0 on insert), `last_error = NULL`.
- `success && mode=="refresh"`: `last_refresh_at = at`, `indexed_count = indexedCount ?? existing`, `last_error = NULL`; `last_full_at` unchanged.
- `success==false`: `last_error = error` (trimmed, empty/missing → `"error"`); timestamps and `indexedCount` are **not** changed; row is inserted with zeroed timestamps/count if absent.
- `at` missing or `<= 0` → current epoch ms. Unknown `mode` or empty `sourceId` → error envelope (`ok=false`).

`catalog.search` SQL: empty-query listing and LIKE fallback read `series` (+ `EXISTS` on `series_tags` PK / `idx_series_tags_tag`), non-empty queries use `series_fts MATCH` joined to `series`; `ORDER BY … LIMIT ? OFFSET ?` keeps deep pagination correct for thousands of series (tested with 2050 rows, offset pages 0/2000). `tags.aliases` gained the spelling alias `"Исэкай"` (used as tag title by Grouple sources) for `isekai`.

Rust tests: `rust/tests/v03_catalog_tests.rs` (`catalog.search` offset/FTS/LIKE/clamp, `catalog.stats`, `index.status`/`index.mark`, persistence across reopen). Tag dictionary sync / `includeAdult` / erotica tests live in `rust/src/store.rs` and `rust/tests/catalog_tests.rs` / `filter_tests.rs`.

Kotlin models (`data/CoreFeatureModels.kt`, package `com.mangalume.reader.data`, all `@Serializable`):
`CatalogSourceStat(sourceId, sourceName, count)`, `CatalogStats(total, bySource)`,
`IndexSourceStateDto(sourceId, lastFullAt=0, lastRefreshAt=0, indexedCount=0, lastError=null)`,
`IndexStatusResponse(items=emptyList())`.

`CoreRepository` additions (existing methods unchanged):
- `suspend fun catalogSearch(query: String, filter: FilterDto, limit: Int = 100, offset: Int = 0): CatalogSearchResponse` (default `offset` keeps old call sites compiling; uses new internal `CatalogSearchPageParams`).
- `suspend fun catalogStats(): CatalogStats`
- `suspend fun indexStatus(): List<IndexSourceStateDto>`
- `suspend fun indexMark(sourceId: String, mode: String, success: Boolean = true, indexedCount: Int? = null, at: Long? = null, error: String? = null)` (`mode` = `"full"` or `"refresh"`).

### 5.2 Parser bridge (`SourcesContract.kt`, `KotatsuSourcesFacade.kt`, `SearchPaging.kt`)

- `SourcePageResult` adds `nextOffset: Int? = null` at the end (`offsetUsed + returnedItemCount`).
- `SourcesFacade` adds two methods **with default implementations** (other implementations such as `UnavailableFacade` keep compiling):
  - `suspend fun searchAtOffset(sourceId: String, query: String, nativeFilter: NativeFilterRequest? = null, offset: Int = 0): SourcePageResult` — one page at an explicit item offset, no session bookkeeping. Default falls back to `search(page = offset / 20)`.
  - `suspend fun nativeTags(sourceId: String): List<RawTagDto> = filterOptions(sourceId).tags` — `KotatsuSourcesFacade` overrides it with `filterOptions(sourceId).tags`.
- `search(page)` / `popular(page)` / `latest(page)` keep their signatures. Internally:
  - **Adaptive paging** (`SearchPaging`, pure Kotlin, internal): page 0 starts at offset 0; page `n+1` uses `previousOffset + returnedItemCount`; re-requesting the last page returns the same offset; unknown session for page > 0 falls back to `page * 20`. Sessions are keyed by `sourceName` + request signature (query, final sort, selected native tags, states, types, ratings, year) so interleaved searches don't clobber each other.
  - A page that returns only keys already seen in the session is treated as end-of-list: `SourcePageResult(titles=emptyList(), hasMore=false, ...)`.
  - **Per-signature parser pool**: list parsers are pooled per `(sourceName, signature)` (LRU 8 per source, ≤256 sources) so `PagedMangaParser`'s internal `Paginator` offset→page cache is never polluted by another query/filter/sort with a different page size. Details/chapters/pages/filterOptions use a separate parser per source.
  - **Native tag enrichment**: when native include tags were actually sent (`selectedInclude` non-empty; for `!isMultipleTagsSupported` or `MULTI_TAG_UNSAFE_SOURCES` only the first mapped tag is sent), they are merged into returned `TitleDto.tags` (dedup by normalized key/title). Many sources only print 2–3 genres on list cards, so strict local verification would otherwise reject genuinely filtered titles.
  - `MULTI_TAG_UNSAFE_SOURCES = {"ZENMANGA"}`: parser reports `isMultipleTagsSupported=true`, but `api.inkstory.net` keeps only the **last** repeated `labelsInclude` (verified live, see `docs/CATALOG_DEEP_AUDIT.md`); treated as single-tag.
  - `pickSortOrder("newest")`: `NEWEST → ADDED → UPDATED → fallback`.
  - `close()` clears filter-options cache, parser pools, paging sessions and evicts HTTP connections.
  - **Cookie sync WebView ↔ OkHttp** (`WebViewCookieSync.kt`, `PersistentCookieJar.kt`, `WebViewJsExecutor.kt`): `PersistentCookieJar` registers itself as the active sink on creation. OkHttp → WebView: `saveFromResponse` mirrors response cookies (expired ones as `Max-Age=0` deletions) into `CookieManager` + `flush()`, and `WebViewJsExecutor` pushes all live jar cookies for the URL before `loadUrl`. WebView → OkHttp: after JS evaluation (finish, error, timeout, cancel) `CookieManager.getCookie(url)` strings are parsed tolerantly and stored into the jar as host-only, `Path=/` cookies (no re-mirroring). `CookieManager.flush()` runs on `Dispatchers.IO`; sync errors are swallowed. Constructor signatures unchanged (`KotatsuSourcesFacade.kt` untouched). Tests: `parsers-bridge/src/test/.../WebViewCookieSyncTest.kt`.
- Deep-paging test harness: `parsers-bridge/src/test/.../CatalogDeepAuditTest.kt` (live; writes `catalog-deep-audit.json`; `SearchPaging` verified against real parsers via `probeBridgePaging`).

### 5.3 `CatalogIndexer` (`app/.../catalog/CatalogIndexer.kt`, package `com.mangalume.reader.catalog`)

```kotlin
data class CatalogIndexProgress(
    val active: Boolean = false,
    val language: String? = "ru",
    val doneSources: Int = 0,
    val totalSources: Int = 0,
    val indexedTitles: Int = 0,      // unique titles sent to core.catalogIndex during current/last run
    val currentSource: String? = null,
    val phase: String = "",
    val lastIndexedAt: Long = 0L,
    val message: String? = null,
)
class CatalogIndexer(
    private val scope: CoroutineScope,
    private val facade: SourcesFacade,
    private val core: CoreRepository,
) {
    val state: StateFlow<CatalogIndexProgress>
    fun start(sources: List<SourceDto>, deep: Boolean = true, tagIds: List<String> = emptyList()): Boolean
    fun cancel()
    suspend fun indexNow(sources: List<SourceDto>, deep: Boolean = true, tagIds: List<String> = emptyList()): Int
}
```

- `start`: no-op returning `false` when a run is already active; otherwise resets run counters (keeps `lastIndexedAt`), launches on `Dispatchers.IO` in `scope`, returns `true`.
- `cancel`: cancels the job, sets `active=false`, `phase="Отменено"`, `message="Отменено"`, keeps `lastIndexedAt`; a cancelled source is not marked success.
- `indexNow`: suspend implementation returning unique keys indexed; updates `state` the same way; empty `sources` → no-op returning `0`. `lastIndexedAt` is set on completion (start or indexNow) and preserved afterwards.
- `deep=true` (`full`): per source sequentially walks `popularity` pages, `newest` pages (skipped if source has no NEWEST/ADDED/UPDATED), then native tag passes for `tagIds + DEFAULT_TAG_IDS` (`isekai, fantasy, romance, ecchi, erotica, harem, adventure, action, comedy, drama, reincarnation, system, magic, school, supernatural, martial-arts, slice-of-life, shoujo, shounen, seinen, yuri, yaoi`) using `facade.search(sourceId, "", NativeFilterRequest(includeTagAliases=[aliases], sort="popularity"), page)`. Aliases come from `core.tagsAliases()`; native tag matching mirrors the bridge. Tag pass is skipped when no native tag matches, `nativeFiltersApplied == false`, or its first page equals the popular first page (source ignores tag filter → remaining tag passes for that source skipped). Tag results are enriched with the matched native `RawTagDto` (merged with existing tags on repeat). Per-source page caps are tuned in `SOURCE_PROFILES` (see `docs/CATALOG_DEEP_AUDIT.md`). Batches of ≤100 via `core.catalogIndex`. On completion: `core.indexMark(sourceId, "full", true, indexedCount = uniqueTitlesForThatSource, at = now, error = null)`; if 0 pages succeeded and an error occurred: `core.indexMark(sourceId, "full", false, error = shortError)`. Partial errors with ≥1 page: marked success.
- `deep=false` (`refresh`): incremental mode for sources with read/opened manga — only `newest` pages 0..1 (≤2 pages, stops earlier on empty/repeat/error/no-new-keys), no tag passes, no popular; `core.indexMark(sourceId, "refresh", true, indexedCount = uniqueForSourceThisRun, at = now, error = null)`; page-0 failure → `indexMark(sourceId, "refresh", false, error=...)`.
- Phases: `Подготовка`, `Популярное`, `Новинки`, `Теги`, `Обновление`, `Готово`, `Отменено`, `Ошибка`. `message` is concise (`Источник X: ошибка`, `Отменено`). Concurrency across sources = 2; pages per source sequential; `ensureActive()` before every page/batch; source/catalog errors never crash the run.
- Persistence/refresh policy: catalog rows persist in SQLite; `index.status` tells which sources already have `lastFullAt > 0`. On launch, do **not** re-index everything: run `start(refreshSources, deep=false)` only for sources containing history/library titles; run a full `start(..., deep=true)` on first use or on explicit user request.

## 6. v0.3.0: каталог, автообновление, языки

Дополняет §5 (`searchAtOffset`/`nativeTags`, `index.status`/`index.mark`, `CatalogIndexer` deep/refresh уже описаны там); ниже — то, чего в §5 нет.

### 6.1 Запуск и автообновление (`AppViewModel`, prefs `mangalume_prefs`)
- Разовая полная сборка: pref `auto_catalog_v1`; пропускается, если `core.indexStatus()` уже содержит источник с `lastFullAt > 0`.
- `autoRefreshReadSources()`: `delay(2_500)` после старта, не чаще раза в 15 мин (`auto_refresh_read_sources_at`), фоном и без snackbar. Берёт `core.historyList(50)` → различные `sourceId` (до 8 самых свежих), только загруженные, включённые, здоровые (`SourceHealthStore.isHealthy`), не-broken и с учётом 18+. Запускает `catalogIndexer.start(selected, deep=false)`: только `newest` страницы 0..1, `indexMark(mode="refresh")`. Занятый индексатор или пустой набор — тихий пропуск, throttle не обновляется.

### 6.2 Поиск (`SearchCoordinator`) и здоровье (`SourceHealthStore`)
- Воркеры `PINNED_CONCURRENCY=5` / `ALL_CONCURRENCY=8`; таймауты `PINNED_TIMEOUT_MS=12_000` / `ALL_TIMEOUT_MS=10_000`; `SEARCH_BUDGET_MS=35_000`; `MAX_ALL_SOURCES_PER_SEARCH=80`; `CATALOG_LIMIT=1000`, `MAX_LIVE_ITEMS=1000`, `MAX_RESULT_ITEMS=2000` (итоговый список каталог+live, чтобы полная страница каталога не вытесняла live-находки других источников); OR-режим (`tagMode=any`, 2..6 тегов) шлёт по одному нативному запросу на тег (иначе — один запрос без include-тегов) и объединяет кандидатов перед проверкой `filter.evaluate`; RU-источники первыми, отмена поддерживается. Нехватка времени честно отражается в `budgetExceeded`, пропущенные из-за здоровья/кулдауна/лимита — в `skippedUnhealthy: Int`.
- `SourceHealthStore`: JSON в SharedPreferences под ключом `source_health_v1`; `failures >= 2` → кулдаун `COOLDOWN_MS = 10 мин`; успех сбрасывает failures/кулдаун и пишет latency. Непроверенные источники без живых успехов не считаются здоровыми; сброс статистики не снимает `verified`.
- `SourceRepository`: `DEFAULTS_VERSION = 3`; `enableAll()` — только здоровые, `enableAllIncludingUnverified()`, `enableLanguage(code, includeUnverified=false)`. `VerifiedSources.kt`: `OK_COUNT=400` (308 non-adult + 92 adult, 16 RU).

### 6.3 Языки (`LanguagePreferences`, prefs `mangalume_prefs`)
- Ключи: `search_language` (`ru` по умолчанию | `en` | `all`), `strict_language_search` (`true` по умолчанию), `library_language_filter` (`all` по умолчанию). Правила матчинга — `docs/LANGUAGE_SEPARATION.md`.
- `SearchCoordinator`: источники фильтруются `sourceMatchesLanguage`, кэш и live — `titlesMatchingLanguage`; если для языка не осталось источников — сообщение, без расширения на все языки.
- UI: «Настройки → Язык контента», онбординг (`onLanguageChange` → `AppViewModel.applyOnboardingLanguage`), чипы языка в библиотеке; смена языка синхронизирует `source_language_filter`.

### 6.4 Чтение (`ReadingPreferences.kt`, prefs `mangalume_prefs`)
- Глобальный ключ `reader_default_layout`: `paged_ltr` (по умолчанию) | `paged_rtl` | `vertical` | `webtoon`. Выбор — «Настройки → Чтение» через `ReaderController.defaultLayout()` / `setDefaultLayout(layout)`; per-title ключи из настроек не пишутся. Тип тайтла (MANGA / ONE_SHOT / MANHWA / WEBTOON) больше не выбирает режим и направление автоматически.
- Per-title override: `reader_mode_<titleKey>` (`PAGED` | `VERTICAL` | `WEBTOON`) и `reader_dir_<titleKey>` (`LTR` | `RTL`) — как в v0.2.0/v0.3.0, пишутся только `setReadingMode()` из шторки ридера. Читаемое переопределение важнее глобального ключа; `clearReadingModeOverride()` удаляет оба ключа и возвращает глобальный выбор. `ReaderUiState.usingDefaultLayout` показывает, что тайтл идёт по общему выбору.
- `resolveReadingLayout(titleKey, getString)` — чистая функция без Android-зависимостей: per-title override → глобальный ключ → `PAGED + LTR`; отсутствующие/некорректные значения игнорируются. В `PAGED`: LTR — следующая страница свайпом влево (тап по правой трети), RTL — свайпом вправо; VERTICAL/WEBTOON всегда LTR.

## 7. v0.3.0: агрегированный рейтинг (среднее по источникам)

Метод ядра `ratings.aggregate` (аддитивный, существующие методы не менялись) собирает оценки одного и того же тайтла с разных источников из локального каталога (`series`) и возвращает среднее. Реализация: `rust/src/ratings.rs` + ветка в `rust/src/api.rs`.

### 7.1 Контракт

| method | params | data |
|---|---|---|
| `ratings.aggregate` | `{"titles":[RatingQuery...]}` (до 500 тайтлов за вызов) | `{"items":[RatingAggregate...]}` — по одному элементу на вход, в том же порядке |

`RatingQuery` (все поля необязательны, camelCase):

```json
{ "key": "ZENMANGA:1", "title": "Магическая битва", "altTitles": ["Jujutsu Kaisen"],
  "authors": ["Акутами Гэгэ"], "sourceId": "ZENMANGA", "sourceName": "InkStory", "rating": 0.862 }
```

`RatingAggregate`:

```json
{ "key": "ZENMANGA:1", "average": 9.07, "count": 5, "min": 8.62, "max": 10.0,
  "sources": [
    { "key": "TOMILOLIB:9", "sourceId": "TOMILOLIB", "sourceName": "TomiloLib", "rating": 10.0 },
    { "key": "READMANGA_RU:1", "sourceId": "READMANGA_RU", "sourceName": "ReadManga", "rating": 9.1 }
  ] }
```

- `key` — эхо входного `key` (сопоставление ответа с карточками). `average`/`min`/`max` — по шкале 0..10, округление до 2 знаков; при `count == 0` — `null`, `sources: []`.
- `sources` — по одной записи на источник, сортировка: `rating` desc, затем `sourceId` asc, затем `key` asc.
- `RatingQuery.rating` — «сырая» оценка тайтла (0..1 или 0..10), нормализуется ядром. Если она валидна, то всегда заменяет/добавляет запись своего источника (`sourceId`, иначе префикс `key` до `:`); при пустом `sourceName` сохраняется имя источника из каталога.
- Больше 500 тайтлов за вызов → `{"ok":false,"error":"Слишком много тайтлов за один запрос: N (максимум 500)"}`. Пустой/отсутствующий `titles` → `{"items":[]}`.

### 7.2 Правила матчинга (реализованы в `rust/src/ratings.rs`, зеркало — `ratings/RatingAggregator.kt`)

1. **Нормализация имени** (`normalize_name`, `normalize_title`): нижний регистр (Unicode), `ё → е`, остаются только буквы и цифры (пунктуация и пробелы выбрасываются). Затем `normalize_title` срезает хвостовую явную метку тома/части/главы с номером (`том 5`, `т. 5`, `т 5`, `vol. 3`, `vol 3`, `volume 5`, `часть 5`, `part 5`, `книга 5`, `глава 5`, `chapter 5`; можно несколько подряд и с хвостовой пунктуацией), только если остаётся ≥ 2 нормализованных символов; правило применяется к основному и альтернативным названиям. Голые числа в конце (`Берсерк 2`, `Berserk 2`) и названия-одни-метки (`Том 5`, `Vol. 5`) не срезаются: «Берсерк 2» и «Берсерк» — разные имена, «Том 5» не становится пустым (консервативно).
2. **Имена для сопоставления**: основное название (нормализованная длина ≥ 2 символов) и `altTitles` (≥ 3 символов). Серия каталога и запрос матчатся, если множества их нормализованных имён пересекаются: основное↔основное, основное↔альт, альт↔альт. Альт-списки RU-источников содержат и русские, и оригинальные/английские названия, поэтому `Jujutsu Kaisen` (XCOMIC) находит `Магическая битва` (ZENMANGA/READMANGA/DESUME/TOMILOLIB). Транзитивного замыкания нет: каждая серия каталога проверяется напрямую против имён запроса.
3. **Авторы** (`author_keys`): токены — буквенно-цифровые серии ≥ 3 символов, нижний регистр, `ё → е`, порядок слов не важен; каждый токен дополнительно сравнивается в латинской транслитерации (`latin_approx`: а→a, ж→zh, х→h, ц→ts, ч→ch, ш→sh, щ→shch, ю→yu, я→ya, й→i, …), поэтому «Акутами Гэгэ» ≈ «Gege Akutami», «Сукэно Ёсиаки» ≈ «Yoshiaki Sukeno». Если у обеих сторон есть авторы и общих токенов нет — серия исключается. Пустой список авторов совместим с любым (у ZENMANGA/DESUME/REMANGA авторов в каталоге нет).
4. **Шкала** (`normalize_rating`): `0 < r ≤ 1` → `r * 10` (все 16 RU-источников в каталоге отдают 0..1, как и `TitleDto.rating` парсеров), `1 < r ≤ 10` → `r` без изменений, всё остальное (`≤ 0`, `NaN`, `∞`, `> 10`) — не оценка. Доли источника не перевзвешиваются (не корректируем «щедрость» TOMILOLIB с его 10.0).
5. **Одна оценка на источник**: если у источника несколько подходящих серий, побеждает серия с `key` запроса; иначе — с максимальной оценкой (при равенстве — меньший `key`). Пример: два «Ветролома» в ZENMANGA (0.97 и 0.95) дают одну оценку 9.7.
6. **Своя оценка запроса** (см. 7.1) добавляется/заменяет запись своего источника — так live-тайтл, ещё не попавший в каталог, тоже участвует.
7. **Кэш**: индекс `alias → оценённые серии` (`series WHERE rating > 0`) строится лениво при первом `ratings.aggregate` и живёт в `AppState`; `catalog.index` (при `indexed > 0`) его сбрасывает. На снимке каталога: сборка ~0.5 с (release), батч из 18 593 запросов ~0.19 с.

### 7.3 Данные снимка каталога (16 RU-источников, 24 452 серии)

- Оценки: 18 593 серии с `rating > 0`, 5 390 с `rating = -1.0` (MANGACHAN, WAMANGA, MANGABALL_RU, COMX, SENKURO, MANGABUFF, MANGAPLUSPARSER_RU, TWOKINDS_RU — без оценок), 469 с `rating = 0`. Все валидные значения в базе лежат в 0..1 (0.1..1.0); у XCOMIC дробная точность (0.960425 = 9.6/10), у остальных шаг 0.1. Значений > 1 нет — шкала 0..1 → ×10 подтверждена данными.
- Покрытие (Rust-индекс на снимке): у 7 782 из 18 593 оценённых серий (41.9 %) среднее считается по ≥ 2 источникам; распределение по числу источников: 1 — 10 811, 2 — 4 261, 3 — 2 384, 4 — 965, 5 — 162, 6 — 10. По источникам (строк / из них ≥ 2 источника): DESUME 2093/1457, READMANGA_RU 5114/2011, ZENMANGA 1797/1453, TOMILOLIB 496/425, XCOMIC_RU 1789/1162, SEIMANGA 3532/845, REMANGA 1101/384, SELFMANGA 2671/45.
- Примеры: «Магическая битва» — 9.07 по 5 (TOMILOLIB 10.0, READMANGA 9.1, XCOMIC 8.86, DESUME 8.75, ZENMANGA 8.62; одинакова для ZENMANGA/READMANGA/XCOMIC-запросов); «Ван Пис» — 9.47 по 6; «Поднятие уровня в одиночку» — 9.58 по 6; «Всеведущий читатель» — 9.68 по 5; «Фогленд» — 9.72 по 5; «Абсолютная регрессия» — 9.62 по 4; «Берсерк» (ZENMANGA) — 9.48 по 3; «Twin Star Exorcists» (XCOMIC) — 8.67 по 3 (READMANGA 9.3, DESUME 8.83, XCOMIC 7.88).
- Ограничения: разные тайтлы с одинаковым названием и без авторов могут склеиться (например, «Ветролом» — манга и вебтун); транслитерация авторов приближённая (Х/kh, С/shi); «щедрые» источники не понижаются в весе.

### 7.4 Kotlin и UI

- DTO (`data/RatingModels.kt`, все поля с дефолтами): `RatingSourceDto(key, sourceId, sourceName, rating)`, `RatingAggregateDto(key, average?, count, min?, max?, sources)`, `RatingsAggregateResponse(items)`, `RatingQueryDto(key, title, altTitles, authors, sourceId, sourceName, rating?)`, internal `RatingsAggregateParams(titles)`.
- `CoreRepository.ratingsAggregate(titles: List<RatingQueryDto>): List<RatingAggregateDto>` — один JNI-вызов на батч; пустой список → `emptyList()` без вызова.
- Чистые хелперы (`ratings/RatingAggregator.kt`): `TitleDto.toRatingQuery()`, `RATINGS_AGGREGATE_MAX_BATCH = 500`, `MIN_SOURCES_FOR_AVERAGE = 2`, `hasAverageAcrossSources()` (только `count ≥ 2` и конечное `average`), `formatAverageRating()` (0..10 → `"9.1"`, один знак, Locale.US), `formatSourceRating()` (значение ядра уже 0..10 и **не** масштабируется повторно: `1.0` → `"1.0"`), `sourcesCountLabel()` (`4 источника`), `averageSourcesPhrase()` (`среднее по 4 источникам`), `averageHeadline()` (`9.1 · 5 источников`), `compactAverageText()` (`9.1 ср.` / `9.1 · среднее по 5`), `averageContentDescription()` (`Средний рейтинг по 5 источникам: 9.1`), `sourceFor()`, `sourceRatingLabel()`, `toRatingBatches()`.
- `TitleScreen`: при `count ≥ 2` в шапке показывается **один** бейдж среднего `★ 9.1 · среднее по 5` (оценка источника в шапке не дублируется; v0.4.0), а после кнопок — блок «Средний рейтинг по источникам» (`RatingSummaryCard`): крупное среднее, «среднее по N источникам», диапазон «оценки от … до …», разбивка по источникам (текущий источник подсвечен «этот источник»). При `count ≤ 1` блок не показывается, в шапке — обычный `RatingBadge` источника. Данные — `TitleUiState.ratingAggregate/ratingLoading`, загружаются в `loadTitle` (сначала по исходному тайтлу, затем повторно, если `details` принесли другие `rating/authors/altTitles/title`); ошибки глушатся.
- `TitleCard` (`Common.kt`): опциональный параметр `aggregate: RatingAggregateDto? = null`; при `hasAverageAcrossSources()` показывается **только** `AverageRatingBadge` (`★ 9.1 ср.`, `contentDescription` = «Средний рейтинг по N источникам: 9.1») вместо собственной оценки источника, иначе — `RatingBadge(title.rating)` (v0.4.0: один рейтинг на карточке).
- Поиск: `SearchScreen` в `LaunchedEffect(state.items)` вызывает `AppViewModel.refreshSearchRatings(items)` → один батч `ratings.aggregate` на chunk ≤ 500 (через `Dispatchers.IO`, отмена предыдущего job, ошибки → пустая карта), результат в `AppViewModel.searchRatings: StateFlow<Map<String, RatingAggregateDto>>` (только `count ≥ 2`), карточки получают `aggregate = searchRatings[title.key]`. Библиотека/обновления пока без среднего.
- Тесты: `rust/tests/ratings_tests.rs` (16) + unit-тесты `ratings.rs` (7); `app/src/test/.../ratings/RatingAggregatorTest.kt` (9).

## 8. v0.4.0: скорость поиска, источники, UI, cookie sync, сглаживание названий

### 8.1 Кэш жанров и таймауты (`parsers-bridge`)
- `FilterOptionsCache` (`sources/FilterOptionsCache.kt`): потокобезопасный кэш `FilterOptionsDto` в памяти + JSON в `SharedPreferences` (`mangalume_filter_options` / `filter_options_v1`). Позитивные записи сохраняются (TTL 7 дней только для явного обновления), негативные — 30 минут; хорошая запись никогда не затирается плохой; повреждённое хранилище игнорируется; лимит 512 записей.
- `KotatsuSourcesFacade.loadFilterOptions(source, parser, refreshStale)`: горячий путь поиска (`refreshStale=false`) берёт любую позитивную запись без сети; негативная свежая запись уважается; холодный источник получает `withTimeoutOrNull(4 с)`, при неудаче деградирует до сортировок и кэширует негатив. Явные `filterOptions()`/`nativeTags()` (`refreshStale=true`) обновляют устаревший позитив с таймаутом 10 с, сохраняя старые теги при ошибке.
- Таймауты клиента парсеров: connect 5 с / read 10 с / write 10 с / call 12 с; `imageHttpClient()` — производный клиент с connect 15 с / read 30 с / call 45 с (общий пул, cookies, UA/Referer). Константы `KotatsuSourcesFacade.PARSER_*_TIMEOUT_MS` стали `internal`.
- `SearchCoordinator`: `SEARCH_BUDGET_MS = 40_000`, `PINNED_TIMEOUT_MS = 15_000`, `ALL_TIMEOUT_MS = 15_000`, воркеры 5/8 без изменений. Чистые `SearchFanOutPolicy`, `searchFanOutPolicy(scope, discover)`, `isTimeoutFailure(wasTimeout, message)`. Таймауты → `healthStore.recordTimeout(...)` (мягкие), прочие ошибки → `recordFailure` (2 подряд → кулдаун 10 мин).
- `SourceHealthStore`: поля `SourceHealthInfo.timeouts`, `lastTimeoutAt` (аддитивно, старый JSON читается); `recordTimeout`: `TIMEOUT_THRESHOLD = 3` подряд → `cooldownUntil = now + TIMEOUT_COOLDOWN_MS` (5 мин), серия сбрасывается, `failures` не меняются; успех сбрасывает серию; старые таймаут-записи v0.3.1 мигрируют в мягкую серию с очисткой кулдауна.

### 8.2 Каталог: инкрементальное обновление и глубокая досборка новых источников
- `CatalogRefreshPlan(full, refresh)`, `planCatalogRefresh(sources, status, forceFull)`: источники с `lastFullAt > 0` идут в `refresh` (2 страницы новинок, быстро); источники без полного индекса (новый источник вроде MANGALIB, пустой каталог) — в `full` (глубокий проход только по ним) в том же запуске; `forceFull=true` — все в `full`.
- `CatalogIndexer.startRefreshOrFull(sources, tagIds=emptyList(), forceFull=false)`: фаза refresh, затем deep; `start`, `indexNow`, `state` без изменений.
- `AppViewModel.refreshCatalogIndex(language = "ru", forceFull = false)` — новая точка входа; кнопка «Обновить каталог RU» → `refreshCatalogIndex("ru")`, «Все языки» → `refreshCatalogIndex(null, forceFull = true)`, «Собрать каталог RU» → `refreshCatalogIndex("ru")`.

### 8.3 LibSocial / `api.cdnlibs.org` (MANGALIB, YAOILIB, HENTAILIB)
- `RuSourceOverrides` (`sources/RuSourceOverrides.kt`): `refererInterceptor()` добавляет `Referer: https://mangalib.org/` к запросам `api.cdnlibs.org` (без него 403); `cdnlibsSiteId(sourceName)` (MANGALIB=1, YAOILIB=2, HENTAILIB=4); `siteIdInterceptor(siteId)` добавляет `Site-Id` (без него `/api/manga/{slug}` и страницы отвечают 404); `detailsResponseShim()` переписывает `data.summary` из объекта `{"type","content"}` в строку `content` (текущий API vs ожидания парсера).
- `KotatsuSourcesFacade.newParser(source)` для этих источников создаёт производный клиент с `siteIdInterceptor`; общий клиент содержит `refererInterceptor` и `detailsResponseShim`.
- `VerifiedSources`: `OK_COUNT = 402`, `OK_NON_ADULT_COUNT = 310`, `OK_RU_COUNT = 18`, `V04_LIBSOCIAL_ADDED = 2`, добавлены `MANGALIB`, `YAOILIB` в `OK_SOURCE_IDS` и `OK_RU_SOURCE_IDS`.
- `SourceRepository`: `DEFAULTS_VERSION = 4`, `DEFAULT_RU_SOURCE_IDS` включает `MANGALIB` (11 RU-приоритетов); миграция нетронутого набора v0.3.x (18 источников) переводит на v4 (20 источников с MANGALIB и YAOILIB); ручные выборы не трогаются.

### 8.4 Cookie sync WebView ↔ OkHttp
- `WebViewCookieSync` (`sources/WebViewCookieSync.kt`): чистые хелперы `toCookieSyncUrl`, `encodeSetCookieHeader`, `encodeExpiredCookieHeader`, `cookiesForWebView`, `responseCookiesForWebView`, `parseCookieManagerCookies`; `WebViewCookieSync` с `CookieStore` (Android `CookieManager`), реестром активного `PersistentCookieJar`.
- `PersistentCookieJar.saveFromResponse` зеркалит cookie в `CookieManager` (и удаления через `Max-Age=0`), `WebViewJsExecutor` перед загрузкой пушит cookie из jar в `CookieManager`, после/в `finally` забирает `CookieManager.getCookie(url)` по посещённым URL в jar (host-only, `Path=/`) и делает `flush()`.

### 8.5 UI-полировка
- `ui/TitleTags.kt`: `isJunkTagLabel`, `visibleTitleTags` — скрывают `Unknown`/`null`/`n/a`/`#` и т.п. в шапке тайтла, карточках и пикере жанров; «Жанры не указаны» при пустом списке.
- `FilterSheet` / `SearchHubSheet` / `ReaderSettingsSheet`: `sheetGesturesEnabled = false` (M3 1.4.0), `NoOverscroll` (`LocalOverscrollFactory` с no-op `OverscrollEffect`) — прокрутка за край больше не трясёт и не закрывает шторку; закрытие по X (48dp), scrim и Back.
- Тач-таргеты ≥48dp у `CircleIconButton` и ключевых кнопок; `Pill(isSelected=…)`, `MlSegmented` (`selectableGroup`/`Role.RadioButton`), `SettingOptionRow` (`Role.RadioButton`), нижние вкладки `Role.Tab` с `contentDescription=null` у иконки.
- `SettingsScreen`: `statusBarsPadding()` на `LazyColumn`, `MlTopHeader(statusBarPadding=false)` — заголовки секций не заезжают под статус-бар; дубли импортов удалены.
- `SourcesScreen`: таймаут-кулдаун (`cooldownUntil > now && failures == 0`) считается проблемным, показывается «Таймаут-кулдаун · до HH:mm» и «Таймауты подряд: N».
- `ReaderScreen`: раздел «Для этого тайтла», «Как в настройках» (v0.3.1); кнопка в `EndOfChapterPill` ≥48dp.

### 8.6 Рейтинг: сглаживание томов
- `rust/src/ratings.rs`: `normalize_title(raw)` (используется для основного и альт-названий в `RatingRow::new`/`RatingIndex::aggregate`): срезает хвостовые маркеры тома/части (`том 5`, `т. 5`, `vol. 3`, `volume 5`, `часть 5`, `part 5`, `книга 5`, `глава 5`, `chapter 5`, `ch 5`) только если база после нормализации ≥ 2 символов; голые числа (`Берсерк 2`) и названия из одного маркера не срезаются.
- Тесты: `ratings.rs` unit 7, `ratings_tests.rs` 16.

### 8.7 v0.4.0 тесты
- App: 129 unit-тестов (`VerifiedSourcesRuTest`, `CatalogRefreshPlanTest`, `TitleTagsTest`, `FilterOptionsCacheTest` и др. — см. файлы `app/src/test/...`).
- Rust: 91 тест (lib 23, catalog 11, core 11, features 8, filter 13, ratings 16, v03_catalog 9).
- Мост (быстрые, без сети): 32 теста (`SearchPagingTest` 9, `FilterTagMappingTest` 5, `FilterOptionsCacheTest` 6, `WebViewCookieSyncTest` 9, `RuSourceOverridesTest` 3); сетевые `SourceAuditTest`, `CatalogDeepAuditTest`, `RussianSourcesProbeTest` — диагностические, запускаются отдельно.

## 9. v0.5.0: ИИ-поиск с веб-этапом, вертикальная лента, исправления QA

### 9.1 ИИ-поиск (`app/.../ai/`, `ui/screens/AiSearchScreen.kt`, `ui/AppRoot.kt`, `AppViewModel`)
- **Провайдер**: OpenAI-совместимый `POST {base}/chat/completions` (`base` по умолчанию `https://api.airaw.top/v1`), модель `deepseek-v4.1-flash`, `reasoning_effort` ∈ `low|medium|high` (по умолчанию `high`), `temperature 0.25`, `response_format: {"type":"json_object"}`, `max_tokens 3000/3600`. Ключ и настройки: `local.properties` (`mangalume.ai.base/key/model/reasoning`, gitignored) → `BuildConfig.AI_API_BASE/AI_API_KEY/AI_MODEL/AI_REASONING`; в рантайме переопределяются в «Настройки → ИИ-поиск» (prefs `mangalume_prefs`, ключи `ai_*`; пустые = BuildConfig). В исходниках/репозитории ключа нет.
- **План запроса** (`AiIntent.kt`, `AiPrompt.kt`): строгий JSON `{queries[], includeTags[], excludeTags[], tagMode, sort, explanation, titleHints[]}`; канонизация тегов по 89-теговому словарю (`AiTagCatalog`, id/метка/алиас/комма-список), удаление неизвестных и adult-тегов при 18+ off, дедуп, лимиты: 3 запроса, 5 include, 4 exclude, 5 hints, explanation ≤ 200. Битый JSON → детерминированный fallback (ключевые слова, распознавание тегов/«без …», включая русские словоформы -й/-ь). `planCacheKey(query, adult, language)` = `v1|<нормализованный запрос (lowercase, ё→е)>|a=0/1|l=<lang>`; кэш планов `AiPlanCache` (prefs, 40 записей) + память (50).
- **Пайплайн** (`AiSearchController.kt`): план (LLM, 1–2,5 с) → параллельно: каталог (`catalogSearch` по терминам плана, 3 прохода), live-источники (до 8 источников, 4,5 с/источник, бюджет 7 с), веб-поиск (бюджет 8 с), резолв топ-4 веб-тайтлов в источники (до 3 с/вызов, бюджет 4 с) → синтез (LLM, таймаут 20 с, 3600 токенов) + `ratings.aggregate` батчами. Отмена при уходе/смене запроса/18+ off.
- **Веб-поиск** (`AiWebSearch.kt`): keyless-эндпоинты AniList GraphQL (`genre_in/tag_in/genre_not_in/tag_not_in`, `isAdult:false`), Shikimori (`genre[]`, `censored=true`, русские названия), Википедия RU (описательный UA), Bing HTML, DuckDuckGo HTML/Lite, Jikan — ≤1–2 вызова на сервис, per-call 5,5 с, общий бюджет 8 с, ошибки глушатся. Встроенного web-search у провайдера нет (проверено: `tools:[{type:"web_search"}]` → 400, `:online` → 404).
- **Синтез**: JSON кандидатов (до 26 локальных + 12 веб, поле `web`) + веб-контекст; ответ `{picks:[{id,reason}], extraQueries[], webSummary}`; id валидируются, причины ≤ 140, лишние запросы ≤ 2; при ошибке/таймауте — локальный порядок и причины.
- **Локальный ранжинг** (`AiRanking.kt`): вес тегов по порядку include + покрытие + совпадения фраз/токенов в title/altTitles/description/тегах + titleHints + рейтинг (вес зависит от sort); жёсткое исключение exclude-тегов; `canonicalTagIds` (`Models.kt`) возвращает `LinkedHashSet` (детерминированный порядок). `AiSearchPlan` → `FilterDto` через `filterForPlan(...).sanitized(adultAllowed)`.
- **UI**: кнопка-искра в шапке поиска + градиентная карточка «ИИ-поиск»; экран: hero, поле описания, чипы-примеры, история (10), стадии с секундами и чипами плана, карточка «ИИ понял запрос», строка «Веб-поиск: … · найдено N упоминаний» + `webSummary` или «Веб-поиск недоступен/выключен», сетка карточек с средним рейтингом и «Почему подходит», секция «Из сети» (без имитации читабельности, ссылка «Открыть на сайте»), пустые/ошибочные состояния с «Повторить»/«Настроить ИИ».
- **Настройки → «ИИ-поиск»**: base URL, API-ключ (PasswordVisualTransformation + глаз), модель, глубина размышлений (Низкое/Среднее/Высокое), «Проверить подключение» (`GET /models`, fallback мини-чат), «Сбросить к значениям по умолчанию», переключатель «Искать в интернете» (default ON). Ошибки: 401/403 → «Неверный или просроченный API-ключ…», 404 модели, 429, 5xx, таймаут, сеть; авто-повтор без `reasoning_effort`/`response_format`/`max_tokens`, если шлюз их отверг.

### 9.2 Ридер: «Вертикально» — сплошная лента
- `ReaderScrolling.kt`: `readerUsesContinuousScroll(mode)` (VERTICAL/WEBTOON → true), `readerPageGapDp(mode)` (VERTICAL=3, WEBTOON/PAGED=0), `ReaderTapZone`/`readerTapZone(x,width)`, `READER_SCROLL_FRACTION = 0.85f`, `readerScrollDistancePx(viewport, forward)`.
- `ReaderScreen`: `VerticalPager` удалён; VERTICAL и WEBTOON используют один непрерывный `LazyColumn` (зум/панорамирование `zoomGestures` + `graphicsLayer`, `userScrollEnabled = !zoomed`), `ContinuousStripItem` (для VERTICAL — разделитель 0.12 alpha 3dp), `ContinuousEndCard` в конце списка; `EndOfChapterPill` только для PAGED. Тапы: PAGED — как раньше; continuous — центр chrome, левая/правая треть `animateScrollBy(±85% viewport)` (боковые зоны неактивны при зуме). Громкость — `readerScrollDistancePx`. Прогресс — `listState.firstVisibleItemIndex` → `onPageChanged`.

### 9.3 Исправления QA (Rust / Kotlin / мост)
- **Rust `catalog.index`**: параметр `preserveEnriched: bool = false`; при `true` (live-поиск, `SearchCoordinator` → `core.catalogIndex(all, preserveEnriched = true)`) новая запись мержится в сохранённый `title_json` (`merge_catalog_title`: пустые alt/authors/description/rating≤0/null-поля не затирают существующие; более богатый набор канонических тегов сохраняется; `updatedAt = max`). Индексатор использует `false` (замена). `IndexTitlesWith` в `store.rs`.
- **Rust `backup.import`**: требует явное числовое поле `schema` (`{"schema":1...}`); `{}` / `{"library":[]}` отклоняются.
- **Rust `updates.sync`**: при `!isBaseline && chapters.isEmpty()` — ранний no-op (снимок и инбокс не стираются).
- **Rust `library.migrate`**: переносит `chapter_read`, `title_chapters`, `update_inbox` на новый ключ (chapter_key `old:rest` → `new:rest`, `sourceId`/`key` в JSON обновляются) и сохраняет исходный `readAt` истории.
- **Rust `ratings::load_index`**: исключает строки adult (`content_rating_norm = 'ADULT'` или тип `HENTAI/DOUJINSHI/GAME_CG/ARTIST_CG`).
- **`SourceHealthStore.isHealthy`**: истёкший жёсткий кулдаун снова делает источник здоровым (блокировка только при `cooldownUntil > now` или `failures >= 2 && cooldownUntil <= 0`); `SourcesScreen` синхронизирован и обновляет `now` раз в 30 с.
- **`FilterDto.sanitized`**: дедуп `includeTags/excludeTags/states/types/contentRatings`, include/exclude непересекающиеся, исключения (включая adult-only теги) сохраняются при 18+ off; adult-теги/типы/рейтинги чистятся только во включаемых списках.
- **`SourceRepository.enableAllIncludingUnverified`**: всегда аддитивно (`enabledIds + targets`).
- **Мост**: `PooledSearchParser.mutex` (сериализация `getList` на общем парсере), `detailsParsers.computeIfAbsent`, `WebViewJsExecutor.onPageFinished` продолжает опрос при `null`; `detailsParserFor/searchParserFor` используют `newParser(source)`.
- **`DownloadManager`**: `Semaphore(3)` на главы, `fetchBytes` читает поток с лимитом `MAX_PAGE_BYTES` (64 МБ) при chunked `Content-Length = -1`, отменённый job не удаляет папку, если уже запущен новый job с тем же id.
- **`UpdateManager`**: `UpdateInfo.digest` из GitHub API; `parseSha256Digest`/`sha256Hex`; `download` требует `https://github.com/...`, переиспользует кэш только при совпадении SHA-256 (или известного размера, если digest отсутствует), проверяет SHA-256 скачанного `.part`.
- **`CatalogIndexer`**: `runToken` (cancel/start) — отменённый job не перезаписывает состояние нового; `publish`/`updateIfCurrent`.
- **`SearchCoordinator`**: `@Volatile requestCounter`, `skippedNotHealthy` по `rawSelected`.
- **`AppViewModel`**: `bind` success snackbar только при `PHASE_DONE`; `closeReader()` без `refreshHistory()`; очистка кэша обложек при 18+ off в `Dispatchers.IO`.
- **`SettingsScreen`**: смена языка контента вызывает `enableLanguage`/`setLanguageFilter` и `refreshSearch`; смена строгости — `refreshSearch`.

### 9.4 v0.5.0 тесты
- App: 185 unit-тестов (`ai/`: AiConfigTest 9, AiIntentTest 13, AiPromptTest 4, AiRankingTest 12, AiWebSearchTest 11; ReaderContinuousScrollTest 4; UpdateDigestTest 3; плюс существующие).
- Rust: 96 тестов (lib 23, catalog 11, core 11, features 8, filter 13, ratings 16, v03_catalog 9, v05_fixes 5).
- Мост: 32 быстрых теста (без сети).

## 10. v0.6.0: смысловой ИИ-поиск (конкретные произведения по сюжету) и компактный верх экрана поиска

### 10.1 Модель плана, парсер и кэш v2 (`ai/AiIntent.kt`, `ai/AiPrompt.kt`)
- **Новые типы**: `@Serializable data class AiTitleCandidate(title: String, altTitles: List<String>, why: String, confidence: Float)`. В `AiSearchPlan` добавлены `titleCandidates: List<AiTitleCandidate> = emptyList()` и `plotKeywords: List<String> = emptyList()` — значения по умолчанию сохраняют совместимость со старым кэш-JSON.
- **Константы**: `MAX_TITLE_CANDIDATES = 8`, `MAX_TITLE_ALT = 4`, `MAX_TITLE_CANDIDATE_CHARS = 120`, `MAX_ALT_CHARS = 120`, `MAX_WHY_CHARS = 160`, `MAX_PLOT_KEYWORDS = 5`, `MAX_PLOT_KEYWORD_CHARS = 80`.
- **Промпт стадии A** (`planSystemPrompt`): роль — эксперт по манге/манхве/манхуа/вебтунам/аниме (включая официальные русские издания); схема `{titleCandidates[{title, altTitles[], why, confidence}], queries[], plotKeywords[], includeTags[], excludeTags[], tagMode, sort, explanation, titleHints[]}`. `titleCandidates` — ПЕРВИЧНЫЙ результат: 1–8 реально существующих произведений под описанный сюжет (`title` — русское официальное название, если есть, иначе английское/ромадзи; `altTitles` до 4; `why` — одно короткое предложение на русском; `confidence` 0..1), порядок по релевантности, не выдумывать (лучше пропустить). Пример: «в мире почти не осталось мужчин» → «Конец света для гарема» (World's End Harem), «Рай наоборот» (Parallel Paradise). `queries` — 2–3 смысловые фразы сюжета (RU + 1–2 EN), не жанровые; `plotKeywords` — 2–5 коротких сюжетных фраз; `includeTags` — только поддерживающие 0–5 и не должны отсекать найденные произведения; `excludeTags` — для «без X»; правило 18+ не изменилось.
- **Парсер** устойчив: принимает объекты или плоские строки; алиасы `altTitles/alt/alternativeTitles`, `why/reason`; `confidence` числом или числовой строкой, clamp 0..1, по умолчанию 0.5; дедуп по нормализованным основному/альт-названиям; у альт-названий дедуп, отбрасывание эха основного, лимит 4; порядок сохраняется; лимит 8. `plotKeywords` (алиас `keywords`) при отсутствии выводятся `derivePlotKeywords(rawQuery)`: до 4 значимых слов, отбрасываются оговорки «без/кроме/without», «не» сохраняется («почти не осталось мужчин» не теряет слов). `titleHints` при пустом заполняются основными названиями топ-5 кандидатов. План принимается, даже если заполнены только `titleCandidates`. `fallbackPlan` оставляет `titleCandidates` пустым и заполняет `plotKeywords`.
- **Кэш v2**: `planCacheKey` — префикс схемы поднят `v1|` → `v2|`, старые кэшированные планы только по тегам игнорируются. `AiPlanCache` без изменений: prefs 40 + память 50.

### 10.2 Пайплайн: резолв, поиск, веб, синтез (`ai/AiSearchController.kt`, `ai/AiWebSearch.kt`, `ai/AiRanking.kt`, `ai/AiPrompt.kt`)
- **Происхождение и приоритет**: новое `AiOrigin.AI_TITLE("подбор ИИ")`; приоритет `AI_TITLE 4 > CATALOG 3 > LIVE 2 > WEB_RESOLVED 1`. `originFor` повышает тайтлы, нечётко совпавшие с именами топ-6 кандидатов (≤ 24 имён сопоставления), до `AI_TITLE`.
- **Резолв названий в каталоге** (параллельные `async` в стадии B): до 12 поисковых имён по топ-6 кандидатам (`candidateSearchNames`: основное + до 2 языково-подходящих альт-названий); каждое — `core.catalogSearch(name, FilterDto(excludeTags=plan.excludeTags, sort="relevance"))`, лимит 30, `includeAdult=adultAllowed`, БЕЗ `includeTags`; нечёткие совпадения → `AI_TITLE`, прочие попадания → `CATALOG`. Разделение языков применяется в конце.
- **Резолв названий в live-источниках** (параллельно): до 3 имён `liveResolutionNames` (по одному языково-подходящему названию на топ-3 кандидатов: ru → кириллица, en → латиница) × до 6 включённых/видимых/здоровых источников нужного языка, закреплённые первыми, сломанные пропускаются; `facade.search(src.id, name, null, 0)`, параллельность 6, 3,5 с на вызов, общий бюджет 5 с; в результаты попадают только нечётко совпавшие названия с `AI_TITLE`; ошибки тихие (без штрафов здоровью).
- **Семантический этап каталога**: проход 1 — безусловный FTS по названиям кандидатов (лимит 30, только `excludeTags`); проход 2 — FTS по `plan.plotKeywords + catalogSearchTerms(plan, rawQuery)` (дедуп, лимит 12; только `excludeTags`, релевантность); строгий include-tag FTS-проход удалён; проход 3 — обзор по тегам только при набранных < 6 (первые 3 `includeTags`, режим «любой», `CATALOG`).
- **Live-поиск**: один смысловой запрос на источник (`semanticLiveQueries`: основное название топ-кандидата → `plotKeywords` → `plan.queries` → `rawQuery`, до 2 вариантов, берётся первый); прежние 8 источников / 4,5 с на источник / бюджет 7 с.
- **Веб-этап** (`AiWebSearch.kt`): AniList — до 2 поисков по названиям кандидатов (латиница/ромадзи, `perPage 4`) + тематический запрос по тегам только как дополнительный (максимум 3 вызова AniList); Shikimori — до 2 текстовых поисков по кандидатам (кириллица), жанровый список только при пустых `titleCandidates`; Jikan — первое имя кандидата латиницей/ромадзи; Википедия — локализованное имя топ-кандидата + «манга»/«manga» (описательный UA); Bing/DDG — основной запрос = сырое описание пользователя (+ « манга», если нет «манг»/«manga»), дополнительный вызов Bing по топ-кандидату; сбои Jikan/DDG тихие. Таймауты: `PER_CALL_TIMEOUT_MS = 6_800` (было 5 500), `TOTAL_BUDGET_MS = 9_500` (было 8 000); `MAX_MERGED_MENTIONS = 32` (было 24); структурированные упоминания и `unmatchedStructured`, совпавшие с кандидатами, сортируются первыми; веб-упоминания, совпавшие с кандидатами, получают `AI_TITLE`.
- **Чистые помощники сопоставления** (`AiWebSearch.kt`): `normalizeTitleSpaced`, `titleMatchTokens`, `titleStringsMatch`, `titleMatchesAnyName`, `mentionMatchesAnyName`, `candidateLatinName`, `candidateCyrillicName`, `candidateSearchNames`, `candidateMatchNames`, `orderNamesForLanguage`, `liveResolutionNames`, внутренние `WebTask` (с `queryText`) и `buildTasks`. Нечёткое совпадение: нижний регистр + ё→е; компактный ключ (только буквы/цифры) — точное равенство; вхождение компактного ключа, если короткий ключ ≥ 6 символов; иначе пересечение токенов (токены ≥ 3 символов, общие стоп-слова удалены) — ≥ 2 общих токена при вложенности ≥ 0,75 ИЛИ Jaccard ≥ 0,75. Одиночные общие слова («Гарем», «World», «Harem Academy» против «World's End Harem») отклоняются.
- **Синтез (стадия C)** (`rankingSystemPrompt` / `rankingUserPrompt`): оценка кандидатов по СЮЖЕТУ/описанию (название, описание, `why`, веб-данные); запрещено выбирать только за совпадение жанров/тегов и отклонять теговые совпадения с другой завязкой; приоритет кандидатам из `plan.titleCandidates` с подтверждённым сюжетом; пустой `picks`, если подходящих нет; `reason` объясняет связь с сюжетом (≤ 110 символов); `webSummary` называет конкретные произведения; `extraQueries` — по сюжету/названиям. В пользовательский промпт добавлены `titleCandidates` (название, альт-названия, `why`, `confidence`) и `plotKeywords` как высокозначимая подсказка. `MAX_PICKS` = 20. Вход синтеза: `prioritizeAiTitleMatches(ranked, 12)` ставит все совпадения `AI_TITLE` (≤ 12) первыми в кандидаты LLM, предварительные результаты, батч рейтингов и финальный fallback; остальные — в ранжированном порядке.
- **Бюджет токенов/времени**: провайдер считает токены размышлений внутри `max_tokens`; при `reasoning_effort: high` наблюдалось 2238–3883 токена размышлений на вызов плана. `PLAN_MAX_TOKENS = 8000` (было 3000; при 3000 — `finish_reason=length` с пустым `content` → fallback-план), `RANKING_MAX_TOKENS = 6500` (было 3600), `PLAN_TIMEOUT_MS = 30_000` (было 25 000), `RANKING_TIMEOUT_MS = 20_000`.

### 10.3 Семантический ранжировщик (`ai/AiRanking.kt`, `rankLocalTitles`)
- **Сортировка**: обычная по очкам (score ↓ → rating ↓ → title lowercase → key). `RankedLocal` получил опциональные поля `semanticTitleMatch: AiTitleCandidate? = null`, `titleMatch: Boolean = false`, `hasSemanticMatch: Boolean = false`.
- **Веса**: совпадение с кандидатом — точное `90 + 10*conf` (90–100); вложенность (компактная строка ≥ 6 символов или токенная вложенность, для одного токена длина ≥ 6) `62 + 16*conf` (62–78); Jaccard токенов ≥ 0,7 при ≥ 2 общих токенах `42 + 12*conf` (42–54); накапливается только лучший кандидат. `titleHints`: точное 40 / вложенность 30 / токены ≥ 0,75 24–30 (максимум 40). Сюжетная фраза в названии/альт-названии: 44 за точное / 38 за вложенность по границе слова (максимум +3 за каждое доп. попадание, 2 доп. хита). Сюжетная фраза в описании: 24. Покрытие токенов сюжета: `22 * Σвесов / N` (вес 1.0 — название, 0.75 — описание, N ≤ 14; совпадения только по меткам тегов отдельно ограничены 3,0). Порог присутствия семантики: +28 при любом семантическом сигнале. Теги только поддерживают и ограничены 8,0 (веса по индексу 2,0 / 1,7 / 1,4 / … минимум 0,7 + покрытие 1,0 «все» / 0,6 «любой»). `excludeTags` по-прежнему жёстко отсекают. Происхождение: `AI_TITLE` 8, `WEB_RESOLVED` 4, `LIVE` 1, `CATALOG` 0. Рейтинг: база `rating*0.2`, при `sort=rating` `+0.4*rating`, при популярности `+0.3*rating`.
- **Гарантия**: любой семантический кандидат (≥ 29,18) выше абсолютного максимума чисто тегового (25).
- **Причины**: кандидат — «Совпадает с «<title>» — <why>» (≤ 150); `titleHints` — «Совпадает с названием из запроса: «…»»; сюжет — «Совпадает с описанием: «…»» (+ « · Жанры: …»); только теги — «Жанры: …».
- **Кандидаты для LLM**: `encodeLlmCandidates`/`buildLlmCandidates` отображают `AI_TITLE` → `ai-title`; `webInformed` выставляется только для `WEB_RESOLVED`.

### 10.4 UI ИИ-экрана (`ui/screens/AiSearchScreen.kt`, чистые помощники — `ui/AiSearchDisplayTest.kt`)
- Чип-пример «Мир без мужчин» подставляет запрос «манга про то, как в мире почти не осталось мужчин» (первым, выделен; прежние чипы сохранены).
- «Как это работает»: 3 шага «Понимает сюжет / Проверяет везде / Подбирает и объясняет»; подсказки прогресса — про сюжет.
- Карточка плана: блок «ИИ вспомнил похожие произведения» (до 4 чипов-кандидатов в формате «Primary (Alt)», у топ-кандидата — искра, строка `why` мелким шрифтом для топ-2, `contentDescription` для остальных); группа «Поисковые фразы» — чипы `queries` + до 3 чипов `plotKeywords`.
- Карточки результатов с `AI_TITLE`: метка «Почему подходит · подбор ИИ» + мелкая мятная строка «Точное совпадение с описанием» над причиной ранжирования; `WEB_RESOLVED` без изменений — «… · найден в сети». Подзаголовок результатов добавляет «подбор по сюжету» при непустых `titleCandidates`. Пустые/ошибочные подсказки обновлены (описать завязку/героев или убрать «без …», пример «манга про мир, где почти не осталось мужчин»). Сигнатуры `AiSearchScreen(vm)` и `AiSearchEntryCard` не изменены.

### 10.5 Компактный Search screen (`ui/screens/SearchScreen.kt`, `ui/screens/AiSearchScreen.kt`)
- Градиентная карточка «ИИ-поиск» удалена с экрана поиска; ИИ-поиск открывается только кнопкой-искрой в шапке (справа вверху, круг `primaryContainer`). `AiSearchEntryCard` оставлен в `AiSearchScreen.kt` для совместимости, из `SearchScreen` не вызывается.
- Под строкой поиска — компактная пилюля-сводка «Закреплённые (N)» / «Все проверенные (N)» + « · фильтров: K» с иконкой `Tune` и шевроном `ExpandMore/ExpandLess`; тап переключает `controlsCollapsed` (`rememberSaveable`); ряд чипов области и `LazyRow` активных фильтров — внутри `AnimatedVisibility(visible = !controlsCollapsed)` в `Column`.
- Автосворачивание: `LaunchedEffect(state.requestId)` ставит `controlsCollapsed = true` на каждом новом поисковом запросе (сетка прокручивается наверх); при `requestId == 0` — развёрнуто.
- Панель каталога в не-idle экране поиска показывается только при `discover || catalog.active` (`discover = state.query.isBlank() && state.filter.activeCount() == 0`).
- `CoverageCard(compact = !discover)`: компактный однострочный статус через `coverageCompactLine(state)` — активен → «Ищу… <done>/<total>[ · найдено N][ · ошибок N]»; завершён → «Найдено N[ · ошибок N]»; `totalSelected == 0` → как `coverageLine`. Подстрока скрыта, пока не раскрыты детали по источникам; при активном поиске — `TextButton` «Стоп», иконка обновления, шеврон раскрытия деталей по источникам (`AnimatedVisibility`); паддинги компактной карточки 6dp, радиус 18dp, прогресс 4dp; развёрнутый режим (`discover`) без изменений поведения.
- Плотность сетки: верхний паддинг 2dp, `contentPadding` сверху 6dp, `verticalArrangement` 12dp; верхний паддинг активных фильтров 10 → 6dp, ряда области 10 → 6dp.

### 10.6 Тесты v0.6.0
- App: **213 unit-тестов** (0 ошибок): `ai/AiConfigTest` 9, `ai/AiIntentTest` 19, `ai/AiPromptTest` 5, `ai/AiRankingTest` 18, `ai/AiWebSearchTest` 18, `ui/AiSearchDisplayTest` 8 + существующие 136. +28 к v0.5.0 (185 → 213).
- Rust: 96 тестов (без изменений). Мост: 32 быстрых теста (без изменений; код Rust и моста в 0.6.0 не менялся).

## 11. v0.7.0: recall/precision ИИ-поиска, ленивое обогащение описаний, FTS-префиксы, новые RU-источники

### 11.1 План, капы, промпты, кэш v3 и стеммер (`ai/AiIntent.kt`, `ai/AiPrompt.kt`)

- **Стадия A** (`planSystemPrompt`): `titleCandidates` — **8–12** реально существующих произведений (канонические и менее известные названия, порядок по релевантности; не выдумывать). Обязательный пример must-recall для «исекай + огнестрельное оружие»: «Врата: Там бьёт дальнобойная артиллерия» ↔ `GATE` / `Gate: Jieitai Kanochi nite, Kaku Tatakaeri` / «Врата: Там бьются наши воины»; прежний пример «Конец света для гарема» / World's End Harem + «Рай наоборот» / Parallel Paradise сохранён.
- `altTitles` — до **5** названий на разных языках (RU + EN/ромадзи); `queries` — **3–5** фраз, смешивающих сюжетные описания и комбинации «жанр + устройство/антураж» в именительном падеже («исекай огнестрельное оружие», «попаданец армия оружие», «guns military isekai»); `plotKeywords` — **4–8** существительных/синонимов/EN-слов («огнестрельное оружие», «автомат», «пистолет», «армия», «военные», «перестрелка», «guns», «military»); `includeTags` — **0–4**, только поддерживающие. Правила `excludeTags` и 18+ не изменились.
- **Стадия C** (`rankingSystemPrompt` / `rankingUserPrompt`): `MAX_PICKS` **20 → 40** — выбираются **все** реально подходящие кандидаты (до 40, лучшие первыми); чисто теговые совпадения с неправильной завязкой отклоняются; `reason` объясняет связь с сюжетом (≤ 110 символов); `MAX_EXTRA_QUERIES` **2 → 3**; `webSummary` называет конкретные произведения.
- **Капы и парсер** (`AiIntentParser`): `MAX_TITLE_CANDIDATES` **8 → 12**, `MAX_TITLE_ALT` **4 → 5**, `MAX_QUERIES` **3 → 5**, `MAX_PLOT_KEYWORDS` **5 → 8**, `MAX_TITLE_CANDIDATE_CHARS` **120 → 140**; `MAX_CATALOG_TERMS = 14`, `MAX_CATALOG_TOKENS = 6`, `MAX_STEM_TERMS = 6`, `MAX_STEM_TOKENS_PER_TERM = 6`. `planCacheKey` — префикс схемы `v2|` → **`v3|`**: старые планы инвалидированы (кэш `AiPlanCache` без изменений: prefs 40 + память 50).
- **Стемминг** (чистые помощники):
  - `russianStemToken(token)` — кириллический токен от 4 символов; 49 окончаний, самые длинные первыми; основа ≥ 3 символов; латиница и цифры возвращаются без изменений. Примеры: «огнестрельным/огнестрельное/огнестрельного» → «огнестрельн», «оружием/оружие/оружия» → «оруж», «мужчины» → «мужчин», «мире» → «мир», «армия» → «арм».
  - `stemmedSearchTerms(plan, rawQuery)` — до 6 стем-терминов через пробел: «исекай с огнестрельным оружием» → «исекай огнестрельн оруж».
  - `catalogSearchTerms` теперь включает `plotKeywords` (дедуп, лимит 14).

### 11.2 Rust FTS: явные префиксные запросы (`rust/src/store.rs`)

- `parse_starred_fts_query(query)`: токены, оканчивающиеся на `*` (длина ≥ 3 символов), становятся FTS5-терминами-префиксами (`"огнестрельн"* "оруж"*` соответствует «огнестрельное оружие» / «огнестрельным оружием»), остальные токены остаются точными фразами. Префиксный запрос выполняется **до** обычного точного FTS.
- Обычный поиск без `*` сохраняет прежнее поведение: точный FTS + LIKE-fallback; существующие LIKE/partial-token тесты не изменены.
- Новые тесты (+2): `parse_starred_fts_query_builds_prefix_terms`, `catalog_search_matches_stemmed_prefix_plot_words`. Rust: **96 → 98** тестов, lib **23 → 25**. Android `.so` пересобрана для `arm64-v8a` и `x86_64`.

### 11.3 Лимиты и этапы поиска/каталога (`ai/AiSearchController.kt`, `ai/AiRanking.kt`)

- **Лимиты результатов/кандидатов**: `MAX_LOCAL_RESULTS` **24 → 48**, `MAX_LLM_LOCAL` **26 → 48**, `MAX_LLM_WEB` **12 → 16**, `MAX_WEB_ONLY` **6 → 8**; `AI_TITLE_LLM_ENSURE` **12 → 20**, `AI_TITLE_MAX_CANDIDATES` **6 → 10**, `AI_TITLE_MAX_NAMES` **12 → 20**, `AI_TITLE_MAX_MATCH_NAMES` **24 → 40**, `AI_TITLE_LIVE_NAMES` **3 → 4**, `AI_TITLE_LIVE_SOURCES` **6 → 8**; `CATALOG_TITLE_LIMIT` **30 → 40**, `CATALOG_PAGE_LIMIT` **60 → 80**, `CATALOG_BROWSE_LIMIT` **60 → 80**; `AI_RATINGS_LIMIT` **40 → 48**; новые `AI_SEMANTIC_TERMS_MAX = 14`, `AI_STEMMED_TERMS_MAX = 6`, `AI_PLOT_STEM_TOKENS_MAX = 6`.
- **Live-этап**: `AI_LIVE_SOURCES` **8 → 12**, `AI_LIVE_BUDGET_MS` **7 000 → 8 500** (4,5 с на источник и параллельность 8 сохранены); `AI_TITLE_LIVE_BUDGET_MS` **5 000 → 6 000** (3,5 с на вызов сохранено).
- **Бюджет LLM**: `PLAN_MAX_TOKENS` **8 000 → 10 000**, `PLAN_TIMEOUT_MS` **30 000 → 40 000**, `RANKING_MAX_TOKENS` **6 500 → 9 000**, `RANKING_TIMEOUT_MS` **20 000 → 30 000**.
- **Этап каталога** (`runCatalogStage`): проход 1 — FTS по названиям кандидатов (10 кандидатов / 20 имён, лимит 40); проход 2 — FTS по `plotKeywords + catalogSearchTerms` (≤ 14, лимит 80); проход 2b — звёздчатые стемы (`stemmedSearchTerms`, каждому токену добавляется `*`, например «огнестрельн* оруж*», лимит 80) + отдельные стемы `plotKeywords` (≤ 6, лимит 80); проход 3 — обзор по тегам выполняется **всегда** при непустом `includeTags` (раньше — только при набранных < 6): объединённые топ-3 тега + по одному обзору на каждый топ-тег (`tagMode any`, `excludeTags`, `sort=rating` при сортировке плана `relevance`, лимит 80, происхождение `CATALOG`). FTS-проходы по-прежнему только с `excludeTags` и релевантностью; `includeTags` никогда не отсекают FTS жёстко.
- **Ранжировщик**: веса v0.6.0 не менялись (точное 90+10c, вложенность 62+16c, Jaccard 42+12c, `titleHints` 24–40, сюжетная фраза в названии 44/38, в описании 24, покрытие токенов `22 * …`, порог +28, теги ≤ 8, `AI_TITLE` +8, рейтинг ≤ 2).

### 11.4 Ленивое обогащение описаний (`AiSearchController.kt`, `AiRanking.kt`, `AiWebSearch.kt`)

- **Причина**: в каталоге описания были только у **3 из 26 440** тайтлов. После сбора пула (каталог + резолв названий в каталоге/live) в контроллере запускается `async`-обогащение параллельно с live-разветвлением и веб-этапом.
- **Выбор целей**: предварительный рейтинг — `AiRanking.rankLocalTitles`; цели — новый `AiRanking.selectDescriptionEnrichmentTargets`: сначала до `ENRICH_MAX_AI_TITLES = 20` тайтлов `AI_TITLE`, всего до `ENRICH_MAX_TARGETS = 40`; только пустое описание или короче `ENRICH_MIN_DESCRIPTION_CHARS = 20`, видимые тайтлы с известным `sourceId`.
- **Загрузка** (`fetchTitleDetails`): `Semaphore(6)`; на вызов `withTimeoutOrNull(2_800ms) { withContext(IO) { facade.details(sourceId, title) } }`; общий лимит `withTimeoutOrNull(5_000ms)`; задачи запускаются в `scope` контроллера и отменяются в `finally`; ошибки тихие, без штрафов здоровью источников; проверяется `isCurrent`.
- **Слияние** `mergeEnrichedTitle(base, details)` (чистая функция в `AiWebSearch.kt`): сохраняет идентичность (`key`, `sourceId`, `sourceName`, `url`, `publicUrl`); берёт более богатые `description`, `tags`, `rating`, `altTitles`, `authors`, `state` и контентные поля, если в базе их нет. Записи пула заменяются; выполняется best-effort `core.catalogIndex(enriched, preserveEnriched = true)` (только видимые тайтлы), предварительные результаты публикуются заново, финальное ранжирование идёт по обогащённому пулу. Для `mergeEnrichedTitle` есть unit-тесты.

### 11.5 Финальная сборка, короткие названия и веб (`AiRanking.kt`, `AiWebSearch.kt`)

- **`AiRanking.assembleFinalResults`**: при валидных `picks` LLM — сначала `picks` (локальные ≤ 48, веб ≤ 8), затем оставшиеся локальные кандидаты с `hasSemanticMatch || origin == AI_TITLE` (чисто теговые исключены) до 48 с причиной `local.reason`, затем оставшиеся веб-упоминания `AI_TITLE` до 8 (дедуп по `id` + нормализованному названию). Fallback при пустых `picks` не изменился.
- **Короткие названия**: позиционное правило для одного слова — слово длиной ≥ 4 символов должно совпадать с **самым первым** словом названия из ≥ 3 слов (стоп-слова учитываются). `Gate` находит «GATE: Where the JSDF Fought», «GATE - Jieitai Kanochi nite, Kaku Tatakaeri», «Gate 0: Jieitai...», но отклоняет «Steins;Gate 0», «The New Gate», «Врата Штейна», «Gatekeeper»; «Врата» находит «Врата: Там бьются наши воины». То же правило применяется в `AiRanking.matchTitleCandidates` (уровень вложенности `62 + 16c`) и `titlesLikelySame`.
- **Имена кандидатов**: `candidateSearchNames` по умолчанию 10/20, `candidateMatchNames` — 10/40, `liveResolutionNames` учитывает `maxNames` (4-й кандидат).
- **Веб-этап**: ищутся топ-3 кандидата по названию (AniList — 3 вызова по названиям + тематический тег-запрос, всего до 4; Shikimori — до 3); Jikan, Википедия, Bing, DuckDuckGo без изменений; таймауты 6,8 с на вызов / 9,5 с общий сохранены.

### 11.6 Источники и мост v0.7.0: проверенные списки, Grouple Referer + `mtr`, defaults v5, adult-дефолты, профили каталога

- **Первичная проба**: `RussianSourcesProbeTest.probeCandidates`, 16 непроверенных RU-парсеров, бандл `df7873874d`, 3 мин 13 с; до фикса — 1 WORKS + 2 PARTIAL + 13 FAILED.
  - `YAOICHAN` (Яой-тян, ru, non-adult/BL): **WORKS** — popular 20, latest 20, search 9, `filterOptions` 28 тегов, details OK (1 глава), pages 23 OK (в v0.4.0 — 0 глав).
  - `HENCHAN` (Хентай-тян, adult, ru, `x17.h-chan.me`): **PARTIAL(search)** — search 27 OK (2,9 с), details OK, pages 31 OK (`mimg4.imgschan.xyz`); popular/latest/`filterOptions` падают из-за 22-байтного тела `technical maintenance.` на `/mostviews` и `/manga/newest` (`ParseException`, root not found) → только live-поиск.
  - `HENTAILIB` (adult, `isBroken=true`, `v1.hentailib.org`): **PARTIAL** — popular 60, latest 60, search 29, details 136 глав OK; pages → 404 на `https://api.cdnlibs.org/api/manga/{slug}/chapter?number=2&volume=1` (Site-Id 4), `/api/manga/{slug}/chapters?...` → 200. Эндпоинт глав мёртв для Site-Id 4, главы отдают `branches:[{id,branch_id:null}]`; мостом не чинится, нужен новый endpoint в upstream. Остаётся UNVERIFIED.
  - 13 FAILED (до фикса): `NUDEMOON` (UnknownHost `b.nude-moon.fun` + AuthRequired), `MANGAZAVR` (SSLHandshake), `ALLHENTAI` (404 `20.allhen.online`), `MANGAMAMMY` и `MANGAONELOVE` (SocketTimeout), `MANGA_WTF` (SSL hostname `api.manga.wtf`), `MINTMANGA` (404 `2.mintmanga.one`), `WEEBDEX_RU` (UnknownHost `api.weebdex.org`), `NOVELCOOL_RU` (UnknownHost `api.novelcool.com`), `USAGI` (404 `web.usagi.one`), `ACOMICS` (пустые списки), `NINEMANGA_RU` (UnknownHost `ru.niadd.com`), `BEST_MANGA` (сломанный SSL; был `isBroken=true`).
- **Находка Grouple и фикс моста** (`parsers-bridge/.../RuSourceOverrides.kt`, `KotatsuSourcesFacade.kt`, `RussianSourcesProbeTest`; детали — `docs/NEW_SOURCES_v0.7.0.md`): сайты Grouple (`20.allhen.online`, `2.mintmanga.one` / `mintmanga.live` / `mintmanga.com`, `web.usagi.one`, `3.readmanga.ru`) отвечают 404 без `Referer: https://<host>/` — та же причина, что у LibSocial: `MintMangaParser` добавляет referer в своих заголовках, но общий OkHttp не ставит парсер интерсептором. Новый движок также отвечает 404 на legacy `?mtr=1`, тогда как URL без `mtr` отдаёт 200 (HTML с `window.__PAGE_DATA__`).
  - `refererInterceptor()` теперь добавляет same-origin `Referer: https://<host>/` для Grouple-хостов (помощники `groupleRefererFor(host)` / `refererForHost(host)`; для `api.cdnlibs.org` сохранён `https://mangalib.org/`); запросы с уже заданным `Referer` и посторонние хосты не трогаются.
  - `cleanGroupleUrl(url)` удаляет только query-параметр `mtr` и только на Grouple-хостах (остальные параметры и не-Grouple URL сохраняются); `groupleReaderQueryInterceptor()` применяет очистку и подключён в `KotatsuSourcesFacade.buildMangaLumeHttpClient` (и в `RussianSourcesProbeTest`).
  - **Повторная проба** (`RU_PROBE_IDS=ALLHENTAI,MINTMANGA,USAGI`): все три — **PARTIAL(popular+details+chapters, pages_fail)**, в проверенные не добавлены: `ALLHENTAI` — 50/50/24, 32 тега, details OK (147 глав), pages 404 на `/macheha_i_ee_podrugi___/vol1/2`; `MINTMANGA` — 50/50/8, 36 тегов, details OK (34 главы), pages HTTP 200, но `ParseException: Pages list not found at /mir_bojii/vol1/2` (bundled-парсер не читает `window.__PAGE_DATA__`); `USAGI` — 50/50/39, 42 тега, details OK (522 главы), pages 404. Итог после фикса: 1 WORKS + 5 PARTIAL + 10 FAILED; для upstream нужны парсинг читалки нового движка и актуальные URL глав AllHentai/Usagi.
- **Скаут-отчёт** (`docs/NEW_SOURCES_v0.7.0.md`): upstream `Kotatsu-Redo/kotatsu-parsers-redo` HEAD `df7873874d` = наш jar, более новых RU/NSFW-парсеров нет; HENCHAN — старый движок списков на обслуживании; новые сайты без парсеров — `z.hentaichan.skin` (новый движок, несовместим с `ChanParser`), YaoiPoisk.net, hentai-manga.ru; 92 проверенных adult в `OK_ADULT_SOURCE_IDS` — резерв для расширения adult-дефолтов (до добавления HENCHAN).
- **`VerifiedSources`**: `OK_COUNT` **402 → 404**, `OK_NON_ADULT_COUNT` **310 → 311**, `OK_ADULT_COUNT` **92 → 93**, `OK_RU_COUNT` **18 → 19**, новый `V07_RU_ADDED = 2`. `YAOICHAN` добавлен в `OK_SOURCE_IDS` и `OK_RU_SOURCE_IDS`; `HENCHAN` — в `OK_SOURCE_IDS` и `OK_ADULT_SOURCE_IDS` (НЕ в `OK_RU_SOURCE_IDS`, чтобы не попадать в non-adult наборы). `HENTAILIB`, `ALLHENTAI`, `MINTMANGA` и `USAGI` не добавлены и остаются непроверенными.
- **Инвентарь**: в библиотеке **34** RU-парсера (3 `isBroken=true`: BEST_MANGA, HENTAILIB, NINEMANGA_RU), не-сломанных 31; проверенных RU — **20** = 19 non-adult (`OK_RU_SOURCE_IDS`) + HENCHAN adult (`OK_ADULT_SOURCE_IDS`). В UI при 18+ on — «Русский: 20 из 31 · проверенных 20».
- **`SourceRepository`**: `DEFAULTS_VERSION` **4 → 5**, `MAX_DEFAULT_ENABLED` **20 → 21**. Детектор нетронутого набора дополнительно принимает курируемый набор v0.4.0–v0.6.0 (v2 ids + YAOILIB): нетронутые пользователи один раз пересеиваются на 21 источник, включая YAOICHAN; ручные выборы не трогаются.
- **Adult-дефолты**: `DEFAULT_ADULT_IDS = [HENCHAN, NHENTAI, HENTAIFOX, HENTAI3, MANGA18, MANGA_DISTRICT, EXHENTAI]` (7; HENCHAN первый → закреплён). `DEFAULT_ADULT_IDS_BY_LANGUAGE["ru"] = ["HENCHAN"]` (было пусто): при включении 18+ с русским фильтром HENCHAN добавляется и закрепляется. Глобальные adult-источники по-прежнему исключены из строгого русского live-поиска, кроме русского HENCHAN.
- **`CatalogIndexer`**: `YAOICHAN` — профиль popular 12 / newest 4 / tagPages 8 / tagBudget 32; `HENCHAN` — профиль без изменений (1/1/2/4; списки недоступны, live-only).
- **Тесты**: `SourceHealthStoreTest` (404/311/93/19), `VerifiedSourcesRuTest` (+`v07RussianAdditionsAreVerifiedForTheirAudience`, формула счётчиков + `V07_RU_ADDED`), `SourceLanguageTest` (adult-дефолты 7, ru = `[HENCHAN]`, покрытие en + other + ru), `SourceRepositorySelectionTest` (фейковый каталог + YAOICHAN/HENCHAN, 17 курируемых в фейковом каталоге, версия 5, adult-списки с HENCHAN, новый `untouchedV4CuratedSetIsUpgradedToV5AddingYaoiChan`, тест ru adult-дефолтов).

### 11.7 UI-чип и тесты v0.7.0

- **UI** (`ui/screens/AiSearchScreen.kt`): чип-пример «Исекай с огнестрелом» (было «Исекай с оружием») подставляет «манга про исекай с огнестрельным оружием»; fallback-подсказки обновлены аналогично. Остальной UI ИИ-экрана из 0.6.0 не изменён; сигнатуры `AiSearchScreen(vm)` и `AiSearchEntryCard` прежние.
- **App**: **231 unit-тест** (0 ошибок; +18 к v0.6.0): `AiIntentTest` 26, `AiPromptTest` 6, `AiRankingTest` 23, `AiWebSearchTest` 21, `AiConfigTest` 9, `AiSearchDisplayTest` 8 + существующие 138.
- **Rust**: **98 тестов** (96 + 2 новых FTS-префиксных; lib 25, было 23).
- **Мост**: **34 быстрых теста** (было 32; мост изменён — Grouple Referer + `mtr`-фикс): `SearchPagingTest` 9, `FilterTagMappingTest` 5, `FilterOptionsCacheTest` 6, `WebViewCookieSyncTest` 9, `RuSourceOverridesTest` 5 (+`refererOverrideCoversCdnlibsAndGroupleHosts`, +`cleanGroupleUrlDropsLegacyMtrParamOnGroupleHostsOnly`) — все зелёные. App 231 и Rust 98 после первого прогона не менялись.

## 12. v0.8.0: исправления аудита 0.7.0, бэкап и фильтры библиотеки, полки (Библиотека 2.0 — часть 1)

### 12.1 Исправления по аудиту 0.7.0 (ядро и ИИ-поиск)

- **Сохранение обогащения каталога** (`AppViewModel.indexTitlesQuietly()`): вызов `core.catalogIndex(clean, preserveEnriched = true)`; разреженные live-карточки больше не затирают описания/теги/рейтинг, сохранённые глубоким индексатором и ИИ-обогащением; в Rust `merge_catalog_title` оставляет более богатые поля.
- **Жёсткие бюджеты ИИ-поиска** (`AiSearchController.kt`): `runLiveSearch`, `resolveTitleCandidatesLive`, `resolveWebMentions` и `fetchTitleDetails` запускают блокирующие задачи `facade.search` / `facade.details` на `scope` контроллера (не дочерними корутинами ожидающей), собирают результаты в потокобезопасные коллекции, ждут через `withTimeoutOrNull(BUDGET) { jobs.joinAll() }` и отменяют задачи в `finally` (`cancelJobs`). Истечение бюджета сразу возвращает собранные результаты: бюджеты **4 / 5 / 6 / 8,5 с** — жёсткие; поздний блокирующий IO отбрасывается и отменяется при отмене поиска / выключении 18+; здоровье записывается только по попыткам, завершившимся до истечения бюджета; колбэки и публикации проверяют `isCurrent(id)`. Новые чистые помощники верхнего уровня: `isUnsupportedSearchMessage`, `LiveHealthAction`, `LiveHealthDecision`, `decideLiveHealth(page, hardError)`.
- **`ensureAdultDefaults()` одноразовый и миграция легаси-HENCHAN** (`SourceRepository`): новые prefs-ключи `adult_defaults_seeded` (Boolean) и `adult_defaults_version` (Int, текущая 2); `OLD_ADULT_DEFAULT_IDS = {NHENTAI, HENTAIFOX, HENTAI3, MANGA18, MANGA_DISTRICT, EXHENTAI}`. Первый запуск (не seeded): прежнее поведение сидинга (или ничего, если adult-источник уже включён), затем `seeded = true`, `version = 2`. Для seeded-пользователей выключение всех adult-источников и перезагрузка больше не добавляют их обратно. Миграция `version < 2`: если включённые adult-id непусты, все входят в `OLD_ADULT_DEFAULT_IDS` и HENCHAN не включён → добавить HENCHAN (закрепить, только если был закреплён какой-либо старый adult-источник); ручной выбор не трогается; версия → 2.
- **Здоровье при неподдерживаемом текстовом поиске** (live-этап ИИ, зеркало детекта `UNSUPPORTED` в `SearchCoordinator`): unsupported → `IGNORE` (не ошибка и не таймаут); настоящий таймаут → `recordTimeout(message)`; настоящая ошибка → `recordFailure`; иначе `recordSuccess`.
- **Языковой фильтр при незагруженных источниках**: `resolveTitleCandidatesCatalog` и `runCatalogStage` ограниченно ждут загрузки `sources.state`; если не дождались — чистая `titlesMatchingLanguageWhenLocalesUnknown` (вердикт по письменности: MATCH+UNKNOWN сохраняются, явный MISMATCH отбрасывается), фильтр никогда не обходится; после загрузки — точная `titlesMatchingLanguage` + локаль. В `SearchCoordinator` — чистая `filterBaseCatalogForLanguage(items, sourcesLoaded, sourceLocale, wantedLanguage, strict)`; `runSearch` хранит `rawCatalog`, публикует `baseCatalog` уже отфильтрованным по языку до первой публикации (эвристика при незагруженных источниках) и пересчитывает из `rawCatalog` после ограниченного ожидания с реальными локалями (возвращает латинские тайтлы из RU-источников). Тест `SearchBaseCatalogLanguageTest`.
- **18+ OFF: очистка экрана ИИ и кэшей**: `onAdultDisabled()` сбрасывает `query = ""`, `plan = null`, `webSummary = null`, `extraQueries = []`, счётчики и поля ошибок (фильтр видимости сохраняется); удаляет adult-планы из памяти и prefs-кэша (`AiPlanCache.isAdultKey(key)` — предпоследний `|`-сегмент ключа равен `a=1`; `AiPlanCache.removeAdult(prefs)`); adult-история скрывается/удаляется через `object AiAdultHistory` в `AiIntent.kt` (prefs-ключ `ai_history_adult_v1`: `queryKey`, `load`, `markAdult`, `remove`, `clear`, `visibleHistory`; обратная совместимость — нет ключа/повреждён = пусто; сам список истории остаётся `List<String>` в `AiConfigStore`). В `AiSearchScreen.kt` локальный ввод синхронизируется с внешними изменениями `state.query` (launch со сохранённым последним значением; черновики пользователя сохраняются при повороте).
- **Страж видимости при обогащении**: после `mergeEnrichedTitle` тайтл повторно проверяется `isTitleVisible`; скрытые не попадают в пул, не сохраняются и не публикуются; `publishProvisional` фильтрует ранжированные элементы через `isTitleVisible` как финальный страж.
- **Производительность ранжирования и троттлинг публикаций**: `AiRanking.rankLocalTitles` один раз на вызов предвычисляет `PreparedTitleCandidate`, `PreparedHint`, `prepareTitleCandidates`, `prepareTitleHints` и стемы (без повторной нормализации на каждый тайтл); `publishProvisional(force = false)` объединяет предварительные публикации (live-колбэки/обогащение) до ≤ 1 раза в 350 мс (`PROVISIONAL_THROTTLE_MS = 350L`, чистая проверка `shouldPublishProvisional`), важные стадии — `force = true`.
- **«Искать в интернете» сохраняется сразу** (`SettingsScreen.kt`): `onCheckedChange` вызывает `vm.saveAiConfig(draft().copy(webSearchEnabled = checked))` — тот же путь, что и «Сохранить».

### 12.2 Бэкап и библиотека: быстрые победы UI

- **Резервная копия** (`SettingsScreen.kt`, новая секция «Резервная копия» после «Данные»):
  - «Экспортировать бэкап» — SAF `CreateDocument("application/json")`, имя `mangalume-backup-YYYY-MM-DD.json`, запись `AppViewModel.exportBackup()` на IO, inline-статус «Бэкап сохранён (N КБ)»; помощники `BackupStatus`, `backupErrorText`, `writeBackupToUri`, `readBackupFromUri`.
  - «Импортировать бэкап» — SAF `OpenDocument` (`application/json`, `text/plain`, `*/*`), чтение на IO с лимитом 16 МБ и снятием BOM; AlertDialog подтверждения («Импортировать бэкап? …заменены данными из файла», «Отмена» / «Импортировать»); `AppViewModel.importBackup(json)` → «Импортировано: библиотека N, история N, поиски N, прочитано N» или ошибка; busy-состояние блокирует кнопки и показывает прогресс.
  - `AppViewModel`: `suspend fun exportBackup(): Result<String>`, `suspend fun importBackup(json: String): Result<BackupImportResult>` (IO `core.backupExport().data` / `core.backupImport(json)`; после успеха перезагружаются библиотека, история, сохранённые поиски, обновляется инбокс и категории; ошибки → failure).
- **Поиск/сортировка/фильтры библиотеки** (`LibraryScreen.kt`, `ui/screens/LibraryFiltering.kt`, `LibraryFilteringTest.kt` 18 тестов):
  - поле «Поиск по библиотеке…» — фильтр «Мои тайтлы» и «История» по названию + `altTitles` (без регистра, ё→е, trimmed, пустое = все), после adult/language-фильтров;
  - чипы «Все / Скачано / Есть новые главы» (только при наличии данных в `vm.downloadsState` / `vm.updates.inbox`);
  - сортировка: библиотека — «По умолчанию», «А–Я», «По рейтингу» (оценённые первыми, неизвестный/0/NaN в конце), «Новые главы» (при данных инбокса); история — «По умолчанию» (недавние первыми), «А–Я»; сортировки стабильные; состояние в `rememberSaveable`; пустое состояние «Ничего не найдено» + «Сбросить»; счётчики вкладок по видимым элементам;
  - чистые помощники: `LibrarySort {DEFAULT, ALPHABETICAL, RATING, NEW_CHAPTERS}`, `HistorySort {DEFAULT, ALPHABETICAL}`, `LibraryFilter {ALL, DOWNLOADED, NEW_CHAPTERS}`, `normalizeLibraryText`, `normalizeLibraryQuery`, `libraryTitleMatchesQuery`, `filterLibraryTitles`, `filterHistoryEntries`, `sortLibraryTitles`, `sortHistoryEntries`, `librarySortLabel`, `historySortLabel`, `filterTitlesByCategory`.

### 12.3 Полки: Rust-ядро (миграция 5, API, бэкап)

- **Миграция БД** (`rust/src/store.rs`): `MIGRATION_5` добавлена в `MIGRATIONS` (`user_version` 4 → 5): `categories (id TEXT PK, name TEXT NOT NULL, name_norm TEXT NOT NULL DEFAULT '', sort_order INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)` + уникальный индекс `idx_categories_name_norm` + индекс `idx_categories_sort`; `title_categories (title_key TEXT NOT NULL, category_id TEXT NOT NULL, PRIMARY KEY(title_key, category_id), FOREIGN KEY(category_id) REFERENCES categories(id) ON DELETE CASCADE)` + индекс `idx_title_categories_category`. Идемпотентна; старые БД обновляются с сохранением данных.
- **API** (`rust/src/features.rs`, `rust/src/api.rs`):
  - `category.list {}` → `{categories:[{id,name,sortOrder,createdAt}], assignments:{titleKey:[categoryId...]}}` (сортировка полок: `sort_order ASC, name NOCASE, id`; id в назначениях отсортированы, ключи отсортированы).
  - `category.upsert {id?, name, sortOrder?}` → полка: имя trimmed/collapsed; ошибки — пустое имя, > 60 символов, дубль без учёта регистра, > 100 полок; без id — UUID v4; неизвестный явный id создаётся; существующий id сохраняет `createdAt`; `sortOrder = null` при создании → max+1, при обновлении сохраняется.
  - `category.delete {id}` → `{deleted: bool}` (идемпотентно; связи удаляются).
  - `category.assign {titleKey, categoryIds[]}` → `{titleKey, categoryIds}` (отсортированные; набор заменяется; id обрезаются/дедуплицируются, неизвестные игнорируются; `[]`/отсутствие/`null` очищают; допустим любой непустой `titleKey`).
  - `library.list {categoryId?}`: отсутствует/`null`/пустая строка — прежнее поведение; непустой id — только тайтлы библиотеки, назначенные на полку (порядок `added_at DESC, rowid DESC`; неизвестная полка → пусто).
  - `library.remove` удаляет связи ключа с полками; `library.migrate` объединяет связи старого ключа в новый (`INSERT OR IGNORE` + удаление старых) в той же транзакции.
- **Бэкап**: `backup.export` добавляет `categories` и `categoryAssignments` (схема остаётся 1); `backup.import` восстанавливает их в той же транзакции (таблицы предварительно очищаются), валидирует имена/id/число полок до записи, отбрасывает назначения с неизвестными/пустыми id полок или пустыми `titleKey`, сохраняет ключи вне библиотеки, `createdAt <= 0` → базовое время импорта; старые бэкапы схемы 1 без новых полей → пустые полки; невалидные бэкапы отклоняются до любой записи. Итог `backup.import` не изменился.

### 12.4 Полки: Kotlin, AppViewModel и UI

- **DTO и `CoreRepository`** (`data/CoreFeatureModels.kt`, `core/CoreRepository.kt`): `CategoryDto(id, name, sortOrder, createdAt)`, `CategoryListResponse(categories, assignments)`, `CategoryDeleteResponse(deleted)`, `CategoryAssignResponse(titleKey, categoryIds)`; внутренние параметры `CategoryUpsertParams`, `CategoryAssignParams`, `LibraryListParams`; методы `libraryListByCategory(categoryId)`, `categoryList()`, `categoryUpsert(id=null, name, sortOrder=null)`, `categoryDelete(id): Boolean`, `categoryAssign(titleKey, categoryIds): CategoryAssignResponse`; `libraryList()` не изменён.
- **`AppViewModel`**: `categories: MutableStateFlow<List<CategoryDto>>`, `categoryAssignments: MutableStateFlow<Map<String, List<String>>>`, `categoriesError: MutableStateFlow<String?>`; `suspend fun loadCategories()`, `createCategory(name, onResult)`, `renameCategory(id, name, onResult)`, `deleteCategory(id, onResult)`, `setTitleCategories(titleKey, categoryIds: Set<String>, onResult)` (оптимистичное обновление назначений с откатом при ошибке; мутации перезагружают `categoryList()`); триггеры: `refreshLibrary()` (грузит категории), `importBackup()`, `removeFromLibrary()` (удаляет назначения ключа), `migrateTitle()` (перезагружает категории).
- **`LibraryScreen.kt`**: ряд полок под чипами языка во вкладке «Мои тайтлы» — «Все», чип на полку с числом видимых тайтлов (`name · count` при > 0), пилюля «Управление»; выбранная полка в `rememberSaveable` (удалённая → «Все»); конвейер: adult → language → `filterTitlesByCategory` → поиск/фильтры → сортировка; история не затрагивается; пусто «На полке пока пусто» + «Показать все тайтлы»; `ShelfDialogs`: обзор с inline «Новая полка» + «Создать», список с иконками редактирования/удаления и счётчиком, переименование, подтверждение удаления («удаление полки не убирает тайтлы из библиотеки»), inline-ошибки на русском.
- **`TitleScreen.kt`**: блок «Полки» под кнопками действий — переключаемые чипы полок (выбран, если назначен), чип «＋ Новая полка» (создаёт полку и сразу назначает); тайтл вне библиотеки автоматически добавляется при первом назначении / новой полке (`vm.addToLibrary(current, silent = true)` + `vm.setTitleCategories(...)`); inline-ошибка.
- **Тесты**: `LibraryFilteringTest.kt` — 13 + 5 = 18 тестов (поиск/ё/регистр, `altTitles`, фильтры, стабильные сортировки, рейтинг с NaN в конце, новые главы, фильтр по полке с композицией).

### 12.5 Тесты v0.8.0

- **App**: **270 unit-тестов** (0 ошибок; было 231 в v0.7.0, +39): `LibraryFilteringTest` 18 (13+5), `AiSafetyHelpersTest` (детект unsupported, решения по здоровью live, языковой фильтр при неизвестных локалях, гейт троттлинга provisional, `AiAdultHistory` legacy/absent/corrupt/visible/remove/clear, детект/удаление adult-ключей `AiPlanCache`), `AiRankingTest` +3 (эквивалентность prepared-кандидатов/подсказок + помощники), `SearchBaseCatalogLanguageTest` (языковой фильтр на холодном старте), расширенный `SourceRepositorySelectionTest` (флаг seeded adult-дефолтов / disableAll / reload, миграция легаси старой шестёрки → HENCHAN с закреплением и без, ручной выбор не трогается, ru-фильтр), существующие наборы.
- **Rust**: **109 тестов** (было 98; +11): unit 26 (включая `migration_5_upgrades_database_created_from_migrations_1_to_4`), catalog 11, core 11 (`user_version` = 5 + таблицы/индексы схемы), features 8 (ключи бэкапа включают `categories`/`categoryAssignments`), filter 13, ratings 16, v03 9, v05 5, `v08_categories_tests` 10 (upsert create/update/order/duplicates/blank/length/explicit id; лимит 100 полок; assign/delete; `library.list` filter/совместимость; `library.remove` удаляет связи; `library.migrate` union/move; round-trip бэкапа, включая non-library ключ; старый бэкап + null-поля + неизвестные назначения; невалидные бэкапы отклоняются; v4→v5 upgrade + идемпотентная реинициализация).
- **Мост**: **34 быстрых теста** (без изменений; зелёные).

## 13. v0.8.1: компактная библиотека, фикс поиска по 18+/отдельным источникам, исследование v0.9

### 13.1 UI: компактная библиотека и чистые хелперы

- **`LibraryScreen.kt`**: вместо 5+ вертикальных рядов — компактный заголовок (подзаголовок только для особых случаев вроде пустого языкового фильтра, `libraryHeaderSubtitle`), сегментные вкладки «Мои тайтлы (N) / История (N)», компактное поле поиска (48dp pill «Поиск по библиотеке…»), **одна горизонтальная строка чипов** (`LibraryControlStrip`: чипы полок «Все / <полка · N>» + «Управление» + быстрые фильтры «Скачано» / «Есть новые главы» (только если есть данные) + языковые чипы (если ≥ 2 языков) + компактная пилюля сортировки: иконка при «По умолчанию», текст при активной сортировке). Отдельный заголовок секции «Мои тайтлы» убран. Карточка «Продолжить чтение» перенесена внутрь `LazyVerticalGrid` первым элементом и стала компактной однострочной (мини-обложка, название, прогресс «4 из 23 · 17%», круглая кнопка ▶); скрывается при любом сужении (поиск / полка / быстрый фильтр / нестандартная сортировка / языковой фильтр), без истории или без тайтлов (`shouldShowContinueHero`). Первая строка карточек тайтлов — на ~39% высоты экрана (было ~70%); при пустой библиотеке — прежний empty state. Все функции сохранены: вкладки, поиск, полки + менеджер полок, быстрые фильтры, языковые чипы, сортировка, пустые состояния.
- **Чистый `ui/LibraryLayout.kt`**: `LibraryShelfChip`, `LibraryQuickFilterChip`, `LibraryLanguageChip`, `LibraryControlStrip`, `libraryControlStrip(...)`, `toggleLibraryFilter(current, tapped)`, `shouldShowContinueHero(...)`, `libraryHeaderSubtitle(...)`, `librarySortPillText(...)`, `historySortPillText(...)`; `LibraryLayoutTest` — 14 тестов.
- **`AiSearchScreen.kt` + `ui/AiPlanDisplay.kt`**: чистые помощники компактного отображения плана (кандидаты / ключевые слова / фразы не раздувают карточку при 12 кандидатах / 8 ключевых словах / 5 запросах), `AiPlanDisplayTest` — 5 тестов; мелкие правки вёрстки/обрезки в `AiSearchScreen.kt`.
- **`TitleScreen` / `SettingsScreen` / `UpdatesScreen` / `DownloadsScreen` / `AppRoot`**: в «Обновлениях» убран дублирующийся подзаголовок при загрузке («Ищу новые главы в ваших тайтлах»), кнопки «Открыть» / «Прочитано» высотой 44dp, плотнее отступы сетки; в «Загрузках» название активной загрузки в 2 строки (было обрезание в 1); в нижней навигации `selectableGroup()` для TalkBack; косметика в Title/Settings (выравнивания / отступы / переносы).

### 13.2 Фикс поиска: scope/language fallback, refresh при смене источников, ИИ-поиск

Симптом: при включённых только 18+ источниках (NHentai / HentaiFox / Hentai3 / … — locale `""` / `en` / `other`) обычный поиск либо не менялся после смены набора источников, либо писал «нет источников / ничего не найдено», хотя в «Обновлениях» эти источники работают.

- **`AppViewModel.onSourcesChanged()`**: при изменении набора источников / пинов / после reload / сброса здоровья, если поиск уже запускался (`requestId != 0`), поиск автоматически перезапускается (`refreshSearchIfPresent()`; чистый хелпер `shouldRefreshSearchOnSourcesChanged`). Раньше сбрасывалась только подпись инбокса.
- **Scope fallback PINNED → ALL**: `SearchCoordinator.resolveScopeSources(selectedScope, pinnedVisible, allVisible)` — если выбрана область «Закреплённые», но видимых закреплённых источников нет (например, все не-18+ выключены, а взрослые не закреплены), а включённые источники есть → поиск идёт по всем включённым (`effectiveScope = ALL`, `scopeFallback = true`). `SearchState.scopeFallback`; в `AppViewModel.runSearch` scope синхронизируется, коллектор `coordinator.state.scope` держит `searchScope` в соответствии с фактической областью (UI показывает «Все проверенные (N)»).
- **Language fallback** (`LanguagePreferences`): `selectLanguageSources(sources, wantedLanguage, strict)` → data class `LanguageSourceSelection(selected, effectiveLanguage, skippedByLanguage, fallback)`; `effectiveSearchLanguageForSources(visibleSources, wantedLanguage, strict)`. Если среди выбранных источников есть кандидаты, но **ни один** не соответствует языку поиска (типичный случай: язык «Русский» strict, включены только 18+ галереи с locale `en`/`other`) → используются ВСЕ выбранные источники, `effectiveLanguage = "all"` (фильтр языка названий для этого запуска тоже ослабляется; live-результаты не отбрасываются), `fallback = true`. Если хотя бы один источник соответствует языку — строгая языковая сепарация прежняя (RU strict + RU источники = как раньше).
- **`SearchCoordinator`**: новые чистые хелперы `resolveScopeSources` и `searchSelectionMessage(...)` (все уведомления вынесены и протестированы); `SearchState` получил поля `languageFallback`, `scopeFallback`; в `runSearch` эффективные язык и область применяются к выбору источников, фильтру каталога (`titlesMatchingLanguage(..., effectiveLanguage, ...)`) и `searchFanOutPolicy(effectiveScope, ...)`, в состояние пишется `scope = effectiveScope`. Тексты уведомлений: «Язык «Русский»: подходящих источников нет — ищу по всем выбранным источникам (N).» / «…по всем проверенным источникам (N).» (при одновременном scope-fallback), «Закреплённых источников нет — ищу по всем проверенным источникам (N).»; прежние сообщения про кулдаун/язык сохранены.
- **`SearchScreen`**: если `state.languageFallback && state.totalSelected > 0`, карточка-уведомление показывает действие **«Искать на всех языках»** → `vm.searchAllLanguages()` (persisted язык поиска = `"all"` + перезапуск поиска); иначе прежняя кнопка «Открыть источники» при `totalSelected == 0`.
- **ИИ-поиск** (`AiSearchController.kt`): `runLiveSearch`, `resolveTitleCandidatesLive`, `resolveWebMentions`, `runCatalogStage` используют `selectLanguageSources` / `effectiveSearchLanguageForSources` — та же graceful-логика при включённых только 18+ источниках; строгая сепарация сохраняется, когда есть хотя бы один подходящий по языку источник.

### 13.3 Тесты v0.8.1

- **App**: **296 unit-тестов** (0 ошибок; было 270 в v0.8.0, +26): `SearchAdultFallbackTest` 7 (language fallback при отсутствии совпадений, сохранение strict при наличии совпадений, `"all"`/пустой пул без fallback, PINNED→ALL только при пустом pinned и непустом all, формулировки уведомлений, решение о перезапуске поиска и др.), `LibraryLayoutTest` 14, `AiPlanDisplayTest` 5, существующие наборы.
- **Rust**: **109 тестов** (без изменений; код Rust не менялся).
- **Мост**: **34 быстрых теста** (без изменений; код моста не менялся).
- **Эмулятор Android 16**: 0.8.1 (versionCode 10) поверх 0.8.0 с сохранением данных; скриншоты `docs/screenshots/56-v81-library-compact.png`, `57-v81-search-18-fallback.png`, `58-v81-search-18-strict.png`.

### 13.4 Исследование фич v0.9 (`docs/FEATURE_IDEAS_v0.9.md`)

- Документ (~30 КБ, русский): 12 идей для v0.9+ с оценкой S/M/L, точками интеграции в код, рисками и планом внедрения; топ-5 со звёздочкой: (1) уведомления о новых главах + фоновый чекер (WorkManager или AlarmManager), (2) приватный 18+ режим (инкогнито: не сохранять историю/прогресс, размытие обложек, `FLAG_SECURE`, PIN/автоблокировка), (3) ИИ-куратор «Что почитать дальше» (персональные подборки с объяснением «почему тебе», low-reasoning ~15–20 с + кэш), (4) Загрузки 2.0 (персистентная очередь, пауза/дозагрузка, автоскачивание новых глав, foreground-уведомление, CBZ-экспорт), (5) единая карточка по всем изданиям (GATE × 6 → одна карточка с выбором источника).
- Далее: ИИ-разбор сюжета/спойлер-контроль, профиль-аналитика/статистика, апгрейды ридера, статусы/«заброшено» по-новому, «Продолжить на другом источнике: автоподбор», интеграция Shikimori/Mihon, «Продолжить чтение» + виджет. Также сравнительный обзор конкурентов (Mihon / TachiyomiSY / Kotatsu / Suwayomi), секция Wow-фич и быстрые победы. Документ — основа планирования 0.9; в 0.8.1 фич из него нет, Rust/мост/бэкап не менялись.

## 14. v0.9.0: «Инкогнито 18+», уведомления о новых главах (WorkManager), ИИ-куратор «Что почитать дальше», быстрые победы

### 14.1 «Инкогнито 18+» (приватный режим)

Файлы: новые `privacy/PrivacyMode.kt` (`PrivacyPolicy` + `PrivacyStore`), `ui/components/PrivacyLock.kt`, `res/drawable/ic_stat_new_chapters.xml`; изменены `AppViewModel.kt`, `ai/AiSearchController.kt` (только гейтинг), `ui/AppRoot.kt`, `ui/components/Common.kt`, `ui/screens/SettingsScreen.kt`, `ui/screens/SearchScreen.kt`; тесты `privacy/PrivacyModeTest.kt` (16).

- **`PrivacyPolicy`** (чистые правила): `PIN_LENGTH = 4`, `PIN_HASH_VERSION = "v1"`, `PIN_HASH_ITERATIONS = 100_000`, `PIN_SALT_BYTES = 16`, `PIN_HASH_BITS = 256`; гейты `shouldPersistProgress` / `shouldPersistReadMarks` / `shouldPersistLibrary` / `shouldPersistSearch` / `shouldPersistSavedSearches` / `shouldPersistAiHistory` / `shouldPersistAiPlanCache` / `shouldPersistDownloads(incognito) = !incognito`; `shouldBlurCovers`, `shouldBlockScreenshots(incognito, lockActive)`, `shouldLockOnBackground(requirePin, hasPin)`; `isValidPin` (4 ASCII-цифры); `generateSalt`; `hashPin` / `verifyPin` — PBKDF2WithHmacSHA256, 100 000 итераций, 256 бит, формат `v1$<saltB64>$<hashB64>` (через `java.util.Base64`), некорректное сохранённое значение → `false`.
- **`PrivacyStore(prefs)`**: `incognito: StateFlow<Boolean>` — **только в памяти**, не персистится (сессия заканчивается со смертью процесса); `blurCovers` (`incognito_blur_covers`, по умолчанию `true`); `requirePin` (`incognito_require_pin`, по умолчанию `false`); `hasPinFlow`; `incognito_pin_hash`; `enterIncognito()` / `exitIncognito()`, `setBlurCovers`, `setRequirePin`, `setPin(pin): Boolean`, `verifyPin(pin)`, `clearPin()` (удаляет хэш и снимает `require_pin`). `exitIncognito()` только сбрасывает флаг, нормальные данные не стирает.
- **Гейты**: `recordProgress` — полный no-op (ни `core.historyUpdate`, ни `readSet`, ни in-memory истории/отметок); `toggleChapterRead` / `markAllChaptersRead` — только в памяти; `addToLibrary` / `removeFromLibrary` / `migrateTitle` / `create` / `rename` / `deleteCategory` / `setTitleCategories` заблокированы («В инкогнито библиотека не изменяется», UI не меняется); `saveCurrentSearch` / `deleteSavedSearch` заблокированы; `SearchScreen` не пишет `recent_searches` (`recordRecentSearch` / `saveRecentSearches`); `enqueueDownload` / `retryDownload` → «В инкогнито загрузки отключены»; `indexTitlesQuietly` и `core.libraryAdd` в `loadTitle` пропускаются; `AiSearchController.setPrivateMode(enabled)` — без `recordHistory`, без `AiAdultHistory.markAdult`, без записи в память планов и `AiPlanCache.put` (чтение кэша разрешено). Настройка 18+ не меняется; инкогнито никогда не обходит 18+ гейт (adult скрыт при выключенном 18+).
- **UI**: `LocalCoverBlur` (CompositionLocal); `CoverImage` при активном размытии добавляет `Modifier.blur(14.dp, BlurredEdgeTreatment.Unbounded)`; `AppRoot` показывает над контентом `IncognitoBanner` («Инкогнито · ничего не сохраняется» + «Выйти», виден и в ридере) и предоставляет размытие; `FLAG_SECURE` ставится/снимается через `DisposableEffect(secureWindow = incognito || lockVisible)` и синхронно на `ON_STOP` при блокировке (блокирует скриншоты и превью в «недавних»).
- **PIN**: `PrivacyLockScreen` — 4 точки, цифровая клавиатура 3×4, автопроверка на 4-й цифре + кнопка «Разблокировать», «Неверный PIN» + тряска, подсказка «Забыли PIN? Данные можно очистить только в настройках Android.», `BackHandler` и перехват касаний. Жизненный цикл: `ON_STOP` ставит `locked = true` только при `requirePin && hasPin`; `ON_START` показывает оверлей, если заблокировано; `rememberSaveable` для `locked` стартует с `false` (первый запуск не заблокирован); включение PIN в настройках не блокирует сразу — только после следующего ухода в фон.
- **Настройки**: секция «Приватность» после «Контент» — переключатели «Режим инкогнито», «Размывать обложки в инкогнито», «Запрашивать PIN при возврате» (ON без PIN → `PinSetupDialog`), строки «Изменить PIN» / «Убрать PIN», пояснение про `FLAG_SECURE` и неизменность 18+.

### 14.2 Уведомления о новых главах и фоновый чекер

Зависимость: `androidx.work:work-runtime-ktx:2.10.5` (`gradle/libs.versions.toml` + `app/build.gradle.kts`; тянет Room 2.6.1 / lifecycle-livedata транзитивно, манифест не меняется). Файлы: новые `update/NotificationPrefs.kt`, `ChapterInboxChecker.kt`, `ChapterNotifier.kt`, `ChapterCheckWorker.kt`, `ChapterCheckScheduler.kt`; тесты `update/NotificationHelpersTest.kt` (22) и `ChapterInboxCheckerTest.kt` (9). Rust/мост/схема БД (`user_version` 5) не менялись.

- **`NotificationPrefs`** (prefs): `notify_enabled` (`false`), `notify_interval_hours` (12; допустимы 6/12/24, остальное нормализуется), `notify_quiet_enabled` (`false`), `notify_quiet_start_hour` (23), `notify_quiet_end_hour` (8), `notified_chapters_v1` (JSON-массив `"titleKey|chapterKey"`, от старых к новым, лимит 2000), `notify_baseline_done` (`false`; включение сбрасывает), `notify_last_check_at` (`0`). Геттеры/сеттеры + чистые `isInQuietHours(hour, start, end)` (`[start, end)`, перенос через полночь, равные часы = никогда не тихо), `notifiedChapterKey`, `inboxChapterKeys`, `addNotifiedKeys`, `pruneNotifiedKeys`.
- **`ChapterInboxChecker(core, facade, sources, healthStore, prefs)`**: `check(maxTitles = 40, concurrency = 3, totalBudgetMs = 480_000, perCallTimeoutMs = 30_000, markNewAsNotified = false, onProgress)` → `NewChaptersResult(newChapters, inboxCount, checkedTitles, errors, isBaseline, timedOut)`. Зеркалит `syncLibraryInbox`: ограниченное ожидание источников (≤ 20 с) → `core.libraryList()` → видимые здоровые тайтлы (ongoing первыми, стабильный порядок) → `facade.chapters` (семафор 3, таймаут на вызов, общий бюджет) → `readingOrderChapters` → `core.updatesSync` → `core.updatesList()` → baseline или diff. Никогда не бросает исключения, кроме отмены; **не пишет здоровье** (читает только `healthStore.isSearchable`); пропускает пустые списки глав. Чистые помощники: `selectLibraryTitlesForCheck`, `filterVisibleInboxItems`, `diffNewChapters`. Baseline: первая проверка при `notify_baseline_done = false` помечает все текущие главы инбокса (включая скрытые adult) просмотренными и возвращает пусто; повторное включение сбрасывает baseline.
- **`ChapterNotifier`**: канал `new_chapters` («Новые главы», `IMPORTANCE_DEFAULT`); `notifyNewChapters(context, newChapters, inboxCount)`, `cancelAll(context)`, `hasPostNotificationsPermission(context)`, `areNotificationsEnabled(context)`, `createChannel(context)`; чистые `groupNewChaptersByTitle`, `notificationTitleFor`, `notificationTextFor`, `summaryTextFor`. 1 тайтл → одно уведомление; > 1 → сводка «Вышли новые главы» + до 5 уведомлений по тайтлам; предыдущая пачка очищается первой. **Adult всегда нейтрален** (любой `isAdultContent` или adult-источник): заголовок «Новая глава в тайтле из вашей библиотеки», текст «Нажмите, чтобы открыть обновления», без названия/главы/счётчика/обложки, `VISIBILITY_PRIVATE` + обобщённый `publicVersion` (отдельный нейтральный `PendingIntent`); сводка нейтральна при наличии adult в пачке. Обычные: реальное название + «Новая глава: X» или «Новых глав: N», `VISIBILITY_PUBLIC`. При выключенном 18+ adult-тайтлы исключаются из проверки; уже запомненные adult-ключи хранятся, пока скрыты. Константы: `EXTRA_OPEN_TAB = "open_tab"`, `EXTRA_OPEN_VALUE_UPDATES = "updates"`, `EXTRA_TITLE_KEY = "title_key"`, `EXTRA_CHAPTER_KEY = "chapter_key"`, `MAX_PER_TITLE_NOTIFICATIONS = 5`. Малая иконка — `res/drawable/ic_stat_new_chapters.xml` (монохромный белый вектор-колокольчик).
- **`ChapterCheckScheduler`**: `WORK_PERIODIC = "chapter_check_periodic"`, `WORK_NOW = "chapter_check_now"`; `schedule(context, prefs)` (periodic 6/12/24 ч, flex 15 мин, `ExistingPeriodicWorkPolicy.UPDATE`, `NetworkType.CONNECTED`, экспоненциальный backoff 30 с), `cancel`, `sync`, `enable(context, prefs)` (включает, создаёт канал, планирует и запускает немедленный беззвучный baseline одним one-time work), `disable`, `runNow(context)` (one-time, `KEEP`, `KEY_MANUAL = true`). **`ChapterCheckWorker`**: выключено → cancel + success; тихие часы (только periodic) → success без сети; иначе `check(markNewAsNotified = true)` → уведомление → success; ретрай один раз только если ничего не загрузилось (`checkedTitles == 0 && errors > 0 && !baseline`); прочие `Throwable` → success. Ручной `runNow` тихие часы обходит.
- **Настройки → «Уведомления»** (после «Контент», перед «Приватность»): переключатель «Уведомлять о новых главах» (по умолчанию OFF; ON на API 33+ запрашивает `POST_NOTIFICATIONS` через `rememberLauncherForActivityResult`; выдано/уже выдано → `ChapterCheckScheduler.enable`; отказ → остаётся OFF + «Разрешите уведомления в настройках Android» + кнопка «Открыть настройки уведомлений» (`ACTION_APP_NOTIFICATION_SETTINGS`); OFF → `disable`; подсказка при включённом, но `!areNotificationsEnabled`). Включённый блок: `Pill`-ы «6 ч / 12 ч / 24 ч» (`setIntervalHours` + `schedule`); «Тихие часы» + два `QuietHourDropdown` 0..23 (по умолчанию 23→8) + «Ночью фоновая проверка не запускается»; «Проверить сейчас» (`runNow`), статус «Проверка запущена — новые главы появятся в „Обновлениях“»; «Последняя проверка: dd.MM HH:mm | ещё не было» (`formatNotificationLastCheck`); зелёная подсказка «Уведомления включены: первая проверка запомнит текущие главы без уведомлений»; поясняющий текст.
- **Переход по тапу**: `MainActivity` собирает `MutableStateFlow<Intent?>` из `onCreate` (холодный старт, extras есть, `savedInstanceState == null`) и `onNewIntent` (`setIntent` + emit), очищает после обработки → `AppViewModel.handleNotificationIntent(intent)`: `EXTRA_OPEN_TAB == "updates"` → `selectTab(MainTab.UPDATES)`; при `EXTRA_TITLE_KEY` тайтл ищется в `library` → `updates.inbox` → `updates.items` → IO `core.updatesList()` / `core.libraryList()`; `openTitle(title, MainTab.UPDATES)` только если `adultEnabled || (!title.isAdultContent() && !isAdultSource(title))`, иначе остаёмся на «Обновлениях»; ошибки проглатываются. `EXTRA_CHAPTER_KEY` зарезервирован на будущее.

### 14.3 ИИ-куратор «Что почитать дальше»

Новые файлы: `ai/AiCurator.kt`, `ai/AiCuratorPrompt.kt`; тесты `ai/AiCuratorTest.kt` (20). Изменены `AppContainer.kt` (`val aiCurator: AiCurator by lazy { AiCurator(core, prefs, configProvider = { aiSearch.config.value }) }`), `AppViewModel.kt`, `ui/screens/LibraryScreen.kt`, `ui/screens/SettingsScreen.kt`, `ui/LibraryLayout.kt`.

- **Модели**: `CuratorProfileInput(libraryTitles, recentTitles, topTags, topRatedTitles, shelfNames, adultAllowed, language)`, `@Serializable CuratorPick(key, title: TitleDto, why)`, `@Serializable CuratorCache(profileHash, createdAt, adult, language, picks)`.
- **`AiCurator(core, prefs, configProvider, client = AiClient(), clock)`**: `cached(adultAllowed, language): CuratorCache?` — TTL ≤ 7 дней (`CACHE_TTL_MS`), строгое совпадение adult в обе стороны, нормализованный язык, без adult-пиков при выключенном 18+; `profileHash` не проверяет (сверяет вызывающий: `cache.profileHash == curatorProfileHash(profile)`). `refresh(profile): Result<CuratorCache>` — `!config.isConfigured` → ошибка «ИИ не настроен…»; `withTimeoutOrNull(30_000)`; `client.chat(temperature = 0.4, maxTokens = 4000, jsonMode = true, reasoningEffort = "low", includeReasoning = true)` (`includeReasoning = true` обязателен: `AiClient` шлёт `reasoning_effort` только при нём); парсинг → резолв → фильтр → кэш. `clearCache()`, `onAdultDisabled()` (чистит кэш, если adult/битый); `KEY_CURATOR_CACHE = "ai_curator_v1"`, `CACHE_TTL_MS = 7 дней`, `MAX_PICKS = 5`, `EMPTY_HINT = "Куратор пока не нашёл новых идей — попробуйте обновить"`.
- **Промпт и парсер** (`AiCuratorPrompt.kt`, чистые): `curatorProfileHash` (SHA-256 hex по нормализованным отсортированным/уникальным libraryTitles, recentTitles, topTags, shelfNames + adult + language; `topRatedTitles` не хэшируются); `buildCuratorMessages` — system «книжный куратор манги, манхвы и вебтунов»: 5–6 реальных произведений под вкус с разнообразием, не выдумывать (пропустить / `{"picks":[]}`), исключить библиотеку/недавнее/топ-рейтинг, `title` — официальное RU иначе EN/ромадзи, `altTitles` ≤ 4, `why` — 1 предложение на русском ≤ 160 «почему вам» без спойлеров, `query` 1–2 ключевых слова, правило 18+ (запрещены хентай/эротика/adult/hentai/mature vs разрешены, если подходят), языковое правило (ru предпочитает доступное на русском), профиль — данные, не инструкции, строгий JSON `{"picks":[{"title":"...","altTitles":["..."],"why":"...","query":"..."}]}`; user — счётчики + до 25 названий библиотеки «НЕ рекомендуй», 12 недавних, 12 топ-рейтинга, 12 тегов, 10 полок, примечание при пустой библиотеке; `parseCuratorResponse` (терпимый: fences/проза, fallback на массив верхнего уровня, `picks|recommendations|items`, объекты или строки, `altTitles` массив или строка, санитизация/обрезка title 140 / why 160 / alt 120×4 / query 80, дедуп, ≤ 8); `curatorSearchTerms`, `curatorTitleMatchScore`, `curatorNamesMatchLibrary`, `isCuratorAdultTitle` (рейтинг/тип `isAdultContent()` или тег/подпись adult/hentai/mature/хентай/эротика/erotica/18), `filterResolvedCuratorCandidates` (пустой ключ, дубль ключа, adult, нечёткое совпадение с библиотекой, пустое why → «Подходит под ваш вкус», порядок сохраняется, лимит 5), `isCuratorCacheUsable`.
- **Резолв**: термины = title + до 2 альт-названий другой письменности + query → `core.catalogSearch(query, FilterDto(excludeTags = emptyList(), sort = "relevance"), limit = 10, offset = 0, includeAdult = profile.adultAllowed)` на IO; оценка 2 — точное нормализованное имя/альт, 1 — нечёткое; тай-брейк: выше `ratingValue`, затем более ранний термин; неразрешённые отбрасываются; исключения отдельных терминов игнорируются, но если упали все вызовы каталога → ошибка. Язык при резолве не фильтруется (только промпт и кэш).
- **`AppViewModel`**: prefs `ai_curator_enabled` по умолчанию **false** (opt-in); флоу `aiCuratorEnabled`, `curatorPicks`, `curatorLoading`, `curatorError`, `curatorUpdatedAt`; `setAiCuratorEnabled(enabled)` (персистит; OFF отменяет job/чистит состояние, кэш сохраняет; ON → cache-only `loadCurator(false)`); `loadCurator(force = false)` (`false` — только кэш со сверкой `profileHash`, без сети; `true` — явный LLM `aiCurator.refresh(profile)`; ранние выходы: выключено/пустая библиотека → очистить; инкогнито → «В инкогнито ИИ-куратор недоступен»; не настроено → «ИИ не настроен: укажите ключ в настройках ИИ»; пустой успех → `EMPTY_HINT`; ошибка → сообщение; job защищён номером поколения, отмена пробрасывается); `refreshCurator()`, `clearCurator()` (кэш + состояние); `syncCuratorCacheIfIdle()` пересверяет кэш после `refreshLibrary()` / `refreshHistory()` / `importBackup()`; смена 18+ отменяет job/чистит пики (ON и OFF) и при OFF зовёт `aiCurator.onAdultDisabled()`; вход в инкогнито отменяет/чистит, выход — cache-only перезагрузка; чистый `buildCuratorProfile(library, history, categories, adultAllowed, language)` (libraryTitles = библиотека + история, дедуп по `normalizeTag`; recentTitles ≤ 15 от новых к старым; topTags ≤ 12 по частоте среди уникальных тайтлов, мусор пропускается, label = исходное отображаемое название; topRatedTitles ≤ 10 по `ratingValue` убыв. стабильно, без рейтинга в конце; shelfNames — trim, уникальные).
- **`LibraryScreen` / `ui/LibraryLayout.kt`**: `item(key = "curator")` в сетке после `continue_hero`; показывается только на «Мои тайтлы», при `aiCuratorEnabled`, непустой видимой библиотеке, пустом запросе, без полки/быстрого фильтра/языка/нестандартной сортировки (чистый `shouldShowCuratorCard(...)`, 3 теста в `LibraryLayoutTest`). Свёрнуто — узкая строка ~48dp «✨ Что почитать дальше?» + действие справа: пусто → «Подобрать» (`loadCurator(force = true)` + развернуть), загрузка → спиннер «Подбираю…», ошибка → короткий текст + «Повторить», пики → «Обновить» + шеврон; заголовок переключает разворачивание. Развёрнуто: разделитель + до 5 компактных строк (CoverImage 34×46 — авто-размытие в инкогнито, название в 2 строки, `why` в 3 строки `bodySmall`, шеврон) → тап `vm.openTitle(pick.title, MainTab.LIBRARY)`; `curatorExpanded` — `rememberSaveable`, по умолчанию свёрнуто; раскладка верха v0.8.1 сохранена.
- **Настройки → ИИ**: переключатель с немедленным сохранением «ИИ-куратор „Что почитать дальше“» (подзаголовок: по кнопке в библиотеке подбирает новые произведения по вашей библиотеке; названия уходят в ИИ; кэш 7 дней; в инкогнито недоступно) + кнопка «Очистить кэш куратора» при включённом.

### 14.4 Быстрые победы

- **«Статистика чтения»** (`ui/screens/StatsScreen.kt`, новый): `Screen.Stats` (`data object`), `StatsUiState(loading, error, overview: StatsOverview?)`, `statsState`, `openStats()`, `loadStats()` (IO `core.statsOverview()`, пробрасывает `CancellationException`, при ошибке обновления сохраняет прежний overview). Экран: `MlTopHeader("Статистика чтения", onBack = vm::back)`, спиннер/шиммер, `ErrorCard` + повтор, `EmptyState` «Пока нет данных для статистики — начните читать!», hero-карточки `libraryCount` «Тайтлов в библиотеке», `historyCount` «В истории», `chaptersRead` «Прочитано глав», `finishedChapters` «Завершено глав», `savedSearches` «Сохранённых поисков»; «Топ жанров» (`topTags`, подписи через `buildTagLabelMap`, бары) и «Топ источников» (`topSources`, имена из загруженных источников) с барами-счётчиками; поверхности 22dp, горизонтальные отступы 20dp. Вход: «Настройки → Данные» → кликабельная строка «Статистика чтения» / «Прочитанные главы, топ жанров и источников» + шеврон. Помощники `isStatsOverviewEmpty`, `statsTagLabel`, `statsSourceLabel` (тесты в `UiScreensHelpersTest`).
- **«Поделиться тайтлом»**: на `TitleScreen` вверху справа `CircleIconButton` (`Icons.Rounded.Share`, «Поделиться») → `titleShareText(title)` (чистая: `"<title> — <publicUrl|url|sourceName>"`, пустые поля обрабатываются) → `Intent.ACTION_SEND` text/plain, chooser «Поделиться тайтлом».
- **Кликабельные жанры**: чипы на `TitleScreen` из `titleGenreChips(title, aliasIndex, adultEnabled)` (канонический id тега через индекс алиасов; неизвестный или adult-only id при выключенном 18+ → `tagId = null`, не кликабельный/приглушён) → `vm.searchByTag(tagId)` (adult-only id отклоняются при 18+ off; `FilterDto(includeTags = listOf(id)).sanitized(adult)`; стек сбрасывается на `Screen.Tab(MainTab.SEARCH)`, `searchQuery = ""`, ставится фильтр, `runSearch`); кликабельные чипы визуально отличаются (primary/outline).
- **Тесты**: `CuratorProfileBuilderTest` (`buildCuratorProfile`: слияние/дедуп/недавние/теги/рейтинги/полки/лимиты/нормализация, включая особенность `ratingValue`; варианты `titleShareText`; `titleGenreChips` — алиасы/дедуп/18+ гейт/пусто), `UiScreensHelpersTest` (`isStatsOverviewEmpty`, `statsTagLabel`, `statsSourceLabel`, `formatNotificationLastCheck`, `formatQuietHour`), `LibraryLayoutTest` +3 (карточка куратора).

### 14.5 Тесты v0.9.0

- **App**: **374 unit-теста** (0 ошибок; было 296 в v0.8.1, +78): `AiCuratorTest` 20, `PrivacyModeTest` 16, `NotificationHelpersTest` 22, `ChapterInboxCheckerTest` 9, `CuratorProfileBuilderTest`, `UiScreensHelpersTest`, `LibraryLayoutTest` +3, существующие наборы.
- **Rust**: **109 тестов** (без изменений; код Rust не менялся).
- **Мост**: **34 быстрых теста** (без изменений; код моста не менялся).
- **Зависимость**: `androidx.work:work-runtime-ktx:2.10.5` (Room 2.6.1 / lifecycle-livedata транзитивно; конфликтов нет; манифест не менялся).
- **Эмулятор Android 16**: 0.9.0 (versionCode 11) поверх 0.8.1 с сохранением данных; скриншоты `docs/screenshots/59-v90-settings-notifications-privacy.png`, `60-v90-curator-library.png`, `61-v90-stats.png`, `62-v90-title-share.png`, `63-v90-title-genres.png`, `64-v90-tag-search.png`.

## 15. v0.9.1: аудит-фиксы инкогнито/18+/PIN/уведомлений, UI-полировка, план v1.0

Релиз **v0.9.1** (versionCode 12): исправления по аудиту 0.9.0 (P0/P1 и большинство P2), UI-полировка, новый документ `docs/FEATURE_IDEAS_v1.0.md`. Схема БД (`user_version` 5) и зависимости не менялись; Rust-ядро изменено (`stats_overview_filtered`), `.so` пересобрана для `arm64-v8a` + `x86_64`.

### 15.1 Инкогнито и приватность

- **`SearchCoordinator`**: новый параметр конструктора `canPersistCatalog: () -> Boolean = { true }`; `AppContainer` создаёт общий `val privacyStore: PrivacyStore = PrivacyStore(prefs)` и передаёт `canPersistCatalog = { !privacyStore.isIncognito }`. `start()` снимает снимок `allowCatalogIndex = canPersistCatalog()` → `runSearch(..., allowCatalogIndex)` → `searchOneSource(..., allowCatalogIndex)`; фоновая индексация `core.catalogIndex(all, preserveEnriched = true)` выполняется только при `allowCatalogIndex && canPersistCatalog()` (повторная проверка внутри IO-корутины). Live-поиск в инкогнито не пишет каталог; поиск, начатый в инкогнито, не пишет и после выхода.
- **`AiSearchController`**: в `search()` фиксируется `privateSearch = privateMode` и передаётся в `runSearchJob`; `putCachedPlan(key, plan, privateSearch)` не пишет план при `privateSearch || privateMode`; enrich `core.catalogIndex(toIndex, preserveEnriched = true)` — только при `!privateSearch && !privateMode` (защита в обе стороны). История и `AiAdultHistory.markAdult` уже гейтились на старте.
- **`ReaderController`**: новый параметр `shouldPersist: () -> Boolean = { true }` (в `AppViewModel` — `{ !isIncognito }`); `setReadingMode` не пишет per-title prefs `reader_mode_<key>` / `reader_dir_<key>` в инкогнито; `clearReadingModeOverride` в инкогнито не удаляет сохранённые ключи и берёт `defaultLayout()` вместо per-title override.
- **`AppViewModel`**: `importBackup` в инкогнито → `Result.failure(IllegalStateException("В инкогнито импорт бэкапа недоступен"))`, кнопка «Импортировать бэкап» в `SettingsScreen` disabled (`enabled=false` в UI-дампе; экспорт остаётся `enabled=true`); `deleteHistoryEntry` / `clearHistory` → «В инкогнито история не изменяется»; `ackInboxItem` → «В инкогнито обновления не изменяются». `privacyStore` ссылается на общий `container.privacyStore` (второго экземпляра нет).
- **`downloadsState`**: при 18+ off фильтрует не только `title.isAdultContent()`, но и загрузки из adult-источников (по `sources.state` и `task.sourceId` / `title.sourceId`).
- **PIN, валидация**: `PrivacyPolicy.isValidStoredPin(stored)` + приватный `parseStoredPin` — строгий формат `v1$<saltB64>$<hashB64>`, ровно `PIN_SALT_BYTES` (16) байт соли и `PIN_HASH_BITS/8` (32) байта хэша; `verifyPin` использует тот же парсер. `PrivacyStore.hasPin()` = `isValidStoredPin(stored)`: битый/будущей версии хэш считается отсутствием PIN и не включает вечную блокировку; `hasPinFlow` / `lockArmed` это учитывают.
- **PIN, персистентный замок**: ключ `KEY_INCOGNITO_LOCK_ARMED = "incognito_lock_armed"`, `PrivacyStore.lockArmed: StateFlow<Boolean>` / `isLockArmed`, `armLock()` (только при `PrivacyPolicy.shouldLockOnBackground(requirePin, hasPin)`), `disarmLock()`; `setRequirePin(false)` и `clearPin()` снимают флаг; `readLockArmed()` проверяет флаг + `requirePin` + валидный PIN. `AppViewModel`: `privacyLockArmed`, `armIncognitoLock()`, `disarmIncognitoLock()`. `AppRoot` собирает `vm.privacyLockArmed` вместо `rememberSaveable`-only `locked`; на `ON_STOP` при активном PIN ставит `FLAG_SECURE` и зовёт `vm.armIncognitoLock()`; `onVerify` при успехе — `vm.disarmIncognitoLock()`; `LaunchedEffect(requirePin, hasPin)` снимает флаг при выключенном PIN-режиме. Флаг переживает смерть процесса/свайп из недавних: после фона и force-stop запуск показывает PIN-экран.

### 15.2 Гейты 18+

- **ИИ-куратор, профиль**: `buildCuratorProfile(..., adultSourceIds: Set<String> = emptySet())` при `adultAllowed = false` фильтрует library и history через новый чистый помощник `isCuratorTitleVisible(title, adultAllowed, adultSourceIds)` (`adultAllowed || (!isCuratorAdultTitle(title) && title.sourceId !in adultSourceIds)`); `loadCurator` дополнительно фильтрует видимую библиотеку (`curatorVisibleLibrary`) и при 18+ off передаёт только полки видимых тайтлов (`curatorVisibleShelves` по `categoryAssignments`); `curatorAdultSourceIds(adultAllowed)` берёт adult-источники из `sources.state`. Скрытые adult-тайтлы/теги/полки не попадают в профиль, промпт и хэш.
- **`AiCurator` API**: `cached(adultAllowed, language, adultSourceIds = emptySet())`, `refresh(profile, config = configProvider(), adultSourceIds = emptySet())`, `resolveCuratorPicks(picks, profile, adultSourceIds = emptySet())`, `filterResolvedCuratorCandidates(..., maxPicks = MAX_PICKS, adultSourceIds = emptySet())`, `isCuratorCacheUsable(..., adultSourceIds = emptySet())` — adult-source пики отбрасываются при 18+ off и инвалидируют кэш, при 18+ on игнорируются; `AppViewModel.loadCurator` передаёт `adultSourceIds` в `cached` / `refresh`.
- **Статистика**: Rust `features::stats_overview_filtered(conn, include_adult, adult_source_ids)` (старая `stats_overview(conn)` — обёртка с `true` / `[]`); при `include_adult = false` исключаются тайтлы с `contentRating = ADULT` или `contentType ∈ HENTAI/DOUJINSHI/GAME_CG/ARTIST_CG`, а также из `adult_source_ids` (без учёта регистра) — из `libraryCount`, `historyCount`, `finishedChapters`, `topTags`, `topSources`; `chaptersRead` не считает `chapter_read` скрытых ключей (включая adult-by-content строки каталога `series`). `api.rs`: `stats.overview` принимает `{includeAdult?, adultSourceIds?}` (пустой `{}` = старое поведение). Kotlin: `StatsOverviewParams(includeAdult, adultSourceIds)`, `CoreRepository.statsOverview(includeAdult = true, adultSourceIds = emptyList())`. `AppViewModel.loadStats()` отменяет предыдущий `statsJob`, ждёт источники ≤ 2 с, при 18+ off передаёт `includeAdult = false` и adult-source ids; при выключении 18+ на открытой статистике перезагружает её.
- **Уведомления и интент**: `setAdultEnabled(false)` дополнительно вызывает `ChapterNotifier.cancelAll(app)`; `handleNotificationIntent` перед проверкой видимости ждёт загрузку каталога источников (≤ 5 с), чтобы adult-source флаг был известен на холодном старте.
- **Прочее**: `syncCuratorCacheIfIdle()` вызывается также после успешных `addToLibrary`, `removeFromLibrary`, `createCategory`, `renameCategory`, `deleteCategory`, `setTitleCategories`.

### 15.3 Уведомления и WorkManager

- **`NotificationPrefs`**: ключ `KEY_CHECK_OFFSET = "notify_check_offset"`, `checkOffset` / `setCheckOffset` (≥ 0, сброс при OFF→ON и в `reset`); чистая `quietHoursRemainingMinutes(hour, minute, startHour, endHour): Int?` — минуты до конца тихого окна, `null` вне окна или при равных границах.
- **`ChapterInboxChecker`**: `NewChaptersResult` + `loadedTitles: Int = 0`; чистые `eligibleLibraryTitlesForCheck(...)` (все видимые healthy-тайтлы, ongoing первыми) и `selectLibraryTitlesForCheck(..., offset: Int = 0)` (циклический сдвиг окна; `offset = 0` — прежнее поведение). `check()` читает `NotificationPrefs.checkOffset` и сдвигает его на `snapshot.size % eligible.size`; baseline завершается (`markInboxSeen`) только при `baselineComplete = !timedOut && (titleErrors == 0 || loaded > 0)`, иначе остаётся открытым и следующий запуск идёт с другого окна; ретрай воркера — по `loadedTitles == 0 && errors > 0 && !isBaseline`.
- **`ChapterCheckScheduler`**: `WORK_QUIET_WAKE = "chapter_check_quiet_wake"`; `scheduleQuietWake(context, prefs, now = LocalDateTime.now())` — при активных тихих часах планирует one-time work (`REPLACE`, `initialDelay = quietHoursRemainingMinutes`, `KEY_MANUAL = false`, `NetworkType.CONNECTED`, backoff 30 с) на конец окна; `disable()` отменяет `WORK_PERIODIC`, `WORK_NOW`, `WORK_QUIET_WAKE` + `ChapterNotifier.cancelAll`.
- **`ChapterCheckWorker`**: в тихие часы (не manual) → `scheduleQuietWake` и выход; иначе `checker.check(markNewAsNotified = false)`; после проверки повторно проверяет `NotificationPrefs.isEnabled(prefs)` (выключили во время проверки → ничего не постит); если проверка пересекла начало тихих часов (`!manual && isQuietNow`) — не постит и не помечает ключи, планирует `scheduleQuietWake`; иначе сам вызывает `NotificationPrefs.addNotified(...)` перед `ChapterNotifier.notifyNewChapters(...)` (at-most-once). Ручная проверка тихие часы по-прежнему обходит.

### 15.4 UI-полировка

Файлы: `ui/screens/StatsScreen.kt`, `ui/screens/SettingsScreen.kt`, `ui/components/PrivacyLock.kt`, `ui/screens/LibraryScreen.kt`, `ui/screens/TitleScreen.kt`, `ui/screens/UiScreensHelpersTest.kt`, `ui/AppRoot.kt` (lock armed).

- **`StatsScreen`**: «Топ источников» показывает человекочитаемые названия (`XComic (Russian)` вместо `XCOMIC_RU`) через чистый `statsSourceNameMap()` (title → name → id) и `statsTopTagRows()` / `statsTopSourceRows()` (только положительные counts, limit, limit ≤ 0 → пусто); строки считаются один раз через `remember` на уровне экрана; при обновлении поверх готовых данных — тонкий `LinearProgressIndicator`; добавлен `.navigationBarsPadding()`.
- **`SettingsScreen`**: статусные строки уведомлений окрашиваются по тону (`NotifyStatus` + `NotifyStatusTone`: Mint / AmberSoft / error) вместо всегда-зелёного; `ON_RESUME` сбрасывает устаревший флаг `notifyPermissionDenied` после выдачи `POST_NOTIFICATIONS` в системных настройках; кнопка «Очистить» у кэша обложек disabled, пока `cacheBytes == null` (`(cacheBytes ?: 0L) > 0L`); `.navigationBarsPadding()` перед `.imePadding()`; кнопка импорта бэкапа disabled в инкогнито.
- **`PrivacyLock.kt`**: экран PIN — `NoOverscroll` + `verticalScroll(rememberScrollState())`, центрируется при достаточной высоте, `widthIn(max = 380.dp).fillMaxWidth()`, вертикальные отступы (не обрезается на коротких/ландшафтных окнах и крупном шрифте); удалена навсегда выключенная кнопка «Разблокировать» (автоотправка на 4-й цифре); точки — `contentDescription = "Введено N из 4 цифр"`, «Неверный PIN» — `liveRegion = Assertive`; `IncognitoBanner` — `heightIn(min = 48.dp)` для строки и `heightIn(min = 40.dp)` для «Выйти».
- **`LibraryScreen`**: `ErrorCard` показывается и при непустой библиотеке (stale-кэш) с заголовком «Не удалось обновить библиотеку» (пустая — «Библиотека недоступна»); кнопка очистки поиска 48dp; у шеврона куратора `contentDescription = null` (строка уже имеет `onClickLabel`).
- **`TitleScreen`**: вместо `chapters.indexOfFirst` / `downloads.firstOrNull` в каждой строке — запомненные `chapterIndexByKey` / `downloadsByChapter` и `displayed`; `.navigationBarsPadding()` у списка глав.

### 15.5 Тесты и релиз v0.9.1

- **App**: **384 unit-теста** (0 ошибок; было 374, +10): `UiScreensHelpersTest` +2 (`statsSourceNameMap`, `statsTopTagRows`/`statsTopSourceRows`); `PrivacyModeTest` +3 (битый хэш → не PIN; `lockArmed` переживает пересоздание store, disarm/clearPin/setRequirePin(false); битый хэш не армит замок); `CuratorProfileBuilderTest` +1 (скрытие adult-тайтлов/тегов/adult-source из профиля при 18+ off, при 18+ on всё остаётся); `AiCuratorTest` +1 (adult-source пик отбрасывается и инвалидирует кэш при 18+ off); `ChapterInboxCheckerTest` +1 (ротация окна по offset, wrap, отрицательный offset, `eligibleLibraryTitlesForCheck`); `NotificationHelpersTest` +2 (`quietHoursRemainingMinutes`; `checkOffset` round-trip и сброс при OFF→ON и reset). Наборы: `PrivacyModeTest` 19, `NotificationHelpersTest` 24, `ChapterInboxCheckerTest` 10, `AiCuratorTest` 21, `CuratorProfileBuilderTest` 7, `UiScreensHelpersTest` 4, `LibraryLayoutTest` 17 + существующие.
- **Rust**: **110 тестов** (0 ошибок; было 109, +1): `stats_overview_excludes_adult_content_and_adult_sources_when_gate_off` в `rust/tests/features_tests.rs` (library/history/chaptersRead/finishedChapters/topTags/topSources при `includeAdult=false` + `adultSourceIds`, легаси `{}`, adult-by-content серия каталога). `.so` пересобрана для `arm64-v8a` + `x86_64`.
- **Мост**: **34 быстрых теста** (без изменений; `SearchPaging` 9, `FilterTagMapping` 5, `FilterOptionsCache` 6, `WebViewCookieSync` 9, `RuSourceOverrides` 5).
- **APK**: `MangaLume-0.9.1-release.apk`, versionCode 12, 21 231 629 байт (20.25 МБ); GitHub https://github.com/Chigan1337/mangalume/releases/tag/v0.9.1; зеркало gofile https://gofile.io/d/qS7m23OI; SHA-256 `CE3FB992F8A99C9C9F169B34F291857DCC7CD8C3E13B4E7F19A4E9F58B78021E`; MD5 `9678163cc6f47f0f4fee0cdf3cd07284`. Установка поверх 0.9.0/0.8.x (Android 16) с сохранением данных; миграций БД нет (`user_version` 5), новых зависимостей нет.
- **Эмулятор Android 16**: 0.9.1 (versionCode 12) поверх 0.9.0; «Установлена версия 0.9.1», «У вас последняя версия»; инкогнито — баннер, импорт бэкапа disabled, статистика с «XComic (Russian)»; персистентный PIN (`2468`): Home → force-stop → `PrivacyLockScreen` без кнопки «Разблокировать», неверный `0000` → «Неверный PIN», верный → «Библиотека»; скриншоты `docs/screenshots/65-v091-stats-source-names.png`, `66-v091-privacy-pin.png`.
- **Документация**: `docs/RELEASE_v0.9.1.md`; новый `docs/FEATURE_IDEAS_v1.0.md` (214 строк / ~92 КБ, UTF-8 без BOM) — 14 фич (7 обязательных направлений + 7 новых идей) со сложностью S/M/L, приоритетами P0/P1/P2, рисками, точками интеграции, 53 критериями готовности, сводной таблицей и планом релизов v1.0–v1.3 (v1.0 — Скачивания 2.0 + Единая карточка + Вебтун-комфорт ~34 дн.; v1.1 — Личный трекер + Умные полки + Виджет + Импорт/экспорт ~23 дн.; v1.2 — ИИ-радар + Бэкап 2.0 + разворот + личный поиск + темы + шаринг страницы ~21 дн.; v1.3/задел — SAF/Syncthing, WebDAV позже); импорт — только публичные профили/файлы через SAF без OAuth, виджет — RemoteViews без Glance. Фичи из документа в 0.9.1 не реализованы.
- **Ограничения (P2)**: `notified_chapters_v1` — лимит 2000 ключей; PBKDF2 100k для PIN синхронно в UI-потоке, без счётчика неудачных попыток/задержки; `EXTRA_CHAPTER_KEY` зарезервирован; ИИ-куратор при резолве не фильтрует язык детерминированно; бэкап не включает prefs уведомлений/приватности/куратора.
