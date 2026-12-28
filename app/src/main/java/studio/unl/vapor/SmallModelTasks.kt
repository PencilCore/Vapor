// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.util.Log
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.orchestrator.RetryingStreamFn
import com.pencilcore.vapor.provider.ProviderApi
import com.pencilcore.vapor.provider.ProviderRegistry
import com.pencilcore.vapor.provider.openai.ReasoningSource
import com.pencilcore.vapor.provider.openai.resolveReasoningSource
import com.pencilcore.vapor.provider.openai.thinkingCapabilities

/**
 * 替补模型（原名「小模型」）：统一承接各类轻量的总结 / 分析任务，不参与正常对话。
 *
 * 交给替补模型做的事（每项都可在 设置 → 替补模型 单独开关）：
 * - 自动总结标题（默认关闭）；
 * - 闪记 AI 分析（MemoryAnalyzer：归类、摘要、抽字段、自动记入知识库；默认开）；
 * - 经验卡提炼与合并（ExperienceAnalyzer；默认开）；
 * - 自动化 · 学习的录制步骤总结（LearnAnalyzer；默认开）。
 * 不经替补模型、由当前对话模型自己跑的任务：
 * - 推测三个问题（对话页右上角下拉里开启；每轮回复后推测 3 个可点击的追问；默认关闭）。
 *
 * 模型来自 设置 → 替补模型 里单独指定的模型；未指定或已失效时回退到当前对话模型；
 * 后三项的开关关闭时也改由当前对话模型执行（自动总结标题关闭后不做总结）。
 * 持久化键仍是 smallModel（旧设置不迁移、不丢配置）。
 */
internal object SmallModelTasks {
    private const val TAG = "VaporBackupModel"
    /** 标题要极短，但推理模型（或无法关闭思考的模型）会先消耗思考 token，64 会被思考吃光导致没有正文、标题永远不变。 */
    private const val MAX_OUTPUT_TOKENS = 2048L
    private const val MAX_TITLE_LENGTH = 20
    private const val MAX_USER_CHARS = 600
    private const val MAX_REPLY_CHARS = 800
    /** 「推测三个问题」每次最多给几个追问。 */
    private const val FOLLOW_UP_COUNT = 3
    /** 推测追问时送给模型的最多上下文字符数（超出只保留最近的内容）。 */
    private const val MAX_FOLLOW_UP_CONTEXT_CHARS = 2400
    /** 单个追问的最大字符数，超出截断。 */
    private const val MAX_FOLLOW_UP_QUESTION_CHARS = 60
    private val provider = ProviderRegistry.shared

    /** 轻量任务解析出的模型：服务商资料 + 模型条目（可能来自替补模型，也可能回退到当前对话模型）。 */
    internal data class ResolvedModel(val profile: ProviderProfile, val model: ProviderModel)

    /**
     * 「交给替补模型做的事」里可单独开关的任务；对应开关关闭时不再交给替补模型，
     * 改由当前对话模型执行（与未指定 / 失效时的回退行为一致）。
     */
    enum class LightTask {
        /** 闪记 AI 分析（MemoryAnalyzer）。 */
        MEMORY_ANALYSIS,
        /** 经验卡提炼（ExperienceAnalyzer）。 */
        EXPERIENCE_EXTRACT,
        /** 学习步骤总结（LearnAnalyzer）。 */
        LEARN_SUMMARY,
    }

    /** 该任务在 设置 → 替补模型 里的开关是否打开（默认为开）。 */
    fun isTaskEnabled(settings: VaporSettings, task: LightTask): Boolean = when (task) {
        LightTask.MEMORY_ANALYSIS -> settings.smallModel.memoryAnalysis
        LightTask.EXPERIENCE_EXTRACT -> settings.smallModel.experienceExtract
        LightTask.LEARN_SUMMARY -> settings.smallModel.learnSummary
    }

