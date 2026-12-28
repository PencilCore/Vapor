// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.view.Surface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 进程内 Surface 交接登记表：App 进程登记待读取的 ImageReader Surface 并发放短时有效的凭据，
 * 特权 helper 进程凭凭据通过 [DisplaySurfaceProvider] 取走。
 */
object DisplaySurfaceRegistry {
    const val TOKEN_TTL_MS = 15_000L

    private val surfaces = ConcurrentHashMap<String, Surface>()
    private val deadlines = ConcurrentHashMap<String, Long>()

    fun register(surface: Surface): String {
        dropExpired()
        val token = UUID.randomUUID().toString()
        surfaces[token] = surface
        deadlines[token] = System.currentTimeMillis() + TOKEN_TTL_MS
        return token
    }

    /** 取出并移除；过期或已失效返回 null。 */
    fun take(token: String): Surface? {
        dropExpired()
        val surface = surfaces.remove(token) ?: return null
        deadlines.remove(token)
        return surface.takeIf { it.isValid }
    }

    fun unregister(token: String) {
        surfaces.remove(token)
        deadlines.remove(token)
    }

    private fun dropExpired() {
        val now = System.currentTimeMillis()
        val iterator = deadlines.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value <= now) {
                iterator.remove()
                surfaces.remove(entry.key)
            }
        }
    }
}