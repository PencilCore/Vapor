// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 屏幕操作能力（display 虚拟屏 / foreground 真实主屏）的统一提示词。
 *
 * 结构参考 AutoGLM 手机操作 prompt 的组织方式独立撰写：先总则，再坐标系，再逐个动作说明用途与参数，
 * 最后是一组编号的「规则」（切错页先返回、加载最多等三次、滑动失败调起点/反向、点不生效先等再调点再放弃、
 * 不在同一处打转、开始前确认目标 App、结束前检查完整性等）。
 *
 * 约定：
 * - 坐标系只在这里说一次：屏幕像素坐标（原点左上角）；给模型的读屏图与屏幕原分辨率 1:1（绝不缩放），
 *   所以读屏图像素 = 屏幕像素，界面树坐标本来就是屏幕像素，不用模型做任何换算；
 * - 不告诉模型「需要换算屏幕坐标」：模型照抄界面树坐标，或直接给目标在截图里的像素位置，屏幕坐标换算全部由 Vapor 完成；
 * - 动态结果里的说明只保留当次状态必须知道的信息（例如界面树为空 → 直接看附图）。
 */
internal object ScreenOperationPrompts {

    /** 总则：每步先看当前画面，选一个动作，动作完成后运行时自动返回新画面。 */
    const val LOOP =
        "Screen loop: read the current screen state, choose ONE action, then the runtime automatically returns the new screen state."

    /** 坐标系只说一次：屏幕原始像素（与附图 1:1，绝不缩放），原点左上角；换算由 Vapor 做，不交给模型。 */
    const val COORDINATES =
        "Coordinates: screen pixels — the attached screenshot is the full screen 1:1 (never downscaled), so its pixels ARE the screen's pixels: " +
            "origin top-left (0,0), x right, y down, range 0..width-1 × 0..height-1 (the UI-tree header states the screen size, e.g. 1080x2376). " +
            "UI-tree coordinates are already screen pixels — pass them as they are; for a target on the screenshot, give its pixel position directly. " +
            "Vapor maps them to the real touch point. (Text-only models: same screen pixels.)"

    /** 界面树为空（无内容节点）但附了画面时的统一提示：直接看图，不要再重试树。 */
    const val EMPTY_TREE_NOTE =
        "界面树为空（本页没有可读节点，可能是自绘/WebView/游戏界面），已附当前画面：直接按截图判断并操作，无需重试界面树。"

    /** 视觉模型随图附带的统一说明（坐标系就是屏幕/这张截图的像素坐标；不教模型换算，不写「无需再调用 screenshot」这类绝对禁令）。 */
    const val VISION_ATTACH_NOTE =
        "已附带当前画面（与屏幕原分辨率 1:1），直接据此操作。坐标就用屏幕/这张截图的像素坐标（原点左上角，有效范围与截图尺寸一致）：界面树坐标可直接照抄；按图找目标时直接给它在图上的像素位置即可，Vapor 会自动换算到屏幕实际位置。"

    /** display（虚拟屏）的动作表：每个动作一行，写清用途与关键参数，对应 AutoGLM 的「操作指令及其作用」。 */
    const val DISPLAY_ACTIONS =
        "Actions:\n" +
            "- open_app(package, user_id?, orientation?) — launch the app on a background virtual display; returns display_id and the first UI tree.\n" +
            "- ui — read the screen: UI tree with node coordinates (plus a screenshot for vision models).\n" +
            "- tap(x, y, duration_ms?) / double_tap(x, y, interval_ms?) / long_press(x, y, duration_ms?) — tap, double-tap or hold a point. Use double_tap directly — two tap calls are too slow.\n" +
            "- swipe(x1, y1, x2, y2, duration_ms?) — drag: scroll, switch pages. Finger up (y2<y1) shows content below, finger down shows above; start inside the content area, not on the bar or edge.\n" +
            "- text(text) — type into the focused field (tap it first); text appends to the grabbed field.\n" +
            "- capture_input(x?,y?) — grab the focused field or input at (x,y), returning its bounds, hint and current text.\n" +
            "- delete(count?, clear_all?) — delete removes count chars or clear_all; text and delete read the field back to confirm the change.\n" +
            "- key(key_code) — 4=BACK, 3=HOME, 66=ENTER, 67=DEL.\n" +
            "- screenshot() — save a full-resolution screenshot to the image directory and attach it for the user; not a way to look at the screen (text-only models get no image).\n" +
            "- sequence(steps) — run consecutive actions in one call; returns only the final UI tree plus one line per step.\n" +
            "- list / recall / close / restart / rotate(orientation?) — display management. Call help for the full manual (scrolling, locked screen, auto-recovery, slots, errors)."

