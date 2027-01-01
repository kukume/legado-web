/**
 * 从底部滑出的弹窗：触摸屏上按住顶部下滑关闭。用在 placement="bottom" 的 n-drawer 上：
 * `<n-drawer @pointerdown="(e: PointerEvent) => dragSheet(e, close)">`。
 *
 * 可以按住的地方是 n-drawer-content 自带的标题栏，和标了 data-sheet-handle 的元素（样式见 base.css）
 */
const HANDLE = '.n-drawer-header, [data-sheet-handle]'
const CONTROL = 'button, a, input, textarea, select, [role="button"]'
/** 松手时下滑超过这个距离（矮的弹窗按高度的四分之一）就关闭 */
const CLOSE_DISTANCE = 120
/** 快速下滑（像素 / 毫秒）时，距离不够也关闭 */
const FLICK_SPEED = 0.5
const FLICK_DISTANCE = 24
const ANIMATION_MS = 200

/** 正在拖动的弹窗。拖动途中被移除（如按了 Esc）时收不到松手事件，所以用时要看它还在不在页面上 */
let active: HTMLElement | null = null

export function dragSheet(e: PointerEvent, close: () => void) {
  // 鼠标可以点遮罩、关闭按钮，不处理，标题里的文字也能照常选中
  if (active?.isConnected || e.pointerType === 'mouse') return
  const sheet = e.currentTarget as HTMLElement
  const target = e.target as HTMLElement
  if (!target.closest(HANDLE) || target.closest(CONTROL)) return

  active = sheet
  const id = e.pointerId
  const startY = e.clientY
  let dy = 0
  let speed = 0
  let last = { y: e.clientY, time: e.timeStamp }
  sheet.setPointerCapture(id)
  sheet.style.transition = 'none'

  function move(ev: PointerEvent) {
    if (ev.pointerId !== id) return
    dy = Math.max(0, ev.clientY - startY)
    const dt = ev.timeStamp - last.time
    if (dt > 0) speed = (ev.clientY - last.y) / dt
    last = { y: ev.clientY, time: ev.timeStamp }
    sheet.style.transform = `translateY(${dy}px)`
  }

  function end(ev: PointerEvent) {
    if (ev.pointerId !== id) return
    active = null
    sheet.removeEventListener('pointermove', move)
    sheet.removeEventListener('pointerup', end)
    sheet.removeEventListener('pointercancel', end)
    // 停住一会儿再松手不算快速下滑
    const flick = speed > FLICK_SPEED && dy > FLICK_DISTANCE && ev.timeStamp - last.time < 100
    const far = dy > Math.min(CLOSE_DISTANCE, sheet.offsetHeight / 4)
    const closing = ev.type === 'pointerup' && (flick || far)
    sheet.style.transition = `transform ${ANIMATION_MS}ms ease-out`
    sheet.style.transform = closing ? 'translateY(100%)' : 'translateY(0)'
    // 动画结束后还原，之后的位置由弹窗自己的样式决定
    setTimeout(() => {
      if (active === sheet) return
      sheet.style.transition = ''
      sheet.style.transform = ''
    }, ANIMATION_MS + 50)
    if (closing) close()
  }

  sheet.addEventListener('pointermove', move)
  sheet.addEventListener('pointerup', end)
  sheet.addEventListener('pointercancel', end)
}
