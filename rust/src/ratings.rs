//! v0.3.0: cross-source rating aggregation (`ratings.aggregate`).
//!
//! The rules are documented in `docs/CONTRACTS.md` §7 and mirrored by
//! `app/.../ratings/RatingAggregator.kt`:
//!
//! - **Matching names.** A title participates with its normalized primary title
//!   (>= 2 chars) and normalized alt titles (>= 3 chars). Normalization
//!   (`normalize_title`): lowercase, `ё → е`, keep only letters/digits
//!   (punctuation and whitespace are dropped), then strip a trailing explicit
//!   volume/part/chapter marker with a number (`том 5`, `т. 5`, `т 5`, `vol. 3`,
//!   `vol 3`, `volume 5`, `часть 5`, `part 5`, `книга 5`, `глава 5`, `chapter 5`)
//!   when the remaining base title keeps >= 2 normalized chars. Bare trailing
//!   numbers are NOT stripped, so «Берсерк 2» and «Берсерк» stay different names
//!   (conservative rule).
//! - **Matching.** A catalog series belongs to a query when the normalized name
//!   sets intersect (primary↔primary, primary↔alt, alt↔alt — alt lists of RU
//!   sources carry both Russian and original/English titles) AND the authors do
//!   not contradict each other. Authors are compared as token sets (lowercase
//!   alphanumeric tokens of >= 3 chars, word order ignored, each token also
//!   compared by its Latin transliteration so «Акутами Гэгэ» ≈ «Gege Akutami»):
//!   when both sides have authors and share no token, the series is excluded.
//!   An empty author list is compatible with everything.
//! - **Scale.** Raw rating `r`: `0 < r <= 1` → `r * 10` (every RU source in the
//!   saved catalog stores 0..1), `1 < r <= 10` → `r`, anything else (`<= 0`,
//!   NaN, infinity, `> 10`) is not a rating and is ignored.
//! - **One rating per source.** When a source has several matching series, the
//!   series with the query key wins; otherwise the highest rating (ties: the
//!   lexicographically smaller key).
//! - **Own rating.** The query's own valid rating always replaces/adds the
//!   entry for its own source (`sourceId`, fallback: the `SOURCE` prefix of
//!   `key`), so a live title works even before it is indexed in the catalog.
//!   When the query has no `sourceName`, the catalog's display name for that
//!   source is kept (or the `sourceId` is used).
//! - **Result.** `average`/`min`/`max` over the per-source ratings on the 0..10
//!   scale, rounded to 2 decimals; `sources` sorted by rating desc, then
//!   `sourceId` asc, then `key` asc. No ratings → `average`/`min`/`max` are
//!   `null`, `count` is `0`, `sources` is empty.

use std::cmp::Ordering;
use std::collections::{BTreeSet, HashMap, HashSet};

use rusqlite::Connection;
use serde::{Deserialize, Serialize};

use crate::ApiResult;

/// Maximum number of titles in one `ratings.aggregate` batch.
pub const MAX_BATCH_TITLES: usize = 500;

/// Minimum length (in chars) of a normalized primary title used for matching.
const MIN_PRIMARY_NAME_CHARS: usize = 2;
/// Minimum length (in chars) of a normalized alt title used for matching.
const MIN_ALT_NAME_CHARS: usize = 3;
/// Author tokens shorter than this are ignored (initials, particles).
const MIN_AUTHOR_TOKEN_CHARS: usize = 3;

/// Words that introduce an explicit volume/part/chapter number at the end of a title.
const VOLUME_MARKERS: &[&str] = &[
    "том", "т", "vol", "volume", "часть", "part", "книга", "глава", "гл", "chapter", "ch",
];

// ---------------------------------------------------------------------------
// Normalization helpers
// ---------------------------------------------------------------------------

/// Normalize a title/name for cross-source matching: lowercase, `ё → е`, keep
/// only Unicode letters and digits. Returns an empty string when nothing is left.
pub fn normalize_name(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        for lower in ch.to_lowercase() {
            let lower = if lower == 'ё' { 'е' } else { lower };
            if lower.is_alphanumeric() {
                out.push(lower);
            }
        }
    }
    out
}

