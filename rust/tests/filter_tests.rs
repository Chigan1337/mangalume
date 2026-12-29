//! `filter.evaluate` semantics tests (docs/CONTRACTS.md §1 "Filter
//! verification rules").

mod common;

use common::{tag, title, TestCore};
use serde_json::{json, Value};

fn eval_one(t: &TestCore, item: Value, filter: Value) -> Value {
    let data = t.ok("filter.evaluate", json!({"items": [item], "filter": filter}));
    let items = data["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    items[0].clone()
}

fn assert_result(res: &Value, status: &str, failed: &[&str], unknown: &[&str]) {
    assert_eq!(res["status"], status, "unexpected status: {res}");
    assert_eq!(res["failed"], json!(failed), "unexpected failed: {res}");
    assert_eq!(res["unknown"], json!(unknown), "unexpected unknown: {res}");
}

fn with_tags(tags: Vec<Value>) -> Value {
    let mut item = title("SRC:item", "Item");
    item["tags"] = json!(tags);
    item
}

// ---------------------------------------------------------------------------
// Tags
// ---------------------------------------------------------------------------

#[test]
fn include_tags_all_requires_every_canonical_tag() {
    let t = TestCore::new();
    // tagMode omitted -> defaults to "all".
    let filter = json!({"includeTags": ["isekai", "fantasy"]});

    // Both present (raw aliases, different spellings) -> matched.
    let both = with_tags(vec![tag("Isekai", "x"), tag("Фэнтези", "")]);
    let res = eval_one(&t, both, filter.clone());
    assert_result(&res, "matched", &[], &[]);
    assert_eq!(res["title"]["canonicalTags"], json!(["isekai", "fantasy"]));

    // Only isekai -> rejected, fantasy missing.
    let only_isekai = with_tags(vec![tag("Isekai", "isekai")]);
    let res = eval_one(&t, only_isekai, filter.clone());
    assert_result(&res, "rejected", &["tag:fantasy"], &[]);

    // Tags present but fantasy missing (isekai + unrelated) -> rejected.
    let other_tags = with_tags(vec![tag("Исекай", ""), tag("Action", "action")]);
    let res = eval_one(&t, other_tags, filter.clone());
    assert_result(&res, "rejected", &["tag:fantasy"], &[]);

    // No tags at all -> unverified (unknown), NOT rejected.
    let no_tags = with_tags(vec![]);
    let res = eval_one(&t, no_tags.clone(), filter.clone());
    assert_result(&res, "unverified", &[], &["tag"]);
    assert_eq!(res["title"]["canonicalTags"], json!([]));

    // Raw tags exist but none is canonical -> tags are "present", so rejected.
    let unknown_tags = with_tags(vec![tag("Совсем Неизвестный", "unknown")]);
    let res = eval_one(&t, unknown_tags, filter);
    assert_result(&res, "rejected", &["tag:isekai", "tag:fantasy"], &[]);
    assert_eq!(res["title"]["canonicalTags"], json!([]));

    // "No tags" is decided by the raw tags array, not canonical tags.
    let res = eval_one(&t, no_tags, json!({"includeTags": ["isekai"]}));
    assert_result(&res, "unverified", &[], &["tag"]);
}

#[test]
fn tag_mode_any_requires_at_least_one_tag() {
    let t = TestCore::new();
    let filter = json!({"includeTags": ["isekai", "fantasy"], "tagMode": "any"});

    let res = eval_one(&t, with_tags(vec![tag("Isekai", "")]), filter.clone());
    assert_result(&res, "matched", &[], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Fantasy", "")]), filter.clone());
    assert_result(&res, "matched", &[], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Исекай", ""), tag("Action", "action")]), filter.clone());
    assert_result(&res, "matched", &[], &[]);

    // Tags present, none of the include tags -> rejected with all missing.
    let res = eval_one(&t, with_tags(vec![tag("Action", "action")]), filter.clone());
    assert_result(&res, "rejected", &["tag:isekai", "tag:fantasy"], &[]);

    // No tags -> unverified.
    let res = eval_one(&t, with_tags(vec![]), filter);
    assert_result(&res, "unverified", &[], &["tag"]);

    // tagMode is case-insensitive; unknown values fall back to "all".
    let res = eval_one(&t, with_tags(vec![tag("Isekai", "")]), json!({"includeTags": ["isekai", "fantasy"], "tagMode": "ANY"}));
    assert_result(&res, "matched", &[], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Isekai", "")]), json!({"includeTags": ["isekai", "fantasy"], "tagMode": "weird"}));
    assert_result(&res, "rejected", &["tag:fantasy"], &[]);
    // Empty / null tagMode behaves like "all".
    let res = eval_one(&t, with_tags(vec![tag("Isekai", "")]), json!({"includeTags": ["isekai", "fantasy"], "tagMode": null}));
    assert_result(&res, "rejected", &["tag:fantasy"], &[]);
}

#[test]
fn exclusions_and_include_exclude_combinations() {
    let t = TestCore::new();

    // Exclude only.
    let filter = json!({"excludeTags": ["harem", "ecchi"]});
    let res = eval_one(&t, with_tags(vec![tag("Action", "action")]), filter.clone());
    assert_result(&res, "matched", &[], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Action", "action"), tag("Гарем", "")]), filter.clone());
    assert_result(&res, "rejected", &["tag:!harem"], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Harem", "x"), tag("Ecchi", ""), tag("Action", "")]), filter.clone());
    assert_result(&res, "rejected", &["tag:!harem", "tag:!ecchi"], &[]);
    // No raw tags + exclude active -> unknown (unverified), per contract.
    let res = eval_one(&t, with_tags(vec![]), filter.clone());
    assert_result(&res, "unverified", &[], &["tag"]);
    // Raw tags that canonicalize to nothing: tags are known to exist, none is
    // one of the excluded canonical tags -> matched.
    let res = eval_one(&t, with_tags(vec![tag("Unknown", "unknown")]), filter);
    assert_result(&res, "matched", &[], &[]);

    // Include + exclude together.
    let filter = json!({"includeTags": ["isekai"], "excludeTags": ["harem"]});
    let res = eval_one(&t, with_tags(vec![tag("Isekai", "")]), filter.clone());
    assert_result(&res, "matched", &[], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Isekai", ""), tag("Harem", "")]), filter.clone());
    assert_result(&res, "rejected", &["tag:!harem"], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Harem", "")]), filter.clone());
    assert_result(&res, "rejected", &["tag:isekai", "tag:!harem"], &[]);
    let res = eval_one(&t, with_tags(vec![]), filter);
    assert_result(&res, "unverified", &[], &["tag"]);

    // tagMode=any + exclude: excluded tag still rejects even if include passes.
    let filter = json!({"includeTags": ["isekai", "fantasy"], "tagMode": "any", "excludeTags": ["harem"]});
    let res = eval_one(&t, with_tags(vec![tag("Fantasy", ""), tag("Harem", "")]), filter.clone());
    assert_result(&res, "rejected", &["tag:!harem"], &[]);
    let res = eval_one(&t, with_tags(vec![tag("Fantasy", "")]), filter);
    assert_result(&res, "matched", &[], &[]);

    // Empty groups are inactive: a tagless item matches an empty filter.
    let res = eval_one(&t, with_tags(vec![]), json!({"includeTags": [], "excludeTags": []}));
    assert_result(&res, "matched", &[], &[]);
}

#[test]
fn filter_tag_values_accept_aliases_and_dedupe() {
    let t = TestCore::new();
    let res = eval_one(
        &t,
        with_tags(vec![tag("Isekai", ""), tag("Fantasy", "")]),
        json!({"includeTags": ["Isekai", "Фэнтези", "ISEKAI!", "slice_of_life"]}),
    );
    // Duplicates collapse to canonical ids; slice-of-life is genuinely missing.
    assert_result(&res, "rejected", &["tag:slice-of-life"], &[]);

    let res = eval_one(
        &t,
        with_tags(vec![tag("Isekai", ""), tag("Fantasy", "")]),
        json!({"includeTags": ["Isekai", "Фэнтези", "ISEKAI!"], "excludeTags": ["Harem", "harem"]}),
    );
    assert_result(&res, "matched", &[], &[]);

    // Empty / punctuation-only filter tags are ignored.
    let res = eval_one(&t, with_tags(vec![]), json!({"includeTags": ["", "  ", "!!!"]}));
    assert_result(&res, "matched", &[], &[]);

    // Unknown canonical tags never match items: missing when the item has tags.
    let res = eval_one(
        &t,
        with_tags(vec![tag("Action", "")]),
        json!({"includeTags": ["Неизвестный Тег"]}),
    );
    // "Неизвестный Тег" normalizes to "неизвестныйтег" (not a dictionary id).
    assert_result(&res, "rejected", &["tag:неизвестныйтег"], &[]);
}

// ---------------------------------------------------------------------------
// States / types / contentRatings
// ---------------------------------------------------------------------------

#[test]
fn states_group_or_inside_unknown_when_missing() {
    let t = TestCore::new();
    let filter = json!({"states": ["ONGOING", "PAUSED"]});

    let mut item = title("SRC:1", "A");
    item["state"] = json!("ONGOING");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);

    // OR inside the group + case-insensitive/trimmed matching.
    item["state"] = json!("paused");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    item["state"] = json!("  Ongoing ");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);

    // Present but not in set -> failed.
    item["state"] = json!("FINISHED");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "rejected", &["state"], &[]);

    // Null / missing / empty -> unknown.
    item["state"] = Value::Null;
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["state"]);
    item.as_object_mut().unwrap().remove("state");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["state"]);
    item["state"] = json!("");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["state"]);
    item["state"] = json!("   ");
    assert_result(&eval_one(&t, item, filter.clone()), "unverified", &[], &["state"]);

    // Inactive when empty.
    let mut other = title("SRC:2", "B");
    other["state"] = Value::Null;
    assert_result(&eval_one(&t, other, json!({"states": []})), "matched", &[], &[]);
}

#[test]
fn types_group_or_inside_unknown_when_missing() {
    let t = TestCore::new();
    let filter = json!({"types": ["MANGA", "MANHWA"]});

    let mut item = title("SRC:1", "A");
    item["contentType"] = json!("MANGA");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    item["contentType"] = json!("manhwa");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    item["contentType"] = json!("HENTAI");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "rejected", &["type"], &[]);
    item["contentType"] = Value::Null;
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["type"]);
    item["contentType"] = json!("");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["type"]);
    item.as_object_mut().unwrap().remove("contentType");
    assert_result(&eval_one(&t, item, filter), "unverified", &[], &["type"]);

    assert_result(&eval_one(&t, title("SRC:2", "B"), json!({"types": []})), "matched", &[], &[]);
}

