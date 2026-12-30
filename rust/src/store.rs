//! SQLite storage: schema + append-only migrations, library, history, saved
//! searches and the FTS5-backed catalog index.

use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use rusqlite::types::Value;
use rusqlite::{named_params, params, params_from_iter, Connection, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::filter::{
    item_canonical_tags, normalize_filter_for_storage, resolve_filter, ResolvedFilter, SortKey,
};
use crate::model::{
    null_default, ChapterDto, FilterDto, HistoryItemDto, SavedSearchDto, TitleDto,
};
use crate::ApiResult;

/// Current wall-clock time in milliseconds since the Unix epoch.
pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

// ---------------------------------------------------------------------------
// Schema & migrations
// ---------------------------------------------------------------------------

const MIGRATION_1: &str = r#"
CREATE TABLE IF NOT EXISTS series (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    key TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL DEFAULT '',
    alt_titles TEXT NOT NULL DEFAULT '',
    authors TEXT NOT NULL DEFAULT '',
    raw_tags TEXT NOT NULL DEFAULT '',
    raw_tag_count INTEGER NOT NULL DEFAULT 0,
    description TEXT NOT NULL DEFAULT '',
    rating REAL NOT NULL DEFAULT 0,
    state_norm TEXT NOT NULL DEFAULT '',
    content_type_norm TEXT NOT NULL DEFAULT '',
    content_rating_norm TEXT NOT NULL DEFAULT '',
    year INTEGER,
    updated_at INTEGER NOT NULL DEFAULT 0,
    title_lower TEXT NOT NULL DEFAULT '',
    alt_titles_lower TEXT NOT NULL DEFAULT '',
    title_json TEXT NOT NULL,
    indexed_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_series_updated_at ON series(updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_series_rating ON series(rating DESC);
CREATE INDEX IF NOT EXISTS idx_series_year ON series(year);

CREATE TABLE IF NOT EXISTS series_tags (
    series_id INTEGER NOT NULL REFERENCES series(id) ON DELETE CASCADE,
    tag_id TEXT NOT NULL,
    PRIMARY KEY (series_id, tag_id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS idx_series_tags_tag ON series_tags(tag_id, series_id);

-- External-content FTS5 index over series (title, alt titles, authors, raw
-- tags, description). Column names must match the series columns.
CREATE VIRTUAL TABLE IF NOT EXISTS series_fts USING fts5(
    title,
    alt_titles,
    authors,
    raw_tags,
    description,
    content='series',
    content_rowid='id',
    tokenize='unicode61 remove_diacritics 2'
);

CREATE TRIGGER IF NOT EXISTS series_ai AFTER INSERT ON series BEGIN
    INSERT INTO series_fts(rowid, title, alt_titles, authors, raw_tags, description)
    VALUES (new.id, new.title, new.alt_titles, new.authors, new.raw_tags, new.description);
END;

CREATE TRIGGER IF NOT EXISTS series_ad AFTER DELETE ON series BEGIN
    INSERT INTO series_fts(series_fts, rowid, title, alt_titles, authors, raw_tags, description)
    VALUES ('delete', old.id, old.title, old.alt_titles, old.authors, old.raw_tags, old.description);
END;

CREATE TRIGGER IF NOT EXISTS series_au AFTER UPDATE ON series BEGIN
    INSERT INTO series_fts(series_fts, rowid, title, alt_titles, authors, raw_tags, description)
    VALUES ('delete', old.id, old.title, old.alt_titles, old.authors, old.raw_tags, old.description);
    INSERT INTO series_fts(rowid, title, alt_titles, authors, raw_tags, description)
    VALUES (new.id, new.title, new.alt_titles, new.authors, new.raw_tags, new.description);
END;

CREATE TABLE IF NOT EXISTS library (
    key TEXT PRIMARY KEY NOT NULL,
    title_json TEXT NOT NULL,
    added_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_library_added_at ON library(added_at DESC);

CREATE TABLE IF NOT EXISTS history (
    title_key TEXT PRIMARY KEY NOT NULL,
    title_json TEXT NOT NULL,
    chapter_json TEXT NOT NULL,
    page INTEGER NOT NULL DEFAULT 0,
    total_pages INTEGER NOT NULL DEFAULT 0,
    finished INTEGER NOT NULL DEFAULT 0,
    read_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_history_read_at ON history(read_at DESC);

CREATE TABLE IF NOT EXISTS saved_searches (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    query TEXT NOT NULL DEFAULT '',
    filter_json TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_saved_updated_at ON saved_searches(updated_at DESC);
"#;

/// v0.2.0: per-chapter read marks, library chapter snapshots and the update
/// inbox. Append-only: never edit MIGRATION_1 or reorder entries.
const MIGRATION_2: &str = r#"
CREATE TABLE IF NOT EXISTS chapter_read (
    title_key TEXT NOT NULL,
    chapter_key TEXT NOT NULL,
    read_at INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (title_key, chapter_key)
);

CREATE TABLE IF NOT EXISTS title_chapters (
    title_key TEXT NOT NULL,
    chapter_key TEXT NOT NULL,
    title_json TEXT NOT NULL,
    upload_date INTEGER NOT NULL DEFAULT 0,
    number REAL NOT NULL DEFAULT 0,
    snapshot_at INTEGER NOT NULL,
    PRIMARY KEY (title_key, chapter_key)
);
CREATE INDEX IF NOT EXISTS idx_title_chapters_title ON title_chapters(title_key);

CREATE TABLE IF NOT EXISTS update_inbox (
    title_key TEXT NOT NULL,
    chapter_key TEXT NOT NULL,
    chapter_json TEXT NOT NULL,
    detected_at INTEGER NOT NULL,
    PRIMARY KEY (title_key, chapter_key)
);
CREATE INDEX IF NOT EXISTS idx_update_inbox_title ON update_inbox(title_key);
"#;

/// v0.3.0: persistent per-source catalog index metadata. Lets the app skip a
/// full re-index on launch and refresh only sources the user has opened before.
/// Append-only: never edit MIGRATION_1/MIGRATION_2 or reorder entries.
const MIGRATION_3: &str = r#"
CREATE TABLE IF NOT EXISTS source_index_state (
    source_id TEXT PRIMARY KEY NOT NULL,
    last_full_at INTEGER NOT NULL DEFAULT 0,
    last_refresh_at INTEGER NOT NULL DEFAULT 0,
    indexed_count INTEGER NOT NULL DEFAULT 0,
    last_error TEXT
);
"#;

/// Key/value metadata table. Used to remember the curated tag dictionary
/// fingerprint so `series_tags` is rebuilt automatically when the dictionary
/// (ids, labels, aliases) changes, without forcing a full catalog re-index.
const MIGRATION_4: &str = r#"
CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
);
"#;

/// v0.8.0: library shelves («полки»). `categories` holds user-defined shelves,
/// `title_categories` links library titles (by `title.key`) to shelves. Links
/// are keyed by title key without a foreign key to `library`: `category.assign`
/// accepts any non-blank key, and `library.remove`/`library.migrate` clean or
/// move the links explicitly. `name_norm` is the Unicode-lowercased, whitespace-
/// collapsed name used for case-insensitive uniqueness. Append-only: never edit
/// or reorder existing migrations.
const MIGRATION_5: &str = r#"
CREATE TABLE IF NOT EXISTS categories (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    name_norm TEXT NOT NULL DEFAULT '',
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_categories_name_norm ON categories(name_norm);
CREATE INDEX IF NOT EXISTS idx_categories_sort ON categories(sort_order, name COLLATE NOCASE);

CREATE TABLE IF NOT EXISTS title_categories (
    title_key TEXT NOT NULL,
    category_id TEXT NOT NULL,
    PRIMARY KEY (title_key, category_id),
    FOREIGN KEY (category_id) REFERENCES categories(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_title_categories_category ON title_categories(category_id);
"#;

/// Append-only migration list: entry `i` upgrades `user_version` from `i` to
/// `i + 1`. Never edit or reorder existing entries; only append new ones.
const MIGRATIONS: &[&str] = &[
    MIGRATION_1,
    MIGRATION_2,
    MIGRATION_3,
    MIGRATION_4,
    MIGRATION_5,
];

/// Open (creating parent directories when needed), configure and migrate the
/// SQLite database.
pub fn open_db(db_path: &str) -> ApiResult<Connection> {
    let is_memory = db_path == ":memory:";
    if !is_memory {
        let path = Path::new(db_path);
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent).map_err(|e| {
                    format!("Не удалось создать каталог «{}»: {e}", parent.display())
                })?;
            }
        }
    }

    let mut conn = Connection::open(db_path)
        .map_err(|e| format!("Не удалось открыть базу данных «{db_path}»: {e}"))?;

    conn.busy_timeout(Duration::from_millis(5000))
        .map_err(|e| format!("Не удалось установить busy_timeout: {e}"))?;

    let journal_mode: String = conn
        .query_row("PRAGMA journal_mode = WAL", [], |row| row.get(0))
        .map_err(|e| format!("Не удалось включить режим WAL: {e}"))?;
    if !is_memory && !journal_mode.eq_ignore_ascii_case("wal") {
        return Err(format!(
            "Не удалось включить режим WAL (база вернула режим «{journal_mode}»)"
        ));
    }

    conn.execute_batch("PRAGMA foreign_keys = ON; PRAGMA synchronous = NORMAL;")
        .map_err(|e| format!("Не удалось настроить подключение SQLite: {e}"))?;
    let foreign_keys: i64 = conn
        .query_row("PRAGMA foreign_keys", [], |row| row.get(0))
        .map_err(|e| format!("Не удалось проверить foreign_keys: {e}"))?;
    if foreign_keys != 1 {
        return Err("Не удалось включить foreign_keys".to_string());
    }

    run_migrations(&mut conn)?;
    sync_tag_dictionary(&mut conn)?;
    Ok(conn)
}

const TAG_DICT_META_KEY: &str = "tag_dictionary_fingerprint";

/// Re-derive every canonical `series_tags` link from the stored raw tags when
/// the curated tag dictionary changed (new canonical tags or new aliases).
///
/// Without this, a newly added tag such as `erotica` (label «Эротика») would
/// return nothing from an already-indexed catalog until the next full
/// re-index, because `series_tags` is written at index time. Runs in a single
/// transaction and pages through `series` in small batches to keep memory low.
pub fn sync_tag_dictionary(conn: &mut Connection) -> ApiResult<()> {
    let fingerprint = crate::tags::dictionary_fingerprint();
    let stored: Option<String> = conn
        .query_row(
            "SELECT value FROM meta WHERE key = ?1",
            params![TAG_DICT_META_KEY],
            |row| row.get(0),
        )
        .optional()
        .map_err(|e| format!("Не удалось прочитать версию словаря тегов: {e}"))?;
    if stored.as_deref() == Some(fingerprint.as_str()) {
        return Ok(());
    }
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать пересборку тегов каталога: {e}"))?;
    tx.execute("DELETE FROM series_tags", [])
        .map_err(|e| format!("Не удалось очистить связи тегов каталога: {e}"))?;
    let mut last_id: i64 = 0;
    loop {
        let rows: Vec<(i64, String)> = {
            let mut stmt = tx
                .prepare("SELECT id, title_json FROM series WHERE id > ?1 ORDER BY id ASC LIMIT ?2")
                .map_err(|e| format!("Не удалось подготовить чтение каталога: {e}"))?;
            let mapped = stmt
                .query_map(params![last_id, TAG_SYNC_BATCH], |row| {
                    Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
                })
                .map_err(|e| format!("Не удалось прочитать каталог для пересборки тегов: {e}"))?;
            let mut out = Vec::new();
            for row in mapped {
                out.push(row.map_err(|e| format!("Не удалось прочитать строку каталога: {e}"))?);
            }
            out
        };
        if rows.is_empty() {
            break;
        }
        {
            let mut insert = tx
                .prepare("INSERT OR IGNORE INTO series_tags (series_id, tag_id) VALUES (?1, ?2)")
                .map_err(|e| format!("Не удалось подготовить вставку тегов: {e}"))?;
            for (series_id, json) in &rows {
                if let Ok(title) = serde_json::from_str::<TitleDto>(json) {
                    for tag_id in item_canonical_tags(&title) {
                        insert
                            .execute(params![series_id, tag_id])
                            .map_err(|e| format!("Не удалось сохранить тег «{tag_id}»: {e}"))?;
                    }
                }
            }
        }
        last_id = rows.last().map(|(id, _)| *id).unwrap_or(last_id);
    }
    tx.execute(
        "INSERT INTO meta (key, value) VALUES (?1, ?2)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![TAG_DICT_META_KEY, fingerprint],
    )
    .map_err(|e| format!("Не удалось сохранить версию словаря тегов: {e}"))?;
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать пересборку тегов каталога: {e}"))?;
    Ok(())
}

const TAG_SYNC_BATCH: i64 = 500;

/// Apply pending migrations one by one, each in its own transaction, updating
/// `PRAGMA user_version` to the migration index. Safe to call repeatedly.
pub fn run_migrations(conn: &mut Connection) -> ApiResult<()> {
    loop {
        let current: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .map_err(|e| format!("Не удалось прочитать user_version: {e}"))?;
        if current < 0 {
            return Err(format!("Повреждённое значение PRAGMA user_version: {current}"));
        }
        let index = current as usize;
        if index >= MIGRATIONS.len() {
            return Ok(());
        }
        let tx = conn
            .transaction()
            .map_err(|e| format!("Не удалось начать транзакцию миграции: {e}"))?;
        tx.execute_batch(MIGRATIONS[index])
            .map_err(|e| format!("Ошибка миграции №{}: {e}", index + 1))?;
        let next = (index + 1) as i64;
        tx.pragma_update(None, "user_version", next)
            .map_err(|e| format!("Не удалось обновить user_version: {e}"))?;
        tx.commit()
            .map_err(|e| format!("Не удалось зафиксировать миграцию №{}: {e}", index + 1))?;
    }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

fn clean_title(title: &TitleDto) -> TitleDto {
    let mut clean = title.clone();
    clean.canonical_tags = None;
    clean
}

pub(crate) fn clean_title_json(title: &TitleDto) -> ApiResult<String> {
    serde_json::to_string(&clean_title(title))
        .map_err(|e| format!("Ошибка сериализации TitleDto: {e}"))
}

pub(crate) fn parse_title_json(json: &str, context: &str) -> ApiResult<TitleDto> {
    serde_json::from_str(json)
        .map_err(|e| format!("Повреждённые данные TitleDto ({context}): {e}"))
}

fn norm_enum(value: Option<&str>) -> String {
    value.map(|v| v.trim().to_uppercase()).unwrap_or_default()
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

/// Upsert a title into the library. Re-adding an existing key refreshes the
/// stored JSON but keeps the original `added_at` (library order is stable).
pub fn library_add(conn: &Connection, title: &TitleDto) -> ApiResult<()> {
    let now = now_ms();
    let json = clean_title_json(title)?;
    conn.execute(
        "INSERT INTO library (key, title_json, added_at, updated_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(key) DO UPDATE SET
             title_json = excluded.title_json,
             updated_at = excluded.updated_at",
        params![title.key, json, now, now],
    )
    .map_err(|e| format!("Не удалось добавить тайтл в библиотеку: {e}"))?;
    Ok(())
}

/// All library titles, newest added first.
pub fn library_list(conn: &Connection) -> ApiResult<Vec<TitleDto>> {
    let mut stmt = conn
        .prepare("SELECT title_json FROM library ORDER BY added_at DESC, rowid DESC")
        .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
    let rows = stmt
        .query_map([], |row| row.get::<_, String>(0))
        .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        let json = row.map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
        out.push(parse_title_json(&json, "library")?);
    }
    Ok(out)
}

/// Remove a title from the library together with its shelf (category) links.
/// Removing from the library drops shelf membership for that key; re-adding the
/// title later starts with no shelves.
pub fn library_remove(conn: &Connection, key: &str) -> ApiResult<()> {
    let tx = conn
        .unchecked_transaction()
        .map_err(|e| format!("Не удалось начать транзакцию удаления из библиотеки: {e}"))?;
    tx.execute("DELETE FROM title_categories WHERE title_key = ?1", params![key])
        .map_err(|e| format!("Не удалось удалить полки тайтла: {e}"))?;
    tx.execute("DELETE FROM library WHERE key = ?1", params![key])
        .map_err(|e| format!("Не удалось удалить тайтл из библиотеки: {e}"))?;
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать удаление из библиотеки: {e}"))?;
    Ok(())
}

/// Library titles assigned to `category_id`, in the regular library order
/// (newest added first: `added_at DESC, rowid DESC`). An unknown category
/// yields an empty list.
pub fn library_list_in_category(conn: &Connection, category_id: &str) -> ApiResult<Vec<TitleDto>> {
    let mut stmt = conn
        .prepare(
            "SELECT l.title_json
             FROM library l
             JOIN title_categories tc ON tc.title_key = l.key
             WHERE tc.category_id = ?1
             ORDER BY l.added_at DESC, l.rowid DESC",
        )
        .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
    let rows = stmt
        .query_map(params![category_id], |row| row.get::<_, String>(0))
        .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        let json = row.map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
        out.push(parse_title_json(&json, "library")?);
    }
    Ok(out)
}

pub fn library_contains(conn: &Connection, key: &str) -> ApiResult<bool> {
    let found: i64 = conn
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM library WHERE key = ?1)",
            params![key],
            |row| row.get(0),
        )
        .map_err(|e| format!("Не удалось проверить библиотеку: {e}"))?;
    Ok(found != 0)
}

// ---------------------------------------------------------------------------
// Library categories / shelves (v0.8.0)
// ---------------------------------------------------------------------------

/// Maximum number of shelves (categories) a library may have.
pub const CATEGORY_MAX_COUNT: usize = 100;
/// Maximum shelf name length in Unicode characters (after whitespace collapse).
pub const CATEGORY_NAME_MAX_CHARS: usize = 60;

/// `CategoryDto`: `{"id","name","sortOrder","createdAt"}`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CategoryDto {
    #[serde(default, deserialize_with = "null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "null_default")]
    pub sort_order: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub created_at: i64,
}

/// `category.list` response: all shelves plus a map `titleKey -> [categoryId]`
/// for every stored assignment (only existing categories are included).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CategoryListResponse {
    pub categories: Vec<CategoryDto>,
    pub assignments: BTreeMap<String, Vec<String>>,
}

/// `category.assign` response: the title key and its resulting (sorted) shelves.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CategoryAssignResponse {
    #[serde(default, deserialize_with = "null_default")]
    pub title_key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub category_ids: Vec<String>,
}

/// Trim, collapse inner whitespace runs to a single space and validate a shelf
/// name. Empty names and names longer than [`CATEGORY_NAME_MAX_CHARS`] are
/// rejected (never silently truncated).
pub(crate) fn clean_category_name(raw: &str) -> ApiResult<String> {
    let clean = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    if clean.is_empty() {
        return Err("Название полки не может быть пустым".to_string());
    }
    if clean.chars().count() > CATEGORY_NAME_MAX_CHARS {
        return Err(format!(
            "Слишком длинное название полки: максимум {CATEGORY_NAME_MAX_CHARS} символов"
        ));
    }
    Ok(clean)
}

/// Case-insensitive uniqueness key for an already cleaned shelf name
/// (Unicode lowercase).
pub(crate) fn category_name_key(clean_name: &str) -> String {
    clean_name.to_lowercase()
}

fn clamp_sort_order(value: i64) -> i64 {
    value.clamp(i32::MIN as i64, i32::MAX as i64)
}

/// All shelves ordered by `sort_order ASC, name COLLATE NOCASE ASC` plus every
/// stored title assignment (only rows whose category still exists, ids sorted).
pub fn category_list(conn: &Connection) -> ApiResult<CategoryListResponse> {
    let mut categories = Vec::new();
    {
        let mut stmt = conn
            .prepare(
                "SELECT id, name, sort_order, created_at
                 FROM categories
                 ORDER BY sort_order ASC, name COLLATE NOCASE ASC, id ASC",
            )
            .map_err(|e| format!("Не удалось прочитать полки: {e}"))?;
        let rows = stmt
            .query_map([], |row| {
                Ok(CategoryDto {
                    id: row.get::<_, String>(0)?,
                    name: row.get::<_, String>(1)?,
                    sort_order: row.get::<_, i64>(2)?,
                    created_at: row.get::<_, i64>(3)?,
                })
            })
            .map_err(|e| format!("Не удалось прочитать полки: {e}"))?;
        for row in rows {
            categories.push(row.map_err(|e| format!("Не удалось прочитать полки: {e}"))?);
        }
    }
    let mut assignments: BTreeMap<String, Vec<String>> = BTreeMap::new();
    {
        let mut stmt = conn
            .prepare(
                "SELECT tc.title_key, tc.category_id
                 FROM title_categories tc
                 JOIN categories c ON c.id = tc.category_id
                 ORDER BY tc.title_key ASC, tc.category_id ASC",
            )
            .map_err(|e| format!("Не удалось прочитать связи полок: {e}"))?;
        let rows = stmt
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(|e| format!("Не удалось прочитать связи полок: {e}"))?;
        for row in rows {
            let (title_key, category_id) =
                row.map_err(|e| format!("Не удалось прочитать связи полок: {e}"))?;
            assignments.entry(title_key).or_default().push(category_id);
        }
    }
    Ok(CategoryListResponse {
        categories,
        assignments,
    })
}

/// Create or update a shelf.
///
/// - `id` absent/blank: generate a UUID v4. `id` provided but unknown: create
///   with that exact id (upsert semantics).
/// - A new shelf with `sort_order == None` is appended: `max(sort_order) + 1`
///   (`0` for the first shelf).
/// - Updating an existing id keeps `created_at`; `sort_order == None` keeps the
///   stored order.
/// - Name is trimmed/collapsed, must be 1..=60 chars and unique
///   case-insensitively (Unicode lowercase) among the other shelves.
/// - Creating beyond [`CATEGORY_MAX_COUNT`] shelves is rejected.
pub fn category_upsert(
    conn: &mut Connection,
    id: Option<&str>,
    name: &str,
    sort_order: Option<i64>,
) -> ApiResult<CategoryDto> {
    let clean = clean_category_name(name)?;
    let norm = category_name_key(&clean);
    let existing_id = id.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);

    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию полок: {e}"))?;

    let existing: Option<(i64, i64)> = match existing_id.as_deref() {
        Some(cid) => tx
            .query_row(
                "SELECT sort_order, created_at FROM categories WHERE id = ?1",
                params![cid],
                |row| Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?)),
            )
            .optional()
            .map_err(|e| format!("Не удалось прочитать полку: {e}"))?,
        None => None,
    };

    let duplicate: Option<String> = tx
        .query_row(
            "SELECT id FROM categories WHERE name_norm = ?1 AND id <> ?2",
            params![norm, existing_id.as_deref().unwrap_or("")],
            |row| row.get(0),
        )
        .optional()
        .map_err(|e| format!("Не удалось проверить название полки: {e}"))?;
    if duplicate.is_some() {
        return Err(format!("Полка с названием «{clean}» уже существует"));
    }

    let (final_id, final_sort, created_at) = match (existing_id, existing) {
        (Some(cid), Some((old_sort, created_at))) => {
            let sort = sort_order.map(clamp_sort_order).unwrap_or(old_sort);
            tx.execute(
                "UPDATE categories SET name = ?1, name_norm = ?2, sort_order = ?3 WHERE id = ?4",
                params![clean, norm, sort, cid],
            )
            .map_err(|e| format!("Не удалось сохранить полку: {e}"))?;
            (cid, sort, created_at)
        }
        (maybe_id, _) => {
            let count: i64 = tx
                .query_row("SELECT COUNT(*) FROM categories", [], |row| row.get(0))
                .map_err(|e| format!("Не удалось посчитать полки: {e}"))?;
            if count as usize >= CATEGORY_MAX_COUNT {
                return Err(format!(
                    "Достигнут лимит полок: максимум {CATEGORY_MAX_COUNT}"
                ));
            }
            let cid = match maybe_id {
                Some(cid) => cid,
                None => loop {
                    let candidate = Uuid::new_v4().to_string();
                    let exists: i64 = tx
                        .query_row(
                            "SELECT EXISTS(SELECT 1 FROM categories WHERE id = ?1)",
                            params![candidate],
                            |row| row.get(0),
                        )
                        .map_err(|e| format!("Не удалось проверить id полки: {e}"))?;
                    if exists == 0 {
                        break candidate;
                    }
                },
            };
            let sort = match sort_order {
                Some(value) => clamp_sort_order(value),
                None => {
                    let max: i64 = tx
                        .query_row(
                            "SELECT COALESCE(MAX(sort_order), -1) FROM categories",
                            [],
                            |row| row.get(0),
                        )
                        .map_err(|e| format!("Не удалось вычислить порядок полки: {e}"))?;
                    clamp_sort_order(max.saturating_add(1))
                }
            };
            let created_at = now_ms();
            tx.execute(
                "INSERT INTO categories (id, name, name_norm, sort_order, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5)",
                params![cid, clean, norm, sort, created_at],
            )
            .map_err(|e| format!("Не удалось сохранить полку: {e}"))?;
            (cid, sort, created_at)
        }
    };

    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать сохранение полки: {e}"))?;
    Ok(CategoryDto {
        id: final_id,
        name: clean,
        sort_order: final_sort,
        created_at,
    })
}

