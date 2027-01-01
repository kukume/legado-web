<script setup lang="ts">
import { goBack } from '@/utils/navigation'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NConfigProvider, NIcon, NInput, NModal, NSpace, NSpin, darkTheme, useDialog, useMessage, type GlobalThemeOverrides } from 'naive-ui'
import { isLight } from '@/utils/color'
import { ChevronBackOutline, ChevronForwardOutline } from '@vicons/ionicons5'
import { prefsApi, searchApi, shelfApi, toOpenRequest, type AiKind } from '@/api'
import QuickReplaceModal from '@/components/QuickReplaceModal.vue'
import DictModal from '@/components/DictModal.vue'
import ReadAloudPanel from '@/components/ReadAloudPanel.vue'
import ImageViewer from '@/components/ImageViewer.vue'
import TtsEngineManager from '@/components/TtsEngineManager.vue'
import ReviewDrawer from '@/components/ReviewDrawer.vue'
import CustomThemeModal from '@/components/CustomThemeModal.vue'
import ChangeSourceModal from '@/components/ChangeSourceModal.vue'
import KeyBindingsModal from '@/components/KeyBindingsModal.vue'
import ChapterBody from '@/components/reader/ChapterBody.vue'
import { useHighlightStore } from '@/stores/highlight'
import { blankHighlightRule, chapterLayout, createHighlighter, marksOnly, parseStyle, stringifyStyle, type HighlightRule, type HighlightStyle } from '@/utils/highlight'
import { lastHighlightStyle, saveLastHighlightStyle, useBookHighlights } from '@/composables/useBookHighlights'
import HighlightActionBar from '@/components/reader/HighlightActionBar.vue'
import HighlightStyleEditor from '@/components/rules/HighlightStyleEditor.vue'
import HighlightRuleEditModal from '@/components/rules/HighlightRuleEditModal.vue'
import { isPdfBook, pdfPageOf, primePages } from '@/utils/pdf'
import ReaderMenu from '@/components/reader/ReaderMenu.vue'
import ReaderTocDrawer from '@/components/reader/ReaderTocDrawer.vue'
import ReaderSettingsDrawer from '@/components/reader/ReaderSettingsDrawer.vue'
import AutoReadBar from '@/components/reader/AutoReadBar.vue'
import SelectionBar from '@/components/reader/SelectionBar.vue'
import ThemeFollowBar from '@/components/reader/ThemeFollowBar.vue'
import AiSummaryPanel from '@/components/reader/AiSummaryPanel.vue'
import RecapBar from '@/components/reader/RecapBar.vue'
import { useAuthStore } from '@/stores/auth'
import { useThemeFollow } from '@/composables/useThemeFollow'
import AddBookmarkModal from '@/components/reader/AddBookmarkModal.vue'
import type { BookmarkDraft, Segment } from '@/components/reader/types'
import { deviceOffline, getClientId, getToken, isNetworkError, proxyImage } from '@/api/http'
import { putLocalProgress } from '@/offline/db'
import { useOfflineStore } from '@/stores/offline'
import type { Book, BookHighlight, Bookmark, BookSearchHit, Chapter, SearchBook } from '@/api/types'
import { customFontId, customThemeKey, customToTheme, fontFamily, readerThemes, useReaderStore, type CustomTheme, type PageAnim } from '@/stores/reader'
import { parseContent, type ContentImage } from '@/utils/content'
import { useScriptEffects } from '@/utils/effects'
import { eventToKey, findAction } from '@/utils/keys'
import { useScrollMode } from '@/composables/useScrollMode'
import { usePagedMode } from '@/composables/usePagedMode'
import { usePageSwipe } from '@/composables/usePageSwipe'
import { useTextSelection } from '@/composables/useTextSelection'
import { useWakeLock } from '@/composables/useWakeLock'
import { loadCustomFont } from '@/utils/customFont'
import { animateScrollTo, cancelScrollAnimation } from '@/utils/animateScroll'
import { setPageThemeColor } from '@/utils/themeColor'
import { useAutoRead } from '@/composables/useAutoRead'
import { useReadingStats } from '@/composables/useReadingStats'
import { useChapterContent } from '@/composables/useChapterContent'
import { useReaderReviews } from '@/composables/useReaderReviews'
import { useReaderTts } from '@/composables/useReaderTts'
import { useFullscreen } from '@/composables/useFullscreen'
import { copyText } from '@/utils/clipboard'
import { findTextRange, flashRange } from '@/utils/textRange'
import { t } from '@/i18n'

/**
 * 阅读页：滚动模式 / 翻页模式的排版、翻页和进度，以及把各部分组合起来。
 * 菜单、目录、设置等界面在 components/reader/，正文加载、段评、朗读、全屏在 composables/
 */
const route = useRoute()
const router = useRouter()
const message = useMessage()
const readerStore = useReaderStore()
const offline = useOfflineStore()
const cfg = computed(() => readerStore.config)

const bookId = computed(() => Number(route.params.id))
const book = ref<Book | null>(null)
/** 高亮规则：粗体会改变文字宽度，翻页模式下规则变化后要重新分页（见下面的排版 watch） */
const highlight = useHighlightStore()
highlight.load()
const hlBookName = computed(() => book.value?.name ?? '')
const hlBookOrigin = computed(() => book.value?.origin ?? '')
/** 高亮规则关闭时仍显示手动标注 */
const hl = computed(() =>
  cfg.value.highlight === false ? marksOnly : createHighlighter(highlight.rules, { name: hlBookName.value, origin: hlBookOrigin.value }),
)
const chapters = ref<Chapter[]>([])
const loadingInit = ref(true)
const menuVisible = ref(false)
const showToc = ref(false)
const showSettings = ref(false)
const showChange = ref(false)
const showKeys = ref(false)
const { isFullscreen, toggleFullscreen } = useFullscreen()

const customThemes = computed(() => cfg.value.customThemes ?? [])
/** 当前使用的自定义主题（使用内置主题时为 undefined） */
const currentCustom = computed(() => customThemes.value.find((c) => customThemeKey(c.id) === cfg.value.theme))
const theme = computed(() =>
  currentCustom.value ? customToTheme(currentCustom.value) : readerThemes.find((th) => th.key === cfg.value.theme) ?? readerThemes[0],
)

/**
 * 正文、菜单、朗读面板等画在正文主题颜色上的组件，按正文主题的深浅选 naive-ui 主题：
 * 系统深色模式下用浅色正文主题（羊皮纸、白色等）时，按钮文字仍是深色，不会浅字配浅底看不清；反之亦然
 */
const readerDark = computed(() => !isLight(theme.value.bg))
const readerUiTheme = computed(() => (readerDark.value ? darkTheme : null))
const readerUiOverrides = computed<GlobalThemeOverrides>(() => {
  const d = readerDark.value
  return {
    common: {
      primaryColor: d ? '#d4a15c' : '#9c6b30',
      primaryColorHover: d ? '#e0b374' : '#b07c3c',
      primaryColorPressed: d ? '#b98945' : '#83581f',
      primaryColorSuppl: d ? '#d4a15c' : '#9c6b30',
    },
  }
})

// ---- 自定义主题的编辑 ----
const showThemeEditor = ref(false)
const editingTheme = ref<CustomTheme | null>(null)
function newTheme() {
  editingTheme.value = null
  showThemeEditor.value = true
}
function editTheme(c: CustomTheme) {
  editingTheme.value = c
  showThemeEditor.value = true
}
function onThemeSaved(c: CustomTheme) {
  const list = [...customThemes.value]
  const i = list.findIndex((x) => x.id === c.id)
  if (i >= 0) list[i] = c
  else list.push(c)
  cfg.value.customThemes = list
  cfg.value.theme = customThemeKey(c.id)
}
/** 夜间 / 日间切换：记住切到夜间前的主题（可能是自定义主题），切回时恢复 */
/** 系统切换深浅色模式时提示（或自动）切换正文主题 */
const themeFollow = useThemeFollow(cfg)
/** 日间 / 夜间按钮：在最近使用的浅色、深色主题之间切换 */
const toggleNight = () => themeFollow.toggle()
function onThemeDeleted(id: string) {
  cfg.value.customThemes = customThemes.value.filter((c) => c.id !== id)
  if (cfg.value.theme === customThemeKey(id)) cfg.value.theme = 'paper'
}
const cssVars = computed(() => ({
  '--r-bg': theme.value.bg,
  '--r-desk': theme.value.desk,
  '--r-text': theme.value.text,
  '--r-panel': theme.value.panel,
  '--r-font-size': `${cfg.value.fontSize}px`,
  '--r-line-height': String(cfg.value.lineHeight),
  '--r-para-gap': `${cfg.value.paragraphSpacing}em`,
  '--r-letter': `${cfg.value.letterSpacing}em`,
  '--r-width': `${cfg.value.width}px`,
  '--r-font': fontFamily(cfg.value.fontFamily),
  '--r-indent': cfg.value.indent ? '2em' : '0',
  '--r-weight': String(cfg.value.fontWeight),
  '--r-title-size': `${cfg.value.titleSize ?? 1.4}em`,
  '--r-title-align': cfg.value.titleAlign === 'center' ? 'center' : 'left',
  '--r-title-display': cfg.value.titleAlign === 'hidden' ? 'none' : 'block',
  '--r-title-top': `${cfg.value.titleTop ?? 0.4}em`,
  '--r-title-bottom': `${cfg.value.titleBottom ?? 1.2}em`,
}))

