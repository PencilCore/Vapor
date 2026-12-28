// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import java.io.File

private sealed interface UpdateUiState {
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String, val release: VaporRelease) : UpdateUiState
    data class Available(
        val currentVersion: String,
        val release: VaporRelease,
        val asset: VaporReleaseAsset?,
    ) : UpdateUiState
    data class NoRelease(val message: String) : UpdateUiState
    data class Failure(val message: String) : UpdateUiState
}

private sealed interface DownloadUiState {
    data object Idle : DownloadUiState
    data class Downloading(val progress: Float?, val downloadedBytes: Long, val totalBytes: Long) : DownloadUiState
    data class Done(val file: File) : DownloadUiState
    data class Failed(val message: String) : DownloadUiState
}

/**
 * 设置 → 检查更新并下载：进入即向 GitHub 查询最新 Release，发现新版本时展示更新说明与安装包，
 * 下载到 cache/updates 后通过系统安装器安装。没有更新时也能直接跳到 GitHub Releases 页面。
 */
@Composable
internal fun VaporUpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var checkNonce by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Checking) }
    var downloadState by remember { mutableStateOf<DownloadUiState>(DownloadUiState.Idle) }
    var installPermissionHint by remember { mutableStateOf(false) }
    var pendingInstall by remember { mutableStateOf(false) }

    LaunchedEffect(checkNonce) {
        state = UpdateUiState.Checking
        downloadState = DownloadUiState.Idle
        installPermissionHint = false
        pendingInstall = false
        state = when (val result = VaporUpdates.checkOnDevice()) {
            is VaporUpdateResult.UpToDate -> UpdateUiState.UpToDate(result.currentVersion, result.release)
            is VaporUpdateResult.Available -> {
                val existing = result.asset?.let { asset ->
                    VaporUpdates.updateFile(context, result.release, asset).takeIf { it.isFile && it.length() > 0L }
                }
                downloadState = if (existing != null) DownloadUiState.Done(existing) else DownloadUiState.Idle
                UpdateUiState.Available(result.currentVersion, result.release, result.asset)
            }
            is VaporUpdateResult.NoRelease -> UpdateUiState.NoRelease(result.message)
            is VaporUpdateResult.Failure -> UpdateUiState.Failure(result.message)
        }
    }

    fun startDownload(release: VaporRelease, asset: VaporReleaseAsset) {
        if (downloadState is DownloadUiState.Downloading) return
        installPermissionHint = false
        downloadState = DownloadUiState.Downloading(null, 0L, asset.sizeBytes)
        scope.launch {
            try {
                val file = VaporUpdates.downloadApk(context, release, asset) { progress, downloaded, total ->
                    downloadState = DownloadUiState.Downloading(progress, downloaded, total)
                }
                downloadState = DownloadUiState.Done(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                downloadState = DownloadUiState.Failed(
                    e.message?.takeIf { it.isNotBlank() } ?: "下载失败",
                )
            }
        }
    }

    fun tryInstall(file: File) {
        if (!VaporUpdateInstaller.canInstallPackages(context)) {
            pendingInstall = true
            installPermissionHint = true
            VaporUpdateInstaller.openUnknownSourcesSettings(context)
            return
        }
        installPermissionHint = false
        if (!VaporUpdateInstaller.installApk(context, file)) {
            downloadState = DownloadUiState.Failed("无法启动系统安装器")
        }
    }

    // 用户从「允许安装未知应用」页返回时，如果权限已开就自动继续拉起安装器。
    DisposableEffect(lifecycleOwner, downloadState) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && pendingInstall) {
                pendingInstall = false
                val done = downloadState as? DownloadUiState.Done
                if (done != null && VaporUpdateInstaller.canInstallPackages(context)) {
                    installPermissionHint = false
                    VaporUpdateInstaller.installApk(context, done.file)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = VaporColors.Surface) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = "检查更新",
                        style = VaporType.PageTitle,
                        color = VaporColors.OnSurface,
                        modifier = Modifier.weight(1f),
                    )
                    VaporTextButton(text = "关闭", onClick = onDismiss)
                }

                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    when (val current = state) {
                        UpdateUiState.Checking -> {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                CircularProgressIndicator(color = VaporColors.Primary)
                                Spacer(Modifier.height(18.dp))
                                VaporText(
                                    text = "正在检查更新…",
                                    style = VaporType.Body,
                                    color = VaporColors.OnSurfaceVariant,
                                )
                            }
                        }

                        is UpdateUiState.UpToDate -> UpdateMessagePanel(
                            icon = VaporIcons.Check,
                            title = "已是最新版本",
                            message = "你已经在使用最新版本。",
                            currentVersion = current.currentVersion,
                            latestVersion = current.release.version,
                        )

                        is UpdateUiState.NoRelease -> UpdateMessagePanel(
                            icon = VaporIcons.Info,
                            title = "还没有已发布的版本",
                            message = current.message,
                        )

                        is UpdateUiState.Failure -> UpdateMessagePanel(
                            icon = VaporIcons.Warning,
                            title = "检查更新失败",
                            message = current.message,
                        )

                        is UpdateUiState.Available -> AvailableUpdateBody(
                            state = current,
                            downloadState = downloadState,
                            installPermissionHint = installPermissionHint,
                            context = context,
                        )
                    }
                }

                UpdateFooter(
                    state = state,
                    downloadState = downloadState,
                    onRetryCheck = { checkNonce += 1 },
                    onDownload = { release, asset -> startDownload(release, asset) },
                    onInstall = { file -> tryInstall(file) },
                    onOpenUrl = { url -> VaporUpdateInstaller.openExternalUrl(context, url) },
                )
            }
        }
    }
}

