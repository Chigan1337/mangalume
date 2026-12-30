//! v0.8.0 library categories («полки») tests:
//! - migration 5 (fresh DB and upgrade from a v4 DB created with migrations 1..=4);
//! - category.upsert create/update/validation/ordering and the 100-shelf cap;
//! - category.assign replace/clear/ignore unknown ids, category.delete cascade;
//! - library.list optional `categoryId` filter and unchanged no-param behaviour;
//! - library.remove drops links; library.migrate merges links;
//! - backup.export/import roundtrip of categories + assignments, old schema:1
//!   backups without categories, tolerance to unknown category ids, invalid
//!   backups rejected without touching the database.

mod common;

use common::{item_keys, parse_envelope, title, TestCore};
use mangalume_core::api::Core;
use serde_json::{json, Value};

fn upsert(t: &TestCore, id: Option<&str>, name: &str, sort_order: Option<i64>) -> Value {
    let mut params = json!({ "name": name });
    if let Some(id) = id {
        params["id"] = json!(id);
    }
    if let Some(order) = sort_order {
        params["sortOrder"] = json!(order);
    }
    t.ok("category.upsert", params)
}

fn category_names(listing: &Value) -> Vec<String> {
    listing["categories"]
        .as_array()
        .expect("categories array")
        .iter()
        .map(|c| c["name"].as_str().expect("name").to_string())
        .collect()
}

fn category_ids(listing: &Value) -> Vec<String> {
    listing["categories"]
        .as_array()
        .expect("categories array")
        .iter()
        .map(|c| c["id"].as_str().expect("id").to_string())
        .collect()
}

