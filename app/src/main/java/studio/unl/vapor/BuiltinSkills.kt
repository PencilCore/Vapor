// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.Skill

/** Skills shipped inside the app: found on demand via `tool_search` (keywords below), bodies loaded with `load_skill`. */
object BuiltinSkills {
    val shellCookbook = Skill(
        name = "shell-cookbook",
        description = "How to use the tiered shell runner (auto/Shizuku/Root/app) and common Android commands for settings, app management, files and diagnostics",
        keywords = listOf("shell", "命令", "命令行", "终端", "adb", "shizuku", "root", "系统命令", "cookbook"),
        body = """
            # Shell cookbook
            Tool: shell(command, tier?="auto", timeout_ms?=10000). Tiers:
            - auto: prefers Shizuku (ADB-level shell), then cached Root, then local app shell (few permissions).
            - shizuku: ADB shell uid 2000 (most pm/settings/cmd/dumpsys/screencap/screenrecord commands work). Needs Shizuku running and Vapor authorized.
            - root: full su shell. Needs Root granted.
            - app: local /system/bin/sh as the app's own uid; only sees app-private files and world-readable storage.
            Output is trimmed to the last lines and capped; dangerous commands (rm -rf /, mkfs, dd of=/dev, reboot, wipe, fastboot) are blocked.
            Prefer dedicated tools over raw shell when they exist: wifi_control, bluetooth_control, mobile_data_control, airplane_mode, force_stop_app, clear_app_data, uninstall_app, grant_permission, app_ops, file_list/file_search/file_read, screen_record, foreground_app, system_settings, shell is the fallback for anything else.
            Reading / tapping the real screen: ALWAYS use the foreground tool (action=ui to read the view tree, click_text / tap / swipe / text to act). Do NOT shell out to `uiautomator dump` and parse XML with python3/grep: the device usually has no python3, the dump file is often missing or stale, and it takes far more steps than foreground(action=ui).
            Common commands:
            - Installed packages: pm list packages -3 ; pm list packages | grep <kw> ; dumpsys package <pkg> | grep -E "versionName|firstInstallTime|lastUpdateTime"
            - Apps / activities: monkey -p <pkg> -c android.intent.category.LAUNCHER 1 ; cmd package resolve-activity --brief <pkg> ; dumpsys activity activities | grep -E "ResumedActivity|topResumedActivity"
            - Settings: settings get/put global|secure|system <key> ; settings list global | grep <key>
            - Connectivity: dumpsys connectivity | head -60 ; ip addr ; ip route ; ping -c 2 223.5.5.5
            - Wi-Fi: cmd wifi status ; cmd wifi list-scan-results ; cmd wifi list-networks
            - Battery / power: dumpsys battery ; dumpsys batterystats --charged | head -80 ; dumpsys power | grep -E "mScreenOn|Wakefulness|mHolding"
            - Display / UI: wm size ; wm density ; dumpsys window | grep -E "mCurrentFocus|mFocusedApp" ; uiautomator dump /sdcard/ui.xml
            - Storage: df -h ; du -sh /sdcard/Download/* 2>/dev/null | sort -h | tail -20
            - Media / files: ls -la /sdcard/Download ; find /sdcard/Download -iname "*.pdf" 2>/dev/null | head -20
            Common pitfalls (Android toybox, seen on real devices):
            - `find /sdcard -maxdepth 1 ...` may print nothing on toybox (even via adb); run find on a specific subdirectory (e.g. /sdcard/DCIM, /sdcard/Download) or use `ls -lR <dir>` / `ls <dir> | wc -l`.
            - There is no `/tmp`. Put temp files in the current terminal working directory (or /data/local/tmp for shell/root).
            - Text stats: `wc -m` = characters (UTF-8 code points), `wc -c` = bytes, `echo -n "some text" | md5sum` = md5 (md5sum exists at /system/bin/md5sum). To count a literal string without shell escaping bugs, write it to a file first (printf '%s' ...) and run wc -c / wc -m / md5sum on the file.
            - terminal runs as the app uid inside the app sandbox: it can always use its own working directory, but reading/writing /sdcard needs the user to grant All-files access in system settings. If a terminal command hits /sdcard permission denied, use the shell tool for /sdcard files (or omit cwd). Absolute cwd must already exist — run mkdir -p first.
            - Scripts: writing a *.sh file in /sdcard or the terminal working directory with cat > x.sh <<'EOF' and then running `sh x.sh` is allowed; its content is audited, so keep it clean (no base64 -d, eval, rm on /sdcard paths). Writing scripts to /data/local/tmp is still blocked.
            - /sdcard is case-insensitive (FUSE): `mv Report.TXT Report.txt` exits 0 but the name stays Report.TXT. To change only letter case, rename in two steps: `mv f.TXT tmp && mv tmp f.txt`.
            - Output paths: write files to the exact absolute path the user gave; never move the output into an input subfolder (e.g. /sdcard/.../d13_tags.txt is not /sdcard/.../d13/d13_tags.txt).
            - Airplane mode cuts the network and drops the cloud model connection. For an on→verify→off round trip call airplane_mode(action=on, hold_seconds=5): it confirms on, turns off automatically, waits for the network and returns both states. Omit hold_seconds only when the user wants airplane mode left on.
            - App ops / permissions: cmd appops get <pkg> ; pm grant <pkg> <permission> ; pm revoke <pkg> <permission>
            - Processes: ps -A | grep <kw> ; top -b -n 1 | head -20
            - Input injection (ADB only): input tap x y ; input swipe x1 y1 x2 y2 ; input keyevent KEYCODE_BACK
            Read the output before claiming success; if exit code is non-zero or the output says permission denied, report it and try a higher tier (if the user allows) or fall back to dedicated tools / UI actions.
            Not supported through shell: clearing notifications uses dismiss_notifications (not shell); system alarm apps expose no public API to list all alarms (alarm_list only reads the next one); silent install / uninstall of system apps and silent screenshots need higher privileges or specific ROM support.
            To "kill an app" use force_stop_app, to "clear cache/data" use clear_app_data (it wipes login state — confirm first), to "uninstall" use uninstall_app (confirm first).
        """.trimIndent(),
    )

