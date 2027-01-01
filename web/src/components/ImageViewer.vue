<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { NIcon, useMessage } from 'naive-ui'
import { AddOutline, Close, DownloadOutline, RemoveOutline, ScanOutline } from '@vicons/ionicons5'
import { t } from '@/i18n'

/**
 * 图片查看（正文插图、评论里的图片）：全屏显示，滚轮 / 双指缩放、双击放大还原、拖动平移，可以保存图片。
 * Esc、单击图片或点空白处关闭
 */
const props = defineProps<{ src: string }>()
const show = defineModel<boolean>('show', { default: false })
const message = useMessage()

const MIN = 1
const MAX = 6
const view = reactive({ scale: 1, x: 0, y: 0 })
const rootEl = ref<HTMLElement | null>(null)
const imgEl = ref<HTMLImageElement | null>(null)
const failed = ref(false)

function reset() {
  view.scale = 1
  view.x = 0
  view.y = 0
}
watch(() => [show.value, props.src], () => {
  cancelTap()
  reset()
  failed.value = false
})

const transform = computed(() => `translate(${view.x}px, ${view.y}px) scale(${view.scale})`)

/** 平移不超出图片边缘：比屏幕大的方向最多拖到边缘对齐屏幕，比屏幕小的方向保持居中 */
function clamp() {
  const root = rootEl.value
  const img = imgEl.value
  if (!root || !img) return
  const maxX = Math.max(0, (img.offsetWidth * view.scale - root.clientWidth) / 2)
  const maxY = Math.max(0, (img.offsetHeight * view.scale - root.clientHeight) / 2)
  view.x = Math.min(maxX, Math.max(-maxX, view.x))
  view.y = Math.min(maxY, Math.max(-maxY, view.y))
}

/** 以 (cx, cy)（相对画面中心）为中心缩放到 next */
function zoomTo(next: number, cx = 0, cy = 0) {
  cancelTap()
  const s = Math.min(MAX, Math.max(MIN, next))
  const k = s / view.scale
  view.x = cx - (cx - view.x) * k
  view.y = cy - (cy - view.y) * k
  view.scale = s
  if (s === MIN) reset()
  else clamp()
}

function center(e: { clientX: number; clientY: number }) {
  return { cx: e.clientX - window.innerWidth / 2, cy: e.clientY - window.innerHeight / 2 }
}

function onWheel(e: WheelEvent) {
  const { cx, cy } = center(e)
  zoomTo(view.scale * (e.deltaY < 0 ? 1.15 : 1 / 1.15), cx, cy)
}

// ---------- 拖动、双指缩放 ----------
const pointers = new Map<number, { x: number; y: number }>()
let pinch: { dist: number; scale: number } | null = null
/** 按下后移动超过这个距离算拖动，松手不算点击 */
const TAP_SLOP = 6
const DOUBLE_TAP_MS = 280
let start = { x: 0, y: 0 }
let moved = false
/** 单击图片后等一会儿再关闭，期间再次按下则是双击 */
let tapTimer: ReturnType<typeof setTimeout> | undefined
let secondTap = false

function cancelTap() {
  clearTimeout(tapTimer)
  tapTimer = undefined
}

function onPointerDown(e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
  if (pointers.size === 1) {
    start = { x: e.clientX, y: e.clientY }
    moved = false
    secondTap = tapTimer !== undefined
    cancelTap()
  } else {
    moved = true
  }
  if (pointers.size === 2) {
    const [a, b] = [...pointers.values()]
    pinch = { dist: Math.hypot(a.x - b.x, a.y - b.y), scale: view.scale }
  }
}

function onPointerMove(e: PointerEvent) {
  const prev = pointers.get(e.pointerId)
  if (!prev) return
  const cur = { x: e.clientX, y: e.clientY }
  pointers.set(e.pointerId, cur)
  if (pointers.size === 2 && pinch) {
    const [a, b] = [...pointers.values()]
    const { cx, cy } = center({ clientX: (a.x + b.x) / 2, clientY: (a.y + b.y) / 2 })
    zoomTo(pinch.scale * (Math.hypot(a.x - b.x, a.y - b.y) / pinch.dist), cx, cy)
  } else if (pointers.size === 1) {
    if (Math.hypot(cur.x - start.x, cur.y - start.y) > TAP_SLOP) moved = true
    if (view.scale > 1) {
      view.x += cur.x - prev.x
      view.y += cur.y - prev.y
      clamp()
    }
  }
}

function onPointerUp(e: PointerEvent) {
  pointers.delete(e.pointerId)
  if (pointers.size < 2) pinch = null
}

