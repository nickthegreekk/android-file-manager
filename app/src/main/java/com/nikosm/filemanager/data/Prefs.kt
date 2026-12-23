package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small global app preferences (not per-folder, not per-storage). */
object Prefs {

    private const val FILE = "settings"
    private const val KEY_SHOW_HIDDEN = "show_hidden"
    private const val KEY_USE_TRASH = "use_trash"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_ACCENT_COLOR = "accent_color"
    private const val KEY_SYNC_WIFI_ONLY = "sync_wifi_only"
    private const val KEY_VIEW_MODE = "view_mode"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_ROOT = "root_enabled"
    private const val KEY_EDITOR_TEXT_SIZE = "editor_text_size"
    private const val KEY_VAULT_LOCK_MINUTES = "vault_lock_minutes"
    private const val KEY_EDITOR_WRAP = "editor_wrap"
    private const val KEY_EDITOR_LINE_NUMBERS = "editor_line_numbers"

    private val _showHidden = MutableStateFlow(false)

    /** Whether dot-files (names starting with '.') are listed. Global, persisted. */
    val showHidden: StateFlow<Boolean> = _showHidden

    private val _useTrash = MutableStateFlow(true)

    /** Whether Delete moves items to the app's Trash (restorable) instead of deleting for good. */
    val useTrash: StateFlow<Boolean> = _useTrash

    private val _themeMode = MutableStateFlow("system")

    /** "system", "light" or "dark". */
    val themeMode: StateFlow<String> = _themeMode

    private val _dynamicColor = MutableStateFlow(true)

    /** Wallpaper colours (Material You, Android 12+); off = the chosen accent colour. */
    val dynamicColor: StateFlow<Boolean> = _dynamicColor

    private val _accentColor = MutableStateFlow("#6750A4")

    /** Seed colour as "#RRGGBB" for the accent scheme when [dynamicColor] is off. */
    val accentColor: StateFlow<String> = _accentColor

    private val _syncWifiOnly = MutableStateFlow(true)

    /** Scheduled syncs run only on unmetered (Wi-Fi) networks; off = any connection. */
    val syncWifiOnly: StateFlow<Boolean> = _syncWifiOnly

    private val _viewMode = MutableStateFlow(ViewMode.DETAIL)

    /** How folder and media lists are drawn: Detail list (rows with size/date) by default. */
    val viewMode: StateFlow<ViewMode> = _viewMode

    private val _language = MutableStateFlow("system")

    /** UI language: "system" (follow the device) or "en" / "el" / "es" / "pt" / "pt_BR". */
    val language: StateFlow<String> = _language

    private val _rootEnabled = MutableStateFlow(false)

    /** Off by default: System storage uses su (Magisk) for the real / and writes where allowed. */
    val rootEnabled: StateFlow<Boolean> = _rootEnabled

    private val _vaultLockMinutes = MutableStateFlow(3)

    /** Minutes without a touch before the unlocked vault locks itself; 0 = never. */
    val vaultLockMinutes: StateFlow<Int> = _vaultLockMinutes

    /** The auto-lock choices shown in Vault settings (minutes; 0 = never). */
    val VAULT_LOCK_CHOICES = listOf(0, 1, 3, 5, 10)

    private val _editorTextSize = MutableStateFlow(14)

    /** Text editor font size in sp (12, 14, 18 or 22). */
    val editorTextSize: StateFlow<Int> = _editorTextSize

    private val _editorWrap = MutableStateFlow(true)

    /** Whether the text editor wraps long lines; off = lines run on and scroll sideways. */
    val editorWrap: StateFlow<Boolean> = _editorWrap

    private val _editorLineNumbers = MutableStateFlow(false)