#[test]
fn content_ratings_group_or_inside_unknown_when_missing() {
    let t = TestCore::new();
    let filter = json!({"contentRatings": ["SAFE", "SUGGESTIVE"]});

    let mut item = title("SRC:1", "A");
    item["contentRating"] = json!("SAFE");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    item["contentRating"] = json!("Suggestive");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    item["contentRating"] = json!("ADULT");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "rejected", &["contentRating"], &[]);
    item["contentRating"] = Value::Null;
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["contentRating"]);
    item["contentRating"] = json!("");
    assert_result(&eval_one(&t, item, filter), "unverified", &[], &["contentRating"]);

    assert_result(&eval_one(&t, title("SRC:2", "B"), json!({"contentRatings": []})), "matched", &[], &[]);
}

// ---------------------------------------------------------------------------
// Year
// ---------------------------------------------------------------------------

#[test]
fn year_range_inclusive_and_missing_year_is_unknown() {
    let t = TestCore::new();
    let filter = json!({"yearFrom": 2018, "yearTo": 2022});

    let mut item = title("SRC:1", "A");
    for year in [2018, 2019, 2020, 2022] {
        item["year"] = json!(year);
        assert_result(&eval_one(&t, item.clone(), filter.clone()), "matched", &[], &[]);
    }
    for year in [2017, 2023, 0] {
        item["year"] = json!(year);
        assert_result(&eval_one(&t, item.clone(), filter.clone()), "rejected", &["year"], &[]);
    }
    // Missing / null year -> unknown, never failed.
    item["year"] = Value::Null;
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["year"]);
    item.as_object_mut().unwrap().remove("year");
    assert_result(&eval_one(&t, item.clone(), filter.clone()), "unverified", &[], &["year"]);

    // Only one bound active.
    item["year"] = json!(2020);
    assert_result(&eval_one(&t, item.clone(), json!({"yearFrom": 2020})), "matched", &[], &[]);
    item["year"] = json!(2019);
    assert_result(&eval_one(&t, item.clone(), json!({"yearFrom": 2020})), "rejected", &["year"], &[]);
    item["year"] = json!(2015);
    assert_result(&eval_one(&t, item.clone(), json!({"yearTo": 2015})), "matched", &[], &[]);
    item["year"] = json!(2016);
    assert_result(&eval_one(&t, item.clone(), json!({"yearTo": 2015})), "rejected", &["year"], &[]);
    item["year"] = Value::Null;
    assert_result(&eval_one(&t, item.clone(), json!({"yearFrom": 2020})), "unverified", &[], &["year"]);
    assert_result(&eval_one(&t, item.clone(), json!({"yearTo": 2015})), "unverified", &[], &["year"]);

    // Inverted range: any present year is outside; missing year is unknown.
    item["year"] = json!(2020);
    assert_result(&eval_one(&t, item.clone(), json!({"yearFrom": 2025, "yearTo": 2015})), "rejected", &["year"], &[]);
    item["year"] = Value::Null;
    assert_result(&eval_one(&t, item, json!({"yearFrom": 2025, "yearTo": 2015})), "unverified", &[], &["year"]);

    // Inactive when both bounds null.
    assert_result(&eval_one(&t, title("SRC:2", "B"), json!({"yearFrom": null, "yearTo": null})), "matched", &[], &[]);
}