/// Delete a shelf and all of its title links. Idempotent: an unknown id is a
/// no-op that returns `false`.
pub fn category_delete(conn: &mut Connection, id: &str) -> ApiResult<bool> {
    let id = id.trim();
    if id.is_empty() {
        return Ok(false);
    }
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию удаления полки: {e}"))?;
    tx.execute(
        "DELETE FROM title_categories WHERE category_id = ?1",
        params![id],
    )
    .map_err(|e| format!("Не удалось удалить связи полки: {e}"))?;
    let deleted = tx
        .execute("DELETE FROM categories WHERE id = ?1", params![id])
        .map_err(|e| format!("Не удалось удалить полку: {e}"))?;
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать удаление полки: {e}"))?;
    Ok(deleted > 0)
}

/// Replace the set of shelves of `title_key` with `category_ids`.
///
/// Ids are trimmed, deduplicated and unknown category ids are ignored; an empty
/// list clears every link of the title. Any non-blank title key is accepted
/// (the title does not have to be in `library` yet). Returns the resulting ids
/// sorted ascending.
pub fn category_assign(
    conn: &mut Connection,
    title_key: &str,
    category_ids: &[String],
) -> ApiResult<CategoryAssignResponse> {
    let title_key = title_key.trim();
    if title_key.is_empty() {
        return Err("Не указан ключ тайтла (titleKey)".to_string());
    }
    let requested: BTreeSet<String> = category_ids
        .iter()
        .map(|raw| raw.trim())
        .filter(|raw| !raw.is_empty())
        .map(str::to_string)
        .collect();

    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию полок: {e}"))?;
    tx.execute(
        "DELETE FROM title_categories WHERE title_key = ?1",
        params![title_key],
    )
    .map_err(|e| format!("Не удалось обновить полки тайтла: {e}"))?;

    let mut applied: Vec<String> = Vec::new();
    {
        let mut exists = tx
            .prepare("SELECT EXISTS(SELECT 1 FROM categories WHERE id = ?1)")
            .map_err(|e| format!("Не удалось проверить полку: {e}"))?;
        let mut insert = tx
            .prepare("INSERT OR IGNORE INTO title_categories (title_key, category_id) VALUES (?1, ?2)")
            .map_err(|e| format!("Не удалось сохранить связи полок: {e}"))?;
        for category_id in &requested {
            let found: i64 = exists
                .query_row(params![category_id], |row| row.get(0))
                .map_err(|e| format!("Не удалось проверить полку: {e}"))?;
            if found != 0 {
                insert
                    .execute(params![title_key, category_id])
                    .map_err(|e| format!("Не удалось сохранить связи полок: {e}"))?;
                applied.push(category_id.clone());
            }
        }
    }
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать полки тайтла: {e}"))?;

    Ok(CategoryAssignResponse {
        title_key: title_key.to_string(),
        category_ids: applied,
    })
}