/// Normalize a title for cross-source matching: like [`normalize_name`], but a
/// trailing explicit volume/part/chapter marker with a number (`том 5`, `т. 5`,
/// `vol. 3`, `volume 2`, `часть 5`, `part 5`, `книга 5`, `глава 5`,
/// `chapter 5`) is stripped first, provided the remaining base title keeps at
/// least [`MIN_PRIMARY_NAME_CHARS`] normalized chars. Repeated trailing markers
/// are stripped from the end. Bare trailing numbers are not markers: «Берсерк 2»
/// stays «берсерк2», and a marker-only title («Том 5») is never emptied.
pub fn normalize_title(raw: &str) -> String {
    let full = normalize_name(raw);
    let mut current = raw;
    let mut stripped: Option<String> = None;
    while let Some(base) = strip_trailing_volume_marker(current) {
        let normalized = normalize_name(base);
        if normalized.chars().count() < MIN_PRIMARY_NAME_CHARS {
            break;
        }
        stripped = Some(normalized);
        current = base;
    }
    stripped.unwrap_or(full)
}

/// Splits `"<base> <marker> <number>"` (an explicit marker word followed by
/// ASCII digits at the very end of `raw`) into `Some(base)`. Marker and number
/// may be separated by spaces and/or a dot (`т. 5`, `Vol. 3`, `Vol 3`); the
/// base may end with any punctuation/whitespace and trailing non-alphanumeric
/// characters after the number (`Том 5.`, `(Том 5)`) are ignored. Returns
/// `None` when the title does not end with a known marker + number or has no
/// text before the digits.
fn strip_trailing_volume_marker(raw: &str) -> Option<&str> {
    let trimmed = raw.trim_end_matches(|c: char| !c.is_alphanumeric());
    let before_digits = trimmed.trim_end_matches(|c: char| c.is_ascii_digit());
    if before_digits.len() == trimmed.len() || before_digits.is_empty() {
        return None; // no trailing number, or nothing before the number
    }
    let before_marker = before_digits.trim_end().trim_end_matches('.').trim_end();
    let base = before_marker.trim_end_matches(|c: char| c.is_alphabetic());
    if base.len() == before_marker.len() {
        return None; // no alphabetic marker word before the number
    }
    let word = before_marker[base.len()..].to_lowercase();
    if !VOLUME_MARKERS.contains(&word.as_str()) {
        return None;
    }
    Some(base)
}

/// Split a free-form author string (or a joined author list) into normalized
/// tokens: lowercase, `ё → е`, alphanumeric runs of at least 3 chars.
pub fn author_tokens(raw: &str) -> BTreeSet<String> {
    let mut tokens = BTreeSet::new();
    let mut current = String::new();
    let flush = |current: &mut String, tokens: &mut BTreeSet<String>| {
        if !current.is_empty() {
            if current.chars().count() >= MIN_AUTHOR_TOKEN_CHARS {
                tokens.insert(std::mem::take(current));
            } else {
                current.clear();
            }
        }
    };
    for ch in raw.chars() {
        for lower in ch.to_lowercase() {
            let lower = if lower == 'ё' { 'е' } else { lower };
            if lower.is_alphanumeric() {
                current.push(lower);
            } else {
                flush(&mut current, &mut tokens);
            }
        }
    }
    flush(&mut current, &mut tokens);
    tokens
}

