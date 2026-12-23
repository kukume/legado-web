<script setup lang="ts">
import { computed, ref } from 'vue'
import { NButton, NForm, NFormItem, NInput, useMessage } from 'naive-ui'
import CapCaptcha from '@/components/CapCaptcha.vue'
import { authApi } from '@/api'
import type { PublicConfig } from '@/api/types'
import { useAuthStore } from '@/stores/auth'
import { useCountdown } from '@/composables/useCountdown'
import { clearPendingReset, getPendingReset, setPendingReset } from '@/utils/pendingReset'
import { t } from '@/i18n'

/** 忘记密码：输入用户名或邮箱 → 收验证码 → 设置新密码，成功后直接登录 */
const props = defineProps<{ captcha: PublicConfig['captcha']; initialAccount?: string }>()
const emit = defineEmits<{ back: []; done: [] }>()

const auth = useAuthStore()
const message = useMessage()
const { left, start } = useCountdown()

const pending = getPendingReset()
const account = ref(pending?.account ?? props.initialAccount ?? '')
const ticket = ref(pending?.ticket ?? '')
const code = ref('')
const pwd = ref('')
const pwd2 = ref('')
const captchaToken = ref('')
const capRef = ref<InstanceType<typeof CapCaptcha>>()
const loading = ref(false)
const step2 = computed(() => !!ticket.value)

async function sendCode() {
  if (!account.value.trim()) return message.warning(t('请填写用户名或邮箱'))
  if (props.captcha && !captchaToken.value) return message.warning(t('请先完成人机验证'))
  loading.value = true
  try {
    ticket.value = (await authApi.requestReset(account.value.trim(), captchaToken.value || undefined)).ticket
    code.value = ''
    setPendingReset(account.value.trim(), ticket.value)
    start(60)
  } catch (e: any) {
    message.error(e.message)
    capRef.value?.reset()
  } finally {
    loading.value = false
  }
}

/** 重新获取：回到第一步（开启了人机验证时要重新验证） */
function again() {
  ticket.value = ''
  captchaToken.value = ''
  clearPendingReset()
}

function back() {
  clearPendingReset()
  emit('back')
}

async function submit() {
  if (!step2.value) return sendCode()
  if (!code.value.trim()) return message.warning(t('请输入验证码'))
  if (pwd.value.length < 6) return message.warning(t('新密码至少 6 位'))
  if (pwd.value !== pwd2.value) return message.warning(t('两次输入的密码不一致'))
  loading.value = true
  try {
    const r = await authApi.resetPassword(ticket.value, code.value.trim(), pwd.value)
    clearPendingReset()
    auth.applyToken(r.token)
    await auth.fetchMe()
    message.success(t('密码已修改，其他设备需要重新登录'))
    emit('done')
  } catch (e: any) {
    message.error(e.message)
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div>
    <h2 class="title">{{ t('重置密码') }}</h2>
    <n-form @submit.prevent="submit">
      <template v-if="!step2">
        <p class="muted tip">{{ t('验证码会发到账号绑定的邮箱。没有绑定邮箱的账号，请联系管理员重置密码。') }}</p>
        <n-form-item :label="t('用户名或邮箱')" :show-feedback="false" class="item">
          <n-input v-model:value="account" :placeholder="t('用户名或邮箱')" :input-props="{ autocomplete: 'username' }" />
        </n-form-item>
        <n-form-item v-if="captcha" :show-feedback="false" class="item">
          <CapCaptcha ref="capRef" v-model="captchaToken" :endpoint="captcha.endpoint" @error="(m: string) => message.error(m)" />
        </n-form-item>
      </template>
      <template v-else>
        <p class="muted tip">{{ t('如果「{0}」绑定了邮箱，验证码已经发送，10 分钟内有效。没有收到时请看看垃圾邮件。', [account]) }}</p>
        <n-form-item :label="t('验证码')" :show-feedback="false" class="item">
          <n-input v-model:value="code" :maxlength="6" :placeholder="t('6 位数字')" :input-props="{ autocomplete: 'one-time-code', inputmode: 'numeric' }" />
        </n-form-item>
        <n-form-item :label="t('新密码')" :show-feedback="false" class="item">
          <n-input v-model:value="pwd" type="password" show-password-on="click" :placeholder="t('新密码（至少 6 位）')" :input-props="{ autocomplete: 'new-password' }" />
        </n-form-item>
        <n-form-item :label="t('确认新密码')" :show-feedback="false" class="item">
          <n-input v-model:value="pwd2" type="password" :placeholder="t('确认新密码')" :input-props="{ autocomplete: 'new-password' }" />
        </n-form-item>
      </template>
      <n-button type="primary" block size="large" attr-type="submit" :loading="loading">
        {{ step2 ? t('重置密码并登录') : t('获取验证码') }}
      </n-button>
    </n-form>
    <div class="links">
      <n-button text size="small" @click="back">{{ t('返回登录') }}</n-button>
      <n-button v-if="step2" text size="small" :disabled="left > 0" @click="again">
        {{ left > 0 ? t('{0} 秒后可以重新获取', [left]) : t('重新获取验证码') }}
      </n-button>
    </div>
  </div>
</template>

<style scoped>
.title {
  margin: 0 0 8px;
  font-size: 17px;
}

.tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.item {
  margin-bottom: 14px;
}

.links {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-top: 14px;
}
</style>
