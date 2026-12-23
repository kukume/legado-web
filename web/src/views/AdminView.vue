<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import {
  NAlert, NButton, NDataTable, NIcon, NInput, NInputGroup, NInputNumber, NModal, NRadio, NRadioButton, NRadioGroup,
  NSelect, NSpace, NSwitch, NTabs, NTabPane, useDialog, useMessage, type DataTableColumns,
} from 'naive-ui'
import { BookOutline, CloudDownloadOutline, GlobeOutline, HomeOutline, LockClosedOutline, LogoGithub, MailOutline, PeopleOutline, ShieldCheckmarkOutline, SparklesOutline, SpeedometerOutline } from '@vicons/ionicons5'
import InviteManager from '@/components/InviteManager.vue'
import HelpTip from '@/components/HelpTip.vue'
import { useIsMobile } from '@/composables/useIsMobile'
import { mobileColumns } from '@/utils/mobileTable'
import { adminApi } from '@/api'
import { useUpdateStore, versionName } from '@/stores/update'
import { copyText } from '@/utils/clipboard'
import type { User } from '@/api/types'
import { useAuthStore } from '@/stores/auth'
import { formatDate, formatTime } from '@/utils/media'
import { t } from '@/i18n'
import { useBusy } from '@/composables/useBusy'

const busy = useBusy()
const message = useMessage()
const dialog = useDialog()
const auth = useAuthStore()

const tab = ref('users')
const users = ref<User[]>([])
const loading = ref(false)
const settings = ref<Record<string, string>>({})
/** 最近一次“测试通过”或“已保存”的 Z-Library 代理值；当前输入和它不同就需要重新测试 */
const proxyTestedValue = ref('')

async function loadUsers() {
  loading.value = true
  try {
    users.value = await adminApi.users()
  } catch (e: any) {
    message.error(e.message)
  } finally {
    loading.value = false
  }
}

/** 接口返回的密钥占位符，原样提交表示不修改 */
const SECRET_MASK = '********'
const secretSet = ref(false)
const aiKeySet = ref(false)
const smtpPasswordSet = ref(false)

/** 加载 / 保存后的设置，用来判断是否有未保存的修改 */
const savedSettings = ref('{}')

const ipHeaderOptions = computed(() => [
  { label: t('直接连接'), value: '' },
  ...['CF-Connecting-IP', 'X-Real-IP', 'X-Forwarded-For'].map((h) => ({ label: h, value: h })),
])
const dirty = computed(() => JSON.stringify(settings.value) !== savedSettings.value)

function applySettings(s: Record<string, string>) {
  settings.value = s
  savedSettings.value = JSON.stringify(s)
  secretSet.value = s.capSecret === SECRET_MASK
  aiKeySet.value = s.aiApiKey === SECRET_MASK
  smtpPasswordSet.value = s.smtpPassword === SECRET_MASK
  // 已保存的代理视为已测试通过
  proxyTestedValue.value = (s.zlibProxy ?? '').trim()
}

async function loadSettings() {
  applySettings(await adminApi.settings())
}

function resetSettings() {
  settings.value = JSON.parse(savedSettings.value)
}

onMounted(() => {
  loadUsers()
  loadSettings()
  updates.load().catch(() => {})
})

// ---------------- 检查更新：比较本镜像与仓库里 latest 镜像的构建时间 ----------------

const updates = useUpdateStore()
const updateStatus = computed(() => updates.status)
const checkingUpdate = ref(false)
const UPGRADE_CMD = 'docker compose pull && docker compose up -d'
const buildTimeText = (sec: number | null | undefined) => (sec ? formatDate(sec * 1000) : '')

async function checkUpdate() {
  checkingUpdate.value = true
  try {
    const s = await updates.check()
    if (s.error) message.error(t('检查更新失败：{0}', [s.error]))
    else if (s.hasUpdate) message.info(t('发现新版本'))
    else message.success(t('已是最新版本'))
  } catch (e: any) {
    message.error(e.message)
  } finally {
    checkingUpdate.value = false
  }
}

async function copyUpgradeCmd() {
  await copyText(UPGRADE_CMD)
  message.success(t('已复制'))
}

async function update(u: User, data: { enabled?: boolean; password?: string; canAddSource?: boolean; localBookQuotaMb?: number }) {
  try {
    const nu = await adminApi.updateUser(u.id, data)
    Object.assign(u, nu)
    message.success(t('已更新'))
  } catch (e: any) {
    message.error(e.message)
  }
}

const resetTarget = ref<User | null>(null)
const resetPwd = ref('')

function remove(u: User) {
  dialog.warning({
    title: t('删除用户'),
    content: t('确定删除用户「{0}」？该用户的书架、书源、上传的书籍等全部数据都会删除，无法恢复。', [u.username]),
    positiveText: t('删除'),
    negativeText: t('取消'),
    onPositiveClick: async () => {
      await adminApi.deleteUser(u.id)
      await loadUsers()
    },
  })
}

