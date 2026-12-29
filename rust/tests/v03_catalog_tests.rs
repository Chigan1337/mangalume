//! v0.3.0 core additions: `catalog.search` offset/limit clamp, `catalog.stats`,
//! persistent `source_index_state` via `index.status` / `index.mark`.

mod common;

use common::{item_keys, tag, title, TestCore};
use mangalume_core::api::Core;
use serde_json::{json, Value};

fn state_row(t: &TestCore, source_id: &str) -> Option<Value> {
    let data = t.ok("index.status", json!({}));
    data["items"]
        .as_array()
        .expect("items array")
        .iter()
        .find(|i| i["sourceId"] == source_id)
        .cloned()
}

// ---------------------------------------------------------------------------
// index.status / index.mark
// ---------------------------------------------------------------------------

#[test]
fn index_status_is_empty_initially() {
    let t = TestCore::new();
    assert_eq!(t.ok("index.status", json!({})), json!({"items": []}));
    // Null / missing params behave like an empty object.
    assert_eq!(t.ok("index.status", json!(null)), json!({"items": []}));
}

#[test]
fn index_mark_full_then_refresh_preserves_and_updates_fields() {
    let t = TestCore::new();

    // Full run: sets both timestamps, indexedCount, clears lastError.
    assert_eq!(
        t.ok("index.mark", json!({
            "sourceId": "MANGACHAN", "mode": "full", "success": true, "indexedCount": 420, "at": 1000
        })),
        json!({"ok": true})
    );
    assert_eq!(
        state_row(&t, "MANGACHAN").unwrap(),
        json!({
            "sourceId": "MANGACHAN", "lastFullAt": 1000, "lastRefreshAt": 1000,
            "indexedCount": 420, "lastError": null
        })
    );

    // Refresh run without indexedCount keeps the old count, updates lastRefreshAt only.
    t.ok("index.mark", json!({
        "sourceId": "MANGACHAN", "mode": "refresh", "success": true, "at": 2000
    }));
    assert_eq!(
        state_row(&t, "MANGACHAN").unwrap(),
        json!({
            "sourceId": "MANGACHAN", "lastFullAt": 1000, "lastRefreshAt": 2000,
            "indexedCount": 420, "lastError": null
        })
    );

    // Refresh with indexedCount updates the count as well.
    t.ok("index.mark", json!({
        "sourceId": "MANGACHAN", "mode": "refresh", "indexedCount": 17, "at": 2500
    }));
    assert_eq!(
        state_row(&t, "MANGACHAN").unwrap(),
        json!({
            "sourceId": "MANGACHAN", "lastFullAt": 1000, "lastRefreshAt": 2500,
            "indexedCount": 17, "lastError": null
        })
    );

    // A later full run without indexedCount keeps the count but overwrites both timestamps.
    t.ok("index.mark", json!({
        "sourceId": "MANGACHAN", "mode": "full", "at": 3000
    }));
    assert_eq!(
        state_row(&t, "MANGACHAN").unwrap(),
        json!({
            "sourceId": "MANGACHAN", "lastFullAt": 3000, "lastRefreshAt": 3000,
            "indexedCount": 17, "lastError": null
        })
    );
}

