// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BrightnessMedium
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.EditCalendar
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt
import com.pencilcore.vapor.android.ManagedAction
import com.pencilcore.vapor.android.ManagedPermission
import com.pencilcore.vapor.android.PermissionTier
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/** 某一级权限的解锁进度。 */
private data class TierStat(val unlocked: Int, val total: Int)

/**
 * 权限中心（设置 → 安全 → 权限）：顶部是「权限阶梯」——按授权成本从低到高排列
 * 普通 / 无障碍 / Shizuku / Root 四级，每一级一眼可见已解锁数量；下方是本级的进度环、
 * 能力矩阵与逐项权限卡片。每张卡片都用一句话 + 能力标签说明「解锁后能做什么」，
 * 已解锁与未解锁的标签以不同配色和 ✔ / 锁图标区分。
 * 本页只负责「系统授权与状态」；工具的启停与「常用 / 按需」统一收在聊天主页的「编排 → 工具」。
 */
@Composable
fun PermissionCenterScreen(viewModel: ChatViewModel, onBack: () -> Unit, embedded: Boolean = false) {
    val context = LocalContext.current
    viewModel.permissionRevision
    val permissions = viewModel.permissionItems()
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val tiers = PermissionTier.entries
    val tier = tiers[selectedTab.coerceIn(0, tiers.lastIndex)]
    // 切换级别时的内容入场动画：记录切换方向（1 = 向右，-1 = 向左），
    // 新内容沿方向轻移 1/24 屏宽并淡入，与全局页签转场 vaporTabTransition 同款。
    var tabDirection by remember { mutableStateOf(1) }
    var tabSwitched by remember { mutableStateOf(false) }
    val tabReveal = remember(selectedTab) { Animatable(if (tabSwitched) 0f else 1f) }
    LaunchedEffect(selectedTab) {
        tabSwitched = true
        if (tabReveal.value < 1f) {
            tabReveal.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
            )
        }
    }
    val tierPermissions = permissions.filter { it.tier == tier }
    val statsByTier = tiers.associateWith { t ->
        val ofTier = permissions.filter { it.tier == t }
        TierStat(unlocked = ofTier.count { it.granted == true }, total = ofTier.size)
    }

    LaunchedEffect(Unit) { viewModel.refreshPermissions(announceAccessibility = false) }

    // 无障碍页停留期间每 1.5 秒自动检测一次：服务掉线 / 看不到虚拟屏时状态及时更新。
    // 进入页面的第一轮带反馈（顶部「正在检测…」→「检测结果：…」，徽标「检测中…」），后续轮询静默刷新。
    LaunchedEffect(tier) {
        if (tier != PermissionTier.ACCESSIBILITY) return@LaunchedEffect
        var announce = true
        while (isActive) {
            viewModel.detectAccessibilityHealth(announce)
            announce = false
            delay(1_500L)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { viewModel.refreshPermissions() }

    fun openSystemSettings(action: String, packageUri: Boolean = false) {
        runCatching {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (packageUri) intent.data = Uri.parse("package:${context.packageName}")
            context.startActivity(intent)
        }
    }

    fun runAction(item: ManagedPermission) {
        when (item.action) {
            ManagedAction.REQUEST_PERMISSIONS -> if (item.permissions.isNotEmpty()) {
                permissionLauncher.launch(item.permissions.toTypedArray())
            }
            ManagedAction.OPEN_ACCESSIBILITY_SETTINGS -> openSystemSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            ManagedAction.OPEN_NOTIFICATION_LISTENER_SETTINGS ->
                openSystemSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            ManagedAction.OPEN_WRITE_SETTINGS ->
                openSystemSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS, packageUri = true)
            ManagedAction.CHECK_ROOT -> viewModel.checkRoot()
            ManagedAction.RESTART_ACCESSIBILITY -> viewModel.restartAccessibility()
            ManagedAction.CHECK_SHIZUKU -> viewModel.checkShizuku()
            ManagedAction.NONE -> Unit
        }
    }

    val grantedCount = tierPermissions.count { it.granted == true }

    VaporLazyPage(
        title = "权限",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        actions = {
            VaporTextButton(text = "刷新", onClick = { viewModel.refreshPermissions() })
        },
        embedded = embedded,
        embeddedReserveDock = false,
    ) {
        item(key = "tier-ladder") {
            TierLadder(
                tiers = tiers,
                selectedIndex = selectedTab,
                stats = statsByTier,
                onSelect = { next ->
                    if (next != selectedTab) {
                        tabDirection = if (next > selectedTab) 1 else -1
                        selectedTab = next
                    }
                },
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        item(key = "tier-hero-${tier.name}") {
            TierHeroCard(
                tier = tier,
                items = tierPermissions,
                modifier = Modifier.padding(bottom = 4.dp).tabReveal(tabReveal, tabDirection),
            )
        }

        if (tier == PermissionTier.ACCESSIBILITY && viewModel.accessibilityNotice != null) {
            item(key = "accessibility-notice") {
                VaporText(
                    text = viewModel.accessibilityNotice.orEmpty(),
                    modifier = Modifier
                        .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp)
                        .tabReveal(tabReveal, tabDirection),
                    style = VaporType.Caption,
                    color = if (viewModel.accessibilityRestarting) VaporColors.Warning else VaporColors.OnSurface,
                )
            }
        }

        if (tier == PermissionTier.ROOT && viewModel.rootChecking) {
            item(key = "root-waiting") {
                VaporText(
                    text = "正在等待 Root 授权：请在弹出的 su 授权窗口里点「允许」，最多等待 30 秒…",
                    modifier = Modifier
                        .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp)
                        .tabReveal(tabReveal, tabDirection),
                    style = VaporType.Caption,
                    color = VaporColors.Warning,
                )
            }
        }

        if (tier == PermissionTier.SHIZUKU && viewModel.shizukuRequesting) {
            item(key = "shizuku-waiting") {
                VaporText(
                    text = "正在等待 Shizuku 授权：请在 Shizuku 授权弹窗里点「允许」…",
                    modifier = Modifier
                        .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp)
                        .tabReveal(tabReveal, tabDirection),
                    style = VaporType.Caption,
                    color = VaporColors.Warning,
                )
            }
        }

        item(key = "group-permissions") {
            VaporGroupTitle(
                title = "授权项",
                aside = "$grantedCount/${tierPermissions.size}",
                ghost = VaporGhostIcons.Shield,
                modifier = Modifier.tabReveal(tabReveal, tabDirection),
            )
        }
        if (tierPermissions.isEmpty()) {
            item(key = "perm-empty") {
                VaporEmptyState(
                    title = "暂无权限项",
                    subtitle = "当前级别没有需要处理的权限",
                    modifier = Modifier.tabReveal(tabReveal, tabDirection),
                )
            }
        } else {
            tierPermissions.forEach { item ->
                item(key = "perm-${tier.name}-${item.id}") {
                    val checking = (item.action == ManagedAction.CHECK_ROOT && viewModel.rootChecking) ||
                        (item.action == ManagedAction.RESTART_ACCESSIBILITY && viewModel.accessibilityRestarting) ||
                        (item.action == ManagedAction.CHECK_SHIZUKU && viewModel.shizukuRequesting)
                    val badge = when {
                        item.action == ManagedAction.CHECK_ROOT && viewModel.rootChecking -> "检测中…"
                        item.action == ManagedAction.RESTART_ACCESSIBILITY && viewModel.accessibilityRestarting -> "重启中…"
                        item.action == ManagedAction.RESTART_ACCESSIBILITY && viewModel.accessibilityChecking -> "检测中…"
                        item.action == ManagedAction.CHECK_SHIZUKU && viewModel.shizukuRequesting -> "授权中…"
                        else -> item.statusText
                    }
                    PermissionCard(
                        item = item,
                        badge = badge,
                        checking = checking,
                        onAction = { runAction(item) },
                        modifier = Modifier.padding(bottom = 6.dp).tabReveal(tabReveal, tabDirection),
                    )
                }
            }
        }
    }
}