const nameOf = (id: number | null) => users.value.find((u) => u.id === id)?.username ?? '-'

/** 已保存的设置里开启了“允许所有用户添加书源”：每个用户的添加书源权限没有意义，不显示（未保存的修改不算） */
const allUsersCanAddSource = computed(() => {
  try {
    return JSON.parse(savedSettings.value).allowUserSources === 'true'
  } catch {
    return false
  }
})

const sourceColumn: DataTableColumns<User>[number] = {
  title: t('添加书源'),
  key: 'canAddSource',
  minWidth: 88,
  align: 'center',
  // 管理员始终可以添加书源：显示为开启且不可修改
  render: (u) =>
    h(NSwitch, {
      size: 'small',
      value: u.role === 'admin' || u.canAddSource,
      disabled: u.role === 'admin',
      title: u.role === 'admin' ? t('管理员始终可以添加书源') : undefined,
      onUpdateValue: (v: boolean) => update(u, { canAddSource: v }),
    }),
}

// ---------------- 本地书籍空间：每个用户可以单独设置，没有设置时用系统设置里的默认值 ----------------

/** 已保存的设置（未保存的修改不算） */
const savedSetting = (key: string) => {
  try {
    return JSON.parse(savedSettings.value)[key] as string | undefined
  } catch {
    return undefined
  }
}
const localBookEnabled = computed(() => savedSetting('localBookEnabled') !== 'false')
const defaultQuota = computed(() => Number(savedSetting('localBookQuotaMb') || 100))
const quotaOf = (u: User) => u.localBookQuotaMb || defaultQuota.value
const fmtSize = (n: number) => (n >= 1024 * 1024 ? `${(n / 1024 / 1024).toFixed(1)}MB` : n > 0 ? `${Math.max(1, Math.round(n / 1024))}KB` : '0')
const quotaText = (u: User) => `${fmtSize(u.localBookUsedBytes ?? 0)} / ${quotaOf(u)}MB`

const quotaTarget = ref<User | null>(null)
const quotaCustom = ref(false)
const quotaValue = ref<number | null>(null)

function openQuota(u: User) {
  quotaTarget.value = u
  quotaCustom.value = !!u.localBookQuotaMb
  quotaValue.value = u.localBookQuotaMb || defaultQuota.value
}

async function saveQuota() {
  const u = quotaTarget.value
  if (!u) return
  if (quotaCustom.value && !quotaValue.value) return message.warning(t('请填写空间大小'))
  await update(u, { localBookQuotaMb: quotaCustom.value ? quotaValue.value! : 0 })
  quotaTarget.value = null
}

const quotaColumn: DataTableColumns<User>[number] = {
  title: t('书籍空间'),
  key: 'localBookQuotaMb',
  minWidth: 140,
  render: (u) =>
    h(
      NButton,
      { text: true, size: 'small', type: u.localBookQuotaMb ? 'primary' : 'default', title: u.localBookQuotaMb ? t('单独设置') : t('系统默认'), onClick: () => openQuota(u) },
      () => quotaText(u),
    ),
}

const desktopColumns = computed<DataTableColumns<User>>(() => [
  // 除 ID、操作外各列都只设最小宽度，屏幕宽时平分多出来的宽度；开关居中，文字居左；操作列固定在右侧，手机上横向滚动时也能看到
  { title: 'ID', key: 'id', width: 56 },
  { title: t('用户名'), key: 'username', minWidth: 120, ellipsis: { tooltip: true } },
  {
    title: t('启用'),
    key: 'enabled',
    minWidth: 64,
    align: 'center',
    render: (u) => h(NSwitch, { size: 'small', value: u.enabled, disabled: u.id === auth.user?.id, onUpdateValue: (v: boolean) => update(u, { enabled: v }) }),
  },
  ...(allUsersCanAddSource.value ? [] : [sourceColumn]),
  ...(localBookEnabled.value ? [quotaColumn] : []),
  ...(savedSetting('smtpEnabled') === 'true' ? [{ title: t('邮箱'), key: 'email', minWidth: 160, ellipsis: { tooltip: true }, render: (u: User) => u.email || '-' }] : []),
  { title: t('邀请人'), key: 'invitedBy', minWidth: 100, ellipsis: { tooltip: true }, render: (u) => nameOf(u.invitedBy) },
  { title: t('注册时间'), key: 'createdAt', minWidth: 140, render: (u) => formatDate(u.createdAt) },
  {
    title: t('操作'),
    key: 'op',
    width: 140,
    fixed: 'right',
    render: (u) =>
      h(NSpace, { size: 4, wrap: false }, () => [
        h(NButton, { size: 'tiny', onClick: () => { resetTarget.value = u; resetPwd.value = '' } }, () => t('重置密码')),
        u.id !== auth.user?.id ? h(NButton, { size: 'tiny', type: 'error', ghost: true, onClick: () => remove(u) }, () => t('删除')) : null,
      ]),
  },
])

