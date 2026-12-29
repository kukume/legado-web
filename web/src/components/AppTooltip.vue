<script setup lang="ts">
import { ref } from 'vue'
import { NTooltip } from 'naive-ui'

/**
 * 小提示：#trigger 为触发的元素，默认插槽为提示内容，始终完整显示在屏幕内。
 * naive-ui 的气泡只会上下翻转、不会左右避让，手机上触发的元素靠近屏幕边缘时会超出屏幕，所以都用这个组件
 */
defineProps<{
  /** 触发的元素只用来看说明（没有点击操作）：触屏上点一下显示。否则触屏上不显示，点击时只执行操作 */
  help?: boolean
}>()

const touch = typeof window !== 'undefined' && matchMedia('(pointer: coarse)').matches

/** 气泡离屏幕边缘至少留这么宽 */
const EDGE = 12
const MAX_WIDTH = 320

const anchor = ref<HTMLElement | null>(null)
const placement = ref<'top' | 'top-start' | 'top-end'>('top')
const maxWidth = ref(MAX_WIDTH)

/**
 * 打开时按触发元素的位置决定气泡往哪边展开：居中放得下就居中；放不下时元素在右半边向左展开、在左半边向右展开，
 * 宽度不超过元素到屏幕边缘的距离
 */
function onShow(show: boolean) {
  if (!show || !anchor.value) return
  const r = anchor.value.getBoundingClientRect()
  const vw = document.documentElement.clientWidth
  const center = r.left + r.width / 2
  const width = Math.min(MAX_WIDTH, vw - EDGE * 2)
  if (center - width / 2 >= EDGE && center + width / 2 <= vw - EDGE) {
    placement.value = 'top'
    maxWidth.value = width
  } else if (center > vw / 2) {
    placement.value = 'top-end'
    maxWidth.value = Math.min(width, r.right - EDGE)
  } else {
    placement.value = 'top-start'
    maxWidth.value = Math.min(width, vw - r.left - EDGE)
  }
}
</script>

<template>
  <n-tooltip
    :trigger="touch ? 'click' : 'hover'"
    :disabled="touch && !help"
    :placement="placement"
    arrow-point-to-center
    :style="{ maxWidth: `${maxWidth}px`, overflowWrap: 'anywhere' }"
    @update:show="onShow"
  >
    <template #trigger>
      <span ref="anchor" class="tip-anchor" :class="{ help }" @click="help && $event.stopPropagation()"><slot name="trigger" /></span>
    </template>
    <slot />
  </n-tooltip>
</template>

<style scoped>
.tip-anchor {
  display: inline-flex;
}

.tip-anchor.help {
  vertical-align: -2px;
  cursor: help;
}
</style>
