//! v0.2.0 features: per-chapter read marks, library chapter snapshots and the
//! update inbox, title alternatives/migration, taste-graph recommendations,
//! JSON backup/restore and library statistics.
//!
//! All functions take a `Connection`/`&mut Connection` belonging to the
//! `api::Core` state mutex; nothing here touches files outside SQLite.

use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::filter::{item_canonical_tags, normalize_filter_for_storage};
use crate::model::{null_default, ChapterDto, SavedSearchDto, TitleDto};
use crate::store::{
    category_list, category_name_key, clean_category_name, clean_title_json, history_list,
    library_list, now_ms, parse_title_json, saved_list, CategoryDto, CATEGORY_MAX_COUNT,
};
use crate::tags::normalize_tag;
use crate::ApiResult;

// ---------------------------------------------------------------------------
// DTOs
// ---------------------------------------------------------------------------

/// Entry of `read.list` and the `read` section of a backup.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ReadMarkDto {
    #[serde(default, deserialize_with = "null_default")]
    pub title_key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub chapter_key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub read_at: i64,
}

/// `updates.sync` result.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdatesSyncOutcome {
    pub is_baseline: bool,
    pub new_chapters: Vec<ChapterDto>,
    pub total: usize,
}

/// Entry of `updates.list`.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdatesInboxItemDto {
    pub title: TitleDto,
    pub new_chapters: Vec<ChapterDto>,
    pub checked_at: i64,
}

/// `catalog.similar` result.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SimilarOutcome {
    pub items: Vec<TitleDto>,
    pub reason_tags: Vec<String>,
}

/// Entry of the `history` section of a backup (same shape as `history.list`).
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct BackupHistoryItem {
    #[serde(default, deserialize_with = "null_default")]
    pub title: TitleDto,
    #[serde(default, deserialize_with = "null_default")]
    pub chapter: ChapterDto,
    #[serde(default, deserialize_with = "null_default")]
    pub page: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub total_pages: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub finished: bool,
    #[serde(default, deserialize_with = "null_default")]
    pub read_at: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub updated_at: i64,
}

/// Compact backup payload embedded as a string in `backup.export.data` and
/// accepted by `backup.import.data`.
///
/// v0.8.0 adds the optional `categories` (library shelves) and
/// `categoryAssignments` (`{ "<titleKey>": ["<categoryId>", ...] }`) fields.
/// They are `#[serde(default)]`, so `schema: 1` backups produced before v0.8.0
/// (without these keys) still import and simply restore an empty shelf set.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct BackupPayload {
    #[serde(default, deserialize_with = "null_default")]
    schema: i64,
    #[serde(default, deserialize_with = "null_default")]
    exported_at: i64,
    #[serde(default, deserialize_with = "null_default")]
    library: Vec<TitleDto>,
    #[serde(default, deserialize_with = "null_default")]
    history: Vec<BackupHistoryItem>,
    #[serde(default, deserialize_with = "null_default")]
    saved: Vec<SavedSearchDto>,
    #[serde(default, deserialize_with = "null_default")]
    read: Vec<ReadMarkDto>,
    #[serde(default, deserialize_with = "null_default")]
    categories: Vec<CategoryDto>,
    #[serde(default, deserialize_with = "null_default")]
    category_assignments: BTreeMap<String, Vec<String>>,
}

impl Default for BackupPayload {
    fn default() -> Self {
        Self {
            schema: 1,
            exported_at: 0,
            library: Vec::new(),
            history: Vec::new(),
            saved: Vec::new(),
            read: Vec::new(),
            categories: Vec::new(),
            category_assignments: BTreeMap::new(),
        }
    }
}

