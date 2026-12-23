<script setup lang="ts">
import { computed, ref } from 'vue'
import { NButton, NInput, NSpace, useMessage } from 'naive-ui'
import { authApi } from '@/api'
import type { User } from '@/api/types'
import { useAuthStore } from '@/stores/auth'
import { useCountdown } from '@/composables/useCountdown'
import { t } from '@/i18n'

/** 绑定、更换、解除邮箱。都要输入登录密码：邮箱可以重置密码，不能只凭已登录的网页就改 */
const auth = useAuthStore()
const message = useMessage()
const { left, start } = useCountdown()

const mode = ref<'' | 'bind' | 'unbind'>('')
const email = ref('')
const password = ref('')
const ticket = ref('')
const code = ref('')
const loading = ref(false)
const current = computed(() => auth.user?.email ?? '')

function open(m: 'bind' | 'unbind') {
  mode.value = m
  email.value = password.value = ticket.value = code.value = ''
}

async function run(fn: () => Promise<void>) {
  loading.value = true
  try {
    await fn()
  } catch (e: any) {
    message.error(e.message)
  } finally {
    loading.value = false
  }
}

async function finish(u: User, text: string) {
  if (auth.me) auth.me.user = u
  mode.value = ''
  password.value = ''
  message.success(text)
  await auth.fetchMe()
}

function sendCode() {
  if (!email.value.trim()) return message.warning(t('请填写邮箱'))
  if (!password.value) return message.warning(t('请填写登录密码'))
  return run(async () => {
    ticket.value = (await authApi.requestBindEmail(email.value.trim(), password.value)).ticket
    code.value = ''
    start(60)
  })
}

function bind() {
  if (!code.value.trim()) return message.warning(t('请输入验证码'))
  return run(async () => finish(await authApi.bindEmail(ticket.value, code.value.trim()), t('邮箱已绑定')))
}

function unbind() {
  if (!password.value) return message.warning(t('请填写登录密码'))
  return run(async () => finish(await authApi.unbindEmail(password.value), t('已解除绑定')))
}
</script>

<template>
  <div>
    <div class="row">
      <span class="now" :class="{ muted: !current }">{{ current || t('未绑定') }}</span>
      <n-space v-if="!mode" size="small">
        <n-button v-if="auth.me?.mailEnabled" size="small" :type="current ? 'default' : 'primary'" @click="open('bind')">{{ current ? t('更换') : t('绑定邮箱') }}</n-button>
        <n-button v-if="current" size="small" @click="open('unbind')">{{ t('解除绑定') }}</n-button>
      </n-space>
    </div>

    <form v-if="mode === 'bind'" class="form" @submit.prevent="ticket ? bind() : sendCode()">
      <template v-if="!ticket">
        <n-input v-model:value="email" :placeholder="t('邮箱')" :input-props="{ type: 'email', autocomplete: 'email' }" />
        <n-input v-model:value="password" type="password" :placeholder="t('登录密码')" :input-props="{ autocomplete: 'current-password' }" />
      </template>
      <template v-else>
        <div class="muted small">{{ t('验证码已发送到 {0}，10 分钟内有效。没有收到时请看看垃圾邮件。', [email.trim()]) }}</div>
        <n-input v-model:value="code" :maxlength="6" :placeholder="t('6 位数字')" :input-props="{ autocomplete: 'one-time-code', inputmode: 'numeric' }" />
      </template>
      <n-space size="small">
        <n-button type="primary" attr-type="submit" :loading="loading">{{ ticket ? t('确定') : t('获取验证码') }}</n-button>
        <n-button v-if="ticket" :disabled="left > 0 || loading" @click="sendCode">{{ left > 0 ? t('{0} 秒后可以重新获取', [left]) : t('重新获取验证码') }}</n-button>
        <n-button @click="mode = ''">{{ t('取消') }}</n-button>
      </n-space>
    </form>

    <form v-else-if="mode === 'unbind'" class="form" @submit.prevent="unbind">
      <n-input v-model:value="password" type="password" :placeholder="t('登录密码')" :input-props="{ autocomplete: 'current-password' }" />
      <n-space size="small">
        <n-button type="primary" attr-type="submit" :loading="loading">{{ t('解除绑定') }}</n-button>
        <n-button @click="mode = ''">{{ t('取消') }}</n-button>
      </n-space>
    </form>
  </div>
</template>

<style scoped>
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
}

.now {
  min-width: 0;
  overflow-wrap: anywhere;
}

.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-width: 360px;
  margin-top: 12px;
}

.small {
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
</style>