@Composable
private fun UpdateMessagePanel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    message: String,
    currentVersion: String? = null,
    latestVersion: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 28.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(56.dp).clip(VaporCorners.Pill).background(VaporColors.PrimaryTint),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(imageVector = icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = VaporColors.Primary)
        }
        Spacer(Modifier.height(16.dp))
        VaporText(
            text = title,
            style = VaporType.PageTitle,
            color = VaporColors.OnSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        VaporText(
            text = message,
            style = VaporType.Body,
            color = VaporColors.OnSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (currentVersion != null || latestVersion != null) {
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (currentVersion != null) {
                    VersionTile(title = "当前版本", value = "v$currentVersion", modifier = Modifier.weight(1f))
                }
                if (latestVersion != null) {
                    VersionTile(title = "最新版本", value = "v$latestVersion", modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun AvailableUpdateBody(
    state: UpdateUiState.Available,
    downloadState: DownloadUiState,
    installPermissionHint: Boolean,
    context: Context,
) {
    val release = state.release
    val asset = state.asset
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VaporText(text = "发现新版本", style = VaporType.PageTitle, color = VaporColors.OnSurface)
            VaporText(
                text = release.title,
                style = VaporType.Body,
                color = VaporColors.OnSurfaceVariant,
                localize = false,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VersionTile(title = "当前版本", value = "v${state.currentVersion}", modifier = Modifier.weight(1f))
            VersionTile(title = "最新版本", value = "v${release.version}", modifier = Modifier.weight(1f))
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporText(text = "更新说明", style = VaporType.GroupTitle, color = VaporColors.OnSurface)
            UpdateCard {
                if (release.notes.isBlank()) {
                    VaporText(text = "暂无更新说明", style = VaporType.BodySmall, color = VaporColors.OnSurfaceVariant)
                } else {
                    SelectionContainer {
                        VaporText(
                            text = release.notes,
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurfaceVariant,
                            localize = false,
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VaporText(text = "安装包", style = VaporType.GroupTitle, color = VaporColors.OnSurface)
            UpdateCard {
                if (asset != null) {
                    VaporText(
                        text = asset.name,
                        style = VaporType.ItemHeadline,
                        color = VaporColors.OnSurface,
                        localize = false,
                    )
                    if (asset.sizeBytes > 0L) {
                        Spacer(Modifier.height(4.dp))
                        VaporText(
                            text = Formatter.formatShortFileSize(context, asset.sizeBytes),
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                            localize = false,
                        )
                    }
                } else {
                    VaporText(
                        text = "这个版本没有附带可直接安装的 APK，请到 GitHub 发布页下载。",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        }

        when (downloadState) {
            is DownloadUiState.Downloading -> DownloadProgressCard(downloadState)
            is DownloadUiState.Done -> {
                UpdateCard {
                    VaporText(
                        text = "下载完成，点击安装",
                        style = VaporType.BodySmall,
                        color = VaporColors.Primary,
                    )
                }
            }
            is DownloadUiState.Failed -> {
                UpdateCard {
                    VaporText(
                        text = downloadState.message,
                        style = VaporType.BodySmall,
                        color = VaporColors.Error,
                    )
                }
            }
            DownloadUiState.Idle -> Unit
        }

        if (installPermissionHint) {
            UpdateCard {
                VaporText(text = "需要允许安装未知应用", style = VaporType.ItemHeadline, color = VaporColors.OnSurface)
                Spacer(Modifier.height(4.dp))
                VaporText(
                    text = "请在系统设置里允许 Vapor 安装应用，返回后会自动继续安装。",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DownloadProgressCard(state: DownloadUiState.Downloading) {
    UpdateCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = "下载中",
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                modifier = Modifier.weight(1f),
            )
            if (state.progress != null) {
                VaporText(
                    text = "${(state.progress * 100f).toInt()}%",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    localize = false,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(VaporCorners.Pill)
                .background(VaporColors.Hairline),
        ) {
            val fraction = state.progress ?: 0.12f
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(VaporColors.Primary),
            )
        }
    }
}

@Composable
private fun UpdateFooter(
    state: UpdateUiState,
    downloadState: DownloadUiState,
    onRetryCheck: () -> Unit,
    onDownload: (VaporRelease, VaporReleaseAsset) -> Unit,
    onInstall: (File) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val releaseUrl = (state as? UpdateUiState.Available)?.release?.pageUrl ?: VaporUpdates.RELEASES_URL
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state) {
            UpdateUiState.Checking -> Unit
            is UpdateUiState.Available -> {
                val asset = state.asset
                when {
                    asset == null -> {
                        VaporButton(
                            text = "前往 GitHub 下载",
                            onClick = { onOpenUrl(state.release.pageUrl) },
                        )
                    }
                    downloadState is DownloadUiState.Downloading -> {
                        VaporButton(
                            text = "在 GitHub 查看",
                            onClick = { onOpenUrl(releaseUrl) },
                            style = VaporButtonStyle.Ghost,
                        )
                    }
                    downloadState is DownloadUiState.Done -> {
                        VaporButton(text = "安装更新", onClick = { onInstall(downloadState.file) })
                        VaporButton(
                            text = "在 GitHub 查看",
                            onClick = { onOpenUrl(releaseUrl) },
                            style = VaporButtonStyle.Ghost,
                        )
                    }
                    else -> {
                        VaporButton(
                            text = if (downloadState is DownloadUiState.Failed) "重试" else "下载并安装",
                            onClick = { onDownload(state.release, asset) },
                        )
                        VaporButton(
                            text = "在 GitHub 查看",
                            onClick = { onOpenUrl(releaseUrl) },
                            style = VaporButtonStyle.Ghost,
                        )
                    }
                }
            }
            is UpdateUiState.Failure -> {
                VaporButton(text = "重试", onClick = onRetryCheck)
                VaporButton(
                    text = "在 GitHub 查看",
                    onClick = { onOpenUrl(VaporUpdates.RELEASES_URL) },
                    style = VaporButtonStyle.Ghost,
                )
            }
            is UpdateUiState.UpToDate, is UpdateUiState.NoRelease -> {
                VaporButton(
                    text = "在 GitHub 查看",
                    onClick = { onOpenUrl(releaseUrl) },
                    style = VaporButtonStyle.Ghost,
                )
            }
        }
    }
}

@Composable
private fun VersionTile(title: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VaporText(text = title, style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
        VaporText(text = value, style = VaporType.ItemHeadline, color = VaporColors.OnSurface, localize = false)
    }
}

@Composable
private fun UpdateCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        content()
    }
}