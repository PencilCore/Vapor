// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import com.pencilcore.vapor.provider.ProviderApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * 服务商品牌预设与品牌图标。
 *
 * 预设列表按 models.dev（https://github.com/anomalyco/models.dev，MIT）的开放服务商目录
 * 整理，并逐一按各服务商官方文档核对，只收录 OpenAI 兼容（/chat/completions）接口。
 * 品牌图标素材取自 models.dev 的 `logos/<id>.svg` 与 Simple Icons（CC0-1.0，
 * alipay / baidu / bytedance / claude / docker / github / googlegemini / ollama / qwen / vllm），
 * 已随项目放在 `assets/model_logos/`。图标加载与 SVG 渲染为 Vapor 独立实现。
 * 版权与许可声明见仓库根目录 THIRD_PARTY_NOTICES.md。
 */
object ProviderBrand {

    data class Preset(
        val key: String,
        val name: String,
        val baseUrl: String,
        val group: String,
        val note: String = "",
        /** 搜索别名（空格分隔），只参与预设搜索，不参与图标 / 协议匹配。 */
        val aliases: String = "",
        /** 该预设默认使用的协议（ProviderApi.ANTHROPIC / GEMINI / OPENAI）；自定义提供商可另行选择。 */
        val api: String = ProviderApi.OPENAI,
    )

    private const val GROUP_GLOBAL = "海外服务商"
    private const val GROUP_CHINA = "国内服务商"
    private const val GROUP_GATEWAY = "聚合与网关"
    private const val GROUP_LOCAL = "本地部署"
    private const val GROUP_VARIANT = "协议与通用变体"

