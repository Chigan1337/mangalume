//! JSON API layer: one `Core` owns the global application state (SQLite
//! connection). Every response is a JSON envelope:
//!   `{"ok":true,"data":...}` or `{"ok":false,"error":"..."}`
//! Panics are caught at this boundary and turned into error envelopes.

use std::any::Any;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, MutexGuard, OnceLock};

use rusqlite::Connection;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::features;
use crate::filter::{evaluate_item, resolve_filter};
use crate::model::null_default;
use crate::model::{ChapterDto, EvaluationDto, FilterDto, SavedSearchDto, TitleDto};
use crate::ratings;
use crate::store;
use crate::tags;
use crate::ApiResult;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
const NOT_INITIALIZED: &str = "Ядро не инициализировано. Сначала вызовите метод init.";

// ---------------------------------------------------------------------------
// Envelope helpers
// ---------------------------------------------------------------------------

/// Wrap already serialized data in the success envelope.
pub fn ok_envelope(data_json: &str) -> String {
    format!("{{\"ok\":true,\"data\":{data_json}}}")
}

/// Build the error envelope with a properly escaped message.
pub fn error_envelope(message: &str) -> String {
    let encoded = serde_json::to_string(message).unwrap_or_else(|_| "\"internal error\"".to_string());
    format!("{{\"ok\":false,\"error\":{encoded}}}")
}

/// Extract a readable message from a panic payload.
pub fn panic_text(payload: &(dyn Any + Send)) -> String {
    if let Some(text) = payload.downcast_ref::<&str>() {
        (*text).to_string()
    } else if let Some(text) = payload.downcast_ref::<String>() {
        text.clone()
    } else {
        "неизвестная паника".to_string()
    }
}

fn to_json<T: Serialize>(value: &T) -> ApiResult<String> {
    serde_json::to_string(value).map_err(|e| format!("Ошибка сериализации ответа: {e}"))
}

// ---------------------------------------------------------------------------
// State
// ---------------------------------------------------------------------------

struct AppState {
    db_path: String,
    conn: Connection,
    /// Lazily built cross-source rating index (`ratings.aggregate`); dropped
    /// whenever the catalog changes so the next call rebuilds it.
    rating_index: Option<ratings::RatingIndex>,
}

/// One independent core instance (its own state mutex). Production uses the
/// process-wide `global_core()`; tests create fresh instances.
pub struct Core {
    state: Mutex<Option<AppState>>,
}

impl Default for Core {
    fn default() -> Self {
        Self::new()
    }
}

impl Core {
    pub fn new() -> Self {
        Self {
            state: Mutex::new(None),
        }
    }

    fn lock_state(&self) -> MutexGuard<'_, Option<AppState>> {
        // A panic while holding the lock must not brick the core: recover the
        // guard and keep serving; SQLite rolled back any open transaction.
        self.state.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Handle one `(method, paramsJson)` call and return a JSON envelope.
    /// Never panics: panics become `{"ok":false,"error":...}`.
    pub fn call(&self, method: &str, params_json: &str) -> String {
        let outcome = catch_unwind(AssertUnwindSafe(|| self.dispatch(method, params_json)));
        match outcome {
            Ok(Ok(data_json)) => ok_envelope(&data_json),
            Ok(Err(message)) => error_envelope(&message),
            Err(payload) => error_envelope(&format!(
                "Внутренняя ошибка ядра: {}",
                panic_text(payload.as_ref())
            )),
        }
    }

    fn dispatch(&self, method: &str, params_json: &str) -> ApiResult<String> {
        match method {
            "ping" => {
                let _: EmptyParams = parse_params(params_json)?;
                to_json(&PingData { version: VERSION })
            }
            "init" => self.init(params_json),
            _ => {
                let mut guard = self.lock_state();
                let state = guard.as_mut().ok_or_else(|| NOT_INITIALIZED.to_string())?;
                dispatch_with_conn(&mut state.conn, &mut state.rating_index, method, params_json)
            }
        }
    }