// ---------------------------------------------------------------------------
// Combined groups / payload edge cases
// ---------------------------------------------------------------------------

fn full_item() -> Value {
    let mut item = title("SRC:full", "Full Match");
    item["tags"] = json!([
        tag("Isekai", "isekai"),
        tag("Fantasy", "fantasy"),
        tag("Action", "action"),
    ]);
    item["state"] = json!("ONGOING");
    item["contentType"] = json!("MANGA");
    item["contentRating"] = json!("SAFE");
    item["year"] = json!(2020);
    item
}

fn full_filter() -> Value {
    json!({
        "includeTags": ["isekai", "fantasy"],
        "excludeTags": ["harem"],
        "tagMode": "all",
        "states": ["ONGOING"],
        "types": ["MANGA"],
        "contentRatings": ["SAFE"],
        "yearFrom": 2015,
        "yearTo": 2025
    })
}

#[test]
fn every_active_group_is_anded_and_rejected_takes_precedence() {
    let t = TestCore::new();
    let filter = full_filter();

    assert_result(&eval_one(&t, full_item(), filter.clone()), "matched", &[], &[]);

    // Excluded tag present.
    let mut item = full_item();
    item["tags"] = json!([tag("Isekai", ""), tag("Fantasy", ""), tag("Harem", "")]);
    assert_result(&eval_one(&t, item, filter.clone()), "rejected", &["tag:!harem"], &[]);

    // Missing include tag.
    let mut item = full_item();
    item["tags"] = json!([tag("Isekai", ""), tag("Action", "")]);
    assert_result(&eval_one(&t, item, filter.clone()), "rejected", &["tag:fantasy"], &[]);

    // Wrong state / type / rating / year each reject individually.
    for (field, value, expected) in [
        ("state", json!("FINISHED"), "state"),
        ("contentType", json!("MANHWA"), "type"),
        ("contentRating", json!("ADULT"), "contentRating"),
        ("year", json!(2010), "year"),
    ] {
        let mut item = full_item();
        item[field] = value;
        assert_result(&eval_one(&t, item, filter.clone()), "rejected", &[expected], &[]);
    }

    // Unknown in several groups -> unverified with all unknown tokens.
    let mut item = full_item();
    item["state"] = Value::Null;
    item["year"] = Value::Null;
    assert_result(&eval_one(&t, item, filter.clone()), "unverified", &[], &["state", "year"]);

    // Failed AND unknown together: rejected wins, failed lists failed items,
    // unknown still lists what could not be checked.
    let mut item = full_item();
    item["state"] = Value::Null;
    item["contentType"] = Value::Null;
    item["contentRating"] = json!("ADULT");
    item["year"] = Value::Null;
    item["tags"] = json!([tag("Isekai", "")]);
    assert_result(
        &eval_one(&t, item, filter.clone()),
        "rejected",
        &["tag:fantasy", "contentRating"],
        &["state", "type", "year"],
    );
}