// ---------------------------------------------------------------------------
// History
// ---------------------------------------------------------------------------

/// Upsert reading progress by `title.key`. A missing or non-positive `read_at`
/// falls back to the current time; `updated_at` is always the current time.
#[allow(clippy::too_many_arguments)]
pub fn history_update(
    conn: &Connection,
    title: &TitleDto,
    chapter: &ChapterDto,
    page: i64,
    total_pages: i64,
    finished: bool,
    read_at: Option<i64>,
) -> ApiResult<()> {
    let now = now_ms();
    let read_at = read_at.filter(|v| *v > 0).unwrap_or(now);
    let title_json = clean_title_json(title)?;
    let chapter_json = serde_json::to_string(chapter)
        .map_err(|e| format!("Ошибка сериализации ChapterDto: {e}"))?;
    conn.execute(
        "INSERT INTO history (title_key, title_json, chapter_json, page, total_pages, finished, read_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT(title_key) DO UPDATE SET
             title_json = excluded.title_json,
             chapter_json = excluded.chapter_json,
             page = excluded.page,
             total_pages = excluded.total_pages,
             finished = excluded.finished,
             read_at = excluded.read_at,
             updated_at = excluded.updated_at",
        params![
            title.key,
            title_json,
            chapter_json,
            page.max(0),
            total_pages.max(0),
            if finished { 1_i64 } else { 0_i64 },
            read_at,
            now
        ],
    )
    .map_err(|e| format!("Не удалось сохранить прогресс чтения: {e}"))?;
    Ok(())
}