    /** display 动作后的自动检查与凭据规则（对应 AutoGLM 每个动作后面的「完成后自动收到结果状态」）。 */
    const val DISPLAY_AFTER_ACTION =
        "After tap/double_tap/long_press/swipe/text/delete/key the runtime auto-checks the UI and waits for it to settle: if it changed, the settled UI tree (full tree after page switches; a fresh screenshot too for vision models) is attached — use it next. " +
            "If the tree is unchanged but the frame changed, the reply says so — check the screenshot. If neither changed, the previous tree and coordinates still apply. " +
            "settled=false means still loading/switching: wait before acting. ui or screenshot issues a coordinate token good for 3 minutes and one coordinate action (missing/expired → STALE_SNAPSHOT: observe again). " +
            "Omit display_id for the most recent display. Never observe twice without acting; an unchanged ui is final."

    /**
     * 编号的屏幕操作规则（AutoGLM 的「必须遵循的规则」的 Vapor 版）：
     * 参数 [back] 是当前工具返回上一页的动作写法（display 用 key_code 4 / foreground 用 back）。
     */
    fun rules(back: String): String = "Rules — follow these:\n" +
        "1. Check the current app first: if it is not the target app, open it or go back.\n" +
        "2. Wrong page: press back ($back); if nothing changes, tap the top-left back arrow or top-right ×.\n" +
        "3. Not loaded: wait and look again at most 3 times, then back out and re-enter; on a network error tap reload.\n" +
        "4. Target not visible: swipe to find it; keep swiping the same way on long lists; relax inexact filters.\n" +
        "5. Verify the last action worked. Tap did nothing: wait → adjust the point → retry → else skip. Swipe did nothing: start inside the content area, swipe farther or reverse; else skip.\n" +
        "6. Don't loop: never repeat a no-op or re-scan the same screen; switch approach or report the blocker.\n" +
        "7. Never pay or transfer; login, captcha, biometrics, permission grants and risk-control notices belong to the user — stop and hand over.\n" +
        "8. Before finishing, check the task is complete and correct; fix anything missed, wrong or duplicated. If a shown count/total exceeds what you've actually read (other tabs/filters, more pages), open them or keep swiping until it matches or the content ends; never pass a total off as fully read — say plainly what you couldn't read."

    /** display 常驻工具描述（≤4300 字符，由 DeviceToolSchemaAuditTest 守门）。 */
    fun displayDescription(vaporPackage: String): String = buildString {
        append(
            "Operate real apps on a background virtual display. Phone operating rules in the system prompt decide when to use this tool instead of foreground: " +
                "in virtual or auto tendency it is the default for third-party app work (a task that clearly belongs to a specific installed app: do it inside that app here instead of a browser or shell); " +
                "in foreground tendency it is only a fallback when foreground cannot finish.\n",
        )
        append(COORDINATES).append("\n")
        append(DISPLAY_ACTIONS).append("\n")
        append(DISPLAY_AFTER_ACTION).append("\n")
        append("Input: a field's hint/placeholder (提示「…」) is NOT entered content — never delete a placeholder; an empty field showing one is reported empty (当前为空).\n")
        append("Safety: human-like delays, sensitive-page cautions and risk-control stops apply to every app — on a risk-control notice stop and hand over. " +
            "Vapor never runs on a virtual display: use vapor_* tools, or foreground(open_app, package=\"").append(vaporPackage).append("\") to show it.\n")
        append(rules("key_code 4"))
    }

