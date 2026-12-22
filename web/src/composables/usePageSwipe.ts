import { onBeforeUnmount, ref, watch, type ComputedRef, type Ref } from 'vue'
import { useMessage } from 'naive-ui'
import type { Chapter } from '@/api/types'
import type { PageAnim } from '@/stores/reader'
import type { CurlSession } from '@/composables/usePageAnimation'
import { t } from '@/i18n'

interface TouchSample {
  pos: number
  time: number
}

interface SwipeOverlay {
  dir: 'next' | 'prev'
  kind: PageAnim
  under: HTMLElement | null
  top: HTMLElement | null
  curl: CurlSession | null
  hint: HTMLElement | null
}

/**
 * 分页模式的跟手滑动翻页：
 * - 支持所有翻页动画（平移、覆盖、仿真、淡入淡出、无动画），手指拖动时实时跟手渲染相邻页或跨章提示
 * - 结合拖动距离与松手瞬时速度（惯性轻滑）判定翻页或回弹，反向快甩可取消翻页
 * - 自动避开长按选字、多指缩放与交互按钮，且在锁定翻页轴后阻止浏览器手势干扰
 */
export function usePageSwipe(d: {
  readerEl: Ref<HTMLElement | null>
  pager: Ref<HTMLElement | null>
  isPaged: ComputedRef<boolean>
  isVertical: ComputedRef<boolean>
  pageAnim: ComputedRef<PageAnim>
  pageLoading: Ref<boolean>
  chapters: Ref<Chapter[]>
  curIndex: Ref<number>
  page: Ref<number>
  pageCount: Ref<number>
  pageMetrics: { width: number; gap: number; height: number }
  menuVisible: Ref<boolean>
  hasBlockingState: () => boolean
  hasSelectedText: () => boolean
  setDragOffset: (px: number) => void
  settleSlide: (targetDeltaPage: -1 | 0 | 1, duration: number) => void
  turnPageInstant: (dir: 'next' | 'prev') => Promise<void>
  openPage: (index: number, pos?: number, toLast?: boolean, anim?: 'next' | 'prev' | null, startOffset?: number) => Promise<void>
  pageTransformFor: (targetPage: number) => string
  clipHeightFor: (targetPage: number) => string | undefined
  snapshotFull: (override?: { transform?: string; clipHeight?: string }) => HTMLElement | null
  createChapterHint: (label: string, title: string, opaque?: boolean) => HTMLElement | null
  createCurlSession: (sheet: HTMLElement) => CurlSession
  registerPageAnim: (finish: () => void) => () => void
  finishPageAnims: () => void
}) {
  const message = useMessage()

  const SLOP = 8
  const AXIS_RATIO = 1.1
  const TURN_RATIO = 0.25
  const FLING_VELOCITY = 0.32 // px / ms
  const CANCEL_FLING_VELOCITY = 0.35
  const MIN_FLING_DIST = 18
  const SAMPLE_WINDOW_MS = 120

  let state: 'idle' | 'pending' | 'dragging' | 'ignored' = 'idle'
  let startX = 0
  let startY = 0
  let dragAnchor = 0
  let lastRawDelta = 0
  let lastOffset = 0
  let lastDir: 'next' | 'prev' = 'next'
  let lastCanInChapter = false
  let lastCanCrossChapter = false
  let lastAtBoundary = false
  let lastSwipeAt = 0
  let samples: TouchSample[] = []
  let overlay: SwipeOverlay | null = null

  function wasRecentlySwiped() {
    return Date.now() - lastSwipeAt < 400
  }

  function destroyOverlay(ov: SwipeOverlay | null = overlay) {
    if (!ov) return
    if (ov === overlay) overlay = null
    ov.curl?.destroy()
    ov.top?.remove()
    ov.under?.remove()
    ov.hint?.remove()
  }

  function resetGesture() {
    state = 'idle'
    samples = []
    dragAnchor = 0
    lastRawDelta = 0
    lastOffset = 0
    lastCanInChapter = false
    lastCanCrossChapter = false
    lastAtBoundary = false
  }

  function calcDuration(base: number, remaining: number, dist: number): number {
    return Math.round(Math.max(110, Math.min(base, (Math.max(0, remaining) / Math.max(1, dist)) * base)))
  }

  function getSheetDist(): number {
    const p = d.pager.value
    if (!p) return 1
    return Math.max(1, d.isVertical.value ? p.clientHeight : p.clientWidth)
  }

  function getSlideDist(): number {
    return Math.max(1, d.isVertical.value ? d.pageMetrics.height : d.pageMetrics.width + d.pageMetrics.gap)
  }

  function chapterHintInfo(dir: 'next' | 'prev') {
    const idx = d.curIndex.value + (dir === 'next' ? 1 : -1)
    const ch = d.chapters.value[idx]
    return {
      label: dir === 'next' ? t('松手进入下一章') : t('松手返回上一章'),
      title: ch?.title ?? '',
    }
  }

  function createTargetSheet(dir: 'next' | 'prev', canInChapter: boolean): HTMLElement | null {
    if (canInChapter) {
      const targetPage = d.page.value + (dir === 'next' ? 1 : -1)
      return d.snapshotFull({
        transform: d.pageTransformFor(targetPage),
        clipHeight: d.clipHeightFor(targetPage),
      })
    }
    const { label, title } = chapterHintInfo(dir)
    return d.createChapterHint(label, title, true)
  }

  function ensureOverlay(kind: PageAnim, dir: 'next' | 'prev', canInChapter: boolean): SwipeOverlay | null {
    if (overlay && overlay.dir === dir && overlay.kind === kind) return overlay
    destroyOverlay()

    let under: HTMLElement | null = null
    let top: HTMLElement | null = null
    let curl: CurlSession | null = null

    if (kind === 'cover') {
      if (dir === 'next') {
        top = createTargetSheet(dir, canInChapter)
        if (top) top.classList.add('top', 'shadow')
      } else {
        under = createTargetSheet(dir, canInChapter)
        if (under) under.classList.add('under')
        top = d.snapshotFull()
        if (top) top.classList.add('top', 'shadow')
      }
    } else if (kind === 'curl') {
      if (dir === 'next') {
        under = createTargetSheet(dir, canInChapter)
        if (under) under.classList.add('under')
        top = d.snapshotFull()
        if (top) {
          top.classList.add('top')
          curl = d.createCurlSession(top)
        }
      } else {
        top = createTargetSheet(dir, canInChapter)
        if (top) {
          top.classList.add('top')
          curl = d.createCurlSession(top)
        }
      }
    } else if (kind === 'fade') {
      under = createTargetSheet(dir, canInChapter)
      if (under) under.classList.add('under')
      top = d.snapshotFull()
      if (top) top.classList.add('top')
    }

    overlay = { dir, kind, under, top, curl, hint: null }
    return overlay
  }

  function renderDrag(rawDelta: number) {
    lastRawDelta = rawDelta
    const kind = d.pageAnim.value
    const dir: 'next' | 'prev' = rawDelta < 0 ? 'next' : rawDelta > 0 ? 'prev' : lastDir
    const canInChapter = dir === 'next' ? d.page.value < d.pageCount.value - 1 : d.page.value > 0
    const canCrossChapter = !canInChapter && (dir === 'next' ? d.curIndex.value < d.chapters.value.length - 1 : d.curIndex.value > 0)
    const atBoundary = !canInChapter && !canCrossChapter

    const isSlideLike = kind === 'slide' || kind === 'none'
    const slideDist = getSlideDist()
    const sheetDist = getSheetDist()
    const dist = isSlideLike ? slideDist : sheetDist

    const offset = atBoundary
      ? Math.sign(rawDelta) * Math.min(dist * 0.25, Math.abs(rawDelta) * 0.25)
      : Math.max(-dist, Math.min(dist, rawDelta))

    lastDir = dir
    lastOffset = offset
    lastCanInChapter = canInChapter
    lastCanCrossChapter = canCrossChapter
    lastAtBoundary = atBoundary

    const axis = d.isVertical.value ? 'translateY' : 'translateX'

    if (isSlideLike) {
      d.setDragOffset(offset)
      if (canCrossChapter && Math.abs(offset) > 1) {
        if (!overlay || overlay.dir !== dir || !overlay.hint) {
          destroyOverlay()
          const { label, title } = chapterHintInfo(dir)
          const hint = d.createChapterHint(label, title, false)
          overlay = { dir, kind, under: null, top: null, curl: null, hint }
        }
        if (overlay.hint) {
          const pos = dir === 'next' ? sheetDist + offset : -sheetDist + offset
          overlay.hint.style.transform = `${axis}(${pos}px)`
        }
      } else {
        destroyOverlay()
      }
      return
    }

    // cover / curl / fade
    if (atBoundary) {
      destroyOverlay()
      d.setDragOffset(offset)
      return
    }

    d.setDragOffset(0)
    if (Math.abs(offset) < 0.5) {
      if (overlay) {
        if (kind === 'cover' && overlay.top) {
          overlay.top.style.transform = `${axis}(${overlay.dir === 'next' ? sheetDist : 0}px)`
        } else if (kind === 'curl' && overlay.curl) {
          overlay.curl.render(overlay.dir === 'next' ? 0 : 1)
        } else if (kind === 'fade' && overlay.top) {
          overlay.top.style.opacity = '1'
        }
      }
      return
    }

    const ov = ensureOverlay(kind, dir, canInChapter)
    if (!ov) return

    if (kind === 'cover' && ov.top) {
      const pos = dir === 'next' ? Math.max(0, sheetDist + offset) : Math.max(0, offset)
      ov.top.style.transform = `${axis}(${pos}px)`
    } else if (kind === 'curl' && ov.curl) {
      const progress = dir === 'next' ? Math.max(0, Math.min(1, -offset / sheetDist)) : Math.max(0, Math.min(1, 1 - offset / sheetDist))
      ov.curl.render(progress)
    } else if (kind === 'fade' && ov.top) {
      ov.top.style.opacity = String(Math.max(0, Math.min(1, 1 - Math.abs(offset) / sheetDist)))
    }
  }

  function computeVelocity(now: number): number {
    const recent = samples.filter((s) => now - s.time <= SAMPLE_WINDOW_MS)
    if (recent.length < 2) return 0
    const last = recent[recent.length - 1]
    // 手指停住一段时间后再松手，不再按快速甩动判定
    if (now - last.time > 100) return 0
    const first = recent[0]
    const dt = last.time - first.time
    if (dt < 8) return 0
    return (last.pos - first.pos) / dt
  }

  function settleOverlay(ov: SwipeOverlay, commit: boolean, dir: 'next' | 'prev', offset: number) {
    const kind = ov.kind
    const sheetDist = getSheetDist()
    const axis = d.isVertical.value ? 'translateY' : 'translateX'
    const remaining = commit ? Math.max(0, sheetDist - Math.abs(offset)) : Math.abs(offset)
    const duration = calcDuration(kind === 'curl' ? 320 : 240, remaining, sheetDist)
    const fromPage = d.page.value
    const fromIndex = d.curIndex.value

    let done = false
    let committed = false
    let cancelAnim: () => void = () => {}
    let timer: ReturnType<typeof setTimeout> | null = null
    let unregister: () => void = () => {}

    const complete = (sync = false) => {
      if (done) return
      done = true
      if (timer) clearTimeout(timer)
      unregister()
      cancelAnim()
      // 动画期间页码已被改到别处（跳转标注、朗读跟随、重新分页等）时以那边为准，不再翻页
      if (commit && !committed && d.page.value === fromPage && d.curIndex.value === fromIndex) {
        committed = true
        if (sync) {
          // 被下一次操作打断时立即提交页码，避免丢翻页
          void d.turnPageInstant(dir)
          destroyOverlay(ov)
        } else {
          d.turnPageInstant(dir).finally(() => destroyOverlay(ov))
        }
        return
      }
      destroyOverlay(ov)
    }

    unregister = d.registerPageAnim(() => complete(true))

    if (kind === 'cover' && ov.top) {
      const from = dir === 'next' ? Math.max(0, sheetDist + offset) : Math.max(0, offset)
      const to = dir === 'next' ? (commit ? 0 : sheetDist) : (commit ? sheetDist : 0)
      const anim = ov.top.animate(
        [{ transform: `${axis}(${from}px)` }, { transform: `${axis}(${to}px)` }],
        { duration, easing: 'cubic-bezier(0.22, 1, 0.36, 1)', fill: 'forwards' },
      )
      cancelAnim = () => anim.cancel()
      anim.finished.then(() => complete(false), () => complete(false))
      timer = setTimeout(() => complete(false), duration + 100)
    } else if (kind === 'curl' && ov.curl) {
      const target = dir === 'next' ? (commit ? 1 : 0) : (commit ? 0 : 1)
      cancelAnim = ov.curl.animateTo(target, duration, () => complete(false))
      timer = setTimeout(() => complete(false), duration + 120)
    } else if (kind === 'fade' && ov.top) {
      const from = Math.max(0, Math.min(1, 1 - Math.abs(offset) / sheetDist))
      const to = commit ? 0 : 1
      const anim = ov.top.animate(
        [{ opacity: from }, { opacity: to }],
        { duration, easing: 'cubic-bezier(0.22, 1, 0.36, 1)', fill: 'forwards' },
      )
      cancelAnim = () => anim.cancel()
      anim.finished.then(() => complete(false), () => complete(false))
      timer = setTimeout(() => complete(false), duration + 100)
    } else {
      complete(false)
    }
  }

  function finishDrag(cancelled: boolean) {
    lastSwipeAt = Date.now()
    const kind = d.pageAnim.value
    const isSlideLike = kind === 'slide' || kind === 'none'
    const dir = lastDir
    const offset = lastOffset
    const rawDelta = lastRawDelta
    const canInChapter = lastCanInChapter
    const canCrossChapter = lastCanCrossChapter
    const atBoundary = lastAtBoundary
    const dist = isSlideLike ? getSlideDist() : getSheetDist()
    const velocity = cancelled ? 0 : computeVelocity(performance.now())

    resetGesture()

    let shouldTurn = false
    if (!cancelled && !atBoundary && Math.abs(offset) > 0.5) {
      const movedRatio = Math.abs(offset) / dist
      const sameDir = velocity !== 0 && Math.sign(velocity) === Math.sign(offset)
      const reverseFling = velocity !== 0 && Math.sign(velocity) !== Math.sign(offset) && Math.abs(velocity) >= CANCEL_FLING_VELOCITY
      const isFling = sameDir && Math.abs(velocity) >= FLING_VELOCITY && Math.abs(offset) >= MIN_FLING_DIST
      shouldTurn = !reverseFling && (movedRatio >= TURN_RATIO || isFling)
    }

    if (!cancelled && atBoundary && Math.abs(rawDelta) >= 60) {
      message.info(dir === 'next' ? t('已经是最后一章了') : t('已经是第一章了'))
    }

    if (isSlideLike) {
      if (shouldTurn && canCrossChapter) {
        destroyOverlay()
        const targetIndex = d.curIndex.value + (dir === 'next' ? 1 : -1)
        void d.openPage(targetIndex, 0, dir === 'prev', dir, offset)
        return
      }
      const remaining = shouldTurn ? Math.max(0, dist - Math.abs(offset)) : Math.abs(offset)
      const duration = calcDuration(240, remaining, dist)
      const activeHint = overlay?.hint ?? null
      if (activeHint) {
        const sheetDist = getSheetDist()
        const axis = d.isVertical.value ? 'translateY' : 'translateX'
        const from = dir === 'next' ? sheetDist + offset : -sheetDist + offset
        const to = dir === 'next' ? sheetDist : -sheetDist
        const ov = overlay
        overlay = null
        const anim = activeHint.animate(
          [{ transform: `${axis}(${from}px)` }, { transform: `${axis}(${to}px)` }],
          { duration, easing: 'cubic-bezier(0.22, 1, 0.36, 1)', fill: 'forwards' },
        )
        const cleanup = () => {
          anim.cancel()
          destroyOverlay(ov)
        }
        anim.finished.then(cleanup, cleanup)
        setTimeout(cleanup, duration + 100)
      } else {
        destroyOverlay()
      }
      d.settleSlide(shouldTurn && canInChapter ? (dir === 'next' ? 1 : -1) : 0, duration)
      return
    }

    // cover / curl / fade
    if (atBoundary || !overlay) {
      destroyOverlay()
      d.settleSlide(0, calcDuration(220, Math.abs(offset), dist))
      return
    }

    if (shouldTurn && canCrossChapter) {
      destroyOverlay()
      const targetIndex = d.curIndex.value + (dir === 'next' ? 1 : -1)
      void d.openPage(targetIndex, 0, dir === 'prev', dir, offset)
      return
    }

    // 交由 settleOverlay 管理当前快照层的结束与清理
    const ov = overlay
    overlay = null
    settleOverlay(ov, shouldTurn && canInChapter, dir, offset)
  }

  /** 页面被双指放大时，单指用来移动画面，不翻页 */
  const zoomed = ref(false)
  const viewport = window.visualViewport
  function updateZoomed() {
    zoomed.value = (viewport?.scale ?? 1) > 1.01
  }
  updateZoomed()
  viewport?.addEventListener('resize', updateZoomed)

  function onTouchStart(e: TouchEvent) {
    if (!d.isPaged.value || d.pageLoading.value) return
    if (e.touches.length !== 1) {
      if (state === 'dragging') finishDrag(true)
      else resetGesture()
      return
    }
    if (zoomed.value || d.hasBlockingState()) return
    const target = e.target as HTMLElement | null
    if (!target) return
    // 仅响应正文容器和纸张外留白区域的触摸，忽略菜单、抽屉、弹窗等浮层
    if (target !== d.readerEl.value && !d.pager.value?.contains(target)) return
    if (target.closest('a,button,input,textarea,img.clickable,.sel-bar,.hl-bar,.auto-bar')) return

    const touch = e.touches[0]
    startX = touch.clientX
    startY = touch.clientY
    state = 'pending'
    samples = []
  }

  function onTouchMove(e: TouchEvent) {
    if (state === 'idle' || state === 'ignored') return
    if (!d.isPaged.value || e.touches.length !== 1 || d.hasSelectedText()) {
      if (state === 'dragging') finishDrag(true)
      else resetGesture()
      return
    }

    const touch = e.touches[0]
    const dx = touch.clientX - startX
    const dy = touch.clientY - startY
    const main = d.isVertical.value ? dy : dx
    const cross = d.isVertical.value ? dx : dy

    if (state === 'pending') {
      if (Math.hypot(dx, dy) < SLOP) return
      if (Math.abs(main) >= Math.abs(cross) * AXIS_RATIO) {
        state = 'dragging'
        dragAnchor = main
        if (d.menuVisible.value) d.menuVisible.value = false
        d.finishPageAnims()
        samples = [{ pos: main, time: performance.now() }]
        e.preventDefault()
      } else {
        state = 'ignored'
        return
      }
    }

    if (state === 'dragging') {
      e.preventDefault()
      const now = performance.now()
      samples.push({ pos: main, time: now })
      if (samples.length > 16) samples.shift()
      renderDrag(main - dragAnchor)
    }
  }

  function onTouchEnd() {
    if (state === 'dragging') {
      finishDrag(false)
    } else {
      resetGesture()
    }
  }

  function onTouchCancel() {
    if (state === 'dragging') {
      finishDrag(true)
    } else {
      resetGesture()
    }
  }

  function abort() {
    if (state === 'dragging') finishDrag(true)
    else {
      destroyOverlay()
      resetGesture()
    }
  }

  function bind(el: HTMLElement) {
    el.addEventListener('touchstart', onTouchStart, { passive: true })
    el.addEventListener('touchmove', onTouchMove, { passive: false })
    el.addEventListener('touchend', onTouchEnd, { passive: true })
    el.addEventListener('touchcancel', onTouchCancel, { passive: true })
  }

  function unbind(el: HTMLElement) {
    el.removeEventListener('touchstart', onTouchStart)
    el.removeEventListener('touchmove', onTouchMove)
    el.removeEventListener('touchend', onTouchEnd)
    el.removeEventListener('touchcancel', onTouchCancel)
  }

  // 只在翻页模式下监听：touchmove 不是 passive 的，在滚动模式下会让浏览器每次滚动都先等脚本处理
  watch(() => (d.isPaged.value ? d.readerEl.value : null), (el, old) => {
    if (old) {
      abort()
      unbind(old)
    }
    if (el) bind(el)
  }, { immediate: true })

  onBeforeUnmount(() => {
    abort()
    if (d.readerEl.value) unbind(d.readerEl.value)
    viewport?.removeEventListener('resize', updateZoomed)
  })

  return { wasRecentlySwiped, zoomed, abort }
}