/// History entries, latest read first.
pub fn history_list(conn: &Connection, limit: i64) -> ApiResult<Vec<HistoryItemDto>> {
    let limit = limit.clamp(0, 10_000);
    let mut stmt = conn
        .prepare(
            "SELECT title_json, chapter_json, page, total_pages, finished, read_at, updated_at
             FROM history
             ORDER BY read_at DESC, updated_at DESC, rowid DESC
             LIMIT ?1",
        )
        .map_err(|e| format!("Не удалось прочитать историю: {e}"))?;
    let rows = stmt
        .query_map(params![limit], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, i64>(2)?,
                row.get::<_, i64>(3)?,
                row.get::<_, i64>(4)?,
                row.get::<_, i64>(5)?,
                row.get::<_, i64>(6)?,
            ))
        })
        .map_err(|e| format!("Не удалось прочитать историю: {e}"))?;

    let mut out = Vec::new();
    for row in rows {
        let (title_json, chapter_json, page, total_pages, finished, read_at, updated_at) =
            row.map_err(|e| format!("Не удалось прочитать историю: {e}"))?;
        let title = parse_title_json(&title_json, "history")?;
        let chapter: ChapterDto = serde_json::from_str(&chapter_json)
            .map_err(|e| format!("Повреждённые данные ChapterDto (history): {e}"))?;
        out.push(HistoryItemDto {
            title,
            chapter,
            page,
            total_pages,
            finished: finished != 0,
            read_at,
            updated_at,
        });
    }
    Ok(out)
}

pub fn history_remove(conn: &Connection, key: &str) -> ApiResult<()> {
    conn.execute("DELETE FROM history WHERE title_key = ?1", params![key])
        .map_err(|e| format!("Не удалось удалить запись истории: {e}"))?;
    Ok(())
}

pub fn history_clear(conn: &Connection) -> ApiResult<()> {
    conn.execute("DELETE FROM history", [])
        .map_err(|e| format!("Не удалось очистить историю: {e}"))?;
    Ok(())
}

// ---------------------------------------------------------------------------
// Saved searches
// ---------------------------------------------------------------------------

fn saved_row_to_dto(
    id: String,
    name: String,
    query: String,
    filter_json: String,
    created_at: i64,
    updated_at: i64,
) -> ApiResult<SavedSearchDto> {
    let filter: FilterDto = serde_json::from_str(&filter_json)
        .map_err(|e| format!("Повреждённый фильтр сохранённого поиска: {e}"))?;
    Ok(SavedSearchDto {
        id,
        name,
        query,
        filter,
        created_at,
        updated_at,
    })
}

/// All saved searches, most recently updated first.
pub fn saved_list(conn: &Connection) -> ApiResult<Vec<SavedSearchDto>> {
    let mut stmt = conn
        .prepare(
            "SELECT id, name, query, filter_json, created_at, updated_at
             FROM saved_searches
             ORDER BY updated_at DESC, created_at DESC, rowid DESC",
        )
        .map_err(|e| format!("Не удалось прочитать сохранённые поиски: {e}"))?;
    let rows = stmt
        .query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, String>(3)?,
                row.get::<_, i64>(4)?,
                row.get::<_, i64>(5)?,
            ))
        })
        .map_err(|e| format!("Не удалось прочитать сохранённые поиски: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        let (id, name, query, filter_json, created_at, updated_at) =
            row.map_err(|e| format!("Не удалось прочитать сохранённые поиски: {e}"))?;
        out.push(saved_row_to_dto(id, name, query, filter_json, created_at, updated_at)?);
    }
    Ok(out)
}

/// Insert or update a saved search. `None` / blank id generates a UUID v4;
/// updating an existing id preserves `createdAt` and refreshes `updatedAt`.
pub fn saved_save(
    conn: &Connection,
    id: Option<&str>,
    name: &str,
    query: &str,
    filter: &FilterDto,
) -> ApiResult<SavedSearchDto> {
    let now = now_ms();
    let normalized = normalize_filter_for_storage(filter);
    let filter_json = serde_json::to_string(&normalized)
        .map_err(|e| format!("Ошибка сериализации FilterDto: {e}"))?;

    let id = match id.map(str::trim).filter(|s| !s.is_empty()) {
        Some(existing) => existing.to_string(),
        None => loop {
            let candidate = Uuid::new_v4().to_string();
            let exists: i64 = conn
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM saved_searches WHERE id = ?1)",
                    params![candidate],
                    |row| row.get(0),
                )
                .map_err(|e| format!("Не удалось проверить id сохранённого поиска: {e}"))?;
            if exists == 0 {
                break candidate;
            }
        },
    };

    conn.execute(
        "INSERT INTO saved_searches (id, name, query, filter_json, created_at, updated_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)
         ON CONFLICT(id) DO UPDATE SET
             name = excluded.name,
             query = excluded.query,
             filter_json = excluded.filter_json,
             updated_at = excluded.updated_at",
        params![id, name, query, filter_json, now, now],
    )
    .map_err(|e| format!("Не удалось сохранить поиск: {e}"))?;

    let (id, name, query, filter_json, created_at, updated_at) = conn
        .query_row(
            "SELECT id, name, query, filter_json, created_at, updated_at
             FROM saved_searches WHERE id = ?1",
            params![id],
            |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, String>(3)?,
                    row.get::<_, i64>(4)?,
                    row.get::<_, i64>(5)?,
                ))
            },
        )
        .map_err(|e| format!("Не удалось прочитать сохранённый поиск: {e}"))?;
    saved_row_to_dto(id, name, query, filter_json, created_at, updated_at)
}

pub fn saved_delete(conn: &Connection, id: &str) -> ApiResult<()> {
    conn.execute("DELETE FROM saved_searches WHERE id = ?1", params![id])
        .map_err(|e| format!("Не удалось удалить сохранённый поиск: {e}"))?;
    Ok(())
}

// ---------------------------------------------------------------------------
// Catalog index
// ---------------------------------------------------------------------------

/// Upsert titles into the catalog index (series, canonical tag links, FTS5).
/// Validation happens before any write, so a bad batch leaves the index intact.
pub fn index_titles(conn: &mut Connection, titles: &[TitleDto]) -> ApiResult<usize> {
    index_titles_with(conn, titles, false)
}

/// Like [index_titles], with an optional [preserve_enriched] mode: when true, a sparse incoming title
/// (live-search card) is merged into the stored `title_json` instead of replacing it, so it cannot wipe
/// tags/rating/description enriched by deep indexer passes or a details fetch.
pub fn index_titles_with(
    conn: &mut Connection,
    titles: &[TitleDto],
    preserve_enriched: bool,
) -> ApiResult<usize> {
    for (i, title) in titles.iter().enumerate() {
        if title.key.trim().is_empty() {
            return Err(format!("Не указан ключ тайтла: titles[{i}].key"));
        }
    }
    if titles.is_empty() {
        return Ok(0);
    }
    let indexed_at = now_ms();
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию индексации: {e}"))?;
    for title in titles {
        upsert_series(&tx, title, indexed_at, preserve_enriched)?;
    }
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать индексацию: {e}"))?;
    Ok(titles.len())
}

/// Merges a stored catalog [TitleDto] with a newly indexed one, keeping the richer data from either side:
/// a sparse live-search card (2-3 tags, rating 0, empty description) must not wipe tags/rating/description
/// that the deep indexer, a details fetch or another pass already enriched.
fn merge_catalog_title(existing: TitleDto, mut incoming: TitleDto) -> TitleDto {
    if incoming.title.trim().is_empty() {
        incoming.title = existing.title.clone();
    }
    if incoming.source_id.trim().is_empty() {
        incoming.source_id = existing.source_id.clone();
    }
    if incoming.source_name.trim().is_empty() {
        incoming.source_name = existing.source_name.clone();
    }
    if incoming.url.trim().is_empty() {
        incoming.url = existing.url.clone();
    }
    if incoming.public_url.trim().is_empty() {
        incoming.public_url = existing.public_url.clone();
    }
    if incoming.alt_titles.is_empty() {
        incoming.alt_titles = existing.alt_titles.clone();
    }
    if incoming.authors.is_empty() {
        incoming.authors = existing.authors.clone();
    }
    let incoming_canonical = crate::filter::item_canonical_tags(&incoming).len();
    let existing_canonical = crate::filter::item_canonical_tags(&existing).len();
    if existing_canonical > incoming_canonical || (incoming.tags.is_empty() && !existing.tags.is_empty()) {
        incoming.tags = existing.tags.clone();
    }
    if incoming.rating <= 0.0 && existing.rating > 0.0 {
        incoming.rating = existing.rating;
    }
    if incoming.description.as_deref().map(str::trim).unwrap_or("").is_empty()
        && existing
            .description
            .as_deref()
            .map(str::trim)
            .map(|d| !d.is_empty())
            .unwrap_or(false)
    {
        incoming.description = existing.description.clone();
    }
    if incoming.content_rating.as_deref().map(str::trim).unwrap_or("").is_empty() {
        incoming.content_rating = existing.content_rating.clone();
    }
    if incoming.content_type.as_deref().map(str::trim).unwrap_or("").is_empty() {
        incoming.content_type = existing.content_type.clone();
    }
    if incoming.state.as_deref().map(str::trim).unwrap_or("").is_empty() {
        incoming.state = existing.state.clone();
    }
    if incoming.cover_url.is_none() {
        incoming.cover_url = existing.cover_url.clone();
    }
    if incoming.large_cover_url.is_none() {
        incoming.large_cover_url = existing.large_cover_url.clone();
    }
    if incoming.year.is_none() {
        incoming.year = existing.year;
    }
    if incoming.chapter_count <= 0 {
        incoming.chapter_count = existing.chapter_count;
    }
    incoming.updated_at = incoming.updated_at.max(existing.updated_at);
    incoming.canonical_tags = None;
    incoming
}

