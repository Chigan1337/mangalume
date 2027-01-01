//! v0.2.0 feature tests: read marks, update snapshots/inbox, alternatives,
//! library migration, taste-graph similar titles, backup/restore and stats.

mod common;

use std::time::Duration;

use common::{chapter, item_keys, tag, title, TestCore};
use serde_json::{json, Value};

fn chapter_upload(key: &str, id: &str, name: &str, number: f64, upload_date: i64) -> Value {
    let mut value = chapter(key, id, name, number);
    value["uploadDate"] = json!(upload_date);
    value
}

fn read_pairs(list: &Value) -> Vec<(String, String)> {
    list["items"]
        .as_array()
        .expect("items")
        .iter()
        .map(|item| {
            (
                item["titleKey"].as_str().unwrap().to_string(),
                item["chapterKey"].as_str().unwrap().to_string(),
            )
        })
        .collect()
}

fn inbox_chapter_keys(list: &Value) -> Vec<Vec<String>> {
    list["items"]
        .as_array()
        .expect("items")
        .iter()
        .map(|item| {
            item["newChapters"]
                .as_array()
                .unwrap()
                .iter()
                .map(|ch| ch["key"].as_str().unwrap().to_string())
                .collect()
        })
        .collect()
}

// ---------------------------------------------------------------------------
// 1. Reading state
// ---------------------------------------------------------------------------

#[test]
fn read_set_list_and_mark_all() {
    let t = TestCore::new();
    assert_eq!(t.ok("read.list", json!({})), json!({"items": []}));
    assert_eq!(t.ok("read.list", json!({"titleKey": null})), json!({"items": []}));
    assert_eq!(t.ok("read.list", json!({"titleKey": ""})), json!({"items": []}));

    assert_eq!(
        t.ok("read.set", json!({"titleKey": "B", "chapterKey": "c2", "read": true, "readAt": 5000})),
        json!({"ok": true})
    );
    t.ok("read.set", json!({"titleKey": "A", "chapterKey": "c2", "read": true, "readAt": 1000}));
    t.ok("read.set", json!({"titleKey": "A", "chapterKey": "c1", "read": true, "readAt": 2000}));
    // Missing readAt falls back to the current time.
    assert_eq!(
        t.ok("read.set", json!({"titleKey": "A", "chapterKey": "c3", "read": true})),
        json!({"ok": true})
    );

    let all = t.ok("read.list", json!({}));
    assert_eq!(
        read_pairs(&all),
        vec![
            ("A".to_string(), "c1".to_string()),
            ("A".to_string(), "c2".to_string()),
            ("A".to_string(), "c3".to_string()),
            ("B".to_string(), "c2".to_string()),
        ]
    );
    assert_eq!(all["items"][0], json!({"titleKey": "A", "chapterKey": "c1", "readAt": 2000}));
    assert_eq!(all["items"][1]["readAt"], 1000);
    assert!(all["items"][2]["readAt"].as_i64().unwrap() > 0);
    assert_eq!(all["items"][3]["readAt"], 5000);

    // Filter by titleKey; blank/absent means all.
    let only_a = t.ok("read.list", json!({"titleKey": "A"}));
    assert_eq!(read_pairs(&only_a).len(), 3);
    assert_eq!(t.ok("read.list", json!({"titleKey": "  "}))["items"].as_array().unwrap().len(), 4);
    assert_eq!(t.ok("read.list", json!({"titleKey": null}))["items"].as_array().unwrap().len(), 4);

    // Upsert updates readAt without duplicating.
    t.ok("read.set", json!({"titleKey": "A", "chapterKey": "c1", "read": true, "readAt": 7777}));
    let only_a = t.ok("read.list", json!({"titleKey": "A"}));
    assert_eq!(only_a["items"].as_array().unwrap().len(), 3);
    assert_eq!(only_a["items"][0]["readAt"], 7777);

    // read=false deletes one row; deleting a missing row is a success.
    assert_eq!(
        t.ok("read.set", json!({"titleKey": "A", "chapterKey": "c2", "read": false})),
        json!({"ok": true})
    );
    assert_eq!(
        t.ok("read.set", json!({"titleKey": "A", "chapterKey": "nope", "read": false})),
        json!({"ok": true})
    );
    let only_a = t.ok("read.list", json!({"titleKey": "A"}));
    assert_eq!(
        read_pairs(&only_a),
        vec![("A".to_string(), "c1".to_string()), ("A".to_string(), "c3".to_string())]
    );

    // markAll read=true with explicit readAt.
    assert_eq!(
        t.ok("read.markAll", json!({
            "titleKey": "A", "chapterKeys": ["c4", "c2"], "read": true, "readAt": 4242
        })),
        json!({"ok": true})
    );
    let only_a = t.ok("read.list", json!({"titleKey": "A"}));
    assert_eq!(
        read_pairs(&only_a),
        vec![
            ("A".to_string(), "c1".to_string()),
            ("A".to_string(), "c2".to_string()),
            ("A".to_string(), "c3".to_string()),
            ("A".to_string(), "c4".to_string()),
        ]
    );
    assert_eq!(only_a["items"][1]["readAt"], 4242);
    assert_eq!(only_a["items"][3]["readAt"], 4242);

    // markAll read=false deletes only listed rows; empty list is a no-op.
    t.ok("read.markAll", json!({
        "titleKey": "A", "chapterKeys": ["c1", "c3", "missing"], "read": false
    }));
    let only_a = t.ok("read.list", json!({"titleKey": "A"}));
    assert_eq!(
        read_pairs(&only_a),
        vec![("A".to_string(), "c2".to_string()), ("A".to_string(), "c4".to_string())]
    );
    assert_eq!(
        t.ok("read.markAll", json!({"titleKey": "A", "chapterKeys": [], "read": false})),
        json!({"ok": true})
    );
    assert_eq!(t.ok("read.list", json!({"titleKey": "A"}))["items"].as_array().unwrap().len(), 2);

    // markAll read=true without readAt uses now.
    t.ok("read.markAll", json!({"titleKey": "B", "chapterKeys": ["c9"], "read": true}));
    let only_b = t.ok("read.list", json!({"titleKey": "B"}));
    assert_eq!(
        read_pairs(&only_b),
        vec![("B".to_string(), "c2".to_string()), ("B".to_string(), "c9".to_string())]
    );
    assert_eq!(only_b["items"][0]["readAt"], 5000);
    assert!(only_b["items"][1]["readAt"].as_i64().unwrap() > 0);

    // Validation.
    assert!(t.err("read.set", json!({"titleKey": "", "chapterKey": "c1", "read": true})).contains("titleKey"));
    assert!(t.err("read.set", json!({"titleKey": "A", "chapterKey": "  ", "read": true})).contains("chapterKey"));
    assert!(t.err("read.markAll", json!({"titleKey": "", "chapterKeys": ["c1"], "read": true})).contains("titleKey"));
}

