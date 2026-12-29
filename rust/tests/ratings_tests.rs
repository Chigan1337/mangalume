//! v0.3.0: cross-source rating aggregation (`ratings.aggregate`).
//!
//! Contract: docs/CONTRACTS.md §7. Rules under test: name normalization,
//! alt-title matching, author disambiguation, 0..1 → 0..10 scale, per-source
//! dedupe, invalid/zero exclusion, own-rating inclusion/override, batching
//! and cache invalidation after `catalog.index`.

mod common;

use common::{title, TestCore};
use mangalume_core::ratings::MAX_BATCH_TITLES;
use serde_json::{json, Value};

fn rated(
    key: &str,
    name: &str,
    rating: f64,
    authors: &[&str],
    alt_titles: &[&str],
    source_name: &str,
) -> Value {
    let mut t = title(key, name);
    t["rating"] = json!(rating);
    t["authors"] = json!(authors);
    t["altTitles"] = json!(alt_titles);
    t["sourceName"] = json!(source_name);
    t
}

fn index(t: &TestCore, titles: &[Value]) {
    let data = t.ok("catalog.index", json!({ "titles": titles }));
    assert_eq!(data["indexed"].as_u64().unwrap() as usize, titles.len());
}

fn agg_one(t: &TestCore, query: Value) -> Value {
    let data = t.ok("ratings.aggregate", json!({ "titles": [query] }));
    let items = data["items"].as_array().expect("items array");
    assert_eq!(items.len(), 1);
    items[0].clone()
}

// ---------------------------------------------------------------------------
// Averaging & response shape
// ---------------------------------------------------------------------------

#[test]
fn averages_ratings_across_sources_with_breakdown() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Ван Пис", 0.9, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Ван пис!", 0.84, &[], &[], "ZenManga"),
            rated("DESUME:3", "ВАН ПИС", 0.96, &[], &[], "Desume"),
        ],
    );

    let item = agg_one(
        &t,
        json!({
            "key": "READMANGA_RU:1",
            "title": "Ван Пис",
            "sourceId": "READMANGA_RU",
            "sourceName": "ReadManga",
            "rating": 0.9
        }),
    );

    assert_eq!(item["key"], "READMANGA_RU:1");
    assert_eq!(item["average"], json!(9.0));
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["min"], json!(8.4));
    assert_eq!(item["max"], json!(9.6));
    // Sorted by rating desc; each source contributes once with its own name.
    assert_eq!(
        item["sources"],
        json!([
            { "key": "DESUME:3", "sourceId": "DESUME", "sourceName": "Desume", "rating": 9.6 },
            { "key": "READMANGA_RU:1", "sourceId": "READMANGA_RU", "sourceName": "ReadManga", "rating": 9.0 },
            { "key": "ZENMANGA:2", "sourceId": "ZENMANGA", "sourceName": "ZenManga", "rating": 8.4 },
        ])
    );
}

#[test]
fn rounds_average_to_two_decimals() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Тайтл", 0.85, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Тайтл", 0.86, &[], &[], "ZenManga"),
            rated("DESUME:3", "Тайтл", 0.86, &[], &[], "Desume"),
        ],
    );
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Тайтл", "rating": 0.85 }),
    );
    assert_eq!(item["average"], json!(8.57));
    assert_eq!(item["min"], json!(8.5));
    assert_eq!(item["max"], json!(8.6));
    assert_eq!(item["count"], json!(3));
}

#[test]
fn normalizes_yo_case_punctuation_and_whitespace() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated(
                "READMANGA_RU:1",
                "  Ёжик в тумане ",
                0.7,
                &[],
                &[],
                "ReadManga",
            ),
            rated("ZENMANGA:2", "ЕЖИК В ТУМАНЕ!!!", 0.9, &[], &[], "ZenManga"),
            // Bare trailing numbers are not volume markers: this is a different name.
            rated("DESUME:3", "Ёжик в тумане 2", 1.0, &[], &[], "Desume"),
        ],
    );
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "ёжик в тумане", "rating": 0.7 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.0));
    assert_eq!(item["min"], json!(7.0));
    assert_eq!(item["max"], json!(9.0));
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["ZENMANGA", "READMANGA_RU"]);
}

