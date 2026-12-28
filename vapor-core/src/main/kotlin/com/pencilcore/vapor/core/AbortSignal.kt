// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.cancellation.CancellationException

/** Thrown when a run is aborted through [AbortSignal.abort] or `Agent.abort()`. */
class AgentAbortException(message: String = "Operation aborted") : CancellationException(message)

/**
 * Kotlin counterpart of JS `AbortSignal`. Cooperative: hooks, tools and
 * `StreamFn` implementations should check [isAborted] / [throwIfAborted].
 */
class AbortSignal {
    @Volatile
    var isAborted: Boolean = false
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun onAbort(listener: () -> Unit) {
        if (isAborted) {
            listener()
            return
        }
        listeners.add(listener)
        if (isAborted && listeners.remove(listener)) listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun abort() {
        if (isAborted) return
        isAborted = true
        for (listener in listeners) {
            runCatching { listener() }
        }
        listeners.clear()
    }

    fun throwIfAborted() {
        if (isAborted) throw AgentAbortException()
    }
}