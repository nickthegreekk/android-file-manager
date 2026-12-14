package com.nikosm.filemanager.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small global app preferences (not per-folder, not per-storage). */
object Prefs {

    private const val FILE = "settings"
    private const val KEY_SHOW_HIDDEN = "show_hidden"

    private val _showHidden = MutableStateFlow(false)

    /** Whether dot-files (names starting with '.') are listed. Global, persisted. */
    val showHidden: StateFlow<Boolean> = _showHidden

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _showHidden.value = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
    }

    fun setShowHidden(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOW_HIDDEN, value).apply()
        _showHidden.value = value
    }
}