// ---------------------------------------------------------------------------
// Volume / part markers (v0.3.2 data quality)
// ---------------------------------------------------------------------------

#[test]
fn volume_markers_do_not_split_the_same_title_across_sources() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Ван Пис. Том 5", 0.9, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Ван Пис", 0.8, &[], &[], "ZenManga"),
            rated("DESUME:3", "Ван Пис, Том 12", 0.7, &[], &[], "Desume"),
            rated("SELFMANGA:4", "Ван Пис 2", 0.5, &[], &[], "SelfManga"),
        ],
    );

    // A query with a trailing volume marker matches plain and marked variants alike;
    // «Ван Пис 2» (bare number) stays separate.
    let item = agg_one(
        &t,
        json!({
            "key": "READMANGA_RU:1", "title": "Ван Пис. Том 5",
            "sourceId": "READMANGA_RU", "rating": 0.9
        }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.0));
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["READMANGA_RU", "ZENMANGA", "DESUME"]);

    // A plain query finds the marked series too.
    let item = agg_one(
        &t,
        json!({ "key": "ZENMANGA:2", "title": "Ван Пис", "sourceId": "ZENMANGA", "rating": 0.8 }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.0));

    // Bare trailing numbers are not volume markers.
    let item = agg_one(&t, json!({ "key": "ZENMANGA:9", "title": "Ван Пис 2" }));
    assert_eq!(item["count"], json!(1));
    assert_eq!(item["average"], json!(5.0));
    assert_eq!(item["sources"][0]["key"], "SELFMANGA:4");
}

#[test]
fn english_volume_markers_normalize_in_primary_and_alt_titles() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("XCOMIC_RU:x1", "Berserk Vol. 3", 0.9, &[], &[], "XComic"),
            rated(
                "READMANGA_RU:r1",
                "Берсерк",
                0.8,
                &[],
                &["Berserk, Volume 5"],
                "ReadManga",
            ),
            rated("ZENMANGA:z1", "Berserk", 0.7, &[], &[], "ZenManga"),
            rated("SELFMANGA:s1", "Berserk 2", 0.5, &[], &[], "SelfManga"),
            rated("DESUME:d1", "Berserk", 0.6, &[], &[], "Desume"),
        ],
    );

    // «Berserk Vol. 3», alt «Berserk, Volume 5» and «Berserk» all normalize to «berserk».
    let item = agg_one(
        &t,
        json!({ "key": "XCOMIC_RU:x1", "title": "Berserk", "sourceId": "XCOMIC_RU", "rating": 0.9 }),
    );
    assert_eq!(item["count"], json!(4));
    assert_eq!(item["average"], json!(7.5)); // (9.0 + 8.0 + 7.0 + 6.0) / 4
    assert!(item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .all(|s| s["sourceId"] != "SELFMANGA"));

    // «Berserk 2» is a different title: a bare trailing number is not a volume marker.
    let item = agg_one(
        &t,
        json!({ "key": "SELFMANGA:s1", "title": "Berserk 2", "sourceId": "SELFMANGA", "rating": 0.5 }),
    );
    assert_eq!(item["count"], json!(1));
    assert_eq!(item["average"], json!(5.0));
    assert_eq!(item["sources"][0]["key"], "SELFMANGA:s1");
}