/** 手机上与书源列表一样：用户名（下面一行注册时间、邀请人） | 启用 | ⋮ 菜单 */
const isMobile = useIsMobile()
const mobileCols = computed(() =>
  mobileColumns<User>({
    selectable: false,
    name: (u) => u.username,
    sub: (u) =>
      [formatDate(u.createdAt), u.invitedBy ? t('邀请人：{0}', [nameOf(u.invitedBy)]) : '', u.role === 'admin' ? t('管理员') : '', u.email ?? '']
        .filter(Boolean)
        .join(' · '),
    enabled: (u) => u.enabled,
    disabled: (u) => u.id === auth.user?.id,
    onToggle: (u, v) => update(u, { enabled: v }),
    actions: (u) => [
      { key: 'reset', label: t('重置密码'), onSelect: () => { resetTarget.value = u; resetPwd.value = '' } },
      ...(localBookEnabled.value ? [{ key: 'quota', label: t('书籍空间（{0}）', [quotaText(u)]), onSelect: () => openQuota(u) }] : []),
      ...(u.role === 'admin' || allUsersCanAddSource.value
        ? []
        : [{ key: 'source', label: u.canAddSource ? t('取消添加书源权限') : t('允许添加书源'), onSelect: () => update(u, { canAddSource: !u.canAddSource }) }]),
      ...(u.id !== auth.user?.id ? [{ key: 'delete', label: t('删除'), danger: true, onSelect: () => remove(u) }] : []),
    ],
  }),
)
const columns = computed(() => (isMobile.value ? mobileCols.value : desktopColumns.value))

async function doReset() {
  if (!resetTarget.value || resetPwd.value.length < 6) return message.warning(t('密码至少 6 位'))
  await update(resetTarget.value, { password: resetPwd.value })
  resetTarget.value = null
}

const showCreate = ref(false)
const createForm = ref({ username: '', password: '' })
async function createUser() {
  try {
    await adminApi.createUser(createForm.value.username, createForm.value.password)
    showCreate.value = false
    createForm.value = { username: '', password: '' }
    await loadUsers()
  } catch (e: any) {
    message.error(e.message)
  }
}

const testingBrowser = ref(false)
async function testBrowser() {
  testingBrowser.value = true
  try {
    const r = await adminApi.testBrowser(settings.value.browserCdp || '')
    message.success(t('连接成功：{0}', [r.browser]))
  } catch (e: any) {
    message.error(e.message)
  } finally {
    testingBrowser.value = false
  }
}

const testingAi = ref(false)
async function testAi() {
  testingAi.value = true
  try {
    const r = await adminApi.testAi(settings.value.aiBaseUrl || '', settings.value.aiApiKey || '', settings.value.aiModel || '')
    message.success(t('连接成功：{0}', [r.reply]))
  } catch (e: any) {
    message.error(e.message)
  } finally {
    testingAi.value = false
  }
}

// ---------------- 邮件 ----------------

const smtpSecurityOptions = computed(() => [
  { label: 'SSL / TLS', value: 'ssl' },
  { label: 'STARTTLS', value: 'starttls' },
  { label: t('不加密'), value: 'none' },
])

/** 换加密方式时端口跟着换成通常的端口；自己填的特殊端口不动 */
function setSmtpSecurity(v: string) {
  settings.value.smtpSecurity = v
  if (['465', '587', '25'].includes(settings.value.smtpPort)) settings.value.smtpPort = { ssl: '465', starttls: '587', none: '25' }[v]!
}

/** 个人邮箱的限制，按填写的服务器提示 */
const smtpHint = computed(() => {
  const host = (settings.value.smtpHost || '').trim().toLowerCase()
  if (host === 'smtp.gmail.com') return { warn: false, text: t('Gmail 需要先开启两步验证，再生成“应用专用密码”填在这里，不能用登录密码') }
  if (['smtp-mail.outlook.com', 'smtp.live.com', 'smtp.outlook.com'].includes(host)) return { warn: true, text: t('Outlook 个人邮箱已经不支持用密码发信，请换用其他邮箱') }
  if (['smtp.qq.com', 'smtp.163.com', 'smtp.126.com'].includes(host)) return { warn: false, text: t('需要在邮箱设置里开启 SMTP，密码填写生成的授权码，不是登录密码') }
  return null
})

const testingMail = ref(false)
const mailTestTo = ref('')
async function testMail() {
  const to = mailTestTo.value.trim()
  if (!to) return message.warning(t('请填写接收测试邮件的邮箱'))
  const s = settings.value
  testingMail.value = true
  try {
    await adminApi.testMail({
      host: s.smtpHost || '', port: s.smtpPort || '', security: s.smtpSecurity || '', username: s.smtpUsername || '',
      password: s.smtpPassword || '', from: s.smtpFrom || '', to,
    })
    message.success(t('测试邮件已发送到 {0}', [to]))
  } catch (e: any) {
    message.error(e.message, { duration: 8000 })
  } finally {
    testingMail.value = false
  }
}

