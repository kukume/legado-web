<script setup lang="ts">
import { NButton, NSpin } from 'naive-ui'
import type { ContentImage, Paragraph } from '@/utils/content'
import { pdfPageOf } from '@/utils/pdf'
import PdfPage from './PdfPage.vue'
import AuthorSayCard from './AuthorSayCard.vue'
import { reviewPlainText } from '@/utils/reviewContent'
import type { Segment } from './types'
import { t } from '@/i18n'
import { h, type FunctionalComponent, type PropType } from 'vue'
import { shiftMarks, type Highlighter, type Mark } from '@/utils/highlight'
import type { InlinePart } from '@/utils/content'

/**
 * 一段文字：有高亮规则匹配或手动标注时把这些部分包在 span 里，否则就是文字本身。
 * 手动标注的 span 带 data-mark（标注 id），点击时打开标注的操作菜单
 */
const HlText: FunctionalComponent<{ text: string; hl?: Highlighter | null; title?: boolean; marks?: Mark[] }> = (props) => {
  const parts = props.hl?.(props.text, props.title, props.marks)
  if (!parts) return props.text
  return parts.map((p) =>
    p.style ? h('span', { class: p.mark !== undefined ? 'hl hl-mark' : 'hl', style: p.style, 'data-mark': p.mark }, p.text) : p.text,
  )
}
HlText.props = { text: String, hl: Function as unknown as PropType<Highlighter | null>, title: Boolean, marks: Array as PropType<Mark[]> }

/**
 * 一章的正文：章节名、加载中 / 失败提示、段落和图片、段评数量。
 *
 * 多个根节点（不包一层元素）：上下翻页按正文容器的直接子元素逐行计算分页，
 * 朗读、书签按 data-para="章-段" 查找段落。
 */
const props = defineProps<{
  seg: Segment
  reviewCount: (index: number, pn: number) => number
  fmtReview: (n: number) => string
  imgSrc: (src: string) => string
  bookId: number
  /** 书籍作者（作家说没有名字时显示） */
  author?: string
  /** 滚动模式：图片懒加载、加载失败时显示“换源” */
  scrollMode?: boolean
  /** PDF 本地书：正文里的 pdfpage:N 由浏览器渲染 */
  pdfBookId?: number
  /** 高亮规则（没有可用的规则或已关闭时为空） */
  hl?: Highlighter | null
  /** 本章的手动标注，按段落序号分组（位置是段内偏移，见 utils/highlight 的 layoutMarks） */
  marks?: Map<number, Mark[]>
}>()

const isRow = (p?: Paragraph) => p?.type === 'text' && !!p.row

/** 段内有小图时文字分成几块：每块对应的标注 */
function partMarks(i: number, parts: InlinePart[], j: number): Mark[] | undefined {
  const m = props.marks?.get(i)
  if (!m) return undefined
  let off = 0
  for (let k = 0; k < j; k++) {
    const pk = parts[k]
    if ('text' in pk) off += pk.text.length
  }
  const pj = parts[j]
  return 'text' in pj ? shiftMarks(m, off, pj.text.length) : undefined
}

defineEmits<{
  /** 打开评论（pn 为 -1 时是标题旁的，-2 是章末的，-3 是作家说的） */
  review: [pn: number, text?: string]
  imgTap: [e: MouseEvent, img: ContentImage]
  /** 点击作家说里的图片，放大查看 */
  viewImage: [url: string]
  /** 段落图片加载完成（翻页模式重新分页） */
  imgLoad: []
  reload: []
  changeSource: []
}>()
</script>

