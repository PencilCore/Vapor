// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlin.random.Random

/**
 * 全应用通用的自动操作保护（纯逻辑，方便单测）。
 *
 * 不针对某一个应用：所有 App 的 Agent 自动操作都按同一套规则降风险、及时止损：
 * 1. Agent 动作之间加入拟人化随机间隔（[nextPacingDelayMs]），避免毫秒级机械连点；
 * 2. 读取到界面树时，命中风控/风险提示文案（[inspectRiskControl]）会立即停手并交给用户；
 * 3. 命中支付/转账/红包/钱包/账单/登录验证等敏感页时只提醒模型和用户（[inspect]），不硬拦截；
 * 4. 命中批量删除/清空照片、视频、文件等不可逆页面（[inspectDestructive]）时硬性拦截：
 *    所有 Agent 输入（点击/滑动/按键/输入）在任何确认模式下都拒绝执行，只能由用户本人在手机上操作；
 * 5. 不尝试绕过风控（不改机、不伪造设备、不换号重试）。
 */
object AppGuard {
    /** Agent 动作之间的随机间隔范围（毫秒）：多数为普通停顿，少量为较长阅读停顿。 */
    const val PACING_MIN_MS = 650L
    const val PACING_MAX_MS = 5_500L

    /** 普通停顿的上界 / 长停顿的上界（毫秒）。 */
    const val PACING_BASE_MAX_MS = 1_600L
    const val PACING_SHORT_PAUSE_MAX_MS = 3_200L

    /** 加速模式的快速动作间隔范围（毫秒）：保留随机抖动避免毫秒级机械连点，但去掉 0.65–5.5s 的阅读停顿。 */
    const val FAST_PACING_MIN_MS = 120L
    const val FAST_PACING_MAX_MS = 360L

    /** 检测到风险控制提示后，该应用暂停自动操作的冷却时长（毫秒）。 */
    const val RISK_HALT_MS = 30_000L

    /** 打开应用后附加在工具结果里的保护模式提醒。 */
    const val OPEN_NOTE =
        "已启用自动操作保护（对所有应用生效）：Agent 动作会自动加入拟人化随机间隔（多数约 0.65–1.6 秒，偶尔有 3–5 秒的阅读停顿）；" +
            "滑动和点击会自动变化时长、轨迹与落点；" +
            "涉及支付/转账/红包/钱包/账单/登录/授权/验证码的步骤请交给用户手动确认；" +
            "如界面出现风控/风险提示，立即停止操作并让用户手动处理，不要重试或尝试绕过。"

    /** 应用操作分诊提示里给模型的通用注意事项。 */
    const val TRIAGE_CAUTION =
        "Automation safeguards apply to every app (the backend adds human-like random delays automatically): " +
            "do only what the user asked and prefer read-only viewing. Scrolling through long lists, feeds, bills or chat history to find or reach content is allowed — no swipe/scroll count limit: keep swiping down until the content stops changing. " +
            "Hand payment/transfer/red packet/wallet/bill detail/login/authorization/verification steps to the user instead of doing them automatically. " +
            "If a risk-control notice appears (安全风险/操作异常/环境异常/限制登录 etc.), stop immediately, do not retry or try to bypass it, and tell the user to handle it manually."

    enum class Risk { RISK_CONTROL, SENSITIVE_PAGE, DESTRUCTIVE_ACTION }

    data class Verdict(val risk: Risk, val label: String, val matched: List<String>)

    /**
     * 拟人化随机间隔（毫秒）：不是均匀分布，而是
     * 88% 普通操作停顿（0.65–1.6s）、10% 短停顿（1.6–3.2s）、2% 阅读级停顿（3.2–5.5s）。
     * 这样平均耗时与旧的 0.75–1.5s 接近，但节奏不再是固定区间均匀随机。
     */
    fun nextPacingDelayMs(random: Random = Random.Default): Long {
        val roll = random.nextDouble()
        return when {
            roll < 0.88 -> random.nextLong(PACING_MIN_MS, PACING_BASE_MAX_MS)
            roll < 0.98 -> random.nextLong(PACING_BASE_MAX_MS, PACING_SHORT_PAUSE_MAX_MS)
            else -> random.nextLong(PACING_SHORT_PAUSE_MAX_MS, PACING_MAX_MS)
        }
    }