    val clearNotifications = Skill(
        name = "clear-notifications",
        description = "Clear the notification shade: dismiss_notifications first, then UI fallback (open shade, read screen, tap Clear)",
        keywords = listOf("通知", "通知栏", "清除通知", "清通知", "notification", "notifications", "notification shade", "状态栏"),
        body = """
            # Clear notifications
            1. Call dismiss_notifications (all=true to clear everything, or app=<name> / contains=<keyword> to filter). Ongoing / foreground-service notifications are skipped by the system and reported back.
            2. If it reports a permission error (notification access is not enabled), tell the user to enable Notification access for Vapor in system settings (permission center → Notification access), or ask them to let you open the notification listener settings via global_action.
            3. If dismiss_notifications still fails or nothing was cleared and the user wants it done now: fallback with UI — global_action(action="notifications") to pull down the shade, read_screen to find the Clear all button (in a Chinese system UI it is labeled "清除"), click_text with the exact label shown on screen ("清除" or "Clear all"). If there are only a few notifications, swipe them away with swipe_screen.
            4. Do not reply "I don't have a tool to clear notifications" — you do. Only say you cannot if both the tool and UI fallback are blocked, and then state the exact missing permission.
        """.trimIndent(),
    )
    val dailyBrief = Skill(
        name = "daily-brief",
        description = "Give a short briefing that starts with the current local time",
        keywords = listOf("日报", "简报", "早报", "今日简报", "daily brief", "brief", "daily"),
        body = """
            # Daily brief
            1. Call get_time to get the user's local date and time.
            2. Answer in at most three short bullets in the user's language.
            3. Start with the current time; do not invent events or reminders.
        """.trimIndent(),
    )

    val bookkeeping = Skill(
        name = "bookkeeping",
        description = "Record expenses, weight and other entries: extract from quick notes or dictation using record types (tag templates)",
        keywords = listOf("记账", "记一笔", "支出", "收入", "花销", "开销", "账本", "账目", "体重", "记录", "记录类型", "expense", "expenses", "bookkeeping", "weight", "record"),
        body = """
            # Bookkeeping and records
            Records are structured entries stored under record types (tag templates) and shown in Library → Quick notes → Records. Records are NOT the knowledge base: knowledge-base documents (notes, files, links) are handled only with kb_list / kb_search / kb_read / kb_manage — never use kb_tag_create / kb_record to store or import documents or reference material into the knowledge base. Records and the local memory.md file (long-term notes about the user) live only on this device.
            Flash captures (three-finger swipe up saves the current screenshot and screen text) appear in Library → Quick notes; their structured records live in Records, not in memory.md and not in the knowledge base.
            1. Check existing record types with kb_tag_list. If none fits, create one with kb_tag_create (for example a weight type with fields weight and date). Use kb_tag_get for a type's full field spec.
            2. Use content that is actually available to you: what the user says in the conversation, or a quick note only when its text or note_id is already given (note_id appears on existing records from kb_entry_list as “来自闪记：…（note_id=…）”). There is no tool to read a quick note's full text — kb_search / kb_read only search knowledge-base documents, so never use them to look for flash captures, and never guess a note_id.
            3. Extract only information that actually appears in the content and call kb_record(tag, fields, note_id?). If one note contains several entries, call kb_record once per entry; never invent fields.
            4. If the user states an entry directly with no matching note, call kb_record directly (no note_id); only if the user asks to remember something long-term, update memory.md with memory_write.
            5. Query with kb_entry_list; for totals or breakdowns (how much was spent this month, share by category) use kb_aggregate (sum_field / group_by / filter_field / filter_value / from / to) instead of adding entries up yourself.
            6. Delete records with kb_entry_delete; remove things from memory.md with memory_write (pass the complete updated file).
            These records are private: use them only on this device.
        """.trimIndent(),
    )

