<script setup lang="ts">
/** 作家说：作者在章末写的话，显示在正文后面，右下角是它的评论入口 */
import { ref } from 'vue'
import { proxyImage } from '@/api/http'
import type { AuthorSay } from '@/api/types'
import ReviewText from '@/components/ReviewText.vue'
import { t } from '@/i18n'

const props = defineProps<{
  say: AuthorSay
  bookId: number
  /** 书籍作者：书源没有返回名字时显示 */
  author?: string
  /** 评论数（已格式化），没有评论时为空 */
  reviews: string
}>()
defineEmits<{ review: []; imgLoad: []; viewImage: [url: string] }>()

const avatarBroken = ref(false)
const img = (url: string, avatar = false) => proxyImage(url, { bookId: props.bookId, avatar })
</script>

<template>
  <!-- 图片（包括文字里的）加载后会改变高度，翻页模式要重新分页 -->
  <section class="author-say">
    <div class="head">
      <img v-if="say.avatar && !avatarBroken" class="avatar" :src="img(say.avatar, true)" alt="" @error="avatarBroken = true" />
      <span class="name">{{ say.name || author }}</span>
      <span class="tag">{{ t('作家说') }}</span>
      <span v-if="say.time" class="time">{{ say.time }}</span>
    </div>
    <div v-if="say.text" class="text"><review-text :content="say.text" :book-id="bookId" @img-load="$emit('imgLoad')" @view-image="$emit('viewImage', $event)" /></div>
    <img v-if="say.img" class="pic" :src="img(say.img)" alt="" @load="$emit('imgLoad')" @click.stop="$emit('viewImage', img(say.img))" />
    <div v-if="reviews" class="foot"><button class="link" @click.stop="$emit('review')">{{ t('{0} 条评论', [reviews]) }} ›</button></div>
  </section>
</template>

<style scoped>
.author-say {
  margin: 1.6em 0 0;
  padding: 0.9em 1em;
  border-radius: 10px;
  background: color-mix(in srgb, currentColor 5%, transparent);
  font-size: 0.85em;
  line-height: 1.7;
  text-indent: 0;
  break-inside: avoid;
}

.head {
  display: flex;
  align-items: center;
  gap: 0.5em;
  margin-bottom: 0.4em;
}

.avatar {
  width: 1.8em;
  height: 1.8em;
  border-radius: 50%;
  object-fit: cover;
  flex-shrink: 0;
}

.name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 600;
}

.tag {
  flex-shrink: 0;
  padding: 0 0.5em;
  border-radius: 4px;
  font-size: 0.8em;
  background: color-mix(in srgb, currentColor 10%, transparent);
}

.time {
  flex-shrink: 0;
  margin-left: auto;
  font-size: 0.85em;
  opacity: 0.55;
}

.text {
  white-space: pre-wrap;
  word-break: break-word;
}

.pic {
  display: block;
  max-width: 100%;
  max-height: 16em;
  margin-top: 0.5em;
  border-radius: 6px;
  cursor: zoom-in;
}

.foot {
  margin-top: 0.3em;
  text-align: right;
}

.link {
  padding: 0.2em 0;
  border: 0;
  background: none;
  color: inherit;
  font: inherit;
  opacity: 0.6;
  cursor: pointer;
}

.link:hover {
  opacity: 1;
}
</style>
