import type { Ref } from 'vue'
import { shelfApi } from '@/api'
import { getClientId, getToken } from '@/api/http'

/**
 * 听书、短剧播放页的进度保存（位置为毫秒）。
 * 位置没变就不保存：否则只是打开看看，或停在这里时其他端又播放了，会用旧位置覆盖服务器上的进度。
 * 都不带本机时间，由服务器按收到的时间记录：本机时钟比服务器慢时，带时间的进度会被当成旧的而忽略
 */
export function useMediaProgress(bookId: Ref<number>) {
  let savedKey = ''
  const keyOf = (index: number, pos: number) => `${index}:${pos}`

  /** 服务器上已有的进度 */
  function setSaved(index: number, pos: number) {
    savedKey = keyOf(index, pos)
  }

  /** keepalive：离开页面时用，页面关闭后请求仍会发完 */
  function save(index: number, pos: number, title: string, keepalive = false) {
    const key = keyOf(index, pos)
    if (key === savedKey) return
    savedKey = key
    // 没存上：下次照常再存
    const failed = () => {
      if (savedKey === key) savedKey = ''
    }
    if (!keepalive) {
      shelfApi.progress(bookId.value, index, pos, title).catch(failed)
      return
    }
    fetch(`/api/shelf/${bookId.value}/progress`, {
      method: 'PUT',
      keepalive: true,
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${getToken()}`, 'X-Client-Id': getClientId() },
      body: JSON.stringify({ index, pos, title }),
    }).catch(failed)
  }

  return { setSaved, save }
}