    /** 116 个服务商预设 + 自定义入口。空 baseUrl 表示该预设需要用户手动填写服务地址。 */
    val presets: List<Preset> = listOf(
        // 海外服务商
        Preset("OPENAI", "OpenAI", "https://api.openai.com/v1", GROUP_GLOBAL, aliases = "gpt chatgpt 官方"),
        Preset("XAI", "xAI · Grok", "https://api.x.ai/v1", GROUP_GLOBAL, aliases = "grok 马斯克"),
        Preset(
            key = "ANTHROPIC",
            name = "Anthropic · Claude",
            baseUrl = "https://api.anthropic.com/v1",
            group = GROUP_GLOBAL,
            aliases = "claude 官方",
            api = ProviderApi.ANTHROPIC,
        ),
        Preset(
            key = "ANTHROPIC_GENERIC",
            name = "Anthropic（通用）",
            baseUrl = "https://api.anthropic.com/v1",
            group = GROUP_GLOBAL,
            aliases = "claude 中转",
            api = ProviderApi.ANTHROPIC,
        ),
        Preset(
            key = "GOOGLE",
            name = "Google Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            group = GROUP_GLOBAL,
            aliases = "gemini 谷歌 ai studio",
            api = ProviderApi.GEMINI,
        ),
        Preset(
            key = "GEMINI_GENERIC",
            name = "Gemini（通用）",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            group = GROUP_GLOBAL,
            aliases = "gemini 中转",
            api = ProviderApi.GEMINI,
        ),
        Preset("MISTRAL", "Mistral AI", "https://api.mistral.ai/v1", GROUP_GLOBAL, aliases = "mixtral codestral"),
        Preset(
            key = "NVIDIA",
            name = "NVIDIA NIM",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            group = GROUP_GLOBAL,
            aliases = "英伟达 nemotron",
        ),
        Preset("NOVITA", "Novita AI", "https://api.novita.ai/v3/openai", GROUP_GLOBAL),
        Preset("NOUS_PORTAL", "Nous Portal", "", GROUP_GLOBAL, "需填写服务商 Base URL", aliases = "nous research"),
        Preset("GROQ", "Groq", "https://api.groq.com/openai/v1", GROUP_GLOBAL, aliases = "推理 芯片"),
        Preset("CEREBRAS", "Cerebras", "https://api.cerebras.ai/v1", GROUP_GLOBAL),
        Preset("TOGETHER", "Together AI", "https://api.together.xyz/v1", GROUP_GLOBAL, aliases = "together"),
        Preset(
            key = "FIREWORKS",
            name = "Fireworks AI",
            baseUrl = "https://api.fireworks.ai/inference/v1",
            group = GROUP_GLOBAL,
            aliases = "fireworks",
        ),
        Preset("DEEPINFRA", "DeepInfra", "https://api.deepinfra.com/v1/openai", GROUP_GLOBAL),
        Preset("SAMBANOVA", "SambaNova", "https://api.sambanova.ai/v1", GROUP_GLOBAL),
        Preset("HYPERBOLIC", "Hyperbolic", "https://api.hyperbolic.ai/inference/v1", GROUP_GLOBAL),
        Preset(
            key = "NEBIUS",
            name = "Nebius Token Factory",
            baseUrl = "https://api.tokenfactory.nebius.com/v1",
            group = GROUP_GLOBAL,
            aliases = "nebius",
        ),
        Preset(
            key = "COHERE",
            name = "Cohere",
            baseUrl = "https://api.cohere.ai/compatibility/v1",
            group = GROUP_GLOBAL,
            aliases = "command rerank",
        ),
        Preset("PERPLEXITY", "Perplexity", "https://api.perplexity.ai", GROUP_GLOBAL, aliases = "sonar pplx"),
        Preset("HUGGINGFACE", "Hugging Face", "https://router.huggingface.co/v1", GROUP_GLOBAL, aliases = "hf 抱抱脸"),
        Preset(
            key = "GITHUB_MODELS",
            name = "GitHub Models",
            baseUrl = "https://models.github.ai/inference",
            group = GROUP_GLOBAL,
            aliases = "github 模型",
        ),
        Preset("CHUTES", "Chutes", "https://llm.chutes.ai/v1", GROUP_GLOBAL),
        Preset("BASETEN", "Baseten", "https://inference.baseten.co/v1", GROUP_GLOBAL),
        Preset("CRUSOE", "Crusoe", "https://api.inference.crusoecloud.com/v1", GROUP_GLOBAL),
        Preset(
            key = "DIGITALOCEAN",
            name = "DigitalOcean",
            baseUrl = "https://inference.do-ai.run/v1",
            group = GROUP_GLOBAL,
            aliases = "do gradient",
        ),
        Preset("SCALEWAY", "Scaleway", "https://api.scaleway.ai/v1", GROUP_GLOBAL),
        Preset(
            key = "OVHCLOUD",
            name = "OVHcloud AI Endpoints",
            baseUrl = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1",
            group = GROUP_GLOBAL,
            aliases = "ovh",
        ),
        Preset("UPSTAGE", "Upstage", "https://api.upstage.ai/v1/solar", GROUP_GLOBAL, aliases = "solar"),
        Preset("ARCEE", "Arcee AI", "https://api.arcee.ai/api/v1", GROUP_GLOBAL, aliases = "arcee"),
        Preset(
            key = "FRIENDLI",
            name = "FriendliAI",
            baseUrl = "https://api.friendli.ai/serverless/v1",
            group = GROUP_GLOBAL,
            aliases = "friendli",
        ),
        Preset("INCEPTION", "Inception", "https://api.inceptionlabs.ai/v1", GROUP_GLOBAL, aliases = "mercury"),
        Preset("PHALA", "Phala", "https://inference.phala.com/v1", GROUP_GLOBAL, aliases = "phala network"),
        Preset("VULTR", "Vultr", "https://api.vultrinference.com/v1", GROUP_GLOBAL),
        Preset("GMICLOUD", "GMI Cloud", "https://api.gmi-serving.com/v1", GROUP_GLOBAL, aliases = "gmi"),
        Preset(
            key = "PRIME_INFERENCE",
            name = "Prime Inference",
            baseUrl = "https://api.pinference.ai/api/v1",
            group = GROUP_GLOBAL,
            aliases = "prime intellect",
        ),
        Preset(
            key = "COREWEAVE",
            name = "CoreWeave",
            baseUrl = "https://api.inference.wandb.ai/v1",
            group = GROUP_GLOBAL,
            aliases = "wandb weights biases",
        ),
        Preset("MODAL", "Modal", "https://inference.us-west.modal.direct/v1", GROUP_GLOBAL),
        Preset("OLLAMA_CLOUD", "Ollama Cloud", "https://ollama.com/v1", GROUP_GLOBAL, aliases = "云端 ollama"),
        Preset(
            key = "AZURE_OPENAI",
            name = "Azure OpenAI",
            baseUrl = "",
            group = GROUP_GLOBAL,
            note = "需填写资源地址：https://<资源名>.openai.azure.com/openai/v1",
            aliases = "微软 azure",
        ),
        // 国内服务商
        Preset("DEEPSEEK", "DeepSeek", "https://api.deepseek.com/v1", GROUP_CHINA, aliases = "深度求索 官方"),
        Preset(
            key = "ALIYUN",
            name = "阿里云百炼 · Qwen",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            group = GROUP_CHINA,
            aliases = "通义 千问 通义千问 qwen dashscope 官方",
        ),
        Preset(
            key = "ZHIPU",
            name = "智谱 GLM",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            group = GROUP_CHINA,
            aliases = "glm 智谱清言 bigmodel 官方",
        ),
        Preset("MOONSHOT", "月之暗面 · Kimi", "https://api.moonshot.cn/v1", GROUP_CHINA, aliases = "kimi moonshot 官方"),
        Preset(
            key = "DOUBAO",
            name = "豆包 · 火山方舟",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            group = GROUP_CHINA,
            aliases = "豆包 火山引擎 方舟 字节 bytedance doubao ark",
        ),
        Preset("BAIDU", "百度千帆", "https://qianfan.baidubce.com/v2", GROUP_CHINA, aliases = "文心 ernie 千帆"),
        Preset(
            key = "XUNFEI",
            name = "讯飞星火",
            baseUrl = "https://spark-api-open.xf-yun.com/v1",
            group = GROUP_CHINA,
            aliases = "星火 spark iflytek 科大讯飞",
        ),
        Preset("BAICHUAN", "百川智能", "https://api.baichuan-ai.com/v1", GROUP_CHINA, aliases = "baichuan"),
        Preset("MINIMAX", "MiniMax", "https://api.minimax.chat/v1", GROUP_CHINA, aliases = "海螺 abab"),
        Preset("MIMO", "小米 MiMo", "https://api.xiaomimimo.com/v1", GROUP_CHINA, aliases = "xiaomi 小米"),
        Preset(
            key = "SILICONFLOW",
            name = "硅基流动 SiliconFlow",
            baseUrl = "https://api.siliconflow.cn/v1",
            group = GROUP_CHINA,
            aliases = "siliconcloud 硅基",
        ),
        Preset("IFLOW", "心流 iFlow", "https://apis.iflow.cn/v1", GROUP_CHINA, aliases = "iflow 心流"),
        Preset(
            key = "INFINIAI",
            name = "无问芯穹 InfiniAI",
            baseUrl = "https://cloud.infini-ai.com/maas/v1",
            group = GROUP_CHINA,
            aliases = "无问芯穹 无问",
        ),
        Preset("PPINFRA", "PPIO 派欧云", "https://api.ppinfra.com/v3/openai", GROUP_CHINA, aliases = "派欧 ppio"),
        Preset("ALIPAY_BAILING", "蚂蚁百宝箱 · 百灵", "", GROUP_CHINA, "需填写服务商 Base URL", aliases = "蚂蚁 百灵 百宝箱 alipay"),
        Preset("STEPFUN", "阶跃星辰 StepFun", "https://api.stepfun.com/v1", GROUP_CHINA, aliases = "阶跃 step stepfun"),
        Preset("STEPFUN_GLOBAL", "阶跃星辰（国际）", "https://api.stepfun.ai/v1", GROUP_CHINA, aliases = "阶跃 stepfun 国际"),
        Preset(
            key = "HUNYUAN",
            name = "腾讯混元",
            baseUrl = "https://api.hunyuan.cloud.tencent.com/v1",
            group = GROUP_CHINA,
            aliases = "腾讯 混元 hunyuan tencent",
        ),
        Preset(
            key = "TENCENT_TOKENHUB",
            name = "腾讯云 TokenHub",
            baseUrl = "https://tokenhub.tencentmaas.com/v1",
            group = GROUP_CHINA,
            aliases = "腾讯 tokenhub tencentmaas",
        ),
        Preset(
            key = "YI",
            name = "零一万物 Yi",
            baseUrl = "https://api.lingyiwanwu.com/v1",
            group = GROUP_CHINA,
            aliases = "零一 01.ai 01ai lingyiwanwu yi-lightning",
        ),
        Preset(
            key = "SENSENOVA",
            name = "商汤日日新 SenseNova",
            baseUrl = "https://token.sensenova.cn/v1",
            group = GROUP_CHINA,
            aliases = "商汤 sensenova 日日新",
        ),
        Preset(
            key = "MODELSCOPE",
            name = "魔搭 ModelScope",
            baseUrl = "https://api-inference.modelscope.cn/v1",
            group = GROUP_CHINA,
            aliases = "魔搭 modelscope 社区",
        ),
        Preset("QINIU", "七牛云 AI", "https://api.qnaigc.com/v1", GROUP_CHINA, aliases = "七牛 qiniu"),
        Preset(
            key = "HUAWEI_MAAS",
            name = "华为云 MaaS",
            baseUrl = "https://api.modelarts-maas.com/openai/v1",
            group = GROUP_CHINA,
            aliases = "华为 modelarts huawei",
        ),
        Preset("ZAI", "智谱 Z.AI（国际）", "https://api.z.ai/api/paas/v4", GROUP_CHINA, aliases = "z.ai zai 智谱 国际"),
        Preset(
            key = "MOONSHOT_GLOBAL",
            name = "月之暗面 Kimi（国际）",
            baseUrl = "https://api.moonshot.ai/v1",
            group = GROUP_CHINA,
            aliases = "kimi moonshot 国际",
        ),
        Preset(
            key = "ALIYUN_INTL",
            name = "阿里云百炼（国际）",
            baseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
            group = GROUP_CHINA,
            aliases = "dashscope 通义 千问 qwen 国际",
        ),
        Preset(
            key = "SILICONFLOW_GLOBAL",
            name = "硅基流动（国际）",
            baseUrl = "https://api.siliconflow.com/v1",
            group = GROUP_CHINA,
            aliases = "siliconflow 硅基流动 国际",
        ),
        Preset("LONGCAT", "美团 LongCat", "https://api.longcat.chat/openai", GROUP_CHINA, aliases = "美团 longcat 龙猫"),
        Preset("GITEE_AI", "模力方舟 Gitee AI", "https://ai.gitee.com/v1", GROUP_CHINA, aliases = "gitee 模力方舟 moark"),
        // 聚合与网关
        Preset("OPENROUTER", "OpenRouter", "https://openrouter.ai/api/v1", GROUP_GATEWAY, aliases = "聚合 路由"),
        Preset(
            key = "OPENCODE",
            name = "OpenCode Zen",
            baseUrl = "https://opencode.ai/inference/openai/v1",
            group = GROUP_GATEWAY,
            aliases = "opencode zen",
        ),
        Preset(
            key = "OPENCODE_GO",
            name = "OpenCode Go",
            baseUrl = "https://opencode.ai/inference/go/openai/v1",
            group = GROUP_GATEWAY,
            aliases = "opencode go",
        ),
        Preset("FOUR_ROUTER", "4Router", "", GROUP_GATEWAY, "需填写服务商 Base URL"),
        Preset(
            key = "OPENAI_GENERIC",
            name = "OpenAI（通用网关）",
            baseUrl = "https://api.openai.com/v1",
            group = GROUP_GATEWAY,
            aliases = "中转 通用 代理",
        ),
        Preset("302AI", "302.AI", "https://api.302.ai/v1", GROUP_GATEWAY, aliases = "302"),
        Preset("AIHUBMIX", "AIHubMix", "https://aihubmix.com/v1", GROUP_GATEWAY, aliases = "aihubmix 混合"),
        Preset(
            key = "VERCEL",
            name = "Vercel AI Gateway",
            baseUrl = "https://ai-gateway.vercel.sh/v1",
            group = GROUP_GATEWAY,
            aliases = "vercel gateway",
        ),
        Preset("REQUESTY", "Requesty", "https://router.requesty.ai/v1", GROUP_GATEWAY),
        Preset("AIMLAPI", "AI/ML API", "https://api.aimlapi.com/v1", GROUP_GATEWAY, aliases = "aiml"),
        Preset("POE", "Poe", "https://api.poe.com/v1", GROUP_GATEWAY, aliases = "quora poe"),
        Preset("KILO", "Kilo Gateway", "https://api.kilo.ai/api/gateway", GROUP_GATEWAY, aliases = "kilo code"),
        Preset("NANOGPT", "NanoGPT", "https://nano-gpt.com/api/v1", GROUP_GATEWAY, aliases = "nano"),
        Preset("ZENMUX", "ZenMux", "https://zenmux.ai/api/v1", GROUP_GATEWAY),
        Preset("LLMGATEWAY", "LLM Gateway", "https://api.llmgateway.io/v1", GROUP_GATEWAY),
        Preset("EDENAI", "Eden AI", "https://api.edenai.run/v3", GROUP_GATEWAY, aliases = "eden"),
        Preset("HELICONE", "Helicone Gateway", "https://ai-gateway.helicone.ai/v1", GROUP_GATEWAY),
        Preset("FASTROUTER", "FastRouter", "https://go.fastrouter.ai/api/v1", GROUP_GATEWAY),
        Preset("CORTECS", "Cortecs", "https://api.cortecs.ai/v1", GROUP_GATEWAY),
        Preset("OFOX", "Ofox AI", "https://api.ofox.ai/v1", GROUP_GATEWAY),
        Preset("JIEKOU", "Jiekou.AI", "https://api.jiekou.ai/openai", GROUP_GATEWAY, aliases = "接口"),
        Preset("ORCAROUTER", "OrcaRouter", "https://api.orcarouter.ai/v1", GROUP_GATEWAY, aliases = "orca"),
        Preset("ABACUS", "Abacus.AI", "https://routellm.abacus.ai/v1", GROUP_GATEWAY, aliases = "abacus"),
        Preset("DMXAPI", "DMXAPI", "https://www.dmxapi.cn/v1", GROUP_GATEWAY, aliases = "中转 国内"),
        Preset(
            key = "CLOUDFLARE_AI_GATEWAY",
            name = "Cloudflare AI Gateway",
            baseUrl = "",
            group = GROUP_GATEWAY,
            note = "需填写账户 ID 与网关 ID：https://gateway.ai.cloudflare.com/v1/{账户}/{网关}/compat",
            aliases = "cloudflare cf",
        ),
        Preset(
            key = "ONE_API",
            name = "One API / New API",
            baseUrl = "",
            group = GROUP_GATEWAY,
            note = "需填写自建网关地址，如 http://<主机>:3000/v1",
            aliases = "oneapi newapi 自建 中转",
        ),
        // 本地部署
        Preset("OLLAMA", "Ollama", "http://localhost:11434/v1", GROUP_LOCAL, aliases = "本地 11434"),
        Preset("LMSTUDIO", "LM Studio", "http://localhost:1234/v1", GROUP_LOCAL, aliases = "本地 lm studio 1234"),
        Preset("LLAMA_CPP", "llama.cpp", "http://localhost:8080/v1", GROUP_LOCAL, aliases = "本地 llama server 8080"),
        Preset("MNN", "MNN / vLLM", "http://localhost:8000/v1", GROUP_LOCAL, aliases = "本地 8000 mnn"),
        Preset("OPENAI_LOCAL", "OpenAI 本地服务", "http://localhost:8080/v1", GROUP_LOCAL, aliases = "本地 local"),
        Preset("VLLM", "vLLM", "http://localhost:8000/v1", GROUP_LOCAL, aliases = "本地 8000"),
        Preset("SGLANG", "SGLang", "http://localhost:30000/v1", GROUP_LOCAL, aliases = "本地 30000"),
        Preset("LOCALAI", "LocalAI", "http://localhost:8080/v1", GROUP_LOCAL, aliases = "本地 8080"),
        Preset("JAN", "Jan", "http://localhost:1337/v1", GROUP_LOCAL, aliases = "本地 1337"),
        Preset("GPT4ALL", "GPT4All", "http://localhost:4891/v1", GROUP_LOCAL, aliases = "本地 4891"),
        Preset("KOBOLDCPP", "KoboldCpp", "http://localhost:5001/v1", GROUP_LOCAL, aliases = "本地 5001 kobold"),
        Preset(
            key = "TEXTGEN",
            name = "Text Generation WebUI",
            baseUrl = "http://localhost:5000/v1",
            group = GROUP_LOCAL,
            aliases = "oobabooga 文本生成 5000",
        ),
        Preset("XINFERENCE", "Xinference", "http://localhost:9997/v1", GROUP_LOCAL, aliases = "本地 9997"),
        Preset("OPENWEBUI", "Open WebUI", "http://localhost:3000/api", GROUP_LOCAL, aliases = "本地 3000 openwebui"),
        Preset("LLAMA_SWAP", "llama-swap", "http://localhost:8080/v1", GROUP_LOCAL, aliases = "本地 8080 swap"),
        Preset(
            key = "DOCKER_MODEL_RUNNER",
            name = "Docker Model Runner",
            baseUrl = "http://localhost:12434/engines/v1",
            group = GROUP_LOCAL,
            aliases = "docker 本地 12434",
        ),
        Preset("LITELLM", "LiteLLM", "http://localhost:4000/v1", GROUP_LOCAL, aliases = "本地 4000 proxy 代理"),
        // 协议与通用变体
        Preset(
            key = "OPENAI_RESPONSES",
            name = "OpenAI Responses",
            baseUrl = "https://api.openai.com/v1",
            group = GROUP_VARIANT,
            note = "Responses 协议预设，当前按 OpenAI 兼容调用",
            aliases = "responses 协议",
        ),
        Preset(
            key = "OPENAI_RESPONSES_GENERIC",
            name = "OpenAI Responses（通用）",
            baseUrl = "https://api.openai.com/v1",
            group = GROUP_VARIANT,
            note = "Responses 协议预设，当前按 OpenAI 兼容调用",
            aliases = "responses 协议 中转",
        ),
        Preset(
            key = "OPENAI_CODEX",
            name = "OpenAI Codex",
            baseUrl = "https://api.openai.com/v1",
            group = GROUP_VARIANT,
            note = "Codex 预设，当前按 OpenAI 兼容调用",
            aliases = "codex 编程",
        ),
    )