/// Latin approximation of one canonical author token: Cyrillic letters are
/// transliterated (паспорт-style: а→a, ж→zh, х→h, ц→ts, ч→ch, ш→sh, щ→shch,
/// ю→yu, я→ya, й→i, …), everything else is kept as is. Used only to compare
/// author tokens across scripts: «Акутами» ≈ «Akutami», «Сукэно» ≈ «Sukeno».
pub fn latin_approx(token: &str) -> String {
    let mut out = String::with_capacity(token.len());
    for ch in token.chars() {
        match ch {
            'а' => out.push('a'),
            'б' => out.push('b'),
            'в' => out.push('v'),
            'г' => out.push('g'),
            'д' => out.push('d'),
            'е' | 'ё' => out.push('e'),
            'ж' => out.push_str("zh"),
            'з' => out.push('z'),
            'и' | 'і' | 'ї' | 'й' => out.push('i'),
            'к' => out.push('k'),
            'л' => out.push('l'),
            'м' => out.push('m'),
            'н' => out.push('n'),
            'о' => out.push('o'),
            'п' => out.push('p'),
            'р' => out.push('r'),
            'с' => out.push('s'),
            'т' => out.push('t'),
            'у' | 'ў' => out.push('u'),
            'ф' => out.push('f'),
            'х' => out.push('h'),
            'ц' => out.push_str("ts"),
            'ч' => out.push_str("ch"),
            'ш' => out.push_str("sh"),
            'щ' => out.push_str("shch"),
            'ы' => out.push('y'),
            'э' | 'є' => out.push('e'),
            'ю' => out.push_str("yu"),
            'я' => out.push_str("ya"),
            'ґ' => out.push('g'),
            'ъ' | 'ь' => {}
            other => out.push(other),
        }
    }
    out
}

/// Author match keys for a free-form author string: canonical tokens (see
/// [`author_tokens`]) plus their Latin approximations (see [`latin_approx`]).
/// Two author strings are compatible when their key sets intersect.
pub fn author_keys(raw: &str) -> BTreeSet<String> {
    let mut keys = BTreeSet::new();
    for token in author_tokens(raw) {
        let latin = latin_approx(&token);
        keys.insert(token);
        if !latin.is_empty() {
            keys.insert(latin);
        }
    }
    keys
}

/// Normalize a raw rating to the 0..10 scale.
///
/// - `0 < r <= 1` → `r * 10` (0..1 scale used by the bundled parsers' `Manga.rating`),
/// - `1 < r <= 10` → `r` (already a 0..10 score),
/// - everything else (`<= 0`, NaN, infinity, `> 10`) → `None`.
pub fn normalize_rating(raw: f64) -> Option<f64> {
    if !raw.is_finite() || raw <= 0.0 {
        return None;
    }
    let value = if raw <= 1.0 {
        raw * 10.0
    } else if raw <= 10.0 {
        raw
    } else {
        return None;
    };
    Some(value.clamp(0.0, 10.0))
}

/// Round to 2 decimals for stable JSON output.
pub fn round2(value: f64) -> f64 {
    (value * 100.0).round() / 100.0
}

/// `SOURCE` prefix of a series key (`SOURCE:rest`), or an empty string.
pub fn source_from_key(key: &str) -> String {
    key.split_once(':')
        .map(|(source, _)| source.trim().to_string())
        .unwrap_or_default()
}

// ---------------------------------------------------------------------------
// DTOs
// ---------------------------------------------------------------------------

/// Per-source rating inside an aggregate.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SourceRatingDto {
    #[serde(default, deserialize_with = "crate::model::null_default")]
    pub key: String,
    #[serde(default, deserialize_with = "crate::model::null_default")]
    pub source_id: String,
    #[serde(default, deserialize_with = "crate::model::null_default")]
    pub source_name: String,
    /// Rating on the 0..10 scale, rounded to 2 decimals.
    #[serde(default)]
    pub rating: f64,
}

/// Result of `ratings.aggregate` for one input title.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct RatingAggregateDto {
    /// The input `key`, echoed back so callers can map results to cards.
    #[serde(default, deserialize_with = "crate::model::null_default")]
    pub key: String,
    /// Average of per-source ratings on the 0..10 scale (2 decimals); `None` when `count == 0`.
    #[serde(default)]
    pub average: Option<f64>,
    /// Number of sources that contributed a valid rating.
    #[serde(default)]
    pub count: usize,
    #[serde(default)]
    pub min: Option<f64>,
    #[serde(default)]
    pub max: Option<f64>,
    /// One entry per source, sorted by rating desc, then sourceId asc, then key asc.
    #[serde(default, deserialize_with = "crate::model::null_default")]
    pub sources: Vec<SourceRatingDto>,
}

impl RatingAggregateDto {
    fn empty(key: &str) -> Self {
        Self {
            key: key.to_string(),
            average: None,
            count: 0,
            min: None,
            max: None,
            sources: Vec::new(),
        }
    }
}

