package com.mangalume.reader.core

import androidx.annotation.Keep

/**
 * Low-level JNI facade to the Rust core.
 *
 * Every call takes a method name and a JSON payload and returns a JSON envelope:
 *   {"ok": true, "data": ...} or {"ok": false, "error": "..."}
 *
 * The payload schema is documented in docs/CONTRACTS.md. Keep calls coarse-grained;
 * never call this per frame.
 */
@Keep
object NativeCore {
    init {
        System.loadLibrary("mangalume_core")
    }

    @JvmStatic
    external fun call(method: String, paramsJson: String): String
}