    /** 每个品牌 key 对应的图标资源文件名（位于 assets/model_logos/）。 */
    private val logoFiles: Map<String, String> = mapOf(
        "302AI" to "302AI-302ai.svg",
        "ABACUS" to "ABACUS-abacus.svg",
        "AIHUBMIX" to "AIHUBMIX-aihubmix.svg",
        "AIMLAPI" to "AIMLAPI-aimlapi.svg",
        "ALIPAY_BAILING" to "ALIPAY_BAILING-alipay.svg",
        "ALIYUN" to "ALIYUN-qwen.svg",
        "ALIYUN_INTL" to "ALIYUN_INTL-alibaba.svg",
        "ANTHROPIC" to "ANTHROPIC-claude.svg",
        "ANTHROPIC_GENERIC" to "ANTHROPIC_GENERIC-claude.svg",
        "ARCEE" to "ARCEE-arcee.svg",
        "AZURE_OPENAI" to "AZURE_OPENAI-azure.svg",
        "BAIDU" to "BAIDU-baidu.svg",
        "BASETEN" to "BASETEN-baseten.svg",
        "CEREBRAS" to "CEREBRAS-cerebras.svg",
        "CLOUDFLARE_AI_GATEWAY" to "CLOUDFLARE_AI_GATEWAY-cloudflare-ai-gateway.svg",
        "COHERE" to "COHERE-cohere.svg",
        "COREWEAVE" to "COREWEAVE-wandb.svg",
        "CRUSOE" to "CRUSOE-crusoe.svg",
        "DEEPINFRA" to "DEEPINFRA-deepinfra.svg",
        "DEEPSEEK" to "DEEPSEEK-deepseek.svg",
        "DIGITALOCEAN" to "DIGITALOCEAN-digitalocean.svg",
        "DOCKER_MODEL_RUNNER" to "DOCKER_MODEL_RUNNER-docker.svg",
        "DOUBAO" to "DOUBAO-bytedance.svg",
        "EDENAI" to "EDENAI-edenai.svg",
        "FASTROUTER" to "FASTROUTER-fastrouter.svg",
        "FIREWORKS" to "FIREWORKS-fireworks-ai.svg",
        "FRIENDLI" to "FRIENDLI-friendli.svg",
        "GEMINI_GENERIC" to "GEMINI_GENERIC-googlegemini.svg",
        "GITHUB_MODELS" to "GITHUB_MODELS-github.svg",
        "GOOGLE" to "GOOGLE-google.svg",
        "GROQ" to "GROQ-groq.svg",
        "HELICONE" to "HELICONE-helicone.svg",
        "HUAWEI_MAAS" to "HUAWEI_MAAS-huawei-maas.svg",
        "HUGGINGFACE" to "HUGGINGFACE-huggingface.svg",
        "INCEPTION" to "INCEPTION-inception.svg",
        "JIEKOU" to "JIEKOU-jiekou.svg",
        "KILO" to "KILO-kilo.svg",
        "LLAMA_CPP" to "LLAMA_CPP-meta.svg",
        "LLMGATEWAY" to "LLMGATEWAY-llmgateway.svg",
        "LMSTUDIO" to "LMSTUDIO-lmstudio.svg",
        "LONGCAT" to "LONGCAT-longcat.svg",
        "MIMO" to "MIMO-xiaomi.svg",
        "MINIMAX" to "MINIMAX-minimax.svg",
        "MISTRAL" to "MISTRAL-mistralai.svg",
        "MNN" to "MNN-vllm.svg",
        "MODAL" to "MODAL-modal.svg",
        "MODELSCOPE" to "MODELSCOPE-modelscope.svg",
        "MOONSHOT" to "MOONSHOT-kimi.svg",
        "MOONSHOT_GLOBAL" to "MOONSHOT_GLOBAL-moonshotai.svg",
        "NANOGPT" to "NANOGPT-nano-gpt.svg",
        "NEBIUS" to "NEBIUS-nebius.svg",
        "NOVITA" to "NOVITA-novita.svg",
        "NVIDIA" to "NVIDIA-nvidia.svg",
        "OFOX" to "OFOX-ofox.svg",
        "OLLAMA" to "OLLAMA-ollama.svg",
        "OLLAMA_CLOUD" to "OLLAMA_CLOUD-ollama-cloud.svg",
        "OPENAI" to "OPENAI-openai.svg",
        "OPENAI_CODEX" to "OPENAI_CODEX-openai.svg",
        "OPENAI_GENERIC" to "OPENAI_GENERIC-openai.svg",
        "OPENAI_LOCAL" to "OPENAI_LOCAL-openai.svg",
        "OPENAI_RESPONSES" to "OPENAI_RESPONSES-openai.svg",
        "OPENAI_RESPONSES_GENERIC" to "OPENAI_RESPONSES_GENERIC-openai.svg",
        "OPENCODE" to "OPENCODE-opencode.svg",
        "OPENCODE_GO" to "OPENCODE_GO-opencode-go.svg",
        "OPENROUTER" to "OPENROUTER-openrouter.svg",
        "OVHCLOUD" to "OVHCLOUD-ovhcloud.svg",
        "PERPLEXITY" to "PERPLEXITY-perplexity.svg",
        "PHALA" to "PHALA-phala.svg",
        "POE" to "POE-poe.svg",
        "PRIME_INFERENCE" to "PRIME_INFERENCE-prime.svg",
        "QINIU" to "QINIU-qiniu-ai.svg",
        "SAMBANOVA" to "SAMBANOVA-sambanova.svg",
        "SCALEWAY" to "SCALEWAY-scaleway.svg",
        "SENSENOVA" to "SENSENOVA-sensenova.svg",
        "SILICONFLOW" to "SILICONFLOW-siliconcloud.svg",
        "SILICONFLOW_GLOBAL" to "SILICONFLOW_GLOBAL-siliconflow.svg",
        "STEPFUN" to "STEPFUN-stepfun.svg",
        "STEPFUN_GLOBAL" to "STEPFUN_GLOBAL-stepfun-ai.svg",
        "TENCENT_TOKENHUB" to "TENCENT_TOKENHUB-tencent-tokenhub.svg",
        "TOGETHER" to "TOGETHER-togetherai.svg",
        "VERCEL" to "VERCEL-vercel.svg",
        "VLLM" to "VLLM-vllm.svg",
        "VULTR" to "VULTR-vultr.svg",
        "XAI" to "XAI-xai.svg",
        "ZAI" to "ZAI-zai.svg",
        "ZENMUX" to "ZENMUX-zenmux.svg",
        "ZHIPU" to "ZHIPU-zhipu.svg",
    )

