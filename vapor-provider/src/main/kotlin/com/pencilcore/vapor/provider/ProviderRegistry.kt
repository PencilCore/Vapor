// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider

import com.pencilcore.vapor.core.AssistantMessageEventStream
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.OutputGuardPolicy
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.provider.anthropic.AnthropicProvider
import com.pencilcore.vapor.provider.gemini.GeminiProvider
import com.pencilcore.vapor.provider.openai.OpenAiCompatibleProvider
import com.pencilcore.vapor.provider.openai.defaultOkHttpClient
import okhttp3.OkHttpClient

/**
 * 按协议路由的 [StreamFn]：`Model.api`（ProviderApi.modelApi 产出）决定走哪套实现，
 * 取不到时回退看 `Model.provider`；其余一律按 OpenAI 兼容处理。
 *
 * 三种实现共用同一个 OkHttpClient 与输出保护策略；分析器 / 摘要等旁路也可以直接把它当 [StreamFn] 用，
 * 这样换成 Anthropic / Gemini 自定义服务商后，小模型任务和记忆分析同样能走对协议。
 */
class ProviderRegistry(
    client: OkHttpClient = defaultOkHttpClient(),
    outputGuardPolicy: OutputGuardPolicy = OutputGuardPolicy.DEFAULT,
) : StreamFn {
    val openai: OpenAiCompatibleProvider = OpenAiCompatibleProvider(client, outputGuardPolicy = outputGuardPolicy)
    val anthropic: AnthropicProvider = AnthropicProvider(client, outputGuardPolicy)
    val gemini: GeminiProvider = GeminiProvider(client, outputGuardPolicy)

    /** 透传给 OpenAI 通道的工具截图张数设置（加速模式会关掉）。 */
    var maxToolResultImages: Int
        get() = openai.maxToolResultImages
        set(value) { openai.maxToolResultImages = value }

    fun resolve(model: Model): StreamFn {
        val api = model.api.trim().lowercase()
        return when {
            api.startsWith("anthropic") -> anthropic
            api.startsWith("gemini") || api.startsWith("google") -> gemini
            api.startsWith("openai") -> openai
            else -> when (ProviderApi.normalize(model.provider)) {
                ProviderApi.ANTHROPIC -> anthropic
                ProviderApi.GEMINI -> gemini
                else -> openai
            }
        }
    }

    override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): AssistantMessageEventStream =
        resolve(model).stream(model, context, options)

    companion object {
        /** 进程级共享实例：主对话与各分析器共用一套连接池。 */
        val shared: ProviderRegistry by lazy { ProviderRegistry() }
    }
}