/**
 * 点空白处立即关闭，单击图片稍后关闭，双击图片放大 / 还原（拖动、缩放后松手不算）。
 * 按图片的实际范围判断：拖动时捕获了指针，click 的 target 总是外层
 */
function onClick(e: MouseEvent) {
  if (moved) return
  const r = imgEl.value?.getBoundingClientRect()
  const inside = r && e.clientX >= r.left && e.clientX <= r.right && e.clientY >= r.top && e.clientY <= r.bottom
  if (!inside) {
    show.value = false
  } else if (secondTap) {
    const { cx, cy } = center(e)
    zoomTo(view.scale > 1 ? 1 : 2.5, cx, cy)
  } else {
    cancelTap()
    tapTimer = setTimeout(() => {
      tapTimer = undefined
      show.value = false
    }, DOUBLE_TAP_MS)
  }
}

async function save() {
  try {
    const res = await fetch(props.src)
    if (!res.ok) throw new Error(String(res.status))
    const blob = await res.blob()
    const ext = (blob.type.split('/')[1] || 'jpg').replace('jpeg', 'jpg').replace(/\+.*/, '')
    const a = document.createElement('a')
    a.href = URL.createObjectURL(blob)
    a.download = `image-${Date.now()}.${ext}`
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 1000)
  } catch {
    message.error(t('保存图片失败'))
  }
}

function onKey(e: KeyboardEvent) {
  if (!show.value) return
  if (e.key === 'Escape') show.value = false
  else if (e.key === '+' || e.key === '=') zoomTo(view.scale * 1.25)
  else if (e.key === '-') zoomTo(view.scale / 1.25)
  else if (e.key === '0') reset()
  else return
  e.preventDefault()
  e.stopPropagation()
}
// 捕获阶段处理，避免按键同时触发阅读页的翻页快捷键
window.addEventListener('keydown', onKey, true)
// 旋转屏幕、调整窗口大小后重新限制位置
window.addEventListener('resize', clamp)
onBeforeUnmount(() => {
  cancelTap()
  window.removeEventListener('keydown', onKey, true)
  window.removeEventListener('resize', clamp)
})
</script>

<template>
  <Teleport to="body">
    <transition name="iv-fade">
      <div
        v-if="show"
        ref="rootEl"
        class="image-viewer"
        @click="onClick"
        @wheel.prevent="onWheel"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
      >
        <img
          v-if="!failed"
          ref="imgEl"
          :src="src"
          alt=""
          draggable="false"
          :style="{ transform }"
          :class="{ zoomed: view.scale > 1 }"
          @error="failed = true"
        />
        <div v-else class="iv-error">{{ t('图片加载失败') }}</div>

        <div class="iv-toolbar" @click.stop @pointerdown.stop>
          <button :title="t('缩小')" @click="zoomTo(view.scale / 1.25)"><n-icon :component="RemoveOutline" size="20" /></button>
          <span class="iv-scale">{{ Math.round(view.scale * 100) }}%</span>
          <button :title="t('放大')" @click="zoomTo(view.scale * 1.25)"><n-icon :component="AddOutline" size="20" /></button>
          <button :title="t('还原')" @click="reset"><n-icon :component="ScanOutline" size="20" /></button>
          <button :title="t('保存图片')" @click="save"><n-icon :component="DownloadOutline" size="20" /></button>
          <button :title="t('关闭')" @click="show = false"><n-icon :component="Close" size="20" /></button>
        </div>
      </div>
    </transition>
  </Teleport>
</template>

<style scoped>
.image-viewer {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.88);
  touch-action: none;
  user-select: none;
}

.image-viewer img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
  transition: transform 0.12s ease-out;
  cursor: zoom-in;
}

.image-viewer img.zoomed {
  cursor: grab;
}

.iv-error {
  color: #ddd;
  font-size: 14px;
}

.iv-toolbar {
  position: absolute;
  left: 50%;
  bottom: calc(20px + env(safe-area-inset-bottom));
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 4px 6px;
  border-radius: 22px;
  background: rgba(40, 40, 40, 0.85);
  color: #eee;
}

.iv-toolbar button {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 50%;
  background: none;
  color: inherit;
  cursor: pointer;
}

.iv-toolbar button:hover {
  background: rgba(255, 255, 255, 0.12);
}

.iv-scale {
  min-width: 44px;
  text-align: center;
  font-size: 12px;
  opacity: 0.8;
}

.iv-fade-enter-active,
.iv-fade-leave-active {
  transition: opacity 0.15s;
}

.iv-fade-enter-from,
.iv-fade-leave-to {
  opacity: 0;
}
</style>
