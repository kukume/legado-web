/** 评论文字的一段：文字，或夹在文字里的图片（emoji 为 true 时书源指明是表情，否则按图片大小判断） */
export type ReviewPart = { text: string } | { src: string; alt: string; emoji: boolean }

const imgTag = /<img\b(?:"[^"]*"|'[^']*'|[^'">])*>/gi

/**
 * 把评论里的 <img> 拆出来显示成图片，其余内容（包括别的标签）一律当普通文字。
 * 评论是任何人都能写的，所以只取图片地址、替代文字和是否表情（class="emoji"）；带参数的地址（“,{...}”、“{{js}}”等）
 * 可能让服务器执行脚本，不加载，只显示替代文字
 */
export function parseReviewContent(content: string | null | undefined): ReviewPart[] {
  if (!content) return []
  const parts: ReviewPart[] = []
  let last = 0
  for (const m of content.matchAll(imgTag)) {
    if (m.index > last) parts.push({ text: content.slice(last, m.index) })
    last = m.index + m[0].length
    // DOMParser 生成的文档不会加载图片，也不会执行事件属性
    const el = new DOMParser().parseFromString(m[0], 'text/html').querySelector('img')
    const src = el?.getAttribute('src')?.trim() ?? ''
    const alt = el?.getAttribute('alt') ?? ''
    if (isPlainImageUrl(src)) parts.push({ src, alt, emoji: el?.classList.contains('emoji') ?? false })
    else if (alt) parts.push({ text: alt })
  }
  if (last < content.length) parts.push({ text: content.slice(last) })
  return parts
}

function isPlainImageUrl(src: string): boolean {
  if (/^data:image\/[\w.+-]+;base64,[\w+/=\s]+$/i.test(src)) return true
  return /^https?:\/\/[^\s{}<>]+$/i.test(src) && !/@js:/i.test(src)
}

/** 去掉图片，只留文字（图片换成替代文字） */
export function reviewPlainText(content: string | null | undefined): string {
  return parseReviewContent(content).map((p) => ('text' in p ? p.text : p.alt)).join('')
}