fn upsert_series(
    tx: &Transaction<'_>,
    title: &TitleDto,
    indexed_at: i64,
    preserve_enriched: bool,
) -> ApiResult<()> {
    // In preserve_enriched mode (live-search cards) read the stored title first and merge into it so a sparse
    // row cannot degrade tags/rating/description enriched earlier. Deep indexer passes replace the row.
    let merged: TitleDto = if preserve_enriched {
        match tx.query_row(
            "SELECT title_json FROM series WHERE key = ?1",
            params![title.key],
            |row| row.get::<_, String>(0),
        ) {
            Ok(raw) => match serde_json::from_str::<TitleDto>(&raw) {
                Ok(existing) => merge_catalog_title(existing, title.clone()),
                Err(_) => title.clone(),
            },
            Err(_) => title.clone(),
        }
    } else {
        title.clone()
    };
    let title = &merged;
    let alt_titles: String = title
        .alt_titles
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join("\n");
    let alt_titles_lower: String = title
        .alt_titles
        .iter()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join("\n");
    let authors: String = title
        .authors
        .iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");

    let mut raw_parts: Vec<&str> = Vec::new();
    for tag in &title.tags {
        let tag_title = tag.title.trim();
        let tag_key = tag.key.trim();
        if !tag_title.is_empty() {
            raw_parts.push(tag_title);
        }
        if !tag_key.is_empty() && !tag_key.eq_ignore_ascii_case(tag_title) {
            raw_parts.push(tag_key);
        }
    }
    let raw_tags = raw_parts.join(" ");

    let description = title.description.clone().unwrap_or_default();
    let title_lower = title.title.to_lowercase();
    let title_json = clean_title_json(title)?;

    tx.execute(
        "INSERT INTO series (
             key, title, alt_titles, authors, raw_tags, raw_tag_count, description, rating,
             state_norm, content_type_norm, content_rating_norm, year, updated_at,
             title_lower, alt_titles_lower, title_json, indexed_at
         ) VALUES (
             :key, :title, :alt_titles, :authors, :raw_tags, :raw_tag_count, :description, :rating,
             :state_norm, :content_type_norm, :content_rating_norm, :year, :updated_at,
             :title_lower, :alt_titles_lower, :title_json, :indexed_at
         )
         ON CONFLICT(key) DO UPDATE SET
             title = excluded.title,
             alt_titles = excluded.alt_titles,
             authors = excluded.authors,
             raw_tags = excluded.raw_tags,
             raw_tag_count = excluded.raw_tag_count,
             description = excluded.description,
             rating = excluded.rating,
             state_norm = excluded.state_norm,
             content_type_norm = excluded.content_type_norm,
             content_rating_norm = excluded.content_rating_norm,
             year = excluded.year,
             updated_at = excluded.updated_at,
             title_lower = excluded.title_lower,
             alt_titles_lower = excluded.alt_titles_lower,
             title_json = excluded.title_json,
             indexed_at = excluded.indexed_at",
        named_params! {
            ":key": title.key,
            ":title": title.title,
            ":alt_titles": alt_titles,
            ":authors": authors,
            ":raw_tags": raw_tags,
            ":raw_tag_count": title.tags.len() as i64,
            ":description": description,
            ":rating": title.rating as f64,
            ":state_norm": norm_enum(title.state.as_deref()),
            ":content_type_norm": norm_enum(title.content_type.as_deref()),
            ":content_rating_norm": norm_enum(title.content_rating.as_deref()),
            ":year": title.year,
            ":updated_at": title.updated_at,
            ":title_lower": title_lower,
            ":alt_titles_lower": alt_titles_lower,
            ":title_json": title_json,
            ":indexed_at": indexed_at,
        },
    )
    .map_err(|e| format!("Не удалось проиндексировать тайтл «{}»: {e}", title.key))?;

    let series_id: i64 = tx
        .query_row(
            "SELECT id FROM series WHERE key = ?1",
            params![title.key],
            |row| row.get(0),
        )
        .map_err(|e| format!("Не удалось получить id тайтла «{}»: {e}", title.key))?;

    tx.execute("DELETE FROM series_tags WHERE series_id = ?1", params![series_id])
        .map_err(|e| format!("Не удалось обновить теги тайтла «{}»: {e}", title.key))?;

    let canonical = item_canonical_tags(title);
    if !canonical.is_empty() {
        let mut stmt = tx
            .prepare("INSERT OR IGNORE INTO series_tags (series_id, tag_id) VALUES (?1, ?2)")
            .map_err(|e| format!("Не удалось подготовить вставку тегов: {e}"))?;
        for tag_id in &canonical {
            stmt.execute(params![series_id, tag_id])
                .map_err(|e| format!("Не удалось сохранить тег «{tag_id}»: {e}"))?;
        }
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Catalog search
// ---------------------------------------------------------------------------

pub struct SearchOutcome {
    pub items: Vec<TitleDto>,
    pub total: i64,
    pub index_size: i64,
}

fn placeholders(count: usize) -> String {
    std::iter::repeat("?").take(count).collect::<Vec<_>>().join(",")
}

fn where_clause(clauses: &[String]) -> String {
    if clauses.is_empty() {
        String::new()
    } else {
        format!("WHERE {}", clauses.join(" AND "))
    }
}

/// Append the SQL translation of a resolved filter. The generated conditions
/// are equivalent to `evaluate_item(..).status == "matched"`:
/// - tag conditions require the series to have at least one raw tag (items
///   without tags are "unverified", never "matched");
/// - include all = one EXISTS per canonical tag; include any = one EXISTS over
///   all tags; exclude = NOT EXISTS over excluded tags;
/// - states/types/contentRatings compare against pre-normalized columns;
/// - year range requires a non-NULL year inside the inclusive range.
fn push_filter_sql(
    filter: &ResolvedFilter,
    clauses: &mut Vec<String>,
    params: &mut Vec<Value>,
    exclude_adult: bool,
) {
    if exclude_adult {
        // Mirrors TitleDto.isAdultContent() in the app: ADULT rating or an adult-only content type.
        clauses.push("s.content_rating_norm != 'ADULT'".to_string());
        clauses.push(
            "s.content_type_norm NOT IN ('HENTAI','DOUJINSHI','GAME_CG','ARTIST_CG')".to_string(),
        );
    }
    if !filter.include.is_empty() || !filter.exclude.is_empty() {
        clauses.push("s.raw_tag_count > 0".to_string());
    }
    if !filter.include.is_empty() {
        if filter.tag_mode_any {
            clauses.push(format!(
                "EXISTS (SELECT 1 FROM series_tags st WHERE st.series_id = s.id AND st.tag_id IN ({}))",
                placeholders(filter.include.len())
            ));
            for id in &filter.include {
                params.push(Value::Text(id.clone()));
            }
        } else {
            for id in &filter.include {
                clauses.push(
                    "EXISTS (SELECT 1 FROM series_tags st WHERE st.series_id = s.id AND st.tag_id = ?)"
                        .to_string(),
                );
                params.push(Value::Text(id.clone()));
            }
        }
    }
    if !filter.exclude.is_empty() {
        clauses.push(format!(
            "NOT EXISTS (SELECT 1 FROM series_tags st WHERE st.series_id = s.id AND st.tag_id IN ({}))",
            placeholders(filter.exclude.len())
        ));
        for id in &filter.exclude {
            params.push(Value::Text(id.clone()));
        }
    }
    if !filter.states.is_empty() {
        clauses.push(format!(
            "s.state_norm IN ({})",
            placeholders(filter.states.len())
        ));
        for value in &filter.states {
            params.push(Value::Text(value.clone()));
        }
    }
    if !filter.types.is_empty() {
        clauses.push(format!(
            "s.content_type_norm IN ({})",
            placeholders(filter.types.len())
        ));
        for value in &filter.types {
            params.push(Value::Text(value.clone()));
        }
    }
    if !filter.content_ratings.is_empty() {
        clauses.push(format!(
            "s.content_rating_norm IN ({})",
            placeholders(filter.content_ratings.len())
        ));
        for value in &filter.content_ratings {
            params.push(Value::Text(value.clone()));
        }
    }
    if let Some(from) = filter.year_from {
        clauses.push("(s.year IS NOT NULL AND s.year >= ?)".to_string());
        params.push(Value::Integer(from as i64));
    }
    if let Some(to) = filter.year_to {
        clauses.push("(s.year IS NOT NULL AND s.year <= ?)".to_string());
        params.push(Value::Integer(to as i64));
    }
}

/// ORDER BY for every sort except FTS relevance (bm25) and LIKE relevance.
fn base_order(sort: SortKey) -> &'static str {
    match sort {
        // Empty-query relevance == popularity/rating desc, then title.
        SortKey::Relevance | SortKey::Popularity | SortKey::Rating => {
            "s.rating DESC, s.title COLLATE NOCASE ASC, s.key ASC"
        }
        SortKey::Updated => "s.updated_at DESC, s.title COLLATE NOCASE ASC, s.key ASC",
        SortKey::Newest => {
            "s.indexed_at DESC, s.updated_at DESC, s.title COLLATE NOCASE ASC, s.key ASC"
        }
        SortKey::Alphabetical => "s.title COLLATE NOCASE ASC, s.key ASC",
    }
}

/// Split user text into alphanumeric tokens (Unicode-aware). Tokens never
/// contain FTS5 syntax characters, so quoting them is always safe.
pub fn fts_tokens(query: &str) -> Vec<String> {
    let mut seen = std::collections::HashSet::new();
    let mut out = Vec::new();
    for part in query.split(|c: char| !c.is_alphanumeric()) {
        if part.is_empty() {
            continue;
        }
        let token = part.to_lowercase();
        if seen.insert(token.clone()) {
            out.push(token);
        }
    }
    out
}

/// Build a safe FTS5 MATCH expression: every token is a quoted phrase and
/// adjacent phrases are ANDed by FTS5.
pub fn build_fts_query(tokens: &[String]) -> String {
    tokens
        .iter()
        .map(|t| format!("\"{}\"", t.replace('"', "\"\"")))
        .collect::<Vec<_>>()
        .join(" ")
}

/// Explicit prefix FTS5 query for AI-search stems: tokens ending with `*` become prefix
/// terms (`огнестрельн* оруж*` matches «огнестрельное оружие» / «огнестрельным оружием»),
/// all other tokens stay exact quoted phrases. Returns `None` when no token has a `*` or
/// the query has no tokens, so ordinary searches keep their exact + LIKE behaviour.
pub fn parse_starred_fts_query(query: &str) -> Option<String> {
    let mut parts = Vec::new();
    let mut any_prefix = false;
    let mut seen = std::collections::HashSet::new();
    for raw in query.split(|c: char| !(c.is_alphanumeric() || c == '*')) {
        if raw.is_empty() {
            continue;
        }
        let wants_prefix = raw.ends_with('*');
        let token: String = raw
            .chars()
            .filter(|c| c.is_alphanumeric())
            .flat_map(|c| c.to_lowercase())
            .collect();
        if token.is_empty() || !seen.insert((token.clone(), wants_prefix)) {
            continue;
        }
        let escaped = token.replace('"', "\"\"");
        if wants_prefix && token.chars().count() >= 3 {
            any_prefix = true;
            parts.push(format!("\"{escaped}\"*"));
        } else {
            parts.push(format!("\"{escaped}\""));
        }
    }
    if !any_prefix || parts.is_empty() {
        None
    } else {
        Some(parts.join(" "))
    }
}

