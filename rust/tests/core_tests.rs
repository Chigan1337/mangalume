//! Core API tests: envelope, init/migrations, tags, library, history, saved.

mod common;

use std::time::Duration;

use common::{chapter, item_keys, parse_envelope, tag, title, TestCore};
use mangalume_core::api::{handle_call, Core};
use serde_json::{json, Value};

// ---------------------------------------------------------------------------
// Envelope / ping / init
// ---------------------------------------------------------------------------

#[test]
fn ping_works_before_init_and_envelope_shape_is_exact() {
    let core = Core::new();
    let raw = core.call("ping", "{}");
    assert!(raw.starts_with("{\"ok\":true,\"data\":"), "unexpected envelope: {raw}");
    let env = parse_envelope(&raw);
    assert_eq!(env["ok"], true);
    assert_eq!(env["data"], json!({"version": "0.1.0"}));

    // Missing / empty / null params are tolerated for ping.
    for params in ["", "   ", "null", "{}"] {
        let env = parse_envelope(&core.call("ping", params));
        assert_eq!(env["ok"], true, "ping failed for params {params:?}: {env}");
        assert_eq!(env["data"]["version"], "0.1.0");
    }

    // Every non-ping/init method requires init first.
    for method in [
        "tags.aliases",
        "library.list",
        "library.add",
        "library.remove",
        "library.contains",
        "history.update",
        "history.list",
        "history.remove",
        "history.clear",
        "catalog.index",
        "catalog.search",
        "filter.evaluate",
        "saved.list",
        "saved.save",
        "saved.delete",
    ] {
        let raw = core.call(method, "{}");
        assert!(raw.starts_with("{\"ok\":false,\"error\":"), "{method}: {raw}");
        let env = parse_envelope(&raw);
        assert_eq!(env["ok"], false, "{method} must fail before init");
        assert!(!env["error"].as_str().unwrap().is_empty());
        assert!(env.get("data").is_none());
    }
}

#[test]
fn global_core_ping_works_and_requires_init() {
    // No test in this binary calls init on the global core.
    let env = parse_envelope(&handle_call("ping", "{}"));
    assert_eq!(env["ok"], true);
    assert_eq!(env["data"]["version"], "0.1.0");
    let env = parse_envelope(&handle_call("library.list", "{}"));
    assert_eq!(env["ok"], false);
    assert!(env["error"].as_str().unwrap().contains("init"));
}

#[test]
fn envelope_errors_for_bad_json_arrays_and_unknown_methods() {
    let t = TestCore::new();
    let env = parse_envelope(&t.raw("library.list", "{not json"));
    assert_eq!(env["ok"], false);
    assert!(env["error"].as_str().unwrap().len() > 3);

    for bad in ["[1,2,3]", "\"text\"", "42", "true"] {
        let env = parse_envelope(&t.raw("library.list", bad));
        assert_eq!(env["ok"], false, "params {bad} should be rejected");
    }

    let msg = t.err("does.not.exist", json!({}));
    assert!(msg.contains("does.not.exist"), "error should name the method: {msg}");

    // Wrong field types produce an error envelope, not a panic.
    let env = t.env("library.add", json!({"title": "not-an-object"}));
    assert_eq!(env["ok"], false);
}

