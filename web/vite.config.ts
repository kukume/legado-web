import { defineConfig, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'
import { VitePWA } from 'vite-plugin-pwa'
import { fileURLToPath, URL } from 'node:url'
import { cpSync, createReadStream, existsSync, statSync } from 'node:fs'
import { join, normalize, resolve } from 'node:path'
import { createRouterMatcher } from 'vue-router'
import { PAGES } from './src/pages.ts'
import { splashEntries } from './scripts/apple-splash.mjs'

/**
 * PDF 阅读用到的 pdf.js 资源（中文 PDF 的字符映射表、标准字体、图像解码 wasm）：
 * 开发时直接从 node_modules 提供，构建时复制到 dist/pdfjs/。
 */
function pdfjsAssets(): Plugin {
  const src = fileURLToPath(new URL('./node_modules/pdfjs-dist', import.meta.url))
  const dirs = ['cmaps', 'standard_fonts', 'wasm', 'iccs']
  let outDir = 'dist'
  return {
    name: 'pdfjs-assets',
    configResolved(c) {
      outDir = resolve(c.root, c.build.outDir)
    },
    configureServer(server) {
      server.middlewares.use('/pdfjs/', (req, res, next) => {
        const rel = normalize(decodeURIComponent((req.url ?? '').split('?')[0])).replace(/^[\\/]+/, '')
        const file = join(src, rel)
        if (!dirs.includes(rel.split(/[\\/]/)[0]) || !file.startsWith(src) || !existsSync(file) || !statSync(file).isFile()) return next()
        if (file.endsWith('.wasm')) res.setHeader('Content-Type', 'application/wasm')
        createReadStream(file).pipe(res)
      })
    },
    closeBundle() {
      for (const d of dirs) cpSync(join(src, d), join(outDir, 'pdfjs', d), { recursive: true })
    },
  }
}

/** iOS 主屏幕网页应用的启动图链接（图片由 npm run splash 生成到 public/splash/） */
function appleSplashLinks(): Plugin {
  return {
    name: 'apple-splash-links',
    transformIndexHtml() {
      return splashEntries().map((e) => ({
        tag: 'link',
        attrs: { rel: 'apple-touch-startup-image', media: e.media, href: `/${e.file}` },
        injectTo: 'head' as const,
      }))
    },
  }
}

/** 离线页面白名单：由 vue-router 把 PAGES 的路径转换成正则。Workbox 匹配的是路径加参数，所以允许后面带参数 */
function offlinePages(): RegExp[] {
  const routes = Object.values(PAGES).map((path) => ({ path, redirect: '/' }))
  return createRouterMatcher(routes, {})
    .getRoutes()
    // 首页带参数时可能是登录回调，仍然访问网络
    .map(({ re, record }) => (record.path === PAGES.shelf ? re : new RegExp(re.source.replace(/\$$/, '(?:\\?|$)'), re.flags)))
}

// 开发时把 /api 代理到后端（默认 18080，可用 LEGADO_API 覆盖）
const api = process.env.LEGADO_API || 'http://127.0.0.1:18080'

export default defineConfig({
  plugins: [
    vue({
      // Cap 人机验证的 <cap-widget> 是原生 Web Component
      template: { compilerOptions: { isCustomElement: (tag) => tag === 'cap-widget' } },
    }),
    pdfjsAssets(),
    appleSplashLinks(),
    VitePWA({
      // 有新版本时由页面提示用户刷新，避免阅读中被强制刷新
      registerType: 'prompt',
      includeAssets: ['favicon.svg', 'favicon.ico', 'apple-touch-icon-180x180.png', 'wakelock.mp4'],
      manifest: {
        name: '阅读 Web',
        short_name: '阅读',
        description: '网页版阅读：书源、书架与离线阅读',
        lang: 'zh-CN',
        start_url: '/',
        scope: '/',
        display: 'standalone',
        background_color: '#f6f1e7',
        theme_color: '#f6f1e7',
        icons: [
          { src: 'pwa-64x64.png', sizes: '64x64', type: 'image/png' },
          { src: 'pwa-192x192.png', sizes: '192x192', type: 'image/png' },
          { src: 'pwa-512x512.png', sizes: '512x512', type: 'image/png' },
          { src: 'maskable-icon-512x512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
        ],
      },
      workbox: {
        globPatterns: ['**/*.{js,mjs,css,html,svg,png,ico,woff2}'],
        // m3u8 播放库只在听书时按需加载（离线时本来就无法播放在线音频），不预缓存
        // iOS 启动图只在添加到主屏幕时读取，不预缓存
        globIgnores: ['**/hls-*.js', 'pdfjs/**', 'splash/**'],
        maximumFileSizeToCacheInBytes: 5 * 1024 * 1024,
        // 只有 PAGES 里的页面用缓存的 index.html 打开，离线时也能用；其他地址一律访问网络。
        // 前面有要求登录的反向代理（各种 ZTNA、SSO）时，登录回调被缓存的页面顶替就永远登录不上，而每家的地址都不一样，没法逐个排除。
        // /proxy-login 不能加进 PAGES：它必须到达网络，才能触发反向代理的登录（见 api/http.ts）
        navigateFallback: '/index.html',
        navigateFallbackAllowlist: offlinePages(),
        cleanupOutdatedCaches: true,
        runtimeCaching: [
          {
            // pdf.js 的字符映射表、字体：用到时缓存，离线读 PDF 也能用
            urlPattern: ({ url }) => url.pathname.startsWith('/pdfjs/'),
            handler: 'CacheFirst',
            options: { cacheName: 'pdfjs', expiration: { maxEntries: 300 }, cacheableResponse: { statuses: [200] } },
          },
          {
            // 封面图片：离线时书架和详情页也能显示
            urlPattern: ({ url }) => url.pathname === '/api/proxy/image' && url.searchParams.get('cover') === 'true',
            handler: 'CacheFirst',
            options: {
              cacheName: 'covers',
              expiration: { maxEntries: 500, maxAgeSeconds: 60 * 60 * 24 * 60 },
              cacheableResponse: { statuses: [200] },
            },
          },
        ],
      },
    }),
  ],
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    port: 15173,
    proxy: {
      // ws: true —— 远程浏览器的画面走 WebSocket
      '/api': { target: api, changeOrigin: true, ws: true },
      '/openapi': { target: api, changeOrigin: true },
    },
  },
  build: {
    chunkSizeWarningLimit: 1500,
  },
})