// ---------------- 正文加载、段评 ----------------

const { contentCache, fetchContent, prefetch, reset: resetContent } = useChapterContent(bookId, chapters)

const { loadReviewSummary, resetReviews, reviewCount, fmtReview, reviewTarget, reviewOpen, openReview } = useReaderReviews({
  book,
  bookId,
  // 段评数字会改变排版，分页模式需要重新计算页数
  onLoaded: async (index) => {
    if (isPaged.value && pageSeg.value?.index === index) {
      await nextTick()
      await measurePages()
    }
  },
})

let switchedToVideo = false
function switchToVideo(index: number) {
  if (switchedToVideo) return
  switchedToVideo = true
  router.replace({ name: "watch", params: { id: bookId.value }, query: { index: String(index) } })
}

async function loadSegment(index: number, refresh = false): Promise<Segment> {
  const ch = chapters.value[index]
  try {
    const c = await fetchContent(index, refresh)
    // 正文实际上是视频地址（聚合书源的短剧等）：改用短剧播放页（服务器已把这本书标记为视频）
    if (c.video) switchToVideo(index)
    const paras = parseContent(c.content, !!book.value?.isLocal)
    if (isPdf.value) {
      const pages = paras.flatMap((p) => (p.type === 'img' ? [pdfPageOf(p.img.display)] : [])).filter((n): n is number => n !== null)
      await primePages(bookId.value, pages)
    } else loadReviewSummary(index)
    return { index, title: c.title || ch?.title || '', paras, authorSay: c.authorSay }
  } catch (e: any) {
    if (!isNetworkError(e)) autoChangeSource()
    return { index, title: ch?.title || '', paras: [], error: e.message }
  }
}

// ---------------- 当前进度 ----------------

const curIndex = ref(0)
const curPos = ref(0) // 0-10000 章节内进度
const curTitle = computed(() => chapters.value[curIndex.value]?.title ?? '')
const progressPercent = computed(() =>
  chapters.value.length ? (((curIndex.value + curPos.value / 10000) / chapters.value.length) * 100).toFixed(1) : '0',
)

let saveTimer: ReturnType<typeof setTimeout> | null = null
/**
 * 最近一次保存（或打开时、跟随其他端时与服务器一致）的位置。位置没变就不再保存：
 * 否则页面在后台放着、其他端读到了后面，这里关闭页面或重新打开时，会把旧位置以当前时间再存一次，覆盖其他端的进度
 */
let savedKey = ''
const progressKey = (index: number, pos: number) => `${index}:${Math.round(pos)}`
function scheduleSave() {
  if (saveTimer) clearTimeout(saveTimer)
  saveTimer = setTimeout(saveProgress, 1500)
}

