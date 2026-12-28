/**
 * 能用缓存打开（包括离线时）的页面。router.ts 用它定义路由，vite.config.ts 用它生成 Service Worker 的白名单。
 * vite.config.ts 在 Node 里运行，所以这个文件不能引用依赖浏览器的模块
 */
export const PAGES = {
  shelf: '/',
  login: '/login',
  search: '/search',
  explore: '/explore',
  book: '/book/:id',
  sources: '/sources',
  sourceEdit: '/sources/edit/:id?',
  rules: '/rules',
  replace: '/replace',
  zlibrary: '/zlibrary',
  settings: '/settings',
  admin: '/admin',
  read: '/read/:id',
  listen: '/listen/:id',
  watch: '/watch/:id',
} as const