    fun assetFile(key: String?): String? = key?.let { logoFiles[it] }

    fun presetName(key: String?): String? = presets.firstOrNull { it.key == key }?.name

    /** 所有合法预设 key；图标只看 [logoFiles]，没有素材的品牌回退首字母。 */
    private val presetKeys: Set<String> = presets.map { it.key }.toSet()

    /** 把持久化的 brand 字段归一化成合法 key；兼容旧数据里的大小写 / 文件夹名。 */
    private fun normalizeBrand(raw: String?): String? {
        val value = raw?.trim()?.uppercase().orEmpty()
        if (value.isEmpty()) return null
        if (value in presetKeys) return value
        return when {
            value.startsWith("OPENAI_RESPONSES") -> "OPENAI_RESPONSES_GENERIC"
            value.startsWith("ANTHROPIC") -> "ANTHROPIC_GENERIC"
            value.startsWith("GEMINI") -> "GEMINI_GENERIC"
            value.contains("MIMO") -> "MIMO"
            else -> null
        }
    }

    /**
     * 仅按模型 ID 匹配品牌图标 key（Claude → Claude 标志、GPT → OpenAI、Gemini → Google…）。
     * 聚合网关（OpenRouter / 硅基流动等）下的模型按模型本身出图标，而不是一律显示网关图标。
     * 模型名里看不出品牌时返回 null，由 [resolveIconKey] 回退到服务商图标。
     */
    fun resolveModelKey(modelId: String?): String? {
        var model = modelId.orEmpty().trim().lowercase()
        if (model.isEmpty()) return null
        // 聚合平台常见 "vendor/model" 写法：只取斜杠后的真实模型名，避免 vendor 名干扰。
        if ('/' in model) model = model.substringAfterLast('/')
        fun has(vararg words: String): Boolean = words.any { it in model }
        return when {
            has("claude", "anthropic") -> "ANTHROPIC"
            has("gemini", "gemma", "imagen") -> "GEMINI_GENERIC"
            has("deepseek", "深度求索") -> "DEEPSEEK"
            has("qwen", "qwq", "qvq", "通义", "千问") -> "ALIYUN"
            has("zhipu", "智谱", "glm", "chatglm") -> "ZHIPU"
            has("moonshot", "kimi", "月之暗面") -> "MOONSHOT"
            has("doubao", "豆包", "seedream", "seedance", "seed-oss", "seed-1") -> "DOUBAO"
            has("ernie", "wenxin", "文心") -> "BAIDU"
            has("xunfei", "讯飞", "spark") -> "XUNFEI"
            has("baichuan", "百川") -> "BAICHUAN"
            has("minimax", "abab") -> "MINIMAX"
            has("mimo", "xiaomi", "小米") -> "MIMO"
            has("mistral", "mixtral", "codestral", "pixtral", "ministral", "magistral", "devstral") -> "MISTRAL"
            has("grok") -> "XAI"
            has("llama", "meta ai") -> "LLAMA_CPP"
            has("nemotron", "nvidia") -> "NVIDIA"
            has("hunyuan", "混元") -> "HUNYUAN"
            has("command", "cohere") -> "COHERE"
            has("sonar", "pplx") -> "PERPLEXITY"
            has("sensenova", "日日新") -> "SENSENOVA"
            has("longcat", "龙猫") -> "LONGCAT"
            has("stepfun") || model.startsWith("step-") || model.startsWith("step_") -> "STEPFUN"
            model.startsWith("yi-") -> "YI"
            has("gpt", "chatgpt", "codex", "dall-e", "whisper", "sora", "davinci", "babbage") ||
                Regex("o[1-9](?:[-_.].*)?").matches(model) -> "OPENAI"
            else -> null
        }
    }