#[test]
fn marker_only_titles_are_not_emptied_or_merged() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Том 5", 0.8, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Том 5", 0.9, &[], &[], "ZenManga"),
            rated("DESUME:3", "Vol. 5", 0.7, &[], &[], "Desume"),
        ],
    );

    // «Том 5» keeps its normalized name instead of becoming empty, and does not merge with «Vol. 5».
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Том 5", "sourceId": "READMANGA_RU", "rating": 0.8 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.5));

    let item = agg_one(
        &t,
        json!({ "key": "DESUME:3", "title": "Vol. 5", "sourceId": "DESUME", "rating": 0.7 }),
    );
    assert_eq!(item["count"], json!(1));
    assert_eq!(item["average"], json!(7.0));
    assert_eq!(item["sources"][0]["key"], "DESUME:3");
}

// ---------------------------------------------------------------------------
// Alt titles & authors
// ---------------------------------------------------------------------------

#[test]
fn matches_across_languages_through_alt_titles() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("XCOMIC_RU:x1", "Jujutsu Kaisen", 0.8, &[], &[], "XComic"),
            rated(
                "ZENMANGA:z1",
                "Магическая битва",
                0.9,
                &[],
                &["Jujutsu Kaisen", "呪術廻戦"],
                "ZenManga",
            ),
            rated(
                "READMANGA_RU:r1",
                "Магическая битва",
                0.96,
                &["Акутами Гэгэ"],
                &["Jujutsu Kaisen"],
                "ReadManga",
            ),
            // Different name, only shares a prefix: must stay separate.
            rated(
                "TOMILOLIB:t1",
                "Магическая битва: Модуль",
                1.0,
                &[],
                &["Jujutsu Kaisen Modulo"],
                "TomiloLib",
            ),
        ],
    );

    // English query without alt titles finds the RU titles whose alt list contains it.
    let item = agg_one(
        &t,
        json!({ "key": "XCOMIC_RU:x1", "title": "Jujutsu Kaisen", "sourceId": "XCOMIC_RU", "rating": 0.8 }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.87));
    assert_eq!(item["min"], json!(8.0));
    assert_eq!(item["max"], json!(9.6));

    // Query with its own alt titles finds the same three sources.
    let item = agg_one(
        &t,
        json!({
            "key": "ZENMANGA:z1",
            "title": "Магическая битва",
            "altTitles": ["Jujutsu Kaisen"],
            "sourceId": "ZENMANGA",
            "rating": 0.9
        }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.87));

    // Without alt titles only the two same-language primary titles match.
    let item = agg_one(
        &t,
        json!({ "key": "ZENMANGA:z1", "title": "Магическая битва", "sourceId": "ZENMANGA", "rating": 0.9 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(9.3));
    assert_eq!(item["min"], json!(9.0));
    assert_eq!(item["max"], json!(9.6));
}

#[test]
fn authors_disambiguate_same_title_and_word_order_is_ignored() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated(
                "READMANGA_RU:a",
                "Спаситель",
                0.9,
                &["Oda Eiichiro"],
                &[],
                "ReadManga",
            ),
            rated(
                "SELFMANGA:b",
                "Спаситель",
                0.7,
                &["Akimichi Taro"],
                &[],
                "SelfManga",
            ),
            rated("ZENMANGA:c", "Спаситель", 0.8, &[], &[], "ZenManga"),
        ],
    );

    // Author tokens overlap regardless of word order; the authorless source is compatible with anything.
    let item = agg_one(
        &t,
        json!({
            "key": "READMANGA_RU:a", "title": "Спаситель", "authors": ["Eiichiro Oda"],
            "sourceId": "READMANGA_RU", "rating": 0.9
        }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.5));
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["READMANGA_RU", "ZENMANGA"]);

    // The other author gets its own pair (with the authorless source), not READMANGA.
    let item = agg_one(
        &t,
        json!({
            "key": "SELFMANGA:b", "title": "Спаситель", "authors": ["Akimichi Taro"],
            "sourceId": "SELFMANGA", "rating": 0.7
        }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(7.5));
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["ZENMANGA", "SELFMANGA"]);

    // No query authors → nothing to contradict → all three sources.
    let item = agg_one(
        &t,
        json!({ "key": "ZENMANGA:c", "title": "Спаситель", "sourceId": "ZENMANGA", "rating": 0.8 }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.0));

    // Author strings with only short tokens (initials/particles) carry no author signal.
    let item = agg_one(
        &t,
        json!({ "key": "REMANGA:q", "title": "Спаситель", "authors": ["Ли Ён"], "sourceId": "REMANGA" }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.0));
}