    /**
     * 解析轻量任务要用的模型：
     * - [task] 为 null（自动总结标题，开关由调用方控制）或该任务的开关打开，且替补模型有效 → 替补模型；
     * - 任务开关关闭、未指定替补模型或所选服务商 / 模型已失效 → 回退到当前对话模型；
     * - 都没有时返回 null。
     */
    fun resolveLightModel(settings: VaporSettings, task: LightTask? = null): ResolvedModel? {
        if (task == null || isTaskEnabled(settings, task)) {
            settings.resolveSmallModel()?.let { (profile, model) -> return ResolvedModel(profile, model) }
        }
        val profile = settings.activeProvider ?: return null
        val model = settings.activeModel ?: return null
        return ResolvedModel(profile, model)
    }

    /** 按解析结果构造请求模型（与对话页一致：协议跟随服务商 type + 自定义请求头）。 */
    fun buildModel(resolved: ResolvedModel): Model {
        val profile = resolved.profile
        val model = resolved.model
        val headers = profile.customHeaders.orEmpty()
            .mapKeys { it.key.trim() }
            .filter { it.key.isNotEmpty() && it.value.isNotBlank() }
        return Model(
            id = model.modelId,
            name = model.title,
            api = ProviderApi.modelApi(profile.type),
            provider = ProviderApi.providerName(profile.type),
            baseUrl = profile.baseUrl.ifBlank { SettingsStore.DEFAULT_BASE_URL },
            reasoning = model.supportsReasoning,
            // 模型标了「视觉」能力时允许输入图片（闪记 AI 分析会把截图一并交给视觉模型）；其他轻量任务仍只发文字。
            input = if (model.supportsVision) listOf("text", "image") else listOf("text"),
            headers = headers,
            // 与对话页一致：带品牌 key，思考关闭 / 预算等字段才能按服务商正确适配。
            brand = ProviderBrand.resolveKey(
                brand = profile.brand,
                providerName = profile.name,
                baseUrl = profile.baseUrl,
                modelId = model.modelId,
            ).orEmpty(),
        )
    }

    private const val SYSTEM_PROMPT =
        "Your job is to title a conversation. Based on the user's question and the assistant's reply, output only the title itself — nothing else:\n" +
            "A short title, at most 12 characters (Chinese) or a few words (English), in the same language as the conversation, naming the specific topic / object / task directly (e.g. \"Bund route planning\", \"Fix Kotlin compile error\"); " +
            "do not start with vague words like \"User\", \"About\", \"Question\", \"Chat\" or \"Summary\", and do not copy the user's sentence verbatim; " +
            "no dates, quotes, numbering, emoji or prefixes like \"Title:\"."

    /** 标题总结的结果：成功给出标题；失败带原因，自动总结失败时据此在输入区上方短暂提示。 */
    internal sealed interface TitleSummaryResult {
        data class Success(val title: String) : TitleSummaryResult

        data class Failure(val kind: Kind, val detail: String = "") : TitleSummaryResult {
            enum class Kind { NO_MODEL, REQUEST_FAILED, NO_OUTPUT }

            /** 给用户看的简短原因（中文原文，界面层按词典本地化）；长错误压成单行并截断。 */
            val message: String
                get() = when (kind) {
                    Kind.NO_MODEL -> "没有可用的模型"
                    Kind.REQUEST_FAILED ->
                        detail.replace(Regex("\\s+"), " ").trim().take(MAX_FAILURE_DETAIL_CHARS).ifEmpty { "模型请求失败" }
                    Kind.NO_OUTPUT -> "模型没有返回可用的标题"
                }
        }
    }

    /** 失败原因里附带的原始错误信息最多展示这么多字，超出截断（完整错误仍打在 logcat）。 */
    private const val MAX_FAILURE_DETAIL_CHARS = 160