<template>
  <h2 class="chapter-title"><hl-text :text="seg.title" :hl="hl" title /><span v-if="reviewCount(seg.index, -1)" class="review-badge title" @click.stop="$emit('review', -1, seg.title)">{{ fmtReview(reviewCount(seg.index, -1)) }}</span></h2>
  <div v-if="seg.loading" class="center small-pad"><n-spin size="small" /></div>
  <div v-else-if="seg.error" class="error">
    <p>{{ t('加载失败：{0}', [seg.error]) }}</p>
    <n-button size="small" @click.stop="$emit('reload')">{{ t('重试') }}</n-button>
    <n-button v-if="scrollMode" size="small" @click.stop="$emit('changeSource')">{{ t('换源') }}</n-button>
  </div>
  <template v-for="(p, i) in seg.paras" :key="i">
    <p v-if="p.type === 'text' && p.row" class="para row" :class="{ head: p.row.header, first: !isRow(seg.paras[i - 1]), last: !isRow(seg.paras[i + 1]) }" :style="{ '--cols': p.row.columns }" :data-para="`${seg.index}-${i}`"><span class="sep">{{ p.text[0] }}</span><template v-for="(c, j) in p.row.cells" :key="j"><span class="cell" :class="{ full: p.row.cells.length === 1 }"><hl-text :text="c.text" :hl="hl" :marks="shiftMarks(marks?.get(i), c.start, c.text.length)" /></span><span class="sep">{{ p.text[0] }}</span></template></p>
    <p v-else-if="p.type === 'text'" class="para" :data-para="`${seg.index}-${i}`"><template v-if="p.parts"><template v-for="(part, j) in p.parts" :key="j"><hl-text v-if="'text' in part" :text="part.text" :hl="hl" :marks="partMarks(i, p.parts, j)" /><img v-else class="inline-img" :class="{ clickable: part.img.clickable }" :src="imgSrc(part.img.display)" alt="" @click="$emit('imgTap', $event, part.img)" /></template></template><hl-text v-else :text="p.text" :hl="hl" :marks="marks?.get(i)" /><span v-if="p.last && reviewCount(seg.index, p.pn)" class="review-badge" @click.stop="$emit('review', p.pn, p.text)">{{ fmtReview(reviewCount(seg.index, p.pn)) }}</span></p>
    <pdf-page
      v-else-if="pdfBookId && pdfPageOf(p.img.display) !== null"
      :book-id="pdfBookId"
      :page="pdfPageOf(p.img.display)!"
      @load="$emit('imgLoad')"
    />
    <img
      v-else
      class="para-img"
      :class="{ full: p.img.style === 'full', clickable: p.img.clickable }"
      :src="imgSrc(p.img.display)"
      :loading="scrollMode ? 'lazy' : undefined"
      alt=""
      @load="$emit('imgLoad')"
      @click="$emit('imgTap', $event, p.img)"
    />
  </template>
  <template v-if="!seg.loading && !seg.error">
    <author-say-card
      v-if="seg.authorSay"
      :say="seg.authorSay"
      :book-id="bookId"
      :author="author"
      :reviews="reviewCount(seg.index, -3) ? fmtReview(reviewCount(seg.index, -3)) : ''"
      @review="$emit('review', -3, reviewPlainText(seg.authorSay.text))"
      @img-load="$emit('imgLoad')"
      @view-image="$emit('viewImage', $event)"
    />
    <div v-if="reviewCount(seg.index, -2)" class="end-reviews">
      <button @click.stop="$emit('review', -2)">{{ t('本章说 {0}', [fmtReview(reviewCount(seg.index, -2))]) }} ›</button>
    </div>
  </template>
</template>

<style scoped>
.chapter-title {
  /* 标题样式由阅读设置控制（--r-title-*，见 ReaderView） */
  display: var(--r-title-display, block);
  text-align: var(--r-title-align, left);
  font-size: var(--r-title-size, 1.4em);
  font-weight: 700;
  margin: var(--r-title-top, 0.4em) 0 var(--r-title-bottom, 1.2em);
  line-height: 1.4;
  letter-spacing: 0.02em;
}

.center {
  display: flex;
  align-items: center;
  justify-content: center;
}

.small-pad {
  height: 120px;
}

.para {
  margin: 0 0 var(--r-para-gap);
  text-indent: var(--r-indent);
  text-align: justify;
  word-break: break-word;
}

/* 本地书籍的表格：每行一个段落，各列等宽 */
.para.row {
  display: grid;
  grid-template-columns: repeat(var(--cols), minmax(0, 1fr));
  margin: 0;
  text-indent: 0;
  text-align: left;
  font-size: 0.9em;
  border: 1px solid color-mix(in srgb, currentColor 25%, transparent);
  border-top: 0;
  break-inside: avoid;
}

