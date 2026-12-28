// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 设置 → 存储与关于 → 程序日志：
 * 查看本应用进程最近的原生日志（logcat -d），支持整段复制。
 */
@Composable
internal fun ProgramLogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var logText by remember { mutableStateOf("") }
    var reloadTick by remember { mutableIntStateOf(0) }

    BackHandler { onBack() }

    LaunchedEffect(reloadTick) {
        loading = true
        logText = ProgramLog.snapshot()
        loading = false
    }

    val lines = remember(logText) { if (logText.isEmpty()) emptyList() else logText.lines() }
    val copyAll = {
        if (context.copyToClipboard(logText)) {
            Toast.makeText(
                context,
                VaporI18n.localize("已复制日志（${logText.length} 字）"),
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            Toast.makeText(context, VaporI18n.localize("复制失败，请重试"), Toast.LENGTH_SHORT).show()
        }
    }

    VaporLazyPage(
        title = "程序日志",
        onBack = onBack,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        actions = {
            VaporIconButton(
                icon = Icons.Outlined.ContentCopy,
                contentDescription = "复制全部日志",
                onClick = copyAll,
                enabled = logText.isNotBlank() && !loading,
                tint = VaporColors.OnSurfaceVariant,
            )
            VaporIconButton(
                icon = Icons.Outlined.Refresh,
                contentDescription = "刷新日志",
                onClick = { reloadTick++ },
                enabled = !loading,
                tint = VaporColors.OnSurfaceVariant,
            )
        },
    ) {
        item(key = "program-log-hint") {
            VaporText(
                text = "仅包含 Vapor 本应用的运行日志（Android logcat，最多最近 1200 行）。日志可能包含请求地址或工具参数等运行信息。",
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = VaporColors.OnSurfaceVariant,
            )
        }
        if (loading) {
            item(key = "program-log-loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = "正在读取程序日志…",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        } else if (logText.isBlank()) {
            item(key = "program-log-empty") {
                SettingsCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VaporText(
                            text = "暂无程序日志",
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurface,
                        )
                        VaporText(
                            text = "当前系统可能限制了应用读取自身日志",
                            style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            item(key = "program-log-copy") {
                VaporButton(
                    text = "复制全部日志",
                    onClick = copyAll,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            item(key = "program-log-title") {
                VaporGroupTitle(title = "最近日志")
            }
            lines.forEachIndexed { index, line ->
                item(key = "program-log-line-$index") {
                    VaporText(
                        text = line.ifEmpty { " " },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        style = VaporType.MonoSmall.copy(fontSize = 10.5.sp, lineHeight = 14.sp),
                        color = VaporColors.OnSurface,
                        localize = false,
                    )
                }
            }
            item(key = "program-log-bottom") {
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}