#[test]
fn multiple_items_preserve_order_and_query_text_is_ignored() {
    let t = TestCore::new();
    let items = vec![
        full_item(),
        {
            let mut item = full_item();
            item["key"] = json!("SRC:no-tags");
            item["tags"] = json!([]);
            item
        },
        {
            let mut item = title("SRC:minimal", "Minimal");
            item["tags"] = json!([tag("Harem", "")]);
            item
        },
    ];
    let data = t.ok("filter.evaluate", json!({"items": items, "filter": full_filter()}));
    let out = data["items"].as_array().unwrap();
    assert_eq!(out.len(), 3);
    assert_eq!(out[0]["title"]["key"], "SRC:full");
    assert_eq!(out[0]["status"], "matched");
    assert_eq!(out[1]["title"]["key"], "SRC:no-tags");
    assert_eq!(out[1]["status"], "unverified");
    // Only the tag condition is unknown: state/type/rating/year are present
    // and pass.
    assert_eq!(out[1]["failed"], json!([]));
    assert_eq!(out[1]["unknown"], json!(["tag"]));
    assert_eq!(out[2]["title"]["key"], "SRC:minimal");
    assert_eq!(out[2]["status"], "rejected");
    assert_eq!(out[2]["failed"], json!(["tag:isekai", "tag:fantasy", "tag:!harem"]));
    assert_eq!(out[2]["unknown"], json!(["year"]));

    // Query text is NOT evaluated by filter.evaluate: a query that matches
    // nothing still yields every item, unchanged.
    let with_query = t.ok(
        "filter.evaluate",
        json!({"items": items, "filter": full_filter(), "query": "zzz-nothing-matches"}),
    );
    assert_eq!(with_query, data);

    // Omitted filter / items are tolerated: empty filter matches everything.
    let data = t.ok("filter.evaluate", json!({"items": [title("SRC:x", "X"), title("SRC:y", "Y")]}));
    let out = data["items"].as_array().unwrap();
    assert_eq!(out.len(), 2);
    for entry in out {
        assert_eq!(entry["status"], "matched");
        assert_eq!(entry["failed"], json!([]));
        assert_eq!(entry["unknown"], json!([]));
        assert_eq!(entry["title"]["canonicalTags"], json!([]));
    }
    let empty = t.ok("filter.evaluate", json!({}));
    assert_eq!(empty, json!({"items": []}));
    let nulls = t.ok("filter.evaluate", json!({"items": null, "filter": null}));
    assert_eq!(nulls, json!({"items": []}));
}