#[test]
fn category_upsert_create_update_validation_and_ordering() {
    let t = TestCore::new();
    assert_eq!(
        t.ok("category.list", json!({})),
        json!({"categories": [], "assignments": {}}),
        "fresh library has no shelves and no assignments"
    );

    // Create without id: UUID v4, whitespace collapsed, default sortOrder 0.
    let first = t.ok("category.upsert", json!({"name": "  Читаю   сейчас  "}));
    let first_id = first["id"].as_str().expect("id").to_string();
    assert_eq!(first_id.len(), 36, "default id must be a UUID: {first}");
    assert_eq!(first["name"], "Читаю сейчас");
    assert_eq!(first["sortOrder"], 0, "first shelf defaults to sortOrder 0");
    assert!(first["createdAt"].as_i64().unwrap() > 0);
    let mut keys: Vec<&str> = first.as_object().unwrap().keys().map(String::as_str).collect();
    keys.sort_unstable();
    assert_eq!(keys, vec!["createdAt", "id", "name", "sortOrder"]);

    // Second default create appends after the current max.
    let second = upsert(&t, None, "Брошено", None);
    let second_id = second["id"].as_str().expect("id").to_string();
    assert_ne!(first_id, second_id);
    assert_eq!(second["sortOrder"], 1);

    // Explicit sort orders: ties are ordered by name COLLATE NOCASE (ASCII),
    // and Cyrillic names by code point; negatives sort before defaults.
    let beta = upsert(&t, Some("beta"), "Beta", Some(-1));
    assert_eq!(beta["id"], "beta");
    assert_eq!(beta["sortOrder"], -1);
    let alpha = upsert(&t, Some("alpha"), "alpha", Some(-1));
    assert_eq!(alpha["id"], "alpha");
    let apple = upsert(&t, Some("apple"), "Яблоко", Some(5));
    let orange = upsert(&t, Some("orange"), "Апельсин", Some(5));
    assert_eq!(apple["sortOrder"], 5);
    assert_eq!(orange["sortOrder"], 5);
    // Default = max(sort_order) + 1.
    let tail = upsert(&t, None, "Хвост", None);
    assert_eq!(tail["sortOrder"], 6);

    let listing = t.ok("category.list", json!({}));
    assert_eq!(
        category_names(&listing),
        vec![
            "alpha",
            "Beta",
            "Читаю сейчас",
            "Брошено",
            "Апельсин",
            "Яблоко",
            "Хвост"
        ]
    );
    assert_eq!(
        category_ids(&listing),
        vec![
            "alpha".to_string(),
            "beta".to_string(),
            first_id.clone(),
            second_id.clone(),
            "orange".to_string(),
            "apple".to_string(),
            tail["id"].as_str().unwrap().to_string()
        ]
    );

    // Update: name + sortOrder change, id and createdAt are preserved.
    let created_at = second["createdAt"].as_i64().unwrap();
    let updated = t.ok(
        "category.upsert",
        json!({"id": second_id, "name": "  Прочитано  ", "sortOrder": 7}),
    );
    assert_eq!(updated["id"], second_id.as_str());
    assert_eq!(updated["name"], "Прочитано");
    assert_eq!(updated["sortOrder"], 7);
    assert_eq!(updated["createdAt"].as_i64().unwrap(), created_at);
    // sortOrder omitted / null keeps the stored order.
    let kept = t.ok(
        "category.upsert",
        json!({"id": second_id, "name": "Прочитано", "sortOrder": null}),
    );
    assert_eq!(kept["sortOrder"], 7);
    assert_eq!(kept["createdAt"].as_i64().unwrap(), created_at);

    // Duplicate name is rejected case-insensitively (Unicode lowercase) and
    // after whitespace collapsing.
    let err = t.err("category.upsert", json!({"name": "  ПРОЧИТАНО "}));
    assert!(err.contains("уже существует"), "unexpected error: {err}");
    let err = t.err("category.upsert", json!({"id": "alpha", "name": "  BETA "}));
    assert!(err.contains("уже существует"), "unexpected error: {err}");
    // Failed update must leave the category untouched.
    let after_failed = t.ok("category.list", json!({}));
    let alpha_row = after_failed["categories"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["id"] == "alpha")
        .expect("alpha still exists");
    assert_eq!(alpha_row["name"], "alpha");
    // Renaming a category to its own name (different case only) is allowed.
    let same = t.ok("category.upsert", json!({"id": "beta", "name": "BETA"}));
    assert_eq!(same["name"], "BETA");
    assert_eq!(same["id"], "beta");

    // Blank names are rejected.
    for params in [json!({"name": ""}), json!({"name": "   "}), json!({}), json!({"name": null})] {
        let err = t.err("category.upsert", params);
        assert!(err.contains("пустым"), "unexpected error: {err}");
    }
    // Name length cap: 60 chars accepted, 61 rejected (error, not truncation).
    let long_ok = "Ж".repeat(60);
    let ok60 = upsert(&t, None, &long_ok, Some(100));
    assert_eq!(ok60["name"].as_str().unwrap().chars().count(), 60);
    let before_long = t.ok("category.list", json!({}));
    let err = t.err("category.upsert", json!({"name": "Ж".repeat(61)}));
    assert!(err.contains("60") && err.contains("длинное"), "unexpected error: {err}");
    assert_eq!(t.ok("category.list", json!({})), before_long);
    // A rejected duplicate with an explicit new id must not create a category.
    let err = t.err("category.upsert", json!({"id": "brand-new", "name": "Прочитано"}));
    assert!(err.contains("уже существует"), "unexpected error: {err}");
    assert_eq!(t.ok("category.list", json!({})), before_long);

    // Upsert with an unknown explicit id creates with that exact id.
    let explicit = t.ok(
        "category.upsert",
        json!({"id": "custom-id", "name": "Своя", "sortOrder": 50}),
    );
    assert_eq!(explicit["id"], "custom-id");
    assert_eq!(explicit["sortOrder"], 50);
    assert!(explicit["createdAt"].as_i64().unwrap() > 0);
    let explicit_created = explicit["createdAt"].as_i64().unwrap();
    let explicit_again = t.ok(
        "category.upsert",
        json!({"id": "custom-id", "name": "Своя 2"}),
    );
    assert_eq!(explicit_again["id"], "custom-id");
    assert_eq!(explicit_again["name"], "Своя 2");
    assert_eq!(explicit_again["sortOrder"], 50);
    assert_eq!(explicit_again["createdAt"].as_i64().unwrap(), explicit_created);
}

