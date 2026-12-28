// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.PromptTemplate

/**
 * 随包内置的 Pi 风格提示词模板（等同于 pi 的 `~/.pi/agent/prompts` 目录下的 Markdown 文件）：
 * 文件名即命令名，选中后展开成提示词，再由 Pi 的 agent loop 发给模型。
 *
 * 目前先不放任何模板（plan 已按需求撤下）；模板解析与展开能力保留在
 * [com.pencilcore.vapor.orchestrator.PromptTemplate] 里，之后往这里加模板即可出现在「/」面板。
 */
object BuiltinPromptTemplates {
    fun all(): List<PromptTemplate> = emptyList()
}