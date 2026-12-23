package io.legado.web.service

import io.legado.web.auth.BadRequestException
import io.legado.web.i18n.Messages.Lang
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MailServiceTest {

    @Test
    fun normalizesEmail() {
        assertEquals("a.b+c@x-y.example.com", MailService.normalizeEmail(" A.b+c@X-y.Example.com "))
        listOf("", "a", "a@b", "a@b.c", "a@@b.com", "a b@c.com", "a@b.com\r\nBcc: x@y.com", "a@-b.com", "a@b.com,c@d.com").forEach {
            assertFailsWith<BadRequestException>(it) { MailService.normalizeEmail(it) }
        }
    }

    @Test
    fun cleansGoogleAppPassword() {
        assertEquals("abcdefghijklmnop", MailService.cleanPassword(" abcd efgh ijkl mnop "))
        assertEquals("my pass word", MailService.cleanPassword("my pass word"))
    }

    @Test
    fun templatesEscapeAndTranslate() {
        val c = MailTemplates.resetCode("小明", "012345")
        val zh = MailTemplates.html(c, "<b>站点&", Lang.ZH_CN)
        assertTrue("&lt;b&gt;站点&amp;" in zh && "012345" in zh && "您好，小明" in zh)
        assertFalse("<b>站点" in zh)
        assertTrue("012345" in MailTemplates.text(c, "站点", Lang.ZH_CN))
        // 英文邮件里除了用户名、站点名都要翻译
        for (m in listOf(MailTemplates.bindCode("bob", "012345"), MailTemplates.resetCode("bob", "012345"), MailTemplates.test())) {
            val en = MailTemplates.html(m, "Site", Lang.EN) + MailTemplates.text(m, "Site", Lang.EN)
            assertFalse(Regex("[一-鿿]").containsMatchIn(en), en)
        }
    }
}