// ---------------------------------------------------------------------------
// 2. Chapter snapshots / update inbox
// ---------------------------------------------------------------------------

#[test]
fn updates_baseline_diff_inbox_ack_and_library_cleanup() {
    let t = TestCore::new();
    let a = title("SRC:a", "Alpha");
    let b = title("SRC:b", "Beta");
    t.ok("library.add", json!({"title": a}));
    t.ok("library.add", json!({"title": b}));

    let a1 = chapter_upload("SRC:a:1", "1", "One", 1.0, 100);
    let a2 = chapter_upload("SRC:a:2", "2", "Two", 2.0, 200);
    let a3 = chapter_upload("SRC:a:3", "3", "Three", 3.0, 300);
    let a4 = chapter_upload("SRC:a:4", "4", "Four", 4.0, 400);
    let a5 = chapter_upload("SRC:a:5", "5", "Five", 5.0, 500);

    // First sync is always a baseline: snapshot stored, inbox cleared.
    let base = t.ok("updates.sync", json!({"title": a, "chapters": [a1, a2]}));
    assert_eq!(base, json!({"isBaseline": true, "newChapters": [], "total": 2}));
    assert_eq!(t.ok("updates.list", json!({})), json!({"items": []}));

    // New keys are diffed; newChapters keep input order.
    let diff = t.ok("updates.sync", json!({"title": a, "chapters": [a3, a1, a4, a2]}));
    assert_eq!(diff["isBaseline"], false);
    assert_eq!(diff["total"], 4);
    let new_keys: Vec<&str> = diff["newChapters"].as_array().unwrap().iter().map(|c| c["key"].as_str().unwrap()).collect();
    assert_eq!(new_keys, vec!["SRC:a:3", "SRC:a:4"]);
    assert_eq!(diff["newChapters"][0]["uploadDate"], 300);
    assert_eq!(diff["newChapters"][1]["title"], "Four");

    let inbox = t.ok("updates.list", json!({}));
    let items = inbox["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    assert_eq!(items[0]["title"]["key"], "SRC:a");
    assert_eq!(items[0]["title"]["title"], "Alpha");
    let checked_at = items[0]["checkedAt"].as_i64().unwrap();
    assert!(checked_at > 0);
    assert_eq!(inbox_chapter_keys(&inbox), vec![vec!["SRC:a:3".to_string(), "SRC:a:4".to_string()]]);

    // A later sync adds one new chapter; old inbox rows stay deduped in snapshot order.
    let diff2 = t.ok("updates.sync", json!({"title": a, "chapters": [a3, a1, a4, a2, a5]}));
    assert_eq!(diff2["total"], 5);
    assert_eq!(diff2["newChapters"].as_array().unwrap().len(), 1);
    assert_eq!(diff2["newChapters"][0]["key"], "SRC:a:5");
    let inbox = t.ok("updates.list", json!({}));
    assert_eq!(
        inbox_chapter_keys(&inbox),
        vec![vec!["SRC:a:3".to_string(), "SRC:a:4".to_string(), "SRC:a:5".to_string()]]
    );

    // Ack one chapter, a missing chapter, then all.
    assert_eq!(
        t.ok("updates.ack", json!({"titleKey": "SRC:a", "chapterKeys": ["SRC:a:3"]})),
        json!({"ok": true})
    );
    let inbox = t.ok("updates.list", json!({}));
    assert_eq!(
        inbox_chapter_keys(&inbox),
        vec![vec!["SRC:a:4".to_string(), "SRC:a:5".to_string()]]
    );
    t.ok("updates.ack", json!({"titleKey": "SRC:a", "chapterKeys": ["missing"]}));
    assert_eq!(inbox_chapter_keys(&t.ok("updates.list", json!({}))).len(), 1);
    assert_eq!(t.ok("updates.ack", json!({"titleKey": "SRC:a"})), json!({"ok": true}));
    assert_eq!(t.ok("updates.list", json!({})), json!({"items": []}));
    // Ack for a title with no inbox rows is idempotent.
    assert_eq!(t.ok("updates.ack", json!({"titleKey": "SRC:none"})), json!({"ok": true}));

    // baseline=true replaces the snapshot and clears pending inbox rows.
    let a6 = chapter_upload("SRC:a:6", "6", "Six", 6.0, 600);
    let a9 = chapter_upload("SRC:a:9", "9", "Nine", 9.0, 900);
    let a10 = chapter_upload("SRC:a:10", "10", "Ten", 10.0, 1000);
    let add = t.ok("updates.sync", json!({"title": a, "chapters": [a3, a1, a4, a2, a5, a6]}));
    assert_eq!(add["newChapters"][0]["key"], "SRC:a:6");
    assert_eq!(t.ok("updates.list", json!({}))["items"].as_array().unwrap().len(), 1);
    let reset = t.ok("updates.sync", json!({"title": a, "chapters": [a9], "baseline": true}));
    assert_eq!(reset, json!({"isBaseline": true, "newChapters": [], "total": 1}));
    assert_eq!(t.ok("updates.list", json!({})), json!({"items": []}));
    let after_reset = t.ok("updates.sync", json!({"title": a, "chapters": [a9, a10]}));
    assert_eq!(after_reset["isBaseline"], false);
    assert_eq!(after_reset["newChapters"].as_array().unwrap().len(), 1);
    assert_eq!(after_reset["newChapters"][0]["key"], "SRC:a:10");

    // Title B: baseline, then new chapter, synced after A.
    std::thread::sleep(Duration::from_millis(5));
    let b1 = chapter_upload("SRC:b:1", "1", "B One", 1.0, 100);
    let b2 = chapter_upload("SRC:b:2", "2", "B Two", 2.0, 200);
    let b3 = chapter_upload("SRC:b:3", "3", "B Three", 3.0, 300);
    let b_base = t.ok("updates.sync", json!({"title": b, "chapters": [b1]}));
    assert_eq!(b_base, json!({"isBaseline": true, "newChapters": [], "total": 1}));
    let b_diff = t.ok("updates.sync", json!({"title": b, "chapters": [b1, b2]}));
    assert_eq!(b_diff["newChapters"][0]["key"], "SRC:b:2");

    // Both titles in inbox, newest checkedAt first.
    let inbox = t.ok("updates.list", json!({}));
    let title_keys: Vec<&str> = inbox["items"].as_array().unwrap().iter().map(|i| i["title"]["key"].as_str().unwrap()).collect();
    assert_eq!(title_keys, vec!["SRC:b", "SRC:a"]);
    assert!(inbox["items"][0]["checkedAt"].as_i64().unwrap() >= inbox["items"][1]["checkedAt"].as_i64().unwrap());
    assert_eq!(
        inbox_chapter_keys(&inbox),
        vec![vec!["SRC:b:2".to_string()], vec!["SRC:a:10".to_string()]]
    );

    // Removing a title from the library prunes its inbox and snapshot rows on updates.list.
    t.ok("library.remove", json!({"key": "SRC:b"}));
    let inbox = t.ok("updates.list", json!({}));
    let title_keys: Vec<&str> = inbox["items"].as_array().unwrap().iter().map(|i| i["title"]["key"].as_str().unwrap()).collect();
    assert_eq!(title_keys, vec!["SRC:a"]);
    // Re-adding B does not resurrect the pruned inbox nor the snapshot.
    t.ok("library.add", json!({"title": b}));
    assert_eq!(inbox_chapter_keys(&t.ok("updates.list", json!({}))), vec![vec!["SRC:a:10".to_string()]]);
    let b_again = t.ok("updates.sync", json!({"title": b, "chapters": [b1, b2, b3]}));
    assert_eq!(b_again, json!({"isBaseline": true, "newChapters": [], "total": 3}));

    // Validation.
    assert!(t.err("updates.sync", json!({"chapters": []})).contains("title.key"));
    assert!(t.err("updates.ack", json!({})).contains("titleKey"));
}

// ---------------------------------------------------------------------------
// 3. Alternatives & migration
// ---------------------------------------------------------------------------

#[test]
fn alternatives_match_by_title_alt_title_and_author_tokens() {
    let t = TestCore::new();
    let mut seed = title("SRC:a", "Isekai Chef");
    seed["altTitles"] = json!(["Повар в другом мире"]);
    seed["authors"] = json!(["Aiko Tanaka"]);
    seed["rating"] = json!(4.0);

    let mut exact = title("OTHER:exact", "isekai chef!");
    exact["rating"] = json!(3.0);

    let mut adult_exact = title("OTHER:adult", "Isekai Chef");
    adult_exact["rating"] = json!(5.0);
    adult_exact["contentRating"] = json!("ADULT");

    let mut alt = title("OTHER:alt", "Chef's Other World");
    alt["altTitles"] = json!(["повар в другом мире!"]);
    alt["rating"] = json!(4.5);

    let mut tok_low = title("OTHER:tok1", "Isekai Chef Adventures");
    tok_low["authors"] = json!(["aiko tanaka"]);
    tok_low["rating"] = json!(4.2);

    let mut tok_high = title("OTHER:tok3", "Isekai Chef Story");
    tok_high["authors"] = json!(["Aiko Tanaka", "Co Author"]);
    tok_high["rating"] = json!(4.8);

    // Same author but Jaccard 2/4 = 0.5 < 0.6 -> excluded.
    let mut tok_below = title("OTHER:tok2", "Isekai Chef Adventures Reborn");
    tok_below["authors"] = json!(["Aiko Tanaka"]);

    // High token overlap without a shared non-empty author -> excluded.
    let mut no_author = title("OTHER:noauthor", "Isekai Chef Adventures");
    no_author["authors"] = json!([]);

    // Same author, disjoint title -> excluded.
    let mut same_author_only = title("OTHER:authoronly", "Completely Different");
    same_author_only["authors"] = json!(["Aiko Tanaka"]);

    let unrelated = title("OTHER:unrelated", "Space Detectives");

    // Cyrillic + ё normalization pair.
    let ru_seed = title("RU:x", "Сёдзё и Тьма");
    let ru_alt = title("RU:y", "седзе и тьма!");

    let data = t.ok("catalog.index", json!({"titles": [
        seed, exact, adult_exact, alt, tok_low, tok_high, tok_below, no_author,
        same_author_only, unrelated, ru_seed, ru_alt
    ]}));
    assert_eq!(data, json!({"indexed": 12}));

    // Default limit: all 5 matching candidates, ordered exact title (rating desc),
    // alt title, author/token (token score desc, rating desc).
    let result = t.ok("catalog.alternatives", json!({"titleKey": "SRC:a"}));
    assert_eq!(
        item_keys(&result),
        vec!["OTHER:adult", "OTHER:exact", "OTHER:alt", "OTHER:tok3", "OTHER:tok1"]
    );
    // Adult candidate is returned like any other (UI filters 18+).
    assert_eq!(result["items"][0]["contentRating"], "ADULT");
    // Seed itself never appears.
    assert!(item_keys(&result).iter().all(|k| k != "SRC:a"));

    // Limit is applied after ordering.
    assert_eq!(
        item_keys(&t.ok("catalog.alternatives", json!({"titleKey": "SRC:a", "limit": 2}))),
        vec!["OTHER:adult", "OTHER:exact"]
    );
    assert_eq!(
        item_keys(&t.ok("catalog.alternatives", json!({"titleKey": "SRC:a", "limit": 1}))),
        vec!["OTHER:adult"]
    );
    assert_eq!(
        item_keys(&t.ok("catalog.alternatives", json!({"titleKey": "SRC:a", "limit": 0}))),
        Vec::<String>::new()
    );

    // Unknown key -> empty; punctuation/case/ё-insensitive title equality works.
    assert_eq!(t.ok("catalog.alternatives", json!({"titleKey": "SRC:nope"})), json!({"items": []}));
    assert_eq!(
        item_keys(&t.ok("catalog.alternatives", json!({"titleKey": "RU:x"}))),
        vec!["RU:y"]
    );
    assert!(t.err("catalog.alternatives", json!({"titleKey": " "})).contains("titleKey"));
}

#[test]
fn library_migrate_moves_history_progress_and_library_entry() {
    let t = TestCore::new();
    let old_a = title("OLD:1", "Old Name");
    let keep = title("KEEP:1", "Keep Me");
    t.ok("library.add", json!({"title": old_a}));
    t.ok("library.add", json!({"title": keep}));

    let old_ch = chapter("OLD:1:c5", "ch5", "Chapter 5", 5.0);
    t.ok("history.update", json!({
        "title": old_a, "chapter": old_ch, "page": 7, "totalPages": 20,
        "finished": false, "readAt": 1000
    }));

    // Move without explicit chapter/page/finished: chapter key is remapped,
    // existing progress is preserved and readAt keeps its original value.
    let before = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64;
    let new_a = title("NEW:9", "New Name");
    let result = t.ok("library.migrate", json!({"fromKey": "OLD:1", "toTitle": new_a}));
    assert_eq!(result, json!({"ok": true, "movedHistory": true}));

    assert_eq!(t.ok("library.contains", json!({"key": "OLD:1"})), json!({"contains": false}));
    assert_eq!(t.ok("library.contains", json!({"key": "NEW:9"})), json!({"contains": true}));
    assert_eq!(t.ok("library.contains", json!({"key": "KEEP:1"})), json!({"contains": true}));
    assert_eq!(t.ok("library.list", json!({}))["items"].as_array().unwrap().len(), 2);

    let history = t.ok("history.list", json!({}));
    let items = history["items"].as_array().unwrap();
    assert_eq!(items.len(), 1);
    let entry = &items[0];
    assert_eq!(entry["title"], new_a);
    assert_eq!(entry["chapter"]["key"], "NEW:ch5");
    assert_eq!(entry["chapter"]["id"], "ch5");
    assert_eq!(entry["chapter"]["sourceId"], "NEW");
    assert_eq!(entry["chapter"]["title"], "Chapter 5");
    assert_eq!(entry["chapter"]["number"], 5.0);
    assert_eq!(entry["page"], 7);
    assert_eq!(entry["totalPages"], 20);
    assert_eq!(entry["finished"], false);
    let read_at = entry["readAt"].as_i64().unwrap();
    assert_eq!(read_at, 1000, "readAt must be preserved across migration");
    assert!(entry["updatedAt"].as_i64().unwrap() >= before, "updatedAt is refreshed");

    // Explicit chapter + page/totalPages/finished override everything.
    let old_b = title("OLD:2", "Old Two");
    t.ok("library.add", json!({"title": old_b}));
    t.ok("history.update", json!({
        "title": old_b, "chapter": chapter("OLD:2:c2", "c2", "Old Two Ch", 2.0),
        "page": 2, "totalPages": 10, "finished": false, "readAt": 2000
    }));
    let new_b = title("NEW:10", "New Ten");
    let explicit_ch = chapter("NEW:10:custom", "custom", "Explicit", 7.0);
    let result = t.ok("library.migrate", json!({
        "fromKey": "OLD:2", "toTitle": new_b, "chapter": explicit_ch,
        "page": 1, "totalPages": 50, "finished": true
    }));
    assert_eq!(result, json!({"ok": true, "movedHistory": true}));
    let history = t.ok("history.list", json!({}));
    let entry = history["items"].as_array().unwrap().iter().find(|i| i["title"]["key"] == "NEW:10").unwrap();
    assert_eq!(entry["title"], new_b);
    assert_eq!(entry["chapter"], explicit_ch);
    assert_eq!(entry["page"], 1);
    assert_eq!(entry["totalPages"], 50);
    assert_eq!(entry["finished"], true);
    assert!(history["items"].as_array().unwrap().iter().all(|i| i["title"]["key"] != "OLD:2"));

    // Partial overrides keep the remaining existing values.
    let old_c = title("OLD:4", "Old Four");
    t.ok("library.add", json!({"title": old_c}));
    t.ok("history.update", json!({
        "title": old_c, "chapter": chapter("OLD:4:c4", "c4", "Old Four Ch", 4.0),
        "page": 9, "totalPages": 30, "finished": true, "readAt": 3000
    }));
    let new_c = title("NEW:12", "New Twelve");
    let result = t.ok("library.migrate", json!({"fromKey": "OLD:4", "toTitle": new_c, "page": 12}));
    assert_eq!(result, json!({"ok": true, "movedHistory": true}));
    let history = t.ok("history.list", json!({}));
    let entry = history["items"].as_array().unwrap().iter().find(|i| i["title"]["key"] == "NEW:12").unwrap();
    assert_eq!(entry["page"], 12);
    assert_eq!(entry["totalPages"], 30);
    assert_eq!(entry["finished"], true);
    assert_eq!(entry["chapter"]["key"], "NEW:c4");

    // No history row: library is swapped, movedHistory=false, history untouched.
    let old_d = title("OLD:3", "Old Three");
    t.ok("library.add", json!({"title": old_d}));
    let history_before = t.ok("history.list", json!({}));
    let new_d = title("NEW:11", "New Eleven");
    let result = t.ok("library.migrate", json!({"fromKey": "OLD:3", "toTitle": new_d}));
    assert_eq!(result, json!({"ok": true, "movedHistory": false}));
    assert_eq!(t.ok("history.list", json!({})), history_before);
    assert_eq!(t.ok("library.contains", json!({"key": "OLD:3"})), json!({"contains": false}));
    assert_eq!(t.ok("library.contains", json!({"key": "NEW:11"})), json!({"contains": true}));

    // Null optional fields are treated as absent.
    let old_e = title("OLD:5", "Old Five");
    t.ok("library.add", json!({"title": old_e}));
    let new_e = title("NEW:13", "New Thirteen");
    let result = t.ok("library.migrate", json!({
        "fromKey": "OLD:5", "toTitle": new_e, "chapter": null,
        "page": null, "totalPages": null, "finished": null
    }));
    assert_eq!(result, json!({"ok": true, "movedHistory": false}));

    // Validation.
    assert!(t.err("library.migrate", json!({"fromKey": "", "toTitle": new_e})).contains("fromKey"));
    assert!(t.err("library.migrate", json!({"fromKey": "OLD:x", "toTitle": {"key": " "}})).contains("toTitle.key"));
}

// ---------------------------------------------------------------------------
// 4. Similar titles
// ---------------------------------------------------------------------------

#[test]
fn similar_returns_shared_tag_candidates_reasons_and_excludes_seed() {
    let t = TestCore::new();
    let mut seed = title("SRC:seed", "Seed Story");
    seed["authors"] = json!(["Alice Writer"]);
    seed["tags"] = json!([tag("Исекай", "isekai"), tag("Fantasy", "fantasy"), tag("Romance", "romance")]);

    let mut shared_two_lower = title("SRC:shared2", "Two Shared");
    shared_two_lower["authors"] = json!(["Alice Writer"]);
    shared_two_lower["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]);
    shared_two_lower["rating"] = json!(3.0);

    let mut shared_one = title("OTHER:shared1", "One Shared");
    shared_one["authors"] = json!(["Bob"]);
    shared_one["tags"] = json!([tag("Isekai", "isekai")]);
    shared_one["rating"] = json!(5.0);

    // Same normalized title as SRC:shared2 -> same work, higher score wins.
    let mut better_clone = title("OTHER:better", "Two Shared!");
    better_clone["authors"] = json!(["Alice Writer"]);
    better_clone["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy"), tag("Romance", "romance")]);
    better_clone["rating"] = json!(1.0);

    let mut romance_only = title("OTHER:romance", "Romance Only");
    romance_only["authors"] = json!(["Carol"]);
    romance_only["tags"] = json!([tag("Romance", "romance")]);
    romance_only["rating"] = json!(4.0);

    let mut none_shared = title("OTHER:none", "No Shared");
    none_shared["authors"] = json!(["Dave"]);
    none_shared["tags"] = json!([tag("Sports", "sports")]);
    none_shared["rating"] = json!(5.0);

    let data = t.ok("catalog.index", json!({"titles": [
        seed, shared_two_lower, shared_one, better_clone, romance_only, none_shared
    ]}));
    assert_eq!(data, json!({"indexed": 6}));

    let result = t.ok("catalog.similar", json!({"titleKey": "SRC:seed"}));
    assert_eq!(item_keys(&result), vec!["OTHER:better", "OTHER:romance", "OTHER:shared1"]);
    // Seed excluded, zero-shared-tag candidate excluded, duplicate work deduped
    // in favour of the higher-scoring entry despite its lower rating.
    for excluded in ["SRC:seed", "OTHER:none", "SRC:shared2"] {
        assert!(item_keys(&result).iter().all(|k| k != excluded), "{excluded} must not be returned");
    }
    // reasonTags ordered by summed contribution across returned items:
    // romance (better + romance) > isekai (better + shared1) > fantasy (better).
    assert_eq!(result["reasonTags"], json!(["romance", "isekai", "fantasy"]));

    // reasonTags are recomputed over the actually returned items.
    let limited = t.ok("catalog.similar", json!({"titleKey": "SRC:seed", "limit": 2}));
    assert_eq!(item_keys(&limited), vec!["OTHER:better", "OTHER:romance"]);
    assert_eq!(limited["reasonTags"], json!(["romance", "fantasy", "isekai"]));

    // limit is clamped to 1..50 (0 -> 1).
    let clamped_low = t.ok("catalog.similar", json!({"titleKey": "SRC:seed", "limit": 0}));
    assert_eq!(item_keys(&clamped_low), vec!["OTHER:better"]);
    assert_eq!(clamped_low["reasonTags"], json!(["fantasy", "romance", "isekai"]));
    let clamped_high = t.ok("catalog.similar", json!({"titleKey": "SRC:seed", "limit": 100}));
    assert_eq!(item_keys(&clamped_high), vec!["OTHER:better", "OTHER:romance", "OTHER:shared1"]);

    // Unknown seed and tagless seed return empty lists.
    assert_eq!(
        t.ok("catalog.similar", json!({"titleKey": "SRC:missing"})),
        json!({"items": [], "reasonTags": []})
    );
    let notags = title("SRC:notags", "No Tags");
    t.ok("catalog.index", json!({"titles": [notags]}));
    assert_eq!(
        t.ok("catalog.similar", json!({"titleKey": "SRC:notags"})),
        json!({"items": [], "reasonTags": []})
    );
    assert!(t.err("catalog.similar", json!({"titleKey": ""})).contains("titleKey"));
}

