// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/**
 * VITS fanchen-C（纯中文模型）的英文兜底：它的词典里没有任何英文词（tokens 只有注音），
 * 直接送进去英文会被跳过或读乱。现在默认合成引擎是 Kokoro 中英双语大模型（原生读英文，不走这里），
 * 只有切到 VITS 时才用本工具把拉丁字母片段转成中文近似读音：
 * - 常用词、缩写、品牌查 [DICT]（如 Vapor → 维珀、API → 诶批艾、OK → 欧克、Wi-Fi → 歪凡）；
 * - 其余单词按字母名称逐个读（A → 诶、B → 比 …）；
 * - 带点的缩写（U.S.A.）先去点再按缩写读；数字、中文与标点保持原样。
 */
object TtsLatin {
    private val dottedAcronym = Regex("\\b(?:[A-Za-z]\\.){2,}")
    private val word = Regex("[A-Za-z]+(?:['’\\-][A-Za-z]+)*")
    private const val MAX_SPELL_LETTERS = 20

    private val LETTERS: Map<Char, String> = mapOf(
        'a' to "诶", 'b' to "比", 'c' to "西", 'd' to "迪", 'e' to "伊", 'f' to "艾弗",
        'g' to "吉", 'h' to "艾尺", 'i' to "爱", 'j' to "杰", 'k' to "凯", 'l' to "艾勒",
        'm' to "艾姆", 'n' to "恩", 'o' to "欧", 'p' to "批", 'q' to "丘", 'r' to "阿尔",
        's' to "艾斯", 't' to "提", 'u' to "优", 'v' to "维", 'w' to "达不溜", 'x' to "艾克斯",
        'y' to "歪", 'z' to "贼",
    )