/// `backup.import` result.
#[derive(Debug, Clone, Serialize)]
pub struct BackupImportOutcome {
    pub library: usize,
    pub history: usize,
    pub saved: usize,
    pub read: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct StatsTopTag {
    pub id: String,
    pub count: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StatsTopSource {
    pub source_id: String,
    pub count: i64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StatsOverview {
    pub library_count: i64,
    pub history_count: i64,
    pub chapters_read: i64,
    pub finished_chapters: i64,
    pub saved_searches: i64,
    pub top_tags: Vec<StatsTopTag>,
    pub top_sources: Vec<StatsTopSource>,
}

// ---------------------------------------------------------------------------
// 1. Reading state
// ---------------------------------------------------------------------------

/// Upsert (`read=true`) or delete (`read=false`) one chapter read mark.
/// A missing or non-positive `read_at` falls back to the current time.
pub fn read_set(
    conn: &Connection,
    title_key: &str,
    chapter_key: &str,
    read: bool,
    read_at: Option<i64>,
) -> ApiResult<()> {
    if read {
        let ts = read_at.filter(|v| *v > 0).unwrap_or_else(now_ms);
        conn.execute(
            "INSERT INTO chapter_read (title_key, chapter_key, read_at)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(title_key, chapter_key) DO UPDATE SET
                 read_at = excluded.read_at",
            params![title_key, chapter_key, ts],
        )
        .map_err(|e| format!("Не удалось сохранить отметку о прочтении: {e}"))?;
    } else {
        conn.execute(
            "DELETE FROM chapter_read WHERE title_key = ?1 AND chapter_key = ?2",
            params![title_key, chapter_key],
        )
        .map_err(|e| format!("Не удалось удалить отметку о прочтении: {e}"))?;
    }
    Ok(())
}

fn read_mark_from_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<ReadMarkDto> {
    Ok(ReadMarkDto {
        title_key: row.get(0)?,
        chapter_key: row.get(1)?,
        read_at: row.get(2)?,
    })
}

/// All read marks, ordered by `titleKey`, `chapterKey`. `None`/blank
/// `title_key` returns every row.
pub fn read_list(conn: &Connection, title_key: Option<&str>) -> ApiResult<Vec<ReadMarkDto>> {
    let filter = title_key.filter(|key| !key.trim().is_empty());
    let mut out = Vec::new();
    if let Some(key) = filter {
        let mut stmt = conn
            .prepare(
                "SELECT title_key, chapter_key, read_at
                 FROM chapter_read
                 WHERE title_key = ?1
                 ORDER BY title_key ASC, chapter_key ASC",
            )
            .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
        let rows = stmt
            .query_map(params![key], read_mark_from_row)
            .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
        for row in rows {
            out.push(row.map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?);
        }
    } else {
        let mut stmt = conn
            .prepare(
                "SELECT title_key, chapter_key, read_at
                 FROM chapter_read
                 ORDER BY title_key ASC, chapter_key ASC",
            )
            .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
        let rows = stmt
            .query_map([], read_mark_from_row)
            .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
        for row in rows {
            out.push(row.map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?);
        }
    }
    Ok(out)
}

/// Apply the same read state to a list of chapters of one title.
pub fn read_mark_all(
    conn: &mut Connection,
    title_key: &str,
    chapter_keys: &[String],
    read: bool,
    read_at: Option<i64>,
) -> ApiResult<()> {
    if chapter_keys.is_empty() {
        return Ok(());
    }
    let ts = read_at.filter(|v| *v > 0).unwrap_or_else(now_ms);
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию отметок о прочтении: {e}"))?;
    {
        let mut upsert = tx
            .prepare(
                "INSERT INTO chapter_read (title_key, chapter_key, read_at)
                 VALUES (?1, ?2, ?3)
                 ON CONFLICT(title_key, chapter_key) DO UPDATE SET
                     read_at = excluded.read_at",
            )
            .map_err(|e| format!("Не удалось подготовить отметку о прочтении: {e}"))?;
        let mut delete = tx
            .prepare("DELETE FROM chapter_read WHERE title_key = ?1 AND chapter_key = ?2")
            .map_err(|e| format!("Не удалось подготовить удаление отметки: {e}"))?;
        for key in chapter_keys {
            if read {
                upsert
                    .execute(params![title_key, key, ts])
                    .map_err(|e| format!("Не удалось сохранить отметку о прочтении: {e}"))?;
            } else {
                delete
                    .execute(params![title_key, key])
                    .map_err(|e| format!("Не удалось удалить отметку о прочтении: {e}"))?;
            }
        }
    }
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать отметки о прочтении: {e}"))?;
    Ok(())
}

// ---------------------------------------------------------------------------
// 2. Library chapter snapshots / update inbox
// ---------------------------------------------------------------------------

fn chapter_to_json(chapter: &ChapterDto) -> ApiResult<String> {
    serde_json::to_string(chapter).map_err(|e| format!("Ошибка сериализации ChapterDto: {e}"))
}

fn parse_chapter_json(json: &str, context: &str) -> ApiResult<ChapterDto> {
    serde_json::from_str(json).map_err(|e| format!("Повреждённые данные ChapterDto ({context}): {e}"))
}

/// Sync the chapter snapshot of `title` and return chapters whose keys were
/// not present in the previous snapshot. The first sync (or `baseline=true`)
/// replaces the snapshot and clears the title's inbox.
pub fn updates_sync(
    conn: &mut Connection,
    title: &TitleDto,
    chapters: &[ChapterDto],
    baseline: bool,
) -> ApiResult<UpdatesSyncOutcome> {
    let now = now_ms();
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию обновлений: {e}"))?;

    let existing_count: i64 = tx
        .query_row(
            "SELECT COUNT(*) FROM title_chapters WHERE title_key = ?1",
            params![title.key],
            |row| row.get(0),
        )
        .map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?;
    let is_baseline = baseline || existing_count == 0;
    // A failed or empty parser response must never wipe the stored snapshot: otherwise every old chapter would be
    // reported as new on the next successful sync (and the inbox would be flooded).
    if !is_baseline && chapters.is_empty() {
        return Ok(UpdatesSyncOutcome {
            is_baseline: false,
            new_chapters: Vec::new(),
            total: 0,
        });
    }
    let mut new_chapters: Vec<ChapterDto> = Vec::new();

    if is_baseline {
        tx.execute(
            "DELETE FROM title_chapters WHERE title_key = ?1",
            params![title.key],
        )
        .map_err(|e| format!("Не удалось очистить снимок глав: {e}"))?;
        tx.execute(
            "DELETE FROM update_inbox WHERE title_key = ?1",
            params![title.key],
        )
        .map_err(|e| format!("Не удалось очистить входящие обновления: {e}"))?;
    } else {
        let mut previous: HashSet<String> = HashSet::new();
        {
            let mut stmt = tx
                .prepare("SELECT chapter_key FROM title_chapters WHERE title_key = ?1")
                .map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?;
            let rows = stmt
                .query_map(params![title.key], |row| row.get::<_, String>(0))
                .map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?;
            for row in rows {
                previous.insert(row.map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?);
            }
        }
        let mut seen: HashSet<String> = HashSet::new();
        for chapter in chapters {
            if !previous.contains(&chapter.key) && seen.insert(chapter.key.clone()) {
                new_chapters.push(chapter.clone());
            }
        }
        tx.execute(
            "DELETE FROM title_chapters WHERE title_key = ?1",
            params![title.key],
        )
        .map_err(|e| format!("Не удалось заменить снимок глав: {e}"))?;
    }

    {
        let mut insert = tx
            .prepare(
                "INSERT INTO title_chapters
                     (title_key, chapter_key, title_json, upload_date, number, snapshot_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)
                 ON CONFLICT(title_key, chapter_key) DO UPDATE SET
                     title_json = excluded.title_json,
                     upload_date = excluded.upload_date,
                     number = excluded.number,
                     snapshot_at = excluded.snapshot_at",
            )
            .map_err(|e| format!("Не удалось подготовить сохранение снимка глав: {e}"))?;
        for chapter in chapters {
            let json = chapter_to_json(chapter)?;
            insert
                .execute(params![
                    title.key,
                    chapter.key,
                    json,
                    chapter.upload_date,
                    chapter.number,
                    now
                ])
                .map_err(|e| format!("Не удалось сохранить снимок глав: {e}"))?;
        }
    }

    if !is_baseline {
        let mut insert = tx
            .prepare(
                "INSERT INTO update_inbox (title_key, chapter_key, chapter_json, detected_at)
                 VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT(title_key, chapter_key) DO UPDATE SET
                     chapter_json = excluded.chapter_json",
            )
            .map_err(|e| format!("Не удалось подготовить обновление: {e}"))?;
        for chapter in &new_chapters {
            let json = chapter_to_json(chapter)?;
            insert
                .execute(params![title.key, chapter.key, json, now])
                .map_err(|e| format!("Не удалось сохранить обновление: {e}"))?;
        }
    }

    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать обновления: {e}"))?;
    Ok(UpdatesSyncOutcome {
        is_baseline,
        new_chapters,
        total: chapters.len(),
    })
}

/// Titles currently in the library that have inbox rows. Also prunes inbox and
/// snapshot rows of titles that are no longer in the library.
pub fn updates_list(conn: &Connection) -> ApiResult<Vec<UpdatesInboxItemDto>> {
    conn.execute(
        "DELETE FROM update_inbox WHERE title_key NOT IN (SELECT key FROM library)",
        [],
    )
    .map_err(|e| format!("Не удалось очистить входящие обновления: {e}"))?;
    conn.execute(
        "DELETE FROM title_chapters WHERE title_key NOT IN (SELECT key FROM library)",
        [],
    )
    .map_err(|e| format!("Не удалось очистить снимки глав: {e}"))?;

    let mut titles: Vec<(String, String, i64)> = Vec::new();
    {
        let mut stmt = conn
            .prepare(
                "SELECT ui.title_key, l.title_json,
                        COALESCE(
                            (SELECT MAX(tc.snapshot_at) FROM title_chapters tc
                             WHERE tc.title_key = ui.title_key),
                            0
                        ) AS checked_at
                 FROM update_inbox ui
                 JOIN library l ON l.key = ui.title_key
                 GROUP BY ui.title_key, l.title_json
                 ORDER BY checked_at DESC, ui.title_key ASC",
            )
            .map_err(|e| format!("Не удалось прочитать обновления: {e}"))?;
        let rows = stmt
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, i64>(2)?,
                ))
            })
            .map_err(|e| format!("Не удалось прочитать обновления: {e}"))?;
        for row in rows {
            titles.push(row.map_err(|e| format!("Не удалось прочитать обновления: {e}"))?);
        }
    }

    let mut out = Vec::new();
    for (title_key, title_json, checked_at) in titles {
        let title = parse_title_json(&title_json, "library")?;
        let mut new_chapters = Vec::new();
        {
            let mut stmt = conn
                .prepare(
                    "SELECT ui.chapter_json
                     FROM update_inbox ui
                     LEFT JOIN title_chapters tc
                       ON tc.title_key = ui.title_key AND tc.chapter_key = ui.chapter_key
                     WHERE ui.title_key = ?1
                     ORDER BY CASE WHEN tc.rowid IS NULL THEN 1 ELSE 0 END ASC,
                              tc.rowid ASC,
                              ui.rowid ASC",
                )
                .map_err(|e| format!("Не удалось прочитать обновления: {e}"))?;
            let rows = stmt
                .query_map(params![title_key], |row| row.get::<_, String>(0))
                .map_err(|e| format!("Не удалось прочитать обновления: {e}"))?;
            for row in rows {
                let json = row.map_err(|e| format!("Не удалось прочитать обновления: {e}"))?;
                new_chapters.push(parse_chapter_json(&json, "update_inbox")?);
            }
        }
        out.push(UpdatesInboxItemDto {
            title,
            new_chapters,
            checked_at,
        });
    }
    Ok(out)
}