#[test]
fn similar_primary_author_bonus_breaks_single_tag_tie() {
    let t = TestCore::new();
    let mut seed = title("S:seed", "Seed");
    seed["authors"] = json!(["Alice"]);
    seed["tags"] = json!([tag("Fantasy", "fantasy")]);

    let mut same_author = title("S:same", "Same Author");
    same_author["authors"] = json!(["alice"]);
    same_author["tags"] = json!([tag("Fantasy", "fantasy")]);
    same_author["rating"] = json!(1.0);

    let mut other_author = title("S:other", "Other Author");
    other_author["authors"] = json!(["Bob"]);
    other_author["tags"] = json!([tag("Fantasy", "fantasy")]);
    other_author["rating"] = json!(5.0);

    t.ok("catalog.index", json!({"titles": [seed, same_author, other_author]}));
    let result = t.ok("catalog.similar", json!({"titleKey": "S:seed"}));
    assert_eq!(item_keys(&result), vec!["S:same", "S:other"]);
    assert_eq!(result["reasonTags"], json!(["fantasy"]));
}

// ---------------------------------------------------------------------------
// 5. Backup / restore
// ---------------------------------------------------------------------------

#[test]
fn backup_export_import_roundtrip_and_invalid_data_rollback() {
    let t = TestCore::new();
    let lib_a = title("SRC:a", "Alpha");
    let mut lib_b = title("SRC:b", "Beta");
    lib_b["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy")]);
    lib_b["authors"] = json!(["Author B"]);
    t.ok("library.add", json!({"title": lib_a}));
    t.ok("library.add", json!({"title": lib_b}));

    let ch_a = chapter("SRC:a:1", "1", "A One", 1.0);
    let ch_b = chapter("SRC:b:2", "2", "B Two", 2.0);
    t.ok("history.update", json!({
        "title": lib_a, "chapter": ch_a, "page": 3, "totalPages": 10,
        "finished": false, "readAt": 1111
    }));
    t.ok("history.update", json!({
        "title": lib_b, "chapter": ch_b, "page": 9, "totalPages": 9,
        "finished": true, "readAt": 2222
    }));

    let saved1 = t.ok("saved.save", json!({
        "id": "s1", "name": "First", "query": "isekai",
        "filter": {"includeTags": ["isekai"], "sort": "rating"}
    }));
    let saved2 = t.ok("saved.save", json!({
        "id": "s2", "name": "Second", "query": "", "filter": {}
    }));
    assert_eq!(saved1["item"]["id"], "s1");
    assert_eq!(saved2["item"]["id"], "s2");

    t.ok("read.set", json!({"titleKey": "SRC:a", "chapterKey": "c1", "read": true, "readAt": 500}));
    t.ok("read.set", json!({"titleKey": "SRC:b", "chapterKey": "c2", "read": true, "readAt": 600}));
    t.ok("read.set", json!({"titleKey": "SRC:outside", "chapterKey": "c9", "read": true, "readAt": 700}));

    // Catalog index must survive import.
    let idx_a = title("IDX:a", "Indexed A");
    let idx_b = title("IDX:b", "Indexed B");
    t.ok("catalog.index", json!({"titles": [idx_a, idx_b]}));

    // Snapshot + pending inbox must be cleared by import.
    t.ok("updates.sync", json!({"title": lib_a, "chapters": [ch_a]}));
    let ch_a2 = chapter("SRC:a:2", "2", "A Two", 2.0);
    t.ok("updates.sync", json!({"title": lib_a, "chapters": [ch_a, ch_a2]}));
    assert_eq!(t.ok("updates.list", json!({}))["items"].as_array().unwrap().len(), 1);

    let exported = t.ok("backup.export", json!({}));
    let exported_at = exported["exportedAt"].as_i64().unwrap();
    assert!(exported_at > 0);
    let data = exported["data"].as_str().unwrap().to_string();
    assert!(!data.contains('\n'), "backup data must be compact JSON");
    let payload: Value = serde_json::from_str(&data).unwrap();
    let object = payload.as_object().unwrap();
    let mut keys: Vec<&str> = object.keys().map(String::as_str).collect();
    keys.sort_unstable();
    assert_eq!(
        keys,
        vec![
            "categories",
            "categoryAssignments",
            "exportedAt",
            "history",
            "library",
            "read",
            "saved",
            "schema"
        ]
    );
    assert_eq!(payload["schema"], 1);
    assert_eq!(payload["exportedAt"], exported_at);
    assert_eq!(payload["library"], t.ok("library.list", json!({}))["items"]);
    assert_eq!(payload["history"], t.ok("history.list", json!({}))["items"]);
    assert_eq!(payload["saved"], t.ok("saved.list", json!({}))["items"]);
    assert_eq!(payload["read"], t.ok("read.list", json!({}))["items"]);
    assert_eq!(payload["library"].as_array().unwrap().len(), 2);
    assert_eq!(payload["history"].as_array().unwrap().len(), 2);
    assert_eq!(payload["saved"].as_array().unwrap().len(), 2);
    assert_eq!(payload["read"].as_array().unwrap().len(), 3);

    // Mutate the database before restoring.
    t.ok("library.remove", json!({"key": "SRC:a"}));
    t.ok("library.add", json!({"title": title("SRC:extra", "Extra")}));
    t.ok("history.remove", json!({"key": "SRC:b"}));
    t.ok("saved.delete", json!({"id": "s1"}));
    t.ok("read.set", json!({"titleKey": "SRC:a", "chapterKey": "c1", "read": false}));

    let imported = t.ok("backup.import", json!({"data": data}));
    assert_eq!(imported, json!({"library": 2, "history": 2, "saved": 2, "read": 3}));

    assert_eq!(t.ok("library.list", json!({}))["items"], payload["library"]);
    assert_eq!(t.ok("history.list", json!({}))["items"], payload["history"]);
    assert_eq!(t.ok("saved.list", json!({}))["items"], payload["saved"]);
    assert_eq!(t.ok("read.list", json!({}))["items"], payload["read"]);
    assert_eq!(t.ok("library.contains", json!({"key": "SRC:extra"})), json!({"contains": false}));
    assert_eq!(t.ok("library.contains", json!({"key": "SRC:a"})), json!({"contains": true}));

    // Inbox/snapshot cleared: list empty and next sync for restored title is a baseline.
    assert_eq!(t.ok("updates.list", json!({})), json!({"items": []}));
    let resync = t.ok("updates.sync", json!({"title": lib_a, "chapters": [ch_a, ch_a2]}));
    assert_eq!(resync, json!({"isBaseline": true, "newChapters": [], "total": 2}));

    // Catalog index untouched by backup import.
    let catalog = t.ok("catalog.search", json!({"query": "", "filter": {}}));
    assert_eq!(catalog["indexSize"], 2);
    assert_eq!(catalog["total"], 2);
    let idx_keys: Vec<&str> = catalog["items"].as_array().unwrap().iter().map(|i| i["key"].as_str().unwrap()).collect();
    assert_eq!(idx_keys, vec!["IDX:a", "IDX:b"]);

    // Re-export gives the same four arrays.
    let reexported = t.ok("backup.export", json!({}));
    let repayload: Value = serde_json::from_str(reexported["data"].as_str().unwrap()).unwrap();
    assert_eq!(repayload["library"], payload["library"]);
    assert_eq!(repayload["history"], payload["history"]);
    assert_eq!(repayload["saved"], payload["saved"]);
    assert_eq!(repayload["read"], payload["read"]);

    // Invalid imports fail and leave the database unchanged.
    let snapshot_lists = |t: &TestCore| {
        (
            t.ok("library.list", json!({})),
            t.ok("history.list", json!({})),
            t.ok("saved.list", json!({})),
            t.ok("read.list", json!({})),
        )
    };
    let before = snapshot_lists(&t);

    // Malformed JSON.
    let msg = t.err("backup.import", json!({"data": "{not json"}));
    assert!(!msg.is_empty());
    assert_eq!(snapshot_lists(&t), before);

    // Wrong schema versions.
    let mut wrong_schema = payload.clone();
    wrong_schema["schema"] = json!(2);
    let msg = t.err("backup.import", json!({"data": wrong_schema.to_string()}));
    assert!(msg.contains("версия"), "unexpected error: {msg}");
    assert_eq!(snapshot_lists(&t), before);
    let mut missing_schema = payload.clone();
    missing_schema.as_object_mut().unwrap().remove("schema");
    assert!(t.err("backup.import", json!({"data": missing_schema.to_string()})).contains("версия"));
    assert_eq!(snapshot_lists(&t), before);

    // Invalid keys/ids are rejected before any change.
    let mut bad_library = payload.clone();
    bad_library["library"] = json!([{"key": "   ", "title": "Bad"}]);
    let msg = t.err("backup.import", json!({"data": bad_library.to_string()}));
    assert!(msg.contains("library[0].key"), "unexpected error: {msg}");
    assert_eq!(snapshot_lists(&t), before);

    let mut bad_history = payload.clone();
    bad_history["history"][0]["title"]["key"] = json!("");
    let msg = t.err("backup.import", json!({"data": bad_history.to_string()}));
    assert!(msg.contains("history[0].title.key"), "unexpected error: {msg}");
    assert_eq!(snapshot_lists(&t), before);

    let mut bad_read = payload.clone();
    bad_read["read"][0]["chapterKey"] = json!("");
    let msg = t.err("backup.import", json!({"data": bad_read.to_string()}));
    assert!(msg.contains("read[0]"), "unexpected error: {msg}");
    assert_eq!(snapshot_lists(&t), before);

    let mut bad_type = payload.clone();
    bad_type["library"] = json!("not-an-array");
    assert!(!t.err("backup.import", json!({"data": bad_type.to_string()})).is_empty());
    assert_eq!(snapshot_lists(&t), before);

    // Saved items with blank ids are skipped, valid ones imported.
    let minimal = json!({
        "schema": 1,
        "library": [],
        "history": [],
        "saved": [{"id": "", "name": "Blank"}, {"id": "ok", "name": "Ok", "filter": {}}],
        "read": []
    });
    let imported = t.ok("backup.import", json!({"data": minimal.to_string()}));
    assert_eq!(imported, json!({"library": 0, "history": 0, "saved": 1, "read": 0}));
    let saved = t.ok("saved.list", json!({}));
    assert_eq!(saved["items"].as_array().unwrap().len(), 1);
    assert_eq!(saved["items"][0]["id"], "ok");
    assert!(t.ok("library.list", json!({}))["items"].as_array().unwrap().is_empty());
}

