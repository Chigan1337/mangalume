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
- Reader: paged LTR/RTL, vertical, webtoon; prefetch next pages; dark chrome; page counter; progress bar; tap zones; chapter list/jump; loads page URLs from bridge and images via Coil using `facade.imageHttpClient()`.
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
