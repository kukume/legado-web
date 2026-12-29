<script setup lang="ts">
import { NIcon } from 'naive-ui'
import { InformationCircleOutline } from '@vicons/ionicons5'
import AppTooltip from '@/components/AppTooltip.vue'

/** 说明文字：只显示一个小图标，鼠标放上去（触摸屏点一下）才显示 */
</script>

<template>
  <app-tooltip help>
    <template #trigger>
      <n-icon class="help-tip" :component="InformationCircleOutline" />
    </template>
    <slot />
  </app-tooltip>
</template>

<style scoped>
.help-tip {
  margin-left: 4px;
  font-size: 15px;
  color: var(--app-text-2);
}
.help-tip:hover {
  color: var(--app-text);
}
</style>
