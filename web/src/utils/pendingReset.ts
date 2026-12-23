/**
 * 进行到一半的“忘记密码”。手机上切到邮箱 App 看验证码时，网页可能被系统回收后重新加载，
 * 记在 sessionStorage 里，回来后直接显示输入验证码的那一步
 */
interface PendingReset {
  account: string
  ticket: string
  at: number
}

const KEY = 'legado_pwd_reset'
/** 与服务器上验证码的有效期一致 */
const TTL = 10 * 60 * 1000

export function getPendingReset(): PendingReset | null {
  try {
    const s = JSON.parse(sessionStorage.getItem(KEY) || 'null') as PendingReset | null
    return s && Date.now() - s.at < TTL ? s : null
  } catch {
    return null
  }
}

export function setPendingReset(account: string, ticket: string) {
  try {
    sessionStorage.setItem(KEY, JSON.stringify({ account, ticket, at: Date.now() }))
  } catch {
    /* 隐私模式等不能保存时，重新加载后要重新获取 */
  }
}

export function clearPendingReset() {
  try {
    sessionStorage.removeItem(KEY)
  } catch {
    /* ignore */
  }
}
