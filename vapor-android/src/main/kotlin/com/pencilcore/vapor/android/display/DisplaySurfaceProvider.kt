// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.view.Surface

/**
 * 供特权 helper（uid 1000）通过 IActivityManager.getContentProviderExternal 取回 App 进程的 Surface。
 * 不对外导出，普通应用访问不到。
 */
class DisplaySurfaceProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_GET_SURFACE) return null
        val token = extras?.getString(EXTRA_TOKEN) ?: return null
        val surface = DisplaySurfaceRegistry.take(token) ?: return null
        return Bundle().apply {
            classLoader = Surface::class.java.classLoader
            putParcelable(EXTRA_SURFACE, surface)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.pencilcore.vapor.android.display.surface"
        const val METHOD_GET_SURFACE = "get_surface"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_SURFACE = "surface"
    }
}