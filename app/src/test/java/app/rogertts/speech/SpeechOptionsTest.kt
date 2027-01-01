package app.rogertts.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechOptionsTest {

    @Test
    fun `emoji is stripped only when asked`() {
        assertEquals("你好😀世界。", cleanForTts("你好😀世界"))
        assertEquals("你好世界。", cleanForTts("你好😀世界", stripEmoji = true))
        assertEquals("Hello world.", cleanForTts("Hello 👋 world", stripEmoji = true))
    }

    @Test
    fun `bracketed text is dropped only when asked`() {
        assertEquals("他说（笑）好。", cleanForTts("他说（笑）好"))
        assertEquals("他说好。", cleanForTts("他说（笑）好", dropBrackets = true))
        assertEquals("a b.", cleanForTts("a (注) b", dropBrackets = true))
        assertEquals("内容。", cleanForTts("【注】内容", dropBrackets = true))
    }

    @Test
    fun `english runs inside chinese are split out`() {
        val segs = scriptSegments("我打开了iPhone的设置。")
        assertEquals(listOf("我打开了", "iPhone", "的设置。"), segs.map { it.first })
        assertEquals(listOf(false, true, false), segs.map { it.second })
    }

    @Test
    fun `a single letter or a number stays with chinese`() {
        assertTrue(scriptSegments("第 A 章").none { it.second })
        assertTrue(scriptSegments("价格 100 元").none { it.second })
    }

    @Test
    fun `english sentence is one latin run`() {
        val segs = scriptSegments("Hello world, how are you?")
        assertEquals(1, segs.size)
        assertEquals("Hello world, how are you?", segs[0].first)
        assertTrue(segs[0].second)
    }

    @Test
    fun `segments rejoin to the original text`() {
        val text = "中文和 English 混排，还有 123 数字。"
        assertEquals(text, scriptSegments(text).joinToString("") { it.first })
        assertFalse(scriptSegments("").isNotEmpty())
    }
}
