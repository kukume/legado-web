package io.legado.app

import io.legado.app.model.analyzeRule.ReviewRuleParser.parseContentProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewVoiceTest {

    private fun parse(json: String) = parseContentProtocol(json, "https://example.com/api/review")

    @Test
    fun `语音地址补全并解析秒数`() {
        val p = parse("""{"audio":"/v/1.mp3","audioDuration":12}""")!!
        assertEquals("https://example.com/v/1.mp3", p.audioUrl)
        assertEquals(12, p.audioDuration)
    }

    @Test
    fun `秒数可以是小数或字符串，无效时忽略`() {
        val cases = mapOf(
            "12.6" to 13, "\"8\"" to 8, "0.3" to 1,
            "0" to null, "-3" to null, "null" to null, "\"\"" to null, "\"abc\"" to null, "\"NaN\"" to null,
        )
        for ((value, expected) in cases) {
            assertEquals(expected, parse("""{"audio":"/v/1.mp3","audioDuration":$value}""")!!.audioDuration, value)
        }
        assertEquals(null, parse("""{"audio":"/v/1.mp3"}""")!!.audioDuration)
    }

    @Test
    fun `解析被回复的评论标识`() {
        assertEquals("42", parse("""{"text":"文字","replyToId":42}""")!!.replyToId)
        assertEquals(null, parse("""{"text":"文字","replyToId":""}""")!!.replyToId)
    }

    @Test
    fun `没有语音时不返回秒数`() {
        assertEquals(null, parse("""{"text":"文字","audioDuration":12}""")!!.audioDuration)
    }
}