#[test]
fn init_creates_parent_dirs_is_idempotent_and_configures_sqlite() {
    let t = TestCore::new();
    let db_file = std::path::Path::new(&t.db_path);
    assert!(db_file.exists(), "db file was not created");
    assert!(db_file.parent().unwrap().exists(), "parent dirs were not created");

    let first = t.ok("init", json!({"dbPath": t.db_path}));
    assert_eq!(first, json!({"version": "0.1.0", "dbPath": t.db_path}));
    // Data written between inits must survive (idempotent, no re-creation).
    t.ok("library.add", json!({"title": title("SRC:keep", "Keep")}));
    let second = t.ok("init", json!({"dbPath": t.db_path}));
    assert_eq!(second, first);
    let list = t.ok("library.list", json!({}));
    assert_eq!(item_keys(&list), vec!["SRC:keep"]);

    // Inspect the SQLite file directly.
    {
        let conn = rusqlite::Connection::open(&t.db_path).unwrap();
        let mode: String = conn.query_row("PRAGMA journal_mode", [], |r| r.get(0)).unwrap();
        assert_eq!(mode.to_ascii_lowercase(), "wal");
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
        assert_eq!(version, 5, "expected migrations 1..=5 to be applied");
        let schema_objects = |kind_filter: &str| -> Vec<String> {
            let sql = format!("SELECT name FROM sqlite_master WHERE type IN ({kind_filter})");
            let mut stmt = conn.prepare(&sql).unwrap();
            let rows = stmt.query_map([], |r| r.get::<_, String>(0)).unwrap();
            rows.map(|r| r.unwrap()).collect()
        };
        let names = schema_objects("'table','trigger'");
        for expected in [
            "series",
            "series_tags",
            "series_fts",
            "library",
            "history",
            "saved_searches",
            "meta",
            "categories",
            "title_categories",
            "series_ai",
            "series_ad",
            "series_au",
        ] {
            assert!(names.iter().any(|n| n == expected), "missing schema object: {expected}");
        }
        // Indexes required by the contract exist.
        let indexes = schema_objects("'index'");
        for expected in [
            "idx_library_added_at",
            "idx_history_read_at",
            "idx_saved_updated_at",
            "idx_series_tags_tag",
            "idx_title_categories_category",
        ] {
            assert!(indexes.iter().any(|n| n == expected), "missing index: {expected}");
        }
    }

    // A fresh Core on the same database keeps data and stays at the same version.
    let mut params = json!({"dbPath": t.db_path});
    let other = Core::new();
    let env = parse_envelope(&other.call("init", &params.to_string()));
    assert_eq!(env["ok"], true);
    let env = parse_envelope(&other.call("library.contains", r#"{"key":"SRC:keep"}"#));
    assert_eq!(env["data"]["contains"], true);
    params["dbPath"] = json!(t.db_path);
    let conn = rusqlite::Connection::open(&t.db_path).unwrap();
    let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
    assert_eq!(version, 5);
}

#[test]
fn init_errors_and_switching_database() {
    let core = Core::new();
    for params in [json!({}), json!({"dbPath": ""}), json!({"dbPath": "   "}), json!({"dbPath": null})] {
        let env = parse_envelope(&core.call("init", &params.to_string()));
        assert_eq!(env["ok"], false, "init should fail for {params}");
        assert!(env["error"].as_str().unwrap().contains("dbPath"));
    }

    // Initialize DB A (= t.db_path), then re-init to DB B: the old connection
    // is replaced and each database keeps its own data.
    let t = TestCore::new();
    let db_b = t.dir.join("other").join("b.db").to_string_lossy().to_string();
    let data = t.ok("init", json!({"dbPath": db_b}));
    assert_eq!(data, json!({"version": "0.1.0", "dbPath": db_b}));
    t.ok("library.add", json!({"title": title("SRC:in-b", "In B")}));
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["SRC:in-b"]);

    // Switch back to A: still empty.
    t.ok("init", json!({"dbPath": t.db_path}));
    assert!(t.ok("library.list", json!({}))["items"].as_array().unwrap().is_empty());
    // And B still has its data.
    t.ok("init", json!({"dbPath": db_b}));
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["SRC:in-b"]);
}

// ---------------------------------------------------------------------------
// Tags
// ---------------------------------------------------------------------------

