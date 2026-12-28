// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import org.junit.Assert.assertEquals
import org.junit.Test

class PromptTemplateTest {

    private fun expectValue(expected: Any?, actual: Any?) {
        assertEquals("", expected, actual)
    }

    private val review = PromptTemplate.parseMarkdown(
        """
        ---
        description: Review staged git changes
        argument-hint: "[focus]"
        ---
        Review the staged changes. Focus on ${'$'}{1:-correctness, security, and error handling}.
        Path: ${'$'}2
        All: ${'$'}ARGUMENTS
        Template: ${'$'}@
        """.trimIndent(),
        fallbackName = "review",
    )

    @Test
    fun parsesFrontMatterAndFallsBackToFileName() {
        expectValue("review", review.name)
        expectValue("Review staged git changes", review.description)
        expectValue("[focus]", review.argumentHint)

        val plain = PromptTemplate.parseMarkdown("\nFirst line\nsecond line", fallbackName = "plan")
        expectValue("plan", plain.name)
        expectValue("First line", plain.description)
        expectValue(null, plain.argumentHint)
    }

    @Test
    fun expandsPositionalAndDefaultArguments() {
        expectValue(
            "Review the staged changes. Focus on concurrency.\nPath: \nAll: concurrency\nTemplate: concurrency",
            review.expand("concurrency"),
        )
        expectValue(
            "Review the staged changes. Focus on correctness, security, and error handling.\nPath: \nAll: \nTemplate: ",
            review.expand(""),
        )
    }

    @Test
    fun supportsArgumentsAggregateAndSlices() {
        val template = PromptTemplate(
            name = "t",
            description = "",
            body = "[${'$'}{@:-none}] [${'$'}{@:2}] [${'$'}{@:2:2}] [${'$'}{1:-d}] [${'$'}1] [${'$'}ARGUMENTS]",
        )
        expectValue("[none] [] [] [d] [] []", template.expand(""))
        expectValue(
            "[a b c] [b c] [b c] [a] [a] [a b c]",
            template.expand("a b c"),
        )
    }

    @Test
    fun argumentsFollowShellLikeQuoting() {
        expectValue(
            "Review the staged changes. Focus on API compatibility.\nPath: \nAll: API compatibility\nTemplate: API compatibility",
            review.expand("\"API compatibility\""),
        )
        expectValue(
            listOf("the \"fast\" path", "x"),
            PromptTemplate.splitArguments("\"the \\\"fast\\\" path\" x"),
        )
        // 单词里的撇号不被当成引号
        expectValue(listOf("doesn't"), PromptTemplate.splitArguments("doesn't"))
        // 没有闭合的引号：首个词保留引号字符，后续按空白分词
        expectValue(listOf("\"open", "ended"), PromptTemplate.splitArguments("\"open ended"))
    }
}