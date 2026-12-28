//! Shared helpers for the JSON API integration tests.
#![allow(dead_code)]

use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};

use mangalume_core::api::Core;
use serde_json::{json, Value};

static COUNTER: AtomicU64 = AtomicU64::new(0);

/// A `Core` initialized against a fresh temporary database (nested parent
/// directories are created by `init`). Cleaned up on drop.
pub struct TestCore {
    core: Option<Core>,
    pub dir: PathBuf,
    pub db_path: String,
}

impl TestCore {
    pub fn new() -> Self {
        let n = COUNTER.fetch_add(1, Ordering::SeqCst);
        let dir = std::env::temp_dir().join(format!(
            "mangalume_core_test_{}_{}",
            std::process::id(),
            n
        ));
        let _ = std::fs::remove_dir_all(&dir);
        let db_path = dir
            .join("files")
            .join("core")
            .join("mangalume.db")
            .to_string_lossy()
            .to_string();
        let core = Core::new();
        let raw = core.call("init", &json!({ "dbPath": db_path }).to_string());
        let env = parse_envelope(&raw);
        assert_eq!(env["ok"], true, "init failed: {raw}");
        TestCore {
            core: Some(core),
            dir,
            db_path,
        }
    }

    pub fn core(&self) -> &Core {
        self.core.as_ref().expect("core")
    }

    pub fn raw(&self, method: &str, params: &str) -> String {
        self.core().call(method, params)
    }

    pub fn env(&self, method: &str, params: Value) -> Value {
        parse_envelope(&self.raw(method, &params.to_string()))
    }

    pub fn ok(&self, method: &str, params: Value) -> Value {
        let env = self.env(method, params);
        assert_eq!(env["ok"], true, "{method} failed: {env}");
        env["data"].clone()
    }

    pub fn err(&self, method: &str, params: Value) -> String {
        let env = self.env(method, params);
        assert_eq!(env["ok"], false, "{method} unexpectedly succeeded: {env}");
        env["error"]
            .as_str()
            .expect("error must be a string")
            .to_string()
    }
}

impl Drop for TestCore {
    fn drop(&mut self) {
        self.core.take(); // close SQLite handles before deleting files
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

pub fn parse_envelope(raw: &str) -> Value {
    let value: Value = serde_json::from_str(raw)
        .unwrap_or_else(|e| panic!("invalid envelope JSON: {e}: {raw}"));
    assert!(value.is_object(), "envelope must be an object: {raw}");
    assert!(
        value.get("ok").and_then(Value::as_bool).is_some(),
        "envelope without boolean ok: {raw}"
    );
    value
}

/// Keys of a `{"items":[{... "key": ...}]}` payload.
pub fn item_keys(items: &Value) -> Vec<String> {
    items["items"]
        .as_array()
        .expect("items array")
        .iter()
        .map(|item| item["key"].as_str().expect("key string").to_string())
        .collect()
}

/// Keys of evaluation items `{"items":[{"title":{...}}]}`.
pub fn eval_keys(items: &Value) -> Vec<String> {
    items["items"]
        .as_array()
        .expect("items array")
        .iter()
        .map(|item| item["title"]["key"].as_str().expect("key string").to_string())
        .collect()
}

pub fn tag(title: &str, key: &str) -> Value {
    json!({ "key": key, "title": title })
}

/// Minimal complete TitleDto with overridable defaults.
pub fn title(key: &str, name: &str) -> Value {
    let source = key.split(':').next().unwrap_or("");
    json!({
        "key": key,
        "sourceId": source,
        "sourceName": "Test Source",
        "title": name,
        "altTitles": [],
        "url": format!("https://example.test/{key}"),
        "publicUrl": format!("https://example.test/{key}"),
        "rating": 0.0,
        "contentRating": "SAFE",
        "contentType": "MANGA",
        "coverUrl": null,
        "largeCoverUrl": null,
        "tags": [],
        "state": "ONGOING",
        "authors": [],
        "description": null,
        "chapterCount": 0,
        "updatedAt": 0,
        "sourceOrder": 0,
        "year": null
    })
}

pub fn chapter(key: &str, id: &str, title: &str, number: f64) -> Value {
    let source = key.split(':').next().unwrap_or("");
    json!({
        "key": key,
        "id": id,
        "sourceId": source,
        "title": title,
        "number": number,
        "volume": 0,
        "url": format!("https://example.test/{key}"),
        "scanlator": null,
        "uploadDate": 0,
        "branch": null
    })
}