#[test]
fn tags_aliases_returns_full_curated_dictionary() {
    let t = TestCore::new();
    let data = t.ok("tags.aliases", json!({}));
    let tags = data["tags"].as_array().unwrap();
    assert!(tags.len() >= 50, "expected >= 50 canonical tags, got {}", tags.len());

    let mut ids = std::collections::HashSet::new();
    for entry in tags {
        let id = entry["id"].as_str().unwrap();
        assert!(ids.insert(id.to_string()), "duplicate id {id}");
        assert!(!entry["label"].as_str().unwrap().trim().is_empty());
        let aliases = entry["aliases"].as_array().unwrap();
        assert!(!aliases.is_empty());
        assert!(aliases.iter().all(|a| a.is_string()));
    }

    let isekai = tags.iter().find(|e| e["id"] == "isekai").unwrap();
    assert_eq!(isekai["label"], "Исекай");
    let aliases: Vec<&str> = isekai["aliases"].as_array().unwrap().iter().map(|a| a.as_str().unwrap()).collect();
    for expected in ["Isekai", "Исекай", "異世界", "isekai"] {
        assert!(aliases.contains(&expected), "isekai aliases missing {expected}: {aliases:?}");
    }

    for required in [
        "isekai", "fantasy", "romance", "adventure", "action", "comedy", "drama", "slice-of-life",
        "harem", "ecchi", "erotica", "adult", "hentai", "yaoi", "yuri", "shounen", "shoujo", "seinen", "josei",
        "supernatural", "mystery", "horror", "sci-fi", "mecha", "school", "magic", "demons",
        "monsters", "reincarnation", "system", "martial-arts", "historical", "psychological",
        "thriller", "sports", "music", "cooking", "villainess", "time-travel", "military",
        "post-apocalyptic", "vampire", "detective", "tragedy", "gender-bender", "webtoon",
        "manhwa", "manhua", "oneshot", "mature",
    ] {
        assert!(ids.contains(required), "required tag missing: {required}");
    }
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

#[test]
fn library_add_list_contains_upsert_remove() {
    let t = TestCore::new();
    assert!(t.ok("library.list", json!({}))["items"].as_array().unwrap().is_empty());

    let mut a = title("SRC:a", "Alpha");
    a["rating"] = json!(4.5);
    a["altTitles"] = json!(["Альфа", "Alpha Alt"]);
    a["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]);
    a["authors"] = json!(["Author One"]);
    a["description"] = json!("Описание");
    a["contentRating"] = json!("SUGGESTIVE");
    a["contentType"] = json!("MANHWA");
    a["state"] = json!("FINISHED");
    a["chapterCount"] = json!(42);
    a["updatedAt"] = json!(1767000000000_i64);
    a["sourceOrder"] = json!(3);
    a["year"] = json!(2020);
    let b = title("SRC:b", "Beta");
    let c = title("SRC:c", "Gamma");

    for item in [&a, &b, &c] {
        let data = t.ok("library.add", json!({ "title": item }));
        assert_eq!(data, json!({"added": true}));
    }

    let list = t.ok("library.list", json!({}));
    // Newest added first (same-millisecond ties broken by insertion order).
    assert_eq!(item_keys(&list), vec!["SRC:c", "SRC:b", "SRC:a"]);
    let stored_a = &list["items"][2];
    for field in [
        "key", "sourceId", "sourceName", "title", "altTitles", "url", "publicUrl", "rating",
        "contentRating", "contentType", "coverUrl", "largeCoverUrl", "tags", "state", "authors",
        "description", "chapterCount", "updatedAt", "sourceOrder", "year",
    ] {
        assert_eq!(stored_a[field], a[field], "field {field} did not round-trip");
    }
    assert!(stored_a.get("canonicalTags").is_none(), "library must not add canonicalTags");

    assert_eq!(t.ok("library.contains", json!({"key": "SRC:a"})), json!({"contains": true}));
    assert_eq!(t.ok("library.contains", json!({"key": "SRC:zzz"})), json!({"contains": false}));

    // Upsert: existing key is updated in place, no duplicate, order preserved.
    let mut a2 = a.clone();
    a2["title"] = json!("Alpha Updated");
    a2["rating"] = json!(5.0);
    assert_eq!(t.ok("library.add", json!({"title": a2})), json!({"added": true}));
    let list = t.ok("library.list", json!({}));
    assert_eq!(item_keys(&list), vec!["SRC:c", "SRC:b", "SRC:a"]);
    assert_eq!(list["items"][2]["title"], "Alpha Updated");
    assert_eq!(list["items"][2]["rating"], 5.0);

    let data = t.ok("library.remove", json!({"key": "SRC:b"}));
    assert_eq!(data, json!({"removed": true}));
    assert_eq!(t.ok("library.contains", json!({"key": "SRC:b"})), json!({"contains": false}));
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["SRC:c", "SRC:a"]);
    // Removing a missing key is an idempotent success.
    assert_eq!(t.ok("library.remove", json!({"key": "SRC:missing"})), json!({"removed": true}));

    // Minimal title: all optional fields default; null lists are tolerated.
    let minimal = json!({
        "key": "SRC:min",
        "altTitles": null,
        "tags": null,
        "authors": null,
        "rating": null,
        "title": "Minimal"
    });
    t.ok("library.add", json!({"title": minimal}));
    let list = t.ok("library.list", json!({}));
    let min = list["items"].as_array().unwrap().iter().find(|i| i["key"] == "SRC:min").unwrap();
    assert_eq!(min["title"], "Minimal");
    assert_eq!(min["altTitles"], json!([]));
    assert_eq!(min["tags"], json!([]));
    assert_eq!(min["authors"], json!([]));
    assert_eq!(min["rating"], json!(0.0));
    assert_eq!(min["contentRating"], Value::Null);
    assert_eq!(min["contentType"], Value::Null);
    assert_eq!(min["coverUrl"], Value::Null);
    assert_eq!(min["largeCoverUrl"], Value::Null);
    assert_eq!(min["state"], Value::Null);
    assert_eq!(min["description"], Value::Null);
    assert_eq!(min["chapterCount"], json!(0));
    assert_eq!(min["updatedAt"], json!(0));
    assert_eq!(min["sourceOrder"], json!(0));
    assert_eq!(min["year"], Value::Null);

    // Validation errors.
    for bad in [
        json!({}),
        json!({"title": {}}),
        json!({"title": {"key": "   "}}),
        json!({"title": {"title": "No key"}}),
    ] {
        let msg = t.err("library.add", bad);
        assert!(msg.contains("key"), "unexpected error: {msg}");
    }
    assert!(t.err("library.remove", json!({})).contains("key"));
    assert!(t.err("library.contains", json!({"key": ""})).contains("key"));
}

// ---------------------------------------------------------------------------
// History
// ---------------------------------------------------------------------------

#[test]
fn history_update_list_order_limit_remove_clear() {
    let t = TestCore::new();
    assert!(t.ok("history.list", json!({}))["items"].as_array().unwrap().is_empty());

    let a = title("SRC:a", "Alpha");
    let b = title("SRC:b", "Beta");
    let c = title("SRC:c", "Gamma");
    let c1 = chapter("SRC:a:c1", "c1", "Chapter 1", 1.0);
    let c2 = chapter("SRC:b:c2", "c2", "Chapter 2", 2.0);
    let c3 = chapter("SRC:c:c3", "c3", "Chapter 3", 3.0);

    assert_eq!(
        t.ok("history.update", json!({
            "title": a, "chapter": c1, "page": 3, "totalPages": 20, "finished": false, "readAt": 1000
        })),
        json!({"ok": true})
    );
    t.ok("history.update", json!({
        "title": b, "chapter": c2, "page": 1, "totalPages": 10, "finished": true, "readAt": 2000
    }));
    t.ok("history.update", json!({
        "title": c, "chapter": c3, "page": 15, "totalPages": 15, "finished": true, "readAt": 3000
    }));

    let list = t.ok("history.list", json!({"limit": 50}));
    let items = list["items"].as_array().unwrap();
    assert_eq!(items.len(), 3);
    let keys: Vec<&str> = items.iter().map(|i| i["title"]["key"].as_str().unwrap()).collect();
    assert_eq!(keys, vec!["SRC:c", "SRC:b", "SRC:a"], "latest read first");

    let newest = &items[0];
    assert_eq!(newest["title"], c);
    assert_eq!(newest["chapter"], c3);
    assert_eq!(newest["page"], 15);
    assert_eq!(newest["totalPages"], 15);
    assert_eq!(newest["finished"], true);
    assert_eq!(newest["readAt"], 3000);
    assert!(newest["updatedAt"].as_i64().unwrap() > 0, "updatedAt must be set");
    assert_eq!(items[1]["finished"], true);
    assert_eq!(items[2]["finished"], false);
    assert_eq!(items[2]["chapter"]["number"], 1.0);

    // Upsert by title key: moves to front, no duplicate.
    let c1b = chapter("SRC:a:c9", "c9", "Chapter 9", 9.0);
    t.ok("history.update", json!({
        "title": a, "chapter": c1b, "page": 7, "totalPages": 20, "finished": false, "readAt": 4000
    }));
    let list = t.ok("history.list", json!({}));
    let items = list["items"].as_array().unwrap();
    assert_eq!(items.len(), 3);
    let keys: Vec<&str> = items.iter().map(|i| i["title"]["key"].as_str().unwrap()).collect();
    assert_eq!(keys, vec!["SRC:a", "SRC:c", "SRC:b"]);
    assert_eq!(items[0]["chapter"]["key"], "SRC:a:c9");
    assert_eq!(items[0]["page"], 7);
    assert_eq!(items[0]["readAt"], 4000);

    // Limit handling.
    let two = t.ok("history.list", json!({"limit": 2}));
    assert_eq!(two["items"].as_array().unwrap().len(), 2);
    let zero = t.ok("history.list", json!({"limit": 0}));
    assert!(zero["items"].as_array().unwrap().is_empty());
    let null_limit = t.ok("history.list", json!({"limit": null}));
    assert_eq!(null_limit["items"].as_array().unwrap().len(), 3);

    // Remove by title key.
    assert_eq!(t.ok("history.remove", json!({"key": "SRC:b"})), json!({"ok": true}));
    let list = t.ok("history.list", json!({}));
    let keys: Vec<&str> = list["items"].as_array().unwrap().iter().map(|i| i["title"]["key"].as_str().unwrap()).collect();
    assert_eq!(keys, vec!["SRC:a", "SRC:c"]);
    // Removing a missing key succeeds.
    assert_eq!(t.ok("history.remove", json!({"key": "SRC:nope"})), json!({"ok": true}));

    // Clear.
    assert_eq!(t.ok("history.clear", json!({})), json!({"ok": true}));
    assert!(t.ok("history.list", json!({}))["items"].as_array().unwrap().is_empty());
    assert!(t.err("history.remove", json!({})).contains("key"));
}

#[test]
fn history_accepts_missing_optional_params() {
    let t = TestCore::new();
    let a = title("SRC:a", "Alpha");
    // Missing chapter/page/totalPages/finished/readAt: everything defaults.
    let data = t.ok("history.update", json!({"title": a}));
    assert_eq!(data, json!({"ok": true}));
    let list = t.ok("history.list", json!({}));
    let item = &list["items"][0];
    assert_eq!(item["title"]["key"], "SRC:a");
    assert_eq!(item["page"], 0);
    assert_eq!(item["totalPages"], 0);
    assert_eq!(item["finished"], false);
    assert!(item["readAt"].as_i64().unwrap() > 0, "missing readAt should default to now");
    let ch = &item["chapter"];
    assert_eq!(ch["key"], "");
    assert_eq!(ch["title"], "");
    assert_eq!(ch["number"], 0.0);
    assert_eq!(ch["volume"], 0);
    assert_eq!(ch["scanlator"], Value::Null);
    assert_eq!(ch["branch"], Value::Null);
    assert_eq!(ch["uploadDate"], 0);

    // readAt = 0 also falls back to now; negative page is clamped to 0.
    t.ok("history.update", json!({"title": title("SRC:b", "Beta"), "readAt": 0, "page": -5, "totalPages": -1}));
    let list = t.ok("history.list", json!({}));
    let item = &list["items"][0];
    assert_eq!(item["title"]["key"], "SRC:b");
    assert_eq!(item["page"], 0);
    assert_eq!(item["totalPages"], 0);
    assert!(item["readAt"].as_i64().unwrap() > 0);

    // Title is required.
    assert!(t.err("history.update", json!({})).contains("title.key"));
    assert!(t.err("history.update", json!({"chapter": chapter("SRC:x:1", "1", "1", 1.0)})).contains("title.key"));
}

// ---------------------------------------------------------------------------
// Saved searches
// ---------------------------------------------------------------------------

fn wait_next_ms() {
    std::thread::sleep(Duration::from_millis(5));
}

#[test]
fn saved_searches_save_list_update_delete() {
    let t = TestCore::new();
    assert!(t.ok("saved.list", json!({}))["items"].as_array().unwrap().is_empty());

    let filter = json!({
        "includeTags": ["isekai", "fantasy"],
        "excludeTags": ["harem"],
        "tagMode": "all",
        "states": ["ONGOING"],
        "types": ["MANGA"],
        "contentRatings": ["SAFE", "SUGGESTIVE"],
        "yearFrom": 2015,
        "yearTo": null,
        "sort": "rating"
    });
    let data = t.ok("saved.save", json!({
        "id": null, "name": "Исекай + фэнтези", "query": "isekai", "filter": filter
    }));
    let item = &data["item"];
    let id1 = item["id"].as_str().unwrap().to_string();
    assert_eq!(id1.len(), 36, "expected uuid, got {id1}");
    assert_eq!(&id1[14..15], "4", "expected uuid v4, got {id1}");
    assert_eq!(item["name"], "Исекай + фэнтези");
    assert_eq!(item["query"], "isekai");
    assert_eq!(item["filter"], filter);
    let created1 = item["createdAt"].as_i64().unwrap();
    let updated1 = item["updatedAt"].as_i64().unwrap();
    assert!(created1 > 0);
    assert_eq!(created1, updated1);

    // Missing id (key absent) also generates a fresh uuid.
    wait_next_ms();
    let data2 = t.ok("saved.save", json!({"name": "Second", "query": "", "filter": {"includeTags": ["romance"]}}));
    let id2 = data2["item"]["id"].as_str().unwrap().to_string();
    assert_ne!(id1, id2);
    assert_eq!(id2.len(), 36);
    let filter2 = &data2["item"]["filter"];
    assert_eq!(filter2["includeTags"], json!(["romance"]));
    assert_eq!(filter2["excludeTags"], json!([]));
    assert_eq!(filter2["tagMode"], "all");
    assert_eq!(filter2["sort"], "relevance");
    assert_eq!(filter2["yearFrom"], Value::Null);
    assert_eq!(filter2["yearTo"], Value::Null);

    // Explicit id inserts; updating it preserves createdAt and bumps updatedAt.
    wait_next_ms();
    let data3 = t.ok("saved.save", json!({"id": "fixed-id", "name": "A", "query": "x", "filter": {}}));
    assert_eq!(data3["item"]["id"], "fixed-id");
    let created3 = data3["item"]["createdAt"].as_i64().unwrap();
    let updated3 = data3["item"]["updatedAt"].as_i64().unwrap();
    assert!(created3 > 0);

    wait_next_ms();
    let data4 = t.ok("saved.save", json!({
        "id": "fixed-id", "name": "B", "query": "", "filter": {"sort": "newest", "tagMode": "any"}
    }));
    assert_eq!(data4["item"]["id"], "fixed-id");
    assert_eq!(data4["item"]["name"], "B");
    assert_eq!(data4["item"]["query"], "");
    assert_eq!(data4["item"]["filter"]["sort"], "newest");
    assert_eq!(data4["item"]["filter"]["tagMode"], "any");
    assert_eq!(data4["item"]["createdAt"], created3, "createdAt must be preserved on update");
    assert!(
        data4["item"]["updatedAt"].as_i64().unwrap() > updated3,
        "updatedAt must advance on update"
    );

    // List: most recently updated first, exactly 3 entries.
    let list = t.ok("saved.list", json!({}));
    let items = list["items"].as_array().unwrap();
    assert_eq!(items.len(), 3);
    let ids: Vec<&str> = items.iter().map(|i| i["id"].as_str().unwrap()).collect();
    assert_eq!(ids, vec!["fixed-id", id2.as_str(), id1.as_str()]);
    for item in items {
        for field in ["id", "name", "query", "filter", "createdAt", "updatedAt"] {
            assert!(item.get(field).is_some(), "saved item missing {field}");
        }
    }

    // Lenient defaults: missing filter/query/name -> defaults; null tagMode/sort
    // are normalized; unknown sort becomes relevance.
    let lenient = t.ok("saved.save", json!({
        "name": "Lenient", "filter": {"tagMode": null, "sort": null}
    }));
    assert_eq!(lenient["item"]["query"], "");
    assert_eq!(lenient["item"]["filter"]["tagMode"], "all");
    assert_eq!(lenient["item"]["filter"]["sort"], "relevance");

    let normalized = t.ok("saved.save", json!({
        "name": "Norm", "filter": {"tagMode": "ANY", "sort": "weird-sort"}
    }));
    assert_eq!(normalized["item"]["filter"]["tagMode"], "any");
    assert_eq!(normalized["item"]["filter"]["sort"], "relevance");

    // Delete.
    assert_eq!(t.ok("saved.delete", json!({"id": "fixed-id"})), json!({"ok": true}));
    let list = t.ok("saved.list", json!({}));
    assert_eq!(list["items"].as_array().unwrap().len(), 4);
    assert!(list["items"].as_array().unwrap().iter().all(|i| i["id"] != "fixed-id"));
    // Deleting a missing id is idempotent.
    assert_eq!(t.ok("saved.delete", json!({"id": "nope"})), json!({"ok": true}));
    assert!(t.err("saved.delete", json!({})).contains("id"));
    assert!(t.err("saved.delete", json!({"id": "  "})).contains("id"));
}

#[test]
fn saved_search_previously_created_uuid_can_be_updated() {
    let t = TestCore::new();
    let first = t.ok("saved.save", json!({"name": "One", "query": "q1", "filter": {"includeTags": ["action"]}}));
    let id = first["item"]["id"].as_str().unwrap().to_string();
    let created = first["item"]["createdAt"].as_i64().unwrap();
    wait_next_ms();
    let second = t.ok("saved.save", json!({
        "id": id, "name": "One Updated", "query": "q2", "filter": {"includeTags": ["action", "fantasy"]}
    }));
    assert_eq!(second["item"]["id"], id);
    assert_eq!(second["item"]["createdAt"], created);
    assert_eq!(second["item"]["name"], "One Updated");
    assert_eq!(second["item"]["filter"]["includeTags"], json!(["action", "fantasy"]));
    let list = t.ok("saved.list", json!({}));
    assert_eq!(list["items"].as_array().unwrap().len(), 1);
}
