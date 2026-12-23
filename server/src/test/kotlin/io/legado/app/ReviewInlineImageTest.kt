package io.legado.app

import io.legado.app.model.analyzeRule.ReviewRuleParser.absoluteInlineImages
import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewInlineImageTest {

    private val base = "https://example.com/api/review?id=1"

    @Test
    fun `相对地址补全`() {
        assertEquals(
            """好<img src="https://example.com/e/1.png" alt="[笑]">啊""",
            absoluteInlineImages("""好<img src="/e/1.png" alt="[笑]">啊""", base),
        )
        assertEquals("<img src='https://cdn.test/1.png'>", absoluteInlineImages("<img src='//cdn.test/1.png'>", base))
        assertEquals("<img class=e src=https://example.com/api/1.png>", absoluteInlineImages("<img class=e src=1.png>", base))
    }

    @Test
    fun `完整地址和普通文字不变`() {
        for (s in listOf("""<img src="https://a.test/1.png">""", """<img src="data:image/png;base64,AAAA">""", "a < b \$1 [笑]", "")) {
            assertEquals(s, absoluteInlineImages(s, base))
        }
        assertEquals(null, absoluteInlineImages(null, base))
    }
}
