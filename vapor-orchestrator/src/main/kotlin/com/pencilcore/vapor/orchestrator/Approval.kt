// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import kotlinx.serialization.json.JsonElement

/** A tool call that needs explicit user approval before execution. */
data class ApprovalRequest(
    val toolCallId: String,
    val toolName: String,
    val description: String,
    val arguments: JsonElement,
)

/** User-facing approval gate; return true to allow the tool call. */
fun interface ApprovalGate {
    suspend fun request(request: ApprovalRequest): Boolean

    companion object {
        val ALLOW_ALL = ApprovalGate { true }
        val DENY_ALL = ApprovalGate { false }
    }
}