    /**
     * 加速模式的拟人化随机间隔：120–360ms 均匀随机（仍然抖动、不固定节奏），
     * 相比常规间隔（0.65–5.5s，均值约 1.1s）每个动作快约 4–5 倍。
     * 只缩短等待，不放松任何保护：风险控制冷却、敏感页提醒、批量删除硬拦截照常生效。
     */
    fun nextFastPacingDelayMs(random: Random = Random.Default): Long =
        random.nextLong(FAST_PACING_MIN_MS, FAST_PACING_MAX_MS)

    /** 几乎只会出现在风控/风险提示里的强特征短语（任意应用）。 */
    private val RISK_SELF_SUFFICIENT = listOf(
        "安全风险提示",
        "存在安全风险",
        "账号存在安全风险",
        "帐号存在安全风险",
        "账号存在风险",
        "帐号存在风险",
        "当前操作存在风险",
        "操作存在风险",
        "设备环境异常",
        "限制登录",
        "登录受限",
        "限制使用",
        "账号被限制",
        "帐号被限制",
        "账号存在异常",
        "帐号存在异常",
        "账号被冻结",
        "帐号被冻结",
        "非官方客户端",
        "永久封禁",
        "存在使用外挂",
        "使用外挂行为",
        "检测到外挂",
        "违反个人账号使用规范",
    )

    /** 需要配合提示/弹窗上下文才判定的风险短语，避免聊天内容、文章正文里出现单个词就误报。 */
    private val RISK_NEEDS_CONTEXT = listOf(
        "操作频繁",
        "操作过于频繁",
        "操作太频繁",
        "操作异常",
        "环境异常",
        "账号异常",
        "帐号异常",
        "已被限制",
        "封禁",
        "暂停使用",
        "功能受限",
        "异常操作",
    )

    private val RISK_PROMPT_MARKERS = listOf(
        "我知道了",
        "知道了",
        "确定",
        "取消",
        "申诉",
        "解封",
        "解除限制",
        "安全中心",
        "验证身份",
        "稍后再试",
        "请稍后",
        "暂时无法",
        "为保障",
        "为了保障",
        "为了你的",
        "为了您的",
        "温馨提示",
        "风险提示",
        "无法继续操作",
    )

    private data class SensitiveRule(val label: String, val anyOf: List<String>)

    /** 敏感页面的高置信度控件/标题文案。只用于给模型/用户提示，不拦截操作。 */
    private val SENSITIVE_RULES = listOf(
        SensitiveRule(
            "支付/收付款",
            listOf(
                "确认支付", "立即支付", "支付密码", "付款码", "收付款", "向商家付款", "二维码收款",
                "支付设置", "支付管理", "支付方式", "免密支付", "自动扣费", "自动续费", "扣费服务",
                "确认付款", "立即付款", "输入支付密码", "向对方付款", "收款码",
            ),
        ),
        SensitiveRule(
            "转账/红包",
            listOf(
                "确认转账", "转账给", "转账到", "转账至", "发起转账", "转账金额", "塞钱进红包",
                "发送红包", "拆红包", "开红包", "聊天红包", "红包金额",
            ),
        ),
        SensitiveRule(
            "钱包/银行卡",
            listOf(
                "我的钱包", "钱包余额", "零钱通", "零钱余额", "添加银行卡", "绑定银行卡",
                "我的银行卡", "银行卡管理", "余额提现",
            ),
        ),
        SensitiveRule("账单明细", listOf("账单详情", "账单明细", "全部账单", "交易单号", "商户全称", "支付时间", "月账单", "交易记录")),
        SensitiveRule(
            "登录/授权/身份验证",
            listOf(
                "授权登录", "身份验证", "安全验证", "短信验证码", "输入验证码", "获取验证码",
                "验证码登录", "实名认证", "人脸识别", "人脸验证", "人脸核验", "滑块验证",
                "图形验证码", "请完成验证",
            ),
        ),
    )