#[test]
fn authors_match_across_cyrillic_and_latin_spellings() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated(
                "READMANGA_RU:r1",
                "Магическая битва",
                0.91,
                &["Акутами Гэгэ"],
                &["Jujutsu Kaisen"],
                "ReadManga",
            ),
            rated(
                "XCOMIC_RU:x1",
                "Jujutsu Kaisen",
                0.886,
                &["Gege Akutami"],
                &[],
                "XComic",
            ),
            // Same title/alt, but a different author: excluded by the author check.
            rated(
                "SELFMANGA:s1",
                "Магическая битва",
                0.5,
                &["Иванов Иван"],
                &["Jujutsu Kaisen"],
                "SelfManga",
            ),
        ],
    );
    let item = agg_one(
        &t,
        json!({
            "key": "READMANGA_RU:r1",
            "title": "Магическая битва",
            "altTitles": ["Jujutsu Kaisen"],
            "authors": ["Акутами Гэгэ"],
            "sourceId": "READMANGA_RU",
            "rating": 0.91
        }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.98)); // (9.1 + 8.86) / 2
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["READMANGA_RU", "XCOMIC_RU"]);
}

// ---------------------------------------------------------------------------
// Scale, dedupe, invalid ratings
// ---------------------------------------------------------------------------

#[test]
fn normalizes_zero_to_one_and_zero_to_ten_scales() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Тайтл", 0.87, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Тайтл", 8.7, &[], &[], "ZenManga"),
            rated("SEIMANGA:3", "Тайтл", 1.0, &[], &[], "SeiManga"),
            rated("REMANGA:4", "Тайтл", 0.1, &[], &[], "ReManga"),
        ],
    );
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Тайтл", "rating": 0.87 }),
    );
    // 0.87→8.7, 8.7→8.7, 1.0→10.0, 0.1→1.0
    assert_eq!(item["count"], json!(4));
    assert_eq!(item["average"], json!(7.1));
    assert_eq!(item["min"], json!(1.0));
    assert_eq!(item["max"], json!(10.0));
    assert_eq!(
        item["sources"],
        json!([
            { "key": "SEIMANGA:3", "sourceId": "SEIMANGA", "sourceName": "SeiManga", "rating": 10.0 },
            { "key": "READMANGA_RU:1", "sourceId": "READMANGA_RU", "sourceName": "ReadManga", "rating": 8.7 },
            { "key": "ZENMANGA:2", "sourceId": "ZENMANGA", "sourceName": "ZenManga", "rating": 8.7 },
            { "key": "REMANGA:4", "sourceId": "REMANGA", "sourceName": "ReManga", "rating": 1.0 },
        ])
    );
}