function saveProgress(keepalive = false) {
  if (!book.value) return
  // 刚跟随其他端跳转：位置就是服务器上的进度，不用再存（也避免存回去后其他端又跟着跳）
  if (!keepalive && Date.now() < remoteUntil) return
  const index = curIndex.value
  const pos = Math.round(curPos.value)
  const title = curTitle.value
  const key = progressKey(index, pos)
  if (key === savedKey) return
  savedKey = key
  if (keepalive) {
    // 页面关闭时：本地记录 + keepalive 请求（离线时请求失败，下次联网再同步）
    const time = Date.now()
    putLocalProgress({ bookId: bookId.value, index, pos, title, time, dirty: true }).catch(() => {})
    // 以服务器时间记录（见 offline.saveProgress）；本地记录仍带本机时间，请求失败时联网后再按时间同步
    const body = JSON.stringify({ index, pos, title })
    const url = `/api/shelf/${bookId.value}/progress`
    fetch(url, {
      method: 'PUT',
      keepalive: true,
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${getToken()}`, 'X-Client-Id': getClientId() },
      body,
    }).catch(() => {})
  } else {
    offline.saveProgress(bookId.value, index, pos, title)
  }
}

// ---------------- 翻页方式 ----------------

/** 漫画（图片书源）：固定上下滚动，图片铺满、无间隔 */
/** PDF 本地书的正文是一页页的图片，也按漫画的方式排版 */
const isPdf = computed(() => isPdfBook(book.value))
const isComic = computed(() => !!book.value?.isImage || isPdf.value)
/** 实际使用的翻页方式（漫画固定为上下滚动） */
const mode = computed(() => (isComic.value ? "scroll" : cfg.value.mode))
/** 分页模式：左右翻页 / 上下翻页 */
const isPaged = computed(() => mode.value === "page" || mode.value === "vpage")
const isVertical = computed(() => mode.value === "vpage")

/** 窗口尺寸（判断是否双页） */
const winSize = reactive({ w: window.innerWidth, h: window.innerHeight })
const onWinResize = () => Object.assign(winSize, { w: window.innerWidth, h: window.innerHeight })
window.addEventListener("resize", onWinResize)
onBeforeUnmount(() => window.removeEventListener("resize", onWinResize))
/** 双页显示：左右翻页、横向且足够宽（每页至少约 350px）时，一屏左右两页并排 */
const isDouble = computed(() => mode.value === "page" && cfg.value.doublePage !== "off" && winSize.w >= 960 && winSize.w > winSize.h)
/** 翻页动画（漫画为滚动模式，不涉及） */
const pageAnims: PageAnim[] = ["slide", "cover", "curl", "fade", "none"]
const pageAnim = computed<PageAnim>(() => (pageAnims.includes(cfg.value.pageAnim as PageAnim) ? cfg.value.pageAnim! : "slide"))

// 上下滚动
const {
  scroller, segments, segRefs, setSegRef, loadingMore, openScroll, appendNext, onScroll,
  onTouchStart: onScrollerTouchStart, onTouchEnd: onScrollerTouchEnd, scrollBy, rememberScrollTop,
} = useScrollMode({
  chapters, curIndex, curPos, menuVisible, loadSegment, prefetch, scheduleSave,
  active: () => mode.value === 'scroll',
  isCached: (i) => contentCache.has(i),
  preload: (i) => fetchContent(i, false, true).catch(() => {}),
  onScrolled: () => selection.show && textSel.update(),
})

// 左右翻页、上下翻页
const readerEl = ref<HTMLElement | null>(null)
const {
  pager, columns, pageClip, pageSeg, page, pageCount, pageLoading, pageMetrics, pageStarts,
  clipStyle, columnStyle, openPage, measurePages, remeasure, onResize, updatePagePos, nextPage, prevPage,
  setDragOffset, settleSlide, turnPageInstant, pageTransformFor, clipHeightFor,
  snapshotFull, createChapterHint, createCurlSession, registerPageAnim, finishPageAnims,
} = usePagedMode({
  chapters, curIndex, curPos, isVertical, isDouble, pageAnim, loadSegment, prefetch, scheduleSave,
  active: () => isPaged.value,
})

// ---------------- 朗读 ----------------

const { tts, ttsEngines, ttsVoices, browserTts, ttsEngineName, ttsStart, ttsStartAt, ttsToggle, ttsStop, ttsSkip, reloadEngines } = useReaderTts({
  cfg, chapters, curIndex, isPaged, isVertical, pageSeg, segments, pageClip, scroller, columns,
  page, pageCount, pageStarts, pageMetrics, updatePagePos, openPage, openScroll, appendNext,
  onStart: () => (menuVisible.value = false),
  bookName: () => book.value?.name ?? "",
  coverUrl: () => {
    const c = book.value?.customCoverUrl || book.value?.coverUrl
    return c ? imgSrc(c) : undefined
  },
})

// 阅读时屏幕常亮
useWakeLock(() => cfg.value.keepScreenOn !== false)
const showTtsEngines = ref(false)
// 顶部状态栏（添加到主屏幕后打开时）与阅读背景同色
watch(() => theme.value.bg, (bg) => setPageThemeColor(bg), { immediate: true })
onBeforeUnmount(() => setPageThemeColor(null))

// ---------------- 通用操作 ----------------

async function goChapter(index: number, pos = 0, save = true) {
  if (index < 0 || index >= chapters.value.length) return
  showToc.value = false
  menuVisible.value = false
  if (isPaged.value) await openPage(index, pos)
  else await openScroll(index, pos)
  if (save) saveProgress()
}

// ---------------- 多端同步 ----------------
// 同一账号在其他地方（其他标签页、设备、IDE 插件）读同一本书时，跟着翻章、滚动。
// 本端正在操作（最近 3 秒内有点击、滚轮、按键、触摸）、朗读或自动翻页时不跟随，免得两边互相拉扯

/** 最近一次本端的用户操作 */
let lastLocalInput = 0
/** 跟随其他端跳转后的一小段时间内不保存进度 */
let remoteUntil = 0
/** 正在跟随其他端打开的章节（阅读统计不把它算作在这里读完上一章） */
let followedChapter = -1
const markLocalInput = (e: Event) => {
  lastLocalInput = Date.now()
  // 用户自己操作时停下跟随其他端的滚动动画；滚轮、触摸时也停下点击翻屏的动画（否则和用户的滚动抢）。
  // 点击、按键本身可能就是翻屏，不停下翻屏动画：连续点击时接着上一次的终点翻
  cancelScrollAnimation(scroller.value, e.type === "wheel" || e.type === "touchstart" ? undefined : "follow")
  // 跟随其他端之后用户自己又操作了：照常保存（否则这几秒内的翻章不会保存）
  remoteUntil = 0
}
const localInputEvents = ["pointerdown", "wheel", "keydown", "touchstart"] as const
localInputEvents.forEach((ev) => window.addEventListener(ev, markLocalInput, { capture: true, passive: true }))
onBeforeUnmount(() => localInputEvents.forEach((ev) => window.removeEventListener(ev, markLocalInput, { capture: true })))

interface RemoteProgress { bookId: number; index: number; pos: number; time: number }

function onRemoteProgress(e: Event) {
  const p = (e as CustomEvent<RemoteProgress>).detail
  if (!p || p.bookId !== bookId.value || loadingInit.value || !chapters.value.length) return
  if (Date.now() - lastLocalInput < 3000 || tts.active || autoRead.running.value) return
  if (p.index < 0 || p.index >= chapters.value.length) return
  // 已经在这个位置附近（如刚刷新过）：不动
  if (p.index === curIndex.value && Math.abs(p.pos - curPos.value) < 30) return
  remoteUntil = Date.now() + 3000
  savedKey = progressKey(p.index, p.pos)
  if (saveTimer) clearTimeout(saveTimer)
  if (p.index === curIndex.value && jumpWithinChapter(p.index, p.pos)) return
  followedChapter = p.index
  // 翻页模式换章：用翻页动画（往后读向左翻，往前读向右翻）；滚动模式直接打开那一章
  if (isPaged.value) openPage(p.index, p.pos, false, p.index > curIndex.value ? "next" : "prev")
  else goChapter(p.index, p.pos, false)
}

/** 同一章内跳到指定位置；当前章不在页面上（如滚动模式下已被移除）时返回 false，改为重新打开章节 */
function jumpWithinChapter(index: number, pos: number): boolean {
  if (isPaged.value) {
    if (pageSeg.value?.index !== index || pageCount.value < 1) return false
    page.value = Math.min(pageCount.value - 1, Math.max(0, Math.floor((pos / 10000) * pageCount.value + 0.01)))
    curPos.value = pos
    return true
  }
  const el = segRefs.get(index)
  if (!el || !scroller.value) return false
  // 滑动过去，看得出是跟着其他端动的
  animateScrollTo(scroller.value, el.offsetTop + (pos / 10000) * el.offsetHeight, 450, "follow")
  return true
}

/** 底部菜单的进度条：跳到本章内的位置（拖动时连续调用，不用动画） */
function seekInChapter(pos: number) {
  const index = curIndex.value
  if (isPaged.value) {
    if (!jumpWithinChapter(index, pos)) return goChapter(index, pos)
  } else {
    const el = segRefs.get(index)
    if (!el || !scroller.value) return goChapter(index, pos)
    cancelScrollAnimation(scroller.value)
    scroller.value.scrollTop = el.offsetTop + (pos / 10000) * el.offsetHeight
    // 拖动进度条引起的滚动不收起菜单
    rememberScrollTop()
    curPos.value = pos
  }
  scheduleSave()
}

window.addEventListener("legado:progress", onRemoteProgress)
onBeforeUnmount(() => window.removeEventListener("legado:progress", onRemoteProgress))

function nextChapter() {
  goChapter(curIndex.value + 1)
}

function prevChapter() {
  goChapter(curIndex.value - 1)
}

/** 正在刷新本章（刷新按钮转圈、防止重复点击） */
const reloading = ref(false)

async function reloadChapter() {
  if (reloading.value) return
  reloading.value = true
  contentCache.delete(curIndex.value)
  const idx = curIndex.value
  try {
    const res = await fetchContent(idx, true).catch((e) => {
      message.error(t('刷新失败：{0}', [e.message]))
      return null
    })
    await goChapter(idx, curPos.value)
    if (res?.incomplete) message.warning(t('本章仍不完整，书源后续页面获取失败，可稍后再试'))
    else if (res) message.success(t('本章已刷新'), { duration: 1500 })
  } finally {
    reloading.value = false
  }
}

// ---------------- 选中文字：复制、添加书签、添加替换规则、查字典 ----------------

const textSel = useTextSelection({
  root: () => (isPaged.value ? pager.value : scroller.value),
  chapterEl: (i) => (isPaged.value ? null : segRefs.get(i)),
  fallbackChapter: () => curIndex.value,
})
const selection = textSel.selection
const clearSelection = textSel.clear

/** 书签的章内位置：翻页模式为当前页的位置，滚动模式按选中段落在本章中的位置计算 */
function selectionPos(): number {
  if (isPaged.value) return Math.round(curPos.value)
  if (selection.segHeight > 0) return Math.round(Math.max(0, Math.min(1, selection.paraTop / selection.segHeight)) * 10000)
  return selection.chapter === curIndex.value ? Math.round(curPos.value) : 0
}

async function copySelection() {
  const ok = await copyText(selection.text)
  if (ok) message.success(t('已复制'))
  else message.error(t('当前浏览器不允许复制，请使用系统菜单中的“拷贝”'))
  clearSelection()
}

const tocDrawer = ref<InstanceType<typeof ReaderTocDrawer> | null>(null)
/** 待确认的书签：点“书签”后先弹出确认框，可以写备注 */
const bookmarkDraft = ref<BookmarkDraft | null>(null)

function addBookmark() {
  const idx = selection.chapter >= 0 ? selection.chapter : curIndex.value
  bookmarkDraft.value = {
    chapterIndex: idx,
    chapterName: chapters.value[idx]?.title ?? "",
    chapterPos: selectionPos(),
    bookText: selection.text.slice(0, 2000),
    content: "",
  }
  clearSelection()
}

const showReplace = ref(false)
const replaceText = ref("")
function openReplace() {
  replaceText.value = selection.text
  clearSelection()
  showReplace.value = true
}
const showDict = ref(false)
const dictWord = ref("")
/** 本书的正文处理开关（只对有文字的书显示） */
const processing = computed(() =>
  book.value && !isComic.value && !book.value.isAudio && !book.value.isVideo
    ? { reSegment: !!book.value.reSegment, removeSameTitle: book.value.removeSameTitle !== false, useReplaceRule: book.value.useReplaceRule !== false }
    : null,
)

/** 修改正文处理后清空正文缓存，按新的设置重新显示当前章节 */
async function setProcessing(key: "reSegment" | "removeSameTitle" | "useReplaceRule", value: boolean) {
  if (!book.value) return
  try {
    book.value = await shelfApi.update(book.value.id, { [key]: value })
    resetContent()
    await goChapter(curIndex.value, curPos.value)
  } catch (e: any) {
    message.error(e.message)
  }
}

/** 简繁转换（服务器返回正文和目录时转换，对所有书生效）：0 关闭、1 繁体转简体、2 简体转繁体 */
const chineseType = ref(0)
prefsApi.get<number>('chineseConverterType').then((v) => (chineseType.value = Number(v) || 0)).catch(() => {})

async function setChinese(type: number) {
  const old = chineseType.value
  chineseType.value = type
  try {
    await prefsApi.set('chineseConverterType', type)
  } catch (e: any) {
    chineseType.value = old
    message.error(e.message)
    return
  }
  const id = bookId.value
  const list = await shelfApi.chapters(id).catch(() => null)
  if (id !== bookId.value) return
  if (list?.length) chapters.value = list
  resetContent()
  await goChapter(curIndex.value, curPos.value)
}

/** 从选中处开始朗读 */
function speakSelection() {
  const { chapter, para, prefix } = selection
  clearSelection()
  ttsStartAt(chapter, para, prefix)
}

function openDict() {
  dictWord.value = selection.text.trim().slice(0, 200)
  clearSelection()
  showDict.value = true
}

/** 添加替换规则后重新显示当前章节（服务器返回正文时应用替换规则） */
async function onReplaceSaved() {
  resetContent()
  await goChapter(curIndex.value, curPos.value)
}

// ---------------- AI 章节梗概、前情提要 ----------------

const auth = useAuthStore()
/** 管理员开启了才有；要在线才能生成 */
const aiEnabled = computed(() => !!auth.me?.aiEnabled && offline.online && !isComic.value)
const ai = reactive({ show: false, kind: 'summary' as AiKind, index: 0 })

function openAi(kind: AiKind) {
  ai.kind = kind
  ai.index = curIndex.value
  ai.show = true
  menuVisible.value = false
  recapDays.value = 0
}

/** 隔了这么多天再打开同一本书时，询问要不要看前情提要 */
const RECAP_AFTER_DAYS = 3
/** 距上次阅读的天数，大于 0 时显示询问 */
const recapDays = ref(0)
/** 打开书时在第几章：读到别的章节后不再询问 */
let recapChapter = -1
let recapTimer: ReturnType<typeof setTimeout> | undefined
const RECAP_ASKED_KEY = 'legado_recap_asked'

function offerRecap(lastRead: number, index: number) {
  const days = Math.floor((Date.now() - lastRead) / 86400_000)
  if (!aiEnabled.value || !lastRead || index <= 0 || days < RECAP_AFTER_DAYS) return
  // 只打开看看、没往下读时进度时间不变：同一次阅读之后只问一次
  try {
    const asked: Record<string, number> = JSON.parse(localStorage.getItem(RECAP_ASKED_KEY) || '{}') ?? {}
    if (asked[bookId.value] === lastRead) return
    asked[bookId.value] = lastRead
    const recent = Object.entries(asked).sort((x, y) => y[1] - x[1]).slice(0, 200)
    localStorage.setItem(RECAP_ASKED_KEY, JSON.stringify(Object.fromEntries(recent)))
  } catch {
    /* 不能使用本地存储时每次都问 */
  }
  recapChapter = index
  recapDays.value = days
  recapTimer = setTimeout(() => (recapDays.value = 0), 20_000)
}
onBeforeUnmount(() => clearTimeout(recapTimer))
watch(curIndex, (i) => {
  if (recapDays.value && i !== recapChapter) recapDays.value = 0
})

// ---------------- 手动标注（选中文字后“高亮”，与 App 的标注相同） ----------------

const marks = useBookHighlights(bookId)

/** 第 index 章当前显示的段落（滚动模式下可能同时显示几章） */
function segOf(index: number): Segment | undefined {
  if (isPaged.value) return pageSeg.value?.index === index ? pageSeg.value : undefined
  return segments.value.find((s) => s.index === index)
}

/** 选中文字在本章正文中的位置（见 utils/highlight 的 chapterLayout），选中的不是正文文字时返回 null */
function selectionRange(): { chapter: number; start: number; end: number; text: string } | null {
  const { chapter, para, prefix, endChapter, endPara, endPrefix } = selection
  if (chapter < 0 || para < 0) return null
  const seg = segOf(chapter)
  if (!seg) return null
  const { starts, text } = chapterLayout(seg.paras)
  const ps = starts[para]
  if (ps === undefined || ps < 0) return null
  const lenOf = (i: number) => ((seg.paras[i] as { text?: string }).text ?? '').length
  let start = ps + Math.min(prefix.length, lenOf(para))
  // 终点不在本章的段落里（如选到了下一章）时到本章末尾
  const pe = endChapter === chapter ? starts[endPara] : undefined
  let end = pe !== undefined && pe >= 0 ? pe + Math.min(endPrefix.length, lenOf(endPara)) : text.length
  while (start < end && /\s/.test(text[start])) start++
  while (end > start && /\s/.test(text[end - 1])) end--
  if (end <= start) return null
  return { chapter, start, end, text: text.slice(start, end) }
}

/** 标注的操作菜单 */
const markBar = reactive({ show: false, x: 0, y: 0, id: 0 })

function showMarkBar(id: number, x: number, rectTop: number, rectBottom: number) {
  markBar.id = id
  markBar.x = x
  markBar.y = rectBottom + 56 < window.innerHeight ? rectBottom + 8 : Math.max(8, rectTop - 48)
  markBar.show = true
}

/** 点击（或双击、长按）的是标注时打开它的菜单，返回是否打开了 */
function openMarkAt(e: MouseEvent): boolean {
  if (cfg.value.highlightTrigger === 'off') return false
  const el = (e.target as HTMLElement).closest('[data-mark]') as HTMLElement | null
  const id = Number(el?.dataset.mark)
  if (!el || !Number.isFinite(id) || !marks.find(id)) return false
  const r = el.getBoundingClientRect()
  showMarkBar(id, e.clientX, r.top, r.bottom)
  return true
}

function onMarkDblClick(e: MouseEvent) {
  if (cfg.value.highlightTrigger === 'dblclick' && openMarkAt(e)) {
    e.preventDefault()
    window.getSelection()?.removeAllRanges()
  }
}

function onMarkContextMenu(e: MouseEvent) {
  if (cfg.value.highlightTrigger === 'longpress' && openMarkAt(e)) e.preventDefault()
}

async function addHighlight() {
  const r = selectionRange()
  const { x, y } = selection
  if (!r) {
    clearSelection()
    message.warning(t('只能标注正文中的文字'))
    return
  }
  try {
    const saved = await marks.add({
      chapterIndex: r.chapter,
      chapterName: chapters.value[r.chapter]?.title ?? '',
      chapterPos: r.start,
      chapterPosEnd: r.end,
      bookText: r.text.slice(0, 2000),
      style: stringifyStyle(lastHighlightStyle()),
      note: '',
    })
    clearSelection()
    // 与 App 相同：添加后打开这条标注的菜单，可以马上换样式、写备注
    showMarkBar(saved.id, x, y - 40, y - 8)
  } catch (e: any) {
    message.error(e.message)
  }
}

const markStyle = ref<HighlightStyle | null>(null)
let markStyleOrig = ''
function openMarkStyle() {
  const h = marks.find(markBar.id)
  markBar.show = false
  if (!h) return
  markStyleOrig = h.style
  markStyle.value = parseStyle(h.style)
}
/** 调整样式时正文实时变化，关闭时保存 */
watch(markStyle, (st) => {
  if (st) marks.preview(markBar.id, stringifyStyle(st))
})
async function closeMarkStyle() {
  const st = markStyle.value
  markStyle.value = null
  if (!st) return
  const style = stringifyStyle(st)
  if (style === markStyleOrig) return
  try {
    await marks.update(markBar.id, { style })
    saveLastHighlightStyle(st)
  } catch (e: any) {
    marks.preview(markBar.id, markStyleOrig)
    message.error(e.message)
  }
}

const markNote = reactive({ show: false, id: 0, text: '' })
function openMarkNote(h?: BookHighlight) {
  const target = h ?? marks.find(markBar.id)
  markBar.show = false
  if (!target) return
  markNote.id = target.id
  markNote.text = target.note
  markNote.show = true
}
async function saveMarkNote() {
  try {
    await marks.update(markNote.id, { note: markNote.text })
    markNote.show = false
  } catch (e: any) {
    message.error(e.message)
  }
}

/** 用标注的文字和样式新建高亮规则 */
const ruleDraft = ref<HighlightRule | null>(null)
function markToRule() {
  const h = marks.find(markBar.id)
  markBar.show = false
  if (!h) return
  ruleDraft.value = { ...blankHighlightRule(), name: h.bookText.slice(0, 20), pattern: h.bookText, style: h.style || '{}' }
}

async function copyMark() {
  const h = marks.find(markBar.id)
  markBar.show = false
  if (!h) return
  if (await copyText(h.bookText)) message.success(t('已复制'))
  else message.error(t('当前浏览器不允许复制，请使用系统菜单中的“拷贝”'))
}

const dialog = useDialog()
/** 删除标注前确认（标注可能写了笔记，删了找不回来） */
function removeMark(h?: BookHighlight) {
  const id = h?.id ?? markBar.id
  const mark = h ?? marks.find(id)
  markBar.show = false
  const text = mark?.bookText ?? ''
  dialog.warning({
    title: t('删除标注'),
    content: text ? `「${text.length > 40 ? text.slice(0, 40) + '…' : text}」` : undefined,
    positiveText: t('删除'),
    negativeText: t('取消'),
    onPositiveClick: async () => {
      try {
        await marks.remove([id])
      } catch (e: any) {
        message.error(e.message)
      }
    },
  })
}

/** 从目录的标注列表跳到标注处 */
async function jumpHighlight(h: BookHighlight) {
  showToc.value = false
  const index = resolveChapter(h.chapterIndex, h.chapterName)
  await goChapter(index, 0)
  await nextTick()
  setTimeout(() => {
    const root = isPaged.value ? columns.value : segRefs.get(index)
    const els = root ? Array.from(root.querySelectorAll(`[data-mark="${h.id}"]`)) : []
    if (els.length) {
      const range = document.createRange()
      range.setStartBefore(els[0])
      range.setEndAfter(els[els.length - 1])
      revealRange(range)
    } else {
      revealText(index, h.bookText, 0)
    }
  }, 150)
}

/**
 * 书签记录的是章节序号，换源后章节顺序可能变了：序号对应的章节名不一致时，按章节名找（同名的取离原序号最近的），
 * 完全相同找不到时去掉“第 X 章”前缀再比较；都找不到就仍用原序号
 */
function resolveChapter(index: number, name: string): number {
  if (!name) return index
  const norm = (s: string) => s.replace(/\s+/g, "")
  const bare = (s: string) => norm(s).replace(/^第[0-9零〇一二两三四五六七八九十百千万]+[章节回卷集话篇]/, "")
  if (norm(chapters.value[index]?.title ?? "") === norm(name)) return index
  for (const key of [norm, bare]) {
    const target = key(name)
    if (!target) continue
    let best = -1
    chapters.value.forEach((c, i) => {
      if (key(c.title) === target && (best < 0 || Math.abs(i - index) < Math.abs(best - index))) best = i
    })
    if (best >= 0) return best
  }
  return index
}

/** 跳到第 index 章的 pos 处，并找到文字高亮（书签、书内搜索结果） */
async function jumpToText(index: number, pos: number, text: string) {
  await goChapter(index, pos)
  if (!text) return
  // 等排版（翻页模式的分页）完成后再查找文字
  await nextTick()
  setTimeout(() => revealText(index, text, pos), 150)
}

function jumpBookmark(b: Bookmark) {
  jumpToText(resolveChapter(b.chapterIndex, b.chapterName), b.chapterPos, b.bookText)
}

function jumpSearchHit(h: BookSearchHit, keyword: string) {
  jumpToText(h.chapterIndex, h.pos, keyword)
}

/** 把第 index 章中的文字移到可见位置，并短暂高亮（书签、书内搜索结果） */
function revealText(index: number, text: string, pos: number) {
  const root = isPaged.value ? columns.value : segRefs.get(index)
  if (!root) return
  const range = findTextRange(root, text, pos)
  if (range) revealRange(range)
}

/** 把一段文字移到可见位置（滚动或翻到所在的页），并短暂高亮 */
function revealRange(range: Range) {
  const root = isPaged.value ? columns.value : null
  const r = range.getBoundingClientRect()
  if (!isPaged.value) {
    const s = scroller.value
    if (s && (r.top < 60 || r.bottom > s.clientHeight - 60)) s.scrollTop += r.top - s.clientHeight / 3
  } else if (root) {
    const cr = root.getBoundingClientRect()
    let target = page.value
    if (isVertical.value) {
      const y = r.top - cr.top
      target = Math.max(0, pageStarts.value.findLastIndex((st) => st <= y + 1))
    } else {
      target = Math.floor((r.left - cr.left) / (pageMetrics.width + pageMetrics.gap))
    }
    target = Math.min(pageCount.value - 1, Math.max(0, target))
    if (target !== page.value) {
      page.value = target
      updatePagePos()
    }
  }
  flashRange(range)
}

// ---------------- 点击、滚轮、滑动、快捷键 ----------------

function onTap(e: MouseEvent) {
  // 可点击的图片（段评气泡等）自己处理点击；普通图片（如漫画）与点击文字一样翻页 / 呼出菜单
  if ((e.target as HTMLElement).closest('a,button,img.clickable,.sel-bar,.hl-bar,.auto-bar,.recap-bar')) return
  // 标注的操作菜单打开时，点击别处只关闭菜单
  if (markBar.show) {
    markBar.show = false
    return
  }
  // 选中文字后的点击只用来取消选择，不翻页；拖动选择文字结束时也会触发点击
  if (selection.show) {
    if (!textSel.hasSelectedText()) textSel.hide()
    return
  }
  if (textSel.hasSelectedText()) return
  if (pageSwipe.wasRecentlySwiped()) return // 滑动翻页后浏览器可能还会触发一次点击
  if ((cfg.value.highlightTrigger ?? 'click') === 'click' && openMarkAt(e)) return
  const w = window.innerWidth
  const hgt = window.innerHeight
  const x = e.clientX
  const y = e.clientY
  if (menuVisible.value) {
    menuVisible.value = false
    return
  }
  // 上下翻页、上下滚动：正中间呼出菜单，其余位置（包括正文框外的空白）按上下半屏区分，上半屏上一页、下半屏下一页
  if (isVertical.value || !isPaged.value) {
    if (x > w * 0.3 && x < w * 0.7 && y > hgt * 0.3 && y < hgt * 0.7) {
      rememberScrollTop()
      menuVisible.value = true
      return
    }
    const forward = y >= hgt * 0.5 || cfg.value.tapNextOnLeft
    if (isPaged.value) forward ? nextPage() : prevPage()
    else scrollBy(forward ? 1 : -1)
    return
  }
  // 左右翻页：中间一列呼出菜单，左侧上一页、右侧下一页
  if (x > w * 0.3 && x < w * 0.7) {
    menuVisible.value = true
    return
  }
  if (x >= w * 0.7 || cfg.value.tapNextOnLeft) nextPage()
  else prevPage()
}

// 分页模式：滚轮、跟手滑动翻页
let lastWheel = 0
function onWheel(e: WheelEvent) {
  if (!isPaged.value || Math.abs(e.deltaY) < 10 || Date.now() - lastWheel < 350) return
  lastWheel = Date.now()
  e.deltaY > 0 ? nextPage() : prevPage()
}

const pageSwipe = usePageSwipe({
  readerEl,
  pager,
  isPaged,
  isVertical,
  pageAnim,
  pageLoading,
  chapters,
  curIndex,
  page,
  pageCount,
  pageMetrics,
  menuVisible,
  hasBlockingState: () => textSel.hasSelectedText() || selection.show || markBar.show,
  hasSelectedText: () => textSel.hasSelectedText(),
  setDragOffset,
  settleSlide,
  turnPageInstant,
  openPage,
  pageTransformFor,
  clipHeightFor,
  snapshotFull,
  createChapterHint,
  createCurlSession,
  registerPageAnim,
  finishPageAnims,
})

function onKey(e: KeyboardEvent) {
  const target = e.target as HTMLElement | null
  if (target?.tagName === "INPUT" || target?.tagName === "TEXTAREA" || target?.isContentEditable) return
  // 弹窗打开时不翻页
  if (ai.show || showKeys.value || showDict.value || showReplace.value || bookmarkDraft.value || markStyle.value || markNote.show || ruleDraft.value) return
  if (markBar.show && e.key === "Escape") {
    markBar.show = false
    return
  }
  if (e.key === "Escape") {
    menuVisible.value = false
    return
  }
  const key = eventToKey(e)
  if (!key) return
  const action = findAction(cfg.value.keys, key)
  if (!action) return
  // 上下滚动模式：↑↓ 保持浏览器原本的逐行滚动
  if (!isPaged.value && (key === "ArrowUp" || key === "ArrowDown") && (action === "nextPage" || action === "prevPage")) return
  e.preventDefault()
  switch (action) {
    case "nextPage":
      isPaged.value ? nextPage() : scrollBy(1)
      break
    case "prevPage":
      isPaged.value ? prevPage() : scrollBy(-1)
      break
    case "nextChapter":
      nextChapter()
      break
    case "prevChapter":
      prevChapter()
      break
    case "toc":
      showToc.value = !showToc.value
      break
    case "fullscreen":
      toggleFullscreen()
      break
  }
}

// ---------------- 排版变化与初始化 ----------------

function onBeforeUnload() {
  saveProgress(true)
}

// 用户上传的字体：加载完成后重新排版（加载前先用系统字体显示）
const fontVersion = ref(0)
watch(
  () => customFontId(cfg.value.fontFamily),
  async (id) => {
    if (id && (await loadCustomFont(id))) fontVersion.value++
  },
  { immediate: true },
)

// 修改排版后重新计算
watch(
  () => [cfg.value.fontSize, cfg.value.lineHeight, cfg.value.paragraphSpacing, cfg.value.letterSpacing,
    cfg.value.fontFamily, cfg.value.width, cfg.value.indent, cfg.value.fontWeight, fontVersion.value,
    cfg.value.titleAlign, cfg.value.titleSize, cfg.value.titleTop, cfg.value.titleBottom, hl.value, marks.version.value],
  async () => {
    if (isPaged.value) {
      await nextTick()
      await remeasure()
    }
  },
)

watch(mode, () => {
  if (!loadingInit.value && chapters.value.length) goChapter(curIndex.value, curPos.value)
})

onMounted(async () => {
  window.addEventListener('keydown', onKey)
  window.addEventListener('resize', onResize)
  window.addEventListener('beforeunload', onBeforeUnload)
  // 阅读设置从服务器加载完再检测深浅色模式的变化
  readerStore.loadRemote().then(() => themeFollow.start())
  try {
    let b: Book
    let c: Chapter[]
    let start: { index: number; pos: number }
    try {
      ;[b, c] = await Promise.all([shelfApi.get(bookId.value), shelfApi.chapters(bookId.value)])
      await offline.refreshBook(b, c)
      // 本地有更新的进度（离线时读的）就用本地的，并同步到服务器
      start = await offline.resolveProgress(b)
      if (start.index !== b.durChapterIndex || start.pos !== b.durChapterPos) offline.syncProgress()
    } catch (e) {
      offline.markError(e)
      const local = isNetworkError(e) ? await offline.loadOfflineBook(bookId.value) : null
      if (!local) throw isNetworkError(e) ? new Error(deviceOffline() ? t('当前离线，这本书还没有离线下载') : t('连不上服务器，这本书也还没有离线下载')) : e
      ;({ book: b, chapters: c } = local)
      start = { index: b.durChapterIndex, pos: b.durChapterPos }
      message.info(deviceOffline() ? t('当前离线，正在阅读已下载的章节') : t('连不上服务器，正在阅读已下载的章节'))
    }
    if (b.isAudio || b.isVideo) {
      // 音频用播放器、视频（短剧）用竖屏播放页打开
      router.replace({ name: b.isVideo ? "watch" : "listen", params: { id: b.id }, query: route.query })
      return
    }
    book.value = b
    chapters.value = c
    document.title = t('{0} - 阅读', [b.name])
    if (!c.length) {
      message.warning(t('目录为空，请尝试更新目录或换源'))
      loadingInit.value = false
      return
    }
    const qIndex = route.query.index !== undefined ? Number(route.query.index) : null
    const index = Math.min(c.length - 1, Math.max(0, qIndex ?? start.index))
    const pos = qIndex !== null && qIndex !== start.index ? 0 : start.pos
    // 打开在服务器上的进度：位置没变不用存回去
    if (index === b.durChapterIndex && pos === b.durChapterPos) savedKey = progressKey(index, pos)
    loadingInit.value = false
    await nextTick()
    await goChapter(index, pos)
    // 从书签、目录等指定章节打开的不询问
    if (qIndex === null && index === b.durChapterIndex) offerRecap(b.durChapterTime, index)
  } catch (e: any) {
    loadingInit.value = false
    message.error(e.message)
  }
})

onBeforeUnmount(() => {
  saveProgress()
  window.removeEventListener('keydown', onKey)
  window.removeEventListener('resize', onResize)
  window.removeEventListener('beforeunload', onBeforeUnload)
})

// ---------------- 正文图片 ----------------

// 正文图片点击：段评气泡、本章说卡片等（执行图片参数中的书源脚本，评论页以底部弹窗显示）
const effects = useScriptEffects()
const clickingImg = ref(false)
/**
 * 图片点击：书源可点击的图片执行书源脚本；文字书中的插图打开图片查看；
 * 漫画、行内小图（表情等）交给翻页 / 菜单
 */
const viewerSrc = ref('')
const showViewer = ref(false)
function onImgTap(e: MouseEvent, index: number, img: ContentImage) {
  if (img.clickable) {
    e.stopPropagation()
    onImgClick(index, img)
    return
  }
  if (isComic.value || img.style === 'text' || selection.show) return
  e.stopPropagation()
  openViewer(imgSrc(img.display))
}

/** 放大查看图片（正文插图、评论和作家说里的图片） */
function openViewer(url: string) {
  viewerSrc.value = url
  showViewer.value = true
}

async function onImgClick(index: number, img: ContentImage) {
  if (!img.clickable || clickingImg.value) return
  clickingImg.value = true
  try {
    const r = await shelfApi.clickImage(bookId.value, index, img.src)
    await effects.apply(r, { bookId: bookId.value, sourceId: book.value?.sourceId })
    // 脚本错误会附带大段源码上下文，只显示第一行
    if (!r.ok && r.message) message.error(String(r.message).split(/\n| Source context/)[0])
  } catch (e: any) {
    message.error(isNetworkError(e) ? (deviceOffline() ? t('当前离线，无法打开评论') : t('连不上服务器，无法打开评论')) : e.message)
  } finally {
    clickingImg.value = false
  }
}

function imgSrc(src: string) {
  return proxyImage(src, { bookId: bookId.value, sourceId: book.value?.sourceId })
}

// ---------------- 自动阅读 ----------------

/** 用户点了暂停（与菜单、弹窗打开时的自动暂停分开） */
const autoPaused = ref(false)
const autoRead = useAutoRead({
  isPaged: () => isPaged.value,
  scroller: () => scroller.value,
  speed: () => cfg.value.autoScrollSpeed ?? 40,
  seconds: () => cfg.value.autoPageSeconds ?? 15,
  nextPage: () => nextPage(),
  atEnd: () => {
    if (isPaged.value) return curIndex.value >= chapters.value.length - 1 && page.value >= pageCount.value - 1
    const s = scroller.value
    const last = segments.value[segments.value.length - 1]
    return !!s && !!last && last.index >= chapters.value.length - 1 && !last.loading && s.scrollTop + s.clientHeight >= s.scrollHeight - 2
  },
  blocked: () =>
    autoPaused.value || ai.show || menuVisible.value || showToc.value || showSettings.value || showChange.value || showKeys.value ||
    !!bookmarkDraft.value || showReplace.value || showDict.value || selection.show || markBar.show || !!markStyle.value || markNote.show || tts.active || loadingInit.value || pageLoading.value ||
    document.visibilityState !== "visible",
  onEnd: () => message.info(t('已经读到最后了，自动阅读已停止')),
})
function startAutoRead() {
  autoPaused.value = false
  showSettings.value = false
  menuVisible.value = false
  autoRead.start()
}
function stopAutoRead() {
  autoRead.stop()
  autoPaused.value = false
}
/** 调整速度：滚动模式改每秒滚动的像素，翻页模式改每页停留的秒数 */
function autoFaster(faster: boolean) {
  if (isPaged.value) {
    const v = (cfg.value.autoPageSeconds ?? 15) + (faster ? -1 : 1)
    cfg.value.autoPageSeconds = Math.min(60, Math.max(3, v))
  } else {
    const v = (cfg.value.autoScrollSpeed ?? 40) + (faster ? 5 : -5)
    cfg.value.autoScrollSpeed = Math.min(200, Math.max(10, v))
  }
}
const autoLabel = computed(() => (isPaged.value ? t('{0} 秒/页', [cfg.value.autoPageSeconds ?? 15]) : t('{0} 像素/秒', [cfg.value.autoScrollSpeed ?? 40])))
/** 翻页模式：本页停留时间的进度（0-100） */
const autoProgress = computed(() =>
  isPaged.value ? Math.min(100, (autoRead.elapsed.value / ((cfg.value.autoPageSeconds ?? 15) * 1000)) * 100) : null,
)
// 手动翻页后重新计时；开始朗读时停止自动阅读
watch([page, curIndex], () => autoRead.resetTimer())
watch(() => tts.active, (a) => a && stopAutoRead())

// ---------------- 阅读统计 ----------------

const stats = useReadingStats({
  bookId: () => bookId.value,
  passiveReading: () => tts.active || (autoRead.running.value && !autoPaused.value),
})
/** 章节字数（不含标签和空白） */
function chapterChars(index: number): number {
  const c = contentCache.get(index)
  return c ? c.content.replace(/<[^>]*>/g, "").replace(/\s+/g, "").length : 0
}
// 读到下一章时，上一章的字数计入阅读字数
watch(curIndex, (n, o) => {
  if (loadingInit.value || o == null || n !== o + 1) return
  // 跟着其他端（IDE 插件、其他设备）翻过来的章节不算在这里读的：那一端会自己统计，否则字数会算两遍
  if (n === followedChapter) {
    followedChapter = -1
    return
  }
  stats.addChars(chapterChars(o))
})

/** 已经自动换过源（每次打开只尝试一次，失败后用正文里的“换源”按钮手动换） */
let autoChanged = false

/**
 * 书正在使用的书源被删除后，正文加载失败时自动换源：搜索同名（同作者）的书，
 * 第一个结果出来后再等 2 秒收集更多来源，按响应时间依次尝试
 */
async function autoChangeSource() {
  const b = book.value
  if (!b || autoChanged || b.sourceId != null || b.origin === 'loc_book') return
  autoChanged = true
  const tip = message.loading(t('书源已被删除，正在自动换源…'), { duration: 0 })
  const found: SearchBook[] = []
  const ctrl = new AbortController()
  let timer: ReturnType<typeof setTimeout> | null = null
  try {
    await searchApi.search(
      { key: b.name },
      (e) => {
        if (e.type !== 'books') return
        found.push(...e.books.filter((r) => r.name === b.name && (!b.author || r.author === b.author)))
        if (found.length && !timer) timer = setTimeout(() => ctrl.abort(), 2000)
      },
      ctrl.signal,
    )
  } catch {
    /* 收集够了主动中止，或搜索失败 */
  } finally {
    if (timer) clearTimeout(timer)
  }
  try {
    for (const r of found.sort((x, y) => x.respondTime - y.respondTime).slice(0, 3)) {
      try {
        const nb = await shelfApi.changeSource(b.id, toOpenRequest(r))
        message.success(t('已切换到「{0}」', [r.originName]))
        onChanged(nb)
        return
      } catch {
        /* 这个来源打不开，试下一个 */
      }
    }
    message.warning(t('没有找到可用的其他来源，请手动换源'))
  } finally {
    tip.destroy()
  }
}

function onChanged(nb: Book) {
  book.value = nb
  resetContent()
  resetReviews()
  shelfApi.chapters(nb.id).then(async (c) => {
    chapters.value = c
    // 换源后先清掉旧的离线正文，再加载章节
    await offline.refreshBook(nb, c)
    goChapter(Math.min(nb.durChapterIndex, c.length - 1), 0)
  })
}
</script>

<template>
  <!-- 翻页模式下正文框之外的空白区域（宽屏时左右两侧）：点击、滚轮、滑动与正文框内相同 -->
  <div
    ref="readerEl"
    class="reader"
    :style="cssVars"
    :class="[`mode-${mode}`, { comic: isComic, zoomed: pageSwipe.zoomed.value }]"
    @click.self="isPaged && onTap($event)"
    @wheel.self.passive="onWheel"
  >
    <n-config-provider abstract :theme="readerUiTheme" :theme-overrides="readerUiOverrides">
      <div v-if="loadingInit" class="center"><n-spin /></div>

      <!-- 滚动模式 -->
      <div v-if="mode === 'scroll' && !loadingInit" ref="scroller" class="scroller" @scroll.passive="onScroll" @touchstart.passive="onScrollerTouchStart" @touchend.passive="onScrollerTouchEnd" @touchcancel.passive="onScrollerTouchEnd" @click="onTap" @dblclick="onMarkDblClick" @contextmenu="onMarkContextMenu">
        <div class="paper">
          <article v-for="seg in segments" :key="seg.index" :ref="(el) => setSegRef(seg.index, el)" class="chapter">
            <chapter-body
              :seg="seg"
              :review-count="reviewCount"
              :fmt-review="fmtReview"
              :img-src="imgSrc"
              :book-id="bookId"
              :author="book?.author"
              :pdf-book-id="isPdf ? bookId : undefined"
              :hl="hl"
              :marks="marks.marksFor(seg.index, seg.paras)"
              scroll-mode
              @review="(pn: number, text?: string) => openReview(seg.index, pn, text)"
              @img-tap="(e: MouseEvent, img: ContentImage) => onImgTap(e, seg.index, img)"
              @view-image="openViewer"
              @reload="reloadChapter"
              @change-source="showChange = true"
            />
          </article>
          <div class="chapter-end muted-r">
            <n-spin v-if="loadingMore && !segments[segments.length - 1]?.loading" size="small" />
            <span v-else-if="segments.length && segments[segments.length - 1].index >= chapters.length - 1">{{ t('— 全书完 —') }}</span>
          </div>
        </div>
      </div>

      <!-- 翻页模式 -->
      <div
        v-if="isPaged && !loadingInit"
        ref="pager"
        class="pager"
        :class="{ vertical: isVertical, double: isDouble, selecting: selection.show }"
        @click="onTap"
        @dblclick="onMarkDblClick"
        @contextmenu="onMarkContextMenu"
        @wheel.passive="onWheel"
      >
        <div v-if="pageLoading" class="center"><n-spin /></div>
        <div v-show="!pageLoading" ref="pageClip" class="page-clip" :style="clipStyle">
          <div ref="columns" class="columns" :style="columnStyle">
            <chapter-body
              v-if="pageSeg"
              :seg="pageSeg"
              :review-count="reviewCount"
              :fmt-review="fmtReview"
              :img-src="imgSrc"
              :book-id="bookId"
              :author="book?.author"
              :pdf-book-id="isPdf ? bookId : undefined"
              :hl="hl"
              :marks="marks.marksFor(pageSeg.index, pageSeg.paras)"
              @review="(pn: number, text?: string) => openReview(pageSeg!.index, pn, text)"
              @img-tap="(e: MouseEvent, img: ContentImage) => onImgTap(e, pageSeg!.index, img)"
              @view-image="openViewer"
              @img-load="measurePages"
              @reload="reloadChapter"
            />
          </div>
        </div>
        <div class="page-foot muted-r">
          <span class="ellipsis">{{ curTitle }}</span>
          <span>{{ page + 1 }} / {{ pageCount }}</span>
        </div>
      </div>

      <reader-menu
        :visible="menuVisible"
        :book="book"
        :chapters="chapters"
        :cur-index="curIndex"
        :cur-title="curTitle"
        :progress-percent="progressPercent"
        :chapter-pos="curPos"
        :paged="isPaged"
        :page="page"
        :page-count="pageCount"
        :reloading="reloading"
        :is-comic="isComic"
        :ai-enabled="aiEnabled"
        :is-fullscreen="isFullscreen"
        :is-night="readerDark"
        :theme-bg="theme.bg"
        @back="goBack(router, { name: 'shelf' })"
        @reload="reloadChapter"
        @change-source="showChange = true"
        @info="router.push({ name: 'book', params: { id: bookId } })"
        @prev-chapter="prevChapter"
        @next-chapter="nextChapter"
        @seek="seekInChapter"
        @toc="showToc = true"
        @settings="showSettings = true"
        @read-aloud="tts.active ? (menuVisible = false) : ttsStart()"
        @ai="openAi"
        @fullscreen="toggleFullscreen"
        @night="toggleNight"
      />
    </n-config-provider>

    <reader-toc-drawer
      ref="tocDrawer"
      v-model:show="showToc"
      :book-id="bookId"
      :is-local="!!book?.isLocal"
      :chapters="chapters"
      :cur-index="curIndex"
      @go="goChapter"
      :highlights="marks.list.value"
      @jump-bookmark="jumpBookmark"
      @jump-highlight="jumpHighlight"
      @note-highlight="openMarkNote"
      @remove-highlight="removeMark"
      @jump-search="jumpSearchHit"
    />

    <reader-settings-drawer
      v-model:show="showSettings"
      :is-comic="isComic"
      :is-paged="isPaged"
      :page-anim="pageAnim"
      :auto-running="autoRead.running.value"
      :auto-label="autoLabel"
      :processing="processing"
      :chinese="chineseType"
      @process="setProcessing"
      @chinese="setChinese"
      @start-auto="startAutoRead"
      @stop-auto="stopAutoRead"
      @keys="showKeys = true"
      @new-theme="newTheme"
      @edit-theme="editTheme"
    />

    <!-- 侧边翻章按钮（桌面端） -->
    <div v-if="mode === 'scroll'" class="side-nav">
      <button :title="t('上一章 [')" @click="prevChapter"><n-icon :component="ChevronBackOutline" /></button>
      <button :title="t('下一章 ]')" @click="nextChapter"><n-icon :component="ChevronForwardOutline" /></button>
    </div>

    <change-source-modal v-model:show="showChange" :book="book" @changed="onChanged" />
    <image-viewer v-model:show="showViewer" :src="viewerSrc" />
    <n-config-provider abstract :theme="readerUiTheme" :theme-overrides="readerUiOverrides">
      <read-aloud-panel
        v-if="tts.active"
        :state="tts.state"
        :engine="cfg.ttsEngine || 'browser'"
        :rate="cfg.ttsRate || 1"
        :voice="cfg.ttsVoice || ''"
        :engines="ttsEngines"
        :voices="ttsVoices"
        :browser-supported="browserTts"
        :text="tts.text"
        :error="tts.error"
        :bg="theme.panel"
        :fg="theme.text"
        :title="ttsEngineName"
        @toggle="ttsToggle"
        @stop="ttsStop"
        @prev="ttsSkip(-1)"
        @next="ttsSkip(1)"
        @update:engine="(v: string) => (readerStore.config.ttsEngine = v)"
        @update:rate="(v: number) => (readerStore.config.ttsRate = v)"
        @update:voice="(v: string) => (readerStore.config.ttsVoice = v)"
        @manage-engines="showTtsEngines = true"
      />
    </n-config-provider>
    <!-- 朗读引擎管理（与 App 一样从朗读设置进入），关闭后刷新引擎列表 -->
    <n-modal
      v-model:show="showTtsEngines"
      preset="card"
      :title="t('朗读引擎')"
      style="width: 640px; max-width: 94vw"
      :auto-focus="false"
      @after-leave="reloadEngines"
    >
      <tts-engine-manager />
    </n-modal>

    <n-config-provider abstract :theme="readerUiTheme" :theme-overrides="readerUiOverrides">
      <review-drawer
        @view-image="openViewer"
        v-model:show="reviewOpen"
        :book-id="bookId"
        :chapter-index="reviewTarget.chapterIndex"
        :para="reviewTarget.para"
        :para-data="reviewTarget.paraData"
        :total="reviewTarget.total"
        :excerpt="reviewTarget.excerpt"
        :theme="theme"
      />
    </n-config-provider>
    <n-config-provider abstract :theme="readerUiTheme" :theme-overrides="readerUiOverrides">
      <ai-summary-panel
        v-model:show="ai.show"
        :book-id="bookId"
        :kind="ai.kind"
        :chapter-index="ai.index"
        :chapter-title="chapters[ai.index]?.title ?? ''"
        :theme="theme"
      />
    </n-config-provider>
    <recap-bar v-if="recapDays && !menuVisible && themeFollow.prompt.value === null" :days="recapDays" @open="openAi('recap')" @close="recapDays = 0" />
    <key-bindings-modal v-model:show="showKeys" v-model:value="cfg.keys" />

    <auto-read-bar
      v-if="autoRead.running.value && !menuVisible"
      :paused="autoPaused"
      :label="autoLabel"
      :progress="autoProgress"
      @toggle-pause="autoPaused = !autoPaused"
      @slower="autoFaster(false)"
      @faster="autoFaster(true)"
      @stop="stopAutoRead"
    />

    <selection-bar
      v-if="selection.show"
      :x="selection.x"
      :y="selection.y"
      @press="textSel.markBarPressed()"
      @copy="copySelection"
      @bookmark="addBookmark"
      @highlight="addHighlight"
      @replace="openReplace"
      @dict="openDict"
      @speak="speakSelection"
    />
    <theme-follow-bar
      v-if="themeFollow.prompt.value !== null"
      :dark="themeFollow.prompt.value"
      @switch="themeFollow.switchNow"
      @always="themeFollow.always"
      @never="themeFollow.never"
      @close="themeFollow.dismiss"
    />
    <highlight-action-bar
      v-if="markBar.show"
      :x="markBar.x"
      :y="markBar.y"
      @style="openMarkStyle"
      @note="openMarkNote()"
      @rule="markToRule"
      @copy="copyMark"
      @remove="removeMark()"
    />
    <n-modal :show="!!markStyle" preset="card" :title="t('标注样式')" style="width: 480px; max-width: 94vw" @update:show="(v: boolean) => !v && closeMarkStyle()">
      <highlight-style-editor v-if="markStyle" v-model="markStyle" />
      <template #footer>
        <n-space justify="end"><n-button type="primary" @click="closeMarkStyle">{{ t('完成') }}</n-button></n-space>
      </template>
    </n-modal>
    <n-modal v-model:show="markNote.show" preset="card" :title="t('标注备注')" style="width: 420px; max-width: 94vw">
      <n-input v-model:value="markNote.text" type="textarea" :autosize="{ minRows: 3, maxRows: 8 }" :placeholder="t('写点什么…')" />
      <template #footer>
        <n-space justify="end">
          <n-button @click="markNote.show = false">{{ t('取消') }}</n-button>
          <n-button type="primary" @click="saveMarkNote">{{ t('保存') }}</n-button>
        </n-space>
      </template>
    </n-modal>
    <highlight-rule-edit-modal v-model:rule="ruleDraft" is-new />
    <add-bookmark-modal v-model:draft="bookmarkDraft" :book-id="bookId" @saved="tocDrawer?.reloadBookmarks()" />
    <custom-theme-modal v-model:show="showThemeEditor" :theme="editingTheme" @saved="onThemeSaved" @deleted="onThemeDeleted" />
    <dict-modal v-model:show="showDict" :word="dictWord" />
    <quick-replace-modal
      v-model:show="showReplace"
      :text="replaceText"
      :book-name="book?.name ?? ''"
      :origin="book?.origin ?? ''"
      :origin-name="book?.originName ?? ''"
      @saved="onReplaceSaved"
    />
  </div>
</template>

<style>
/* 跳转到书签、搜索结果时短暂高亮文字（CSS Custom Highlight API，不改动正文 DOM） */
::highlight(text-flash) {
  background-color: rgba(255, 190, 0, 0.45);
}
</style>

<style scoped>
.reader {
  position: fixed;
  inset: 0;
  /* 纸张外的底色；正文在居中的“纸张”盒子里 */
  background: var(--r-desk);
  color: var(--r-text);
  transition: background 0.2s, color 0.2s;
}

.reader.mode-page {
  touch-action: pan-y pinch-zoom;
}

.reader.mode-vpage {
  touch-action: pan-x pinch-zoom;
}

.center {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
}

.scroller {
  height: 100%;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
}

/* 纸张：正文宽 var(--r-width)，左右留白 65px */
.paper {
  max-width: calc(var(--r-width) + 130px);
  min-height: 100%;
  margin: 0 auto;
  padding: 0 65px;
  background: var(--r-bg);
  box-shadow: 0 0 24px rgba(0, 0, 0, 0.08);
  transition: background 0.2s;
}

.chapter {
  padding: 32px 0 48px;
  font-family: var(--r-font);
  font-size: var(--r-font-size);
  line-height: var(--r-line-height);
  letter-spacing: var(--r-letter);
  font-weight: var(--r-weight);
}

/* 漫画：图片铺满纸张宽度，上下无间隔，章节名只占一行 */
.reader.comic .paper {
  padding: 0;
  max-width: min(100%, 860px);
}

.reader.comic .chapter {
  padding: 0 0 6px;
}

.reader.comic :deep(.chapter-title) {
  font-size: 13px;
  font-weight: 500;
  opacity: 0.6;
  margin: 0;
  padding: 10px 14px;
}

.reader.comic :deep(.para-img) {
  display: block;
  width: 100%;
  max-width: 100%;
  max-height: none;
  margin: 0;
  border-radius: 0;
  min-height: 120px;
}

.reader.comic :deep(.para) {
  padding: 0 14px;
  font-size: 14px;
}

.chapter-end {
  text-align: center;
  padding: 24px 0 120px;
  font-size: 13px;
}

.muted-r {
  opacity: 0.6;
}

/* 翻页 */
.pager {
  position: absolute;
  inset: 0;
  max-width: calc(var(--r-width) + 130px);
  margin: 0 auto;
  padding: 36px 65px 40px;
  overflow: hidden;
  background: var(--r-bg);
  box-shadow: 0 0 24px rgba(0, 0, 0, 0.08);
  transition: background 0.2s;
  /* 左右翻页时交由 JS 处理水平跟手滑动，防止移动端浏览器手势吞掉 touchmove */
  touch-action: pan-y pinch-zoom;
}

.pager.vertical {
  touch-action: pan-x pinch-zoom;
}

.pager.selecting,
.reader.zoomed,
.reader.zoomed .pager {
  touch-action: auto;
}

/* 双页：两页正文 + 中间的间距（与左右内边距之和相同）+ 左右内边距 */
.pager.double {
  max-width: calc(var(--r-width) * 2 + 260px);
}

/* 双页中间的分隔线（正好在两栏间距的中间） */
.pager.double::after {
  content: "";
  position: absolute;
  top: 36px;
  bottom: 40px;
  left: 50%;
  width: 1px;
  background: currentColor;
  opacity: 0.08;
  pointer-events: none;
}

.columns {
  height: 100%;
  font-family: var(--r-font);
  font-size: var(--r-font-size);
  line-height: var(--r-line-height);
  letter-spacing: var(--r-letter);
  font-weight: var(--r-weight);
  column-fill: auto;
  transition: transform 0.25s ease;
}

.page-clip {
  height: 100%;
  overflow: hidden;
}

/* 跨章翻页时的旧页面快照 */
.page-ghost {
  pointer-events: none;
  z-index: 2;
}

/* 覆盖、仿真、淡入淡出：整页（含页边距）的快照，不透明，遮住下面的页面 */
.page-sheet {
  position: absolute;
  inset: 0;
  z-index: 2;
  background: var(--r-bg);
  pointer-events: none;
}

.page-sheet.under {
  z-index: 1;
}

.page-sheet.top {
  z-index: 3;
}

/* 覆盖：在上层移动的页面边缘带阴影 */
.page-sheet.shadow {
  box-shadow: 0 0 22px rgba(0, 0, 0, 0.22);
}

/* 仿真：翻起来的纸张背面，阴影跟随折起部分的形状 */
.page-flap-wrap {
  position: absolute;
  inset: 0;
  z-index: 4;
  pointer-events: none;
  filter: drop-shadow(0 0 10px rgba(0, 0, 0, 0.28));
}

.page-flap {
  position: absolute;
  left: 0;
  top: 0;
  transform-origin: 0 0;
  background-color: var(--r-bg);
}

/* 跨章跟手滑动时的相邻章节提示页 */
.page-chapter-hint {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 40px 28px;
  text-align: center;
  pointer-events: none;
  color: var(--r-text);
}

.page-chapter-hint.transparent {
  z-index: 2;
  background: transparent;
}

.page-chapter-hint .hint-label {
  font-size: 13px;
  opacity: 0.55;
  letter-spacing: 0.06em;
}

.page-chapter-hint .hint-title {
  font-size: 16px;
  font-weight: 500;
  opacity: 0.78;
  max-width: 82%;
  line-height: 1.5;
}

/* 上下翻页：单列排版，按页整体上移 */
.pager.vertical .columns {
  height: auto;
  column-fill: initial;
  /* 不让标题的上边距穿出容器：否则内容整体下移，按行计算的分页会切掉每页最后一行 */
  display: flow-root;
}

.columns :deep(.para-img) {
  max-height: 80vh;
  break-inside: avoid;
}

/* 图片不超过一页的高度，避免被截断 */
.pager.vertical .columns :deep(.para-img) {
  max-height: min(80vh, calc(var(--page-h, 80vh) - 1.5em));
  object-fit: contain;
}

.page-foot {
  position: absolute;
  left: 65px;
  right: 65px;
  bottom: 12px;
  display: flex;
  justify-content: space-between;
  gap: 16px;
  font-size: 12px;
}

.side-nav {
  position: fixed;
  right: 18px;
  bottom: 24px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  z-index: 5;
}

.side-nav button {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  border: 1px solid rgba(128, 128, 128, 0.25);
  background: var(--r-panel);
  color: var(--r-text);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  opacity: 0.55;
  transition: opacity 0.15s;
}

.side-nav button:hover {
  opacity: 1;
}

/* 窄屏不显示纸张效果，正文铺满 */
@media (max-width: 799px) {
  /* 窄屏没有纸张外的区域：底色也用正文背景色（iOS 主屏幕应用的状态栏取这个固定元素的颜色） */
  .reader {
    background: var(--r-bg);
  }

  .paper {
    max-width: none;
    padding: 0 20px;
    box-shadow: none;
  }

  .pager {
    max-width: none;
    padding: 32px 20px 40px;
    box-shadow: none;
  }

  .page-foot {
    left: 20px;
    right: 20px;
  }
}

@media (max-width: 767px) {
  .paper {
    padding: 0 16px;
  }

  .chapter {
    padding-top: 20px;
  }

  .side-nav {
    display: none;
  }

  .pager {
    padding: 28px 18px 36px;
  }

  .page-foot {
    left: 18px;
    right: 18px;
  }
}
</style>
