//! Filter semantics shared by `filter.evaluate` and `catalog.search`.
//!
//! Rules (CONTRACTS.md §1):
//! - Every active group is ANDed: includeTags, excludeTags, states, types,
//!   contentRatings, year range.
//! - includeTags: `tagMode=all` (default) requires every tag, `tagMode=any`
//!   requires at least one.
//! - states / types / contentRatings: OR inside the group (empty = inactive).
//! - excludeTags: none of them may be present.
//! - Item without any raw tags while include/exclude tags are active: the tag
//!   condition is unknown (unverified), not rejected.
//! - Result: any failed -> rejected; else any unknown -> unverified; else
//!   matched.

use std::collections::HashSet;

use crate::model::{EvaluationDto, FilterDto, TitleDto};
use crate::tags::{canonicalize_tag, resolve_filter_tag};

pub const STATUS_MATCHED: &str = "matched";
pub const STATUS_REJECTED: &str = "rejected";
pub const STATUS_UNVERIFIED: &str = "unverified";

/// Unknown token reported when tag conditions cannot be checked because the
/// item carries no raw tags at all.
pub const UNKNOWN_TAG: &str = "tag";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SortKey {
    Relevance,
    Popularity,
    Updated,
    Rating,
    Newest,
    Alphabetical,
}

impl SortKey {
    /// Parse a `FilterDto.sort` value; unknown values fall back to relevance.
    pub fn parse(raw: &str) -> SortKey {
        match raw.trim().to_ascii_lowercase().as_str() {
            "popularity" => SortKey::Popularity,
            "updated" => SortKey::Updated,
            "rating" => SortKey::Rating,
            "newest" => SortKey::Newest,
            "alphabetical" => SortKey::Alphabetical,
            _ => SortKey::Relevance,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            SortKey::Relevance => "relevance",
            SortKey::Popularity => "popularity",
            SortKey::Updated => "updated",
            SortKey::Rating => "rating",
            SortKey::Newest => "newest",
            SortKey::Alphabetical => "alphabetical",
        }
    }
}

/// Filter normalized for evaluation and SQL generation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedFilter {
    /// Canonical (or normalized unknown) include tag ids, deduped, in order.
    pub include: Vec<String>,
    /// Canonical (or normalized unknown) exclude tag ids, deduped, in order.
    pub exclude: Vec<String>,
    pub tag_mode_any: bool,
    /// Upper-case trimmed enum values, deduped, empty strings dropped.
    pub states: Vec<String>,
    pub types: Vec<String>,
    pub content_ratings: Vec<String>,
    pub year_from: Option<i32>,
    pub year_to: Option<i32>,
    pub sort: SortKey,
}

fn resolve_tag_list(raw: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for item in raw {
        if let Some(id) = resolve_filter_tag(item) {
            if seen.insert(id.clone()) {
                out.push(id);
            }
        }
    }
    out
}

fn normalize_enum_list(raw: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for item in raw {
        let value = item.trim().to_uppercase();
        if !value.is_empty() && seen.insert(value.clone()) {
            out.push(value);
        }
    }
    out
}

/// `true` when `tagMode` is `any` (case-insensitive); everything else is `all`.
pub fn tag_mode_is_any(raw: &str) -> bool {
    raw.trim().eq_ignore_ascii_case("any")
}

pub fn resolve_filter(filter: &FilterDto) -> ResolvedFilter {
    ResolvedFilter {
        include: resolve_tag_list(&filter.include_tags),
        exclude: resolve_tag_list(&filter.exclude_tags),
        tag_mode_any: tag_mode_is_any(&filter.tag_mode),
        states: normalize_enum_list(&filter.states),
        types: normalize_enum_list(&filter.types),
        content_ratings: normalize_enum_list(&filter.content_ratings),
        year_from: filter.year_from,
        year_to: filter.year_to,
        sort: SortKey::parse(&filter.sort),
    }
}