/// One title to aggregate ratings for (`ratings.aggregate` request item).
#[derive(Debug, Clone, Default, PartialEq)]
pub struct RatingQuery {
    pub key: String,
    pub title: String,
    pub alt_titles: Vec<String>,
    pub authors: Vec<String>,
    pub source_id: String,
    pub source_name: String,
    /// Raw rating as returned by the source (0..1 or 0..10); normalized internally.
    pub rating: Option<f64>,
}

// ---------------------------------------------------------------------------
// Index
// ---------------------------------------------------------------------------

/// One rated catalog series prepared for matching.
#[derive(Debug, Clone)]
pub struct RatingRow {
    pub key: String,
    pub source_id: String,
    pub source_name: String,
    /// Rating already normalized to the 0..10 scale.
    pub rating: f64,
    /// Normalized names (primary + alt titles), deduplicated.
    pub aliases: Vec<String>,
    /// Normalized author tokens.
    pub authors: BTreeSet<String>,
}

impl RatingRow {
    /// Build a row from raw catalog fields. Returns `None` when the rating is
    /// not a rating (see [`normalize_rating`]) or the title has no usable name.
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        key: &str,
        source_id: &str,
        source_name: &str,
        title: &str,
        alt_titles: &[String],
        authors: &str,
        raw_rating: f64,
    ) -> Option<Self> {
        let rating = normalize_rating(raw_rating)?;
        let source_id = source_id.trim();
        if source_id.is_empty() {
            return None;
        }
        let mut aliases: Vec<String> = Vec::new();
        let primary = normalize_title(title);
        if primary.chars().count() >= MIN_PRIMARY_NAME_CHARS {
            aliases.push(primary);
        }
        for alt in alt_titles {
            let normalized = normalize_title(alt);
            if normalized.chars().count() >= MIN_ALT_NAME_CHARS && !aliases.contains(&normalized) {
                aliases.push(normalized);
            }
        }
        if aliases.is_empty() {
            return None;
        }
        let source_name = source_name.trim();
        Some(Self {
            key: key.trim().to_string(),
            source_id: source_id.to_string(),
            source_name: if source_name.is_empty() {
                source_id.to_string()
            } else {
                source_name.to_string()
            },
            rating,
            aliases,
            authors: author_keys(authors),
        })
    }
}

/// In-memory alias → rated series index. Built from the persisted catalog once
/// and cached by the API layer until the catalog changes (`catalog.index`).
#[derive(Debug, Clone, Default)]
pub struct RatingIndex {
    rows: Vec<RatingRow>,
    by_alias: HashMap<String, Vec<usize>>,
}

impl RatingIndex {
    pub fn from_rows(rows: Vec<RatingRow>) -> Self {
        let mut by_alias: HashMap<String, Vec<usize>> = HashMap::new();
        for (idx, row) in rows.iter().enumerate() {
            for alias in &row.aliases {
                let bucket = by_alias.entry(alias.clone()).or_default();
                if bucket.last().copied() != Some(idx) {
                    bucket.push(idx);
                }
            }
        }
        Self { rows, by_alias }
    }

    pub fn len(&self) -> usize {
        self.rows.len()
    }

    pub fn is_empty(&self) -> bool {
        self.rows.is_empty()
    }

    /// Aggregate ratings for a batch of queries, preserving their order.
    pub fn aggregate_many(&self, queries: &[RatingQuery]) -> Vec<RatingAggregateDto> {
        queries.iter().map(|query| self.aggregate(query)).collect()
    }

