// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 把「当前协程正在为哪个会话跑」挂进协程上下文。
 *
 * 一次运行（agent.prompt / continueRun）在 [ConversationScope] 里执行时，同样在这个协程里跑的工具调用、
 * 审批钩子、错误重试回调都能通过 `currentCoroutineContext()[ConversationScope]` 知道自己属于哪个会话，
 * 于是多个会话可以同时在后台各跑各的（浏览器工具落到自己会话的工作台、审批排队、重试提示不串台）。
 */
class ConversationScope(val conversationId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ConversationScope>
}