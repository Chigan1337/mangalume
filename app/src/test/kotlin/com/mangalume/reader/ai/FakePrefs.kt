package com.mangalume.reader.ai

import android.content.SharedPreferences

/** In-memory SharedPreferences fake for plain JVM tests (no Android framework needed). */
class FakePrefs(initial: Map<String, Any?> = emptyMap()) : SharedPreferences {
    private val data: HashMap<String, Any?> = HashMap(initial)

    override fun getAll(): MutableMap<String, *> = HashMap(data)

    override fun getString(key: String?, defValue: String?): String? {
        if (key == null) return defValue
        return if (data.containsKey(key)) data[key] as? String else defValue
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? {
        if (key == null) return defValues
        return if (data.containsKey(key)) (data[key] as? Set<String>) else defValues
    }

    override fun getInt(key: String?, defValue: Int): Int {
        if (key == null) return defValue
        return if (data.containsKey(key)) (data[key] as? Int) ?: defValue else defValue
    }

    override fun getLong(key: String?, defValue: Long): Long {
        if (key == null) return defValue
        return if (data.containsKey(key)) (data[key] as? Long) ?: defValue else defValue
    }

    override fun getFloat(key: String?, defValue: Float): Float {
        if (key == null) return defValue
        return if (data.containsKey(key)) (data[key] as? Float) ?: defValue else defValue
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        if (key == null) return defValue
        return if (data.containsKey(key)) (data[key] as? Boolean) ?: defValue else defValue
    }

    override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = FakeEditor(this)

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    internal fun snapshotData(): HashMap<String, Any?> = HashMap(data)

    internal fun replaceAll(values: Map<String, Any?>) {
        data.clear()
        data.putAll(values)
    }

    private class FakeEditor(private val prefs: FakePrefs) : SharedPreferences.Editor {
        private val working: HashMap<String, Any?> = prefs.snapshotData()

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            if (key != null) working[key] = value
            return this
        }

        override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor {
            if (key != null) working[key] = values?.toSet()
            return this
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
            if (key != null) working[key] = value
            return this
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
            if (key != null) working[key] = value
            return this
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
            if (key != null) working[key] = value
            return this
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
            if (key != null) working[key] = value
            return this
        }

        override fun remove(key: String?): SharedPreferences.Editor {
            if (key != null) working.remove(key)
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            working.clear()
            return this
        }

        override fun commit(): Boolean {
            prefs.replaceAll(working)
            return true
        }

        override fun apply() {
            prefs.replaceAll(working)
        }
    }
}
