// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

/**
 * 按「模型所在服务商 / 模型原厂」给出定价查询指引：
 * - 官方直连（OpenAI / DeepSeek / 智谱 …）→ 该厂商的官方定价页；
 * - 聚合或托管平台（OpenRouter / 硅基流动 …）→ 该平台自己的价格页（OpenRouter 定位到具体模型页）；
 * - 未识别的中转站 → 没有官方定价页，只能按该站标价，并用模型原厂官方页核对。
 *
 * 这些链接只是给模型联网查价的第一跳（vapor_get_prices 输出），价格仍以页面实时内容为准。
 */
object ProviderPricing {

    enum class Relation { VENDOR, PLATFORM, UNKNOWN }

    /** 某个服务商 + 某个模型的查价指引。 */
    data class Guide(
        val providerBrand: String?,
        val relation: Relation,
        /** 服务商自身（官方直连厂商或聚合平台）的定价页；中转站 / 未识别时为 null。 */
        val providerPricingUrl: String?,
        /** 模型 id 推断出的原厂品牌 key（如 gpt-* → OPENAI）。 */
        val modelVendor: String?,
        /** 模型原厂的官方定价页，用于核对或服务商没有页面时。 */
        val modelVendorUrl: String?,
    )

    /** 官方直连的模型原厂。 */
    private val vendorKeys: Set<String> = setOf(
        "OPENAI", "OPENAI_RESPONSES", "OPENAI_RESPONSES_GENERIC", "OPENAI_CODEX",
        "ANTHROPIC", "ANTHROPIC_GENERIC",
        "GOOGLE", "GEMINI_GENERIC",
        "XAI", "MISTRAL", "DEEPSEEK", "ALIYUN", "ALIYUN_INTL", "ZHIPU", "ZAI",
        "MOONSHOT", "MOONSHOT_GLOBAL", "DOUBAO", "MINIMAX",
        "COHERE", "PERPLEXITY", "STEPFUN", "STEPFUN_GLOBAL", "HUNYUAN", "YI", "SENSENOVA", "LONGCAT",
    )

    /** 聚合 / 托管平台（卖别家模型，按自己的价目表计费）。 */
    private val platformKeys: Set<String> = setOf(
        "OPENROUTER", "SILICONFLOW", "SILICONFLOW_GLOBAL", "NOVITA", "PPINFRA", "OPENCODE", "OPENCODE_GO",
        "NVIDIA", "IFLOW", "INFINIAI", "MODELSCOPE", "QINIU", "HUAWEI_MAAS", "TENCENT_TOKENHUB", "GITEE_AI",
        "GROQ", "CEREBRAS", "TOGETHER", "FIREWORKS", "DEEPINFRA", "SAMBANOVA", "HYPERBOLIC", "NEBIUS",
        "HUGGINGFACE", "GITHUB_MODELS", "CHUTES", "BASETEN", "CRUSOE", "DIGITALOCEAN", "SCALEWAY",
        "OVHCLOUD", "UPSTAGE", "ARCEE", "FRIENDLI", "INCEPTION", "PHALA", "VULTR", "GMICLOUD",
        "PRIME_INFERENCE", "COREWEAVE", "MODAL", "OLLAMA_CLOUD", "AZURE_OPENAI",
        "302AI", "AIHUBMIX", "VERCEL", "REQUESTY", "AIMLAPI", "POE", "KILO", "NANOGPT", "ZENMUX",
        "LLMGATEWAY", "EDENAI", "HELICONE", "FASTROUTER", "CORTECS", "OFOX", "JIEKOU", "ORCAROUTER",
        "ABACUS", "DMXAPI", "CLOUDFLARE_AI_GATEWAY", "ONE_API",
    )

