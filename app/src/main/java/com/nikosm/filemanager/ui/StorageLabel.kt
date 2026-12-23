package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory

/** Human name for a storage id (internal, app files, volume, or the saved storage's name). */
fun storageLabel(context: Context, storageId: String): String = when {
    storageId == FsFactory.STORAGE_LOCAL -> Tr.t("Internal storage")
    storageId == FsFactory.STORAGE_APP_FILES -> Tr.t("App files")
    storageId == FsFactory.STORAGE_SYSTEM -> Tr.t("System storage")
    storageId == FsFactory.STORAGE_TEMP -> Tr.t("Temporary files")
    storageId.startsWith("volume:") ->
        FsFactory.removableVolumes(context).firstOrNull { it.id == storageId }?.label ?: Tr.t("Removable")
    else -> AppStore(context).storage(storageId)?.name ?: storageId
}

/** Local storages (internal, app files, removable volume) — the ones that have a Trash. */
fun isLocalStorageId(storageId: String): Boolean =
    storageId == FsFactory.STORAGE_LOCAL ||
        storageId == FsFactory.STORAGE_APP_FILES ||
        storageId.startsWith("volume:")
