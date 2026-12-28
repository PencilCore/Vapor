// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import studio.unl.vapor.resources.ResourceFile
import studio.unl.vapor.resources.ResourceGroup
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.resources.ResourceSpec
import studio.unl.vapor.resources.ResourceStatus
import java.io.File

/** 把语音模型描述转成统一的资源描述（目录沿用 voice-models，已下载的模型无需迁移）。 */
fun VoiceModelSpec.toResourceSpec(): ResourceSpec = ResourceSpec(
    id = id,
    group = ResourceGroup.VOICE,
    kindLabel = kind.label,
    title = title,
    subtitle = subtitle,
    sizeLabel = sizeLabel,
    approxBytes = approxBytes,
    files = files.map { ResourceFile(it.name, it.sizeBytes, it.sha256, it.urls) },
    requiredFiles = requiredFiles,
    dirName = "voice-models",
    usage = when (kind) {
        VoiceModelKind.STREAMING_ASR, VoiceModelKind.ASR -> "语音输入"
        VoiceModelKind.TTS -> "朗读回复"
        VoiceModelKind.KWS -> "语音唤醒"
    },
)

/**
 * 离线语音模型的管理入口：保持原有按 [VoiceModelSpec] 操作的 API，
 * 实际的下载 / 校验 / 断点续传 / 删除委托给进程级共享的 [ResourceManager]，
 * 与设置 →「资源管理」里的其它模型资源共用同一份状态与存储。
 */
class VoiceModelManager(context: Context) {
    private val store = ResourceManager.get(context)

    val status: StateFlow<Map<String, ResourceStatus>> get() = store.status

    fun dirOf(spec: VoiceModelSpec): File = store.dirOf(spec.toResourceSpec())

    fun fileOf(spec: VoiceModelSpec, name: String): File = File(dirOf(spec), name)

    fun stagingDirOf(spec: VoiceModelSpec): File = store.stagingDirOf(spec.toResourceSpec())

    fun totalBytes(spec: VoiceModelSpec): Long = store.totalBytes(spec.toResourceSpec())

    fun isReady(spec: VoiceModelSpec): Boolean = store.isReady(spec.toResourceSpec())

    fun statusOf(spec: VoiceModelSpec): ResourceStatus = store.statusOf(spec.toResourceSpec())

    fun refresh() = store.refresh()

    fun download(spec: VoiceModelSpec) = store.download(spec.toResourceSpec())

    fun delete(spec: VoiceModelSpec) = store.delete(spec.toResourceSpec())

    /**
     * 下载任务由进程级共享的 [ResourceManager] 持有：ViewModel 销毁时不再中断下载，
     * 页面切换、配置变更或从语音页跳到资源管理页时都沿用同一个仓库。
     */
    @Suppress("UNUSED_PARAMETER")
    fun shutdown() = Unit
}