    /** click_text / 点击文字目标命中这些词时给一句提醒（不拦截）。 */
    private val SENSITIVE_TARGET_KEYWORDS = listOf(
        "确认支付", "立即支付", "立即付款", "确认付款", "免密支付", "自动扣费",
        "转账", "支付", "付款", "收付款", "红包", "提现", "充值", "银行卡", "钱包",
        "实名", "授权登录", "验证码", "注销", "退出登录", "解绑",
    )

    /** 媒体 / 文件类界面上下文：批量删除必须落在这些场景里才判为不可逆高危页。 */
    private val MEDIA_CONTEXT_ZH = listOf(
        "照片", "图片", "相册", "图库", "视频", "媒体", "相机", "最近项目", "所有照片", "最近删除", "回收站", "垃圾箱",
        "截图", "录屏", "录音", "音频", "音乐", "文件", "文档", "内部存储", "SD卡", "Download", "Pictures", "Camera", "DCIM", "Gallery", "Photos",
    )
    private val MEDIA_CONTEXT_EN = listOf("pictures", "camera", "dcim", "gallery", "photos", "videos", "download")
    private val MEDIA_FILE = Regex("""(?i)\b(?:IMG|VID|PXL|Screenshot|Screenrecord)[_-]?\d|\.(?:jpe?g|png|heic|heif|gif|webp|mp4|mov|mkv|3gp)\b""")
    private val SELECTION_COUNT = Regex("""(?:已选|已选择|已选中)\d+|\d+[张个份项]已选|(?:删除|移除|清空)[（(]?\d+[)）]?|selected:?\d+|\d+selected""", RegexOption.IGNORE_CASE)
    private val SELECT_ALL = Regex("""全选|selectall""", RegexOption.IGNORE_CASE)
    private val DELETE_VERB = Regex("""删除|移除|清空|抹掉|抹除|移(?:至|到|入)回收站|delete|remove|erase""", RegexOption.IGNORE_CASE)
    private val CONFIRM_DELETE_PHRASE = Regex(
        """(?:确定|确认|是否|要|将|即将|准备|真的要).{0,16}(?:删除|清空|移除|抹掉)|(?:删除|清空|移除|抹掉|移(?:至|到|入)回收站)(?:这|该|此|全部|所有|选中的?|你选的?)?.{0,16}(?:吗|嘛|？|\?)|永久删除|彻底删除|无法恢复|不可恢复|不能恢复|不可撤销|无法撤销|删除后将|删除后无法|删除后不可|一旦删除|会被删除""",
        RegexOption.IGNORE_CASE,
    )
    /** 明确表示"删全部 / 清空 / 格式化"的强特征短语，出现即拦截，不需要其他上下文。 */
    private val STRONG_DELETE_ALL = Regex(
        """永久删除|彻底删除|清空相册|清空图库|清空回收站|清空最近删除|清空所有照片|清空所有视频|清空照片|清空视频|删除所有照片|删除全部照片|删除所有图片|删除全部图片|删除所有视频|删除全部视频|删除所有文件|删除全部文件|清空所有文件|清空所有数据|格式化存储|格式化SD卡|格式化内部存储|清除所有数据|恢复出厂设置|deleteallphotos|deleteallvideos|deleteallfiles|eraseall|factoryreset|formatstorage""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 检测当前界面是否处于「批量删除 / 清空照片、视频、文件」这类不可逆高危页。
     * 命中后调用方必须硬拦截 Agent 输入（不能只提醒），用户本人手动操作不受影响。
     * 只针对媒体/文件场景 + 批量选择/删除确认，避免把购物车「已选 3 件 删除」之类误判。
     */
    fun inspectDestructive(screenText: String): Verdict? {
        if (screenText.isBlank()) return null
        val compact = screenText.replace(Regex("\\s+"), "")
        STRONG_DELETE_ALL.find(compact)?.let { return Verdict(Risk.DESTRUCTIVE_ACTION, "批量删除/清空", listOf(it.value)) }
        val hasMedia = MEDIA_CONTEXT_ZH.any { compact.contains(it, ignoreCase = true) } ||
            MEDIA_CONTEXT_EN.any { compact.lowercase().contains(it) } ||
            MEDIA_FILE.containsMatchIn(compact)
        val del = DELETE_VERB.find(compact)?.value
        if (del != null && hasMedia) {
            val mark = SELECTION_COUNT.find(compact)?.value ?: SELECT_ALL.find(compact)?.value
            if (mark != null) return Verdict(Risk.DESTRUCTIVE_ACTION, "批量删除", listOf(mark, del))
        }
        val confirm = CONFIRM_DELETE_PHRASE.find(compact)?.value
        if (confirm != null && del != null) {
            return Verdict(Risk.DESTRUCTIVE_ACTION, "删除确认", listOf(confirm, del))
        }
        return null
    }

    /**
     * 检查当前界面树/窗口文本是风险控制提示还是敏感页面。
     * 风控提示优先返回；其次是不可逆删除页；敏感页用于提醒；普通页面返回 null。
     */
    fun inspect(screenText: String): Verdict? {
        if (screenText.isBlank()) return null
        val compact = screenText.replace(Regex("\\s+"), "")
        val riskHits = RISK_SELF_SUFFICIENT.filter { compact.contains(it) }.toMutableList()
        val markers = RISK_PROMPT_MARKERS.filter { compact.contains(it) }
        if (markers.isNotEmpty()) {
            for (k in RISK_NEEDS_CONTEXT) {
                if (compact.contains(k) && !riskHits.contains(k)) riskHits.add(k)
            }
        }
        if (riskHits.isNotEmpty()) return Verdict(Risk.RISK_CONTROL, "风险控制提示", riskHits)
        inspectDestructive(screenText)?.let { return it }
        for (rule in SENSITIVE_RULES) {
            val hits = rule.anyOf.filter { compact.contains(it) }
            if (hits.isNotEmpty()) return Verdict(Risk.SENSITIVE_PAGE, rule.label, hits)
        }
        // 钱包首页不一定出现“我的钱包”字样：零钱与充值/提现/零钱通/银行卡同时出现才判定为钱包页。
        if (compact.contains("零钱")) {
            val walletHint = listOf("充值", "提现", "零钱通", "银行卡").firstOrNull { compact.contains(it) }
            if (walletHint != null) return Verdict(Risk.SENSITIVE_PAGE, "钱包/零钱", listOf("零钱", walletHint))
        }
        return null
    }

    /** 只检测风险控制提示（用于需要“立即停手”的场景；敏感页不触发停手）。 */
    fun inspectRiskControl(screenText: String): Verdict? =
        inspect(screenText)?.takeIf { it.risk == Risk.RISK_CONTROL }

    /** 点击文字目标是否命中敏感操作词（如「转账」「收付款」「红包」）；命中返回该词。仅用于提示。 */
    fun sensitiveTarget(text: String): String? {
        if (text.isBlank()) return null
        val compact = text.replace(Regex("\\s+"), "")
        // 优先匹配更长的词（如「收付款」优先于「付款」），返回给模型/用户的命中词更准确。
        return SENSITIVE_TARGET_KEYWORDS.sortedByDescending { it.length }.firstOrNull { compact.contains(it) }
    }

    /** 给模型/用户看的一句话说明。 */
    fun notice(verdict: Verdict): String {
        val hits = verdict.matched.joinToString("、")
        return when (verdict.risk) {
            Risk.RISK_CONTROL ->
                "检测到风险控制提示（命中「$hits」）：请立即停止当前应用的自动操作，不要点击、不要重试、不要尝试绕过或换号；" +
                    "请用户在手机上手动查看并按应用提示处理。"
            Risk.SENSITIVE_PAGE ->
                "当前是敏感页面（${verdict.label}，命中「$hits」）：涉及支付/转账/红包/账单/登录/验证码的步骤请交给用户手动确认，不要自动完成。"
            Risk.DESTRUCTIVE_ACTION ->
                "应用端硬拦截：当前页面涉及批量删除/清空照片、视频或文件等不可逆操作（${verdict.label}，命中「$hits」），" +
                    "任何确认模式（包括全部放行）都禁止自动操作；请让用户本人在手机上手动完成，不要重试，也不要用其他工具绕过。"
        }
    }
}