.para.row.first {
  border-top: 1px solid color-mix(in srgb, currentColor 25%, transparent);
}

.para.row.last {
  margin-bottom: var(--r-para-gap);
}

.para.row.head {
  font-weight: 600;
  background: color-mix(in srgb, currentColor 7%, transparent);
}

.para.row .cell {
  padding: 0.15em 0.5em;
  overflow-wrap: anywhere;
}

.para.row .cell + .sep + .cell {
  border-left: 1px solid color-mix(in srgb, currentColor 25%, transparent);
}

.para.row .cell.full {
  grid-column: 1 / -1;
}

/* 分隔符不显示，但保留在文字里：选中、标注按段内字数定位 */
.para.row .sep {
  position: absolute;
  font-size: 0;
}

/* 高亮规则匹配的文字（颜色等样式由规则决定，见 utils/highlight） */
.hl-mark {
  cursor: pointer;
}

.hl {
  -webkit-box-decoration-break: clone;
  box-decoration-break: clone;
}

/* 朗读中的段落（由朗读逻辑加上 class） */
.para.tts-active {
  background: rgba(255, 190, 0, 0.18);
  border-radius: 4px;
  box-shadow: 0 0 0 3px rgba(255, 190, 0, 0.18);
  transition: background 0.2s;
}

/* 不支持 CSS 高亮时：高亮书签所在的段落 */
.para.text-flash {
  animation: text-flash 2.2s ease;
}

@keyframes text-flash {
  0%, 60% {
    background-color: rgba(255, 190, 0, 0.35);
  }
  100% {
    background-color: transparent;
  }
}

/* 书源原生段评的评论数（与 App 一样显示在段尾） */
.review-badge {
  display: inline-block;
  margin-left: 0.35em;
  min-width: 1.6em;
  padding: 0 0.5em;
  font-size: 0.6em;
  line-height: 1.7;
  text-align: center;
  text-indent: 0;
  letter-spacing: 0;
  font-weight: normal;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  color: inherit;
  border-radius: 0.85em 0.85em 0.85em 0.25em;
  background: color-mix(in srgb, currentColor 9%, transparent);
  opacity: 0.6;
  vertical-align: 0.3em;
  cursor: pointer;
  user-select: none;
  transition: opacity 0.15s, background 0.15s;
}

.review-badge:hover {
  opacity: 1;
  background: color-mix(in srgb, currentColor 16%, transparent);
}

.review-badge.title {
  font-size: 0.48em;
  vertical-align: 0.4em;
  margin-left: 0.6em;
}

/* 章末的评论入口 */
.end-reviews {
  margin: 1.4em 0 0.4em;
  text-align: center;
  text-indent: 0;
  break-inside: avoid;
}

.end-reviews button {
  padding: 0.45em 1.4em;
  border: 0;
  border-radius: 2em;
  background: color-mix(in srgb, currentColor 8%, transparent);
  color: inherit;
  font: inherit;
  font-size: 0.8em;
  line-height: 1.6;
  opacity: 0.75;
  cursor: pointer;
}

.end-reviews button:hover {
  opacity: 1;
}

/* 段评气泡等与文字排在一起的小图 */
.inline-img {
  display: inline-block;
  /* 书源的气泡 SVG 往往四周留白较多，比文字稍大一些才看得清；不超过行高，不会撑高这一行 */
  height: min(1.5em, calc(var(--r-line-height) * 1em));
  width: auto;
  max-width: 4em;
  margin: 0 0 0 0.15em;
  vertical-align: -0.35em;
}

.inline-img.clickable,
.para-img.clickable {
  cursor: pointer;
}

.inline-img.clickable:hover,
.para-img.clickable:hover {
  opacity: 0.8;
}

.para-img {
  display: block;
  max-width: 100%;
  margin: 0.5em auto;
  border-radius: 4px;
}

.para-img.full {
  width: 100%;
}

.error {
  padding: 24px 0;
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
  font-size: 15px;
}

/* 错误原因来自书源，可能很长 */
.error p {
  max-width: 100%;
  overflow-wrap: anywhere;
}
</style>