    val usageCompare = Skill(
        name = "usage-compare",
        description = "Report token usage totals and compare them with another app's usage shown on screen",
        keywords = listOf("用量", "token 用量", "tokens", "token", "使用量", "用量对比", "对比用量", "usage compare", "compare"),
        body = """
            # Usage reporting and comparison
            1. For total or cumulative token usage, call vapor_get_usage (id=current for this conversation). vapor_get_usage reports persisted historical usage, not current context usage; use vapor_get_state for the current context.
            2. To compare with another app's token usage, do not say you cannot see the other app's data and do not ask the user for a screenshot or numbers: look it up yourself. Search list_apps(query=<app name>) for the full package name, open it with display(action="open_app", package=<full package>), read the screen with display(action="ui") (use display(action="screenshot") when text is missing or incomplete), find the conversation or usage page, read the numbers, then compare them with vapor_get_usage.
            3. Only if that app cannot be opened or truly has no such data, say so plainly.
        """.trimIndent(),
    )

    val providerSetup = Skill(
        name = "provider-setup",
        description = "Configure model providers and models: Vapor itself via vapor_manage_provider, or another app through its own UI",
        keywords = listOf("服务商", "模型服务", "模型配置", "配置模型", "接入模型", "api key", "apikey", "base_url", "provider", "providers", "provider setup"),
        body = """
            # Model provider setup
            1. First confirm which app the user wants to configure. If the target is Vapor itself or no other app is named, use vapor_manage_provider: do not tap the UI and never put studio.unl.vapor in the virtual display. If the user names another app, search list_apps for its full package name and configure it in that app's UI with display(action="open_app", package=<full package>); do not use the Vapor tool for it. English or pinyin words in the message may be app names; do not dismiss them as typos or filler.
            2. Inside Vapor, call vapor_manage_provider with action="list" to see the current state.
            3. Add a provider with action="add" (name + base_url + api_key, optional select=true to switch immediately).
            4. Update an existing provider's URL or key with update or fetch_models; if the API cannot be fetched, add a model manually with add_model.
            5. Switch models with vapor_update_settings(changes={"model":"<model id>"}).
            6. base_url must be an OpenAI-compatible address reachable from the phone (usually ends with /v1). For a local or LAN model, use the computer's LAN IP, never 127.0.0.1 or localhost.
        """.trimIndent(),
    )

    val usageCost = Skill(
        name = "usage-cost",
        description = "Estimate spend from token usage: read usage and configured prices, look up missing model prices by the model's provider or official vendor page, write them back, then summarise cost per model",
        keywords = listOf("费用", "花费", "成本", "价格", "定价", "计价", "计费", "token 费用", "花了多少钱", "usage cost", "price", "pricing", "cost"),
        body = """
            # Usage cost and pricing
            Goal: tell the user what their token usage cost, per model, and make the numbers reproducible in the app.
            1. Call vapor_get_usage for the totals and the per-model breakdown (id=current for this conversation only). Call vapor_get_prices for the prices already configured in Vapor and which models have none.
            2. For every model without a price, look it up by the provider it is actually used under — vapor_get_prices prints each provider's base URL, brand, type (official vendor / aggregator platform / unknown relay) and pricing-page link:
               - Official vendor API (OpenAI, Anthropic, Google, DeepSeek, Zhipu, Alibaba Cloud Bailian, Moonshot/Kimi, MiniMax, Volcano Ark / Doubao, xAI …): use that vendor's official pricing page.
               - Aggregator / hosting platform (OpenRouter, SiliconFlow, …): use that platform's own listed price for this model (OpenRouter links to the model page); the model's original vendor page is only a cross-check.
               - Unknown relay / custom gateway: there is no official page — use that site's own price list (its console / model list / /models API) and cross-check against the model's original vendor official page.
               Use web_fetch on the link from vapor_get_prices first; if it fails or lacks the model, web_search "<provider name> <exact model id> pricing". Match the exact model id (beware of similarly named models, context-length tiers, cached vs uncached, batch and peak/off-peak prices — take the standard pay-as-you-go price and note which tier you used) and do not silently mix currencies. Prefer the provider's own or the vendor's official page over blogs, news and third-party aggregators. Never guess a price.
            3. Before writing anything, show a short table: model, provider, tokens, price you found, source URL, and say prices may be outdated. Write each verified price with vapor_set_model_price (model, input, output, cache_read, cache_write, currency USD or CNY; leave cache prices out when the provider does not publish them). The user confirms each write; if a write is declined, keep going and just report that model as unpriced.
            4. Finish with a cost summary: per model (tokens, unit price, cost, share) and the total per currency, plus which models are still unpriced. Mention that the estimate uses the prices stored in Vapor and that the provider bill is authoritative.
            5. If nothing could be found for a model, say so plainly and point the user to Settings → model providers → edit model to fill it in by hand.
        """.trimIndent(),
    )

    fun all(): List<Skill> = listOf(dailyBrief, bookkeeping, usageCompare, providerSetup, usageCost, shellCookbook, clearNotifications)
}