    /** foreground（真实主屏）的动作表。 */
    const val FOREGROUND_ACTIONS =
        "Actions:\n" +
            "- open_app(package) — bring the app to the real main-screen foreground and keep operating it there; use it when the user says \"bring it to the front / present it\". display present/takeover is user-only and not callable by the model.\n" +
            "- ui — read the main screen: the UI tree (text, labels, node coordinates); vision models also get a screenshot. status reports foreground package, lock state and screen size.\n" +
            "- screenshot — vision models only: the full screen at native resolution (never downscaled) plus a compact UI tree read at the same moment. A text-only model cannot see it — use ui instead. " +
            "To take and save a screenshot for the user (any model), call the screenshot tool with source=\"foreground\".\n" +
            "- tap(x,y) / double_tap(x,y,interval_ms?) / long_press(x,y,duration_ms?) — tap, double-tap or hold a point. Use double_tap directly: two separate taps are far slower than the system 300ms double-tap window.\n" +
            "- click_text(text, exact?, index?) — click a control by its visible text instead of coordinates.\n" +
            "- swipe(x1,y1,x2,y2,duration_ms?,edge?) — drag; start a sidebar/drawer swipe with edge=left|right|top|bottom.\n" +
            "- text(text) / clear / delete — tap an input field first to focus it, then type or clear it.\n" +
            "- key(key_code) / back / home / recents / notifications / quick_settings — system keys and navigation."

    /** foreground 动作后的自动检查与观察凭据规则。 */
    const val FOREGROUND_AFTER_ACTION =
        "After tap/double_tap/long_press/swipe/click_text/text/clear/delete the runtime auto-checks the main screen and reports whether the UI changed: " +
            "if it did, the post-action UI tree (and a reading image for vision models) is attached — act on it directly, don't call ui just to confirm; " +
            "if nothing changed, the previous tree and coordinates remain valid. ui or screenshot records an observation token (foreground package + lock state + screen size + tree digest) valid 3 minutes; " +
            "actions return STALE_SNAPSHOT when the app, lock state or screen size changed or the token expired — read ui again. " +
            "open_app / home / recents / notifications / quick_settings invalidate the token. Vision-capable models always get BOTH the UI tree and a full-resolution screen image (never downscaled) with every screen read."

    /** foreground 描述的总装（规则列表由函数生成，因此单独提供函数给 ForegroundTools 使用）。 */
    fun foregroundDescription(): String = buildString {
        append(
            "Operate apps on the real main-screen foreground (what the user actually sees). The \"Phone operating rules\" in the system prompt decide when to use this tool instead of display: " +
                "when screen tendency is foreground, this is the primary tool for all app work — do not call display for app work unless foreground fails; " +
                "otherwise use it only when the user explicitly asks for the main screen or display is unavailable as the error says. " +
                "Vapor itself cannot be operated with foreground: use vapor_* tools to change Vapor; foreground(open_app, package=<Vapor's package>) brings Vapor to the main screen.\n",
        )
        append(LOOP).append("\n")
        append(COORDINATES).append("\n")
        append(FOREGROUND_ACTIONS).append("\n")
        append(FOREGROUND_AFTER_ACTION).append("\n")
        append("Safety: agent actions get human-like delays. Sensitive pages (payment/transfer/red packet/wallet/bill detail/login/authorization/verification) return a caution note — hand them to the user for confirmation or manual completion. " +
            "On a real risk-control notice stop immediately, hand over, never retry or bypass. Never automate payments.\n")
        append(rules("back"))
    }