#[test]
fn index_mark_failure_sets_error_without_touching_timestamps_or_counts() {
    let t = TestCore::new();
    t.ok("index.mark", json!({
        "sourceId": "SEIMANGA", "mode": "full", "success": true, "indexedCount": 900, "at": 500
    }));

    // Failed refresh: error recorded, timestamps/count untouched.
    t.ok("index.mark", json!({
        "sourceId": "SEIMANGA", "mode": "refresh", "success": false, "at": 9999,
        "indexedCount": 1, "error": "HTTP 502"
    }));
    assert_eq!(
        state_row(&t, "SEIMANGA").unwrap(),
        json!({
            "sourceId": "SEIMANGA", "lastFullAt": 500, "lastRefreshAt": 500,
            "indexedCount": 900, "lastError": "HTTP 502"
        })
    );

    // Failed full on a brand-new source inserts a zeroed row with the error.
    t.ok("index.mark", json!({
        "sourceId": "REMANGA", "mode": "full", "success": false, "at": 777, "error": "timeout"
    }));
    assert_eq!(
        state_row(&t, "REMANGA").unwrap(),
        json!({
            "sourceId": "REMANGA", "lastFullAt": 0, "lastRefreshAt": 0,
            "indexedCount": 0, "lastError": "timeout"
        })
    );

    // Missing error falls back to "error".
    t.ok("index.mark", json!({"sourceId": "REMANGA", "mode": "refresh", "success": false}));
    assert_eq!(state_row(&t, "REMANGA").unwrap()["lastError"], "error");

    // Successful full clears the previous error.
    t.ok("index.mark", json!({
        "sourceId": "REMANGA", "mode": "full", "success": true, "indexedCount": 12, "at": 800
    }));
    assert_eq!(
        state_row(&t, "REMANGA").unwrap(),
        json!({
            "sourceId": "REMANGA", "lastFullAt": 800, "lastRefreshAt": 800,
            "indexedCount": 12, "lastError": null
        })
    );

    // Rows are sorted by sourceId ascending.
    let ids: Vec<String> = t.ok("index.status", json!({}))["items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["sourceId"].as_str().unwrap().to_string())
        .collect();
    assert_eq!(ids, vec!["REMANGA", "SEIMANGA"]);
}

#[test]
fn index_mark_defaults_at_to_now_and_rejects_bad_params() {
    let t = TestCore::new();
    let before = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64;
    t.ok("index.mark", json!({"sourceId": "ZENMANGA", "mode": "full", "indexedCount": 5}));
    let after = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64;
    let row = state_row(&t, "ZENMANGA").unwrap();
    let full_at = row["lastFullAt"].as_i64().unwrap();
    assert!(full_at >= before && full_at <= after, "at should default to now: {full_at}");
    assert_eq!(row["lastRefreshAt"], row["lastFullAt"]);

    // at <= 0 also means now.
    t.ok("index.mark", json!({
        "sourceId": "ZENMANGA", "mode": "refresh", "at": 0
    }));
    let row = state_row(&t, "ZENMANGA").unwrap();
    assert!(row["lastRefreshAt"].as_i64().unwrap() >= after);
    assert_eq!(row["lastFullAt"].as_i64().unwrap(), full_at);

    // Unknown mode -> error envelope, nothing written.
    let err = t.err("index.mark", json!({"sourceId": "NEW", "mode": "turbo"}));
    assert!(err.contains("turbo"), "unexpected error: {err}");
    assert!(state_row(&t, "NEW").is_none());
    let err = t.err("index.mark", json!({"sourceId": "NEW"}));
    assert!(!err.is_empty());
    // Missing sourceId -> error envelope.
    let err = t.err("index.mark", json!({"mode": "full"}));
    assert!(err.contains("sourceId"), "unexpected error: {err}");
    assert!(state_row(&t, "NEW").is_none());
}

#[test]
fn index_state_persists_across_reopen() {
    let t = TestCore::new();
    t.ok("index.mark", json!({
        "sourceId": "READMANGA_RU", "mode": "full", "indexedCount": 1300, "at": 4242
    }));
    t.ok("catalog.index", json!({"titles": [title("READMANGA_RU:1", "One")]}));

    let other = Core::new();
    let env = common::parse_envelope(&other.call("init", &json!({"dbPath": t.db_path}).to_string()));
    assert_eq!(env["ok"], true);
    let status = common::parse_envelope(&other.call("index.status", "{}"));
    assert_eq!(status["ok"], true);
    assert_eq!(
        status["data"]["items"],
        json!([{
            "sourceId": "READMANGA_RU", "lastFullAt": 4242, "lastRefreshAt": 4242,
            "indexedCount": 1300, "lastError": null
        }])
    );
    let stats = common::parse_envelope(&other.call("catalog.stats", "{}"));
    assert_eq!(stats["data"]["total"], 1);
    assert_eq!(stats["data"]["bySource"][0]["sourceId"], "READMANGA_RU");
}

// ---------------------------------------------------------------------------
// catalog.stats
// ---------------------------------------------------------------------------

#[test]
fn catalog_stats_reports_total_and_counts_sorted_desc() {
    let t = TestCore::new();
    assert_eq!(t.ok("catalog.stats", json!({})), json!({"total": 0, "bySource": []}));

    let mut a1 = title("ALPHA:1", "A1");
    a1["sourceName"] = json!("Alpha Source");
    let mut a2 = title("ALPHA:2", "A2");
    a2["sourceName"] = json!("Alpha Source");
    let b1 = title("BETA:1", "B1");
    let mut c1 = title("GAMMA:1", "G1");
    c1["sourceId"] = json!("");
    // BETA has one title, GAMMA's missing sourceId falls back to the key prefix, TIE has one as well.
    let tie = title("TIE:1", "T1");
    t.ok("catalog.index", json!({"titles": [a1, a2, b1, c1, tie]}));

    let stats = t.ok("catalog.stats", json!({}));
    assert_eq!(stats["total"], 5);
    let rows = stats["bySource"].as_array().unwrap();
    assert_eq!(rows[0], json!({"sourceId": "ALPHA", "sourceName": "Alpha Source", "count": 2}));
    // Remaining rows: count 1, sorted by sourceId ascending.
    let rest: Vec<(&str, i64)> = rows[1..]
        .iter()
        .map(|r| (r["sourceId"].as_str().unwrap(), r["count"].as_i64().unwrap()))
        .collect();
    assert_eq!(rest, vec![("BETA", 1), ("GAMMA", 1), ("TIE", 1)]);

    // Re-indexing an existing key does not double count.
    let mut a1b = title("ALPHA:1", "A1 updated");
    a1b["sourceName"] = json!("Alpha Source");
    t.ok("catalog.index", json!({"titles": [a1b]}));
    let stats2 = t.ok("catalog.stats", json!({}));
    assert_eq!(stats2["total"], 5);
    assert_eq!(stats2["bySource"][0]["count"], 2);
}

// ---------------------------------------------------------------------------
// catalog.search offset / limit clamp
// ---------------------------------------------------------------------------

fn paged_titles(n: usize) -> Vec<Value> {
    (0..n)
        .map(|i| {
            let mut t = title(&format!("PAGE:{i:04}"), &format!("Title {i:04}"));
            t["rating"] = json!((n - i) as f64 / 1000.0);
            t["tags"] = json!([tag("Isekai", "isekai")]);
            t
        })
        .collect()
}

#[test]
fn catalog_search_offset_paginates_without_gaps_or_duplicates() {
    let t = TestCore::new();
    t.ok("catalog.index", json!({"titles": paged_titles(25)}));

    // Empty query, default sort: pages of 10 / 10 / 5.
    let p0 = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 10}));
    let p1 = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 10, "offset": 10}));
    let p2 = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 10, "offset": 20}));
    assert_eq!(p0["total"], 25);
    assert_eq!(p0["indexSize"], 25);
    assert_eq!(item_keys(&p0).len(), 10);
    assert_eq!(item_keys(&p1).len(), 10);
    assert_eq!(item_keys(&p2).len(), 5);
    let all: Vec<String> = item_keys(&p0).into_iter().chain(item_keys(&p1)).chain(item_keys(&p2)).collect();
    let unique: std::collections::BTreeSet<&String> = all.iter().collect();
    assert_eq!(unique.len(), 25, "pages must not overlap or skip titles");
    assert_eq!(item_keys(&p0)[0], "PAGE:0000");
    assert_eq!(item_keys(&p2)[4], "PAGE:0024");

    // Offset past the end: empty items, total/indexSize unchanged.
    let beyond = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 10, "offset": 100}));
    assert_eq!(beyond["items"], json!([]));
    assert_eq!(beyond["total"], 25);
    assert_eq!(beyond["indexSize"], 25);
    // Negative offset behaves like 0.
    let neg = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 3, "offset": -5}));
    assert_eq!(item_keys(&neg), item_keys(&p0)[..3].to_vec());
    // null offset behaves like 0.
    let null_off = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 3, "offset": null}));
    assert_eq!(item_keys(&null_off), item_keys(&neg));
    // Offset combined with a tag filter.
    let filtered = t.ok("catalog.search", json!({
        "query": "", "filter": {"includeTags": ["isekai"], "sort": "alphabetical"}, "limit": 5, "offset": 4
    }));
    assert_eq!(item_keys(&filtered), vec!["PAGE:0004", "PAGE:0005", "PAGE:0006", "PAGE:0007", "PAGE:0008"]);
    assert_eq!(filtered["total"], 25);
}