    /**
     * 模型图标 key：优先按模型本身匹配品牌图标，匹配不到再回退到服务商品牌 / Base URL / 服务商名称。
     * 仅用于界面图标展示；请求层的协议品牌仍走 [resolveKey]，不受影响。
     * 没有品牌图标素材的 key 返回 null，由调用方回退到首字母 / DNS 图标。
     */
    fun resolveIconKey(
        brand: String? = null,
        providerName: String? = null,
        baseUrl: String? = null,
        modelId: String? = null,
    ): String? {
        val modelKey = resolveModelKey(modelId)?.takeIf { assetFile(it) != null }
        val key = modelKey ?: resolveKey(brand, providerName, baseUrl, modelId)
        return key?.takeIf { assetFile(it) != null }
    }

    /**
     * 解析服务商对应的品牌图标 key：优先使用保存的 brand 字段，其次按 Base URL、服务商名称、
     * 模型 ID 中的关键词匹配。匹配不到时返回 null（调用方回退到首字母 / DNS 图标）。
     */
    fun resolveKey(
        brand: String? = null,
        providerName: String? = null,
        baseUrl: String? = null,
        modelId: String? = null,
    ): String? {
        normalizeBrand(brand)?.let { return it }
        val url = baseUrl.orEmpty().lowercase()
        val name = providerName.orEmpty().lowercase()
        val model = modelId.orEmpty().lowercase()
        val all = "$url $name $model"
        if (all.isBlank()) return null

        // 先看 URL 中的域名，避免「新服务商」之类的名称误判。
        when {
            "dashscope-intl" in url -> return "ALIYUN_INTL"
            "dashscope" in url || "aliyuncs" in url -> return "ALIYUN"
            "bigmodel.cn" in url -> return "ZHIPU"
            "api.z.ai" in url -> return "ZAI"
            "moonshot.cn" in url -> return "MOONSHOT"
            "moonshot.ai" in url -> return "MOONSHOT_GLOBAL"
            "deepseek.com" in url -> return "DEEPSEEK"
            "volces.com" in url || "volcengine" in url -> return "DOUBAO"
            "baidubce.com" in url || "qianfan" in url -> return "BAIDU"
            "xf-yun.com" in url -> return "XUNFEI"
            "baichuan-ai.com" in url -> return "BAICHUAN"
            "minimax" in url -> return "MINIMAX"
            "xiaomimimo" in url -> return "MIMO"
            "api.siliconflow.com" in url -> return "SILICONFLOW_GLOBAL"
            "siliconflow" in url -> return "SILICONFLOW"
            "iflow" in url -> return "IFLOW"
            "infini-ai" in url -> return "INFINIAI"
            "ppinfra" in url -> return "PPINFRA"
            "stepfun.com" in url -> return "STEPFUN"
            "stepfun.ai" in url -> return "STEPFUN_GLOBAL"
            "hunyuan.cloud.tencent.com" in url -> return "HUNYUAN"
            "tencentmaas.com" in url || "tokenhub" in url -> return "TENCENT_TOKENHUB"
            "lingyiwanwu.com" in url -> return "YI"
            "sensenova.cn" in url -> return "SENSENOVA"
            "modelscope.cn" in url -> return "MODELSCOPE"
            "qnaigc.com" in url -> return "QINIU"
            "modelarts-maas.com" in url -> return "HUAWEI_MAAS"
            "longcat.chat" in url -> return "LONGCAT"
            "gitee.com" in url -> return "GITEE_AI"
            "openrouter.ai" in url -> return "OPENROUTER"
            "opencode.ai" in url -> return if ("/go/" in url) "OPENCODE_GO" else "OPENCODE"
            "302.ai" in url -> return "302AI"
            "aihubmix.com" in url -> return "AIHUBMIX"
            "ai-gateway.vercel.sh" in url || "vercel.ai" in url -> return "VERCEL"
            "requesty.ai" in url -> return "REQUESTY"
            "aimlapi.com" in url -> return "AIMLAPI"
            "poe.com" in url -> return "POE"
            "kilo.ai" in url -> return "KILO"
            "nano-gpt.com" in url -> return "NANOGPT"
            "zenmux.ai" in url -> return "ZENMUX"
            "llmgateway.io" in url -> return "LLMGATEWAY"
            "edenai.run" in url -> return "EDENAI"
            "helicone.ai" in url -> return "HELICONE"
            "fastrouter.ai" in url -> return "FASTROUTER"
            "cortecs.ai" in url -> return "CORTECS"
            "ofox.ai" in url -> return "OFOX"
            "jiekou.ai" in url -> return "JIEKOU"
            "orcarouter.ai" in url -> return "ORCAROUTER"
            "abacus.ai" in url -> return "ABACUS"
            "dmxapi.cn" in url -> return "DMXAPI"
            "gateway.ai.cloudflare.com" in url -> return "CLOUDFLARE_AI_GATEWAY"
            "generativelanguage.googleapis.com" in url || "googleapis.com" in url -> return "GEMINI_GENERIC"
            "api.anthropic.com" in url -> return "ANTHROPIC"
            "api.x.ai" in url -> return "XAI"
            "mistral.ai" in url -> return "MISTRAL"
            "nvidia.com" in url -> return "NVIDIA"
            "novita.ai" in url -> return "NOVITA"
            "nousresearch" in url -> return "NOUS_PORTAL"
            "4router" in url -> return "FOUR_ROUTER"
            "groq.com" in url -> return "GROQ"
            "cerebras.ai" in url -> return "CEREBRAS"
            "together.xyz" in url || "together.ai" in url -> return "TOGETHER"
            "fireworks.ai" in url -> return "FIREWORKS"
            "deepinfra.com" in url -> return "DEEPINFRA"
            "sambanova.ai" in url -> return "SAMBANOVA"
            "hyperbolic.ai" in url -> return "HYPERBOLIC"
            "tokenfactory.nebius" in url || "nebius.com" in url -> return "NEBIUS"
            "cohere.ai" in url || "cohere.com" in url -> return "COHERE"
            "perplexity.ai" in url -> return "PERPLEXITY"
            "huggingface.co" in url -> return "HUGGINGFACE"
            "models.github.ai" in url -> return "GITHUB_MODELS"
            "chutes.ai" in url -> return "CHUTES"
            "baseten.co" in url -> return "BASETEN"
            "crusoecloud.com" in url -> return "CRUSOE"
            "do-ai.run" in url -> return "DIGITALOCEAN"
            "scaleway.ai" in url || "scaleway.com" in url -> return "SCALEWAY"
            "ovh.net" in url || "ovhcloud.com" in url -> return "OVHCLOUD"
            "upstage.ai" in url -> return "UPSTAGE"
            "arcee.ai" in url -> return "ARCEE"
            "friendli.ai" in url -> return "FRIENDLI"
            "inceptionlabs.ai" in url -> return "INCEPTION"
            "phala.com" in url || "phala.network" in url -> return "PHALA"
            "vultrinference.com" in url -> return "VULTR"
            "gmi-serving.com" in url -> return "GMICLOUD"
            "pinference.ai" in url -> return "PRIME_INFERENCE"
            "inference.wandb.ai" in url || "wandb.ai" in url -> return "COREWEAVE"
            "modal.direct" in url || "modal.com" in url -> return "MODAL"
            "ollama.com" in url -> return "OLLAMA_CLOUD"
            "openai.azure.com" in url -> return "AZURE_OPENAI"
            "11434" in url -> return "OLLAMA"
            "1234" in url -> return "LMSTUDIO"
            "30000" in url -> return "SGLANG"
            ":1337" in url -> return "JAN"
            "4891" in url -> return "GPT4ALL"
            "5001" in url -> return "KOBOLDCPP"
            ":5000" in url -> return "TEXTGEN"
            "9997" in url -> return "XINFERENCE"
            ":3000" in url -> return "OPENWEBUI"
            "12434" in url -> return "DOCKER_MODEL_RUNNER"
            ":4000" in url -> return "LITELLM"
            "api.openai.com" in url -> return "OPENAI"
        }

        // 再按服务商 / 模型名称中的关键词匹配。
        fun has(vararg words: String): Boolean = words.any { it in all }
        return when {
            has("claude", "anthropic") -> "ANTHROPIC"
            has("gemini", "gemma") -> "GEMINI_GENERIC"
            has("deepseek", "深度求索") -> "DEEPSEEK"
            has("qwen", "qwq", "通义", "千问", "百炼", "dashscope") -> "ALIYUN"
            has("zhipu", "智谱", "glm", "chatglm") -> "ZHIPU"
            has("moonshot", "kimi", "月之暗面") -> "MOONSHOT"
            has("doubao", "豆包", "bytedance", "字节", "火山方舟", "ark") -> "DOUBAO"
            has("baidu", "百度", "ernie", "文心", "qianfan") -> "BAIDU"
            has("xunfei", "讯飞", "spark", "星火") -> "XUNFEI"
            has("baichuan", "百川") -> "BAICHUAN"
            has("minimax", "abab") -> "MINIMAX"
            has("mimo", "xiaomi", "小米") -> "MIMO"
            has("mistral") -> "MISTRAL"
            has("sora", "grok", "xai") || all.trim() == "x.ai" -> "XAI"
            has("siliconflow", "siliconcloud", "硅基流动") -> "SILICONFLOW"
            has("iflow", "心流") -> "IFLOW"
            has("infini", "无问芯穹") -> "INFINIAI"
            has("ppio", "ppinfra", "派欧云") -> "PPINFRA"
            has("openrouter") -> "OPENROUTER"
            has("opencode go") -> "OPENCODE_GO"
            has("opencode") -> "OPENCODE"
            has("vllm", "mnn") -> "MNN"
            has("lmstudio", "lm studio") -> "LMSTUDIO"
            has("ollama cloud", "云端 ollama") -> "OLLAMA_CLOUD"
            has("ollama") -> "OLLAMA"
            has("llama", "meta ai") -> "LLAMA_CPP"
            has("nvidia", "nim") -> "NVIDIA"
            has("novita") -> "NOVITA"
            has("nous") -> "NOUS_PORTAL"
            has("ifly", "spark") -> "XUNFEI"
            has("hunyuan", "混元") -> "HUNYUAN"
            has("tokenhub", "tencentmaas") -> "TENCENT_TOKENHUB"
            has("stepfun", "阶跃") -> "STEPFUN"
            has("lingyi", "零一万物", "01.ai") -> "YI"
            has("sensenova", "商汤", "日日新") -> "SENSENOVA"
            has("modelscope", "魔搭") -> "MODELSCOPE"
            has("qiniu", "七牛") -> "QINIU"
            has("huawei", "华为", "modelarts") -> "HUAWEI_MAAS"
            has("longcat", "龙猫") -> "LONGCAT"
            has("gitee", "模力方舟", "moark") -> "GITEE_AI"
            has("groq") -> "GROQ"
            has("cerebras") -> "CEREBRAS"
            has("together ai", "together.ai", "together.xyz") -> "TOGETHER"
            has("fireworks") -> "FIREWORKS"
            has("deepinfra") -> "DEEPINFRA"
            has("sambanova") -> "SAMBANOVA"
            has("hyperbolic") -> "HYPERBOLIC"
            has("nebius") -> "NEBIUS"
            has("cohere") -> "COHERE"
            has("perplexity", "pplx") -> "PERPLEXITY"
            has("hugging") -> "HUGGINGFACE"
            has("github") -> "GITHUB_MODELS"
            has("chutes") -> "CHUTES"
            has("baseten") -> "BASETEN"
            has("crusoe") -> "CRUSOE"
            has("digitalocean", "do-ai") -> "DIGITALOCEAN"
            has("scaleway") -> "SCALEWAY"
            has("ovh") -> "OVHCLOUD"
            has("upstage") -> "UPSTAGE"
            has("arcee") -> "ARCEE"
            has("friendli") -> "FRIENDLI"
            has("inception") -> "INCEPTION"
            has("phala") -> "PHALA"
            has("vultr") -> "VULTR"
            has("gmi cloud", "gmicloud", "gmi-serving") -> "GMICLOUD"
            has("prime inference", "pinference", "prime intellect") -> "PRIME_INFERENCE"
            has("coreweave", "wandb") -> "COREWEAVE"
            has("modal") -> "MODAL"
            has("azure") -> "AZURE_OPENAI"
            has("302.ai", "302ai") -> "302AI"
            has("aihubmix") -> "AIHUBMIX"
            has("vercel") -> "VERCEL"
            has("requesty") -> "REQUESTY"
            has("aimlapi", "ai/ml api") -> "AIMLAPI"
            has("poe") -> "POE"
            has("kilo") -> "KILO"
            has("nano-gpt", "nanogpt") -> "NANOGPT"
            has("zenmux") -> "ZENMUX"
            has("llmgateway", "llm gateway") -> "LLMGATEWAY"
            has("eden ai", "edenai") -> "EDENAI"
            has("helicone") -> "HELICONE"
            has("fastrouter") -> "FASTROUTER"
            has("cortecs") -> "CORTECS"
            has("ofox") -> "OFOX"
            has("jiekou") -> "JIEKOU"
            has("orcarouter") -> "ORCAROUTER"
            has("abacus") -> "ABACUS"
            has("dmxapi") -> "DMXAPI"
            has("cloudflare") -> "CLOUDFLARE_AI_GATEWAY"
            has("openwebui", "open webui") -> "OPENWEBUI"
            has("one api", "oneapi", "new api", "newapi") -> "ONE_API"
            has("openai", "chatgpt", "gpt-", "gpt4", "gpt3", "gpt-4", "gpt-5", "gpt-5",
                "o1-", "o3-", "o4-", "o1 ", "o3 ", "o4 ") -> "OPENAI"
            model.startsWith("gpt") || model.startsWith("o1") || model.startsWith("o3") || model.startsWith("o4") -> "OPENAI"
            model.startsWith("claude") -> "ANTHROPIC"
            model.startsWith("gemini") -> "GEMINI_GENERIC"
            model.startsWith("deepseek") -> "DEEPSEEK"
            model.startsWith("qwen") || model.startsWith("qwq") -> "ALIYUN"
            model.startsWith("glm") -> "ZHIPU"
            model.startsWith("kimi") -> "MOONSHOT"
            model.startsWith("doubao") -> "DOUBAO"
            model.startsWith("step-") || model.startsWith("step_") -> "STEPFUN"
            model.startsWith("command") -> "COHERE"
            model.startsWith("sonar") -> "PERPLEXITY"
            else -> null
        }
    }
}