#[test]
fn category_upsert_cap_is_100_and_updates_still_allowed_at_cap() {
    let t = TestCore::new();
    for i in 0..100_i64 {
        let created = upsert(&t, None, &format!("Полка {i}"), None);
        assert_eq!(created["sortOrder"], i, "default sortOrder must be max+1");
    }
    let listing = t.ok("category.list", json!({}));
    assert_eq!(listing["categories"].as_array().unwrap().len(), 100);

    // 101st shelf is rejected, with or without an explicit id.
    let err = t.err("category.upsert", json!({"name": "Лишняя"}));
    assert!(err.contains("лимит") && err.contains("100"), "unexpected error: {err}");
    let err = t.err("category.upsert", json!({"id": "extra", "name": "Лишняя"}));
    assert!(err.contains("лимит"), "unexpected error: {err}");
    assert_eq!(
        t.ok("category.list", json!({}))["categories"].as_array().unwrap().len(),
        100
    );

    // Updating an existing shelf is still allowed at the cap.
    let some_id = listing["categories"][0]["id"].as_str().unwrap().to_string();
    let updated = t.ok(
        "category.upsert",
        json!({"id": some_id, "name": "Переименована"}),
    );
    assert_eq!(updated["name"], "Переименована");
    assert_eq!(updated["id"], some_id.as_str());
    assert_eq!(updated["createdAt"], listing["categories"][0]["createdAt"]);
}

#[test]
fn category_assign_replace_clear_unknown_and_delete() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    t.ok("library.add", json!({"title": title("SRC:b", "Beta")}));
    upsert(&t, Some("c1"), "Читаю", Some(2));
    upsert(&t, Some("c2"), "Брошено", Some(1));
    upsert(&t, Some("c3"), "Любимое", Some(3));

    // Sorted result, deduped, unknown ids / blanks ignored, key trimmed.
    let res = t.ok(
        "category.assign",
        json!({"titleKey": " SRC:a ", "categoryIds": ["c2", "c1", "c1", "nope", "  "]}),
    );
    assert_eq!(res, json!({"titleKey": "SRC:a", "categoryIds": ["c1", "c2"]}));

    // Replace the set.
    let res = t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c2"]}));
    assert_eq!(res, json!({"titleKey": "SRC:a", "categoryIds": ["c2"]}));
    let listing = t.ok("category.list", json!({}));
    assert_eq!(listing["assignments"], json!({"SRC:a": ["c2"]}));
    assert_eq!(category_ids(&listing), vec!["c2", "c1", "c3"]);

    // Assigning a key that is not in the library is allowed and stored.
    let res = t.ok("category.assign", json!({"titleKey": "GHOST:1", "categoryIds": ["c3"]}));
    assert_eq!(res, json!({"titleKey": "GHOST:1", "categoryIds": ["c3"]}));
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"GHOST:1": ["c3"], "SRC:a": ["c2"]})
    );

    // Empty list clears all links of the title and drops the map entry.
    t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": ["c1"]}));
    let res = t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": []}));
    assert_eq!(res, json!({"titleKey": "SRC:b", "categoryIds": []}));
    assert!(!t.ok("category.list", json!({}))["assignments"]
        .as_object()
        .unwrap()
        .contains_key("SRC:b"));
    // Omitted / null categoryIds also clear.
    t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": ["c1"]}));
    let res = t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": null}));
    assert_eq!(res, json!({"titleKey": "SRC:b", "categoryIds": []}));
    // Only unknown ids -> nothing stored, empty result.
    let res = t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": ["nope"]}));
    assert_eq!(res, json!({"titleKey": "SRC:b", "categoryIds": []}));

    // Blank / missing titleKey is an error and changes nothing.
    for params in [
        json!({"titleKey": "   ", "categoryIds": ["c1"]}),
        json!({"categoryIds": ["c1"]}),
        json!({"titleKey": null, "categoryIds": ["c1"]}),
    ] {
        let err = t.err("category.assign", params);
        assert!(err.contains("titleKey"), "unexpected error: {err}");
    }

    // Deleting a category removes its links (cascade) and is idempotent.
    let res = t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1", "c2"]}));
    assert_eq!(res["categoryIds"], json!(["c1", "c2"]));
    assert_eq!(t.ok("category.delete", json!({"id": "c2"})), json!({"deleted": true}));
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"GHOST:1": ["c3"], "SRC:a": ["c1"]})
    );
    assert_eq!(category_ids(&t.ok("category.list", json!({}))), vec!["c1", "c3"]);
    assert_eq!(t.ok("category.delete", json!({"id": "c2"})), json!({"deleted": false}));
    assert_eq!(t.ok("category.delete", json!({"id": "missing"})), json!({"deleted": false}));
    // Blank / missing id is an error.
    assert!(t.err("category.delete", json!({"id": "  "})).contains("id"));
    assert!(t.err("category.delete", json!({})).contains("id"));

    // Deleted category ids are silently ignored by a following assign.
    let res = t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1", "c2"]}));
    assert_eq!(res, json!({"titleKey": "SRC:a", "categoryIds": ["c1"]}));
}

