//! Regression tests for QA findings fixed in v0.5.0:
//! - sparse re-index preserves enriched catalog data (tags/rating/description);
//! - backup.import requires an explicit schema (empty/unversioned JSON cannot wipe tables);
//! - updates.sync with an empty chapter list does not wipe the snapshot;
//! - ratings.aggregate ignores adult catalog rows when building the average.

mod common;

use common::{chapter, tag, title, TestCore};
use serde_json::json;

#[test]
fn sparse_reindex_preserves_tags_rating_and_description() {
    let t = TestCore::new();
    let mut rich = title("SRC:a", "Alpha");
    rich["rating"] = json!(9.2);
    rich["description"] = json!("Богатое описание");
    rich["tags"] = json!([
        tag("Исекай", "isekai"),
        tag("Фэнтези", "fantasy"),
        tag("Экшен", "action"),
    ]);
    t.ok("catalog.index", json!({"titles": [rich]}));

    // A sparse live-search card for the same key: one raw tag, no rating, no description.
    let mut sparse = title("SRC:a", "Alpha");
    sparse["rating"] = json!(-1.0);
    sparse["description"] = json!(null);
    sparse["tags"] = json!([tag("Экшен", "action")]);
    t.ok("catalog.index", json!({"titles": [sparse], "preserveEnriched": true}));

    let found = t.ok("catalog.search", json!({"query": "Alpha", "filter": {}, "limit": 10}));
    let item = &found["items"][0];
    assert_eq!(item["key"], "SRC:a");
    assert!(
        (item["rating"].as_f64().expect("rating") - 9.2).abs() < 1e-4,
        "valid rating must survive a sparse re-index: {item}"
    );
    assert_eq!(item["description"], "Богатое описание");
    let tag_titles: Vec<&str> = item["tags"]
        .as_array()
        .expect("tags array")
        .iter()
        .filter_map(|value| value["title"].as_str())
        .collect();
    assert!(
        tag_titles.contains(&"Исекай") && tag_titles.contains(&"Фэнтези"),
        "enriched tags must survive a sparse re-index: {tag_titles:?}"
    );

    // The preserved canonical tags keep working for strict tag filtering.
    let filtered = t.ok(
        "catalog.search",
        json!({"query": "", "filter": {"includeTags": ["isekai", "fantasy"], "tagMode": "all"}, "limit": 10}),
    );
    assert_eq!(filtered["items"].as_array().expect("items").len(), 1);
    assert_eq!(filtered["items"][0]["key"], "SRC:a");
}

#[test]
fn backup_import_rejects_unversioned_or_empty_objects() {
    let t = TestCore::new();
    let a = title("SRC:a", "Alpha");
    t.ok("library.add", json!({"title": a}));
    assert_eq!(t.ok("library.list", json!({}))["items"].as_array().unwrap().len(), 1);

    for bad in ["{}", r#"{"library":[]}"#, r#"{"schema":null}"#] {
        let err = t.err("backup.import", json!({"data": bad}));
        assert!(err.contains("schema") || err.contains("версия"), "unexpected error: {err}");
        assert_eq!(
            t.ok("library.list", json!({}))["items"].as_array().unwrap().len(),
            1,
            "rejected payload {bad} must not wipe the library"
        );
    }

    // A properly versioned empty backup still imports (user had an empty library).
    let legit_empty = json!({"schema": 1, "exportedAt": 123, "library": [], "history": [], "saved": [], "read": []});
    let imported = t.ok("backup.import", json!({"data": legit_empty.to_string()}));
    assert_eq!(imported, json!({"library": 0, "history": 0, "saved": 0, "read": 0}));
    assert!(t.ok("library.list", json!({}))["items"].as_array().unwrap().is_empty());
}

