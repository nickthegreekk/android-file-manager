package com.nikosm.filemanager.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.nikosm.filemanager.fs.FsPath

/**
 * Scroll positions of folder lists, kept outside the browser's composition so that leaving a
 * folder for a file (text editor, image viewer, player, PDF …) and coming back puts the list
 * where it was. Inside the browser the lists keep their LazyListState/LazyGridState per path in a
 * remember map; this object is the copy that survives the browser being closed for another screen.
 *
 * Keyed by storage id + path ([key]); list and grid positions are stored separately because the
 * view mode can differ between visits.
 */
object BrowserScroll {
    data class Pos(val index: Int, val offset: Int)

    private val lists = HashMap<String, Pos>()
    private val grids = HashMap<String, Pos>()

    fun key(storageId: String, path: FsPath): String =
        storageId + "|" + path.toString()

    fun list(key: String): Pos? = lists[key]

    fun grid(key: String): Pos? = grids[key]

    fun saveList(key: String, index: Int, offset: Int) {
        if (index <= 0 && offset <= 0) lists.remove(key) else lists[key] = Pos(index, offset)
    }

    fun saveGrid(key: String, index: Int, offset: Int) {
        if (index <= 0 && offset <= 0) grids.remove(key) else grids[key] = Pos(index, offset)
    }

    /** Drops a folder's remembered position, e.g. when its tab is closed. */
    fun forget(storageId: String, path: FsPath) {
        val k = key(storageId, path)
        lists.remove(k)
        grids.remove(k)
    }
}
