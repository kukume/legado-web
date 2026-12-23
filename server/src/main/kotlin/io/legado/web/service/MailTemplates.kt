package io.legado.web.service

import io.legado.web.i18n.Messages

/** 一封邮件的内容，文字都是简体中文原文，生成时按语言翻译（resources/i18n/en.json） */
class MailContent(
    val title: String,
    /** 正文各段 */
    val lines: List<String>,
    val code: String? = null,
    /** 验证码下面的小字 */
    val note: String? = null,
)

/**
 * 邮件样式：与网页相同的米色纸张配色，深色模式的邮件客户端显示深色。
 * 邮件客户端大多不支持外部样式和 flex 布局，所以用表格加行内样式；图标作为附件嵌入，不用加载外部图片
 */
object MailTemplates {

    const val LOGO_CID = "logo@legado-web"

    fun bindCode(username: String, code: String) = MailContent(
        "绑定邮箱",
        listOf("您好，$username：", "您正在绑定这个邮箱，请在网页上输入下面的验证码。绑定后可以用它重置密码。"),
        code, "10 分钟内有效。如果不是您本人操作，请忽略这封邮件。",
    )

    fun resetCode(username: String, code: String) = MailContent(
        "重置密码",
        listOf("您好，$username：", "我们收到了重置密码的请求，请在网页上输入下面的验证码，然后设置新密码。"),
        code, "10 分钟内有效，请不要告诉任何人。如果不是您本人操作，请忽略这封邮件，密码不会改变。",
    )

    fun test() = MailContent("测试邮件", listOf("收到这封邮件，说明邮件设置正确。用户现在可以绑定邮箱、自行重置密码了。"))

    fun text(c: MailContent, site: String, lang: Messages.Lang): String = buildList {
        c.lines.forEach { add(tr(it, lang)) }
        c.code?.let { add("    $it") }
        c.note?.let { add(tr(it, lang)) }
        add("—— $site")
    }.joinToString("\n\n")

    fun html(c: MailContent, site: String, lang: Messages.Lang): String {
        val name = esc(site)
        val title = esc(tr(c.title, lang))
        val body = c.lines.joinToString("") {
            """<p class="text" style="margin:0 0 12px;font-size:15px;line-height:1.75;color:#2b2419;word-break:break-word">${esc(tr(it, lang))}</p>"""
        }
        // 用 letter-spacing 拉开间距而不是插入空格，复制出来仍是连续的数字；左边补上同样的宽度才能居中
        val code = c.code?.let {
            """<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="margin:22px 0 18px"><tr>
<td class="code" align="center" style="padding:20px 8px;background:#f6f1e7;border:1px solid #e6dccb;border-radius:12px;font-family:Menlo,Consolas,'Courier New',monospace;font-size:32px;line-height:1.2;font-weight:700;letter-spacing:8px;text-indent:8px;color:#9c6b30">$it</td>
</tr></table>"""
        }.orEmpty()
        val note = c.note?.let {
            """<p class="muted" style="margin:0;font-size:13px;line-height:1.7;color:#7a6d5a">${esc(tr(it, lang))}</p>"""
        }.orEmpty()
        val footer = esc(tr("这封邮件由系统自动发送，请不要回复。", lang))
        val htmlLang = when (lang) {
            Messages.Lang.ZH_CN -> "zh-CN"
            Messages.Lang.ZH_TW -> "zh-TW"
            Messages.Lang.EN -> "en"
        }
        return """<!DOCTYPE html>
<html lang="$htmlLang"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><meta name="supported-color-schemes" content="light dark"><title>$title</title>
<style>
@media (prefers-color-scheme: dark) {
  .bg { background: #16140f !important; }
  .card { background: #211e18 !important; border-color: #373126 !important; }
  .text, .title, .site { color: #e8e0d2 !important; }
  .muted { color: #a39886 !important; }
  .code { background: #16140f !important; border-color: #373126 !important; color: #d4a15c !important; }
}
</style></head>
<body class="bg" style="margin:0;padding:0;background:#f6f1e7;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',Roboto,sans-serif">
<table class="bg" role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background:#f6f1e7"><tr><td align="center" style="padding:32px 14px">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px">
<tr><td align="center" style="padding:0 0 18px">
<img src="cid:$LOGO_CID" width="48" height="48" alt="" style="display:block;border:0;border-radius:11px">
<div class="site" style="padding-top:10px;font-size:17px;font-weight:600;color:#2b2419">$name</div>
</td></tr>
<tr><td class="card" style="padding:28px 26px;background:#fffdf8;border:1px solid #e6dccb;border-radius:14px">
<h1 class="title" style="margin:0 0 16px;font-size:20px;line-height:1.4;font-weight:600;color:#2b2419">$title</h1>
$body$code$note
</td></tr>
<tr><td class="muted" align="center" style="padding:18px 8px 0;font-size:12px;line-height:1.6;color:#7a6d5a">$footer</td></tr>
</table></td></tr></table></body></html>"""
    }

    private fun tr(s: String, lang: Messages.Lang) = Messages.translate(s, lang)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