/** 品牌图标缓存：按「文件名@像素尺寸」缓存已渲染好的小位图。 */
private object BrandLogoCache {
    private val cache = LruCache<String, ImageBitmap>(64)

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, value: ImageBitmap) {
        cache.put(key, value)
    }
}

/**
 * 把 assets/model_logos 下的 SVG / PNG 渲染为指定像素尺寸的正方形位图。
 * SVG 使用 AndroidSVG 渲染：按最长边等比缩放并居中留白。
 */
private fun loadBrandLogoBitmap(context: Context, file: String, sizePx: Int): Bitmap? {
    val path = "model_logos/$file"
    return try {
        context.assets.open(path).use { input ->
            if (file.endsWith(".png", ignoreCase = true) || file.endsWith(".webp", ignoreCase = true)) {
                val source = BitmapFactory.decodeStream(input) ?: return null
                val scale = sizePx / max(source.width, source.height).toFloat()
                val scaledWidth = (source.width * scale).toInt().coerceAtLeast(1)
                val scaledHeight = (source.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val left = (sizePx - scaledWidth) / 2f
                val top = (sizePx - scaledHeight) / 2f
                canvas.drawBitmap(
                    source,
                    null,
                    android.graphics.RectF(left, top, left + scaledWidth, top + scaledHeight),
                    paint,
                )
                source.recycle()
                bitmap
            } else {
                val svg = SVG.getFromInputStream(input)
                val viewWidth = if (svg.documentWidth > 0f) svg.documentWidth else 24f
                val viewHeight = if (svg.documentHeight > 0f) svg.documentHeight else 24f
                val scale = sizePx / max(viewWidth, viewHeight)
                val scaledWidth = viewWidth * scale
                val scaledHeight = viewHeight * scale
                svg.setDocumentWidth(scaledWidth)
                svg.setDocumentHeight(scaledHeight)
                val picture = svg.renderToPicture()
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.translate((sizePx - scaledWidth) / 2f, (sizePx - scaledHeight) / 2f)
                picture.draw(canvas)
                bitmap
            }
        }
    } catch (_: Exception) {
        null
    }
}

/** 取品牌图标的缓存位图（找不到素材时返回 null）；按需在 IO 线程渲染 SVG / 解码 PNG。 */
@Composable
internal fun rememberProviderLogoBitmap(logoKey: String?, sizePx: Int): ImageBitmap? {
    val file = ProviderBrand.assetFile(logoKey)
    val context = LocalContext.current
    val cacheKey = file?.let { "$it@$sizePx" }
    val bitmap by produceState<ImageBitmap?>(
        initialValue = cacheKey?.let { BrandLogoCache.get(it) },
        file,
        sizePx,
    ) {
        if (file == null) {
            value = null
            return@produceState
        }
        val key = "$file@$sizePx"
        value = BrandLogoCache.get(key) ?: withContext(Dispatchers.IO) {
            loadBrandLogoBitmap(context, file, sizePx)?.asImageBitmap()?.also { BrandLogoCache.put(key, it) }
        }
    }
    return bitmap
}

/**
 * 显示服务商品牌图标；找不到素材时什么也不画（由调用方展示首字母回退）。
 * 深色界面下把黑色单色 SVG 染成浅色，PNG 彩色素材保留原色。
 */
@Composable
fun ProviderLogo(
    logoKey: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    tint: androidx.compose.ui.graphics.Color = studio.unl.vapor.ui.theme.VaporColors.OnSurface,
) {
    val file = ProviderBrand.assetFile(logoKey)
    val sizePx = with(LocalDensity.current) { size.roundToPx().coerceIn(16, 192) }
    val image = rememberProviderLogoBitmap(logoKey, sizePx)
    if (image != null && file != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = modifier.size(size),
            contentScale = ContentScale.Fit,
            colorFilter = if (file.endsWith(".svg", ignoreCase = true)) ColorFilter.tint(tint) else null,
        )
    }
}

/**
 * 聊天页 Logo 宠物（头饰）对应的品牌 key：优先按当前使用的模型 ID 匹配品牌（DeepSeek 模型 → DEEPSEEK → 鲸鱼），
 * 模型名看不出品牌时回退到服务商本身；找不到可用品牌图标时返回 null（不戴宠物）。
 */
fun vaporPetBrandKey(provider: ProviderProfile?, model: ProviderModel?): String? {
    val key = ProviderBrand.resolveIconKey(
        brand = provider?.brand,
        providerName = provider?.name,
        baseUrl = provider?.baseUrl,
        modelId = model?.modelId,
    )
    return key?.takeIf { ProviderBrand.assetFile(it) != null }
}
