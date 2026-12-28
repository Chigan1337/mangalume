//! JSON DTOs shared with the Kotlin layer (docs/CONTRACTS.md).
//!
//! Every struct is `#[serde(default)]`, and list/scalar fields also accept an
//! explicit JSON `null` (falling back to `Default`) so Kotlin can send partial
//! objects without breaking deserialization.

use serde::{Deserialize, Deserializer, Serialize};

/// Deserialize `T`, treating JSON `null` as `T::default()`. Missing fields are
/// still handled by `#[serde(default)]`.
pub fn null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de> + Default,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

/// `RawTagDto`: `{"key":"...","title":"..."}`
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct RawTagDto {
    #[serde(default, deserialize_with = "null_default")]
    pub key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub title: String,
}

/// `TitleDto` (see CONTRACTS.md §1). `year` and `canonicalTags` are optional
/// additions permitted by the contract.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TitleDto {
    #[serde(default, deserialize_with = "null_default")]
    pub key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub source_id: String,
    #[serde(default, deserialize_with = "null_default")]
    pub source_name: String,
    #[serde(default, deserialize_with = "null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "null_default")]
    pub alt_titles: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub url: String,
    #[serde(default, deserialize_with = "null_default")]
    pub public_url: String,
    #[serde(default, deserialize_with = "null_default")]
    pub rating: f32,
    #[serde(default)]
    pub content_rating: Option<String>,
    #[serde(default)]
    pub content_type: Option<String>,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub large_cover_url: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub tags: Vec<RawTagDto>,
    #[serde(default)]
    pub state: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub authors: Vec<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub chapter_count: i32,
    #[serde(default, deserialize_with = "null_default")]
    pub updated_at: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub source_order: i32,
    #[serde(default)]
    pub year: Option<i32>,
    /// Populated by `filter.evaluate`; omitted everywhere else.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub canonical_tags: Option<Vec<String>>,
}

/// `ChapterDto`
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ChapterDto {
    #[serde(default, deserialize_with = "null_default")]
    pub key: String,
    #[serde(default, deserialize_with = "null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "null_default")]
    pub source_id: String,
    #[serde(default, deserialize_with = "null_default")]
    pub title: String,
    #[serde(default, deserialize_with = "null_default")]
    pub number: f64,
    #[serde(default, deserialize_with = "null_default")]
    pub volume: i32,
    #[serde(default, deserialize_with = "null_default")]
    pub url: String,
    #[serde(default)]
    pub scanlator: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub upload_date: i64,
    #[serde(default)]
    pub branch: Option<String>,
}

/// `FilterDto`. Defaults: `tagMode = "all"`, `sort = "relevance"`, everything
/// else empty / `None`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct FilterDto {
    #[serde(default, deserialize_with = "null_default")]
    pub include_tags: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub exclude_tags: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub tag_mode: String,
    #[serde(default, deserialize_with = "null_default")]
    pub states: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub types: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub content_ratings: Vec<String>,
    #[serde(default)]
    pub year_from: Option<i32>,
    #[serde(default)]
    pub year_to: Option<i32>,
    #[serde(default, deserialize_with = "null_default")]
    pub sort: String,
}

impl Default for FilterDto {
    fn default() -> Self {
        Self {
            include_tags: Vec::new(),
            exclude_tags: Vec::new(),
            tag_mode: "all".to_string(),
            states: Vec::new(),
            types: Vec::new(),
            content_ratings: Vec::new(),
            year_from: None,
            year_to: None,
            sort: "relevance".to_string(),
        }
    }
}

/// `SavedSearchDto`
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SavedSearchDto {
    #[serde(default, deserialize_with = "null_default")]
    pub id: String,
    #[serde(default, deserialize_with = "null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "null_default")]
    pub query: String,
    #[serde(default, deserialize_with = "null_default")]
    pub filter: FilterDto,
    #[serde(default, deserialize_with = "null_default")]
    pub created_at: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub updated_at: i64,
}

/// Entry of `history.list`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryItemDto {
    pub title: TitleDto,
    pub chapter: ChapterDto,
    pub page: i64,
    pub total_pages: i64,
    pub finished: bool,
    pub read_at: i64,
    pub updated_at: i64,
}

/// Entry of `filter.evaluate`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EvaluationDto {
    pub title: TitleDto,
    /// `matched` | `rejected` | `unverified`
    pub status: String,
    pub failed: Vec<String>,
    pub unknown: Vec<String>,
}