/// Acknowledge inbox rows of a title: all rows when `chapter_keys` is `None`,
/// otherwise only the listed chapter keys.
pub fn updates_ack(
    conn: &mut Connection,
    title_key: &str,
    chapter_keys: Option<&[String]>,
) -> ApiResult<()> {
    match chapter_keys {
        None => {
            conn.execute(
                "DELETE FROM update_inbox WHERE title_key = ?1",
                params![title_key],
            )
            .map_err(|e| format!("Не удалось подтвердить обновления: {e}"))?;
        }
        Some(keys) => {
            if keys.is_empty() {
                return Ok(());
            }
            let tx = conn
                .transaction()
                .map_err(|e| format!("Не удалось начать транзакцию подтверждения: {e}"))?;
            {
                let mut stmt = tx
                    .prepare("DELETE FROM update_inbox WHERE title_key = ?1 AND chapter_key = ?2")
                    .map_err(|e| format!("Не удалось подтвердить обновления: {e}"))?;
                for key in keys {
                    stmt.execute(params![title_key, key])
                        .map_err(|e| format!("Не удалось подтвердить обновления: {e}"))?;
                }
            }
            tx.commit()
                .map_err(|e| format!("Не удалось зафиксировать подтверждение: {e}"))?;
        }
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// 3. Alternatives & migration
// ---------------------------------------------------------------------------

fn load_series(conn: &Connection) -> ApiResult<Vec<TitleDto>> {
    let mut stmt = conn
        .prepare("SELECT title_json FROM series ORDER BY id ASC")
        .map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
    let rows = stmt
        .query_map([], |row| row.get::<_, String>(0))
        .map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
    let mut out = Vec::new();
    for row in rows {
        let json = row.map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
        out.push(parse_title_json(&json, "catalog")?);
    }
    Ok(out)
}

fn normalized_title(raw: &str) -> String {
    normalize_tag(raw)
}

fn title_tokens(raw: &str) -> HashSet<String> {
    let mut tokens = HashSet::new();
    let mut current = String::new();
    for ch in raw.chars() {
        for lower in ch.to_lowercase() {
            let c = if lower == 'ё' { 'е' } else { lower };
            if c.is_alphanumeric() {
                current.push(c);
            } else if !current.is_empty() {
                tokens.insert(std::mem::take(&mut current));
            }
        }
    }
    if !current.is_empty() {
        tokens.insert(current);
    }
    tokens
}

fn token_jaccard(a: &HashSet<String>, b: &HashSet<String>) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let intersection = a.intersection(b).count() as f64;
    let union = (a.len() + b.len()) as f64 - intersection;
    if union <= 0.0 {
        0.0
    } else {
        intersection / union
    }
}

fn normalized_authors(title: &TitleDto) -> HashSet<String> {
    title
        .authors
        .iter()
        .map(|author| normalize_tag(author))
        .filter(|author| !author.is_empty())
        .collect()
}

fn primary_author(title: &TitleDto) -> Option<String> {
    title
        .authors
        .iter()
        .map(|author| normalize_tag(author))
        .find(|author| !author.is_empty())
}

struct AlternativeCandidate {
    title: TitleDto,
    tier: u8,
    token_score: f64,
}

/// Indexed titles from other keys that represent the same work as `title_key`.
/// Ranking: normalized title equality, then shared alt title, then same author
/// with title-token Jaccard >= 0.6 (higher score first); ties by rating desc.
pub fn catalog_alternatives(
    conn: &Connection,
    title_key: &str,
    limit: i64,
) -> ApiResult<Vec<TitleDto>> {
    let all = load_series(conn)?;
    let seed = match all.iter().find(|title| title.key == title_key) {
        Some(seed) => seed.clone(),
        None => return Ok(Vec::new()),
    };
    let seed_title_norm = normalized_title(&seed.title);
    let seed_alt_norms: HashSet<String> = seed
        .alt_titles
        .iter()
        .map(|alt| normalized_title(alt))
        .filter(|alt| !alt.is_empty())
        .collect();
    let seed_authors = normalized_authors(&seed);
    let seed_tokens = title_tokens(&seed.title);

    let mut candidates: Vec<AlternativeCandidate> = Vec::new();
    for title in &all {
        if title.key == seed.key {
            continue;
        }
        let candidate_title_norm = normalized_title(&title.title);
        let exact_title =
            !seed_title_norm.is_empty() && candidate_title_norm == seed_title_norm;
        let alt_match = !seed_alt_norms.is_empty()
            && title.alt_titles.iter().any(|alt| {
                let norm = normalized_title(alt);
                !norm.is_empty() && seed_alt_norms.contains(&norm)
            });
        let token_score = token_jaccard(&seed_tokens, &title_tokens(&title.title));
        let shared_author = if seed_authors.is_empty() {
            false
        } else {
            let candidate_authors = normalized_authors(title);
            seed_authors
                .iter()
                .any(|author| candidate_authors.contains(author))
        };
        let author_token = shared_author && token_score >= 0.6;
        if !(exact_title || alt_match || author_token) {
            continue;
        }
        let tier = if exact_title {
            0
        } else if alt_match {
            1
        } else {
            2
        };
        candidates.push(AlternativeCandidate {
            title: title.clone(),
            tier,
            token_score: if author_token { token_score } else { 0.0 },
        });
    }

    candidates.sort_by(|a, b| {
        a.tier
            .cmp(&b.tier)
            .then_with(|| {
                b.token_score
                    .partial_cmp(&a.token_score)
                    .unwrap_or(Ordering::Equal)
            })
            .then_with(|| {
                b.title
                    .rating
                    .partial_cmp(&a.title.rating)
                    .unwrap_or(Ordering::Equal)
            })
            .then_with(|| {
                a.title
                    .title
                    .to_lowercase()
                    .cmp(&b.title.title.to_lowercase())
            })
            .then_with(|| a.title.key.cmp(&b.title.key))
    });

    let limit = limit.clamp(0, 100) as usize;
    candidates.truncate(limit);
    Ok(candidates.into_iter().map(|c| c.title).collect())
}

/// Move a library entry and its history row from `from_key` to `to_title`.
/// Returns `true` when a history row was moved. Downloads/files are never
/// touched.
#[allow(clippy::too_many_arguments)]
pub fn library_migrate(
    conn: &mut Connection,
    from_key: &str,
    to_title: &TitleDto,
    chapter: Option<&ChapterDto>,
    page: Option<i64>,
    total_pages: Option<i64>,
    finished: Option<bool>,
) -> ApiResult<bool> {
    let now = now_ms();
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию переноса: {e}"))?;

    let existing: Option<(String, i64, i64, i64, i64, i64)> = tx
        .query_row(
            "SELECT chapter_json, page, total_pages, finished, read_at, updated_at
             FROM history WHERE title_key = ?1",
            params![from_key],
            |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, i64>(1)?,
                    row.get::<_, i64>(2)?,
                    row.get::<_, i64>(3)?,
                    row.get::<_, i64>(4)?,
                    row.get::<_, i64>(5)?,
                ))
            },
        )
        .optional()
        .map_err(|e| format!("Не удалось прочитать историю для переноса: {e}"))?;

    let title_json = clean_title_json(to_title)?;
    tx.execute(
        "INSERT INTO library (key, title_json, added_at, updated_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(key) DO UPDATE SET
             title_json = excluded.title_json,
             updated_at = excluded.updated_at",
        params![to_title.key, &title_json, now, now],
    )
    .map_err(|e| format!("Не удалось добавить тайтл в библиотеку: {e}"))?;

    let mut moved_history = false;
    if let Some((old_chapter_json, old_page, old_total, old_finished, old_read_at, old_updated_at)) = existing {
        let old_chapter = parse_chapter_json(&old_chapter_json, "history")?;
        let new_chapter = match chapter {
            Some(provided) => provided.clone(),
            None => {
                let mut mapped = old_chapter;
                mapped.source_id = to_title.source_id.clone();
                mapped.key = format!("{}:{}", to_title.source_id, mapped.id);
                mapped
            }
        };
        let new_page = page.unwrap_or(old_page).max(0);
        let new_total = total_pages.unwrap_or(old_total).max(0);
        let new_finished = finished.unwrap_or(old_finished != 0);
        let chapter_json = chapter_to_json(&new_chapter)?;
        // Preserve the original reading timestamps instead of resetting them to "now".
        let keep_read_at = if old_read_at > 0 { old_read_at } else { now };
        let keep_updated_at = old_updated_at.max(now);
        tx.execute(
            "INSERT INTO history
                 (title_key, title_json, chapter_json, page, total_pages, finished, read_at, updated_at)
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
                to_title.key,
                &title_json,
                chapter_json,
                new_page,
                new_total,
                if new_finished { 1_i64 } else { 0_i64 },
                keep_read_at,
                keep_updated_at
            ],
        )
        .map_err(|e| format!("Не удалось перенести историю: {e}"))?;
        if from_key != to_title.key {
            tx.execute("DELETE FROM history WHERE title_key = ?1", params![from_key])
                .map_err(|e| format!("Не удалось удалить старую историю: {e}"))?;
        }
        moved_history = true;
    }

    if from_key != to_title.key {
        // Move read marks, the chapter snapshot and the update inbox to the new source key, remapping each
        // chapter key from `oldSource:rest` to `newSource:rest`. Without this the migrated title loses all
        // read marks and notification state.
        let remap = |old_chapter_key: &str| -> String {
            match old_chapter_key.split_once(':') {
                Some((_, rest)) if !rest.is_empty() => format!("{}:{}", to_title.source_id, rest),
                _ => format!("{}:{}", to_title.source_id, old_chapter_key),
            }
        };

        let read_rows: Vec<(String, i64)> = {
            let mut stmt = tx
                .prepare("SELECT chapter_key, read_at FROM chapter_read WHERE title_key = ?1")
                .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
            let mapped = stmt
                .query_map(params![from_key], |row| Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?)))
                .map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?;
            let mut rows = Vec::new();
            for row in mapped {
                rows.push(row.map_err(|e| format!("Не удалось прочитать отметки о прочтении: {e}"))?);
            }
            rows
        };
        for (old_key, read_at) in &read_rows {
            tx.execute(
                "INSERT OR REPLACE INTO chapter_read (title_key, chapter_key, read_at) VALUES (?1, ?2, ?3)",
                params![to_title.key, remap(old_key), read_at],
            )
            .map_err(|e| format!("Не удалось перенести отметки о прочтении: {e}"))?;
        }
        tx.execute("DELETE FROM chapter_read WHERE title_key = ?1", params![from_key])
            .map_err(|e| format!("Не удалось удалить старые отметки о прочтении: {e}"))?;

        let snapshot_rows: Vec<(String, String, i64, f64, i64)> = {
            let mut stmt = tx
                .prepare(
                    "SELECT chapter_key, title_json, upload_date, number, snapshot_at
                     FROM title_chapters WHERE title_key = ?1",
                )
                .map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?;
            let mapped = stmt
                .query_map(params![from_key], |row| {
                    Ok((
                        row.get::<_, String>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, i64>(2)?,
                        row.get::<_, f64>(3)?,
                        row.get::<_, i64>(4)?,
                    ))
                })
                .map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?;
            let mut rows = Vec::new();
            for row in mapped {
                rows.push(row.map_err(|e| format!("Не удалось прочитать снимок глав: {e}"))?);
            }
            rows
        };
        for (old_key, old_json, upload_date, number, snapshot_at) in &snapshot_rows {
            let new_key = remap(old_key);
            let new_json = match parse_chapter_json(old_json, "title_chapters") {
                Ok(mut dto) => {
                    dto.source_id = to_title.source_id.clone();
                    dto.key = new_key.clone();
                    chapter_to_json(&dto).unwrap_or_else(|_| old_json.clone())
                }
                Err(_) => old_json.clone(),
            };
            tx.execute(
                "INSERT OR REPLACE INTO title_chapters
                     (title_key, chapter_key, title_json, upload_date, number, snapshot_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![to_title.key, new_key, new_json, upload_date, number, snapshot_at],
            )
            .map_err(|e| format!("Не удалось перенести снимок глав: {e}"))?;
        }
        tx.execute("DELETE FROM title_chapters WHERE title_key = ?1", params![from_key])
            .map_err(|e| format!("Не удалось удалить старый снимок глав: {e}"))?;

        let inbox_rows: Vec<(String, String, i64)> = {
            let mut stmt = tx
                .prepare("SELECT chapter_key, chapter_json, detected_at FROM update_inbox WHERE title_key = ?1")
                .map_err(|e| format!("Не удалось прочитать входящие обновления: {e}"))?;
            let mapped = stmt
                .query_map(params![from_key], |row| {
                    Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?, row.get::<_, i64>(2)?))
                })
                .map_err(|e| format!("Не удалось прочитать входящие обновления: {e}"))?;
            let mut rows = Vec::new();
            for row in mapped {
                rows.push(row.map_err(|e| format!("Не удалось прочитать входящие обновления: {e}"))?);
            }
            rows
        };
        for (old_key, old_json, detected_at) in &inbox_rows {
            let new_key = remap(old_key);
            let new_json = match parse_chapter_json(old_json, "update_inbox") {
                Ok(mut dto) => {
                    dto.source_id = to_title.source_id.clone();
                    dto.key = new_key.clone();
                    chapter_to_json(&dto).unwrap_or_else(|_| old_json.clone())
                }
                Err(_) => old_json.clone(),
            };
            tx.execute(
                "INSERT OR REPLACE INTO update_inbox (title_key, chapter_key, chapter_json, detected_at)
                 VALUES (?1, ?2, ?3, ?4)",
                params![to_title.key, new_key, new_json, detected_at],
            )
            .map_err(|e| format!("Не удалось перенести входящие обновления: {e}"))?;
        }
        tx.execute("DELETE FROM update_inbox WHERE title_key = ?1", params![from_key])
            .map_err(|e| format!("Не удалось удалить старые входящие обновления: {e}"))?;

        // Move shelf links to the new key; links already present on the target
        // key are kept, so the result is the union of both sets.
        tx.execute(
            "INSERT OR IGNORE INTO title_categories (title_key, category_id)
             SELECT ?1, category_id FROM title_categories WHERE title_key = ?2",
            params![to_title.key, from_key],
        )
        .map_err(|e| format!("Не удалось перенести полки тайтла: {e}"))?;
        tx.execute("DELETE FROM title_categories WHERE title_key = ?1", params![from_key])
            .map_err(|e| format!("Не удалось удалить старые полки тайтла: {e}"))?;

        tx.execute("DELETE FROM library WHERE key = ?1", params![from_key])
            .map_err(|e| format!("Не удалось удалить старый тайтл из библиотеки: {e}"))?;
    }
    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать перенос: {e}"))?;
    Ok(moved_history)
}

