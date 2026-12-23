import { onScopeDispose, ref } from 'vue'

/** 倒计时（秒），如“60 秒后可以重新获取”。按结束时间计算，切到后台再回来也准确 */
export function useCountdown() {
  const left = ref(0)
  let timer: ReturnType<typeof setInterval> | undefined

  function start(seconds: number) {
    clearInterval(timer)
    const end = Date.now() + seconds * 1000
    left.value = seconds
    timer = setInterval(() => {
      left.value = Math.max(0, Math.ceil((end - Date.now()) / 1000))
      if (!left.value) clearInterval(timer)
    }, 500)
  }

  onScopeDispose(() => clearInterval(timer))
  return { left, start }
}