#[test]
fn dedupes_same_source_and_prefers_highest_or_query_key() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("ZENMANGA:z_low", "Ветролом", 0.95, &[], &[], "ZenManga"),
            rated("ZENMANGA:z_high", "Ветролом", 0.97, &[], &[], "ZenManga"),
            rated("DESUME:d1", "Ветролом", 0.9, &[], &[], "Desume"),
        ],
    );

    // No key match in the query (other source): ZENMANGA contributes once — the highest rating.
    let item = agg_one(
        &t,
        json!({ "key": "DESUME:d1", "title": "Ветролом", "sourceId": "DESUME", "rating": 0.9 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(9.35));
    assert_eq!(
        item["sources"],
        json!([
            { "key": "ZENMANGA:z_high", "sourceId": "ZENMANGA", "sourceName": "ZenManga", "rating": 9.7 },
            { "key": "DESUME:d1", "sourceId": "DESUME", "sourceName": "Desume", "rating": 9.0 },
        ])
    );

    // Query from the lower-rated ZENMANGA entry: its own key/rating represent ZENMANGA.
    let item = agg_one(
        &t,
        json!({ "key": "ZENMANGA:z_low", "title": "Ветролом", "sourceId": "ZENMANGA", "rating": 0.95 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(9.25));
    assert_eq!(item["sources"][0]["key"], "ZENMANGA:z_low");
    assert_eq!(item["sources"][0]["rating"], json!(9.5));
}

#[test]
fn excludes_zero_negative_and_out_of_range_ratings() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:a", "Берсерк", 0.0, &[], &[], "ReadManga"),
            rated("ZENMANGA:b", "Берсерк", 1.0, &[], &[], "ZenManga"),
            rated("REMANGA:c", "Берсерк", -1.0, &[], &[], "ReManga"),
            rated("SELFMANGA:d", "Берсерк", 12.5, &[], &[], "SelfManga"),
            rated("DESUME:e", "Берсерк", 0.8, &[], &[], "Desume"),
        ],
    );

    // Invalid own ratings (-1, 0, 55) are ignored: only the two valid catalog ratings remain.
    for (key, rating) in [
        ("REMANGA:c", -1.0),
        ("SELFMANGA:d", 0.0),
        ("READMANGA_RU:a", 55.0),
    ] {
        let item = agg_one(
            &t,
            json!({ "key": key, "title": "Берсерк", "sourceId": key.split(':').next().unwrap(), "rating": rating }),
        );
        assert_eq!(item["count"], json!(2), "query {key} rating {rating}");
        assert_eq!(item["average"], json!(9.0));
        assert_eq!(item["min"], json!(8.0));
        assert_eq!(item["max"], json!(10.0));
        let source_ids: Vec<&str> = item["sources"]
            .as_array()
            .unwrap()
            .iter()
            .map(|s| s["sourceId"].as_str().unwrap())
            .collect();
        assert_eq!(source_ids, vec!["ZENMANGA", "DESUME"]);
        // None of the invalid entries made it into the breakdown.
        assert!(item["sources"]
            .as_array()
            .unwrap()
            .iter()
            .all(|s| s["sourceId"] != "SELFMANGA"));
        assert!(item["sources"]
            .as_array()
            .unwrap()
            .iter()
            .all(|s| s["sourceId"] != "REMANGA"));
    }
}

// ---------------------------------------------------------------------------
// Own rating & unknown titles
// ---------------------------------------------------------------------------

#[test]
fn own_rating_is_added_for_unindexed_source_and_overrides_stale_value() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Тайтл", 0.8, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Тайтл", 0.9, &[], &[], "ZenManga"),
        ],
    );

    // Source not in the catalog: its live rating is added as one more source.
    let item = agg_one(
        &t,
        json!({
            "key": "REMANGA:42", "title": "Тайтл", "sourceId": "REMANGA", "sourceName": "Remanga", "rating": 0.95
        }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.83));
    assert_eq!(item["min"], json!(8.0));
    assert_eq!(item["max"], json!(9.5));
    assert_eq!(
        item["sources"][0],
        json!({ "key": "REMANGA:42", "sourceId": "REMANGA", "sourceName": "Remanga", "rating": 9.5 })
    );

    // Fresh live rating replaces the stale catalog value of the same source/key.
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Тайтл", "sourceId": "READMANGA_RU", "rating": 0.7 }),
    );
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.0));
    assert_eq!(
        item["sources"],
        json!([
            { "key": "ZENMANGA:2", "sourceId": "ZENMANGA", "sourceName": "ZenManga", "rating": 9.0 },
            { "key": "READMANGA_RU:1", "sourceId": "READMANGA_RU", "sourceName": "ReadManga", "rating": 7.0 },
        ])
    );

    // No sourceId: falls back to the key prefix; rating 8.5 is already 0..10.
    let item = agg_one(
        &t,
        json!({ "key": "XCOMIC_RU:77", "title": "Тайтл", "rating": 8.5 }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.5));
    let xcomic = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .find(|s| s["sourceId"] == "XCOMIC_RU")
        .expect("XCOMIC_RU entry");
    assert_eq!(xcomic["key"], "XCOMIC_RU:77");
    assert_eq!(xcomic["sourceName"], "XCOMIC_RU");
    assert_eq!(xcomic["rating"], json!(8.5));
}