    /**
     * 起标题用哪种思考档位：
     * - 非推理模型不发思考字段；
     * - 已收录的思考协议来源且模型允许关闭思考 → 显式 OFF，避免推理模型把时间 / token 花在思考上；
     * - 未知网关（自定义 / 未收录品牌）→ null（不传思考字段，交给服务商默认）：
     *   `reasoning_effort: none` 这类关闭值不是每个网关都认，传过去可能直接 400，让服务商默认更稳妥。
     */
    private fun titleSummaryReasoning(model: Model): ThinkingLevel? {
        if (!model.reasoning) return null
        val caps = thinkingCapabilities(model) ?: return null
        if (!caps.canDisable || caps.mandatory) return null
        val source = resolveReasoningSource(model.brand, model.baseUrl)
        return if (source == ReasoningSource.CUSTOM) null else ThinkingLevel.OFF
    }

    /**
     * 用替补模型把对话总结成一个简短标题。
     * 成功返回 [TitleSummaryResult.Success]；没有可用模型 / 请求失败 / 输出里没有可用标题时返回 [TitleSummaryResult.Failure]，
     * 调用方保留原来的默认标题。
     */
    suspend fun summarizeTitle(
        settings: VaporSettings,
        userText: String,
        replyText: String,
        /** 成功拿到模型响应时回调（带 usage），供调用方把这笔轻量任务的 token 记入用量流水。 */
        onUsage: (suspend (AssistantMessage) -> Unit)? = null,
    ): TitleSummaryResult {
        val user = userText.trim().take(MAX_USER_CHARS)
        val reply = replyText.trim().take(MAX_REPLY_CHARS)
        if (user.isEmpty() && reply.isEmpty()) {
            return TitleSummaryResult.Failure(TitleSummaryResult.Failure.Kind.NO_OUTPUT)
        }
        val resolved = resolveLightModel(settings)
            ?: return TitleSummaryResult.Failure(TitleSummaryResult.Failure.Kind.NO_MODEL)
        val providerProfile = resolved.profile
        // 本地服务商（Ollama 等）可以不配 key：为空时只是不带 Authorization 头，不能因此直接放弃。
        val requestModel = buildModel(resolved)
        val input = buildString {
            appendLine("User:")
            appendLine(user)
            if (reply.isNotEmpty()) {
                appendLine("Assistant:")
                append(reply)
            }
        }
        val context = TranscriptContext(
            listOf(
                SystemMessage(content = SYSTEM_PROMPT),
                UserMessage.ofText(input),
            ),
        )
        var raw = ""
        var errorDetail = ""
        try {
            // 轻量任务同样走统一的瞬时错误重试（限流 / 超时 / 5xx），避免一次抖动就丢掉标题。
            RetryingStreamFn(provider, settings.toRetryPolicy()).stream(
                requestModel,
                context,
                StreamOptions(
                    apiKey = providerProfile.apiKey,
                    maxTokens = MAX_OUTPUT_TOKENS,
                    // 起标题不需要思考：能确认支持关闭的模型才显式关掉（见 titleSummaryReasoning）。
                    reasoning = titleSummaryReasoning(requestModel),
                ),
            ).collect { event ->
                when (event) {
                    is AssistantMessageEvent.Done -> {
                        if (event.message.stopReason == StopReason.ERROR) {
                            errorDetail = event.message.errorMessage.orEmpty()
                        } else {
                            raw = event.message.textContent
                            onUsage?.invoke(event.message)
                        }
                    }
                    is AssistantMessageEvent.Error -> {
                        errorDetail = event.error.errorMessage.orEmpty()
                        Log.w(TAG, "title model error: ${event.reason} $errorDetail")
                    }
                    else -> Unit
                }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(TAG, "title request failed: ${error.message}")
            return TitleSummaryResult.Failure(TitleSummaryResult.Failure.Kind.REQUEST_FAILED, error.message.orEmpty())
        }
        val result = sanitizeTitle(raw)
        if (result == null) {
            Log.w(TAG, "title model produced no usable output (len=${raw.length})${if (errorDetail.isBlank()) "" else " err=$errorDetail"}")
            return if (errorDetail.isNotBlank()) {
                TitleSummaryResult.Failure(TitleSummaryResult.Failure.Kind.REQUEST_FAILED, errorDetail)
            } else {
                TitleSummaryResult.Failure(TitleSummaryResult.Failure.Kind.NO_OUTPUT)
            }
        }
        return TitleSummaryResult.Success(title = result)
    }

    private const val FOLLOW_UP_SYSTEM_PROMPT =
        "You predict what the user might want to ask next. Based on the conversation below, write exactly 3 short follow-up questions " +
            "the user could naturally ask next, from the user's point of view, in the same language as the conversation. " +
            "Each must be specific to what was just discussed and worth exploring next (not generic filler). " +
            "Output only the 3 questions, one per line: no numbering, no bullet points, no quotes, no explanations, no emoji."

    /**
     * 「推测三个问题」：由本轮对话请求所用的模型（设置里当前选中的服务商 / 模型）自己根据最近的对话推测
     * 3 个用户可能想继续追问的问题，不走替补模型。
     * 返回清洗后的 1–3 个问题；当前没有可用模型 / 请求失败 / 输出里没有可用问题时返回空列表（静默失败，不打断对话）。
     */
    suspend fun suggestFollowUpQuestions(
        settings: VaporSettings,
        conversationContext: String,
        /** 拿到模型响应时回调（带 usage），供调用方把这笔推测的 token 记入用量流水。 */
        onUsage: (suspend (AssistantMessage) -> Unit)? = null,
    ): List<String> {
        val contextText = conversationContext.trim().takeLast(MAX_FOLLOW_UP_CONTEXT_CHARS)
        if (contextText.isEmpty()) return emptyList()
        // 与对话请求用同一个模型：当前选中的服务商 + 模型（不走替补模型）。
        val resolved = resolveFollowUpModel(settings) ?: return emptyList()
        val providerProfile = resolved.profile
        val requestModel = buildModel(resolved)
        val transcript = TranscriptContext(
            listOf(
                SystemMessage(content = FOLLOW_UP_SYSTEM_PROMPT),
                UserMessage.ofText(contextText),
            ),
        )
        var raw = ""
        try {
            RetryingStreamFn(provider, settings.toRetryPolicy()).stream(
                requestModel,
                transcript,
                StreamOptions(
                    apiKey = providerProfile.apiKey,
                    maxTokens = MAX_OUTPUT_TOKENS,
                    // 推测追问不需要思考：与起标题同样只在能确认关闭时显式关掉。
                    reasoning = titleSummaryReasoning(requestModel),
                ),
            ).collect { event ->
                when (event) {
                    is AssistantMessageEvent.Done -> {
                        if (event.message.stopReason != StopReason.ERROR) {
                            raw = event.message.textContent
                            onUsage?.invoke(event.message)
                        }
                    }
                    is AssistantMessageEvent.Error -> Log.w(TAG, "follow-up model error: ${event.reason}")
                    else -> Unit
                }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(TAG, "follow-up request failed: ${error.message}")
            return emptyList()
        }
        return sanitizeFollowUpQuestions(raw)
    }

    /** 「推测三个问题」专用的模型：固定为当前对话请求的模型（设置里选中的服务商 / 模型），不读替补模型配置。 */
    internal fun resolveFollowUpModel(settings: VaporSettings): ResolvedModel? {
        val profile = settings.activeProvider ?: return null
        val model = settings.activeModel ?: return null
        return ResolvedModel(profile, model)
    }

    /**
     * 清洗模型输出为追问列表：去掉思考块，逐行去掉序号 / 列表符号 / 「问题1：」前缀 / 引号书名号，
     * 跳过引导语（以冒号结尾）与空行，去重后最多取 [FOLLOW_UP_COUNT] 条。纯函数，便于单测。
     */
    fun sanitizeFollowUpQuestions(raw: String): List<String> {
        val visible = stripThinking(raw)
        val questions = ArrayList<String>(FOLLOW_UP_COUNT)
        for (rawLine in visible.lineSequence()) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            line = QUESTION_BULLET_PREFIX.replace(line, "").trim()
            line = QUESTION_LABEL_PREFIX.replace(line, "").trim()
            line = line.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '`', '*', '#', ' ')
            if (line.isEmpty()) continue
            // 模型先来一句「以下是三个追问：」之类的引导语：不是问题，跳过。
            if (line.endsWith("：") || line.endsWith(":")) continue
            if (line.startsWith("{") || line.startsWith("[")) continue
            if (line.length > MAX_FOLLOW_UP_QUESTION_CHARS) {
                line = line.take(MAX_FOLLOW_UP_QUESTION_CHARS).trimEnd('，', ',', '；', ';', '、', ' ')
            }
            if (line.isEmpty() || line in questions) continue
            questions += line
            if (questions.size == FOLLOW_UP_COUNT) break
        }
        return questions
    }