    /// Aggregate ratings for one title.
    pub fn aggregate(&self, query: &RatingQuery) -> RatingAggregateDto {
        let mut aliases: Vec<String> = Vec::new();
        let primary = normalize_title(&query.title);
        if primary.chars().count() >= MIN_PRIMARY_NAME_CHARS {
            aliases.push(primary);
        }
        for alt in &query.alt_titles {
            let normalized = normalize_title(alt);
            if normalized.chars().count() >= MIN_ALT_NAME_CHARS && !aliases.contains(&normalized) {
                aliases.push(normalized);
            }
        }
        let query_tokens: BTreeSet<String> = query
            .authors
            .iter()
            .flat_map(|author| author_keys(author))
            .collect();
        let query_key = query.key.trim();

        // 1. Candidates sharing at least one normalized name with the query.
        let mut candidates: Vec<usize> = Vec::new();
        let mut seen: HashSet<usize> = HashSet::new();
        for alias in &aliases {
            if let Some(bucket) = self.by_alias.get(alias) {
                for &idx in bucket {
                    if seen.insert(idx) {
                        candidates.push(idx);
                    }
                }
            }
        }

        // 2. Author compatibility + one representative per source.
        let mut per_source: HashMap<&str, usize> = HashMap::new();
        for idx in candidates {
            let row = &self.rows[idx];
            if !authors_compatible(&query_tokens, &row.authors) {
                continue;
            }
            match per_source.get(row.source_id.as_str()) {
                None => {
                    per_source.insert(row.source_id.as_str(), idx);
                }
                Some(&current_idx) => {
                    let current = &self.rows[current_idx];
                    if is_better_representative(row, current, query_key) {
                        per_source.insert(row.source_id.as_str(), idx);
                    }
                }
            }
        }

        let mut sources: Vec<SourceRatingDto> = per_source
            .values()
            .map(|&idx| {
                let row = &self.rows[idx];
                SourceRatingDto {
                    key: row.key.clone(),
                    source_id: row.source_id.clone(),
                    source_name: row.source_name.clone(),
                    rating: round2(row.rating),
                }
            })
            .collect();

        // 3. The query's own rating is the freshest value for its own source.
        if let Some(own) = query.rating.and_then(normalize_rating) {
            let own_source = if !query.source_id.trim().is_empty() {
                query.source_id.trim().to_string()
            } else {
                source_from_key(query_key)
            };
            if !own_source.is_empty() {
                let query_source_name = query.source_name.trim();
                match sources.iter_mut().find(|s| s.source_id == own_source) {
                    Some(existing) => {
                        // Keep the catalog's display name when the query carries none.
                        let name = if !query_source_name.is_empty() {
                            query_source_name.to_string()
                        } else if !existing.source_name.trim().is_empty() {
                            existing.source_name.clone()
                        } else {
                            own_source.clone()
                        };
                        *existing = SourceRatingDto {
                            key: query_key.to_string(),
                            source_id: own_source.clone(),
                            source_name: name,
                            rating: round2(own),
                        };
                    }
                    None => sources.push(SourceRatingDto {
                        key: query_key.to_string(),
                        source_id: own_source.clone(),
                        source_name: if query_source_name.is_empty() {
                            own_source.clone()
                        } else {
                            query_source_name.to_string()
                        },
                        rating: round2(own),
                    }),
                }
            }
        }

        if sources.is_empty() {
            return RatingAggregateDto::empty(query.key.as_str());
        }

        sources.sort_by(|a, b| {
            b.rating
                .partial_cmp(&a.rating)
                .unwrap_or(Ordering::Equal)
                .then_with(|| a.source_id.cmp(&b.source_id))
                .then_with(|| a.key.cmp(&b.key))
        });

        let count = sources.len();
        let sum: f64 = sources.iter().map(|s| s.rating).sum();
        let min = sources
            .iter()
            .map(|s| s.rating)
            .fold(f64::INFINITY, f64::min);
        let max = sources
            .iter()
            .map(|s| s.rating)
            .fold(f64::NEG_INFINITY, f64::max);
        RatingAggregateDto {
            key: query.key.clone(),
            average: Some(round2(sum / count as f64)),
            count,
            min: Some(round2(min)),
            max: Some(round2(max)),
            sources,
        }
    }
}

/// Authors do not contradict each other: at least one side has no usable
/// author tokens, or the token sets intersect (word order / spelling variants
/// like «Oda Eiichiro» vs «Eiichirou Oda» still share a token).
fn authors_compatible(query_tokens: &BTreeSet<String>, row_tokens: &BTreeSet<String>) -> bool {
    if query_tokens.is_empty() || row_tokens.is_empty() {
        return true;
    }
    query_tokens.iter().any(|token| row_tokens.contains(token))
}

