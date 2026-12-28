// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.RetryPolicy

/**
 * 把设置里的「模型请求自动重试」参数转成编排层的 [RetryPolicy]。
 *
 * 主对话 / 子代理（编排层）、上下文压缩摘要与替补模型的四个轻量任务（标题总结、闪记分析、
 * 经验卡提炼、学习步骤总结）共用这一份策略：设置页修改后下一次模型请求立即生效。
 * 默认对任何请求失败都重试（仅用户主动停止不重试），重试次数由「模型请求最多尝试次数」控制，
 * 每次重试前的等待时长由「重试时长」控制。
 */
internal fun VaporSettings.toRetryPolicy(): RetryPolicy = RetryPolicy(
    maxAttempts = modelRetryMaxAttempts.coerceIn(
        VaporSettings.MIN_MODEL_RETRY_ATTEMPTS,
        VaporSettings.MAX_MODEL_RETRY_ATTEMPTS,
    ),
    retryDelayMs = modelRetryBaseDelayMs.toLong().coerceIn(
        VaporSettings.MIN_MODEL_RETRY_BASE_DELAY_MS.toLong(),
        VaporSettings.MAX_MODEL_RETRY_BASE_DELAY_MS.toLong(),
    ),
)