// ---------------------------------------------------------------------------
// 6. Stats
// ---------------------------------------------------------------------------

#[test]
fn stats_overview_counts_tags_sources_read_marks_and_history() {
    let t = TestCore::new();
    assert_eq!(
        t.ok("stats.overview", json!({})),
        json!({
            "libraryCount": 0, "historyCount": 0, "chaptersRead": 0,
            "finishedChapters": 0, "savedSearches": 0, "topTags": [], "topSources": []
        })
    );

    // Library: SRC has 2 titles, OTHER has 2, ALT has 1.
    let mut a = title("SRC:a", "Alpha");
    a["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy"), tag("Isekai", "dup")]);
    let mut b = title("SRC:b", "Beta");
    b["tags"] = json!([tag("Исекай", "isekai-alt"), tag("Romance", "romance")]);
    let mut c = title("OTHER:c", "Gamma");
    c["tags"] = json!([tag("Isekai", "isekai"), tag("Fantasy", "fantasy"), tag("Adventure", "adventure")]);
    let mut d = title("OTHER:d", "Delta");
    d["tags"] = json!([tag("Fantasy", "fantasy")]);
    let mut e = title("ALT:e", "Epsilon");
    e["tags"] = json!([tag("Action", "action")]);
    for item in [&a, &b, &c, &d, &e] {
        t.ok("library.add", json!({"title": item}));
    }

    // History: 2 entries, one finished.
    t.ok("history.update", json!({
        "title": a, "chapter": chapter("SRC:a:1", "1", "One", 1.0),
        "page": 1, "totalPages": 10, "finished": false, "readAt": 1000
    }));
    t.ok("history.update", json!({
        "title": b, "chapter": chapter("SRC:b:2", "2", "Two", 2.0),
        "page": 10, "totalPages": 10, "finished": true, "readAt": 2000
    }));

    // Saved searches: 2.
    t.ok("saved.save", json!({"name": "One", "query": "a", "filter": {}}));
    t.ok("saved.save", json!({"name": "Two", "query": "", "filter": {"states": ["ONGOING"]}}));

    // Read marks: 3 rows including one for a title outside the library;
    // chaptersRead counts every chapter_read row.
    t.ok("read.set", json!({"titleKey": "SRC:a", "chapterKey": "1", "read": true, "readAt": 10}));
    t.ok("read.set", json!({"titleKey": "SRC:a", "chapterKey": "2", "read": true, "readAt": 20}));
    t.ok("read.set", json!({"titleKey": "SRC:outside", "chapterKey": "9", "read": true, "readAt": 30}));
    t.ok("read.set", json!({"titleKey": "SRC:a", "chapterKey": "2", "read": false}));

    let stats = t.ok("stats.overview", json!({}));
    assert_eq!(stats["libraryCount"], 5);
    assert_eq!(stats["historyCount"], 2);
    assert_eq!(stats["chaptersRead"], 2);
    assert_eq!(stats["finishedChapters"], 1);
    assert_eq!(stats["savedSearches"], 2);
    // Canonical tag counts: fantasy 3, isekai 3 (aliases and duplicates collapse).
    assert_eq!(stats["topTags"][0], json!({"id": "fantasy", "count": 3}));
    assert_eq!(stats["topTags"][1], json!({"id": "isekai", "count": 3}));
    assert_eq!(stats["topTags"].as_array().unwrap().len(), 5);
    assert_eq!(stats["topTags"][2], json!({"id": "action", "count": 1}));
    assert_eq!(stats["topTags"][3], json!({"id": "adventure", "count": 1}));
    assert_eq!(stats["topTags"][4], json!({"id": "romance", "count": 1}));
    // Sources: OTHER 2, SRC 2, ALT 1 (count desc, then sourceId asc).
    assert_eq!(
        stats["topSources"],
        json!([
            {"sourceId": "OTHER", "count": 2},
            {"sourceId": "SRC", "count": 2},
            {"sourceId": "ALT", "count": 1}
        ])
    );

    // More than 8 distinct tags/sources -> lists are truncated to top 8.
    let extra = [
        ("S1:x", "Sports", "sports"),
        ("S2:x", "Music", "music"),
        ("S3:x", "Cooking", "cooking"),
        ("S4:x", "Horror", "horror"),
        ("S5:x", "Mecha", "mecha"),
        ("S6:x", "Mystery", "mystery"),
        ("S7:x", "Thriller", "thriller"),
        ("S8:x", "Vampire", "vampire"),
    ];
    for (key, raw, id) in extra {
        let mut item = title(key, &format!("Extra {key}"));
        item["tags"] = json!([tag(raw, id)]);
        t.ok("library.add", json!({"title": item}));
    }
    let stats = t.ok("stats.overview", json!({}));
    assert_eq!(stats["libraryCount"], 13);
    let top_tags = stats["topTags"].as_array().unwrap();
    assert_eq!(top_tags.len(), 8);
    assert_eq!(top_tags[0], json!({"id": "fantasy", "count": 3}));
    assert_eq!(top_tags[1], json!({"id": "isekai", "count": 3}));
    let top_sources = stats["topSources"].as_array().unwrap();
    assert_eq!(top_sources.len(), 8);
    assert_eq!(top_sources[0], json!({"sourceId": "OTHER", "count": 2}));
    assert_eq!(top_sources[1], json!({"sourceId": "SRC", "count": 2}));
    assert_eq!(top_sources[2], json!({"sourceId": "ALT", "count": 1}));
}