#[test]
fn unknown_title_returns_empty_aggregate() {
    let t = TestCore::new();
    index(
        &t,
        &[rated(
            "READMANGA_RU:1",
            "Известный тайтл",
            0.9,
            &[],
            &[],
            "ReadManga",
        )],
    );

    // Unknown title, no own rating → count 0 and nulls.
    let item = agg_one(
        &t,
        json!({ "key": "XCOMIC_RU:1", "title": "Несуществующий тайтл", "rating": 0.0 }),
    );
    assert_eq!(
        item,
        json!({
            "key": "XCOMIC_RU:1",
            "average": null,
            "count": 0,
            "min": null,
            "max": null,
            "sources": []
        })
    );

    // Empty title without rating → also empty.
    let item = agg_one(&t, json!({ "key": "XCOMIC_RU:2", "title": "  !!! " }));
    assert_eq!(item["count"], json!(0));
    assert_eq!(item["average"], Value::Null);

    // Unknown title but a valid own rating → the single source is the title itself.
    let item = agg_one(
        &t,
        json!({ "key": "XCOMIC_RU:3", "title": "Несуществующий тайтл", "rating": 0.85 }),
    );
    assert_eq!(item["count"], json!(1));
    assert_eq!(item["average"], json!(8.5));
    assert_eq!(item["min"], json!(8.5));
    assert_eq!(item["max"], json!(8.5));
    assert_eq!(
        item["sources"],
        json!([{ "key": "XCOMIC_RU:3", "sourceId": "XCOMIC_RU", "sourceName": "XCOMIC_RU", "rating": 8.5 }])
    );
}

// ---------------------------------------------------------------------------
// Batch, limits, cache invalidation
// ---------------------------------------------------------------------------

#[test]
fn batch_returns_items_in_order_and_enforces_limit() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Первый", 0.8, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Первый", 0.9, &[], &[], "ZenManga"),
            rated("READMANGA_RU:3", "Второй", 0.7, &[], &[], "ReadManga"),
        ],
    );

    let data = t.ok(
        "ratings.aggregate",
        json!({
            "titles": [
                { "key": "SELFMANGA:k1", "title": "Первый", "sourceId": "SELFMANGA", "rating": 0.85 },
                { "key": "k2", "title": "Неизвестно", "rating": 0.0 },
                { "key": "REMANGA:k3", "title": "Второй", "sourceId": "REMANGA", "rating": 0.7 }
            ]
        }),
    );
    let items = data["items"].as_array().unwrap();
    assert_eq!(items.len(), 3);
    // SELFMANGA adds its live 8.5 to READMANGA 8.0 and ZENMANGA 9.0 → 25.5 / 3 = 8.5.
    assert_eq!(items[0]["key"], "SELFMANGA:k1");
    assert_eq!(items[0]["count"], json!(3));
    assert_eq!(items[0]["average"], json!(8.5));
    assert_eq!(items[0]["min"], json!(8.0));
    assert_eq!(items[0]["max"], json!(9.0));
    assert_eq!(items[1]["key"], "k2");
    assert_eq!(items[1]["count"], json!(0));
    assert_eq!(items[1]["average"], Value::Null);
    // REMANGA adds 7.0 next to the catalog READMANGA 7.0 → 7.0 over two sources.
    assert_eq!(items[2]["key"], "REMANGA:k3");
    assert_eq!(items[2]["count"], json!(2));
    assert_eq!(items[2]["average"], json!(7.0));

    // Empty / missing / null params → empty items.
    assert_eq!(t.ok("ratings.aggregate", json!({})), json!({ "items": [] }));
    assert_eq!(
        t.ok("ratings.aggregate", json!(null)),
        json!({ "items": [] })
    );
    assert_eq!(
        t.ok("ratings.aggregate", json!({ "titles": null })),
        json!({ "items": [] })
    );

    // Limit: exactly MAX is fine, MAX + 1 is an error envelope.
    let ok_batch: Vec<Value> = (0..MAX_BATCH_TITLES)
        .map(|i| json!({ "key": format!("k{i}"), "title": format!("Тайтл {i}") }))
        .collect();
    let data = t.ok("ratings.aggregate", json!({ "titles": ok_batch }));
    assert_eq!(data["items"].as_array().unwrap().len(), MAX_BATCH_TITLES);

    let too_many: Vec<Value> = (0..=MAX_BATCH_TITLES)
        .map(|i| json!({ "key": format!("k{i}"), "title": format!("Тайтл {i}") }))
        .collect();
    let error = t.err("ratings.aggregate", json!({ "titles": too_many }));
    assert!(
        error.contains(&MAX_BATCH_TITLES.to_string()),
        "error should name the limit: {error}"
    );
}