fn like_escape(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        if ch == '\\' || ch == '%' || ch == '_' {
            out.push('\\');
        }
        out.push(ch);
    }
    out
}

fn count_rows(conn: &Connection, sql: &str, params: &[Value]) -> ApiResult<i64> {
    conn.query_row(sql, params_from_iter(params.iter()), |row| row.get(0))
        .map_err(|e| format!("Ошибка запроса каталога: {e}"))
}

fn fetch_titles(conn: &Connection, sql: &str, params: &[Value]) -> ApiResult<Vec<TitleDto>> {
    let mut stmt = conn
        .prepare(sql)
        .map_err(|e| format!("Ошибка подготовки запроса каталога: {e}"))?;
    let rows = stmt
        .query_map(params_from_iter(params.iter()), |row| row.get::<_, String>(0))
        .map_err(|e| format!("Ошибка запроса каталога: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        let json = row.map_err(|e| format!("Ошибка чтения результата каталога: {e}"))?;
        out.push(parse_title_json(&json, "catalog")?);
    }
    Ok(out)
}

#[allow(clippy::too_many_arguments)]
fn run_fts(
    conn: &Connection,
    fts_query: &str,
    filter: &ResolvedFilter,
    limit: i64,
    offset: i64,
    index_size: i64,
    exclude_adult: bool,
) -> ApiResult<SearchOutcome> {
    let mut clauses = vec!["series_fts MATCH ?".to_string()];
    let mut params = vec![Value::Text(fts_query.to_string())];
    push_filter_sql(filter, &mut clauses, &mut params, exclude_adult);
    let where_sql = where_clause(&clauses);

    let total = count_rows(
        conn,
        &format!(
            "SELECT COUNT(*) FROM series_fts JOIN series s ON s.id = series_fts.rowid {where_sql}"
        ),
        &params,
    )?;
    if total == 0 {
        return Ok(SearchOutcome {
            items: Vec::new(),
            total: 0,
            index_size,
        });
    }

    let order = if filter.sort == SortKey::Relevance {
        "bm25(series_fts) ASC, s.rating DESC, s.title COLLATE NOCASE ASC, s.key ASC"
    } else {
        base_order(filter.sort)
    };
    let sql = format!(
        "SELECT s.title_json FROM series_fts JOIN series s ON s.id = series_fts.rowid {where_sql} ORDER BY {order} LIMIT ? OFFSET ?"
    );
    params.push(Value::Integer(limit));
    params.push(Value::Integer(offset));
    let items = fetch_titles(conn, &sql, &params)?;
    Ok(SearchOutcome {
        items,
        total,
        index_size,
    })
}

/// LIKE prefix fallback on lower-cased title and alt titles (case-insensitive
/// for Cyrillic too, because both sides are lower-cased in Rust).
#[allow(clippy::too_many_arguments)]
fn run_like(
    conn: &Connection,
    query: &str,
    filter: &ResolvedFilter,
    limit: i64,
    offset: i64,
    index_size: i64,
    exclude_adult: bool,
) -> ApiResult<SearchOutcome> {
    let prefix = query.trim().to_lowercase();
    let escaped = like_escape(&prefix);
    let pat_title = format!("{escaped}%");
    // Alt titles are stored newline-separated: a prefix match is either at the
    // very start of the column (first alt title) or right after a newline.
    let pat_alt_line = format!("%\n{escaped}%");

    let mut clauses = vec![
        "(s.title_lower LIKE ? ESCAPE '\\' OR s.alt_titles_lower LIKE ? ESCAPE '\\' OR s.alt_titles_lower LIKE ? ESCAPE '\\')"
            .to_string(),
    ];
    let mut params = vec![
        Value::Text(pat_title.clone()),
        Value::Text(pat_title.clone()),
        Value::Text(pat_alt_line),
    ];
    push_filter_sql(filter, &mut clauses, &mut params, exclude_adult);
    let where_sql = where_clause(&clauses);

    let total = count_rows(
        conn,
        &format!("SELECT COUNT(*) FROM series s {where_sql}"),
        &params,
    )?;
    if total == 0 {
        return Ok(SearchOutcome {
            items: Vec::new(),
            total: 0,
            index_size,
        });
    }

    let (order, extra): (&str, Vec<Value>) = if filter.sort == SortKey::Relevance {
        (
            "CASE WHEN s.title_lower LIKE ? ESCAPE '\\' THEN 0 ELSE 1 END ASC, s.rating DESC, s.title COLLATE NOCASE ASC, s.key ASC",
            vec![Value::Text(pat_title)],
        )
    } else {
        (base_order(filter.sort), Vec::new())
    };
    let sql = format!("SELECT s.title_json FROM series s {where_sql} ORDER BY {order} LIMIT ? OFFSET ?");
    params.extend(extra);
    params.push(Value::Integer(limit));
    params.push(Value::Integer(offset));
    let items = fetch_titles(conn, &sql, &params)?;
    Ok(SearchOutcome {
        items,
        total,
        index_size,
    })
}

/// Maximum page size accepted by `catalog.search` (v0.3.0: raised from 10 000
/// to 2 000 so deep-catalog UI pages stay bounded; callers paginate via `offset`).
pub const CATALOG_SEARCH_MAX_LIMIT: i64 = 2000;

/// Search the local catalog index.
///
/// - Empty/whitespace query: every series matching the filter, ordered by sort
///   (`relevance` behaves as popularity/rating desc).
/// - Non-empty query: FTS5 MATCH over quoted user tokens, then the filter
///   applied strictly (matched only). If that yields no rows, fall back to a
///   LIKE prefix search on titles and alt titles.
/// - `total` is the match count before `limit`/`offset`; `indexSize` is the
///   number of series in the index. `limit` is clamped to `0..=2000`, `offset`
///   to `>= 0`; negative offsets behave like 0.
pub fn search_catalog(
    conn: &Connection,
    query: &str,
    filter: &FilterDto,
    limit: i64,
    offset: i64,
) -> ApiResult<SearchOutcome> {
    search_catalog_filtered(conn, query, filter, limit, offset, None)
}

/// Same as [`search_catalog`] with an optional adult-content gate:
/// `include_adult = Some(false)` additionally excludes titles whose
/// `contentRating` is `ADULT` or whose `contentType` is an adult-only type
/// (`HENTAI`, `DOUJINSHI`, `GAME_CG`, `ARTIST_CG`) — the SQL equivalent of the
/// app's `TitleDto.isAdultContent()` check. `None`/`Some(true)` keep the
/// previous behaviour (no adult filtering). The gate is applied before
/// `limit`/`offset` and before `total` is counted, so previews and results
/// agree when 18+ mode is off.
pub fn search_catalog_filtered(
    conn: &Connection,
    query: &str,
    filter: &FilterDto,
    limit: i64,
    offset: i64,
    include_adult: Option<bool>,
) -> ApiResult<SearchOutcome> {
    let resolved = resolve_filter(filter);
    let limit = limit.clamp(0, CATALOG_SEARCH_MAX_LIMIT);
    let offset = offset.max(0);
    let exclude_adult = matches!(include_adult, Some(false));
    let index_size = count_rows(conn, "SELECT COUNT(*) FROM series", &[])?;

    let trimmed = query.trim();
    if trimmed.is_empty() {
        let mut clauses = Vec::new();
        let mut params = Vec::new();
        push_filter_sql(&resolved, &mut clauses, &mut params, exclude_adult);
        let where_sql = where_clause(&clauses);
        let total = count_rows(
            conn,
            &format!("SELECT COUNT(*) FROM series s {where_sql}"),
            &params,
        )?;
        if total == 0 {
            return Ok(SearchOutcome {
                items: Vec::new(),
                total: 0,
                index_size,
            });
        }
        let sql = format!(
            "SELECT s.title_json FROM series s {where_sql} ORDER BY {} LIMIT ? OFFSET ?",
            base_order(resolved.sort)
        );
        params.push(Value::Integer(limit));
        params.push(Value::Integer(offset));
        let items = fetch_titles(conn, &sql, &params)?;
        return Ok(SearchOutcome {
            items,
            total,
            index_size,
        });
    }

    if let Some(prefix_query) = parse_starred_fts_query(trimmed) {
        let prefix_outcome = run_fts(
            conn,
            &prefix_query,
            &resolved,
            limit,
            offset,
            index_size,
            exclude_adult,
        )?;
        if prefix_outcome.total > 0 {
            return Ok(prefix_outcome);
        }
    }
    let tokens = fts_tokens(trimmed);
    if !tokens.is_empty() {
        let fts_query = build_fts_query(&tokens);
        let outcome = run_fts(
            conn,
            &fts_query,
            &resolved,
            limit,
            offset,
            index_size,
            exclude_adult,
        )?;
        if outcome.total > 0 {
            return Ok(outcome);
        }
    }
    run_like(conn, trimmed, &resolved, limit, offset, index_size, exclude_adult)
}

// ---------------------------------------------------------------------------
// Catalog stats & persistent per-source index state (v0.3.0)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CatalogSourceStat {
    pub source_id: String,
    pub source_name: String,
    pub count: i64,
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CatalogStats {
    pub total: i64,
    pub by_source: Vec<CatalogSourceStat>,
}

/// Per-source series counts in the local catalog index, sorted by count desc
/// (ties: sourceId asc). `sourceId`/`sourceName` come from the stored TitleDto
/// JSON; a missing sourceId falls back to the `SOURCE:` prefix of `series.key`.
pub fn catalog_stats(conn: &Connection) -> ApiResult<CatalogStats> {
    let total = count_rows(conn, "SELECT COUNT(*) FROM series", &[])?;
    let mut stmt = conn
        .prepare(
            "SELECT
                 CASE
                     WHEN json_extract(title_json, '$.sourceId') IS NOT NULL
                          AND json_extract(title_json, '$.sourceId') <> ''
                     THEN json_extract(title_json, '$.sourceId')
                     WHEN instr(key, ':') > 0 THEN substr(key, 1, instr(key, ':') - 1)
                     ELSE key
                 END AS source_id,
                 COALESCE(json_extract(title_json, '$.sourceName'), '') AS source_name,
                 COUNT(*) AS cnt
             FROM series
             GROUP BY source_id
             ORDER BY cnt DESC, source_id ASC",
        )
        .map_err(|e| format!("Ошибка подготовки статистики каталога: {e}"))?;
    let rows = stmt
        .query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, i64>(2)?,
            ))
        })
        .map_err(|e| format!("Ошибка чтения статистики каталога: {e}"))?;
    let mut by_source: Vec<CatalogSourceStat> = Vec::new();
    for row in rows {
        let (source_id, source_name, count) =
            row.map_err(|e| format!("Ошибка чтения статистики каталога: {e}"))?;
        by_source.push(CatalogSourceStat {
            source_id,
            source_name,
            count,
        });
    }
    Ok(CatalogStats { total, by_source })
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexSourceStateDto {
    pub source_id: String,
    pub last_full_at: i64,
    pub last_refresh_at: i64,
    pub indexed_count: i64,
    pub last_error: Option<String>,
}