#[test]
fn library_list_category_filter_and_backward_compat() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    t.ok("library.add", json!({"title": title("SRC:b", "Beta")}));
    t.ok("library.add", json!({"title": title("SRC:c", "Gamma")}));

    // No params / null / blank categoryId behave exactly like before.
    let all = t.ok("library.list", json!({}));
    assert_eq!(item_keys(&all), vec!["SRC:c", "SRC:b", "SRC:a"]);
    assert_eq!(t.ok("library.list", json!({"categoryId": null})), all);
    assert_eq!(t.ok("library.list", json!({"categoryId": ""})), all);
    assert_eq!(t.ok("library.list", json!({"categoryId": "   "})), all);
    assert_eq!(t.ok("library.list", json!({"legacyUnknownParam": 1})), all);
    assert_eq!(parse_envelope(&t.raw("library.list", ""))["data"], all);
    assert_eq!(parse_envelope(&t.raw("library.list", "null"))["data"], all);

    upsert(&t, Some("shelf"), "Полка", None);
    upsert(&t, Some("other"), "Другая", None);
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["shelf"]}));
    t.ok("category.assign", json!({"titleKey": "SRC:c", "categoryIds": ["shelf", "other"]}));
    // Not in the library: must not appear in library.list even if assigned.
    t.ok("category.assign", json!({"titleKey": "GHOST:1", "categoryIds": ["shelf"]}));

    // Existing library order (newest added first) is preserved inside a shelf.
    let shelf = t.ok("library.list", json!({"categoryId": "shelf"}));
    assert_eq!(item_keys(&shelf), vec!["SRC:c", "SRC:a"]);
    let other = t.ok("library.list", json!({"categoryId": "other"}));
    assert_eq!(item_keys(&other), vec!["SRC:c"]);
    // Unknown category -> empty list, not an error.
    let missing = t.ok("library.list", json!({"categoryId": "no-such-category"}));
    assert_eq!(missing, json!({"items": []}));
    // Unfiltered list is unchanged.
    assert_eq!(t.ok("library.list", json!({})), all);
}