    fn init(&self, params_json: &str) -> ApiResult<String> {
        let params: InitParams = parse_params(params_json)?;
        let db_path = params.db_path.trim().to_string();
        if db_path.is_empty() {
            return Err("Не указан путь к базе данных (dbPath)".to_string());
        }
        let mut guard = self.lock_state();
        if let Some(state) = guard.as_ref() {
            if state.db_path == db_path {
                // Idempotent: same database already open and migrated.
                return to_json(&InitData {
                    version: VERSION,
                    db_path,
                });
            }
        }
        let conn = store::open_db(&db_path)?;
        *guard = Some(AppState {
            db_path: db_path.clone(),
            conn,
            rating_index: None,
        });
        to_json(&InitData {
            version: VERSION,
            db_path,
        })
    }
}

fn dispatch_with_conn(
    conn: &mut Connection,
    rating_index: &mut Option<ratings::RatingIndex>,
    method: &str,
    params_json: &str,
) -> ApiResult<String> {
    match method {
        "tags.aliases" => {
            let _: EmptyParams = parse_params(params_json)?;
            to_json(&TagsData {
                tags: tags::alias_entries(),
            })
        }
        "library.list" => {
            let p: LibraryListParams = parse_params(params_json)?;
            let category_id = p
                .category_id
                .as_deref()
                .map(str::trim)
                .filter(|id| !id.is_empty());
            let items = match category_id {
                Some(category_id) => store::library_list_in_category(conn, category_id)?,
                None => store::library_list(conn)?,
            };
            to_json(&ItemsData { items })
        }
        "library.add" => {
            let p: TitleParams = parse_params(params_json)?;
            require_non_empty(&p.title.key, "title.key")?;
            store::library_add(conn, &p.title)?;
            to_json(&AddedData { added: true })
        }
        "library.remove" => {
            let p: KeyParams = parse_params(params_json)?;
            require_non_empty(&p.key, "key")?;
            store::library_remove(conn, &p.key)?;
            to_json(&RemovedData { removed: true })
        }
        "library.contains" => {
            let p: KeyParams = parse_params(params_json)?;
            require_non_empty(&p.key, "key")?;
            let contains = store::library_contains(conn, &p.key)?;
            to_json(&ContainsData { contains })
        }
        "category.list" => {
            let _: EmptyParams = parse_params(params_json)?;
            let listing = store::category_list(conn)?;
            to_json(&listing)
        }
        "category.upsert" => {
            let p: CategoryUpsertParams = parse_params(params_json)?;
            let category = store::category_upsert(conn, p.id.as_deref(), &p.name, p.sort_order)?;
            to_json(&category)
        }
        "category.delete" => {
            let p: IdParams = parse_params(params_json)?;
            require_non_empty(&p.id, "id")?;
            let deleted = store::category_delete(conn, &p.id)?;
            to_json(&CategoryDeleteData { deleted })
        }
        "category.assign" => {
            let p: CategoryAssignParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            let outcome = store::category_assign(conn, &p.title_key, &p.category_ids)?;
            to_json(&outcome)
        }
        "history.update" => {
            let p: HistoryUpdateParams = parse_params(params_json)?;
            require_non_empty(&p.title.key, "title.key")?;
            store::history_update(
                conn,
                &p.title,
                &p.chapter,
                p.page,
                p.total_pages,
                p.finished,
                p.read_at,
            )?;
            to_json(&AckData { ok: true })
        }
        "history.list" => {
            let p: HistoryListParams = parse_params(params_json)?;
            let items = store::history_list(conn, p.limit.unwrap_or(50))?;
            to_json(&ItemsData { items })
        }
        "history.remove" => {
            let p: KeyParams = parse_params(params_json)?;
            require_non_empty(&p.key, "key")?;
            store::history_remove(conn, &p.key)?;
            to_json(&AckData { ok: true })
        }
        "history.clear" => {
            let _: EmptyParams = parse_params(params_json)?;
            store::history_clear(conn)?;
            to_json(&AckData { ok: true })
        }
        "read.set" => {
            let p: ReadSetParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            require_non_empty(&p.chapter_key, "chapterKey")?;
            features::read_set(conn, &p.title_key, &p.chapter_key, p.read, p.read_at)?;
            to_json(&AckData { ok: true })
        }
        "read.list" => {
            let p: ReadListParams = parse_params(params_json)?;
            let items = features::read_list(conn, p.title_key.as_deref())?;
            to_json(&ItemsData { items })
        }
        "read.markAll" => {
            let p: ReadMarkAllParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            features::read_mark_all(conn, &p.title_key, &p.chapter_keys, p.read, p.read_at)?;
            to_json(&AckData { ok: true })
        }
        "updates.sync" => {
            let p: UpdatesSyncParams = parse_params(params_json)?;
            require_non_empty(&p.title.key, "title.key")?;
            let outcome = features::updates_sync(conn, &p.title, &p.chapters, p.baseline)?;
            to_json(&outcome)
        }
        "updates.list" => {
            let _: EmptyParams = parse_params(params_json)?;
            let items = features::updates_list(conn)?;
            to_json(&ItemsData { items })
        }
        "updates.ack" => {
            let p: UpdatesAckParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            features::updates_ack(conn, &p.title_key, p.chapter_keys.as_deref())?;
            to_json(&AckData { ok: true })
        }
        "catalog.alternatives" => {
            let p: AlternativesParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            let items = features::catalog_alternatives(conn, &p.title_key, p.limit.unwrap_or(12))?;
            to_json(&ItemsData { items })
        }
        "library.migrate" => {
            let p: LibraryMigrateParams = parse_params(params_json)?;
            require_non_empty(&p.from_key, "fromKey")?;
            require_non_empty(&p.to_title.key, "toTitle.key")?;
            let moved_history = features::library_migrate(
                conn,
                &p.from_key,
                &p.to_title,
                p.chapter.as_ref(),
                p.page,
                p.total_pages,
                p.finished,
            )?;
            to_json(&MigrateData {
                ok: true,
                moved_history,
            })
        }
        "catalog.similar" => {
            let p: SimilarParams = parse_params(params_json)?;
            require_non_empty(&p.title_key, "titleKey")?;
            let outcome = features::catalog_similar(conn, &p.title_key, p.limit.unwrap_or(12))?;
            to_json(&outcome)
        }
        "backup.export" => {
            let _: EmptyParams = parse_params(params_json)?;
            let (data, exported_at) = features::backup_export(conn)?;
            to_json(&BackupExportData { data, exported_at })
        }
        "backup.import" => {
            let p: BackupImportParams = parse_params(params_json)?;
            let outcome = features::backup_import(conn, &p.data)?;
            to_json(&outcome)
        }
        "stats.overview" => {
            let p: StatsOverviewParams = parse_params(params_json)?;
            let overview = features::stats_overview_filtered(
                conn,
                p.include_adult.unwrap_or(true),
                &p.adult_source_ids,
            )?;
            to_json(&overview)
        }
        "catalog.index" => {
            let p: CatalogIndexParams = parse_params(params_json)?;
            let indexed = store::index_titles_with(conn, &p.titles, p.preserve_enriched)?;
            // Catalog rows (titles, alt titles, authors, ratings) changed:
            // the cached rating index is stale now.
            if indexed > 0 {
                *rating_index = None;
            }
            to_json(&IndexedData { indexed })
        }
        "ratings.aggregate" => {
            let p: RatingsAggregateParams = parse_params(params_json)?;
            if p.titles.len() > ratings::MAX_BATCH_TITLES {
                return Err(format!(
                    "Слишком много тайтлов за один запрос: {} (максимум {})",
                    p.titles.len(),
                    ratings::MAX_BATCH_TITLES
                ));
            }
            if rating_index.is_none() {
                *rating_index = Some(ratings::load_index(conn)?);
            }
            let index = rating_index.as_ref().expect("rating index is built above");
            let queries: Vec<ratings::RatingQuery> = p
                .titles
                .into_iter()
                .map(RatingQueryParam::into_query)
                .collect();
            let items = index.aggregate_many(&queries);
            to_json(&RatingsAggregateData { items })
        }
        "catalog.search" => {
            let p: CatalogSearchParams = parse_params(params_json)?;
            let limit = p.limit.unwrap_or(100);
            let offset = p.offset.unwrap_or(0);
            let outcome = store::search_catalog_filtered(
                conn,
                &p.query,
                &p.filter,
                limit,
                offset,
                p.include_adult,
            )?;
            to_json(&SearchData {
                items: outcome.items,
                total: outcome.total,
                index_size: outcome.index_size,
            })
        }
        "catalog.stats" => {
            let _: EmptyParams = parse_params(params_json)?;
            let stats = store::catalog_stats(conn)?;
            to_json(&stats)
        }
        "index.status" => {
            let _: EmptyParams = parse_params(params_json)?;
            let items = store::index_status(conn)?;
            to_json(&ItemsData { items })
        }
        "index.mark" => {
            let p: IndexMarkParams = parse_params(params_json)?;
            store::index_mark(
                conn,
                &p.source_id,
                &p.mode,
                p.success.unwrap_or(true),
                p.indexed_count,
                p.at,
                p.error.as_deref(),
            )?;
            to_json(&AckData { ok: true })
        }
        "filter.evaluate" => {
            let p: FilterEvaluateParams = parse_params(params_json)?;
            let resolved = resolve_filter(&p.filter);
            let items: Vec<EvaluationDto> =
                p.items.iter().map(|title| evaluate_item(title, &resolved)).collect();
            to_json(&ItemsData { items })
        }
        "saved.list" => {
            let _: EmptyParams = parse_params(params_json)?;
            let items = store::saved_list(conn)?;
            to_json(&ItemsData { items })
        }
        "saved.save" => {
            let p: SavedSaveParams = parse_params(params_json)?;
            let item = store::saved_save(conn, p.id.as_deref(), &p.name, &p.query, &p.filter)?;
            to_json(&SavedItemData { item })
        }
        "saved.delete" => {
            let p: IdParams = parse_params(params_json)?;
            require_non_empty(&p.id, "id")?;
            store::saved_delete(conn, &p.id)?;
            to_json(&AckData { ok: true })
        }
        _ => Err(format!("Неизвестный метод: {method}")),
    }
}

