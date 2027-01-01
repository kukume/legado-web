import { reactive, ref, type Ref } from 'vue'
import { reviewApi, type ReviewSummary } from '@/api'
import type { Book } from '@/api/types'
import { useOfflineStore } from '@/stores/offline'
import { compactNumber } from '@/i18n'

/**
 * 段评（书源 ruleReview）：每章的段评数量、打开某一段的评论
 * onLoaded：某章的段评数量加载完成（数字会改变排版，翻页模式需要重新分页）
 */
export function useReaderReviews(opts: {
  book: Ref<Book | null>
  bookId: Ref<number>
  onLoaded: (index: number) => void
}) {
  const offline = useOfflineStore()
  const summaries = reactive(new Map<number, ReviewSummary>())
  const loading = new Set<number>()

  /** 换源后加一：旧书源的数量不再使用，正在请求的结果也丢弃 */
  let generation = 0

  /** 换源后清空：章节和段落都变了，数量和评论标识不能沿用 */
  function resetReviews() {
    generation++
    summaries.clear()
    loading.clear()
    reviewOpen.value = false
  }

  function loadReviewSummary(index: number) {
    if (!opts.book.value?.hasReview || !offline.online || summaries.has(index) || loading.has(index)) return
    const gen = generation
    loading.add(index)
    reviewApi
      .summary(opts.bookId.value, index)
      .then((r) => {
        if (gen !== generation) return
        summaries.set(index, r)
        if (summaries.size > 30) summaries.delete(summaries.keys().next().value!)
        opts.onLoaded(index)
      })
      .catch(() => {})
      .finally(() => {
        if (gen === generation) loading.delete(index)
      })
  }

  /** 第 index 章第 pn 段的评论数（pn 为 -1 时在标题旁，-2 时在章末，-3 时属于作家说） */
  function reviewCount(index: number, pn: number): number {
    return summaries.get(index)?.counts[String(pn)] ?? 0
  }

  function fmtReview(n: number) {
    return n > 999 && n < 10000 ? '999+' : compactNumber(n)
  }

  // 一开始就有值：段评窗口要随阅读页一起创建（关闭状态），打开时才创建的话第一次没有滑出动画
  const reviewTarget = ref<{ chapterIndex: number; para: number; paraData: string | null; total: number; excerpt: string }>({
    chapterIndex: 0,
    para: 0,
    paraData: null,
    total: 0,
    excerpt: '',
  })
  const reviewOpen = ref(false)

  function openReview(index: number, pn: number, text?: string) {
    const s = summaries.get(index)
    reviewTarget.value = {
      chapterIndex: index,
      para: pn,
      paraData: s?.keys[String(pn)] ?? null,
      total: reviewCount(index, pn),
      excerpt: text ?? '',
    }
    reviewOpen.value = true
  }

  return { loadReviewSummary, resetReviews, reviewCount, fmtReview, reviewTarget, reviewOpen, openReview }
}