// Z-Library 代理：改动后必须先测试通过才能保存（空=直连，无需测试）
const testingProxy = ref(false)
const proxyNeedsTest = computed(() => {
  if (settings.value.zlibEnabled !== 'true') return false
  const p = (settings.value.zlibProxy || '').trim()
  return !!p && p !== proxyTestedValue.value
})
async function testProxy() {
  testingProxy.value = true
  try {
    await adminApi.testZlibProxy((settings.value.zlibProxy || '').trim())
    proxyTestedValue.value = (settings.value.zlibProxy || '').trim()
    message.success(t('代理可用'))
  } catch (e: any) {
    message.error(e.message || t('测试失败'))
  } finally {
    testingProxy.value = false
  }
}

const savingSettings = ref(false)
async function saveSettings() {
  if (proxyNeedsTest.value) {
    message.warning(t('请先测试代理并通过后再保存'))
    return
  }
  savingSettings.value = true
  try {
    applySettings(await adminApi.saveSettings(settings.value))
    await auth.loadConfig()
    await auth.fetchMe()
    message.success(t('设置已保存'))
  } catch (e: any) {
    message.error(e.message)
  } finally {
    savingSettings.value = false
  }
}
</script>

<template>
  <div class="page">
    <div class="page-header"><h2>{{ t('系统管理') }}</h2></div>
    <n-alert v-if="updateStatus?.hasUpdate" type="info" :title="t('发现新版本')" class="update-alert">
      {{ t('新版本 {0}，当前版本 {1}。在 docker compose 所在目录执行下面的命令升级：', [versionName(updateStatus.latestTime), versionName(updateStatus.buildTime)]) }}
      <div class="upgrade-cmd">
        <code>{{ UPGRADE_CMD }}</code>
        <n-button size="tiny" @click="copyUpgradeCmd">{{ t('复制') }}</n-button>
      </div>
    </n-alert>
    <n-tabs v-model:value="tab" type="line">
      <n-tab-pane name="users" :tab="t('用户 ({0})', [users.length])">
        <div class="bar">
          <div style="flex: 1" />
          <n-button size="small" type="primary" @click="showCreate = true">{{ t('添加用户') }}</n-button>
        </div>
        <n-data-table
          :columns="columns"
          :data="users"
          :loading="loading"
          size="small"
          :class="{ 'm-table': isMobile }"
          :scroll-x="isMobile ? undefined : (allUsersCanAddSource ? 620 : 708) + (localBookEnabled ? 140 : 0) + (savedSetting('smtpEnabled') === 'true' ? 160 : 0)"
          :table-layout="isMobile ? 'fixed' : 'auto'"
        />
      </n-tab-pane>

      <n-tab-pane name="invites" :tab="t('邀请码')">
        <invite-manager admin />
      </n-tab-pane>

      <n-tab-pane name="settings" :tab="t('系统设置')">
        <div class="settings-page">
          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="HomeOutline" />{{ t('基本') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('站点名称') }}</div>
                </div>
                <div class="set-control wide"><n-input v-model:value="settings.siteName" /></div>
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="PeopleOutline" />{{ t('注册与邀请') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('注册方式') }}</div>
                </div>
                <div class="set-control">
                  <n-radio-group v-model:value="settings.registrationMode" size="small">
                    <n-radio-button value="invite">{{ t('邀请码注册') }}</n-radio-button>
                    <n-radio-button value="closed">{{ t('关闭注册') }}</n-radio-button>
                  </n-radio-group>
                </div>
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="ShieldCheckmarkOutline" />{{ t('登录安全') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">
                    {{ t('登录注册人机验证') }}<help-tip>
                      {{ t('使用') }} <a href="https://capjs.js.org/guide/standalone/" target="_blank" rel="noopener">Cap Standalone</a>
                    </help-tip>
                  </div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.captchaEnabled === 'true'" @update:value="(v: boolean) => (settings.captchaEnabled = String(v))" />
                </div>
              </div>
              <template v-if="settings.captchaEnabled === 'true'">
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('Cap 实例地址') }}</div>
                  <n-input v-model:value="settings.capEndpoint" placeholder="https://cap.example.com" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">Site Key</div>
                  <n-input v-model:value="settings.capSiteKey" :placeholder="t('Cap 控制台中密钥的 Site Key')" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">Secret</div>
                  <n-input
                    v-model:value="settings.capSecret"
                    type="password"
                    show-password-on="click"
                    :placeholder="t('该 Site Key 对应的 Secret（不是控制台的管理密钥）')"
                    autocomplete="off"
                    @focus="settings.capSecret === SECRET_MASK && (settings.capSecret = '')"
                    @blur="!settings.capSecret && secretSet && (settings.capSecret = SECRET_MASK)"
                  />
                </div>
              </template>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('同一用户名输错锁定（次）') }}</div>
                </div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.loginMaxFails ?? 5)" :min="0" size="small" class="num" @update:value="(v: number | null) => (settings.loginMaxFails = String(v ?? 5))" />
                </div>
              </div>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('同一 IP 失败锁定（次）') }}</div>
                </div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.loginIpMaxFails ?? 20)" :min="0" size="small" class="num" @update:value="(v: number | null) => (settings.loginIpMaxFails = String(v ?? 20))" />
                </div>
              </div>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('锁定时长（秒）') }}</div>
                </div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.loginLockSeconds ?? 300)" :min="1" size="small" class="num" @update:value="(v: number | null) => (settings.loginLockSeconds = String(v ?? 300))" />
                </div>
              </div>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('客户端 IP 来源') }}</div>
                  <div v-if="!settings.clientIpHeader && settings.detectedIpHeaders" class="set-desc warn">
                    {{ t('当前是通过反向代理访问的，检测到请求头：{0}', [settings.detectedIpHeaders.split(',').join(', ')]) }}
                  </div>
                </div>
                <div class="set-control">
                  <n-select v-model:value="settings.clientIpHeader" :options="ipHeaderOptions" size="small" style="width: 170px" />
                </div>
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="MailOutline" />{{ t('邮件') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('开启邮件') }}</div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.smtpEnabled === 'true'" @update:value="(v: boolean) => (settings.smtpEnabled = String(v))" />
                </div>
              </div>
              <template v-if="settings.smtpEnabled === 'true'">
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('SMTP 服务器') }}</div>
                  <n-input v-model:value="settings.smtpHost" class="mono" placeholder="smtp.example.com" />
                  <div v-if="smtpHint" class="set-desc" :class="{ warn: smtpHint.warn }">{{ smtpHint.text }}</div>
                </div>
                <div class="set-row sub">
                  <div class="set-text">
                    <div class="set-label">{{ t('加密方式') }}</div>
                    <div v-if="settings.smtpSecurity === 'none'" class="set-desc warn">{{ t('密码和邮件内容会明文传输，只适合内网的邮件服务器') }}</div>
                  </div>
                  <div class="set-control">
                    <n-select :value="settings.smtpSecurity" :options="smtpSecurityOptions" size="small" style="width: 130px" @update:value="setSmtpSecurity" />
                  </div>
                </div>
                <div class="set-row sub">
                  <div class="set-text"><div class="set-label">{{ t('端口') }}</div></div>
                  <div class="set-control">
                    <n-input-number :value="Number(settings.smtpPort || 465)" :min="1" :max="65535" :precision="0" size="small" class="num" @update:value="(v: number | null) => (settings.smtpPort = String(v ?? 465))" />
                  </div>
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('用户名') }}</div>
                  <n-input v-model:value="settings.smtpUsername" :placeholder="t('通常是完整的邮箱地址')" :input-props="{ autocomplete: 'off' }" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('密码') }}</div>
                  <n-input
                    v-model:value="settings.smtpPassword"
                    type="password"
                    show-password-on="click"
                    :placeholder="t('密码、授权码或 API Key')"
                    :input-props="{ autocomplete: 'new-password' }"
                    @focus="settings.smtpPassword === SECRET_MASK && (settings.smtpPassword = '')"
                    @blur="!settings.smtpPassword && smtpPasswordSet && (settings.smtpPassword = SECRET_MASK)"
                  />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('发件人地址') }}</div>
                  <n-input v-model:value="settings.smtpFrom" :placeholder="t('留空时使用上面的用户名')" :input-props="{ autocomplete: 'off' }" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('发送测试邮件') }}</div>
                  <n-input-group>
                    <n-input v-model:value="mailTestTo" :placeholder="t('接收测试邮件的邮箱')" @keyup.enter="testMail" />
                    <n-button :loading="testingMail" @click="testMail">{{ t('发送') }}</n-button>
                  </n-input-group>
                </div>
              </template>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="LockClosedOutline" />{{ t('书源与安全') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('允许所有用户添加书源') }}</div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.allowUserSources === 'true'" @update:value="(v: boolean) => (settings.allowUserSources = String(v))" />
                </div>
              </div>
              <div class="set-row stack">
                <div class="set-text">
                  <div class="set-label">{{ t('允许访问的内网地址') }}</div>
                </div>
                <n-input
                  v-model:value="settings.privateNetworkAllowlist"
                  type="textarea"
                  :autosize="{ minRows: 2, maxRows: 6 }"
                  class="mono"
                  :placeholder="t('每行一个：主机名（nas.lan）、通配（*.lan）、IP（192.168.1.10）或网段（192.168.1.0/24）')"
                />
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="SpeedometerOutline" />{{ t('书源请求') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text"><div class="set-label">{{ t('搜索并发数') }}</div></div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.searchConcurrency ?? 16)" :min="1" size="small" class="num" @update:value="(v: number | null) => (settings.searchConcurrency = String(v ?? 16))" />
                </div>
              </div>
              <div class="set-row">
                <div class="set-text"><div class="set-label">{{ t('单书源搜索超时（秒）') }}</div></div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.searchTimeoutSeconds ?? 30)" :min="1" size="small" class="num" @update:value="(v: number | null) => (settings.searchTimeoutSeconds = String(v ?? 30))" />
                </div>
              </div>
              <div class="set-row">
                <div class="set-text"><div class="set-label">{{ t('目录、正文多页并发数') }}</div></div>
                <div class="set-control">
                  <n-input-number :value="Number(settings.threadCount ?? 8)" :min="1" size="small" class="num" @update:value="(v: number | null) => (settings.threadCount = String(v ?? 8))" />
                </div>
              </div>
              <div class="set-row stack">
                <div class="set-text"><div class="set-label">User-Agent</div></div>
                <n-input v-model:value="settings.userAgent" class="mono" :placeholder="t('留空使用内置的 Chrome UA')" />
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="GlobeOutline" />{{ t('浏览器') }}</h3>
            <div class="set-card">
              <div class="set-row stack">
                <div class="set-text">
                  <div class="set-label">{{ t('浏览器调试地址') }}<help-tip>{{ t('Chrome DevTools Protocol 地址，供 webView 书源使用') }}</help-tip></div>
                </div>
                <div class="browser-cdp">
                  <n-input
                    v-model:value="settings.browserCdp"
                    class="mono"
                    placeholder="http://browser:9222"
                  />
                  <n-button :loading="testingBrowser" @click="testBrowser">{{ t('测试连接') }}</n-button>
                </div>
              </div>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('使用远程浏览器') }}<help-tip>{{ t('书源要打开的网页在服务器的浏览器中打开，并实时显示画面') }}</help-tip></div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.remoteBrowserEnabled === 'true'" @update:value="(v: boolean) => (settings.remoteBrowserEnabled = String(v))" />
                </div>
              </div>
              <div v-if="settings.remoteBrowserEnabled === 'true' && settings.browserAvailable === 'false'" class="set-row sub">
                <n-alert type="warning" :bordered="false" class="set-alert">
                  {{ t('没有设置浏览器调试地址，远程浏览器不会生效。') }}
                </n-alert>
              </div>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="BookOutline" />{{ t('本地书籍') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('允许上传本地书籍') }}<help-tip>{{ t('支持 EPUB、TXT、MOBI、AZW3、UMD、PDF') }}</help-tip></div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.localBookEnabled !== 'false'" @update:value="(v: boolean) => (settings.localBookEnabled = String(v))" />
                </div>
              </div>
              <template v-if="settings.localBookEnabled !== 'false'">
                <div class="set-row sub">
                  <div class="set-text"><div class="set-label">{{ t('单个文件上限（MB）') }}</div></div>
                  <div class="set-control">
                    <n-input-number :value="Number(settings.localBookMaxMb || 50)" :min="1" :max="1024" size="small" class="num" @update:value="(v: number | null) => (settings.localBookMaxMb = String(v ?? 50))" />
                  </div>
                </div>
                <div class="set-row sub">
                  <div class="set-text">
                    <div class="set-label">{{ t('每个用户总空间（MB）') }}</div>
                    <div class="set-desc">{{ t('默认值，可以在用户列表的“书籍空间”里给某个用户单独设置') }}</div>
                  </div>
                  <div class="set-control">
                    <n-input-number :value="Number(settings.localBookQuotaMb || 100)" :min="1" size="small" class="num" @update:value="(v: number | null) => (settings.localBookQuotaMb = String(v ?? 100))" />
                  </div>
                </div>
              </template>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="CloudDownloadOutline" />Z-Library</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('开启 Z-Library 搜索下载') }}</div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.zlibEnabled === 'true'" @update:value="(v: boolean) => (settings.zlibEnabled = String(v))" />
                </div>
              </div>
              <template v-if="settings.zlibEnabled === 'true'">
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('站点地址') }}</div>
                  <n-input v-model:value="settings.zlibHost" placeholder="https://z-library.biz" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('代理') }}</div>
                  <n-input-group>
                    <n-input v-model:value="settings.zlibProxy" placeholder="http / socks5://[用户名:密码@]127.0.0.1:1080" />
                    <n-button :loading="testingProxy" @click="testProxy">{{ t('测试') }}</n-button>
                  </n-input-group>
                  <p v-if="proxyNeedsTest" class="muted small test-hint">{{ t('代理已修改，需测试通过后才能保存') }}</p>
                </div>
              </template>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="SparklesOutline" />AI</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('开启章节梗概和前情提要') }}</div>
                  <div class="set-desc">{{ t('用户点击生成时，相关章节的正文会发送给下面填写的 AI 服务') }}</div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.aiEnabled === 'true'" @update:value="(v: boolean) => (settings.aiEnabled = String(v))" />
                </div>
              </div>
              <template v-if="settings.aiEnabled === 'true'">
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('接口地址') }}<help-tip>{{ t('OpenAI 兼容接口，通常以 /v1 结尾') }}</help-tip></div>
                  <n-input v-model:value="settings.aiBaseUrl" class="mono" placeholder="https://api.openai.com/v1" />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('密钥') }}</div>
                  <n-input
                    v-model:value="settings.aiApiKey"
                    type="password"
                    show-password-on="click"
                    :placeholder="t('本机部署的模型可以留空')"
                    :input-props="{ autocomplete: 'new-password' }"
                    @focus="settings.aiApiKey === SECRET_MASK && (settings.aiApiKey = '')"
                    @blur="!settings.aiApiKey && aiKeySet && (settings.aiApiKey = SECRET_MASK)"
                  />
                </div>
                <div class="set-row sub stack">
                  <div class="set-label">{{ t('模型') }}</div>
                  <n-input-group>
                    <n-input v-model:value="settings.aiModel" class="mono" :placeholder="t('服务商提供的模型名称')" />
                    <n-button :loading="testingAi" @click="testAi">{{ t('测试') }}</n-button>
                  </n-input-group>
                </div>
                <div class="set-row sub">
                  <div class="set-text">
                    <div class="set-label">{{ t('每人每天的次数') }}<help-tip>{{ t('0 表示不限制；管理员不受限制，已经生成过的内容不计次数') }}</help-tip></div>
                  </div>
                  <div class="set-control">
                    <n-input-number :value="Number(settings.aiDailyLimit ?? 30)" :min="0" size="small" class="num" @update:value="(v: number | null) => (settings.aiDailyLimit = String(v ?? 30))" />
                  </div>
                </div>
              </template>
            </div>
          </section>

          <section class="set-group">
            <h3 class="set-group-title"><n-icon :component="CloudDownloadOutline" />{{ t('版本与更新') }}</h3>
            <div class="set-card">
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('当前版本') }}</div>
                  <div class="set-desc">
                    <template v-if="updateStatus?.buildTime"><span class="mono">{{ versionName(updateStatus.buildTime) }}</span> · {{ t('构建于 {0}', [buildTimeText(updateStatus.buildTime)]) }}</template>
                    <template v-else>{{ t('开发版（不检查更新）') }}</template>
                  </div>
                </div>
                <div class="set-control">
                  <n-button size="small" tag="a" href="https://github.com/kukume/legado-web" target="_blank" rel="noopener">
                    <template #icon><n-icon :component="LogoGithub" /></template>GitHub
                  </n-button>
                </div>
              </div>
              <div v-if="updateStatus?.buildTime" class="set-row">
                <div class="set-text">
                  <div class="set-label">
                    {{ t('最新版本') }}
                    <span v-if="updateStatus.hasUpdate" class="update-badge">{{ t('有更新') }}</span>
                  </div>
                  <div class="set-desc">
                    <template v-if="updateStatus.error">{{ t('检查失败：{0}', [updateStatus.error]) }}</template>
                    <template v-else-if="updateStatus.latestTime"><span class="mono">{{ versionName(updateStatus.latestTime) }}</span> · {{ t('构建于 {0}', [buildTimeText(updateStatus.latestTime)]) }}</template>
                    <template v-else>{{ t('还没有检查过') }}</template>
                    <template v-if="updateStatus.checkedAt"> · {{ t('{0}检查', [formatTime(updateStatus.checkedAt)]) }}</template>
                    <br />{{ updateStatus.image }}:latest
                  </div>
                </div>
                <div class="set-control">
                  <n-button size="small" :loading="checkingUpdate" @click="checkUpdate">{{ t('检查更新') }}</n-button>
                </div>
              </div>
              <div class="set-row">
                <div class="set-text">
                  <div class="set-label">{{ t('自动检查更新') }}</div>
                </div>
                <div class="set-control">
                  <n-switch :value="settings.updateCheckEnabled !== 'false'" @update:value="(v: boolean) => (settings.updateCheckEnabled = String(v))" />
                </div>
              </div>
            </div>
          </section>

          <!-- 固定在底部，有改动时提示 -->
          <div class="save-bar" :class="{ dirty }">
            <span class="save-hint">{{ dirty ? t('有未保存的修改') : t('所有修改已保存') }}</span>
            <n-button v-if="dirty" size="small" @click="resetSettings">{{ t('撤销') }}</n-button>
            <n-button type="primary" size="small" :disabled="!dirty" :loading="savingSettings" @click="saveSettings">{{ t('保存设置') }}</n-button>
          </div>
        </div>
      </n-tab-pane>
    </n-tabs>

    <n-modal :show="!!resetTarget" preset="dialog" :title="t('重置 {0} 的密码', [resetTarget?.username])" :positive-text="t('确定')"
      :negative-text="t('取消')" @positive-click="doReset" @update:show="(v: boolean) => !v && (resetTarget = null)">
      <n-input v-model:value="resetPwd" type="password" :placeholder="t('新密码（至少 6 位）')" />
    </n-modal>

    <n-modal :show="!!quotaTarget" preset="dialog" :title="t('{0} 的书籍空间', [quotaTarget?.username])" :positive-text="t('保存')"
      :negative-text="t('取消')" @positive-click="saveQuota" @update:show="(v: boolean) => !v && (quotaTarget = null)">
      <n-radio-group v-model:value="quotaCustom" class="quota-radio">
        <n-space vertical>
          <n-radio :value="false">{{ t('使用系统默认值（{0}MB）', [defaultQuota]) }}</n-radio>
          <n-radio :value="true">{{ t('单独设置') }}</n-radio>
        </n-space>
      </n-radio-group>
      <n-input-number v-if="quotaCustom" v-model:value="quotaValue" :min="1" :max="1048576" :precision="0" size="small" class="quota-input">
        <template #suffix>MB</template>
      </n-input-number>
      <div class="muted small quota-note">
        {{ t('已用 {0}。空间设得比已用的小时，不能再导入新书，已有的书不受影响。', [fmtSize(quotaTarget?.localBookUsedBytes ?? 0)]) }}
      </div>
    </n-modal>

    <n-modal v-model:show="showCreate" preset="card" :title="t('添加用户')" style="max-width: 400px">
      <n-space vertical>
        <n-input v-model:value="createForm.username" :placeholder="t('用户名')" />
        <n-input v-model:value="createForm.password" type="password" :placeholder="t('密码（至少 6 位）')" />      </n-space>
      <template #footer>
        <n-space justify="end"><n-button type="primary" :loading="busy.is('createUser')" @click="busy.run('createUser', createUser)">{{ t('创建') }}</n-button></n-space>
      </template>
    </n-modal>
  </div>