    /** display(action="help") 返回的完整手册（按 AutoGLM 的顺序：总则 → 坐标 → 动作 → 状态说明 → 规则）。 */
    val DISPLAY_HELP_TEXT: String = """
        display — full manual

        ${LOOP}

        ${COORDINATES} Screenshots are always sent at the screen's native resolution, so the coordinate scale never changes.

        Actions:
        - open_app(package, user_id?, orientation?) — launch the target app on a background virtual display (faster than navigating from the home screen) and return display_id plus the first UI tree. orientation="landscape"|"portrait" creates the display in that shape and remembers it as the app's preferred orientation (omit to reuse the remembered one, or follow the main screen's shape).
        - ui — read the screen: the UI tree (text, labels, node coordinates); vision models also get a screenshot.
        - screenshot() — save the frame at original resolution as an image in the app's image directory (filesDir/images/) and attach it to this reply for the user to see; call it ONLY when the user asks for a screenshot or to see the virtual screen. It is not a way to look at the screen: text-only models get no image (use ui to read). Vision models get the same full-resolution frame (never downscaled), so the UI tree and tap/swipe coordinates are plain screen pixels. BLACK_FRAME is reported for black frames. The result includes a compacted UI tree read at the same moment.
        - capture_input(x?,y?) — grab the focused input field, or the input field at (x,y); returns its bounds, hint and current text.
        - tap(x, y, duration_ms?) — tap a point: buttons, list items, tabs, any clickable element.
        - double_tap(x, y, interval_ms?) — two quick taps at one point (zoom, like, play/pause); never emulate it with two tap calls — they are far slower than the system 300ms double-tap window.
        - long_press(x, y, duration_ms?) — hold a point: context menus, text selection, multi-select. Default 650ms.
        - swipe(x1, y1, x2, y2, duration_ms?) — drag from start to end: scroll, switch pages, pull down the shade. Finger up (y2<y1) shows content below; finger down (y2>y1) shows content above. Duration is adjusted for natural movement.
        - text(text) — type into the focused/grabbed field (tap the field first); text appends to the grabbed field.
        - delete(count?, clear_all?) — delete characters from the focused field (count default 1, max 300) or clear it entirely; text and delete both read the field back and report honestly if nothing changed.
        - key(key_code) — system key: 4=BACK, 3=HOME, 66=ENTER, 67=DEL.
        - sequence(steps) — independent consecutive actions in one call; see sequence(steps) below.
        - restart(display_id?/package?) — relaunch the app on a fresh display; returns the new display_id and initial tree.
        - rotate(orientation?) — switch the display to landscape/portrait (omit to toggle) in place: the app keeps running; old tree and coordinates are void.
        - list / recall / close — list displays, recall a handed-over app, close a display.
        - help — this manual.

        After each action: tap/double_tap/long_press/swipe/text/delete/key auto-checks the UI and waits for it to settle (two matching reads with no loading/progress indicator). When the structure changed, the post-action UI tree is attached in the same format as ui — full tree after app/window/dialog switches or unsettled reads, delta only when staying on the same settled page; when the tree is unchanged but the frame changed (self-drawn control, selected state, animation), the reply says so and you must check the attached screenshot; when neither changed, the previous tree and coordinates remain valid (the token is renewed). If the reply says the page is still loading/switching (settled=false), do not act on the transient tree — wait or observe again. Vision-capable models get BOTH the UI tree and a fresh screenshot with every action result (changed or not); intermediate sequence steps carry no image. Re-observe only when the tool asks or the screen is unreadable; do not call ui just to confirm an action.

        Observation & coordinate tokens: ui or screenshot issues a coordinate token valid for 3 minutes and consumed by one coordinate action; missing or expired → STALE_SNAPSHOT, observe again. Omit display_id to use the most recently used display; if you pass package=xxx without display_id, the action is resolved only against that app's own display (it never silently falls back to another app's display). Never observe twice in a row without acting: a repeated unchanged ui is rejected as a loop.

        Vision: the UI tree is the primary source for text, labels and coordinates. For vision-capable models every screen observation comes with BOTH the UI tree and a reading image of the screen at native resolution (1:1, never downscaled); the UI tree and tap/swipe inputs are plain screen pixels (e.g. 1080x2376).

        Input & placeholders: an input field's hint/placeholder (提示「…」 in the tree) is NOT entered content. Some controls report the placeholder as the field's text; it is normalized away — the field is reported as empty (当前为空) and readback treats placeholder-only as empty. Never copy a placeholder into text and never try to delete one — tap the field and call text directly. Check the readback line after text/delete: UNCHANGED means the input was dropped (tap the field again, use another field, or capture_input to re-grab).

        Scrolling: swipe inside the content area (e.g. center x, from ~72% of the height to ~30%); never start on the bottom navigation/tab bar or screen edge — it swallows the swipe. On a long list keep swiping the same direction until the content stops changing. If it still doesn't move, you may be at the end — swipe the other way.

        Locked screen: while the phone is locked the virtual display keeps working. System keys (power/volume/camera) return KEY_NOT_ALLOWED.

        Restart & shell screen: restart relaunches a dead, blank or frozen app (HOST_DEAD / NO_FRAME / windowCount 0) on a fresh display and returns the new display_id plus the initial UI tree. Shell screen (window exists but the tree has only the window line, no content nodes, no valid frame): restart once — if it is still a shell, fall back to foreground(action="open_app", package=...) or tell the user; repeated fruitless auto-restarts stop automatically ([自动重启熔断] notice). After any restart the old display_id, tree and coordinates are void.

        Stuck auto-recovery (automatic, nothing to call): 2 consecutive no-change actions → the runtime resets observation state and re-sends the FULL UI tree (plus a fresh screenshot for vision models) under a [卡住自动重置] notice. Ordinary no-change actions NEVER auto-restart the app — a tap may simply be on an already-selected control, a non-interactive area or a still-loading page, and restarting would lose the current page. Only observation failures (blank/shell screen, no frame) use the separate restart guard. After such a notice the old tree/coordinates are void — re-plan from the new attachment; call restart yourself only if the app is truly dead or blank.

        Orientation: open_app(orientation=...) or rotate(orientation?) switches the display in place (resized, app not restarted, task state kept); the old tree, tokens and screenshots are void — act on the fresh tree rotate returns. Apps with a fixed orientation may stay letterboxed.

        Handed over to the main screen: if the app was handed to the main screen (or still has a task on the real main screen even without a handover record), ui/screenshot/tap/swipe/text/delete/key/open_app auto-recall it to a new virtual display and report the new display_id; APP_MOVED_TO_MAIN means the app moved to the main screen (use recall). When a package is passed without display_id, only that app is recalled/operated, never another handed-over app. If the original main task no longer exists and the app had to be relaunched fresh, the action is not executed on stale coordinates — you get the fresh tree and must re-plan.

        sequence(steps): send independent consecutive actions (e.g. tap input → text → tap send) in one call: runs in order, waiting for the UI to settle after each step, and returns ONLY the final UI tree plus a one-line summary per step. It stops at the first failure, guard error, risk-control notice, unmet expect, no-change coordinate step (unless allow_no_change=true), still-loading page (settled=false; remaining steps are NOT run), or app/window/dialog switch (returns the new screen; subsequent steps run only if this step's expect matched or continue_on_page_change=true). A trailing wait (or wait-only sequence) re-observes after waiting and returns the post-wait tree. Coordinates in steps MUST come from the current UI tree. Put expect on key checkpoints when the screen path may differ. The step schema is in the steps parameter.

        Slots: the virtual display slot limit is user-configured (2–4, default 2); when full, an idle display is reclaimed automatically for the new app, so NO_FREE_SEAT means every slot is in active use (a blocker, do not retry). The same app cannot run on two virtual displays at once. Vapor itself is never allowed on a virtual display: use vapor_* tools, or foreground(action="open_app", package=<Vapor's package>) to show it.

        Error codes: STALE_SNAPSHOT → read ui again; OUT_OF_BOUNDS → coordinates must be inside the screen's pixel size (0..width-1 × 0..height-1, same as the attached screenshot); KEY_NOT_ALLOWED → key not permitted; NO_FREE_SEAT → all slots busy (blocker); APP_MOVED_TO_MAIN → use recall; HOST_DEAD / NO_FRAME / BLACK_FRAME → restart once, then fall back to foreground.

        ${rules("key_code 4")}
    """.trimIndent()
}