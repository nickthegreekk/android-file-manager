package com.nikosm.filemanager.data

import android.content.Context
import android.content.SharedPreferences
import com.nikosm.filemanager.fs.FsPath
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the UI remembers across process death: the open browser tabs (with the active one) and the
 * clipboard (copy or cut). Saved as JSON in SharedPreferences "session". Paths are the FsPath
 * string form ("/a/b"); a broken one is skipped on load.
 */
object SessionStore {
    private const val FILE = "session"

    data class Tab(
        val storageId: String,
        val path: String,
        val name: String? = null,
        /** True for the Apps tab (its storageId is the sentinel "apps"). */
        val apps: Boolean = false,
    )
    data class State(
        val tabs: List<Tab>,
        val active: Int,
        val clip: List<Tab>,
        val cut: Boolean,
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): State {
        val raw = prefs(context).getString("state", null)
            ?: return State(emptyList(), -1, emptyList(), false)
        return try {
            val o = JSONObject(raw)
            State(
                tabs = readList(o.optJSONArray("tabs")),
                active = o.optInt("active", -1),
                clip = readList(o.optJSONArray("clip")),
                cut = o.optBoolean("cut", false),
            )
        } catch (e: Exception) {
            State(emptyList(), -1, emptyList(), false)
        }
    }

    fun save(context: Context, state: State) {
        val o = JSONObject()
        o.put("tabs", writeList(state.tabs))
        o.put("active", state.active)
        o.put("clip", writeList(state.clip))
        o.put("cut", state.cut)
        prefs(context).edit().putString("state", o.toString()).apply()
    }

    private fun readList(a: JSONArray?): List<Tab> {
        if (a == null) return emptyList()
        val out = ArrayList<Tab>()
        for (i in 0 until a.length()) {
            val e = a.optJSONObject(i) ?: continue
            val s = e.optString("s", "")
            val p = e.optString("p", "/")
            val n = if (e.has("n")) e.optString("n") else null
            val a = e.optBoolean("a", false)
            if (s.isNotEmpty()) out += Tab(s, p, n?.takeIf { it.isNotEmpty() }, a)
        }
        return out
    }

    private fun writeList(list: List<Tab>): JSONArray {
        val a = JSONArray()
        for (t in list) {
            val e = JSONObject()
            e.put("s", t.storageId)
            e.put("p", t.path)
            if (t.name != null) e.put("n", t.name)
            if (t.apps) e.put("a", true)
            a.put(e)
        }
        return a
    }
}