/// The process-wide core used by the JNI entry point.
pub fn global_core() -> &'static Core {
    static GLOBAL: OnceLock<Core> = OnceLock::new();
    GLOBAL.get_or_init(Core::new)
}

/// Entry point shared by JNI and tests: calls the global core.
pub fn handle_call(method: &str, params_json: &str) -> String {
    global_core().call(method, params_json)
}

// ---------------------------------------------------------------------------
// Parameter parsing
// ---------------------------------------------------------------------------

fn parse_params<T: DeserializeOwned + Default>(params_json: &str) -> ApiResult<T> {
    let trimmed = params_json.trim();
    if trimmed.is_empty() {
        return Ok(T::default());
    }
    let value: Value = serde_json::from_str(trimmed)
        .map_err(|e| format!("Некорректный JSON параметров: {e}"))?;
    match value {
        Value::Null => Ok(T::default()),
        Value::Object(_) => serde_json::from_value(value)
            .map_err(|e| format!("Некорректные параметры запроса: {e}")),
        _ => Err("Параметры запроса должны быть JSON-объектом".to_string()),
    }
}

fn require_non_empty(value: &str, field: &str) -> ApiResult<()> {
    if value.trim().is_empty() {
        Err(format!("Не указано обязательное поле {field}"))
    } else {
        Ok(())
    }
}

