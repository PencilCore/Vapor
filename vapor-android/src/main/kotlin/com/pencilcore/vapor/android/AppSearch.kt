// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.icu.text.Transliterator
import android.os.Build
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用名搜索增强：中文应用名除字面匹配外，还支持全拼、拼音首字母，以及应用名的简繁变体。
 * 拼音优先用系统 ICU（Android 10+），取不到时退化为字面与包名匹配。
 */
internal object AppSearch {
    private val hanLatin: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Han-Latin") }.getOrNull()
        } else {
            null
        }
    }

    private val hantToHans: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Traditional-Simplified") }.getOrNull()
        } else {
            null
        }
    }

    private val hansToHant: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Simplified-Traditional") }.getOrNull()
        } else {
            null
        }
    }

    private val termCache = ConcurrentHashMap<String, List<String>>()

    /**
     * 应用名字面量所属文字体系的变体：原词 + 简体 + 繁体（去重）。
     * 系统语言是繁体中文时，APK 返回的应用名可能是繁体（如「示例应用」→「示例應用」），
     * 用户/模型按简体搜索必须也能命中；反向同理。
     */
    fun scriptVariants(
        text: String,
        simplify: (String) -> String? = { hantToHans?.transliterate(it) },
        traditionalize: (String) -> String? = { hansToHant?.transliterate(it) },
    ): List<String> {
        if (text.none { isHan(it) }) return listOf(text)
        val result = LinkedHashSet<String>()
        result += text
        runCatching { simplify(text) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { result += it }
        runCatching { traditionalize(text) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { result += it }
        return result.toList()
    }

    /** 每个应用的额外搜索词：全拼、拼音首字母，以及应用名的简/繁体字面变体。 */
    fun terms(label: String, pkg: String): List<String> =
        termCache.getOrPut("$label\u0000$pkg") {
            val variants = scriptVariants(label)
            buildList {
                addAll(variants)
                for (variant in variants) addAll(pinyinTerms(variant))
            }.distinct()
        }

    private fun isHan(ch: Char): Boolean =
        ch.code in 0x3400..0x4DBF || ch.code in 0x4E00..0x9FFF || ch.code in 0xF900..0xFAFF

    /**
     * 全拼 + 首字母：中文按音节取首字母，英文/数字原样保留。
     * 例：「星图」→ xingtu / xt，「星图音乐」→ xingtu yinyue / xtyy。
     */
    fun pinyinTerms(
        label: String,
        transliterate: (String) -> String? = { hanLatin?.transliterate(it) },
    ): List<String> {
        if (label.none { isHan(it) }) return emptyList()
        val full = StringBuilder()
        val initials = StringBuilder()
        var index = 0
        while (index < label.length) {
            if (isHan(label[index])) {
                var end = index
                while (end < label.length && isHan(label[end])) end++
                val raw = transliterate(label.substring(index, end)) ?: return emptyList()
                val tokens = raw.trim().split(Regex("\\s+"))
                    .map { DeviceLogic.normalizeAppTerm(it) }
                    .filter { it.isNotEmpty() }
                if (tokens.isEmpty()) return emptyList()
                full.append(tokens.joinToString(""))
                for (token in tokens) initials.append(token.first())
                index = end
            } else {
                var end = index
                while (end < label.length && !isHan(label[end])) end++
                val ascii = label.substring(index, end).lowercase(Locale.ROOT)
                    .filter { it in 'a'..'z' || it in '0'..'9' }
                if (ascii.isNotEmpty()) {
                    full.append(ascii)
                    initials.append(ascii)
                }
                index = end
            }
        }
        val result = ArrayList<String>(2)
        val fullText = full.toString()
        val initialText = initials.toString()
        if (fullText.isNotEmpty()) result += fullText
        if (initialText.isNotEmpty() && initialText != fullText) result += initialText
        return result
    }

}

/** 把“应用名/拼音/包名”统一解析到可启动应用，供 list_apps、open_app、display 共用。 */
object AppResolver {
    /** 所有有启动入口的应用：包名 -> 应用名。 */
    fun launcherApps(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        val unique = LinkedHashMap<String, String>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (unique.containsKey(pkg)) continue
            unique[pkg] = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
        }
        return unique.map { (pkg, label) -> pkg to label }
    }

    fun extraTerms(apps: List<Pair<String, String>>): Map<String, List<String>> =
        apps.associate { (pkg, label) -> pkg to AppSearch.terms(label, pkg) }

    /**
     * 包名 → 启动器里的应用名（没在索引里或取不到时返回 null）。
     * 供学习录制等场景在 getApplicationInfo 因 ROM 包可见性限制拿不到应用名时兜底，
     * 避免直接把 com.xxx 包名当成应用名显示给用户。
     */
    fun labelForPackage(context: Context, pkg: String): String? {
        if (pkg.isBlank()) return null
        val idx = runCatching { snapshot(context) }.getOrNull() ?: return null
        return idx.apps.firstOrNull { it.first == pkg }?.second?.takeIf { it.isNotBlank() }
    }

    /** 当前系统桌面（Home）的包名集合：学习录制里按 Home 键 / 桌面中转的操作不计入步骤。 */
    fun homePackages(context: Context): Set<String> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        val pkgs = LinkedHashSet<String>()
        for (info in resolved) info.activityInfo?.packageName?.takeIf { it.isNotBlank() }?.let { pkgs += it }
        return pkgs
    }

    // ---- 预存索引：应用列表 + 拼音/别名 + 归一化比较键 ----
    // 以前每次 list_apps / lookup 都要重新 queryIntentActivities + loadLabel（逐应用 IPC），
    // 再对每个应用跑 ICU 拼音转写和 NFD 归一化，模型一搜就要等好几百毫秒甚至更久。
    // 现在启动时后台预建一次，结果同时落盘（下次冷启动先读盘、后台再刷新），
    // 安装/卸载/更新应用时通过广播失效并重建，搜索本身只剩纯内存字符串比较。

    private const val DISK_NAME = "vapor_app_index_v1.tsv"
    private const val MEMORY_TTL_MS = 5 * 60_000L
    private const val DISK_MAX_AGE_MS = 24 * 60 * 60_000L

    private class NormalizedApp(
        val pkg: String,
        val label: String,
        val lowerLabel: String,
        val lowerPkg: String,
        val lastSegment: String,
        val terms: List<String>,
        val sortKey: String,
    )

    private class AppIndex(
        val apps: List<Pair<String, String>>,
        val extraTerms: Map<String, List<String>>,
        val normalized: List<NormalizedApp>,
    )

    @Volatile private var index: AppIndex? = null
    @Volatile private var loadedAt = 0L
    @Volatile private var generation = 0
    @Volatile private var warming = false
    @Volatile private var watcherInstalled = false
    private val lock = Any()

    /** 进程启动时调用：后台预建索引并监听应用增删改，让模型第一次搜应用就是内存命中。 */
    fun install(context: Context) {
        val app = context.applicationContext ?: context
        prewarm(app)
        if (watcherInstalled) return
        synchronized(lock) {
            if (watcherInstalled) return
            watcherInstalled = true
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            runCatching {
                app.registerReceiver(object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, intent: Intent?) {
                        onPackagesChanged(app)
                    }
                }, filter)
            }
        }
    }

    /** 后台预建/刷新索引；已有预热在进行时直接跳过。 */
    fun prewarm(context: Context) {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            if (warming) return
            warming = true
        }
        val gen = generation
        Thread({
            try {
                // 磁盘里已有旧索引时先让搜索有数据可用，再后台重新扫描刷新。
                synchronized(lock) {
                    if (index == null) {
                        readDisk(app)?.let { disk ->
                            index = disk
                            loadedAt = System.currentTimeMillis()
                        }
                    }
                }
                val fresh = buildIndex(app)
                synchronized(lock) {
                    if (gen == generation) {
                        index = fresh
                        loadedAt = System.currentTimeMillis()
                        runCatching { writeDisk(app, fresh) }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                synchronized(lock) { warming = false }
                // 预热期间应用包又变了：立刻按最新状态再建一次，避免留下空索引。
                if (gen != generation) prewarm(app)
            }
        }, "vapor-app-index").apply {
            isDaemon = true
            start()
        }
    }

    /** 应用包变化（安装/卸载/更新/组件变更）：失效缓存并后台重建。 */
    fun onPackagesChanged(context: Context) {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            generation++
            index = null
            loadedAt = 0L
        }
        prewarm(app)
    }

    private fun snapshot(context: Context): AppIndex {
        val now = System.currentTimeMillis()
        index?.let { if (now - loadedAt < MEMORY_TTL_MS) return it }
        synchronized(lock) {
            val cur = index
            val t = System.currentTimeMillis()
            if (cur != null && t - loadedAt < MEMORY_TTL_MS) return cur
            if (cur == null) {
                readDisk(context)?.let { disk ->
                    index = disk
                    loadedAt = t
                    prewarm(context)
                    return disk
                }
            }
            val fresh = buildIndex(context)
            index = fresh
            loadedAt = System.currentTimeMillis()
            runCatching { writeDisk(context, fresh) }
            return fresh
        }
    }

    private fun buildIndex(context: Context): AppIndex =
        buildIndexFrom(launcherApps(context), null)

    private fun buildIndexFrom(
        apps: List<Pair<String, String>>,
        cachedTerms: Map<String, List<String>>?,
    ): AppIndex {
        val termsMap = if (cachedTerms != null) cachedTerms else extraTerms(apps)
        val normalized = apps.map { (pkg, label) ->
            NormalizedApp(
                pkg = pkg,
                label = label,
                lowerLabel = DeviceLogic.normalizeAppTerm(label),
                lowerPkg = DeviceLogic.normalizeAppTerm(pkg),
                lastSegment = DeviceLogic.normalizeAppTerm(pkg.substringAfterLast('.')),
                terms = termsMap[pkg].orEmpty().map { DeviceLogic.normalizeAppTerm(it) }.filter { it.isNotEmpty() },
                sortKey = label.lowercase(Locale.ROOT),
            )
        }
        return AppIndex(apps, termsMap, normalized)
    }

    private fun writeDisk(context: Context, idx: AppIndex) {
        val dir = context.filesDir ?: return
        val file = File(dir, DISK_NAME)
        val tmp = File(dir, "$DISK_NAME.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("#v1\n")
            for ((pkg, label) in idx.apps) {
                val terms = idx.extraTerms[pkg].orEmpty().joinToString("\u0001") { it.sanitizedField() }
                w.write("${pkg.sanitizedField()}\t${label.sanitizedField()}\t$terms\n")
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun readDisk(context: Context): AppIndex? {
        val dir = context.filesDir ?: return null
        val file = File(dir, DISK_NAME)
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > DISK_MAX_AGE_MS) return null
        return runCatching {
            val apps = ArrayList<Pair<String, String>>()
            val terms = HashMap<String, List<String>>()
            file.forEachLine(Charsets.UTF_8) { line ->
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                val parts = line.split('\t')
                if (parts.size < 3) return@forEachLine
                val pkg = parts[0]
                if (pkg.isEmpty()) return@forEachLine
                apps += pkg to parts[1]
                terms[pkg] = if (parts[2].isEmpty()) emptyList() else parts[2].split('\u0001').filter { it.isNotEmpty() }
            }
            if (apps.isEmpty()) null else buildIndexFrom(apps, terms)
        }.getOrNull()
    }

    private fun String.sanitizedField(): String = replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun search(context: Context, query: String): List<Pair<String, String>> {
        val needle = DeviceLogic.normalizeAppTerm(query)
        if (needle.isEmpty()) return emptyList()
        val idx = snapshot(context)
        val scored = ArrayList<Triple<Int, String, Pair<String, String>>>(8)
        for (app in idx.normalized) {
            val score = when {
                app.lowerLabel == needle || app.lowerPkg == needle || app.terms.any { it == needle } -> 0
                app.lowerLabel.startsWith(needle) || app.terms.any { it.startsWith(needle) } -> 1
                app.lowerPkg.startsWith(needle) || app.lastSegment.startsWith(needle) -> 2
                app.lowerLabel.contains(needle) || app.terms.any { it.contains(needle) } -> 3
                app.lowerPkg.contains(needle) -> 4
                else -> continue
            }
            scored += Triple(score, app.sortKey, app.label to app.pkg)
        }
        return scored.sortedWith(
            compareBy<Triple<Int, String, Pair<String, String>>> { it.first }
                .thenBy { it.second }
                .thenBy { it.third.first },
        ).map { it.third }
    }

    /** 应用目标解析结果：唯一的可启动应用、多个候选（拒绝替模型猜），或未找到。 */
    sealed interface Lookup {
        data class Found(val pkg: String, val label: String) : Lookup
        data class Ambiguous(val candidates: List<Pair<String, String>>) : Lookup
        data object NotFound : Lookup
    }

    private const val MAX_AMBIGUOUS_CANDIDATES = 6

    /**
     * 包名或应用名/拼音 → 应用。包名能直接启动时直接返回，不再走搜索；
     * 应用名/拼音只有唯一匹配才返回 [Lookup.Found]，匹配到多个时返回候选列表——
     * 同一个词可能对应多个 App（同名词可能对应主应用、衍生版或分身），
     * 不能按排序第一硬猜一个，必须先让模型看到候选、用完整包名重试。
     */
    fun lookup(context: Context, target: String): Lookup {
        val raw = target.trim()
        if (raw.isEmpty()) return Lookup.NotFound
        val pm = context.packageManager
        if (runCatching { pm.getLaunchIntentForPackage(raw) }.getOrNull() != null) {
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(raw, 0)).toString()
            }.getOrDefault(raw)
            return Lookup.Found(raw, label)
        }
        val matches = search(context, raw)
        if (matches.isEmpty()) return Lookup.NotFound
        if (matches.size > 1) {
            // 精确同名（如「示例应用」vs「示例应用专业版」）优先；只有唯一精确匹配才直接打开，
            // 避免模型为了重试多花一轮；同名分身/双开仍按多候选处理。
            val needle = DeviceLogic.normalizeAppTerm(raw)
            val exact = matches.filter { (label, _) -> DeviceLogic.normalizeAppTerm(label) == needle }
            if (exact.size == 1) {
                val (label, pkg) = exact.first()
                return Lookup.Found(pkg, label)
            }
            return Lookup.Ambiguous(matches.take(MAX_AMBIGUOUS_CANDIDATES))
        }
        val (pkg, label) = matches.first()
        return Lookup.Found(pkg, label)
    }

    data class AppMention(val pkg: String, val label: String)

    /**
     * 在用户的一句话里找「提到了哪个应用」（按应用名/别名/拼音，用已预热的索引做纯内存匹配）：
     * 供任务分诊在模型开口前把「应用名 → 包名」预解析出来，让模型第一步直接 display(open_app, package=…)，
     * 省掉一次 list_apps 往返。多个应用都被提到（或别名误命中）时按命中词长度倒序返回，调用方只在唯一命中时使用。
     */
    fun mentionedApps(context: Context, text: String): List<AppMention> {
        val needle = DeviceLogic.normalizeAppTerm(text)
        if (needle.isEmpty()) return emptyList()
        val idx = snapshot(context)
        val hits = ArrayList<Triple<Int, String, String>>()
        for (app in idx.normalized) {
            var best = 0
            if (app.lowerLabel.length >= 2 && needle.contains(app.lowerLabel)) best = app.lowerLabel.length
            for (term in app.terms) {
                if (term.length >= 2 && needle.contains(term)) best = maxOf(best, term.length)
            }
            if (best > 0) hits += Triple(best, app.label, app.pkg)
        }
        return hits.sortedByDescending { it.first }.map { AppMention(it.third, it.second) }
    }

    fun ambiguousMessage(input: String, lookup: Lookup.Ambiguous): String = buildString {
        append("「$input」匹配到多个应用，未打开。直接从下面选完整包名再调用 open_app，不要再调 list_apps：\n")
        append(lookup.candidates.joinToString("\n") { "  - ${it.second} | ${it.first}" })
    }
}