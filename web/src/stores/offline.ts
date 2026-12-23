import { defineStore } from 'pinia'
import { reactive, ref } from 'vue'
import { authApi, shelfApi } from '@/api'
import { deviceOffline, isNetworkError, onServerReachable } from '@/api/http'
import type { AuthorSay, Book, Chapter } from '@/api/types'
import {
  deleteOfflineBook, getLocalProgress, getOfflineBook, getOfflineFile, listDirtyProgress, listOfflineBooks, markProgressSynced,
  offlineContentIndexes, putLocalProgress, putOfflineBook, putOfflineContent, putOfflineFile, setOfflineUser,
} from '@/offline/db'
import { fetchBookFile, isPdfBook } from '@/utils/pdf'
import { t } from '@/i18n'

export interface DownloadTask {
  bookId: number
  bookName: string
  total: number
  done: number
  failed: number
  running: boolean
  error?: string
  cancelled?: boolean
}

/** 检测服务器时每次最多等多久 */
const CHECK_TIMEOUT_MS = 5000

/** 同时下载的章节数 */
const CONCURRENCY = 3

export const useOfflineStore = defineStore('offline', () => {
  const online = ref(typeof navigator === 'undefined' ? true : navigator.onLine)
  /** 已离线下载的书 */
  const bookIds = ref(new Set<number>())
  const tasks = reactive(new Map<number, DownloadTask>())
  let userId: number | null = null

  /** 切换到某个用户的离线数据 */
  async function init(uid: number | null | undefined) {
    if ((uid ?? 0) === userId) return
    userId = uid ?? 0
    setOfflineUser(userId)
    await reloadBookIds()
  }

  async function reloadBookIds() {
    try {
      bookIds.value = new Set((await listOfflineBooks()).map((b) => b.bookId))
    } catch {
      bookIds.value = new Set()
    }
  }

  function setOnline(v: boolean) {
    online.value = v
  }

  // 任何接口有响应就说明连得上服务器，马上解除离线状态
  let reachedAt = 0
  onServerReachable(() => {
    reachedAt = performance.now()
    online.value = true
  })

  /** 检测能不能连上服务器并更新 online。失败时隔一秒再试一次：切回应用、切换网络后的第一个请求常常失败 */
  let checking: Promise<boolean> | null = null
  function check(): Promise<boolean> {
    checking ??= (async () => {
      const start = performance.now()
      for (let i = 0; i < 2 && reachedAt < start; i++) {
        if (i) await new Promise((r) => setTimeout(r, 1000))
        const ctrl = new AbortController()
        const timer = setTimeout(() => ctrl.abort(), CHECK_TIMEOUT_MS)
        // 有响应时（包括检测期间的其他请求）由 onServerReachable 记录，这里不看结果
        await authApi.config(ctrl.signal).catch(() => {})
        clearTimeout(timer)
      }
      online.value = reachedAt >= start
      return online.value
    })().finally(() => (checking = null))
    return checking
  }

  /**
   * 请求失败时调用，返回是否仍能连上服务器。
   * 单个请求失败（切到后台被系统中断、反向代理超时等）不代表离线，先检测一次，确实连不上才标记离线
   * （navigator.onLine 在连着 WiFi 但服务器不可达时仍是 true，不能只看它）
   */
  async function markError(e: unknown): Promise<boolean> {
    if (!isNetworkError(e)) return true
    if (deviceOffline()) {
      online.value = false
      return false
    }
    return check()
  }

  /**
   * 离线下载章节：indexes 为空时下载全部。已下载过的章节会跳过。
   */
  async function download(bookId: number, range?: { start: number; count: number }) {
    const existing = tasks.get(bookId)
    if (existing?.running) return existing
    const [book, chapters] = await Promise.all([shelfApi.get(bookId), shelfApi.chapters(bookId)])
    // PDF 的正文是在浏览器里渲染的页面：离线阅读需要原文件
    if (isPdfBook(book) && !(await getOfflineFile(bookId))) {
      await putOfflineFile(bookId, new Blob([await fetchBookFile(bookId)], { type: 'application/pdf' }))
    }
    await putOfflineBook(book, chapters)
    bookIds.value = new Set(bookIds.value).add(bookId)

    const have = await offlineContentIndexes(bookId)
    const start = range ? Math.max(0, range.start) : 0
    const end = range ? Math.min(chapters.length, start + range.count) : chapters.length
    const todo = chapters.slice(start, end).filter((c) => !c.isVolume && !have.has(c.index)).map((c) => c.index)

    tasks.set(bookId, { bookId, bookName: book.name, total: todo.length, done: 0, failed: 0, running: true })
    // 必须从 reactive Map 中取出代理对象再修改，界面才会更新
    const task = tasks.get(bookId)!
    let next = 0
    const worker = async () => {
      while (next < todo.length && !task.cancelled) {
        const index = todo[next++]
        try {
          const c = await shelfApi.content(bookId, index, false, true)
          // 不完整的章节（书源分页获取失败）不保存，算作失败，之后重新下载时会再获取
          if (c.incomplete) {
            task.failed++
            continue
          }
          await putOfflineContent(bookId, index, c.title, c.content, c.authorSay)
          task.done++
        } catch (e: any) {
          if (isNetworkError(e)) {
            task.cancelled = true
            task.error = t('网络中断，下载已暂停')
            markError(e)
          } else if (e?.name === 'QuotaExceededError' || /quota/i.test(String(e?.message))) {
            task.cancelled = true
            task.error = t('存储空间不足')
          } else {
            task.failed++
          }
        }
      }
    }
    await Promise.all(Array.from({ length: Math.min(CONCURRENCY, todo.length) }, worker))
    task.running = false
    return task
  }

  function cancel(bookId: number) {
    const task = tasks.get(bookId)
    if (task?.running) {
      task.cancelled = true
      task.error = t('已取消')
    }
  }

  async function remove(bookId: number) {
    cancel(bookId)
    await deleteOfflineBook(bookId)
    tasks.delete(bookId)
    const s = new Set(bookIds.value)
    s.delete(bookId)
    bookIds.value = s
  }

  /**
   * 在线阅读已下载的书时，顺手更新本地的书籍信息和目录。
   * 换源后章节序号对不上，旧的正文全部删除（书仍保持离线状态，之后读到的章节会重新保存）。
   */
  async function refreshBook(book: Book, chapters: Chapter[]) {
    if (!bookIds.value.has(book.id)) return
    try {
      const old = await getOfflineBook(book.id)
      if (old && old.book.bookUrl !== book.bookUrl) await deleteOfflineBook(book.id)
      await putOfflineBook(book, chapters)
    } catch {
      /* ignore */
    }
  }

  /** 在线读到的章节：已下载的书顺手存下来 */
  async function saveContent(bookId: number, index: number, title: string, content: string, authorSay?: AuthorSay | null) {
    if (bookIds.value.has(bookId)) await putOfflineContent(bookId, index, title, content, authorSay).catch(() => {})
  }

  // ---------------- 阅读进度 ----------------

  /**
   * 记录进度：先写本地，再尝试同步到服务器。
   * 在线时以服务器时间记录（不带本机时间）：本机时钟比服务器慢时，带本机时间会被当成“更早的进度”而忽略，
   * 其他端（如 IDE 插件，以服务器时间保存）的进度之后就一直存不上。离线期间的进度联网后才按本机时间比较（syncProgress）
   */
  async function saveProgress(bookId: number, index: number, pos: number, title: string) {
    const time = Date.now()
    await putLocalProgress({ bookId, index, pos, title, time, dirty: true }).catch(() => {})
    try {
      await shelfApi.progress(bookId, index, pos, title)
      await markProgressSynced(bookId, time).catch(() => {})
    } catch (e) {
      markError(e)
    }
  }

  /** 把离线期间的进度同步到服务器 */
  let syncing = false
  async function syncProgress() {
    if (syncing) return 0
    syncing = true
    let n = 0
    try {
      for (const p of await listDirtyProgress()) {
        try {
          await shelfApi.progress(p.bookId, p.index, p.pos, p.title, p.time)
          await markProgressSynced(p.bookId, p.time)
          n++
        } catch (e) {
          if (isNetworkError(e)) {
            markError(e)
            break
          }
          // 书已被删除等：不再重试
          await markProgressSynced(p.bookId, p.time).catch(() => {})
        }
      }
    } catch {
      /* 本地存储不可用 */
    } finally {
      syncing = false
    }
    return n
  }

  /** 服务器进度与本地未同步进度中较新的一个（已同步的本地记录以服务器为准，避免手机时间不准） */
  async function resolveProgress(book: Book): Promise<{ index: number; pos: number; local: boolean }> {
    const local = await getLocalProgress(book.id).catch(() => undefined)
    if (local?.dirty && local.time > (book.durChapterTime || 0)) return { index: local.index, pos: local.pos, local: true }
    // 本地没存上的进度比服务器上的旧（之后在其他端读过）：作废，不再补传
    if (local?.dirty) await markProgressSynced(book.id, local.time).catch(() => {})
    return { index: book.durChapterIndex, pos: book.durChapterPos, local: false }
  }

  /** 离线时读取书籍（书籍信息使用本地进度） */
  async function loadOfflineBook(bookId: number) {
    const rec = await getOfflineBook(bookId)
    if (!rec) return null
    const p = await getLocalProgress(bookId).catch(() => undefined)
    const book = { ...rec.book }
    if (p && p.time > (book.durChapterTime || 0)) {
      Object.assign(book, { durChapterIndex: p.index, durChapterPos: p.pos, durChapterTitle: p.title, durChapterTime: p.time })
    }
    return { book, chapters: rec.chapters }
  }

  /** 离线书架 */
  async function loadOfflineShelf(): Promise<Book[]> {
    const list = await listOfflineBooks()
    const books = await Promise.all(list.map((r) => loadOfflineBook(r.bookId)))
    return books.filter((b): b is { book: Book; chapters: Chapter[] } => !!b).map((b) => b.book)
  }

  return {
    online, bookIds, tasks, init, reloadBookIds, setOnline, check, markError, download, cancel, remove, refreshBook,
    saveContent, saveProgress, syncProgress, resolveProgress, loadOfflineBook, loadOfflineShelf,
  }
})
