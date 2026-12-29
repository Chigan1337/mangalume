//! `catalog.index` / `catalog.search` tests: FTS5, safe query handling, LIKE
//! fallback, sorting, strict filter semantics and consistency with
//! `filter.evaluate`.

mod common;

use std::collections::BTreeSet;

use common::{item_keys, tag, title, TestCore};
use serde_json::{json, Value};

/// Eight titles covering canonical/unknown/empty tags, states, types,
/// content ratings, years, alt titles, authors and Cyrillic text.
///
///  key    title                  rating updated  state     type    rating      year  tags
///  SRC:a  Isekai Chef            4.0    1000     ONGOING   MANGA   SAFE        2020  isekai, fantasy
///  SRC:b  Fantasy Guild          3.0    2000     FINISHED  MANHWA  SUGGESTIVE  2018  fantasy, adventure
///  SRC:c  Isekai Farm            5.0    3000     ONGOING   MANGA   SAFE        2021  isekai
///  SRC:d  Space Detectives       3.5    1500     ONGOING   MANGA   SUGGESTIVE  2019  sci-fi, detective
///  SRC:e  No Tags Title          2.0    500      null      null    null        null  (none)
///  SRC:f  Гарем в академии       4.5    2500     PAUSED    MANHWA  ADULT       2022  harem, isekai, fantasy
///  SRC:g  Fantasy Isekai Tales   2.5    3500     ONGOING   MANGA   SAFE        2017  isekai, fantasy, action
///  SRC:h  Weird Tags Only        1.0    400      ONGOING   MANGA   SAFE        2020  (unknown raw tag)
fn fixture() -> Vec<Value> {
    let mut a = title("SRC:a", "Isekai Chef");
    a["altTitles"] = json!(["Повар в другом мире"]);
    a["authors"] = json!(["Aiko Tanaka"]);
    a["description"] = json!("Cooking in another world");
    a["rating"] = json!(4.0);
    a["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]);
    a["state"] = json!("ONGOING");
    a["contentType"] = json!("MANGA");
    a["contentRating"] = json!("SAFE");
    a["year"] = json!(2020);
    a["updatedAt"] = json!(1000);
    a["chapterCount"] = json!(10);

    let mut b = title("SRC:b", "Fantasy Guild");
    b["altTitles"] = json!(["Гильдия фэнтези"]);
    b["authors"] = json!(["Boris"]);
    b["description"] = json!("A guild story in a café");
    b["rating"] = json!(3.0);
    b["tags"] = json!([tag("Fantasy", "fantasy"), tag("Adventure", "adventure")]);
    b["state"] = json!("FINISHED");
    b["contentType"] = json!("MANHWA");
    b["contentRating"] = json!("SUGGESTIVE");
    b["year"] = json!(2018);
    b["updatedAt"] = json!(2000);

    let mut c = title("SRC:c", "Isekai Farm");
    c["altTitles"] = json!(["Ферма в исекае"]);
    c["authors"] = json!(["Cyril"]);
    c["description"] = json!("Farming life");
    c["rating"] = json!(5.0);
    c["tags"] = json!([tag("Isekai", "isekai")]);
    c["state"] = json!("ONGOING");
    c["contentType"] = json!("MANGA");
    c["contentRating"] = json!("SAFE");
    c["year"] = json!(2021);
    c["updatedAt"] = json!(3000);

    let mut d = title("SRC:d", "Space Detectives");
    d["altTitles"] = json!(["Космические детективы"]);
    d["authors"] = json!(["Dana"]);
    d["description"] = json!("Mystery in space, приключения");
    d["rating"] = json!(3.5);
    d["tags"] = json!([tag("Sci-Fi", "sci-fi"), tag("Detective", "detective")]);
    d["state"] = json!("ONGOING");
    d["contentType"] = json!("MANGA");
    d["contentRating"] = json!("SUGGESTIVE");
    d["year"] = json!(2019);
    d["updatedAt"] = json!(1500);

    let mut e = title("SRC:e", "No Tags Title");
    e["description"] = json!("Untagged");
    e["rating"] = json!(2.0);
    e["tags"] = json!([]);
    e["state"] = Value::Null;
    e["contentType"] = Value::Null;
    e["contentRating"] = Value::Null;
    e["year"] = Value::Null;
    e["updatedAt"] = json!(500);

    let mut f = title("SRC:f", "Гарем в академии");
    f["altTitles"] = json!(["Harem Academy", "Академия гарема"]);
    f["authors"] = json!(["Елена"]);
    f["description"] = json!("Русское название");
    f["rating"] = json!(4.5);
    f["tags"] = json!([tag("Harem", "harem"), tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]);
    f["state"] = json!("PAUSED");
    f["contentType"] = json!("MANHWA");
    f["contentRating"] = json!("ADULT");
    f["year"] = json!(2022);
    f["updatedAt"] = json!(2500);

    let mut g = title("SRC:g", "Fantasy Isekai Tales");
    g["authors"] = json!(["Gleb"]);
    g["description"] = Value::Null;
    g["rating"] = json!(2.5);
    g["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy"), tag("Action", "action")]);
    g["state"] = json!("ONGOING");
    g["contentType"] = json!("MANGA");
    g["contentRating"] = json!("SAFE");
    g["year"] = json!(2017);
    g["updatedAt"] = json!(3500);

    let mut h = title("SRC:h", "Weird Tags Only");
    h["description"] = json!("only unknown tags");
    h["rating"] = json!(1.0);
    h["tags"] = json!([tag("Совсем Неизвестный", "unknown")]);
    h["state"] = json!("ONGOING");
    h["contentType"] = json!("MANGA");
    h["contentRating"] = json!("SAFE");
    h["year"] = json!(2020);
    h["updatedAt"] = json!(400);

    vec![a, b, c, d, e, f, g, h]
}