#[test]
fn stats_overview_excludes_adult_content_and_adult_sources_when_gate_off() {
    let t = TestCore::new();
    let mut normal = title("SRC:ok", "Normal");
    normal["tags"] = json!([tag("Action", "action"), tag("Fantasy", "fantasy")]);
    let mut adult_rating = title("SRC:adult", "Adult Rating");
    adult_rating["contentRating"] = json!("ADULT");
    adult_rating["tags"] = json!([tag("Hentai", "hentai")]);
    let mut adult_type = title("SRC:adult-type", "Adult Type");
    adult_type["contentType"] = json!("HENTAI");
    adult_type["tags"] = json!([tag("Hentai", "hentai")]);
    let mut adult_source = title("ADULTSRC:src", "Adult Source");
    adult_source["tags"] = json!([tag("Romance", "romance")]);

    for item in [&normal, &adult_rating, &adult_type, &adult_source] {
        t.ok("library.add", json!({ "title": item }));
    }
    // History: 4 rows, two finished (normal + adult_rating).
    t.ok("history.update", json!({
        "title": normal, "chapter": chapter("SRC:ok:1", "1", "One", 1.0),
        "page": 10, "totalPages": 10, "finished": true, "readAt": 1000
    }));
    t.ok("history.update", json!({
        "title": adult_rating, "chapter": chapter("SRC:adult:1", "1", "One", 1.0),
        "page": 10, "totalPages": 10, "finished": true, "readAt": 2000
    }));
    t.ok("history.update", json!({
        "title": adult_type, "chapter": chapter("SRC:adult-type:1", "1", "One", 1.0),
        "page": 1, "totalPages": 10, "finished": false, "readAt": 3000
    }));
    t.ok("history.update", json!({
        "title": adult_source, "chapter": chapter("ADULTSRC:src:1", "1", "One", 1.0),
        "page": 1, "totalPages": 10, "finished": false, "readAt": 4000
    }));
    // Read marks: normal, adult rating, adult source and an unknown non-adult title outside the library.
    t.ok("read.set", json!({"titleKey": "SRC:ok", "chapterKey": "1", "read": true, "readAt": 10}));
    t.ok("read.set", json!({"titleKey": "SRC:adult", "chapterKey": "1", "read": true, "readAt": 20}));
    t.ok("read.set", json!({"titleKey": "ADULTSRC:src", "chapterKey": "1", "read": true, "readAt": 30}));
    t.ok("read.set", json!({"titleKey": "SRC:outside", "chapterKey": "9", "read": true, "readAt": 40}));
    t.ok("saved.save", json!({"name": "One", "query": "a", "filter": {}}));

    // 18+ off: only the normal source library/history/read/tags/sources are counted.
    let safe = t.ok(
        "stats.overview",
        json!({"includeAdult": false, "adultSourceIds": ["ADULTSRC"]}),
    );
    assert_eq!(safe["libraryCount"], 1);
    assert_eq!(safe["historyCount"], 1);
    assert_eq!(safe["chaptersRead"], 2); // SRC:ok + SRC:outside
    assert_eq!(safe["finishedChapters"], 1);
    assert_eq!(safe["savedSearches"], 1);
    assert_eq!(
        safe["topTags"],
        json!([{"id": "action", "count": 1}, {"id": "fantasy", "count": 1}])
    );
    assert_eq!(safe["topSources"], json!([{"sourceId": "SRC", "count": 1}]));

    // 18+ on (and legacy empty params): everything is counted as before.
    let full = t.ok("stats.overview", json!({}));
    assert_eq!(full["libraryCount"], 4);
    assert_eq!(full["historyCount"], 4);
    assert_eq!(full["chaptersRead"], 4);
    assert_eq!(full["finishedChapters"], 2);
    assert_eq!(full["savedSearches"], 1);
    let full_sources = full["topSources"].as_array().unwrap();
    assert!(full_sources.contains(&json!({"sourceId": "ADULTSRC", "count": 1})));
    assert!(full_sources.contains(&json!({"sourceId": "SRC", "count": 3})));

    // Even without library/history rows, an adult-by-content series in the catalog hides its read marks.
    let t2 = TestCore::new();
    let mut catalog_adult = title("CAT:adult", "Catalog Adult");
    catalog_adult["contentRating"] = json!("ADULT");
    t2.ok("catalog.index", json!({"titles": [catalog_adult]}));
    t2.ok("read.set", json!({"titleKey": "CAT:adult", "chapterKey": "1", "read": true, "readAt": 1}));
    let filtered = t2.ok("stats.overview", json!({"includeAdult": false}));
    assert_eq!(filtered["chaptersRead"], 0);
    assert_eq!(t2.ok("stats.overview", json!({}))["chaptersRead"], 1);
}