    /** 键一律小写；值直接是抹茶 / VITS 都能正常读的中文近似音。 */
    private val DICT: Map<String, String> = mapOf(
        // 日常口语
        "hello" to "哈喽", "hi" to "嗨", "hey" to "嘿", "bye" to "拜拜", "goodbye" to "古德拜",
        "ok" to "欧克", "okay" to "欧克", "yes" to "耶斯", "yeah" to "耶", "no" to "诺",
        "sorry" to "搜瑞", "thanks" to "三克斯", "thank" to "三克", "please" to "普利斯",
        "good" to "古德", "morning" to "猫宁", "night" to "奈特", "cool" to "酷", "nice" to "奈斯",
        "great" to "格瑞特", "wow" to "哇哦", "love" to "拉夫", "like" to "莱克", "baby" to "贝比",
        "happy" to "嗨皮", "birthday" to "波斯黛", "sweet" to "斯威特", "cute" to "丘特",
        "music" to "谬吉克", "song" to "桑", "game" to "给姆", "play" to "普雷", "start" to "斯塔特",
        "stop" to "斯道普", "wait" to "维特", "go" to "勾", "come" to "康姆", "home" to "轰姆",
        "time" to "泰姆", "today" to "图戴", "tomorrow" to "图猫柔", "one" to "万", "two" to "兔",
        "three" to "斯瑞", "four" to "佛", "five" to "法伊夫", "six" to "西克斯", "seven" to "塞文",
        "eight" to "诶特", "nine" to "奈恩", "ten" to "腾", "zero" to "泽柔", "world" to "沃尔德",
        // 设备与系统
        "android" to "安卓", "ios" to "艾欧艾斯", "mac" to "麦克", "macos" to "麦克欧艾斯",
        "windows" to "温豆斯", "linux" to "利纳克斯", "harmony" to "哈摩尼", "harmonyos" to "哈摩尼欧艾斯",
        "iphone" to "爱疯", "ipad" to "爱派", "airpods" to "艾尔剖兹", "pixel" to "匹克搜",
        "pro" to "普罗", "plus" to "普拉斯", "max" to "麦克斯", "mini" to "迷你", "lite" to "莱特",
        "ultra" to "优尔特拉", "vapor" to "维珀", "sherpa" to "社帕", "matcha" to "抹茶",
        // AI 与开发
        "ai" to "诶艾", "api" to "诶批艾", "app" to "艾普", "apps" to "艾普斯", "ui" to "优艾",
        "ux" to "优艾克斯", "os" to "欧艾斯", "pc" to "批西", "cpu" to "西批优", "gpu" to "吉批优",
        "ram" to "阮", "rom" to "若姆", "usb" to "优艾斯比", "wifi" to "歪凡", "wi-fi" to "歪凡",
        "bluetooth" to "布鲁图斯", "agent" to "诶真特", "agents" to "诶真特斯", "token" to "托肯",
        "tokens" to "托肯斯", "prompt" to "普朗普特", "context" to "康泰克斯特", "model" to "莫兜",
        "models" to "莫兜斯", "chat" to "柴特", "gpt" to "吉批提", "chatgpt" to "柴特吉批提",
        "llm" to "艾勒艾勒艾姆", "openai" to "欧盆诶艾", "claude" to "克劳德", "gemini" to "杰米奈",
        "deepseek" to "迪普西克", "copilot" to "科普莱特", "kotlin" to "科特林", "java" to "佳沃",
        "python" to "派森", "compose" to "康剖兹", "web" to "韦布", "webview" to "韦布维尤",
        "browser" to "布劳泽", "server" to "瑟沃", "client" to "克莱恩特", "http" to "艾尺提提批",
        "https" to "艾尺提提批艾斯", "url" to "优阿尔艾勒", "html" to "艾尺提艾姆艾勒",
        "css" to "西艾斯艾斯", "json" to "杰森", "xml" to "艾克斯艾姆艾勒", "sql" to "艾斯丘艾勒",
        "sdk" to "艾斯迪凯", "mcp" to "艾姆西批", "cdp" to "西迪批", "ide" to "艾迪伊",
        "git" to "吉特", "github" to "吉特哈布", "markdown" to "马克当", "readme" to "瑞德米",
        "bug" to "巴格", "debug" to "迪巴格", "vits" to "维提艾斯", "tts" to "提提艾斯",
        "asr" to "诶艾斯阿尔", "onnx" to "欧恩艾克斯", "logo" to "娄勾", "icon" to "艾康",
        // 文件与媒体
        "email" to "伊妹儿", "mail" to "妹儿", "file" to "法伊尔", "files" to "法伊尔斯",
        "code" to "寇德", "test" to "泰斯特", "demo" to "戴莫", "video" to "维迪欧", "image" to "伊蜜吉",
        "camera" to "卡梅拉", "phone" to "疯", "pdf" to "批迪艾弗", "png" to "批恩吉", "jpg" to "杰批吉",
        "zip" to "贼普", "mp3" to "艾姆批三", "mp4" to "艾姆批四", "vr" to "维艾尔", "ar" to "诶艾尔",
        "diy" to "迪艾歪", "gps" to "吉批艾斯",
        // 常见名词
        "coffee" to "咖啡", "panda" to "潘达", "kitty" to "凯蒂", "anime" to "阿尼梅",
    )

    /** 把一段文本里的拉丁字母片段转成中文近似读音；没有英文时原样返回。 */
    fun readable(text: String): String {
        if (text.none { it in 'a'..'z' || it in 'A'..'Z' }) return text
        // 先处理带点的缩写（U.S.A. → USA），避免点被逐字母读出。
        val withoutDotted = dottedAcronym.replace(text) { m -> m.value.replace(".", "") }
        return word.replace(withoutDotted) { m -> pronounce(m.value) }
    }

    private fun pronounce(raw: String): String {
        val lower = raw.lowercase().replace('’', '\'')
        DICT[lower]?.let { return it }
        // 连字符 / 撇号分词：逐段查表或按字母读。
        val parts = lower.split('-', '\'').filter { it.isNotEmpty() }
        if (parts.size > 1) {
            val out = StringBuilder()
            for (part in parts) {
                out.append(DICT[part] ?: spell(part))
            }
            return out.toString()
        }
        return spell(lower)
    }

    private fun spell(word: String): String {
        val letters = word.filter { it in 'a'..'z' }.take(MAX_SPELL_LETTERS)
        val out = StringBuilder(letters.length * 2)
        for (ch in letters) out.append(LETTERS[ch] ?: continue)
        return out.toString()
    }
}