/** 权限级别图标：普通（开放）/ 无障碍 / Shizuku（闪电）/ Root（盾牌）。 */
private fun tierIcon(tier: PermissionTier): ImageVector = when (tier) {
    PermissionTier.NORMAL -> Icons.Outlined.LockOpen
    PermissionTier.ACCESSIBILITY -> Icons.Outlined.AccessibilityNew
    PermissionTier.SHIZUKU -> Icons.Outlined.Bolt
    PermissionTier.ROOT -> Icons.Outlined.VerifiedUser
}

/** 每项权限对应的线性图标，让权限清单可以按图标快速扫读。 */
private fun permissionIcon(id: String): ImageVector = when (id) {
    "battery" -> Icons.Outlined.BatteryFull
    "network" -> Icons.Outlined.Wifi
    "storage" -> Icons.Outlined.Storage
    "clipboard" -> Icons.Outlined.ContentPaste
    "apps" -> Icons.Outlined.Apps
    "launch" -> Icons.Outlined.OpenInNew
    "shell" -> Icons.Outlined.Terminal
    "system_info" -> Icons.Outlined.Memory
    "audio" -> Icons.Outlined.VolumeUp
    "torch" -> Icons.Outlined.FlashlightOn
    "intents" -> Icons.Outlined.OpenInBrowser
    "write_settings" -> Icons.Outlined.BrightnessMedium
    "post_notification" -> Icons.Outlined.NotificationsActive
    "microphone" -> Icons.Outlined.Mic
    "location" -> Icons.Outlined.MyLocation
    "calendar" -> Icons.Outlined.CalendarMonth
    "calendar_write" -> Icons.Outlined.EditCalendar
    "contacts" -> Icons.Outlined.Contacts
    "contacts_write" -> Icons.Outlined.PersonAdd
    "call_log" -> Icons.Outlined.History
    "sms" -> Icons.Outlined.Sms
    "sms_send" -> Icons.AutoMirrored.Outlined.Send
    "call_phone" -> Icons.Outlined.Call
    "media_library" -> Icons.Outlined.PhotoLibrary
    "usage_stats" -> Icons.Outlined.BarChart
    "dnd" -> Icons.Outlined.DoNotDisturbOn
    "shell_privileged" -> Icons.Outlined.Code
    "notification_listener" -> Icons.Outlined.Notifications
    "accessibility" -> Icons.Outlined.AccessibilityNew
    "system_settings" -> Icons.Outlined.Tune
    "root" -> Icons.Outlined.VerifiedUser
    "shizuku" -> Icons.Outlined.Bolt
    else -> VaporIcons.Settings
}