    /** 行首序号 / 列表符号：`-` `*` `•` `1.` `1、` `1)` `(1)` `①` 等。 */
    private val QUESTION_BULLET_PREFIX = Regex("^(?:[-*•·–—]|\\d+\\s*[.、)）:：]|[（(]\\s*\\d+\\s*[)）]|[①-⑨])\\s*")

    /** 「问题1：」「追问 2：」「Q1:」「Question 1.」这类标签前缀。 */
    private val QUESTION_LABEL_PREFIX = Regex(
        "^(?:问题\\s*\\d*|追问\\s*\\d*|Q\\s*\\d*|Question\\s*\\d*)\\s*[:：.、]\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** 清洗模型输出：取第一行可用文字作为标题，去掉思考块、「标题：」前缀、引号、序号、书名号与句尾标点，并限制长度；不可用时返回 null。 */
    fun sanitizeTitle(raw: String): String? {
        // 有些服务商用 <think>…</think> 把思考过程直接塞在正文里，先去掉；只剩思考没有正文时返回 null。
        val visible = stripThinking(raw)
        for (rawLine in visible.lineSequence()) {
            var title = rawLine.trim().trimStart('-', '•', '·', '*', '#').trim()
            if (title.isEmpty()) continue
            for (prefix in TITLE_PREFIXES) {
                if (title.startsWith(prefix, ignoreCase = true)) {
                    title = title.removePrefix(prefix).trim()
                    break
                }
            }
            title = title.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '《', '》', '`', '*', '#', ' ')
            title = title.trimEnd('。', '.', '，', ',', '；', ';', '！', '!', '？', '?', '、', ' ')
            title = title.replace(Regex("^\\d+[.、)）]\\s*"), "").trim()
            if (title.isEmpty()) continue
            // 模型先来一句「好的，以下是标题：」之类的引导语：这一行不是标题，继续看下一行。
            if (title.endsWith("：") || title.endsWith(":")) continue
            if (title.startsWith("{") || title.startsWith("[")) return null
            if (title.length > MAX_TITLE_LENGTH) {
                title = title.take(MAX_TITLE_LENGTH).trimEnd('。', '.', '，', ',', '；', ';', '、', ' ')
            }
            return title.ifEmpty { null }
        }
        return null
    }

    private val TITLE_PREFIXES = listOf("对话标题：", "对话标题:", "标题：", "标题:", "title:", "Title:", "TITLE:")

    private val THINK_BLOCK = Regex("(?is)<think(?:ing)?>.*?</think(?:ing)?>")
    private val THINK_OPEN = Regex("(?i)<think(?:ing)?>")
    private val THINK_CLOSE = Regex("(?i)</think(?:ing)?>")

    /** 去掉正文里的 <think>…</think> 思考块；未闭合的开标签视为其后全是思考内容；只剩闭合标签时取最后一个闭合标签之后。 */
    internal fun stripThinking(raw: String): String {
        var text = THINK_BLOCK.replace(raw, "\n")
        THINK_OPEN.find(text)?.let { match -> text = text.substring(0, match.range.first) }
        THINK_CLOSE.findAll(text).lastOrNull()?.let { match -> text = text.substring(match.range.last + 1) }
        return text
    }
}