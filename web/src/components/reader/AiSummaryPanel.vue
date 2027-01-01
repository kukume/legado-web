<script setup lang="ts">
/**
 * AI 章节梗概 / 前情提要：从底部弹出，边生成边显示。打开时才向服务器请求，关闭时停止生成。
 * 结果保存在服务器上，再次打开直接显示。配色跟随阅读主题（由阅读页传入）
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { NButton, NDrawer, NDrawerContent, NIcon, NSpin } from 'naive-ui'
import { CloseOutline, CopyOutline, RefreshOutline } from '@vicons/ionicons5'
import { aiApi, type AiKind } from '@/api'
import { ApiError } from '@/api/http'
import { copyText } from '@/utils/clipboard'
import { dragSheet } from '@/utils/sheetDrag'
import { t } from '@/i18n'

const props = defineProps<{
  show: boolean
  bookId: number
  kind: AiKind
  /** 章节梗概：这一章；前情提要：将要读的这一章（总结它前面的几章） */
  chapterIndex: number
  chapterTitle: string
  theme: { text: string; panel: string }
}>()
const emit = defineEmits<{ 'update:show': [v: boolean] }>()

const text = ref('')
const status = ref('')
const error = ref('')
const running = ref(false)
/** 模型因长度限制没有写完 */
const incomplete = ref(false)
const range = ref('')
const copied = ref(false)

const title = computed(() => (props.kind === 'recap' ? t('前情提要') : t('章节梗概')))
const subtitle = computed(() => (props.kind === 'recap' ? range.value : props.chapterTitle))
const vars = computed(() => ({ '--ai-bg': props.theme.panel, '--ai-text': props.theme.text }))

let ctrl: AbortController | null = null

function stop() {
  ctrl?.abort()
  ctrl = null
  running.value = false
}

async function load(refresh = false) {
  stop()
  const mine = new AbortController()
  ctrl = mine
  text.value = ''
  error.value = ''
  range.value = ''
  incomplete.value = false
  copied.value = false
  status.value = t('正在读取正文…')
  running.value = true
  let finished = false
  try {
    await aiApi.generate(props.bookId, props.kind, props.chapterIndex, refresh, (e) => {
      if (ctrl !== mine) return
      if (e.type === 'delta') text.value += e.text
      else if (e.type === 'progress') {
        if (e.stage === 'analyze') status.value = t('内容较长，正在整理第 {0}/{1} 段…', [e.done + 1, e.total])
        else if (e.stage === 'write') status.value = t('正在生成…')
        else status.value = e.total ? t('正在读取正文 {0}/{1}…', [e.done + 1, e.total]) : t('正在读取正文…')
      } else if (e.type === 'done') {
        finished = true
        text.value = e.content
        incomplete.value = !e.complete
        range.value = e.from && e.to ? (e.from === e.to ? e.from : `${e.from} ～ ${e.to}`) : ''
      } else if (e.type === 'error') {
        finished = true
        error.value = e.message
      }
    }, mine.signal)
    if (ctrl === mine && !finished) error.value = t('连接中断，请重试')
  } catch (e: any) {
    if (ctrl !== mine) return
    error.value = e instanceof ApiError ? e.message : finished ? '' : t('连接中断，请重试')
  } finally {
    if (ctrl === mine) {
      ctrl = null
      running.value = false
    }
  }
}

watch(() => props.show, (v) => (v ? load() : stop()), { immediate: true })
onBeforeUnmount(stop)

async function copy() {
  copied.value = await copyText(text.value)
}
</script>

<template>
  <n-drawer
    :show="show"
    placement="bottom"
    height="min(70%, 560px)"
    :auto-focus="false"
    class="ai-drawer"
    :style="vars"
    @update:show="(v: boolean) => emit('update:show', v)"
    @pointerdown="(e: PointerEvent) => dragSheet(e, () => emit('update:show', false))"
  >
    <n-drawer-content body-content-style="padding: 0; height: 100%" :native-scrollbar="true">
      <div class="sheet">
        <header class="top" data-sheet-handle>
          <div class="heading">
            <div class="kind">{{ title }}</div>
            <div v-if="subtitle" class="sub">{{ subtitle }}</div>
          </div>
          <button class="close" :aria-label="t('关闭')" @click="emit('update:show', false)"><n-icon :component="CloseOutline" size="20" /></button>
        </header>

        <div class="body" aria-live="polite" :aria-busy="running">
          <p v-if="text" class="text">{{ text }}</p>
          <div v-if="running && !text" class="status"><n-spin size="small" /><span>{{ status }}</span></div>
          <p v-if="error" class="error" role="alert">{{ error }}</p>
          <p v-if="incomplete" class="error">{{ t('模型没有写完，可以重新生成') }}</p>
        </div>

        <footer class="foot">
          <span class="note">{{ t('由 AI 生成，可能有误') }}</span>
          <n-button v-if="text && !running" size="small" quaternary @click="copy">
            <template #icon><n-icon :component="CopyOutline" /></template>{{ copied ? t('已复制') : t('复制') }}
          </n-button>
          <n-button v-if="!running" size="small" quaternary @click="load(!error)">
            <template #icon><n-icon :component="RefreshOutline" /></template>{{ error ? t('重试') : t('重新生成') }}
          </n-button>
        </footer>
      </div>
    </n-drawer-content>
  </n-drawer>
</template>

<style scoped>
.sheet {
  display: flex;
  flex-direction: column;
  height: 100%;
  background: var(--ai-bg);
  color: var(--ai-text);
}

.top,
.body,
.foot {
  width: 100%;
  max-width: 720px;
  margin: 0 auto;
  box-sizing: border-box;
}

.top {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 12px 8px 20px;
  flex-shrink: 0;
}

.heading {
  flex: 1;
  min-width: 0;
}

.kind {
  font-size: 17px;
  font-weight: 600;
}

.sub {
  margin-top: 2px;
  font-size: 12px;
  opacity: 0.65;
  overflow-wrap: anywhere;
}

.close {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: inherit;
  opacity: 0.6;
  cursor: pointer;
}

.close:hover {
  opacity: 1;
  background: color-mix(in srgb, currentColor 8%, transparent);
}

.body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 4px 20px 12px;
}

.text {
  margin: 0;
  font-size: 15px;
  line-height: 1.8;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.status {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 16px 0;
  font-size: 14px;
  opacity: 0.8;
}

.error {
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.6;
  opacity: 0.85;
}

.foot {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px calc(8px + env(safe-area-inset-bottom)) 20px;
  flex-shrink: 0;
}

.note {
  flex: 1;
  font-size: 12px;
  opacity: 0.6;
}
</style>
