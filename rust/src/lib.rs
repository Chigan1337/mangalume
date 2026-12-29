//! MangaLume Rust core: SQLite catalog, library, history, saved searches,
//! filter engine and the JNI facade (`NativeCore.call`).
//!
//! The JNI contract lives in `docs/CONTRACTS.md` §1. All business logic is
//! reachable through `api::Core::call(method, paramsJson) -> envelope JSON`,
//! which is also what the unit/integration tests exercise on the host.

pub mod api;
pub mod features;
pub mod filter;
pub mod model;
pub mod ratings;
pub mod store;
pub mod tags;

/// Internal result type: `Err` carries a human-readable message that is placed
/// into the `{"ok":false,"error":...}` envelope.
pub type ApiResult<T> = Result<T, String>;

use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;

/// JNI entry point for `com.mangalume.reader.core.NativeCore.call`.
///
/// Kotlin declaration:
/// ```kotlin
/// @JvmStatic external fun call(method: String, paramsJson: String): String
/// ```
/// The exported symbol is `Java_com_mangalume_reader_core_NativeCore_call`.
/// Panics are caught here as a last line of defence (the API layer already
/// catches them), so unwinding never crosses the FFI boundary.
#[no_mangle]
pub extern "system" fn Java_com_mangalume_reader_core_NativeCore_call<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    method: JString<'local>,
    params: JString<'local>,
) -> jstring {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        let method: String = match env.get_string(&method) {
            Ok(value) => value.into(),
            Err(e) => return api::error_envelope(&format!("JNI: не удалось прочитать method: {e}")),
        };
        let params: String = match env.get_string(&params) {
            Ok(value) => value.into(),
            Err(e) => return api::error_envelope(&format!("JNI: не удалось прочитать params: {e}")),
        };
        api::handle_call(&method, &params)
    }));

    let response = match outcome {
        Ok(response) => response,
        Err(payload) => api::error_envelope(&format!(
            "Внутренняя ошибка ядра: {}",
            api::panic_text(payload.as_ref())
        )),
    };

    match env.new_string(&response) {
        Ok(java_string) => java_string.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