// ---------------------------------------------------------------------------
// 4. Similar titles (taste graph)
// ---------------------------------------------------------------------------

fn idf_weight(n: i64, df: i64) -> f64 {
    let n = n.max(0) as f64;
    let df = df.max(0) as f64;
    ((n + 1.0) / (df + 1.0)).ln() + 1.0
}

struct SimilarCandidate {
    title: TitleDto,
    score: f64,
    shared_tags: Vec<String>,
}

/// Taste-graph recommendations: indexed titles sharing canonical tags with the
/// seed, weighted by IDF, plus a small bonus for the same primary author.
pub fn catalog_similar(
    conn: &Connection,
    title_key: &str,
    limit: i64,
) -> ApiResult<SimilarOutcome> {
    let limit = limit.clamp(1, 50) as usize;
    let empty = SimilarOutcome {
        items: Vec::new(),
        reason_tags: Vec::new(),
    };
    let all = load_series(conn)?;
    let seed = match all.iter().find(|title| title.key == title_key) {
        Some(seed) => seed,
        None => return Ok(empty),
    };
    let seed_canonical = item_canonical_tags(seed);
    if seed_canonical.is_empty() {
        return Ok(empty);
    }
    let seed_set: HashSet<&str> = seed_canonical.iter().map(String::as_str).collect();
    let total_series: i64 = conn
        .query_row("SELECT COUNT(*) FROM series", [], |row| row.get(0))
        .map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;

    let mut df: HashMap<String, i64> = HashMap::new();
    {
        let mut stmt = conn
            .prepare("SELECT tag_id, COUNT(*) FROM series_tags GROUP BY tag_id")
            .map_err(|e| format!("Не удалось прочитать теги каталога: {e}"))?;
        let rows = stmt
            .query_map([], |row| Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?)))
            .map_err(|e| format!("Не удалось прочитать теги каталога: {e}"))?;
        for row in rows {
            let (tag_id, count) =
                row.map_err(|e| format!("Не удалось прочитать теги каталога: {e}"))?;
            df.insert(tag_id, count);
        }
    }

    let seed_author = primary_author(seed);
    let mut best: HashMap<String, SimilarCandidate> = HashMap::new();
    for title in &all {
        if title.key == seed.key {
            continue;
        }
        let candidate_tags = item_canonical_tags(title);
        let shared_tags: Vec<String> = candidate_tags
            .into_iter()
            .filter(|tag| seed_set.contains(tag.as_str()))
            .collect();
        if shared_tags.is_empty() {
            continue;
        }
        let mut score = 0.0_f64;
        for tag in &shared_tags {
            score += idf_weight(total_series, df.get(tag).copied().unwrap_or(0));
        }
        if let (Some(seed_author), Some(candidate_author)) = (&seed_author, primary_author(title))
        {
            if *seed_author == candidate_author {
                score += 0.25;
            }
        }
        let work_key = {
            let norm = normalized_title(&title.title);
            if !norm.is_empty() {
                norm
            } else {
                let lower = title.title.trim().to_lowercase();
                if !lower.is_empty() {
                    lower
                } else {
                    format!("key:{}", title.key)
                }
            }
        };
        let replace = match best.get(&work_key) {
            None => true,
            Some(old) => {
                let delta = score - old.score;
                if delta.abs() > 1e-12 {
                    delta > 0.0
                } else if title.rating != old.title.rating {
                    title.rating > old.title.rating
                } else {
                    title.key < old.title.key
                }
            }
        };
        if replace {
            best.insert(
                work_key,
                SimilarCandidate {
                    title: title.clone(),
                    score,
                    shared_tags,
                },
            );
        }
    }

    let mut candidates: Vec<SimilarCandidate> = best.into_values().collect();
    candidates.sort_by(|a, b| {
        b.score
            .partial_cmp(&a.score)
            .unwrap_or(Ordering::Equal)
            .then_with(|| {
                b.title
                    .rating
                    .partial_cmp(&a.title.rating)
                    .unwrap_or(Ordering::Equal)
            })
            .then_with(|| {
                a.title
                    .title
                    .to_lowercase()
                    .cmp(&b.title.title.to_lowercase())
            })
            .then_with(|| a.title.key.cmp(&b.title.key))
    });
    candidates.truncate(limit);

    let mut contributions: HashMap<String, f64> = HashMap::new();
    for candidate in &candidates {
        for tag in &candidate.shared_tags {
            *contributions.entry(tag.clone()).or_insert(0.0) +=
                idf_weight(total_series, df.get(tag).copied().unwrap_or(0));
        }
    }
    let mut reasons: Vec<(String, f64)> = contributions.into_iter().collect();
    reasons.sort_by(|a, b| {
        b.1.partial_cmp(&a.1)
            .unwrap_or(Ordering::Equal)
            .then_with(|| a.0.cmp(&b.0))
    });
    let reason_tags: Vec<String> = reasons
        .into_iter()
        .take(6)
        .map(|(tag, _)| tag)
        .collect();
    let items: Vec<TitleDto> = candidates.into_iter().map(|c| c.title).collect();
    Ok(SimilarOutcome {
        items,
        reason_tags,
    })
}

