package com.nikosm.filemanager.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small global app preferences (not per-folder, not per-storage). */
object Prefs {

    private const val FILE = "settings"
    private const val KEY_SHOW_HIDDEN = "show_hidden"
    private const val KEY_USE_TRASH = "use_trash"

    private val _showHidden = MutableStateFlow(false)

    /** Whether dot-files (names starting with '.') are listed. Global, persisted. */
    val showHidden: StateFlow<Boolean> = _showHidden

    private val _useTrash = MutableStateFlow(true)

    /** Whether Delete moves items to the app's Trash (restorable) instead of deleting for good. */
    val useTrash: StateFlow<Boolean> = _useTrash

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _showHidden.value = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
        _useTrash.value = prefs.getBoolean(KEY_USE_TRASH, true)
    }

    fun setUseTrash(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_USE_TRASH, value).apply()
        _useTrash.value = value
    }

    fun setShowHidden(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOW_HIDDEN, value).apply()
        _showHidden.value = value
    }
}