/// All per-source index state rows, sorted by source_id.
pub fn index_status(conn: &Connection) -> ApiResult<Vec<IndexSourceStateDto>> {
    let mut stmt = conn
        .prepare(
            "SELECT source_id, last_full_at, last_refresh_at, indexed_count, last_error
             FROM source_index_state
             ORDER BY source_id ASC",
        )
        .map_err(|e| format!("Не удалось прочитать состояние индексации: {e}"))?;
    let rows = stmt
        .query_map([], |row| {
            Ok(IndexSourceStateDto {
                source_id: row.get::<_, String>(0)?,
                last_full_at: row.get::<_, i64>(1)?,
                last_refresh_at: row.get::<_, i64>(2)?,
                indexed_count: row.get::<_, i64>(3)?,
                last_error: row.get::<_, Option<String>>(4)?,
            })
        })
        .map_err(|e| format!("Не удалось прочитать состояние индексации: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        out.push(row.map_err(|e| format!("Не удалось прочитать состояние индексации: {e}"))?);
    }
    Ok(out)
}

/// Mark the outcome of an indexing run for one source (see docs/CONTRACTS.md §5).
///
/// - `success && mode == "full"`: `last_full_at = last_refresh_at = at`,
///   `indexed_count = indexedCount ?? existing`, `last_error = NULL`.
/// - `success && mode == "refresh"`: `last_refresh_at = at`,
///   `indexed_count = indexedCount ?? existing`, `last_error = NULL`.
/// - `!success`: only `last_error = error ?? "error"`; timestamps/counts stay.
/// - `at` missing or <= 0 means "now"; an unknown mode is an error.
pub fn index_mark(
    conn: &Connection,
    source_id: &str,
    mode: &str,
    success: bool,
    indexed_count: Option<i64>,
    at: Option<i64>,
    error: Option<&str>,
) -> ApiResult<()> {
    let source_id = source_id.trim();
    if source_id.is_empty() {
        return Err("Не указан обязательный источник (sourceId)".to_string());
    }
    let mode = mode.trim().to_ascii_lowercase();
    if mode != "full" && mode != "refresh" {
        return Err(format!(
            "Неизвестный режим индексации «{mode}» (ожидается full или refresh)"
        ));
    }
    let at = at.filter(|v| *v > 0).unwrap_or_else(now_ms);
    let existing: Option<(i64, i64, i64, Option<String>)> = conn
        .query_row(
            "SELECT last_full_at, last_refresh_at, indexed_count, last_error
             FROM source_index_state WHERE source_id = ?1",
            params![source_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
        )
        .map(Some)
        .or_else(|e| match e {
            rusqlite::Error::QueryReturnedNoRows => Ok(None),
            other => Err(format!("Не удалось прочитать состояние индексации: {other}")),
        })?;
    let (mut last_full_at, mut last_refresh_at, mut count, mut last_error) = match existing {
        Some((f, r, c, e)) => (f, r, c, e),
        None => (0_i64, 0_i64, 0_i64, None),
    };
    if success {
        let new_count = indexed_count.unwrap_or(count).max(0);
        count = new_count;
        last_error = None;
        if mode == "full" {
            last_full_at = at;
            last_refresh_at = at;
        } else {
            last_refresh_at = at;
        }
    } else {
        let msg = error.map(str::trim).filter(|s| !s.is_empty()).unwrap_or("error");
        last_error = Some(msg.to_string());
    }
    conn.execute(
        "INSERT INTO source_index_state (source_id, last_full_at, last_refresh_at, indexed_count, last_error)
         VALUES (?1, ?2, ?3, ?4, ?5)
         ON CONFLICT(source_id) DO UPDATE SET
             last_full_at = excluded.last_full_at,
             last_refresh_at = excluded.last_refresh_at,
             indexed_count = excluded.indexed_count,
             last_error = excluded.last_error",
        params![source_id, last_full_at, last_refresh_at, count, last_error],
    )
    .map_err(|e| format!("Не удалось сохранить состояние индексации «{source_id}»: {e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fts_tokens_strip_syntax_and_quote_safely() {
        assert_eq!(fts_tokens("Isekai Fantasy!"), vec!["isekai", "fantasy"]);
        assert_eq!(fts_tokens("isekai isekai"), vec!["isekai"]);
        assert_eq!(fts_tokens("\"OR\" NEAR(a b) title:x -y * z^"), vec!["or", "near", "a", "b", "title", "x", "y", "z"]);
        assert!(fts_tokens("!!! *** ___").is_empty());
        assert_eq!(fts_tokens("Приключения"), vec!["приключения"]);
        let q = build_fts_query(&["isekai".into(), "fantasy".into()]);
        assert_eq!(q, "\"isekai\" \"fantasy\"");
        // A quote can never appear in a token, but the builder escapes anyway.
        let q = build_fts_query(&["a\"b".into()]);
        assert_eq!(q, "\"a\"\"b\"");
    }

    #[test]
    fn parse_starred_fts_query_builds_prefix_terms() {
        assert_eq!(
            parse_starred_fts_query("огнестрельн* оруж*"),
            Some("\"огнестрельн\"* \"оруж\"*".to_string())
        );
        // Tokens without `*` stay exact phrases.
        assert_eq!(
            parse_starred_fts_query("исекай оруж*"),
            Some("\"исекай\" \"оруж\"*".to_string())
        );
        // Too short stems are not treated as prefixes; no `*` at all -> None (ordinary search).
        assert_eq!(parse_starred_fts_query("ми*"), None);
        assert_eq!(parse_starred_fts_query("isekai fantasy"), None);
        assert_eq!(parse_starred_fts_query("!!! ***"), None);
    }

    #[test]
    fn catalog_search_matches_stemmed_prefix_plot_words() {
        use crate::model::RawTagDto;

        let mut conn = open_db(":memory:").unwrap();
        let gate = TitleDto {
            key: "S:gate".into(),
            source_id: "S".into(),
            title: "Врата: там бьются наши воины".into(),
            description: Some(
                "Попаданец из Сил самообороны: в этом мире есть огнестрельное оружие и магия."
                    .into(),
            ),
            tags: vec![RawTagDto { key: "isekai".into(), title: "Isekai".into() }],
            ..Default::default()
        };
        let other = TitleDto {
            key: "S:other".into(),
            source_id: "S".into(),
            title: "Школьная романтика".into(),
            description: Some("История о первой любви в старшей школе.".into()),
            ..Default::default()
        };
        index_titles(&mut conn, &[gate, other]).unwrap();

        // Exact tokens do not match the inflected description forms...
        let exact = search_catalog(&conn, "огнестрельным оружием", &FilterDto::default(), 10, 0).unwrap();
        assert_eq!(exact.total, 0);
        // ...but explicitly starred stem terms do («огнестрельн* оруж*»).
        let relaxed = search_catalog(&conn, "огнестрельн* оруж*", &FilterDto::default(), 10, 0).unwrap();
        assert_eq!(relaxed.total, 1);
        assert_eq!(relaxed.items[0].key, "S:gate");
        // A prefix query that matches nothing falls through cleanly.
        let none = search_catalog(&conn, "космическ* звездолет*", &FilterDto::default(), 10, 0).unwrap();
        assert_eq!(none.total, 0);
    }

    #[test]
    fn like_escape_escapes_wildcards() {
        assert_eq!(like_escape("100%_a\\b"), "100\\%\\_a\\\\b");
        assert_eq!(like_escape("isekai"), "isekai");
    }

    #[test]
    fn fts_external_content_stays_consistent_across_upserts() {
        use crate::model::RawTagDto;

        let mut conn = open_db(":memory:").unwrap();
        let mut first = TitleDto {
            key: "S:1".into(),
            title: "Isekai Chef".into(),
            alt_titles: vec!["Повар".into()],
            authors: vec!["Author One".into()],
            tags: vec![RawTagDto { key: "isekai".into(), title: "Isekai".into() }],
            description: Some("old words".into()),
            ..Default::default()
        };
        let second = TitleDto {
            key: "S:2".into(),
            title: "Second Series".into(),
            ..Default::default()
        };
        assert_eq!(index_titles(&mut conn, &[first.clone(), second.clone()]).unwrap(), 2);

        // Update, clear tags and alt titles, then re-upsert several times (default replace mode).
        first.title = "Brand New Title".into();
        first.alt_titles.clear();
        first.tags.clear();
        first.description = Some("fresh words".into());
        index_titles(&mut conn, &[first.clone()]).unwrap();
        index_titles(&mut conn, &[second.clone(), first.clone()]).unwrap();
        // Clear -> add a different canonical tag; old links must be gone.
        first.tags = vec![RawTagDto { key: "fantasy".into(), title: "Fantasy".into() }];
        index_titles(&mut conn, &[first.clone()]).unwrap();

        // FTS5 external-content integrity check (rank=1 compares index vs content table).
        conn.execute("INSERT INTO series_fts(series_fts, rank) VALUES('integrity-check', 1)", [])
            .unwrap();

        let count = |fts: &str| -> i64 {
            conn.query_row(
                "SELECT COUNT(*) FROM series_fts WHERE series_fts MATCH ?1",
                params![fts],
                |row| row.get(0),
            )
            .unwrap()
        };
        assert_eq!(count("\"old\""), 0, "old description token must be gone");
        assert_eq!(count("\"fresh\""), 1);
        assert_eq!(count("\"brand\""), 1);
        assert_eq!(count("\"повар\""), 0, "old alt title must be gone");
        assert_eq!(count("\"second\""), 1);

        // Canonical tag links were replaced, not duplicated.
        let mut stmt = conn.prepare("SELECT tag_id FROM series_tags").unwrap();
        let tag_ids: Vec<String> = stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(tag_ids, vec!["fantasy".to_string()]);
    }

    fn tag_ids_of(conn: &Connection, key: &str) -> Vec<String> {
        let mut stmt = conn
            .prepare(
                "SELECT st.tag_id FROM series_tags st JOIN series s ON s.id = st.series_id
                 WHERE s.key = ?1 ORDER BY st.tag_id",
            )
            .unwrap();
        let rows = stmt.query_map(params![key], |row| row.get::<_, String>(0)).unwrap();
        rows.map(|r| r.unwrap()).collect()
    }

    #[test]
    fn erotica_alias_is_indexed_and_found_in_catalog() {
        use crate::model::RawTagDto;

        let mut conn = open_db(":memory:").unwrap();
        let title = TitleDto {
            key: "SEIMANGA:1".into(),
            source_id: "SEIMANGA".into(),
            title: "Erotica Story".into(),
            tags: vec![RawTagDto { key: "эротика".into(), title: "Эротика".into() }],
            ..Default::default()
        };
        index_titles(&mut conn, &[title]).unwrap();
        assert_eq!(tag_ids_of(&conn, "SEIMANGA:1"), vec!["erotica".to_string()]);

        let filter = FilterDto {
            include_tags: vec!["erotica".into()],
            ..Default::default()
        };
        let outcome = search_catalog(&conn, "", &filter, 10, 0).unwrap();
        assert_eq!(outcome.total, 1);
        assert_eq!(outcome.items.len(), 1);
        assert_eq!(outcome.items[0].key, "SEIMANGA:1");

        // Filtering by the Russian alias or by "Smut" resolves to the same canonical id.
        for alias in ["Эротика", "Erotica", "Smut"] {
            let f = FilterDto {
                include_tags: vec![alias.into()],
                ..Default::default()
            };
            assert_eq!(search_catalog(&conn, "", &f, 10, 0).unwrap().total, 1, "alias {alias}");
        }
        // A title with only "Этти" must not match the erotica filter.
        let ecchi_only = TitleDto {
            key: "SEIMANGA:2".into(),
            source_id: "SEIMANGA".into(),
            title: "Ecchi Story".into(),
            tags: vec![RawTagDto { key: "этти".into(), title: "Этти".into() }],
            ..Default::default()
        };
        index_titles(&mut conn, &[ecchi_only]).unwrap();
        assert_eq!(search_catalog(&conn, "", &filter, 10, 0).unwrap().total, 1);
    }

    #[test]
    fn tag_dictionary_sync_rebuilds_stale_series_tags_on_open() {
        use crate::model::RawTagDto;

        let dir = std::env::temp_dir().join(format!("mangalume_store_sync_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("catalog.db").to_string_lossy().to_string();

        let created_links;
        {
            let mut conn = open_db(&db_path).unwrap();
            let titles = vec![
                TitleDto {
                    key: "S:erotica".into(),
                    source_id: "S".into(),
                    title: "Erotica".into(),
                    tags: vec![RawTagDto { key: "эротика".into(), title: "Эротика".into() }],
                    ..Default::default()
                },
                TitleDto {
                    key: "S:postapo".into(),
                    source_id: "S".into(),
                    title: "Post Apocalypse".into(),
                    tags: vec![RawTagDto { key: "постапокалиптика".into(), title: "Постапокалиптика".into() }],
                    ..Default::default()
                },
            ];
            index_titles(&mut conn, &titles).unwrap();
            created_links = (
                tag_ids_of(&conn, "S:erotica"),
                tag_ids_of(&conn, "S:postapo"),
            );
        }
        assert_eq!(created_links.0, vec!["erotica".to_string()]);
        assert_eq!(created_links.1, vec!["post-apocalyptic".to_string()]);

        // Simulate a catalog indexed by an older dictionary: erase the canonical links and
        // forget the stored dictionary fingerprint (the old schema had no meta table at all).
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute("DELETE FROM series_tags", []).unwrap();
            conn.execute("DELETE FROM meta", []).unwrap();
        }
        {
            // Opening the database must rebuild series_tags from the stored raw tags.
            let conn = open_db(&db_path).unwrap();
            assert_eq!(tag_ids_of(&conn, "S:erotica"), vec!["erotica".to_string()]);
            assert_eq!(tag_ids_of(&conn, "S:postapo"), vec!["post-apocalyptic".to_string()]);
            let stored: String = conn
                .query_row(
                    "SELECT value FROM meta WHERE key = ?1",
                    params![TAG_DICT_META_KEY],
                    |row| row.get(0),
                )
                .unwrap();
            assert_eq!(stored, crate::tags::dictionary_fingerprint());
            // The catalog is searchable under the new dictionary right away.
            let filter = FilterDto {
                include_tags: vec!["Эротика".into()],
                ..Default::default()
            };
            assert_eq!(search_catalog(&conn, "", &filter, 10, 0).unwrap().total, 1);
        }
        // A second open with an unchanged dictionary is a no-op and keeps links intact.
        {
            let conn = open_db(&db_path).unwrap();
            assert_eq!(tag_ids_of(&conn, "S:erotica"), vec!["erotica".to_string()]);
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn catalog_search_filtered_excludes_adults_before_limit_and_total() {
        let mut conn = open_db(":memory:").unwrap();
        let mk = |key: &str, title: &str, rating: Option<&str>, ctype: Option<&str>| TitleDto {
            key: key.into(),
            source_id: "S".into(),
            title: title.into(),
            rating: 5.0,
            content_rating: rating.map(str::to_string),
            content_type: ctype.map(str::to_string),
            tags: vec![crate::model::RawTagDto { key: "эротика".into(), title: "Эротика".into() }],
            ..Default::default()
        };
        let titles = vec![
            mk("S:adult", "Adult Erotica", Some("ADULT"), Some("MANGA")),
            mk("S:hentai", "Hentai Erotica", Some("SAFE"), Some("HENTAI")),
            mk("S:doujin", "Doujin Erotica", Some("SUGGESTIVE"), Some("DOUJINSHI")),
            mk("S:ok", "Suggestive Erotica", Some("SUGGESTIVE"), Some("MANGA")),
        ];
        index_titles(&mut conn, &titles).unwrap();
        let filter = FilterDto {
            include_tags: vec!["erotica".into()],
            ..Default::default()
        };
        // No gate (None / Some(true)) keeps all four.
        assert_eq!(search_catalog_filtered(&conn, "", &filter, 10, 0, None).unwrap().total, 4);
        assert_eq!(search_catalog_filtered(&conn, "", &filter, 10, 0, Some(true)).unwrap().total, 4);
        // Gate on: only the non-adult title remains, and total/limit are computed after the gate.
        let gated = search_catalog_filtered(&conn, "", &filter, 1, 0, Some(false)).unwrap();
        assert_eq!(gated.total, 1);
        assert_eq!(gated.items.len(), 1);
        assert_eq!(gated.items[0].key, "S:ok");
        // Query path (FTS) applies the same gate.
        let fts = search_catalog_filtered(&conn, "Erotica", &filter, 10, 0, Some(false)).unwrap();
        assert_eq!(fts.total, 1);
        assert_eq!(fts.items[0].key, "S:ok");
    }

    #[test]
    fn migration_5_upgrades_database_created_from_migrations_1_to_4() {
        // Build a genuine v4 database: only MIGRATIONS[..4] are applied.
        let mut conn = Connection::open_in_memory().unwrap();
        conn.execute_batch("PRAGMA foreign_keys = ON;").unwrap();
        assert_eq!(MIGRATIONS.len(), 5, "migration 5 must be appended");
        for (i, migration) in MIGRATIONS.iter().take(4).enumerate() {
            conn.execute_batch(migration).unwrap();
            conn.pragma_update(None, "user_version", (i + 1) as i64).unwrap();
        }
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
        assert_eq!(version, 4);
        let has_table = |conn: &Connection, name: &str| -> bool {
            conn.query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1)",
                params![name],
                |row| row.get::<_, i64>(0),
            )
            .unwrap()
            != 0
        };
        assert!(!has_table(&conn, "categories"));
        assert!(!has_table(&conn, "title_categories"));

        // Existing v4 data must survive the upgrade.
        let title = TitleDto {
            key: "S:old".into(),
            source_id: "S".into(),
            title: "Old".into(),
            ..Default::default()
        };
        library_add(&conn, &title).unwrap();
        conn.execute(
            "INSERT INTO saved_searches (id, name, query, filter_json, created_at, updated_at)
             VALUES ('s1', 'Saved', '', '{}', 1, 1)",
            [],
        )
        .unwrap();

        run_migrations(&mut conn).unwrap();
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
        assert_eq!(version, 5);
        assert!(has_table(&conn, "categories"));
        assert!(has_table(&conn, "title_categories"));
        let index_exists: i64 = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_title_categories_category')",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(index_exists, 1);
        assert_eq!(library_list(&conn).unwrap().len(), 1);
        assert_eq!(library_list(&conn).unwrap()[0].key, "S:old");
        assert_eq!(saved_list(&conn).unwrap().len(), 1);

        // Running migrations again is a no-op (idempotent).
        run_migrations(&mut conn).unwrap();
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
        assert_eq!(version, 5);

        // The new tables work on the upgraded connection, including FK cascade.
        let cat = category_upsert(&mut conn, None, "Читаю", None).unwrap();
        let assigned = category_assign(&mut conn, "S:old", &[cat.id.clone()]).unwrap();
        assert_eq!(assigned.category_ids, vec![cat.id.clone()]);
        let listing = category_list(&conn).unwrap();
        assert_eq!(listing.categories.len(), 1);
        assert_eq!(
            listing.assignments.get("S:old"),
            Some(&vec![cat.id.clone()])
        );
        // Deleting the category directly (FK ON DELETE CASCADE) removes its links.
        conn.execute("DELETE FROM categories WHERE id = ?1", params![cat.id])
            .unwrap();
        assert!(category_list(&conn).unwrap().assignments.is_empty());
    }
}