// ---------------------------------------------------------------------------
// 5. Backup / restore
// ---------------------------------------------------------------------------

/// Export library, history, saved searches, read marks and library shelves
/// (categories + assignments) as a compact JSON string. The catalog index,
/// downloads and cookies/tokens are not included.
pub fn backup_export(conn: &Connection) -> ApiResult<(String, i64)> {
    let exported_at = now_ms();
    let library = library_list(conn)?;
    let category_listing = category_list(conn)?;
    let history: Vec<BackupHistoryItem> = history_list(conn, 10_000)?
        .into_iter()
        .map(|item| BackupHistoryItem {
            title: item.title,
            chapter: item.chapter,
            page: item.page,
            total_pages: item.total_pages,
            finished: item.finished,
            read_at: item.read_at,
            updated_at: item.updated_at,
        })
        .collect();
    let saved = saved_list(conn)?;
    let read = read_list(conn, None)?;
    let payload = BackupPayload {
        schema: 1,
        exported_at,
        library,
        history,
        saved,
        read,
        categories: category_listing.categories,
        category_assignments: category_listing.assignments,
    };
    let data = serde_json::to_string(&payload)
        .map_err(|e| format!("Ошибка сериализации резервной копии: {e}"))?;
    Ok((data, exported_at))
}

/// Replace library/history/saved/read/snapshot/inbox/category tables with a
/// backup. The payload is parsed and validated completely before the
/// transaction. The catalog index (`series`) is left untouched.
///
/// Shelf handling: `categories` and `categoryAssignments` are optional
/// (`#[serde(default)]`), so old backups without them import cleanly and leave
/// the shelf tables empty. Assignments whose category id is not present in the
/// backup's `categories` (or with a blank title key / category id) are ignored;
/// assignments to title keys that are not in `library` are kept.
pub fn backup_import(conn: &mut Connection, data: &str) -> ApiResult<BackupImportOutcome> {
    // The payload struct defaults `schema` to 1, so a random JSON object like `{}` or `{"library":[]}` would
    // otherwise pass validation and wipe every table. Require an explicit numeric schema field first.
    let raw: serde_json::Value = serde_json::from_str(data)
        .map_err(|e| format!("Некорректные данные резервной копии: {e}"))?;
    let explicit_schema = raw.get("schema").and_then(|v| v.as_i64());
    match explicit_schema {
        None => {
            return Err(
                "В резервной копии отсутствует поле schema — версия резервной копии не указана".to_string(),
            )
        }
        Some(1) => {}
        Some(other) => {
            return Err(format!("Неподдерживаемая версия резервной копии: {other}"));
        }
    }
    let payload: BackupPayload = serde_json::from_value(raw)
        .map_err(|e| format!("Некорректные данные резервной копии: {e}"))?;
    if payload.schema != 1 {
        return Err(format!(
            "Неподдерживаемая версия резервной копии: {}",
            payload.schema
        ));
    }
    for (i, title) in payload.library.iter().enumerate() {
        if title.key.trim().is_empty() {
            return Err(format!(
                "Некорректный ключ тайтла в резервной копии: library[{i}].key"
            ));
        }
    }
    for (i, item) in payload.history.iter().enumerate() {
        if item.title.key.trim().is_empty() {
            return Err(format!(
                "Некорректный ключ тайтла в резервной копии: history[{i}].title.key"
            ));
        }
    }
    for (i, mark) in payload.read.iter().enumerate() {
        if mark.title_key.trim().is_empty() || mark.chapter_key.trim().is_empty() {
            return Err(format!(
                "Некорректные ключи в резервной копии: read[{i}]"
            ));
        }
    }
    let saved_items: Vec<&SavedSearchDto> = payload
        .saved
        .iter()
        .filter(|item| !item.id.trim().is_empty())
        .collect();

    // Shelves: validate categories and filter assignments before any DB write.
    if payload.categories.len() > CATEGORY_MAX_COUNT {
        return Err(format!(
            "Слишком много полок в резервной копии: {} (максимум {})",
            payload.categories.len(),
            CATEGORY_MAX_COUNT
        ));
    }
    let mut category_rows: Vec<(String, String, String, i64, i64)> = Vec::new();
    let mut category_ids: BTreeSet<String> = BTreeSet::new();
    let mut category_norms: HashSet<String> = HashSet::new();
    for (i, category) in payload.categories.iter().enumerate() {
        let id = category.id.trim();
        if id.is_empty() {
            return Err(format!(
                "Некорректный id полки в резервной копии: categories[{i}].id"
            ));
        }
        if !category_ids.insert(id.to_string()) {
            return Err(format!(
                "Повторяющийся id полки в резервной копии: categories[{i}].id"
            ));
        }
        let name = clean_category_name(&category.name).map_err(|e| {
            format!("Некорректное название полки в резервной копии: categories[{i}].name ({e})")
        })?;
        let norm = category_name_key(&name);
        if !category_norms.insert(norm.clone()) {
            return Err(format!(
                "Повторяющееся название полки в резервной копии: categories[{i}].name"
            ));
        }
        category_rows.push((
            id.to_string(),
            name,
            norm,
            category.sort_order.clamp(i32::MIN as i64, i32::MAX as i64),
            category.created_at,
        ));
    }
    let mut assignment_rows: Vec<(String, String)> = Vec::new();
    let mut assignment_seen: HashSet<(String, String)> = HashSet::new();
    for (raw_key, ids) in &payload.category_assignments {
        let key = raw_key.trim();
        if key.is_empty() {
            continue;
        }
        for raw_id in ids {
            let category_id = raw_id.trim();
            if category_id.is_empty() || !category_ids.contains(category_id) {
                continue;
            }
            let pair = (key.to_string(), category_id.to_string());
            if assignment_seen.insert(pair.clone()) {
                assignment_rows.push(pair);
            }
        }
    }

    // Serialize everything before touching the database.
    let library_json: Vec<String> = payload
        .library
        .iter()
        .map(clean_title_json)
        .collect::<ApiResult<Vec<_>>>()?;
    let history_rows: Vec<(String, String, String, i64, i64, i64, i64, i64)> = payload
        .history
        .iter()
        .map(|item| {
            Ok((
                item.title.key.clone(),
                clean_title_json(&item.title)?,
                chapter_to_json(&item.chapter)?,
                item.page.max(0),
                item.total_pages.max(0),
                if item.finished { 1_i64 } else { 0_i64 },
                item.read_at,
                item.updated_at,
            ))
        })
        .collect::<ApiResult<Vec<_>>>()?;
    let saved_rows: Vec<(String, String, String, String, i64, i64)> = saved_items
        .iter()
        .map(|item| {
            let filter = normalize_filter_for_storage(&item.filter);
            let filter_json = serde_json::to_string(&filter)
                .map_err(|e| format!("Ошибка сериализации FilterDto: {e}"))?;
            Ok((
                item.id.clone(),
                item.name.clone(),
                item.query.clone(),
                filter_json,
                item.created_at,
                item.updated_at,
            ))
        })
        .collect::<ApiResult<Vec<_>>>()?;

    let base = now_ms();
    let tx = conn
        .transaction()
        .map_err(|e| format!("Не удалось начать транзакцию импорта: {e}"))?;
    for table in [
        "library",
        "history",
        "saved_searches",
        "title_chapters",
        "update_inbox",
        "chapter_read",
        "title_categories",
        "categories",
    ] {
        tx.execute(&format!("DELETE FROM {table}"), [])
            .map_err(|e| format!("Не удалось очистить таблицу {table}: {e}"))?;
    }

    for (i, (title, title_json)) in payload.library.iter().zip(library_json.iter()).enumerate() {
        let added_at = base.saturating_sub(i as i64);
        tx.execute(
            "INSERT OR REPLACE INTO library (key, title_json, added_at, updated_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![title.key, title_json, added_at, base],
        )
        .map_err(|e| format!("Не удалось импортировать библиотеку: {e}"))?;
    }

    // Reverse insertion keeps rowid DESC tie-breaking identical to the backup
    // order for history/saved lists.
    for row in history_rows.iter().rev() {
        tx.execute(
            "INSERT OR REPLACE INTO history
                 (title_key, title_json, chapter_json, page, total_pages, finished, read_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![row.0, row.1, row.2, row.3, row.4, row.5, row.6, row.7],
        )
        .map_err(|e| format!("Не удалось импортировать историю: {e}"))?;
    }

    for row in saved_rows.iter().rev() {
        tx.execute(
            "INSERT OR REPLACE INTO saved_searches
                 (id, name, query, filter_json, created_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![row.0, row.1, row.2, row.3, row.4, row.5],
        )
        .map_err(|e| format!("Не удалось импортировать сохранённые поиски: {e}"))?;
    }

    for mark in &payload.read {
        tx.execute(
            "INSERT OR REPLACE INTO chapter_read (title_key, chapter_key, read_at)
             VALUES (?1, ?2, ?3)",
            params![mark.title_key, mark.chapter_key, mark.read_at],
        )
        .map_err(|e| format!("Не удалось импортировать отметки о прочтении: {e}"))?;
    }

    for (id, name, norm, sort_order, created_at) in &category_rows {
        let created_at = if *created_at > 0 { *created_at } else { base };
        tx.execute(
            "INSERT OR REPLACE INTO categories (id, name, name_norm, sort_order, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![id, name, norm, sort_order, created_at],
        )
        .map_err(|e| format!("Не удалось импортировать полки: {e}"))?;
    }
    for (title_key, category_id) in &assignment_rows {
        tx.execute(
            "INSERT OR IGNORE INTO title_categories (title_key, category_id) VALUES (?1, ?2)",
            params![title_key, category_id],
        )
        .map_err(|e| format!("Не удалось импортировать связи полок: {e}"))?;
    }

    tx.commit()
        .map_err(|e| format!("Не удалось зафиксировать импорт: {e}"))?;
    Ok(BackupImportOutcome {
        library: payload.library.len(),
        history: history_rows.len(),
        saved: saved_rows.len(),
        read: payload.read.len(),
    })
}

// ---------------------------------------------------------------------------
// 6. Stats
// ---------------------------------------------------------------------------

fn count_table(conn: &Connection, sql: &str) -> ApiResult<i64> {
    conn.query_row(sql, [], |row| row.get(0))
        .map_err(|e| format!("Не удалось посчитать статистику: {e}"))
}

/// Mirrors the app's `TitleDto.isAdultContent()`: ADULT content rating or an adult-only content type.
fn stats_title_is_adult_content(title: &TitleDto) -> bool {
    let adult_rating = title
        .content_rating
        .as_deref()
        .map(|v| v.trim().eq_ignore_ascii_case("ADULT"))
        .unwrap_or(false);
    if adult_rating {
        return true;
    }
    title
        .content_type
        .as_deref()
        .map(|v| {
            matches!(
                v.trim().to_ascii_uppercase().as_str(),
                "HENTAI" | "DOUJINSHI" | "GAME_CG" | "ARTIST_CG"
            )
        })
        .unwrap_or(false)
}

/// Overview counters plus top canonical tags and sources of library titles.
/// `chaptersRead` counts all `chapter_read` rows (regardless of library membership).
pub fn stats_overview(conn: &Connection) -> ApiResult<StatsOverview> {
    stats_overview_filtered(conn, true, &[])
}

/// Stats with the 18+ gate: when `include_adult` is false, titles that are adult by content (rating/type)
/// or come from an `adult_source_ids` source are excluded from every counter, top tag/source and read mark.
/// Passing `include_adult = true` (or calling [`stats_overview`]) keeps the unfiltered behaviour.
pub fn stats_overview_filtered(
    conn: &Connection,
    include_adult: bool,
    adult_source_ids: &[String],
) -> ApiResult<StatsOverview> {
    let adult_sources: HashSet<String> = adult_source_ids
        .iter()
        .map(|s| s.trim().to_ascii_uppercase())
        .filter(|s| !s.is_empty())
        .collect();
    let is_visible = |title: &TitleDto| -> bool {
        if include_adult {
            return true;
        }
        !stats_title_is_adult_content(title) && !adult_sources.contains(&title.source_id.trim().to_ascii_uppercase())
    };

    // Library rows (parsed once; used for the count, top tags/sources and the hidden-key set).
    let mut library_titles: Vec<TitleDto> = Vec::new();
    {
        let mut stmt = conn
            .prepare("SELECT title_json FROM library")
            .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
        let rows = stmt
            .query_map([], |row| row.get::<_, String>(0))
            .map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
        for row in rows {
            let json = row.map_err(|e| format!("Не удалось прочитать библиотеку: {e}"))?;
            library_titles.push(parse_title_json(&json, "library")?);
        }
    }
    let visible_library: Vec<&TitleDto> = library_titles.iter().filter(|t| is_visible(t)).collect();
    let library_count = visible_library.len() as i64;

    // History rows: visible entries and finished visible entries.
    let mut history_titles: Vec<TitleDto> = Vec::new();
    let mut visible_history_count: i64 = 0;
    let mut visible_finished_count: i64 = 0;
    {
        let mut stmt = conn
            .prepare("SELECT title_json, finished FROM history")
            .map_err(|e| format!("Не удалось прочитать историю: {e}"))?;
        let rows = stmt
            .query_map([], |row| Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?)))
            .map_err(|e| format!("Не удалось прочитать историю: {e}"))?;
        for row in rows {
            let (json, finished) = row.map_err(|e| format!("Не удалось прочитать историю: {e}"))?;
            let title = parse_title_json(&json, "history")?;
            if is_visible(&title) {
                visible_history_count += 1;
                if finished != 0 {
                    visible_finished_count += 1;
                }
            }
            history_titles.push(title);
        }
    }
    let history_count = visible_history_count;
    let finished_chapters = visible_finished_count;
    let saved_searches = count_table(conn, "SELECT COUNT(*) FROM saved_searches")?;

    // Hidden title keys for read-mark counting: adult content/source titles from library/history plus
    // adult-by-content rows in the local catalog (covers marks for titles since removed from history).
    let mut hidden_keys: HashSet<String> = HashSet::new();
    if !include_adult {
        for title in library_titles.iter().chain(history_titles.iter()) {
            if !is_visible(title) && !title.key.trim().is_empty() {
                hidden_keys.insert(title.key.trim().to_string());
            }
        }
        let mut stmt = conn
            .prepare(
                "SELECT key, title_json FROM series
                 WHERE content_rating_norm = 'ADULT'
                    OR content_type_norm IN ('HENTAI','DOUJINSHI','GAME_CG','ARTIST_CG')",
            )
            .map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
        let rows = stmt
            .query_map([], |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)))
            .map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
        for row in rows {
            let (key, json) = row.map_err(|e| format!("Не удалось прочитать каталог: {e}"))?;
            let adult_source = parse_title_json(&json, "catalog")
                .map(|t| !is_visible(&t))
                .unwrap_or(true);
            if adult_source {
                hidden_keys.insert(key);
            }
        }
    }
    let chapters_read = if include_adult {
        count_table(conn, "SELECT COUNT(*) FROM chapter_read")?
    } else {
        let mut stmt = conn
            .prepare("SELECT title_key FROM chapter_read")
            .map_err(|e| format!("Не удалось посчитать статистику: {e}"))?;
        let rows = stmt
            .query_map([], |row| row.get::<_, String>(0))
            .map_err(|e| format!("Не удалось посчитать статистику: {e}"))?;
        let mut count: i64 = 0;
        for row in rows {
            let key = row.map_err(|e| format!("Не удалось посчитать статистику: {e}"))?;
            if !hidden_keys.contains(key.trim()) {
                count += 1;
            }
        }
        count
    };

    let mut tag_counts: HashMap<String, i64> = HashMap::new();
    let mut source_counts: HashMap<String, i64> = HashMap::new();
    for title in &visible_library {
        for tag_id in item_canonical_tags(title) {
            *tag_counts.entry(tag_id).or_insert(0) += 1;
        }
        let source_id = title.source_id.trim();
        if !source_id.is_empty() {
            *source_counts.entry(source_id.to_string()).or_insert(0) += 1;
        }
    }

    let mut tags: Vec<(String, i64)> = tag_counts.into_iter().collect();
    tags.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
    let top_tags: Vec<StatsTopTag> = tags
        .into_iter()
        .take(8)
        .map(|(id, count)| StatsTopTag { id, count })
        .collect();

    let mut sources: Vec<(String, i64)> = source_counts.into_iter().collect();
    sources.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
    let top_sources: Vec<StatsTopSource> = sources
        .into_iter()
        .take(8)
        .map(|(source_id, count)| StatsTopSource { source_id, count })
        .collect();

    Ok(StatsOverview {
        library_count,
        history_count,
        chapters_read,
        finished_chapters,
        saved_searches,
        top_tags,
        top_sources,
    })
}
