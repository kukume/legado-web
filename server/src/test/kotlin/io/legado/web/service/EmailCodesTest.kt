package io.legado.web.service

import io.legado.web.auth.BadRequestException
import io.legado.web.service.EmailCodes.Purpose
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EmailCodesTest {

    private var now = 1_000_000_000L
    private val codes = EmailCodes { now }

    private fun wrong(code: String) = if (code == "000000") "111111" else "000000"

    private fun assertInvalid(block: () -> Unit) =
        assertEquals("验证码已失效，请重新获取", assertFailsWith<BadRequestException> { block() }.message)

    @Test
    fun codeWorksOnce() {
        val i = codes.issue(Purpose.RESET, 1, "a@b.cc")
        assertTrue(Regex("\\d{6}").matches(i.code))
        assertEquals("a@b.cc", codes.consume(Purpose.RESET, i.ticket, " ${i.code} ").email)
        assertInvalid { codes.consume(Purpose.RESET, i.ticket, i.code) }
    }

    @Test
    fun wrongCodesUseUpAttempts() {
        val i = codes.issue(Purpose.RESET, 1, "a@b.cc")
        repeat(EmailCodes.MAX_ATTEMPTS) { assertFailsWith<BadRequestException> { codes.consume(Purpose.RESET, i.ticket, wrong(i.code)) } }
        assertInvalid { codes.consume(Purpose.RESET, i.ticket, i.code) }
    }

    @Test
    fun expiresAndIsReplacedByNewerCode() {
        val old = codes.issue(Purpose.RESET, 1, "a@b.cc")
        val new = codes.issue(Purpose.RESET, 1, "a@b.cc")
        assertInvalid { codes.consume(Purpose.RESET, old.ticket, old.code) }
        now += EmailCodes.TTL_MS
        assertInvalid { codes.consume(Purpose.RESET, new.ticket, new.code) }
    }

    /** 绑定用的验证码不能拿去重置密码，也不能由别的用户提交 */
    @Test
    fun codeIsLimitedToPurposeAndUser() {
        val i = codes.issue(Purpose.BIND, 1, "a@b.cc")
        assertInvalid { codes.consume(Purpose.RESET, i.ticket, i.code) }
        assertInvalid { codes.consume(Purpose.BIND, i.ticket, i.code, userId = 2) }
        assertEquals(1, codes.consume(Purpose.BIND, i.ticket, i.code, userId = 1).userId)
    }

    /** 账号不存在时也发 ticket，填对也不通过，表现与普通的输错一样 */
    @Test
    fun unknownAccountNeverPasses() {
        val i = codes.issue(Purpose.RESET, null, "")
        assertEquals("验证码错误", assertFailsWith<BadRequestException> { codes.consume(Purpose.RESET, i.ticket, i.code) }.message)
    }

    @Test
    fun limitsSending() {
        assertEquals(0, codes.acquire("k", 2, 60_000))
        assertEquals(60, codes.acquire("k", 2, 60_000))
        now += 60_000
        assertEquals(0, codes.acquire("k", 2, 60_000))
        now += 60_000
        assertEquals(3600 - 120, codes.acquire("k", 2, 60_000))
        assertEquals(0, codes.acquire("other", 2, 60_000))
        now += 3480_000
        assertEquals(0, codes.acquire("k", 2, 60_000))
    }
}