</template>

<style scoped>
.quota-radio {
  margin: 8px 0;
}

.quota-input {
  width: 180px;
  margin-left: 24px;
}

.quota-note {
  margin-top: 12px;
  font-size: 12.5px;
}

.update-alert {
  margin-bottom: 12px;
}

.upgrade-cmd {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  flex-wrap: wrap;
}

.upgrade-cmd code {
  padding: 2px 8px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--app-text) 8%, transparent);
  word-break: break-all;
}

.update-badge {
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 8px;
  font-size: 11px;
  font-weight: 500;
  color: #fff;
  background: var(--app-accent);
}

.bar {
  display: flex;
  margin-bottom: 10px;
}
.browser-cdp {
  display: flex;
  gap: 8px;
  width: 100%;
}

.settings-page {
  max-width: 760px;
  padding-top: 4px;
}

.set-group {
  margin-bottom: 22px;
}

.set-group-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 8px 4px;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-2);
  letter-spacing: 0.02em;
}

.set-card {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 12px;
  overflow: hidden;
}

.set-row {
  display: flex;
  align-items: center;
  gap: 24px;
  padding: 14px 18px;
}

.set-row + .set-row {
  border-top: 1px solid var(--app-border);
}

/* 从属于上一项（开启后才显示）：缩进并去掉分隔线 */
.set-row.sub {
  padding-top: 4px;
  padding-left: 34px;
  border-top: none;
}

