// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

/**
 * Pi-style prompt template: a Markdown document with optional front matter whose filename
 * becomes a `/name` command. Pi expands the template (arguments included) before the
 * resulting text enters the agent.
 *
 * Substitutions follow Pi's prompt-template syntax:
 * - `$1`, `$2`, … positional arguments
 * - `$@` or `$ARGUMENTS` all arguments joined with spaces
 * - `${1:-default}` positional argument or a default value
 * - `${@:-default}` all arguments or a default when none were given
 * - `${@:N}` / `${@:N:L}` arguments starting at position N, optionally limited to L
 */
data class PromptTemplate(
    val name: String,
    val description: String,
    val argumentHint: String? = null,
    val body: String,
) {
    /** Expand the template with raw command arguments (shell-like quoting, per Pi). */
    fun expand(rawArgs: String): String {
        val args = splitArguments(rawArgs)
        return SUBSTITUTION.replace(body) { match ->
            val group = match.groupValues
            when {
                group[1].isNotEmpty() -> args.getOrNull(group[1].toInt() - 1) ?: group[2]
                group[3].isNotEmpty() -> if (args.isEmpty()) group[3] else args.joinToString(" ")
                group[4].isNotEmpty() -> {
                    val start = group[4].toInt().coerceAtLeast(1)
                    val dropped = args.drop(start - 1)
                    val length = group[5].toIntOrNull()
                    (if (length != null) dropped.take(length) else dropped).joinToString(" ")
                }
                group[6].isNotEmpty() -> args.getOrNull(group[6].toInt() - 1).orEmpty()
                else -> args.joinToString(" ")
            }
        }
    }

    companion object {
        private val SUBSTITUTION = Regex(
            """\$\{(?:(\d+):-([^}]*)|@:-([^}]*)|@:(\d+)(?::(\d+))?)\}|\$(\d+)|\$@|\${'$'}ARGUMENTS""",
        )

        /**
         * Parse a prompt-template Markdown document:
         *
         * ```
         * ---
         * description: Review staged git changes
         * argument-hint: "[focus]"
         * ---
         * Review the staged changes. Focus on ${1:-correctness}.
         * ```
         *
         * The filename (passed as [fallbackName]) is the command name. A missing description
         * falls back to the first non-empty body line.
         */
        fun parseMarkdown(text: String, fallbackName: String = "template"): PromptTemplate {
            val normalized = text.replace("\r\n", "\n").trimStart('\uFEFF')
            if (normalized.startsWith("---\n")) {
                val end = normalized.indexOf("\n---", 4)
                if (end > 0) {
                    val front = normalized.substring(4, end).lines()
                    val body = normalized.substring(end + 4).trim()
                    val fields = mutableMapOf<String, String>()
                    for (line in front) {
                        val idx = line.indexOf(':')
                        if (idx <= 0) continue
                        val key = line.substring(0, idx).trim().lowercase()
                        val value = line.substring(idx + 1).trim().trim('"', '\'')
                        fields[key] = value
                    }
                    val description = fields["description"].orEmpty().ifBlank { firstLine(body) }
                    val hint = fields["argument-hint"]?.takeIf { it.isNotBlank() }
                    return PromptTemplate(fallbackName, description, hint, body)
                }
            }
            val body = normalized.trim()
            return PromptTemplate(fallbackName, firstLine(body), null, body)
        }

        private fun firstLine(body: String): String =
            body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        /**
         * Shell-like argument splitting: a quote only starts quoting at the beginning of an
         * argument, so apostrophes inside words stay text and an unmatched quote is kept as typed.
         * Inside a quoted argument a backslash before the same quote keeps it as text.
         */
        internal fun splitArguments(raw: String): List<String> {
            val args = mutableListOf<String>()
            val token = StringBuilder()
            var tokenStarted = false
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c.isWhitespace()) {
                    if (tokenStarted) {
                        args.add(token.toString())
                        token.clear()
                        tokenStarted = false
                    }
                    i++
                    continue
                }
                if (!tokenStarted && (c == '"' || c == '\'')) {
                    val close = closingQuote(raw, i + 1, c)
                    if (close >= 0) {
                        var j = i + 1
                        while (j < close) {
                            val ch = raw[j]
                            if (ch == '\\' && j + 1 < close && raw[j + 1] == c) {
                                token.append(c)
                                j += 2
                            } else {
                                token.append(ch)
                                j++
                            }
                        }
                        tokenStarted = true
                        i = close + 1
                        continue
                    }
                    // 没有闭合的引号按普通字符保留
                }
                token.append(c)
                tokenStarted = true
                i++
            }
            if (tokenStarted) args.add(token.toString())
            return args
        }

        private fun closingQuote(raw: String, from: Int, quote: Char): Int {
            var i = from
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '\\' && i + 1 < raw.length && raw[i + 1] == quote) {
                    i += 2
                    continue
                }
                if (ch == quote) return i
                i++
            }
            return -1
        }
    }
}