/// Which of two matching rows of the same source represents that source:
/// the query's own key wins; otherwise the higher rating; ties → smaller key.
fn is_better_representative(candidate: &RatingRow, current: &RatingRow, query_key: &str) -> bool {
    let candidate_is_query = !query_key.is_empty() && candidate.key == query_key;
    let current_is_query = !query_key.is_empty() && current.key == query_key;
    if candidate_is_query != current_is_query {
        return candidate_is_query;
    }
    if candidate.rating != current.rating {
        return candidate.rating > current.rating;
    }
    candidate.key < current.key
}

/// Build the rating index from the persisted catalog (`series` table).
///
/// Only rows with `rating > 0` are read; the remaining validation (0..1 → ×10,
/// NaN/>10 rejection, usable names) happens in [`RatingRow::new`].
pub fn load_index(conn: &Connection) -> ApiResult<RatingIndex> {
    let mut stmt = conn
        .prepare(
            "SELECT key, title, alt_titles, authors, rating,
                    COALESCE(json_extract(title_json, '$.sourceId'), ''),
                    COALESCE(json_extract(title_json, '$.sourceName'), '')
             FROM series
             WHERE rating > 0
               AND COALESCE(content_rating_norm, '') <> 'ADULT'
               AND COALESCE(content_type_norm, '') NOT IN ('HENTAI', 'DOUJINSHI', 'GAME_CG', 'ARTIST_CG')",
        )
        .map_err(|e| format!("Не удалось подготовить индекс рейтингов: {e}"))?;
    let mapped = stmt
        .query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, String>(3)?,
                row.get::<_, f64>(4)?,
                row.get::<_, String>(5)?,
                row.get::<_, String>(6)?,
            ))
        })
        .map_err(|e| format!("Не удалось прочитать каталог для рейтингов: {e}"))?;

    let mut rows = Vec::new();
    for item in mapped {
        let (key, title, alt_titles, authors, rating, source_id, source_name) =
            item.map_err(|e| format!("Не удалось прочитать строку каталога для рейтингов: {e}"))?;
        let source_id = if source_id.trim().is_empty() {
            source_from_key(&key)
        } else {
            source_id
        };
        let alt_list: Vec<String> = alt_titles
            .split('\n')
            .map(|s| s.to_string())
            .filter(|s| !s.trim().is_empty())
            .collect();
        if let Some(row) = RatingRow::new(
            &key,
            &source_id,
            &source_name,
            &title,
            &alt_list,
            &authors,
            rating,
        ) {
            rows.push(row);
        }
    }
    Ok(RatingIndex::from_rows(rows))
}