#[test]
fn updates_sync_with_empty_chapters_does_not_wipe_snapshot() {
    let t = TestCore::new();
    let a = title("SRC:a", "Alpha");
    let c1 = chapter("SRC:a:c1", "c1", "Глава 1", 1.0);
    let c2 = chapter("SRC:a:c2", "c2", "Глава 2", 2.0);
    let c3 = chapter("SRC:a:c3", "c3", "Глава 3", 3.0);
    t.ok("library.add", json!({"title": a}));
    let base = t.ok("updates.sync", json!({"title": a, "chapters": [c1, c2]}));
    assert_eq!(base, json!({"isBaseline": true, "newChapters": [], "total": 2}));

    // Failed/empty parser response: must be a no-op, not a snapshot wipe.
    let empty = t.ok("updates.sync", json!({"title": a, "chapters": []}));
    assert_eq!(empty, json!({"isBaseline": false, "newChapters": [], "total": 0}));

    // The next successful sync still knows c1/c2 and reports only c3 as new.
    let after = t.ok("updates.sync", json!({"title": a, "chapters": [c3, c1, c2]}));
    assert_eq!(after["isBaseline"], false);
    let new_keys: Vec<&str> = after["newChapters"]
        .as_array()
        .expect("newChapters")
        .iter()
        .map(|c| c["key"].as_str().expect("key"))
        .collect();
    assert_eq!(new_keys, vec!["SRC:a:c3"]);
}

#[test]
fn library_migrate_moves_read_marks_and_preserves_read_at() {
    let t = TestCore::new();
    let old = title("OLD:1", "Old Name");
    t.ok("library.add", json!({"title": old}));
    t.ok("history.update", json!({
        "title": old,
        "chapter": chapter("OLD:ch1", "ch1", "Глава 1", 1.0),
        "page": 3, "totalPages": 20, "finished": false, "readAt": 5000
    })).to_string();
    t.ok("read.set", json!({"titleKey": "OLD:1", "chapterKey": "OLD:ch1", "read": true, "readAt": 5000}));
    t.ok("read.set", json!({"titleKey": "OLD:1", "chapterKey": "OLD:ch2", "read": true, "readAt": 6000}));

    let new_title = title("NEW:9", "New Name");
    let result = t.ok("library.migrate", json!({"fromKey": "OLD:1", "toTitle": new_title}));
    assert_eq!(result["movedHistory"], true);

    let reads = t.ok("read.list", json!({"titleKey": "NEW:9"}));
    let pairs: Vec<(String, i64)> = reads["items"]
        .as_array()
        .expect("read items")
        .iter()
        .map(|i| (i["chapterKey"].as_str().unwrap().to_string(), i["readAt"].as_i64().unwrap()))
        .collect();
    assert_eq!(
        pairs,
        vec![("NEW:ch1".to_string(), 5000), ("NEW:ch2".to_string(), 6000)],
        "read marks must move to the new source key and keep readAt"
    );
    assert!(t.ok("read.list", json!({"titleKey": "OLD:1"}))["items"].as_array().unwrap().is_empty());

    // History kept its original read_at (5000) instead of resetting it to "now".
    let history = t.ok("history.list", json!({}));
    let item = &history["items"][0];
    assert_eq!(item["title"]["key"], "NEW:9");
    assert_eq!(item["readAt"], 5000);
}

#[test]
fn ratings_average_ignores_adult_catalog_rows() {
    let t = TestCore::new();
    let mut safe = title("SRC:a", "Berserk");
    safe["rating"] = json!(8.0);
    safe["contentRating"] = json!("SAFE");
    let mut adult = title("ADULT:a", "Berserk");
    adult["sourceName"] = json!("Adult Source");
    adult["rating"] = json!(10.0);
    adult["contentRating"] = json!("ADULT");
    t.ok("catalog.index", json!({"titles": [safe, adult]}));

    let agg = t.ok(
        "ratings.aggregate",
        json!({"titles": [{
            "key": "SRC:a", "title": "Berserk", "altTitles": [], "authors": [],
            "sourceId": "SRC", "sourceName": "Test Source", "rating": 8.0
        }]}),
    );
    let item = &agg["items"][0];
    assert_eq!(item["count"], 1, "adult row must not participate: {item}");
    assert!((item["average"].as_f64().expect("average") - 8.0).abs() < 1e-4);
    let sources: Vec<&str> = item["sources"]
        .as_array()
        .expect("sources")
        .iter()
        .map(|s| s["sourceId"].as_str().expect("sourceId"))
        .collect();
    assert_eq!(sources, vec!["SRC"]);
}