/// Canonicalize a filter before persisting it as a saved search: `tagMode`
/// becomes `all`/`any` and `sort` becomes a known sort key.
pub fn normalize_filter_for_storage(filter: &FilterDto) -> FilterDto {
    let mut out = filter.clone();
    out.tag_mode = if tag_mode_is_any(&filter.tag_mode) { "any".into() } else { "all".into() };
    out.sort = SortKey::parse(&filter.sort).as_str().to_string();
    out
}

/// Canonical tag ids of an item, deduped, in raw tag order. `(title, key)` is
/// passed to `canonicalize_tag` (title first, key as fallback).
pub fn item_canonical_tags(title: &TitleDto) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for raw in &title.tags {
        if let Some(id) = canonicalize_tag(&raw.title, &raw.key) {
            if seen.insert(id) {
                out.push(id.to_string());
            }
        }
    }
    out
}

fn non_empty_upper(value: Option<&str>) -> Option<String> {
    let trimmed = value?.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_uppercase())
    }
}

/// Evaluate one title against a resolved filter (query text is never part of
/// this evaluation).
pub fn evaluate_item(title: &TitleDto, filter: &ResolvedFilter) -> EvaluationDto {
    let mut failed: Vec<String> = Vec::new();
    let mut unknown: Vec<String> = Vec::new();

    let canonical = item_canonical_tags(title);
    let has_raw_tags = !title.tags.is_empty();
    let canonical_set: HashSet<&str> = canonical.iter().map(String::as_str).collect();

    // --- Tags: include / exclude share the "no raw tags at all -> unknown" rule.
    let include_active = !filter.include.is_empty();
    let exclude_active = !filter.exclude.is_empty();
    if include_active || exclude_active {
        if !has_raw_tags {
            unknown.push(UNKNOWN_TAG.to_string());
        } else {
            if include_active {
                let missing: Vec<&String> = filter
                    .include
                    .iter()
                    .filter(|id| !canonical_set.contains(id.as_str()))
                    .collect();
                if filter.tag_mode_any {
                    // "any" fails only when every include tag is missing.
                    if missing.len() == filter.include.len() {
                        for id in missing {
                            failed.push(format!("tag:{id}"));
                        }
                    }
                } else {
                    for id in missing {
                        failed.push(format!("tag:{id}"));
                    }
                }
            }
            for id in &filter.exclude {
                if canonical_set.contains(id.as_str()) {
                    failed.push(format!("tag:!{id}"));
                }
            }
        }
    }

    // --- states (OR inside group)
    if !filter.states.is_empty() {
        match non_empty_upper(title.state.as_deref()) {
            None => unknown.push("state".to_string()),
            Some(value) => {
                if !filter.states.contains(&value) {
                    failed.push("state".to_string());
                }
            }
        }
    }

    // --- types (OR inside group)
    if !filter.types.is_empty() {
        match non_empty_upper(title.content_type.as_deref()) {
            None => unknown.push("type".to_string()),
            Some(value) => {
                if !filter.types.contains(&value) {
                    failed.push("type".to_string());
                }
            }
        }
    }

    // --- contentRatings (OR inside group)
    if !filter.content_ratings.is_empty() {
        match non_empty_upper(title.content_rating.as_deref()) {
            None => unknown.push("contentRating".to_string()),
            Some(value) => {
                if !filter.content_ratings.contains(&value) {
                    failed.push("contentRating".to_string());
                }
            }
        }
    }

    // --- year range (inclusive, item year must be present)
    if filter.year_from.is_some() || filter.year_to.is_some() {
        match title.year {
            None => unknown.push("year".to_string()),
            Some(year) => {
                let below = filter.year_from.is_some_and(|from| year < from);
                let above = filter.year_to.is_some_and(|to| year > to);
                if below || above {
                    failed.push("year".to_string());
                }
            }
        }
    }

    let status = if !failed.is_empty() {
        STATUS_REJECTED
    } else if !unknown.is_empty() {
        STATUS_UNVERIFIED
    } else {
        STATUS_MATCHED
    };

    let mut out_title = title.clone();
    out_title.canonical_tags = Some(canonical);

    EvaluationDto {
        title: out_title,
        status: status.to_string(),
        failed,
        unknown,
    }
}