// ---------------------------------------------------------------------------
// Unit tests for pure helpers (API-level tests live in tests/ratings_tests.rs)
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_name_strips_case_punctuation_and_yo() {
        assert_eq!(normalize_name("  Ёжик в тумане! "), "ежиквтумане");
        assert_eq!(normalize_name("Ван Пис"), normalize_name("ВАН ПИС!!!"));
        assert_eq!(normalize_name("Re:Zero — жизнь с нуля"), "rezeroжизньснуля");
        assert_eq!(normalize_name("Берсерк 2"), "берсерк2");
        assert_ne!(normalize_name("Берсерк 2"), normalize_name("Берсерк"));
        assert_eq!(normalize_name("!!!"), "");
    }

    #[test]
    fn normalize_title_strips_trailing_volume_markers() {
        assert_eq!(normalize_title("Ван Пис. Том 5"), "ванпис");
        assert_eq!(normalize_title("Ван Пис, том 12"), normalize_title("Ван Пис"));
        assert_eq!(normalize_title("ВАН ПИС ТОМ 5"), "ванпис");
        assert_eq!(normalize_title("Berserk Vol. 3"), "berserk");
        assert_eq!(normalize_title("Berserk vol 3"), "berserk");
        assert_eq!(normalize_title("Berserk Volume 7"), "berserk");
        assert_eq!(normalize_title("Berserk Vol.3"), "berserk");
        assert_eq!(normalize_title("Берсерк т. 5"), "берсерк");
        assert_eq!(normalize_title("Берсерк т 5"), "берсерк");
        assert_eq!(normalize_title("Берсерк, часть 5"), "берсерк");
        assert_eq!(normalize_title("Берсерк part 5"), "берсерк");
        assert_eq!(normalize_title("Берсерк книга 5"), "берсерк");
        assert_eq!(normalize_title("Berserk Chapter 5"), "berserk");
        assert_eq!(normalize_title("Берсерк глава 5"), "берсерк");
        // Repeated trailing markers are stripped from the end, trailing punctuation is ignored.
        assert_eq!(normalize_title("Берсерк. Том 5. Часть 2"), "берсерк");
        assert_eq!(normalize_title("Берсерк. Том 5."), "берсерк");
        // The marker must be at the end of the title.
        assert_eq!(normalize_title("Том 5 Берсерк"), "том5берсерк");
        assert_eq!(normalize_title("Берсерк Том 5 extra"), "берсерктом5extra");
    }

    #[test]
    fn normalize_title_keeps_bare_numbers_and_marker_only_titles() {
        // Bare trailing numbers are not volume markers.
        assert_eq!(normalize_title("Берсерк 2"), "берсерк2");
        assert_eq!(normalize_title("Берсерк 2"), normalize_name("Берсерк 2"));
        assert_ne!(normalize_title("Берсерк 2"), normalize_title("Берсерк"));
        // Marker-only / too-short bases are never emptied.
        assert_eq!(normalize_title("Том 5"), "том5");
        assert_eq!(normalize_title("Vol. 5"), "vol5");
        assert_eq!(normalize_title("Я Том 5"), "ятом5");
        // A marker without a number, or a longer word ending in a marker, is part of the title.
        assert_eq!(normalize_title("Берсерк Том"), "берсерктом");
        assert_eq!(normalize_title("Берсеркт 5"), "берсеркт5");
        assert_eq!(normalize_title(""), "");
        assert_eq!(normalize_title("!!!"), "");
    }

    #[test]
    fn author_tokens_ignore_short_words_and_order() {
        let a = author_tokens("Oda Eiichiro");
        let b = author_tokens("Eiichirou Oda");
        assert!(a.contains("oda"));
        assert!(a.contains("eiichiro"));
        assert!(a.intersection(&b).count() == 1);
        assert!(author_tokens("Ли Ён").is_empty());
        assert_eq!(
            author_tokens("Jae-Ho Son, Hye-Jin Kim"),
            author_tokens("son jae ho hye jin kim")
        );
    }

    #[test]
    fn author_keys_match_cyrillic_and_latin_spellings() {
        let ru = author_keys("Акутами Гэгэ");
        let en = author_keys("Gege Akutami");
        assert!(
            ru.intersection(&en).count() == 2,
            "both tokens match: {ru:?} vs {en:?}"
        );

        let ru2 = author_keys("Сукэно Ёсиаки");
        let en2 = author_keys("Yoshiaki Sukeno");
        assert!(ru2.contains("sukeno") && en2.contains("sukeno"));

        // Different people still do not intersect.
        assert!(author_keys("Oda Eiichiro").is_disjoint(&author_keys("Akimichi Taro")));
        // Short tokens carry no signal.
        assert!(author_keys("Ли Ён").is_empty());
    }

    #[test]
    fn normalize_rating_handles_both_scales_and_invalid_values() {
        assert_eq!(normalize_rating(0.1), Some(1.0));
        assert!((normalize_rating(0.87).unwrap() - 8.7).abs() < 1e-9);
        assert_eq!(normalize_rating(1.0), Some(10.0));
        assert_eq!(normalize_rating(8.7), Some(8.7));
        assert_eq!(normalize_rating(10.0), Some(10.0));
        assert_eq!(normalize_rating(0.0), None);
        assert_eq!(normalize_rating(-1.0), None);
        assert_eq!(normalize_rating(10.01), None);
        assert_eq!(normalize_rating(f64::NAN), None);
        assert_eq!(normalize_rating(f64::INFINITY), None);
    }

    #[test]
    fn round2_stable() {
        assert_eq!(round2(8.749), 8.75);
        assert_eq!(round2(9.0), 9.0);
        assert_eq!(round2(25.6 / 3.0), 8.53);
    }
}
