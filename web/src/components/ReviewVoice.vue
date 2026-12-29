<script lang="ts">
/** 正在播放的语音：同时只播放一条 */
let playingAudio: HTMLAudioElement | null = null
</script>

<script setup lang="ts">
/** 评论里的语音条：时长以书源返回的秒数为准，没有返回时播放后从音频里读取 */
import { computed, onBeforeUnmount, ref } from 'vue'
import { NIcon, useThemeVars } from 'naive-ui'
import { PauseCircle, PlayCircle, RefreshCircle } from '@vicons/ionicons5'
import { proxyAudio } from '@/api/http'
import { t } from '@/i18n'

const props = defineProps<{ url: string; seconds?: number | null; bookId: number }>()

/** 强调色跟随阅读主题的深浅（由阅读页的 n-config-provider 提供） */
const themeVars = useThemeVars()
const audio = ref<HTMLAudioElement | null>(null)
const state = ref<'idle' | 'loading' | 'playing' | 'paused' | 'error'>('idle')
const current = ref(0)
/** 音频的真实时长，加载后才知道 */
const duration = ref(0)

const src = computed(() => proxyAudio(props.url, props.bookId))
const active = computed(() => state.value === 'playing' || state.value === 'loading')
const started = computed(() => state.value !== 'idle' && state.value !== 'error')

function fmt(s: number) {
  const n = Math.max(0, Math.round(s))
  return n < 60 ? `${n}″` : `${Math.floor(n / 60)}′${String(n % 60).padStart(2, '0')}″`
}

/**
 * 播放时显示剩余时间。总时长以书源返回的秒数为准：音频的实际时长常差零点几秒，
 * 换成它的话，播放后会从 6″ 变成 7″。剩余时间按播放比例换算，两者不一致时也正好在播完时归零
 */
const label = computed(() => {
  const total = props.seconds || duration.value
  if (!total) return t('语音')
  if (!started.value) return fmt(total)
  return fmt(total * (1 - (duration.value ? Math.min(1, current.value / duration.value) : 0)))
})

/** 声波只是装饰：高低由地址算出，同一条语音每次都一样；播放过的部分变为强调色，兼作进度条 */
const BARS = 26
const bars = computed(() => {
  let h = 2166136261
  for (const c of props.url) h = Math.imul(h ^ c.charCodeAt(0), 16777619)
  return Array.from({ length: BARS }, (_, i) => {
    h = Math.imul(h ^ (h >>> 13) ^ i, 1540483477)
    const noise = ((h >>> 8) & 255) / 255
    return Math.round(24 + 50 * noise + 26 * Math.abs(Math.sin(i * 0.55)))
  })
})
const played = computed(() => (duration.value ? (current.value / duration.value) * BARS : 0))

async function toggle() {
  const el = audio.value
  if (!el) return
  if (active.value) {
    el.pause()
    return
  }
  if (state.value === 'error') el.load()
  if (playingAudio !== el) playingAudio?.pause()
  playingAudio = el
  state.value = 'loading'
  try {
    await el.play()
  } catch (e) {
    // 还没开始播放就暂停、切换到另一条时也会到这里，不算失败
    state.value = (e as DOMException).name === 'AbortError' ? 'paused' : 'error'
  }
}

function onMeta() {
  const d = audio.value?.duration ?? 0
  duration.value = Number.isFinite(d) ? d : 0
}

function onPause() {
  if (state.value !== 'error') state.value = 'paused'
}

function onEnded() {
  state.value = 'idle'
  current.value = 0
}

function seek(e: Event) {
  if (audio.value) audio.value.currentTime = Number((e.target as HTMLInputElement).value)
}

onBeforeUnmount(() => {
  const el = audio.value
  el?.pause()
  if (playingAudio === el) playingAudio = null
})
</script>

<template>
  <div class="voice" :class="state" :style="{ '--voice-accent': themeVars.primaryColor, '--voice-error': themeVars.errorColor }">
    <button class="toggle" :aria-label="active ? t('暂停') : t('播放语音')" @click="toggle" @keydown.space.stop>
      <n-icon :component="state === 'error' ? RefreshCircle : active ? PauseCircle : PlayCircle" size="28" />
      <span v-if="state === 'error'">{{ t('语音播放失败，点击重试') }}</span>
    </button>
    <template v-if="state !== 'error'">
      <div class="wave" @click="!duration && toggle()">
        <i v-for="(h, i) in bars" :key="i" :class="{ on: i < played }" :style="{ height: h + '%' }" />
        <input
          v-if="duration"
          class="seek"
          type="range"
          min="0"
          :max="duration"
          step="0.1"
          :value="current"
          :aria-label="t('播放进度')"
          @input="seek"
        />
      </div>
      <span class="time">{{ label }}</span>
    </template>
    <audio
      ref="audio"
      :src="src"
      preload="none"
      @loadedmetadata="onMeta"
      @durationchange="onMeta"
      @timeupdate="current = audio?.currentTime ?? 0"
      @playing="state = 'playing'"
      @waiting="state = 'loading'"
      @pause="onPause"
      @ended="onEnded"
      @error="state = 'error'"
    />
  </div>
</template>

<style scoped>
/* 形状与正文里的段评气泡一致：左下角是尖的 */
.voice {
  display: flex;
  align-items: center;
  gap: 10px;
  width: fit-content;
  max-width: 100%;
  box-sizing: border-box;
  margin: 4px 0 2px;
  padding: 4px 14px 4px 5px;
  border-radius: 18px 18px 18px 5px;
  background: color-mix(in srgb, var(--voice-accent) 11%, transparent);
  font-size: 13px;
  line-height: 1.4;
  transition: background 0.15s;
}

.voice:hover,
.voice.playing {
  background: color-mix(in srgb, var(--voice-accent) 17%, transparent);
}

.toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0;
  border: 0;
  border-radius: 14px;
  background: none;
  color: var(--voice-accent);
  font: inherit;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.voice.loading .toggle,
.voice.loading .wave {
  animation: voice-loading 1s ease-in-out infinite alternate;
}

.wave {
  position: relative;
  display: flex;
  align-items: center;
  gap: 2px;
  height: 22px;
  min-width: 0;
  overflow: hidden;
  cursor: pointer;
}

.wave i {
  flex-shrink: 0;
  width: 2.5px;
  border-radius: 2px;
  background: currentColor;
  opacity: 0.28;
  transition: opacity 0.15s, background 0.15s;
}

.wave i.on {
  background: var(--voice-accent);
  opacity: 1;
}

/* 透明的滑块盖在声波上：点击、拖动和键盘都能调进度 */
.seek {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  margin: 0;
  opacity: 0;
  cursor: pointer;
}

.wave:has(.seek:focus-visible) {
  outline: 2px solid var(--voice-accent);
  outline-offset: 2px;
  border-radius: 4px;
}

/* 固定最小宽度，倒计时时气泡不会忽宽忽窄 */
.time {
  min-width: 2.6em;
  text-align: right;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  opacity: 0.65;
}

.voice.error {
  background: color-mix(in srgb, var(--voice-error) 10%, transparent);
}

.voice.error .toggle {
  color: var(--voice-error);
}

@keyframes voice-loading {
  to {
    opacity: 0.45;
  }
}

@media (prefers-reduced-motion: reduce) {
  .voice .toggle,
  .voice .wave {
    animation: none !important;
  }
}
</style>
