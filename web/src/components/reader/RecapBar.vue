<script setup lang="ts">
import { t } from '@/i18n'

/** 隔了几天再打开一本书时，询问要不要看前情提要 */
defineProps<{ days: number }>()
defineEmits<{ open: []; close: [] }>()
</script>

<template>
  <div class="recap-bar" role="status" @click.stop>
    <span>{{ t('距上次阅读已 {0} 天，要看前情提要吗？', [days]) }}</span>
    <button class="primary" @click="$emit('open')">{{ t('查看') }}</button>
    <button class="close" :aria-label="t('关闭')" @click="$emit('close')">×</button>
  </div>
</template>

<style scoped>
.recap-bar {
  position: fixed;
  left: 50%;
  bottom: calc(24px + env(safe-area-inset-bottom));
  z-index: 15;
  display: flex;
  align-items: center;
  transform: translateX(-50%);
  width: max-content;
  max-width: calc(100vw - 32px);
  padding: 4px 6px 4px 14px;
  box-sizing: border-box;
  border-radius: 10px;
  background: rgba(32, 32, 32, 0.92);
  color: #fff;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.25);
  font-size: 14px;
  line-height: 1.5;
}

button {
  flex-shrink: 0;
  padding: 8px;
  border: none;
  background: none;
  color: inherit;
  font-size: 14px;
  white-space: nowrap;
  cursor: pointer;
}

.primary {
  color: #e0b374;
  font-weight: 600;
}

.close {
  color: rgba(255, 255, 255, 0.6);
  font-size: 18px;
  line-height: 1.2;
}
</style>