/** 页签切换时内容入场的轻移距离：自身宽度的 1/24，与 vaporTabTransition 的位移量一致。 */
private fun Modifier.tabReveal(reveal: Animatable<Float, *>, direction: Int): Modifier = graphicsLayer {
    val progress = reveal.value.coerceIn(0f, 1f)
    alpha = progress
    translationX = direction * (1f - progress) * size.width / 24f
}

/** 权限阶梯各项之间的间距：滑动高亮块与 Row 的 spacedBy 共用同一个值。 */
private val TierTabGap = 6.dp

/**
 * 权限阶梯：四级权限并排展示（图标 + 名称 + 已解锁/总数），既是可视化进度条，也是级别切换入口。
 * 选中项以主色浅底 + 细描边高亮，高亮块在各项之间平滑滑动，图标底色、文字与计数同步渐变；
 * 全部解锁的级别计数变绿。
 */
@Composable
private fun TierLadder(
    tiers: List<PermissionTier>,
    selectedIndex: Int,
    stats: Map<PermissionTier, TierStat>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeIndex = selectedIndex.coerceIn(0, tiers.lastIndex.coerceAtLeast(0))
    // 选中高亮块按级别序号在各项之间平滑滑动（短促缓动，与全局分段页签动效一致）。
    val slide by animateFloatAsState(
        targetValue = activeIndex.toFloat(),
        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
        label = "permissionTierSlide",
    )
    SettingsCard(modifier = modifier, contentPadding = PaddingValues(6.dp)) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // 滑动高亮底：主色浅底 + 细描边，跟随选中项移动。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        if (tiers.isEmpty()) return@drawBehind
                        val gap = TierTabGap.toPx()
                        val itemWidth = (size.width - gap * (tiers.size - 1)) / tiers.size
                        if (itemWidth <= 0f) return@drawBehind
                        val left = slide * (itemWidth + gap)
                        val radius = VaporCorners.SoftRadius.toPx()
                        val corner = CornerRadius(radius, radius)
                        drawRoundRect(
                            color = VaporColors.PrimaryTint,
                            topLeft = Offset(left, 0f),
                            size = Size(itemWidth, size.height),
                            cornerRadius = corner,
                        )
                        val strokePx = 1.dp.toPx()
                        drawRoundRect(
                            color = VaporColors.Primary.copy(alpha = 0.32f),
                            topLeft = Offset(left + strokePx / 2f, strokePx / 2f),
                            size = Size(itemWidth - strokePx, size.height - strokePx),
                            cornerRadius = corner,
                            style = Stroke(width = strokePx),
                        )
                    },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TierTabGap)) {
                tiers.forEachIndexed { index, tier ->
                    val selected = index == activeIndex
                    val stat = stats[tier] ?: TierStat(0, 0)
                    val interactionSource = rememberVaporInteractionSource()
                    val iconBackground by animateColorAsState(
                        targetValue = if (selected) VaporColors.Primary else VaporColors.SurfaceContainerHighest,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                        label = "permissionTierIconBg",
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (selected) VaporColors.OnPrimary else VaporColors.OnSurfaceVariant,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                        label = "permissionTierIconTint",
                    )
                    val labelColor by animateColorAsState(
                        targetValue = if (selected) VaporColors.OnSurface else VaporColors.OnSurfaceVariant,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                        label = "permissionTierLabel",
                    )
                    val countColor by animateColorAsState(
                        targetValue = if (stat.total > 0 && stat.unlocked == stat.total) VaporColors.Success else VaporColors.TextTertiary,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                        label = "permissionTierCount",
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1f else 0.92f,
                        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                        label = "permissionTierIconScale",
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(VaporCorners.Soft)
                            .then(Modifier.vaporPressOverlay(interactionSource))
                            .vaporClickable(interactionSource, onClick = { onSelect(index) })
                            .padding(vertical = 10.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                                .clip(CircleShape)
                                .background(iconBackground),
                            contentAlignment = Alignment.Center,
                        ) {
                            VaporIcon(
                                imageVector = tierIcon(tier),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = iconTint,
                            )
                        }
                        VaporText(
                            text = tier.label,
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                            color = labelColor,
                            maxLines = 1,
                        )
                        VaporText(
                            text = "${stat.unlocked}/${stat.total}",
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
                            color = countColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 本级总览卡：进度环（百分比）+ 级别说明 + 能力矩阵（每项权限一格，蓝色已解锁、灰色待解锁、橙色待检测）
 * + 图例，让人不往下滑也能知道这一级解锁了多少能力。
 */
@Composable
private fun TierHeroCard(
    tier: PermissionTier,
    items: List<ManagedPermission>,
    modifier: Modifier = Modifier,
) {
    val total = items.size
    val unlocked = items.count { it.granted == true }
    val locked = items.count { it.granted == false }
    val unknown = total - unlocked - locked
    val fraction by animateFloatAsState(
        targetValue = if (total == 0) 0f else unlocked.toFloat() / total,
        animationSpec = tween(durationMillis = 700, easing = VaporMotion.Standard),
        label = "permissionTierProgress",
    )
    val lockedCell = VaporColors.Outline.copy(alpha = 0.40f)
    SettingsCard(modifier = modifier, contentPadding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ProgressRing(
                    fraction = fraction,
                    label = "${(fraction * 100f).roundToInt()}%",
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    VaporText(
                        text = tier.label,
                        style = VaporType.ItemHeadline,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    VaporText(
                        text = tier.summary,
                        style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
            // 能力矩阵：一格代表一项权限，颜色区分已解锁 / 待解锁 / 待检测。
            Row(
                modifier = Modifier.fillMaxWidth().height(6.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                items.forEach { item ->
                    val cellColor = when {
                        item.granted == true -> VaporColors.Primary
                        item.granted == null -> VaporColors.Warning.copy(alpha = 0.60f)
                        else -> lockedCell
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(VaporCorners.Tiny)
                            .background(cellColor),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TierLegend(color = VaporColors.Primary, text = "已解锁 $unlocked")
                TierLegend(color = lockedCell, text = "待解锁 $locked")
                if (unknown > 0) {
                    TierLegend(color = VaporColors.Warning.copy(alpha = 0.60f), text = "待检测 $unknown")
                }
            }
        }
    }
}

@Composable
private fun TierLegend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(color))
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 圆形进度环：底轨 + 主色圆头进度弧，中心显示百分比；进度变化自动做缓动动画。 */
@Composable
private fun ProgressRing(
    fraction: Float,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 72.dp,
    stroke: Dp = 6.dp,
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = stroke.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            val topLeft = Offset(inset, inset)
            val strokeStyle = Stroke(width = strokePx, cap = StrokeCap.Round)
            drawArc(
                color = VaporColors.SurfaceContainerHighest,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = strokeStyle,
            )
            val sweep = 360f * fraction.coerceIn(0f, 1f)
            if (sweep > 0.5f) {
                drawArc(
                    color = VaporColors.Primary,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = strokeStyle,
                )
            }
        }
        VaporText(
            text = label,
            style = VaporType.Caption.copy(fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/**
 * 单张权限卡片：图标 + 权限名 + 一句话「解锁后能做什么」+ 状态徽标，
 * 下面是一排能力标签（已解锁为蓝底 ✔，未解锁为灰底锁图标），未解锁时再给出开启指引与操作按钮。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionCard(
    item: ManagedPermission,
    badge: String,
    checking: Boolean,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unlocked = item.granted == true
    val pending = item.granted == null || checking
    val actionable = item.action != ManagedAction.NONE && !checking
    SettingsCard(modifier = modifier, contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(VaporCorners.Soft)
                        .background(if (unlocked) VaporColors.PrimaryTint else VaporColors.SurfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = permissionIcon(item.id),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (unlocked) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    VaporText(
                        text = item.label,
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 2,
                    )
                    if (item.unlockSummary.isNotBlank()) {
                        VaporText(
                            text = item.unlockSummary,
                            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
                PermissionStatusBadge(text = badge, unlocked = unlocked, pending = pending)
            }
            if (item.unlocks.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item.unlocks.forEach { ability ->
                        UnlockChip(text = ability, unlocked = unlocked)
                    }
                }
            }
            if (!unlocked && item.detail.isNotBlank()) {
                VaporText(
                    text = item.detail,
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                    color = VaporColors.TextTertiary,
                )
            }
            if (actionable) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (unlocked) {
                        VaporTextButton(text = item.actionLabel ?: "重新检测", onClick = onAction)
                    } else {
                        ActionPill(text = item.actionLabel ?: "重新检测", onClick = onAction)
                    }
                }
            }
        }
    }
}

/** 状态徽标：已解锁为绿点 + 绿字浅底，未解锁为灰点灰底，未检测 / 检测中为橙点提示。 */
@Composable
private fun PermissionStatusBadge(text: String, unlocked: Boolean, pending: Boolean) {
    val dotColor = when {
        unlocked -> VaporColors.Success
        pending -> VaporColors.Warning
        else -> VaporColors.TextTertiary
    }
    val contentColor = if (unlocked) VaporColors.Success else VaporColors.OnSurfaceVariant
    val background = if (unlocked) VaporColors.Success.copy(alpha = 0.14f) else VaporColors.SurfaceContainerHighest
    Row(
        modifier = Modifier
            .clip(VaporCorners.Soft)
            .background(background)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
        )
    }
}

/** 能力标签：已解锁 = 主色浅底 + ✔，未解锁 = 灰底 + 锁图标（直观表达「能力被锁着」）。 */
@Composable
private fun UnlockChip(text: String, unlocked: Boolean) {
    Row(
        modifier = Modifier
            .height(26.dp)
            .clip(VaporCorners.Soft)
            .background(if (unlocked) VaporColors.PrimaryTint else VaporColors.SurfaceContainerHighest)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporIcon(
            imageVector = if (unlocked) VaporIcons.Check else Icons.Outlined.Lock,
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = if (unlocked) VaporColors.Primary else VaporColors.TextTertiary,
        )
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = if (unlocked) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 未解锁项的强调操作按钮：主色实底小胶囊，比文字按钮更醒目。 */
@Composable
private fun ActionPill(text: String, onClick: () -> Unit) {
    val interactionSource = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Primary)
            .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.OnPrimary.copy(alpha = 0.14f)))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.Chip.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
            color = VaporColors.OnPrimary,
            maxLines = 1,
        )
    }
}