#[test]
fn library_remove_drops_category_links() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    t.ok("library.add", json!({"title": title("SRC:b", "Beta")}));
    upsert(&t, Some("c1"), "Читаю", None);
    upsert(&t, Some("c2"), "Брошено", None);
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1", "c2"]}));
    t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": ["c1"]}));
    t.ok("category.assign", json!({"titleKey": "GHOST:1", "categoryIds": ["c2"]}));

    // Removing a library title drops its shelf links; categories stay.
    assert_eq!(t.ok("library.remove", json!({"key": "SRC:a"})), json!({"removed": true}));
    let listing = t.ok("category.list", json!({}));
    assert_eq!(
        listing["assignments"],
        json!({"GHOST:1": ["c2"], "SRC:b": ["c1"]})
    );
    assert_eq!(category_ids(&listing), vec!["c1", "c2"]);
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c1"}))),
        vec!["SRC:b"]
    );
    assert!(t.ok("library.list", json!({"categoryId": "c2"}))["items"]
        .as_array()
        .unwrap()
        .is_empty());

    // Removing a key that is not in the library still drops its dangling links.
    t.ok("library.remove", json!({"key": "GHOST:1"}));
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"SRC:b": ["c1"]})
    );

    // Re-adding the title starts with no shelves.
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c1"}))),
        vec!["SRC:b"]
    );
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"SRC:b": ["c1"]})
    );
}

#[test]
fn library_migrate_merges_category_links() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("OLD:1", "Old One")}));
    t.ok("library.add", json!({"title": title("NEW:9", "New Nine")}));
    upsert(&t, Some("c1"), "Одна", None);
    upsert(&t, Some("c2"), "Две", None);
    upsert(&t, Some("c3"), "Три", None);
    t.ok("category.assign", json!({"titleKey": "OLD:1", "categoryIds": ["c1", "c2"]}));
    t.ok("category.assign", json!({"titleKey": "NEW:9", "categoryIds": ["c2", "c3"]}));

    // Both keys already have links: the result is the union on the new key.
    let res = t.ok(
        "library.migrate",
        json!({"fromKey": "OLD:1", "toTitle": title("NEW:9", "New Nine")}),
    );
    assert_eq!(res["ok"], true);
    assert_eq!(res["movedHistory"], false);
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"NEW:9": ["c1", "c2", "c3"]})
    );
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["NEW:9"]);
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c1"}))),
        vec!["NEW:9"]
    );

    // Migration to a brand-new key simply moves all links along.
    let res = t.ok(
        "library.migrate",
        json!({"fromKey": "NEW:9", "toTitle": title("FRESH:2", "Fresh")}),
    );
    assert_eq!(res["ok"], true);
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"FRESH:2": ["c1", "c2", "c3"]})
    );
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["FRESH:2"]);
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c3"}))),
        vec!["FRESH:2"]
    );

    // Migrating a title without links keeps the target's links intact.
    t.ok("library.add", json!({"title": title("PLAIN:3", "Plain")}));
    t.ok(
        "library.migrate",
        json!({"fromKey": "PLAIN:3", "toTitle": title("FRESH:2", "Fresh")}),
    );
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"],
        json!({"FRESH:2": ["c1", "c2", "c3"]})
    );
}