    /** 官方定价页（已核对过的 2026-12 页面地址）。 */
    private val pricingPages: Map<String, String> = mapOf(
        "OPENAI" to "https://platform.openai.com/docs/pricing",
        "OPENAI_RESPONSES" to "https://platform.openai.com/docs/pricing",
        "OPENAI_RESPONSES_GENERIC" to "https://platform.openai.com/docs/pricing",
        "OPENAI_CODEX" to "https://platform.openai.com/docs/pricing",
        "ANTHROPIC" to "https://docs.anthropic.com/en/docs/about-claude/pricing",
        "ANTHROPIC_GENERIC" to "https://docs.anthropic.com/en/docs/about-claude/pricing",
        "GOOGLE" to "https://ai.google.dev/gemini-api/docs/pricing",
        "GEMINI_GENERIC" to "https://ai.google.dev/gemini-api/docs/pricing",
        "XAI" to "https://docs.x.ai/docs/models",
        "MISTRAL" to "https://mistral.ai/pricing",
        "DEEPSEEK" to "https://api-docs.deepseek.com/zh-cn/quick_start/pricing",
        "ALIYUN" to "https://help.aliyun.com/zh/model-studio/model-pricing",
        "ZHIPU" to "https://docs.bigmodel.cn/cn/guide/start/pricing",
        "MOONSHOT" to "https://platform.kimi.com/docs/pricing/chat",
        "DOUBAO" to "https://docs.volcengine.com/docs/ark/model-pricing",
        "MINIMAX" to "https://platform.minimaxi.com/docs/guides/pricing-paygo",
        "OPENROUTER" to "https://openrouter.ai/models",
        "SILICONFLOW" to "https://www.siliconflow.cn/pricing",
        "NOVITA" to "https://novita.ai/pricing",
    )

    private fun normalizeKey(key: String?): String? = when (key) {
        null, "" -> null
        "ANTHROPIC_GENERIC" -> "ANTHROPIC"
        "GEMINI_GENERIC" -> "GOOGLE"
        "OPENAI_RESPONSES", "OPENAI_RESPONSES_GENERIC", "OPENAI_CODEX" -> "OPENAI"
        else -> key
    }

    fun relationOf(key: String?): Relation = when {
        key == null -> Relation.UNKNOWN
        key in vendorKeys -> Relation.VENDOR
        key in platformKeys -> Relation.PLATFORM
        else -> Relation.UNKNOWN
    }

    /** 各原厂的官方 API 域名片段；用于避免「Claude 镜像站」这类第三方中转被当成官方直连。 */
    private val officialHosts: Map<String, List<String>> = mapOf(
        "OPENAI" to listOf("openai.com", "chatgpt.com"),
        "OPENAI_RESPONSES" to listOf("openai.com", "chatgpt.com"),
        "OPENAI_RESPONSES_GENERIC" to listOf("openai.com", "chatgpt.com"),
        "OPENAI_CODEX" to listOf("openai.com", "chatgpt.com"),
        "ANTHROPIC" to listOf("anthropic.com", "claude.ai"),
        "ANTHROPIC_GENERIC" to listOf("anthropic.com", "claude.ai"),
        "GOOGLE" to listOf("googleapis.com", "google.com"),
        "GEMINI_GENERIC" to listOf("googleapis.com", "google.com"),
        "XAI" to listOf("x.ai"),
        "MISTRAL" to listOf("mistral.ai"),
        "DEEPSEEK" to listOf("deepseek.com"),
        "ALIYUN" to listOf("aliyuncs.com", "aliyun.com", "dashscope"),
        "ZHIPU" to listOf("bigmodel.cn", "zhipuai.cn"),
        "MOONSHOT" to listOf("moonshot.cn", "kimi.com", "kimi.ai"),
        "DOUBAO" to listOf("volces.com", "volcengine.com"),
        "MINIMAX" to listOf("minimaxi.com", "minimax.chat", "minimax.io"),
        "COHERE" to listOf("cohere.ai", "cohere.com"),
        "PERPLEXITY" to listOf("perplexity.ai"),
        "STEPFUN" to listOf("stepfun.com"),
        "STEPFUN_GLOBAL" to listOf("stepfun.ai"),
        "HUNYUAN" to listOf("tencent.com", "tencentcloud.com"),
        "YI" to listOf("lingyiwanwu.com"),
        "SENSENOVA" to listOf("sensenova.cn"),
        "LONGCAT" to listOf("longcat.chat"),
        "ZAI" to listOf("z.ai"),
        "MOONSHOT_GLOBAL" to listOf("moonshot.ai", "kimi.ai", "kimi.com"),
        "ALIYUN_INTL" to listOf("aliyuncs.com", "aliyun.com", "dashscope"),
    )