#[test]
fn catalog_search_offset_works_for_fts_and_like_fallback() {
    let t = TestCore::new();
    let mut titles = Vec::new();
    for i in 0..12 {
        let mut a = title(&format!("FTS:{i:02}"), &format!("Isekai Story {i:02}"));
        a["rating"] = json!((100 - i) as f64);
        titles.push(a);
    }
    // Only a prefix match, no full-token FTS hit: "Звёзд" is not a whole token in "Звёздный".
    let mut b = title("LIKE:1", "Звёздный путь");
    b["rating"] = json!(50.0);
    titles.push(b);
    t.ok("catalog.index", json!({"titles": titles}));

    let a0 = t.ok("catalog.search", json!({"query": "isekai", "filter": {}, "limit": 5}));
    let a1 = t.ok("catalog.search", json!({"query": "isekai", "filter": {}, "limit": 5, "offset": 5}));
    let a2 = t.ok("catalog.search", json!({"query": "isekai", "filter": {}, "limit": 5, "offset": 10}));
    assert_eq!(a0["total"], 12);
    assert_eq!(item_keys(&a0).len(), 5);
    assert_eq!(item_keys(&a1).len(), 5);
    assert_eq!(item_keys(&a2).len(), 2);
    let mut all = item_keys(&a0);
    all.extend(item_keys(&a1));
    all.extend(item_keys(&a2));
    let unique: std::collections::BTreeSet<String> = all.iter().cloned().collect();
    assert_eq!(unique.len(), 12);

    let like0 = t.ok("catalog.search", json!({"query": "Звёзд", "filter": {}, "limit": 1}));
    assert_eq!(item_keys(&like0), vec!["LIKE:1"]);
    let like_off = t.ok("catalog.search", json!({"query": "Звёзд", "filter": {}, "limit": 1, "offset": 1}));
    assert_eq!(like_off["items"], json!([]));
    assert_eq!(like_off["total"], 1);
}

#[test]
fn catalog_search_limit_is_clamped_to_2000() {
    let t = TestCore::new();
    let mut titles = Vec::new();
    for i in 0..2050 {
        titles.push(title(&format!("BIG:{i:04}"), &format!("Big {i:04}")));
    }
    t.ok("catalog.index", json!({"titles": titles}));

    let clamped = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 5000}));
    assert_eq!(clamped["items"].as_array().unwrap().len(), 2000);
    assert_eq!(clamped["total"], 2050);

    // Default limit is 100 when omitted.
    let default = t.ok("catalog.search", json!({"query": "", "filter": {}}));
    assert_eq!(default["items"].as_array().unwrap().len(), 100);

    // offset + limit can reach the tail.
    let tail = t.ok("catalog.search", json!({
        "query": "", "filter": {}, "limit": 2000, "offset": 2000
    }));
    assert_eq!(tail["items"].as_array().unwrap().len(), 50);
    assert_eq!(tail["total"], 2050);

    // limit <= 0 returns no items but keeps totals.
    let zero = t.ok("catalog.search", json!({"query": "", "filter": {}, "limit": 0, "offset": 10}));
    assert_eq!(zero["items"], json!([]));
    assert_eq!(zero["total"], 2050);
}
