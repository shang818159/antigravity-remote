package com.agyremote.app.ui.components

import com.agyremote.app.core.storage.ReaderFontScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun `parses headings levels 1 to 4 with inline formatting`() {
        val md = """
            # 标题一
            ## 标题二 `code`
            ### **重要** 小节
            #### 四级标题
            ##### 超出四级自动归为四级
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(5, blocks.size)

        val h1 = blocks[0] as MarkdownBlock.Heading
        assertEquals(1, h1.level)
        assertEquals("标题一", MarkdownParser.plainText(h1.inlines))

        val h2 = blocks[1] as MarkdownBlock.Heading
        assertEquals(2, h2.level)
        assertTrue(h2.inlines.any { it is MarkdownInline.InlineCode && it.code == "code" })

        val h3 = blocks[2] as MarkdownBlock.Heading
        assertEquals(3, h3.level)
        assertTrue(h3.inlines.any { it is MarkdownInline.Bold })

        val h4 = blocks[3] as MarkdownBlock.Heading
        assertEquals(4, h4.level)

        val h5 = blocks[4] as MarkdownBlock.Heading
        assertEquals(4, h5.level)
    }

    @Test
    fun `parses unordered, ordered, and nested sub-lists with clean indent levels`() {
        val md = """
            - **`bridge-v2`（PC 端后端升级）**:
              - 新增 `GET /api/v1/dashboard` 接口
              - 支持 **桌面版同步**
                - 更深一层子项
            - **`android-ui`（Android 视觉重做）**:
              1. 首项步骤
              2. 次项步骤
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val listBlock = blocks[0] as MarkdownBlock.ListBlock
        assertEquals(7, listBlock.items.size)

        assertEquals(0, listBlock.items[0].indentLevel)
        assertFalse(listBlock.items[0].ordered)
        // Verify bold wrapping inline code + CJK text leaves zero raw ** or `
        val firstPlain = MarkdownParser.plainText(listBlock.items[0].inlines)
        assertEquals("bridge-v2（PC 端后端升级）:", firstPlain)
        assertFalse(firstPlain.contains("**"))
        assertFalse(firstPlain.contains("`"))
        val boldNode = listBlock.items[0].inlines.first() as MarkdownInline.Bold
        assertTrue(boldNode.children.any { it is MarkdownInline.InlineCode && it.code == "bridge-v2" })

        assertEquals(1, listBlock.items[1].indentLevel)
        assertEquals(1, listBlock.items[2].indentLevel)
        assertEquals(2, listBlock.items[3].indentLevel)
        assertEquals(0, listBlock.items[4].indentLevel)
        assertEquals(1, listBlock.items[5].indentLevel)
        assertTrue(listBlock.items[5].ordered)
        assertEquals(1, listBlock.items[5].number)
        assertEquals(2, listBlock.items[6].number)
    }

    @Test
    fun `parses inline bold, italic, strikethrough, inline code without breaking snake_case or math`() {
        val md = "支持 **粗体**、*斜体*、~~删除线~~、`inline_code`、（**`工作台` / `会话` / `设置`**），以及 snake_case_var 与 3 * 4 * 5。"
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val para = blocks[0] as MarkdownBlock.Paragraph

        val plain = MarkdownParser.plainText(para.inlines)
        assertFalse(plain.contains("**"))
        assertFalse(plain.contains("~~"))
        assertFalse(plain.contains("`"))
        assertTrue(plain.contains("snake_case_var"))
        assertTrue(plain.contains("3 * 4 * 5"))

        assertTrue(para.inlines.any { it is MarkdownInline.Bold && MarkdownParser.plainText(it.children) == "粗体" })
        assertTrue(para.inlines.any { it is MarkdownInline.Italic && MarkdownParser.plainText(it.children) == "斜体" })
        assertTrue(para.inlines.any { it is MarkdownInline.Strikethrough && MarkdownParser.plainText(it.children) == "删除线" })
        assertTrue(para.inlines.any { it is MarkdownInline.InlineCode && it.code == "inline_code" })

        // Verify bold containing multiple inline code pills parses cleanly
        val navBold = para.inlines.filterIsInstance<MarkdownInline.Bold>()
            .first { MarkdownParser.plainText(it.children).contains("工作台") }
        val codeChips = navBold.children.filterIsInstance<MarkdownInline.InlineCode>().map { it.code }
        assertEquals(listOf("工作台", "会话", "设置"), codeChips)
    }

    @Test
    fun `parses links and simplifies noisy file URI labels to basenames`() {
        val md = """
            查看 [Antigravity 文档](https://example.com/docs/guide) 或源码 [file:///c:/Users/LENOVO/Desktop/ChatScreen.kt#L10-L20](file:///c:/Users/LENOVO/Desktop/ChatScreen.kt#L10-L20) 与 [c:\repo\src\Main.kt](file:///c:/repo/src/Main.kt)。
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        val para = blocks[0] as MarkdownBlock.Paragraph
        val links = para.inlines.filterIsInstance<MarkdownInline.Link>()
        assertEquals(3, links.size)

        assertEquals("Antigravity 文档", MarkdownParser.plainText(links[0].label))
        assertEquals("https://example.com/docs/guide", links[0].url)

        assertEquals("ChatScreen.kt#L10-L20", MarkdownParser.plainText(links[1].label))
        assertEquals("file:///c:/Users/LENOVO/Desktop/ChatScreen.kt#L10-L20", links[1].url)

        assertEquals("Main.kt", MarkdownParser.plainText(links[2].label))
        assertEquals("c:/repo/src/Main.kt", MarkdownParser.cleanUrlForCopy(links[2].url))
    }

    @Test
    fun `parses closed and unclosed streaming fenced code blocks`() {
        val closedMd = """
            ```kotlin
            fun greet(name: String) = "Hello, ${'$'}name"
            ```
        """.trimIndent()

        val closedBlocks = MarkdownParser.parse(closedMd, isStreaming = false)
        assertEquals(1, closedBlocks.size)
        val closedCode = closedBlocks[0] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", closedCode.language)
        assertTrue(closedCode.isClosed)
        assertEquals("""fun greet(name: String) = "Hello, ${'$'}name"""", closedCode.code)

        val streamingMd = """
            正在生成脚本：

            ```python
            def fib(n):
                return n if n <= 1 else fib(n - 1) + fib(n - 2)
        """.trimIndent()

        val streamingBlocks = MarkdownParser.parse(streamingMd, isStreaming = true)
        assertEquals(2, streamingBlocks.size)
        assertTrue(streamingBlocks[0] is MarkdownBlock.Paragraph)
        val openCode = streamingBlocks[1] as MarkdownBlock.CodeBlock
        assertEquals("python", openCode.language)
        assertFalse(openCode.isClosed)
        assertTrue(openCode.code.contains("def fib(n):"))
    }

    @Test
    fun `parses markdown pipe tables with alignments and inline code pipes`() {
        val md = """
            | 模块 | 状态 | 备注 |
            |:---|:---:|---:|
            | `bridge` | **通过** | 支持 `a \| b` 管道 |
            | `android` | 完成 | 38 项测试 |
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MarkdownBlock.Table

        assertEquals(3, table.headers.size)
        assertEquals(listOf("模块", "状态", "备注"), table.headers.map { MarkdownParser.plainText(it) })
        assertEquals(
            listOf(TableAlignment.LEFT, TableAlignment.CENTER, TableAlignment.RIGHT),
            table.alignments
        )
        assertEquals(2, table.rows.size)
        assertEquals("bridge", MarkdownParser.plainText(table.rows[0][0]))
        assertEquals("通过", MarkdownParser.plainText(table.rows[0][1]))
        assertTrue(MarkdownParser.plainText(table.rows[0][2]).contains("a | b"))
        assertEquals("android", MarkdownParser.plainText(table.rows[1][0]))
        assertEquals("38 项测试", MarkdownParser.plainText(table.rows[1][2]))
    }

    @Test
    fun `parses blockquotes and horizontal rules`() {
        val md = """
            > **提示**：请先确认桌面端已启动。
            > 支持 `双向同步` 模式。

            ---

            正文结束。
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(3, blocks.size)

        val quote = blocks[0] as MarkdownBlock.BlockQuote
        assertEquals(1, quote.blocks.size)
        val quotePara = quote.blocks[0] as MarkdownBlock.Paragraph
        assertTrue(quotePara.inlines.any { it is MarkdownInline.Bold })
        assertTrue(quotePara.inlines.any { it is MarkdownInline.InlineCode && it.code == "双向同步" })

        assertTrue(blocks[1] is MarkdownBlock.HorizontalRule)
        assertEquals("正文结束。", MarkdownParser.plainText((blocks[2] as MarkdownBlock.Paragraph).inlines))
    }

    @Test
    fun `ReaderFontScale scales and persists keys accurately`() {
        assertEquals(0.9f, ReaderFontScale.COMPACT.scale, 0.001f)
        assertEquals(1.0f, ReaderFontScale.STANDARD.scale, 0.001f)
        assertEquals(1.15f, ReaderFontScale.COMFORTABLE.scale, 0.001f)
        assertEquals(ReaderFontScale.COMPACT, ReaderFontScale.fromKey("compact"))
        assertEquals(ReaderFontScale.COMFORTABLE, ReaderFontScale.fromKey("comfortable"))
        assertEquals(ReaderFontScale.STANDARD, ReaderFontScale.fromKey("unknown"))
        assertEquals(ReaderFontScale.STANDARD, ReaderFontScale.fromKey(null))
    }
}