#[test]
fn canonical_tags_dedupe_and_prefer_title_over_key() {
    let t = TestCore::new();
    let mut item = title("SRC:1", "A");
    item["tags"] = json!([
        tag("Исекай", "romance"),
        tag("isekai", ""),
        tag("異世界", "isekai"),
        tag("", "Slice_of_Life"),
        tag("Unknown", "fantasy"),
        tag("Гарем", "nonsense"),
    ]);
    let res = eval_one(&t, item, json!({}));
    // title "Исекай" canonicalizes to isekai (key "romance" is not consulted);
    // duplicates collapse; the key is used only when the title does not match.
    assert_eq!(
        res["title"]["canonicalTags"],
        json!(["isekai", "slice-of-life", "fantasy", "harem"])
    );
    assert_eq!(res["status"], "matched");
}

#[test]
fn erotica_is_a_canonical_tag_distinct_from_ecchi() {
    let t = TestCore::new();
    // All RU spellings and the English/Smut variants resolve to the same canonical id.
    for raw in [tag("Эротика", ""), tag("Эротика", "эротика"), tag("Erotica", ""), tag("Smut", ""), tag("Эротикa", "")] {
        let filter = json!({"includeTags": ["Эротика"]});
        let res = eval_one(&t, with_tags(vec![raw.clone()]), filter);
        assert_result(&res, "matched", &[], &[]);
        assert_eq!(res["title"]["canonicalTags"], json!(["erotica"]), "raw tag {raw}");
    }
    // "Этти" (ecchi) must NOT satisfy an erotica filter — they are separate genres on RU sources.
    let res = eval_one(&t, with_tags(vec![tag("Этти", "этти")]), json!({"includeTags": ["Эротика"]}));
    assert_result(&res, "rejected", &["tag:erotica"], &[]);
    // And erotica does not satisfy an ecchi filter.
    let res = eval_one(&t, with_tags(vec![tag("Эротика", "эротика")]), json!({"includeTags": ["ecchi"]}));
    assert_result(&res, "rejected", &["tag:ecchi"], &[]);
    // Raw alias in the filter ("Smut") resolves to the canonical id too.
    let res = eval_one(&t, with_tags(vec![tag("Эротика", "")]), json!({"includeTags": ["Smut"]}));
    assert_result(&res, "matched", &[], &[]);
}

#[test]
fn common_ru_native_spellings_match_their_canonical_filters() {
    let t = TestCore::new();
    let cases: &[(&str, &str)] = &[
        ("Постапокалиптика", "post-apocalyptic"),
        ("Героическое фэнтези", "fantasy"),
        ("Дзёсей", "josei"),
        ("Сейнен", "seinen"),
        ("Обратный Гарем", "harem"),
        ("Сёдзё-ай", "yuri"),
        ("Сёнэн-ай", "yaoi"),
        ("Веб", "webtoon"),
        ("Элементы юмора", "comedy"),
        ("ЛитРПГ", "system"),
        ("Военные", "military"),
        ("Волшебники / маги", "magic"),
    ];
    for (raw, canonical) in cases {
        let res = eval_one(
            &t,
            with_tags(vec![tag(raw, "")]),
            json!({"includeTags": [canonical]}),
        );
        assert_eq!(res["status"], "matched", "raw {raw:?} should match filter {canonical}");
        assert_eq!(res["title"]["canonicalTags"], json!([canonical]), "raw {raw:?}");
    }
}
