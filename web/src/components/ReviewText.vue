<script setup lang="ts">
/**
 * 评论文字，里面可以夹带 <img>：小图是表情，和文字一样高；超过 PICTURE_SIZE 的是正常图片，单独成行显示。
 * 加载失败时显示替代文字
 */
import { computed, nextTick, ref } from 'vue'
import { proxyImage } from '@/api/http'
import { parseReviewContent } from '@/utils/reviewContent'

const props = defineProps<{ content: string | null | undefined; bookId: number }>()

const emit = defineEmits<{
  /** 图片加载完成并按大小排好 */
  imgLoad: []
  /** 点击正常图片（表情不能点） */
  viewImage: [url: string]
}>()

/** 图片原始宽或高超过这个像素数就不是表情（常见的表情素材在 160 以内） */
const PICTURE_SIZE = 160

const parts = computed(() => parseReviewContent(props.content))
const broken = ref(new Set<string>())
const pictures = ref(new Set<string>())

// 和头像一样不占用书源的并发率
function url(src: string) {
  return proxyImage(src, { bookId: props.bookId, avatar: true })
}

async function onLoad(e: Event, part: { src: string; emoji: boolean }) {
  const { naturalWidth, naturalHeight } = e.target as HTMLImageElement
  if (!part.emoji && Math.max(naturalWidth, naturalHeight) > PICTURE_SIZE) pictures.value = new Set(pictures.value).add(part.src)
  await nextTick()
  emit('imgLoad')
}

function onClick(e: MouseEvent, src: string) {
  if (!pictures.value.has(src)) return
  e.stopPropagation()
  emit('viewImage', url(src))
}

function onError(src: string) {
  broken.value = new Set(broken.value).add(src)
}
</script>

<template>
  <span><template v-for="(p, i) in parts" :key="i"><template v-if="'text' in p">{{ p.text }}</template><template v-else-if="broken.has(p.src)">{{ p.alt }}</template><img v-else :class="pictures.has(p.src) ? 'picture' : 'emoji'" :src="url(p.src)" :alt="p.alt" loading="lazy" @load="onLoad($event, p)" @click="onClick($event, p.src)" @error="onError(p.src)" /></template></span>
</template>

<style scoped>
.emoji {
  display: inline-block;
  height: 1.4em;
  width: auto;
  max-width: 100%;
  margin: 0 1px;
  object-fit: contain;
  vertical-align: -0.3em;
}

/* 与评论的配图（ReviewDrawer 的 .content-img）一样大 */
.picture {
  display: block;
  max-width: min(260px, 100%);
  max-height: 260px;
  margin: 4px 0;
  border-radius: 8px;
  cursor: zoom-in;
}
</style>