.set-row.stack {
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
}

.set-text {
  flex: 1;
  min-width: 0;
}

.set-label {
  font-size: 14px;
  font-weight: 500;
  color: var(--app-text);
}

.set-desc {
  margin-top: 3px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-2);
}

.set-desc.warn {
  color: #d9822b;
}

.set-control {
  flex-shrink: 0;
}

.set-control.wide {
  width: 260px;
}

.set-alert {
  width: 100%;
}

/* 提示框占满整行，和上面的标题左对齐，不跟从属项一起缩进 */
.set-row.sub:has(> .set-alert) {
  padding-left: 18px;
}

.num {
  width: 120px;
}

.save-bar {
  position: sticky;
  bottom: 12px;
  z-index: 5;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px 10px 18px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: 12px;
  box-shadow: 0 4px 16px rgb(0 0 0 / 8%);
}

.save-bar.dirty {
  border-color: color-mix(in srgb, var(--app-accent) 50%, var(--app-border));
}

.save-hint {
  flex: 1;
  font-size: 13px;
  color: var(--app-text-2);
}

.save-bar.dirty .save-hint {
  color: var(--app-accent);
  font-weight: 500;
}

@media (max-width: 767px) {
  .set-row {
    flex-wrap: wrap;
    gap: 10px;
    padding: 12px 14px;
  }

  .set-row.sub,
  .set-row.sub:has(> .set-alert) {
    padding-left: 14px;
  }

  .set-control.wide {
    width: 100%;
  }

  /* 单选按钮组放不下时换到下一行 */
  .set-control:has(.n-radio-group) {
    width: 100%;
  }

  .save-bar {
    /* 浮在手机底栏上方 */
    bottom: calc(var(--bottom-nav-space) - 8px);
  }
}

.test-hint {
  margin: 6px 0 0;
}
</style>