#[test]
fn backup_export_import_roundtrip_categories_and_assignments() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    t.ok("library.add", json!({"title": title("SRC:b", "Beta")}));
    upsert(&t, Some("c1"), "Читаю", Some(2));
    upsert(&t, Some("c2"), "Брошено", Some(1));
    upsert(&t, Some("c3"), "Любимое", Some(0));
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1", "c2"]}));
    t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": ["c2"]}));
    // Assignment to a key outside the library is exported too.
    t.ok("category.assign", json!({"titleKey": "GHOST:1", "categoryIds": ["c1", "c3"]}));

    let before = t.ok("category.list", json!({}));
    assert_eq!(before["categories"].as_array().unwrap().len(), 3);

    let exported = t.ok("backup.export", json!({}));
    assert!(exported["exportedAt"].as_i64().unwrap() > 0);
    let data = exported["data"].as_str().unwrap().to_string();
    assert!(!data.contains('\n'), "backup data must stay compact JSON");
    let payload: Value = serde_json::from_str(&data).unwrap();
    assert_eq!(payload["schema"], 1);
    assert_eq!(payload["categories"], before["categories"]);
    assert_eq!(payload["categoryAssignments"], before["assignments"]);
    assert_eq!(
        payload["categoryAssignments"],
        json!({"GHOST:1": ["c1", "c3"], "SRC:a": ["c1", "c2"], "SRC:b": ["c2"]})
    );
    // Category objects use the same camelCase fields as category.list.
    let mut cat_keys: Vec<&str> = payload["categories"][0]
        .as_object()
        .unwrap()
        .keys()
        .map(String::as_str)
        .collect();
    cat_keys.sort_unstable();
    assert_eq!(cat_keys, vec!["createdAt", "id", "name", "sortOrder"]);

    // Mutate shelves and library before restoring.
    t.ok("category.delete", json!({"id": "c1"}));
    t.ok("category.assign", json!({"titleKey": "SRC:b", "categoryIds": []}));
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c3"]}));
    upsert(&t, Some("c4"), "Новая", None);
    assert_ne!(t.ok("category.list", json!({})), before);

    let imported = t.ok("backup.import", json!({"data": data}));
    assert_eq!(imported, json!({"library": 2, "history": 0, "saved": 0, "read": 0}));
    // Exact restore: categories (ids, names, sortOrder, createdAt) + assignments.
    assert_eq!(t.ok("category.list", json!({})), before);
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c1"}))),
        vec!["SRC:a"],
        "only library titles appear; GHOST:1 stays an assignment"
    );
    assert_eq!(
        item_keys(&t.ok("library.list", json!({"categoryId": "c2"}))),
        vec!["SRC:b", "SRC:a"]
    );
    // c3 is assigned only to GHOST:1 (not in the library), so the filtered
    // library list is empty while the assignment itself is restored.
    assert!(t.ok("library.list", json!({"categoryId": "c3"}))["items"]
        .as_array()
        .unwrap()
        .is_empty());
    assert_eq!(
        t.ok("category.list", json!({}))["assignments"]["GHOST:1"],
        json!(["c1", "c3"])
    );
    assert_eq!(
        t.ok("category.delete", json!({"id": "c4"})),
        json!({"deleted": false}),
        "c4 created after export must be gone"
    );

    // Re-export is stable.
    let reexported = t.ok("backup.export", json!({}));
    let repayload: Value = serde_json::from_str(reexported["data"].as_str().unwrap()).unwrap();
    assert_eq!(repayload["categories"], payload["categories"]);
    assert_eq!(repayload["categoryAssignments"], payload["categoryAssignments"]);
}

#[test]
fn backup_import_old_backup_and_filters_invalid_assignments() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    upsert(&t, Some("c1"), "Читаю", None);
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1"]}));

    // Old schema:1 backup without `categories` / `categoryAssignments`.
    let old_backup = json!({
        "schema": 1, "exportedAt": 5,
        "library": [title("SRC:a", "Alpha")],
        "history": [], "saved": [], "read": []
    });
    let imported = t.ok("backup.import", json!({"data": old_backup.to_string()}));
    assert_eq!(imported, json!({"library": 1, "history": 0, "saved": 0, "read": 0}));
    assert_eq!(
        t.ok("category.list", json!({})),
        json!({"categories": [], "assignments": {}}),
        "old backup restores an empty shelf set"
    );
    assert_eq!(item_keys(&t.ok("library.list", json!({}))), vec!["SRC:a"]);

    // Assignments to unknown categories / blank keys are ignored; the rest kept.
    // Category names are normalized and createdAt/sortOrder preserved.
    let backup = json!({
        "schema": 1, "exportedAt": 7,
        "library": [title("SRC:a", "Alpha")],
        "history": [], "saved": [], "read": [],
        "categories": [
            {"id": "c1", "name": "  Читаю  ", "sortOrder": 4, "createdAt": 111},
            {"id": "c2", "name": "Брошено", "sortOrder": -1, "createdAt": 222}
        ],
        "categoryAssignments": {
            "SRC:a": ["c1", "ghost", "c1", "", "  "],
            "OTHER:key": ["c2"],
            "  ": ["c1"],
            "BAD:key": ["ghost"]
        }
    });
    let imported = t.ok("backup.import", json!({"data": backup.to_string()}));
    assert_eq!(imported, json!({"library": 1, "history": 0, "saved": 0, "read": 0}));
    assert_eq!(
        t.ok("category.list", json!({})),
        json!({
            "categories": [
                {"id": "c2", "name": "Брошено", "sortOrder": -1, "createdAt": 222},
                {"id": "c1", "name": "Читаю", "sortOrder": 4, "createdAt": 111}
            ],
            "assignments": {"OTHER:key": ["c2"], "SRC:a": ["c1"]}
        })
    );

    // Imported shelves participate in normal validation: update keeps createdAt
    // and duplicate-name detection sees imported names.
    let renamed = t.ok("category.upsert", json!({"id": "c1", "name": "Прочитано"}));
    assert_eq!(renamed["createdAt"], 111);
    assert_eq!(renamed["sortOrder"], 4);
    let err = t.err("category.upsert", json!({"name": "  БРОШЕНО "}));
    assert!(err.contains("уже существует"), "unexpected error: {err}");

    // Explicit nulls for the new optional fields are accepted as empty.
    let nulls = json!({
        "schema": 1, "library": [], "history": [], "saved": [], "read": [],
        "categories": null, "categoryAssignments": null
    });
    t.ok("backup.import", json!({"data": nulls.to_string()}));
    assert_eq!(t.ok("category.list", json!({})), json!({"categories": [], "assignments": {}}));
}

