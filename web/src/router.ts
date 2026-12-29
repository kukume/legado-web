import { createRouter, createWebHistory, parseQuery } from 'vue-router'
import { PAGES } from '@/pages'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/http'
import { useOfflineStore } from '@/stores/offline'
import { t } from '@/i18n'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: PAGES.login, name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
    {
      path: PAGES.shelf,
      component: () => import('@/components/AppLayout.vue'),
      children: [
        { path: '', name: 'shelf', component: () => import('@/views/ShelfView.vue'), meta: { title: t('书架') } },
        { path: PAGES.search, name: 'search', component: () => import('@/views/SearchView.vue'), meta: { title: t('搜索') } },
        { path: PAGES.explore, name: 'explore', component: () => import('@/views/ExploreView.vue'), meta: { title: t('发现') } },
        { path: PAGES.book, name: 'book', component: () => import('@/views/BookView.vue'), meta: { title: t('书籍详情') } },
        { path: PAGES.sources, name: 'sources', component: () => import('@/views/SourcesView.vue'), meta: { title: t('书源') } },
        {
          path: PAGES.sourceEdit,
          name: 'source-edit',
          component: () => import('@/views/SourceEditView.vue'),
          meta: { title: t('编辑书源') },
        },
        { path: PAGES.rules, name: 'rules', component: () => import('@/views/RulesView.vue'), meta: { title: t('规则') } },
        { path: PAGES.zlibrary, name: 'zlibrary', component: () => import('@/views/ZLibraryView.vue'), meta: { title: 'Z-Library' } },
        { path: PAGES.replace, redirect: '/rules' },
        { path: PAGES.settings, name: 'settings', component: () => import('@/views/SettingsView.vue'), meta: { title: t('我的') } },
        { path: PAGES.admin, name: 'admin', component: () => import('@/views/AdminView.vue'), meta: { title: t('管理'), admin: true } },
      ],
    },
    { path: PAGES.read, name: 'read', component: () => import('@/views/ReaderView.vue') },
    { path: PAGES.listen, name: 'listen', component: () => import('@/views/AudioView.vue') },
    { path: PAGES.watch, name: 'watch', component: () => import('@/views/VideoView.vue') },
    {
      // 反向代理登录后回到原来的页面（见 api/http.ts 的 goProxyLogin）；只接受站内路径
      path: '/proxy-login',
      redirect: (to) => {
        const target = typeof to.query.to === 'string' && URL.canParse(to.query.to, location.origin) ? new URL(to.query.to, location.origin) : null
        const ok = target && target.origin === location.origin && target.pathname !== '/proxy-login'
        // 必须写明 query：否则会沿用这个地址的 ?to=
        return ok ? { path: target.pathname, query: parseQuery(target.search), hash: target.hash } : { path: '/', query: {} }
      },
    },
    { path: '/:pathMatch(.*)*', redirect: '/' },
  ],
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (to.meta.public) return true
  if (!auth.loggedIn) return { name: 'login', query: { redirect: to.fullPath } }
  if (!auth.me && auth.restoreCachedMe()) {
    // 打开网页时先用上次缓存的用户信息直接显示页面，不等网络；后台再向服务器确认。
    // 登录失效时请求返回 401，由全局的 onUnauthorized 退出登录并回到登录页；
    // 权限变了（不再是管理员）时离开管理页
    auth.fetchMe().then(
      () => {
        const cur = router.currentRoute.value
        if (cur.meta.admin && !auth.isAdmin) router.replace({ name: 'shelf' })
      },
      () => {},
    )
  } else if (!auth.me) {
    try {
      await auth.fetchMe()
    } catch (e) {
      // 只有登录失效（401）才退出登录。离线、服务器出错且没有缓存的用户信息时仍然放行，
      // 页面会显示本地的离线书籍，服务器恢复后刷新即可，不会因为后端故障丢掉登录状态
      if (!(e instanceof ApiError && e.status === 401)) {
        await useOfflineStore().init(null)
        return true
      }
      auth.logout()
      return { name: 'login', query: { redirect: to.fullPath } }
    }
  }
  // 切换到当前用户的离线数据
  await useOfflineStore().init(auth.user?.id)
  if (to.meta.admin && !auth.isAdmin) return { name: 'shelf' }
  return true
})

export default router