fn indexed_core() -> TestCore {
    let t = TestCore::new();
    let data = t.ok("catalog.index", json!({ "titles": fixture() }));
    assert_eq!(data, json!({"indexed": 8}));
    t
}

fn search(t: &TestCore, query: &str, filter: Value, limit: Option<i64>) -> Value {
    let mut params = json!({"query": query, "filter": filter});
    if let Some(limit) = limit {
        params["limit"] = json!(limit);
    }
    t.ok("catalog.search", params)
}

fn search_keys(t: &TestCore, query: &str, filter: Value) -> Vec<String> {
    item_keys(&search(t, query, filter, None))
}

fn set_of(keys: &[String]) -> BTreeSet<String> {
    keys.iter().cloned().collect()
}

// ---------------------------------------------------------------------------
// Index & empty query
// ---------------------------------------------------------------------------

#[test]
fn empty_query_lists_everything_with_sorting_limit_and_totals() {
    let t = indexed_core();

    // Default sort "relevance" with empty query == popularity: rating desc, title.
    let data = search(&t, "", json!({}), None);
    assert_eq!(data["total"], 8);
    assert_eq!(data["indexSize"], 8);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:f", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:e", "SRC:h"]);

    // DTO fields round-trip through the index (rating is a JSON number, arrays, year).
    let a = data["items"].as_array().unwrap().iter().find(|i| i["key"] == "SRC:a").unwrap();
    assert_eq!(a["title"], "Isekai Chef");
    assert_eq!(a["rating"], 4.0);
    assert_eq!(a["altTitles"], json!(["Повар в другом мире"]));
    assert_eq!(a["tags"], json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]));
    assert_eq!(a["year"], 2020);
    assert_eq!(a["chapterCount"], 10);
    assert_eq!(a["updatedAt"], 1000);
    assert!(a.get("canonicalTags").is_none());

    // Missing / null params: empty query, default filter, default limit 100.
    let default_params = t.ok("catalog.search", json!({}));
    assert_eq!(default_params["total"], 8);
    assert_eq!(default_params["items"].as_array().unwrap().len(), 8);
    let null_params = t.ok("catalog.search", json!({"query": null, "filter": null, "limit": null}));
    assert_eq!(null_params["total"], 8);
    let whitespace = search(&t, "   \t\n ", json!({}), None);
    assert_eq!(whitespace["total"], 8);

    // limit: items truncated, total/indexSize not.
    let limited = search(&t, "", json!({}), Some(3));
    assert_eq!(item_keys(&limited), vec!["SRC:c", "SRC:f", "SRC:a"]);
    assert_eq!(limited["total"], 8);
    assert_eq!(limited["indexSize"], 8);
    let zero = search(&t, "", json!({}), Some(0));
    assert_eq!(zero["items"], json!([]));
    assert_eq!(zero["total"], 8);

    // Sorts.
    assert_eq!(
        search_keys(&t, "", json!({"sort": "rating"})),
        vec!["SRC:c", "SRC:f", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:e", "SRC:h"]
    );
    assert_eq!(
        search_keys(&t, "", json!({"sort": "popularity"})),
        vec!["SRC:c", "SRC:f", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:e", "SRC:h"]
    );
    assert_eq!(
        search_keys(&t, "", json!({"sort": "updated"})),
        vec!["SRC:g", "SRC:c", "SRC:f", "SRC:b", "SRC:d", "SRC:a", "SRC:e", "SRC:h"]
    );
    // All rows were indexed in one call (same indexedAt) -> newest falls back to updatedAt.
    assert_eq!(
        search_keys(&t, "", json!({"sort": "newest"})),
        vec!["SRC:g", "SRC:c", "SRC:f", "SRC:b", "SRC:d", "SRC:a", "SRC:e", "SRC:h"]
    );
    assert_eq!(
        search_keys(&t, "", json!({"sort": "alphabetical"})),
        vec!["SRC:b", "SRC:g", "SRC:a", "SRC:c", "SRC:e", "SRC:d", "SRC:h", "SRC:f"]
    );
    // Unknown sort falls back to relevance.
    assert_eq!(
        search_keys(&t, "", json!({"sort": "nonsense"})),
        vec!["SRC:c", "SRC:f", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:e", "SRC:h"]
    );
}

// ---------------------------------------------------------------------------
// Full-text search
// ---------------------------------------------------------------------------

#[test]
fn fts_search_covers_title_alt_titles_authors_raw_tags_and_description() {
    let t = indexed_core();

    // Title + raw tags.
    let data = search(&t, "isekai", json!({}), None);
    assert_eq!(data["total"], 4);
    assert_eq!(set_of(&item_keys(&data)), set_of(&["SRC:a", "SRC:c", "SRC:f", "SRC:g"].map(String::from)));
    // Case-insensitive.
    let upper = search(&t, "ISEKAI", json!({}), None);
    assert_eq!(item_keys(&upper), item_keys(&data));

    // Alt title (Cyrillic).
    assert_eq!(search_keys(&t, "Повар", json!({})), vec!["SRC:a"]);
    // Author names (Latin and Cyrillic).
    assert_eq!(search_keys(&t, "tanaka", json!({})), vec!["SRC:a"]);
    assert_eq!(search_keys(&t, "Елена", json!({})), vec!["SRC:f"]);
    // Raw tags that are not a title: "Detective" token only exists in raw tags.
    assert_eq!(search_keys(&t, "detective", json!({})), vec!["SRC:d"]);
    // Description (Cyrillic) and diacritics folding ("café" indexed as "cafe").
    assert_eq!(search_keys(&t, "приключения", json!({})), vec!["SRC:d"]);
    assert_eq!(search_keys(&t, "mystery", json!({})), vec!["SRC:d"]);
    assert_eq!(search_keys(&t, "cafe", json!({})), vec!["SRC:b"]);
    // Multi-token query is AND across tokens.
    let both = search(&t, "isekai fantasy", json!({}), None);
    assert_eq!(both["total"], 3);
    assert_eq!(set_of(&item_keys(&both)), set_of(&["SRC:a", "SRC:f", "SRC:g"].map(String::from)));
    // No match at all.
    let none = search(&t, "zzzzzz", json!({}), None);
    assert_eq!(none["total"], 0);
    assert_eq!(none["items"], json!([]));
    assert_eq!(none["indexSize"], 8);
}

#[test]
fn fts_query_never_breaks_on_raw_syntax() {
    let t = indexed_core();
    // Every FTS operator / punctuation is tokenized and quoted; no call may fail
    // and every response has the full envelope shape.
    let queries = [
        "\"", "\"\"", "\"isekai\" OR fantasy", "isekai OR fantasy", "isekai AND fantasy",
        "NOT isekai", "NEAR(isekai fantasy)", "NEAR", "isekai*", "*", "^isekai", "title:isekai",
        "title:isekai OR fantasy", "(isekai)", "()", "-isekai", "+isekai", "isekai -fantasy",
        "a:b:c", "isekai; DROP TABLE series; --", "' OR 1=1 --", "{title}: isekai", "\\",
        "isekai\x00", "   isekai   ", "ISÉKAI", "исекай*",
    ];
    for q in queries {
        let env = t.env("catalog.search", json!({"query": q, "filter": {}}));
        assert_eq!(env["ok"], true, "query {q:?} failed: {env}");
        let data = &env["data"];
        assert!(data["items"].is_array(), "query {q:?}: {data}");
        assert!(data["total"].is_i64(), "query {q:?}: {data}");
        assert_eq!(data["indexSize"], 8, "query {q:?}: {data}");
        assert!(data["total"].as_i64().unwrap() >= data["items"].as_array().unwrap().len() as i64);
    }

    // Quoted operator words are treated as plain tokens ("OR" is required too).
    let or_query = search(&t, "\"isekai\" OR fantasy", json!({}), None);
    assert_eq!(or_query["total"], 0, "operator must not act as OR: {or_query}");

    // Punctuation-only queries cannot match anything, but still work.
    let punct = search(&t, "!!! ???", json!({}), None);
    assert_eq!(punct["total"], 0);
    // Tokens separated by punctuation that are both real tokens still match.
    let data = search(&t, "isekai, fantasy!", json!({}), None);
    assert_eq!(data["total"], 3);
    // Prefix star is stripped: "isekai*" behaves like "isekai" (4 matches).
    assert_eq!(search(&t, "isekai*", json!({}), None)["total"], 4);
    // SQL-injection-looking text is just tokens.
    assert_eq!(search(&t, "'; DROP TABLE series; --", json!({}), None)["total"], 0);
    assert_eq!(search(&t, "", json!({}), None)["indexSize"], 8);
    assert_eq!(search(&t, "", json!({}), None)["total"], 8, "catalog must still be intact");
}

#[test]
fn fts_relevance_and_other_sorts_with_query() {
    let t = indexed_core();
    let four = ["SRC:a", "SRC:c", "SRC:f", "SRC:g"];

    // Default sort = relevance (bm25); all four matches must be returned.
    let rel = search(&t, "isekai", json!({}), None);
    assert_eq!(rel["total"], 4);
    assert_eq!(set_of(&item_keys(&rel)), set_of(&four.clone().map(String::from)));

    // Explicit non-relevance sorts apply to FTS matches.
    assert_eq!(search_keys(&t, "isekai", json!({"sort": "rating"})), vec!["SRC:c", "SRC:f", "SRC:a", "SRC:g"]);
    assert_eq!(search_keys(&t, "isekai", json!({"sort": "popularity"})), vec!["SRC:c", "SRC:f", "SRC:a", "SRC:g"]);
    assert_eq!(search_keys(&t, "isekai", json!({"sort": "updated"})), vec!["SRC:g", "SRC:c", "SRC:f", "SRC:a"]);
    assert_eq!(search_keys(&t, "isekai", json!({"sort": "alphabetical"})), vec!["SRC:g", "SRC:a", "SRC:c", "SRC:f"]);
    let newest = search_keys(&t, "isekai", json!({"sort": "newest"}));
    assert_eq!(set_of(&newest), set_of(&four.map(String::from)));

    // Limit applies after ordering; total stays 4.
    let limited = search(&t, "isekai", json!({"sort": "rating"}), Some(2));
    assert_eq!(item_keys(&limited), vec!["SRC:c", "SRC:f"]);
    assert_eq!(limited["total"], 4);
    assert_eq!(limited["indexSize"], 8);
    let zero = search(&t, "isekai", json!({}), Some(0));
    assert_eq!(zero["items"], json!([]));
    assert_eq!(zero["total"], 4);
}

// ---------------------------------------------------------------------------
// Filters in SQL
// ---------------------------------------------------------------------------

#[test]
fn catalog_search_applies_filter_groups_strictly() {
    let t = indexed_core();
    let keys = |filter: Value| search_keys(&t, "", filter);

    // includeTags all.
    let data = search(&t, "", json!({"includeTags": ["isekai", "fantasy"]}), None);
    assert_eq!(data["total"], 3);
    assert_eq!(item_keys(&data), vec!["SRC:f", "SRC:a", "SRC:g"]);
    // includeTags any.
    let data = search(&t, "", json!({"includeTags": ["isekai", "fantasy"], "tagMode": "any"}), None);
    assert_eq!(data["total"], 5);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:f", "SRC:a", "SRC:b", "SRC:g"]);
    // Filter tags accept aliases / mixed case and resolve to canonical ids.
    assert_eq!(
        keys(json!({"includeTags": ["Исекай", "Фэнтези"]})),
        vec!["SRC:f", "SRC:a", "SRC:g"]
    );

    // excludeTags: strict "matched only" -> items with zero raw tags (SRC:e)
    // are unverified in filter.evaluate and therefore NOT returned.
    let data = search(&t, "", json!({"excludeTags": ["harem"]}), None);
    assert_eq!(data["total"], 6);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:h"]);

    // states (OR inside group); SRC:e has null state -> excluded.
    let data = search(&t, "", json!({"states": ["ONGOING", "FINISHED"]}), None);
    assert_eq!(data["total"], 6);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:h"]);
    assert_eq!(keys(json!({"states": ["ongoing"]})), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:g", "SRC:h"]);
    assert_eq!(keys(json!({"states": ["PAUSED"]})), vec!["SRC:f"]);

    // types.
    let data = search(&t, "", json!({"types": ["MANHWA"]}), None);
    assert_eq!(item_keys(&data), vec!["SRC:f", "SRC:b"]);
    assert_eq!(data["total"], 2);
    assert_eq!(keys(json!({"types": ["MANHWA", "MANGA"]})).len(), 7);
    assert_eq!(keys(json!({"types": ["HENTAI"]})), Vec::<String>::new());

    // contentRatings.
    assert_eq!(keys(json!({"contentRatings": ["ADULT"]})), vec!["SRC:f"]);
    assert_eq!(keys(json!({"contentRatings": ["SAFE"]})), vec!["SRC:c", "SRC:a", "SRC:g", "SRC:h"]);
    assert_eq!(keys(json!({"contentRatings": ["SAFE", "SUGGESTIVE"]})), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:b", "SRC:g", "SRC:h"]);

    // Year range (inclusive, missing year excluded).
    let data = search(&t, "", json!({"yearFrom": 2019, "yearTo": 2021}), None);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:h"]);
    assert_eq!(data["total"], 4);
    assert_eq!(keys(json!({"yearFrom": 2020})), vec!["SRC:c", "SRC:f", "SRC:a", "SRC:h"]);
    assert_eq!(keys(json!({"yearTo": 2018})), vec!["SRC:b", "SRC:g"]);
    assert_eq!(keys(json!({"yearFrom": 2025, "yearTo": 2015})), Vec::<String>::new());
    assert_eq!(keys(json!({"yearFrom": 2019, "yearTo": 2021, "states": ["ONGOING"]})), vec!["SRC:c", "SRC:a", "SRC:d", "SRC:h"]);
    assert_eq!(keys(json!({"yearFrom": 2020, "yearTo": 2020})), vec!["SRC:a", "SRC:h"]);

    // Everything ANDed together.
    let combined = json!({
        "includeTags": ["isekai", "fantasy"],
        "excludeTags": ["harem"],
        "states": ["ONGOING"],
        "types": ["MANGA"],
        "contentRatings": ["SAFE", "SUGGESTIVE"],
        "yearFrom": 2019,
        "yearTo": 2021
    });
    let data = search(&t, "", combined, None);
    assert_eq!(item_keys(&data), vec!["SRC:a"]);
    assert_eq!(data["total"], 1);
    assert_eq!(data["indexSize"], 8);

    // excludeTags + states.
    assert_eq!(
        keys(json!({"excludeTags": ["harem"], "states": ["ONGOING"]})),
        vec!["SRC:c", "SRC:a", "SRC:d", "SRC:g", "SRC:h"]
    );
    // Empty groups are inactive.
    assert_eq!(
        keys(json!({"includeTags": [], "excludeTags": [], "states": [], "types": [], "contentRatings": [], "yearFrom": null, "yearTo": null})).len(),
        8
    );
}

#[test]
fn catalog_search_combines_query_with_filters() {
    let t = indexed_core();

    // Query + includeTags all.
    let data = search(&t, "isekai", json!({"includeTags": ["fantasy"]}), None);
    assert_eq!(data["total"], 3);
    assert_eq!(set_of(&item_keys(&data)), set_of(&["SRC:a", "SRC:f", "SRC:g"].map(String::from)));

    // Query + excludeTags + states: f is excluded by harem, g by year (2017 < 2019).
    let data = search(
        &t,
        "isekai",
        json!({"includeTags": ["isekai", "fantasy"], "excludeTags": ["harem"], "states": ["ONGOING"], "yearFrom": 2019}),
        None,
    );
    assert_eq!(data["total"], 1);
    assert_eq!(item_keys(&data), vec!["SRC:a"]);

    // Query + type: among "isekai" matches only f is MANHWA.
    let data = search(&t, "isekai", json!({"types": ["MANHWA"]}), None);
    assert_eq!(item_keys(&data), vec!["SRC:f"]);
    assert_eq!(data["total"], 1);

    // Query + content rating: SAFE + isekai -> a, c, g.
    assert_eq!(set_of(&search_keys(&t, "isekai", json!({"contentRatings": ["SAFE"]}))), set_of(&["SRC:a", "SRC:c", "SRC:g"].map(String::from)));

    // FTS finds a row, but the filter rejects it and LIKE fallback finds
    // nothing either -> zero matches, not an unfiltered fallback.
    let data = search(&t, "guild", json!({"states": ["ONGOING"]}), None);
    assert_eq!(data["total"], 0);
    assert_eq!(data["items"], json!([]));
    assert_eq!(data["indexSize"], 8);

    // Query with limit + filter: total counts all filtered matches.
    let data = search(&t, "isekai", json!({"includeTags": ["isekai", "fantasy"]}), Some(1));
    assert_eq!(item_keys(&data).len(), 1);
    assert_eq!(data["total"], 3);
}

// ---------------------------------------------------------------------------
// LIKE prefix fallback
// ---------------------------------------------------------------------------

#[test]
fn like_prefix_fallback_on_titles_and_alt_titles() {
    let t = indexed_core();

    // Partial token "isek" -> FTS empty -> prefix on title_lower.
    let data = search(&t, "isek", json!({}), None);
    assert_eq!(data["total"], 2);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:a"]);
    assert_eq!(data["indexSize"], 8);

    // Explicit sort works in fallback mode; total/limit still apply.
    assert_eq!(search_keys(&t, "isek", json!({"sort": "alphabetical"})), vec!["SRC:a", "SRC:c"]);
    let limited = search(&t, "isek", json!({}), Some(1));
    assert_eq!(item_keys(&limited), vec!["SRC:c"]);
    assert_eq!(limited["total"], 2);

    // Cyrillic case-insensitive prefix on a title.
    let data = search(&t, "гаре", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:f"]);
    assert_eq!(data["total"], 1);
    let data = search(&t, "ГАРЕ", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:f"]);

    // Alt title prefix (Cyrillic).
    let data = search(&t, "пова", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:a"]);
    assert_eq!(data["total"], 1);
    let data = search(&t, "ФЕРМА В И", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:c"]);
    // Second alt title (preceded by a newline in the stored column).
    let data = search(&t, "академ", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:f"]);
    assert_eq!(data["total"], 1);

    // Multi-word prefix.
    let data = search(&t, "isekai ch", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:a"]);
    assert_eq!(data["total"], 1);

    // "fan" prefixes "Fantasy Guild", "Fantasy Isekai Tales" and the alt title
    // "Harem Academy"? no — only the two "Fantasy ..." titles and none else.
    let data = search(&t, "fan", json!({}), None);
    assert_eq!(data["total"], 2);
    assert_eq!(set_of(&item_keys(&data)), set_of(&["SRC:b", "SRC:g"].map(String::from)));

    // LIKE wildcards in user input are escaped, not interpreted.
    for q in ["%", "_", "%%", "__", "\\"] {
        let data = search(&t, q, json!({}), None);
        assert_eq!(data["total"], 0, "wildcard query {q:?} must be literal");
        assert_eq!(data["items"], json!([]));
    }
    // "isekai_" tokenizes to "isekai" (underscore is a separator) -> FTS matches 4.
    assert_eq!(search(&t, "isekai_", json!({}), None)["total"], 4);

    // Fallback is filtered strictly.
    assert_eq!(search(&t, "isek", json!({"states": ["FINISHED"]}), None)["total"], 0);
    let data = search(&t, "isek", json!({"states": ["ONGOING"]}), None);
    assert_eq!(item_keys(&data), vec!["SRC:c", "SRC:a"]);
    let data = search(&t, "isek", json!({"excludeTags": ["fantasy"]}), None);
    assert_eq!(item_keys(&data), vec!["SRC:c"]);
    assert_eq!(data["total"], 1);

    // Strictness for items without raw tags: SRC:e has no tags. A LIKE prefix
    // ("no ta" / "no tags ti" are not FTS token matches) finds it without a
    // filter, but with excludeTags active it is unverified in filter.evaluate
    // and must NOT appear in the strict matched-only search.
    let data = search(&t, "no ta", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:e"]);
    assert_eq!(data["total"], 1);
    let data = search(&t, "no ta", json!({"excludeTags": ["harem"]}), None);
    assert_eq!(data["total"], 0, "unverified items must not appear in strict matched-only search");
    let data = search(&t, "no tags ti", json!({}), None);
    assert_eq!(item_keys(&data), vec!["SRC:e"]);
    let data = search(&t, "no tags ti", json!({"excludeTags": ["harem"]}), None);
    assert_eq!(data["total"], 0, "unverified items must not appear in strict matched-only search");
    // With includeTags active SRC:e is unverified as well -> excluded even unfiltered by tags.
    let data = search(&t, "no ta", json!({"includeTags": ["action"]}), None);
    assert_eq!(data["total"], 0);
}

// ---------------------------------------------------------------------------
// Re-indexing
// ---------------------------------------------------------------------------

#[test]
fn reindex_updates_fts_and_canonical_tags_consistently() {
    let t = indexed_core();
    let keys = |filter: Value| search_keys(&t, "", filter);

    // Before: old description token "another" finds a; "zebra" finds nothing.
    assert_eq!(search_keys(&t, "another", json!({})), vec!["SRC:a"]);
    assert_eq!(search(&t, "zebra", json!({}), None)["total"], 0);
    assert_eq!(keys(json!({"includeTags": ["cooking"]})), Vec::<String>::new());

    // Re-index SRC:a with new title, tags, alt title, description, rating, updatedAt.
    let mut a = title("SRC:a", "Isekai Chef Deluxe");
    a["altTitles"] = json!(["Новый повар"]);
    a["authors"] = json!(["Aiko Tanaka"]);
    a["description"] = json!("Updated description with zebra");
    a["rating"] = json!(4.75);
    a["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy"), tag("Cooking", "cooking")]);
    a["state"] = json!("ONGOING");
    a["contentType"] = json!("MANGA");
    a["contentRating"] = json!("SAFE");
    a["year"] = json!(2020);
    a["updatedAt"] = json!(5000);
    std::thread::sleep(std::time::Duration::from_millis(3));

    let data = t.ok("catalog.index", json!({"titles": [a.clone()]}));
    assert_eq!(data, json!({"indexed": 1}));

    // Upsert: still 8 series, no duplicate.
    let all = search(&t, "", json!({}), None);
    assert_eq!(all["indexSize"], 8);
    assert_eq!(all["total"], 8);
    let stored_a = all["items"].as_array().unwrap().iter().find(|i| i["key"] == "SRC:a").unwrap();
    assert_eq!(stored_a["title"], "Isekai Chef Deluxe");
    assert_eq!(stored_a["rating"], 4.75);
    assert_eq!(stored_a["tags"].as_array().unwrap().len(), 3);

    // FTS: new tokens match, removed tokens no longer match.
    assert_eq!(search_keys(&t, "zebra", json!({})), vec!["SRC:a"]);
    assert_eq!(search(&t, "another", json!({}), None)["total"], 0, "old description tokens must be removed from FTS");
    assert_eq!(search_keys(&t, "cooking", json!({})), vec!["SRC:a"]);
    assert_eq!(search_keys(&t, "новый", json!({})), vec!["SRC:a"]);

    // Canonical tags: cooking added, existing links intact.
    assert_eq!(keys(json!({"includeTags": ["cooking"]})), vec!["SRC:a"]);
    assert_eq!(keys(json!({"includeTags": ["isekai", "fantasy", "cooking"]})), vec!["SRC:a"]);
    assert_eq!(keys(json!({"includeTags": ["cooking"], "excludeTags": ["harem"]})), vec!["SRC:a"]);

    // Newest/updated now rank SRC:a first; rating sorting reflects 4.75 (still < 5.0).
    assert_eq!(search_keys(&t, "", json!({"sort": "newest"}))[0], "SRC:a");
    assert_eq!(search_keys(&t, "", json!({"sort": "updated"}))[0], "SRC:a");
    assert_eq!(
        search_keys(&t, "", json!({"sort": "rating"}))[..2],
        ["SRC:c".to_string(), "SRC:a".to_string()]
    );

    // Re-index again removing fantasy and cooking.
    let mut a2 = a.clone();
    a2["tags"] = json!([tag("Isekai", "isekai")]);
    t.ok("catalog.index", json!({"titles": [a2]}));

    // FTS: "cooking" was only in the removed raw tag -> gone.
    assert_eq!(search(&t, "cooking", json!({}), None)["total"], 0);
    assert_eq!(keys(json!({"includeTags": ["cooking"]})), Vec::<String>::new());
    // fantasy now only in b, f, g.
    assert_eq!(set_of(&keys(json!({"includeTags": ["fantasy"]}))), set_of(&["SRC:b", "SRC:f", "SRC:g"].map(String::from)));
    // Full-text "fantasy" also only in b, f, g.
    let data = search(&t, "fantasy", json!({}), None);
    assert_eq!(data["total"], 3);
    assert_eq!(set_of(&item_keys(&data)), set_of(&["SRC:b", "SRC:f", "SRC:g"].map(String::from)));
    // isekai still matches a, c, f, g (a kept the isekai tag).
    assert_eq!(search(&t, "isekai", json!({}), None)["total"], 4);
    assert_eq!(search(&t, "", json!({}), None)["total"], 8);
}

// ---------------------------------------------------------------------------
// Index validation & empty catalog
// ---------------------------------------------------------------------------

#[test]
fn catalog_index_validation_and_empty_catalog_search() {
    let t = TestCore::new();

    // Empty catalog.
    for q in ["", "isekai", "anything"] {
        let data = search(&t, q, json!({"includeTags": ["isekai"], "states": ["ONGOING"], "yearFrom": 2000}), None);
        assert_eq!(data, json!({"items": [], "total": 0, "indexSize": 0}), "query {q:?}");
    }

    // Empty / missing title list.
    assert_eq!(t.ok("catalog.index", json!({"titles": []})), json!({"indexed": 0}));
    assert_eq!(t.ok("catalog.index", json!({})), json!({"indexed": 0}));
    assert_eq!(t.ok("catalog.index", json!({"titles": null})), json!({"indexed": 0}));

    // Invalid batch: whole batch rejected, nothing written.
    let good = title("SRC:good", "Good");
    let bad = json!({"title": "no key"});
    let env = t.env("catalog.index", json!({"titles": [good, bad]}));
    assert_eq!(env["ok"], false);
    assert!(env["error"].as_str().unwrap().contains("titles[1].key"));
    assert_eq!(search(&t, "", json!({}), None)["indexSize"], 0);

    // Minimal title: only key, all optional fields defaulted; nulls tolerated.
    let data = t.ok("catalog.index", json!({"titles": [
        {"key": "SRC:min"},
        {"key": "SRC:nulls", "title": null, "altTitles": null, "tags": null, "authors": null,
         "rating": null, "year": null, "state": null, "contentType": null, "contentRating": null}
    ]}));
    assert_eq!(data, json!({"indexed": 2}));
    let all = search(&t, "", json!({}), None);
    assert_eq!(all["indexSize"], 2);
    assert_eq!(all["total"], 2);
    let min = all["items"].as_array().unwrap().iter().find(|i| i["key"] == "SRC:nulls").unwrap();
    assert_eq!(min["title"], "");
    assert_eq!(min["altTitles"], json!([]));
    assert_eq!(min["tags"], json!([]));
    assert_eq!(min["rating"], 0.0);
    assert_eq!(min["year"], Value::Null);
    assert_eq!(min["state"], Value::Null);
    // Filtering on state/year excludes them (unverified, not matched).
    assert_eq!(search(&t, "", json!({"states": ["ONGOING"]}), None)["total"], 0);
    assert_eq!(search(&t, "", json!({"yearFrom": 2000}), None)["total"], 0);
}

// ---------------------------------------------------------------------------
// SQL filter == filter.evaluate
// ---------------------------------------------------------------------------

#[test]
fn catalog_active_filter_set_equals_filter_evaluate_matched_set() {
    let t = indexed_core();
    let items = fixture();

    let filters = vec![
        json!({}),
        json!({"includeTags": ["isekai", "fantasy"]}),
        json!({"includeTags": ["isekai", "fantasy"], "tagMode": "any"}),
        json!({"excludeTags": ["harem"]}),
        json!({"excludeTags": ["harem", "adventure"]}),
        json!({"includeTags": ["isekai"], "excludeTags": ["harem", "ecchi"], "tagMode": "any"}),
        json!({"includeTags": ["isekai", "fantasy"], "tagMode": "any", "excludeTags": ["harem"], "states": ["ONGOING", "FINISHED"]}),
        json!({"states": ["ONGOING"]}),
        json!({"states": ["ONGOING", "PAUSED", "FINISHED"]}),
        json!({"types": ["MANGA"]}),
        json!({"types": ["MANHWA", "MANGA"], "contentRatings": ["SAFE", "SUGGESTIVE"]}),
        json!({"contentRatings": ["ADULT"]}),
        json!({"yearFrom": 2019, "yearTo": 2021}),
        json!({"yearFrom": 2020}),
        json!({"yearTo": 2018}),
        json!({"yearFrom": 2025, "yearTo": 2015}),
        json!({"includeTags": ["Isekai", "Фэнтези"], "states": ["ongoing"], "types": ["manga"], "contentRatings": ["safe"], "yearFrom": 2018, "yearTo": 2021}),
        json!({"includeTags": ["cooking"]}),
        json!({"excludeTags": ["cooking"]}),
        json!({"includeTags": ["unknown-tag"]}),
        json!({"excludeTags": ["unknown-tag"]}),
        json!({"includeTags": ["fantasy", "cooking"], "tagMode": "any", "states": ["ONGOING", "PAUSED"], "yearFrom": 2017, "yearTo": 2022}),
        json!({"states": ["ONGOING"], "yearFrom": 2020, "types": ["MANGA"], "contentRatings": ["SAFE"], "includeTags": ["isekai"], "excludeTags": ["harem"]}),
        json!({"tagMode": "any"}),
        json!({"includeTags": ["harem"], "excludeTags": ["isekai"], "yearFrom": 2018, "contentRatings": ["ADULT", "SAFE"]}),
    ];

    for filter in filters {
        let eval = t.ok("filter.evaluate", json!({"items": items, "filter": filter}));
        let evaluated: BTreeSet<String> = eval["items"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|entry| entry["status"] == "matched")
            .map(|entry| entry["title"]["key"].as_str().unwrap().to_string())
            .collect();
        // Sanity: every status is one of the three allowed values and both
        // lists are always present as arrays.
        for entry in eval["items"].as_array().unwrap() {
            let status = entry["status"].as_str().unwrap();
            assert!(["matched", "rejected", "unverified"].contains(&status), "bad status {status}");
            assert!(entry["failed"].is_array() && entry["unknown"].is_array());
            if status == "matched" {
                assert_eq!(entry["failed"], json!([]));
                assert_eq!(entry["unknown"], json!([]));
            }
            if status == "rejected" {
                assert!(!entry["failed"].as_array().unwrap().is_empty());
            }
            if status == "unverified" {
                assert_eq!(entry["failed"], json!([]));
                assert!(!entry["unknown"].as_array().unwrap().is_empty());
            }
        }

        let data = search(&t, "", filter.clone(), Some(1000));
        let found = set_of(&item_keys(&data));
        assert_eq!(found, evaluated, "SQL filter and filter.evaluate disagree for {filter}");
        assert_eq!(data["total"].as_u64().unwrap() as usize, found.len(), "total mismatch for {filter}");
        assert_eq!(data["indexSize"], 8);
    }
}

#[test]
fn catalog_search_include_adult_gate_filters_before_limit_and_total() {
    let t = TestCore::new();
    let mut adult = title("SRC:adult", "Adult Erotica");
    adult["contentRating"] = json!("ADULT");
    adult["contentType"] = json!("MANGA");
    adult["tags"] = json!([tag("Эротика", "эротика")]);
    let mut hentai = title("SRC:hentai", "Hentai Erotica");
    hentai["contentRating"] = json!("SAFE");
    hentai["contentType"] = json!("HENTAI");
    hentai["tags"] = json!([tag("Эротика", "эротика")]);
    let mut doujin = title("SRC:doujin", "Doujin Erotica");
    doujin["contentRating"] = json!("SUGGESTIVE");
    doujin["contentType"] = json!("DOUJINSHI");
    doujin["tags"] = json!([tag("Smut", "")]);
    let mut safe = title("SRC:safe", "Suggestive Erotica");
    safe["contentRating"] = json!("SUGGESTIVE");
    safe["contentType"] = json!("MANGA");
    safe["tags"] = json!([tag("Эротика", "эротика")]);
    t.ok("catalog.index", json!({"titles": [adult, hentai, doujin, safe]}));

    let filter = json!({"includeTags": ["Эротика"]});
    // Without the gate (field omitted / true) all four are returned.
    let all = t.ok("catalog.search", json!({"query": "", "filter": filter, "limit": 10}));
    assert_eq!(all["total"], 4);
    let all_true = t.ok("catalog.search", json!({"query": "", "filter": filter, "limit": 10, "includeAdult": true}));
    assert_eq!(all_true["total"], 4);

    // With the gate only the non-adult title remains; total is counted after the gate.
    let gated = t.ok("catalog.search", json!({"query": "", "filter": filter, "limit": 10, "includeAdult": false}));
    assert_eq!(gated["total"], 1);
    assert_eq!(item_keys(&gated), vec!["SRC:safe".to_string()]);
    // Limit smaller than the unfiltered set still returns the non-adult title (gate runs before LIMIT).
    let limited = t.ok("catalog.search", json!({"query": "", "filter": filter, "limit": 1, "includeAdult": false}));
    assert_eq!(limited["total"], 1);
    assert_eq!(item_keys(&limited), vec!["SRC:safe".to_string()]);
    // Query path (FTS) applies the same gate.
    let fts = t.ok("catalog.search", json!({"query": "Erotica", "filter": filter, "limit": 10, "includeAdult": false}));
    assert_eq!(fts["total"], 1);
    assert_eq!(item_keys(&fts), vec!["SRC:safe".to_string()]);
}