#[test]
fn backup_import_rejects_invalid_categories_without_changes() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:a", "Alpha")}));
    upsert(&t, Some("c1"), "Читаю", Some(3));
    t.ok("category.assign", json!({"titleKey": "SRC:a", "categoryIds": ["c1"]}));
    let before = t.ok("category.list", json!({}));

    let payload_with = |categories: Value, assignments: Value| -> String {
        json!({
            "schema": 1, "exportedAt": 1,
            "library": [title("SRC:a", "Alpha")],
            "history": [], "saved": [], "read": [],
            "categories": categories,
            "categoryAssignments": assignments
        })
        .to_string()
    };
    let assert_unchanged = |t: &TestCore, label: &str| {
        assert_eq!(t.ok("category.list", json!({})), before, "{label}: shelves changed");
        assert_eq!(
            item_keys(&t.ok("library.list", json!({}))),
            vec!["SRC:a"],
            "{label}: library changed"
        );
        assert_eq!(
            item_keys(&t.ok("library.list", json!({"categoryId": "c1"}))),
            vec!["SRC:a"],
            "{label}: shelf filter changed"
        );
    };

    let too_many: Vec<Value> = (0..101)
        .map(|i| json!({"id": format!("many-{i}"), "name": format!("Полка {i}"), "sortOrder": i, "createdAt": 1}))
        .collect();

    let cases: Vec<(String, &str)> = vec![
        (payload_with(json!([{"id": " ", "name": "Пусто"}]), json!({})), "categories[0].id"),
        (payload_with(json!([{"id": "x", "name": "   "}]), json!({})), "categories[0].name"),
        (payload_with(json!([{"id": "x", "name": "Я".repeat(61)}]), json!({})), "categories[0].name"),
        (
            payload_with(json!([{"id": "x", "name": "Одна"}, {"id": "x", "name": "Две"}]), json!({})),
            "categories[1].id",
        ),
        (
            payload_with(json!([{"id": "x", "name": "Одна"}, {"id": "y", "name": "  ОДНА "}]), json!({})),
            "categories[1].name",
        ),
        (payload_with(json!(["not-an-object"]), json!({})), "Некорректные данные резервной копии"),
        (payload_with(json!(too_many), json!({})), "полок"),
        (
            payload_with(json!([{"id": "x", "name": "Одна"}]), json!(["not-a-map"])),
            "Некорректные данные резервной копии",
        ),
        (
            payload_with(json!([{"id": "x", "name": "Одна"}]), json!({"SRC:a": "c1"})),
            "Некорректные данные резервной копии",
        ),
    ];
    for (index, (payload, needle)) in cases.iter().enumerate() {
        let err = t.err("backup.import", json!({"data": payload}));
        assert!(
            err.contains(needle),
            "case {index}: expected «{needle}» in error, got: {err}"
        );
        assert_unchanged(&t, &format!("case {index}"));
    }

    // Structural corruption of the new fields is rejected by serde before any write.
    let bad_types = payload_with(json!([{"id": 5, "name": "Одна"}]), json!({}));
    assert!(!t.err("backup.import", json!({"data": bad_types})).is_empty());
    assert_unchanged(&t, "categories[0].id wrong type");
    let bad_assignment = payload_with(json!([{"id": "x", "name": "Одна"}]), json!({"SRC:a": [5]}));
    assert!(!t.err("backup.import", json!({"data": bad_assignment})).is_empty());
    assert_unchanged(&t, "assignment id wrong type");

    // Missing schema / wrong schema still rejected as before, shelves intact.
    for bad in [
        json!({"library": [], "categories": [{"id": "x", "name": "Одна"}]}).to_string(),
        json!({"schema": 2, "library": [], "categories": []}).to_string(),
    ] {
        let err = t.err("backup.import", json!({"data": bad}));
        assert!(err.contains("schema") || err.contains("версия"), "unexpected error: {err}");
        assert_unchanged(&t, "schema validation");
    }
}