    /** Whether the text editor shows line numbers in a gutter. */
    val editorLineNumbers: StateFlow<Boolean> = _editorLineNumbers

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _showHidden.value = prefs.getBoolean(KEY_SHOW_HIDDEN, false)
        _useTrash.value = prefs.getBoolean(KEY_USE_TRASH, true)
        _themeMode.value = prefs.getString(KEY_THEME_MODE, "system") ?: "system"
        _dynamicColor.value = prefs.getBoolean(KEY_DYNAMIC_COLOR, true)
        _accentColor.value = prefs.getString(KEY_ACCENT_COLOR, "#6750A4") ?: "#6750A4"
        _syncWifiOnly.value = prefs.getBoolean(KEY_SYNC_WIFI_ONLY, true)
        val savedView = prefs.getString(KEY_VIEW_MODE, ViewMode.DETAIL.name) ?: ViewMode.DETAIL.name
        _viewMode.value = ViewMode.entries.firstOrNull { it.name == savedView } ?: ViewMode.DETAIL
        val lang = prefs.getString(KEY_LANGUAGE, "system") ?: "system"
        _language.value = lang
        Tr.language = lang
        _rootEnabled.value = prefs.getBoolean(KEY_ROOT, false)
        _editorTextSize.value = prefs.getInt(KEY_EDITOR_TEXT_SIZE, 14).coerceIn(8, 32)
        _editorWrap.value = prefs.getBoolean(KEY_EDITOR_WRAP, true)
        _editorLineNumbers.value = prefs.getBoolean(KEY_EDITOR_LINE_NUMBERS, false)
        _vaultLockMinutes.value = prefs.getInt(KEY_VAULT_LOCK_MINUTES, 3).let { if (it == 0 || it in VAULT_LOCK_CHOICES) it else 3 }
    }

    fun setVaultLockMinutes(context: Context, minutes: Int) {
        val v = if (minutes == 0 || minutes in VAULT_LOCK_CHOICES) minutes else 3
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt(KEY_VAULT_LOCK_MINUTES, v).apply()
        _vaultLockMinutes.value = v
    }

    fun setEditorTextSize(context: Context, value: Int) {
        val v = value.coerceIn(8, 32)
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putInt(KEY_EDITOR_TEXT_SIZE, v).apply()
        _editorTextSize.value = v
    }

    fun setEditorWrap(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_EDITOR_WRAP, value).apply()
        _editorWrap.value = value
    }

    fun setEditorLineNumbers(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_EDITOR_LINE_NUMBERS, value).apply()
        _editorLineNumbers.value = value
    }

    fun setThemeMode(context: Context, value: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME_MODE, value).apply()
        _themeMode.value = value
    }

    fun setDynamicColor(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()
        _dynamicColor.value = value
    }

    fun setAccentColor(context: Context, value: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_ACCENT_COLOR, value).apply()
        _accentColor.value = value
    }

    fun setSyncWifiOnly(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SYNC_WIFI_ONLY, value).apply()
        _syncWifiOnly.value = value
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

    fun setViewMode(context: Context, value: ViewMode) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_VIEW_MODE, value.name).apply()
        _viewMode.value = value
    }

    /** The component (pkg/cls) remembered for [ext] in "Open with", or null. */
    fun openWithDefault(context: Context, ext: String): String? =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString("open_with_" + ext.lowercase(), null)

    /** The label of the remembered app for [ext] (for the menu item "Open with <app>"). */
    fun openWithDefaultLabel(context: Context, ext: String): String? =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString("open_with_label_" + ext.lowercase(), null)

    /** Remembers [component]/[label] as the "Open with" app for [ext]; null forgets it. */
    fun setOpenWithDefault(context: Context, ext: String, component: String?, label: String? = null) {
        val e = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        if (component == null) {
            e.remove("open_with_" + ext.lowercase()).remove("open_with_label_" + ext.lowercase())
        } else {
            e.putString("open_with_" + ext.lowercase(), component)
            e.putString("open_with_label_" + ext.lowercase(), label)
        }
        e.apply()
    }

    fun setRootEnabled(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ROOT, value).apply()
        _rootEnabled.value = value
    }

    fun setLanguage(context: Context, value: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_LANGUAGE, value).apply()
        _language.value = value
        Tr.language = value
    }
}

/** How folder and media lists are drawn; Detail list (rows with size/date) is the default. */
enum class ViewMode {
    LIST, DETAIL, GRID3, GRID4;

    /** Localised list label; computed on read so a language change is picked up. */
    val label: String get() = when (this) {
        LIST -> Tr.t("List")
        DETAIL -> Tr.t("Detail list")
        GRID3 -> Tr.t("Three icons")
        GRID4 -> Tr.t("Four icons")
    }
}