#[test]
fn catalog_index_invalidates_cached_rating_index() {
    let t = TestCore::new();
    index(
        &t,
        &[
            rated("READMANGA_RU:1", "Кэш", 0.8, &[], &[], "ReadManga"),
            rated("ZENMANGA:2", "Кэш", 0.9, &[], &[], "ZenManga"),
        ],
    );
    let query = json!({ "key": "READMANGA_RU:1", "title": "Кэш", "sourceId": "READMANGA_RU", "rating": 0.8 });

    // First call builds the cache: 8.0 & 9.0.
    let item = agg_one(&t, query.clone());
    assert_eq!(item["average"], json!(8.5));
    assert_eq!(item["count"], json!(2));

    // Update a rating → cache must be rebuilt; the fresh own rating (raw 1.0 only if passed) is not sent here.
    index(
        &t,
        &[rated("READMANGA_RU:1", "Кэш", 1.0, &[], &[], "ReadManga")],
    );
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Кэш", "sourceId": "READMANGA_RU", "rating": 1.0 }),
    );
    assert_eq!(item["average"], json!(9.5));
    assert_eq!(item["count"], json!(2));

    // New series in another source → count grows.
    index(&t, &[rated("DESUME:3", "Кэш", 0.7, &[], &[], "Desume")]);
    let item = agg_one(
        &t,
        json!({ "key": "READMANGA_RU:1", "title": "Кэш", "sourceId": "READMANGA_RU", "rating": 1.0 }),
    );
    assert_eq!(item["count"], json!(3));
    assert_eq!(item["average"], json!(8.67)); // (10.0 + 9.0 + 7.0) / 3 = 8.666…
    assert_eq!(item["min"], json!(7.0));
    assert_eq!(item["max"], json!(10.0));

    // Renaming a series updates its aliases: the old name no longer matches it.
    index(
        &t,
        &[rated("ZENMANGA:2", "Другое имя", 0.9, &[], &[], "ZenManga")],
    );
    let query = json!({ "key": "READMANGA_RU:1", "title": "Кэш", "sourceId": "READMANGA_RU", "rating": 1.0 });
    let item = agg_one(&t, query);
    assert_eq!(item["count"], json!(2));
    assert_eq!(item["average"], json!(8.5)); // READMANGA 10.0 + DESUME 7.0
    let source_ids: Vec<&str> = item["sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|s| s["sourceId"].as_str().unwrap())
        .collect();
    assert_eq!(source_ids, vec!["READMANGA_RU", "DESUME"]);
}