#[test]
fn v4_database_upgrades_through_core_init_and_keeps_data() {
    let t = TestCore::new();
    t.ok("library.add", json!({"title": title("SRC:keep", "Keep")}));
    t.ok("saved.save", json!({"id": "s1", "name": "Saved", "query": "q", "filter": {}}));

    // Simulate a real v4 database: no v5 tables and user_version = 4.
    {
        let conn = rusqlite::Connection::open(&t.db_path).unwrap();
        conn.execute_batch(
            "DROP TABLE title_categories; DROP TABLE categories; PRAGMA user_version = 4;",
        )
        .unwrap();
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
        assert_eq!(version, 4);
        let has_categories: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN ('categories', 'title_categories')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(has_categories, 0);
    }

    // A fresh Core opening the v4 DB applies migration 5 during init.
    let core = Core::new();
    let env = parse_envelope(&core.call("init", &json!({"dbPath": t.db_path}).to_string()));
    assert_eq!(env["ok"], true, "init on v4 db failed: {env}");
    let call = |method: &str, params: Value| -> Value {
        let env = parse_envelope(&core.call(method, &params.to_string()));
        assert_eq!(env["ok"], true, "{method} failed: {env}");
        env["data"].clone()
    };
    assert_eq!(item_keys(&call("library.list", json!({}))), vec!["SRC:keep"]);
    assert_eq!(call("saved.list", json!({}))["items"].as_array().unwrap().len(), 1);
    assert_eq!(call("category.list", json!({})), json!({"categories": [], "assignments": {}}));
    let cat = call("category.upsert", json!({"name": "Читаю"}));
    call("category.assign", json!({"titleKey": "SRC:keep", "categoryIds": [cat["id"]]}));
    assert_eq!(
        item_keys(&call("library.list", json!({"categoryId": cat["id"]}))),
        vec!["SRC:keep"]
    );

    // Re-opening the same database is idempotent and keeps the shelves.
    let again = Core::new();
    let env = parse_envelope(&again.call("init", &json!({"dbPath": t.db_path}).to_string()));
    assert_eq!(env["ok"], true, "re-init failed: {env}");
    let listing = parse_envelope(&again.call("category.list", "{}"));
    assert_eq!(listing["data"]["categories"].as_array().unwrap().len(), 1);
    assert_eq!(listing["data"]["assignments"]["SRC:keep"], json!([cat["id"]]));
    drop(core);
    drop(again);

    let conn = rusqlite::Connection::open(&t.db_path).unwrap();
    let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0)).unwrap();
    assert_eq!(version, 5);
    let has_index: i64 = conn
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'idx_title_categories_category')",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(has_index, 1);
}
