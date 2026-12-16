package com.mparticle.kits.mocks

import android.content.SharedPreferences
import android.content.SharedPreferences.Editor
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import java.util.TreeSet

class MockSharedPreferences :
    SharedPreferences,
    Editor {
    private val values: MutableMap<String, Any?> = HashMap()

    override fun getAll(): Map<String, *> = HashMap(values)

    override fun getString(
        key: String,
        defValue: String?,
    ): String? = values[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String,
        defValues: Set<String>?,
    ): Set<String>? = values[key] as? Set<String> ?: defValues ?: TreeSet()

    override fun getInt(
        key: String,
        defValue: Int,
    ): Int = values[key] as? Int ?: defValue

    override fun getLong(
        key: String,
        defValue: Long,
    ): Long = values[key] as? Long ?: defValue

    override fun getFloat(
        key: String,
        defValue: Float,
    ): Float = values[key] as? Float ?: defValue

    override fun getBoolean(
        key: String,
        defValue: Boolean,
    ): Boolean = values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): Editor = this

    override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {}

    override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {}

    override fun putString(
        key: String,
        value: String?,
    ): Editor {
        if (value == null) {
            values.remove(key)
        } else {
            values[key] = value
        }
        return this
    }

    override fun putStringSet(
        key: String,
        values: Set<String>?,
    ): Editor {
        if (values == null) {
            this.values.remove(key)
        } else {
            this.values[key] = HashSet(values)
        }
        return this
    }

    override fun putInt(
        key: String,
        value: Int,
    ): Editor {
        values[key] = value
        return this
    }

    override fun putLong(
        key: String,
        value: Long,
    ): Editor {
        values[key] = value
        return this
    }

    override fun putFloat(
        key: String,
        value: Float,
    ): Editor {
        values[key] = value
        return this
    }

    override fun putBoolean(
        key: String,
        value: Boolean,
    ): Editor {
        values[key] = value
        return this
    }

    override fun remove(key: String): Editor {
        values.remove(key)
        return this
    }

    override fun clear(): Editor {
        values.clear()
        return this
    }

    override fun commit(): Boolean = true

    override fun apply() {}
}