#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct EmptyParams {}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct StatsOverviewParams {
    /// `Some(false)` excludes adult titles/sources from all counters and top lists.
    #[serde(default)]
    include_adult: Option<bool>,
    #[serde(default)]
    adult_source_ids: Vec<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct InitParams {
    #[serde(default, deserialize_with = "null_default")]
    db_path: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct TitleParams {
    #[serde(default, deserialize_with = "null_default")]
    title: TitleDto,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct KeyParams {
    #[serde(default, deserialize_with = "null_default")]
    key: String,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct IdParams {
    #[serde(default, deserialize_with = "null_default")]
    id: String,
}

/// `library.list` params: `{}` (or `{"categoryId": null}`) keeps the original
/// full-library behaviour; a non-empty `categoryId` filters by shelf.
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct LibraryListParams {
    #[serde(default)]
    category_id: Option<String>,
}

/// `category.upsert` params: `{"id": string|null, "name": string, "sortOrder": int|null}`.
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct CategoryUpsertParams {
    #[serde(default)]
    id: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default)]
    sort_order: Option<i64>,
}

/// `category.assign` params: `{"titleKey": string, "categoryIds": [string]}`.
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct CategoryAssignParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default, deserialize_with = "null_default")]
    category_ids: Vec<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct HistoryUpdateParams {
    #[serde(default, deserialize_with = "null_default")]
    title: TitleDto,
    #[serde(default, deserialize_with = "null_default")]
    chapter: ChapterDto,
    #[serde(default, deserialize_with = "null_default")]
    page: i64,
    #[serde(default, deserialize_with = "null_default")]
    total_pages: i64,
    #[serde(default, deserialize_with = "null_default")]
    finished: bool,
    #[serde(default)]
    read_at: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct HistoryListParams {
    #[serde(default)]
    limit: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct CatalogIndexParams {
    #[serde(default, deserialize_with = "null_default")]
    titles: Vec<TitleDto>,
    /// true = keep previously enriched tags/rating/description when the incoming title is sparser
    /// (live-search cards); false = replace the stored row (deep indexer passes).
    #[serde(default)]
    preserve_enriched: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct CatalogSearchParams {
    #[serde(default, deserialize_with = "null_default")]
    query: String,
    #[serde(default, deserialize_with = "null_default")]
    filter: FilterDto,
    #[serde(default)]
    limit: Option<i64>,
    #[serde(default)]
    offset: Option<i64>,
    /// `Some(false)` hides adult-rated titles/types before `limit`/`offset` and `total`.
    #[serde(default)]
    include_adult: Option<bool>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct IndexMarkParams {
    #[serde(default, deserialize_with = "null_default")]
    source_id: String,
    #[serde(default, deserialize_with = "null_default")]
    mode: String,
    #[serde(default)]
    success: Option<bool>,
    #[serde(default)]
    indexed_count: Option<i64>,
    #[serde(default)]
    at: Option<i64>,
    #[serde(default)]
    error: Option<String>,
}

/// `ratings.aggregate` request: `{"titles":[RatingQueryParam...]}` (at most
/// [`ratings::MAX_BATCH_TITLES`] entries).
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct RatingsAggregateParams {
    #[serde(default, deserialize_with = "null_default")]
    titles: Vec<RatingQueryParam>,
}

/// One title of a `ratings.aggregate` batch. Every field is optional: `key`
/// and `title` are enough for a catalog lookup, `rating`/`sourceId`/`sourceName`
/// add the live title's own rating when it is not in the catalog yet.
#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct RatingQueryParam {
    #[serde(default, deserialize_with = "null_default")]
    key: String,
    #[serde(default, deserialize_with = "null_default")]
    title: String,
    #[serde(default, deserialize_with = "null_default")]
    alt_titles: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    authors: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    source_id: String,
    #[serde(default, deserialize_with = "null_default")]
    source_name: String,
    #[serde(default)]
    rating: Option<f64>,
}

impl RatingQueryParam {
    fn into_query(self) -> ratings::RatingQuery {
        ratings::RatingQuery {
            key: self.key,
            title: self.title,
            alt_titles: self.alt_titles,
            authors: self.authors,
            source_id: self.source_id,
            source_name: self.source_name,
            rating: self.rating,
        }
    }
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct FilterEvaluateParams {
    #[serde(default, deserialize_with = "null_default")]
    items: Vec<TitleDto>,
    #[serde(default, deserialize_with = "null_default")]
    filter: FilterDto,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct SavedSaveParams {
    #[serde(default)]
    id: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default, deserialize_with = "null_default")]
    query: String,
    #[serde(default, deserialize_with = "null_default")]
    filter: FilterDto,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct ReadSetParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default, deserialize_with = "null_default")]
    chapter_key: String,
    #[serde(default, deserialize_with = "null_default")]
    read: bool,
    #[serde(default)]
    read_at: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct ReadListParams {
    #[serde(default)]
    title_key: Option<String>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct ReadMarkAllParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default, deserialize_with = "null_default")]
    chapter_keys: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    read: bool,
    #[serde(default)]
    read_at: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct UpdatesSyncParams {
    #[serde(default, deserialize_with = "null_default")]
    title: TitleDto,
    #[serde(default, deserialize_with = "null_default")]
    chapters: Vec<ChapterDto>,
    #[serde(default, deserialize_with = "null_default")]
    baseline: bool,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct UpdatesAckParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default)]
    chapter_keys: Option<Vec<String>>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct AlternativesParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default)]
    limit: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct LibraryMigrateParams {
    #[serde(default, deserialize_with = "null_default")]
    from_key: String,
    #[serde(default, deserialize_with = "null_default")]
    to_title: TitleDto,
    #[serde(default)]
    chapter: Option<ChapterDto>,
    #[serde(default)]
    page: Option<i64>,
    #[serde(default)]
    total_pages: Option<i64>,
    #[serde(default)]
    finished: Option<bool>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct SimilarParams {
    #[serde(default, deserialize_with = "null_default")]
    title_key: String,
    #[serde(default)]
    limit: Option<i64>,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct BackupImportParams {
    #[serde(default, deserialize_with = "null_default")]
    data: String,
}

// ---------------------------------------------------------------------------
// Response payloads (field order matches docs/CONTRACTS.md)
// ---------------------------------------------------------------------------

#[derive(Serialize)]
struct PingData {
    version: &'static str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct InitData {
    version: &'static str,
    db_path: String,
}

#[derive(Serialize)]
struct TagsData {
    tags: Vec<tags::TagAliasDto>,
}

#[derive(Serialize)]
struct ItemsData<T> {
    items: Vec<T>,
}

#[derive(Serialize)]
struct AddedData {
    added: bool,
}

#[derive(Serialize)]
struct RemovedData {
    removed: bool,
}

#[derive(Serialize)]
struct ContainsData {
    contains: bool,
}

#[derive(Serialize)]
struct CategoryDeleteData {
    deleted: bool,
}

#[derive(Serialize)]
struct AckData {
    ok: bool,
}

#[derive(Serialize)]
struct IndexedData {
    indexed: usize,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SearchData {
    items: Vec<TitleDto>,
    total: i64,
    index_size: i64,
}

#[derive(Serialize)]
struct SavedItemData {
    item: SavedSearchDto,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MigrateData {
    ok: bool,
    moved_history: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BackupExportData {
    data: String,
    exported_at: i64,
}

#[derive(Serialize)]
struct RatingsAggregateData {
    items: Vec<ratings::RatingAggregateDto>,
}