    private fun hostOf(baseUrl: String?): String =
        Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#]+)").find(baseUrl.orEmpty())
            ?.groupValues?.getOrNull(1)?.substringBefore(':')?.lowercase().orEmpty()

    private fun hostMatchesVendor(key: String, host: String): Boolean {
        if (host.isEmpty()) return true
        val domains = officialHosts[key] ?: return true
        return domains.any { host == it || host.endsWith(".$it") || host.contains(it) }
    }

    /** 只需服务商本身的 brand / 名称 / baseUrl 就能判断是不是官方直连。 */
    fun relationOf(provider: ProviderProfile): Relation {
        val key = ProviderBrand.resolveKey(provider.brand, provider.name, provider.baseUrl) ?: return Relation.UNKNOWN
        val base = relationOf(key)
        if (base != Relation.VENDOR) return base
        val explicit = !provider.brand.isNullOrBlank() && ProviderBrand.resolveKey(brand = provider.brand) != null
        if (explicit) return Relation.VENDOR
        return if (hostMatchesVendor(key, hostOf(provider.baseUrl))) Relation.VENDOR else Relation.UNKNOWN
    }

    fun relationLabel(relation: Relation): String = when (relation) {
        Relation.VENDOR -> "官方直连（原厂）"
        Relation.PLATFORM -> "聚合 / 托管平台"
        Relation.UNKNOWN -> "第三方中转 / 未识别服务商"
    }

    /** 模型 id 对应的原厂品牌 key（忽略服务商）。 */
    fun modelVendorOf(modelId: String?): String? {
        val id = modelId?.trim()?.lowercase().orEmpty()
        if (id.isEmpty()) return null
        val key = ProviderBrand.resolveKey(providerName = null, baseUrl = null, modelId = id) ?: return null
        return key.takeIf { it in vendorKeys }
    }

    /** 给出某个服务商下某个模型的查价指引。 */
    fun guide(provider: ProviderProfile, modelId: String?): Guide {
        // 只用服务商自身的 brand / 名称 / baseUrl 判定，不用模型名（避免把卖 Claude 的中转站当成 Anthropic 官方）。
        val brandKey = ProviderBrand.resolveKey(provider.brand, provider.name, provider.baseUrl)
        val relation = relationOf(provider)
        val model = modelId?.trim().orEmpty()
        val providerUrl = when {
            brandKey == null -> null
            relation == Relation.UNKNOWN -> null
            brandKey == "OPENROUTER" && model.isNotEmpty() && '/' in model ->
                "https://openrouter.ai/${model.substringBefore(':').trim('/')}"
            else -> pricingPages[brandKey]
        }
        val vendorKey = if (relation == Relation.VENDOR) brandKey else modelVendorOf(model)
        return Guide(
            providerBrand = brandKey,
            relation = relation,
            providerPricingUrl = providerUrl,
            modelVendor = vendorKey,
            modelVendorUrl = vendorKey?.let { pricingPages[normalizeKey(it)] ?: pricingPages[it] },
        )
    }

    /** 供工具输出用的一行「查价来源」说明。 */
    fun describe(provider: ProviderProfile, modelId: String?): String {
        val guide = guide(provider, modelId)
        val brandName = guide.providerBrand?.let { ProviderBrand.presetName(it) ?: it } ?: "未识别"
        return buildString {
            append("品牌：$brandName · 类型：${relationLabel(guide.relation)}")
            when {
                guide.providerPricingUrl != null -> append(" · 定价页：${guide.providerPricingUrl}")
                guide.modelVendorUrl != null -> append(" · 无该站定价页，参考原厂定价页：${guide.modelVendorUrl}")
                else -> append(" · 无已知定价页，需联网搜索「服务商名 + 模型 id + 价格」")
            }
        }
    }
}