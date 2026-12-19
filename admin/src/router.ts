import { createRouter, createWebHashHistory } from 'vue-router'
import { getToken } from './api'

// hash 路由：和 App 一样，nginx 不需要 SPA 回退（ADR 0048）。
export const router = createRouter({
  history: createWebHashHistory(),
  scrollBehavior: () => ({ top: 0 }),
  routes: [
    { path: '/login', name: 'login', component: () => import('./views/LoginView.vue') },
    {
      path: '/',
      component: () => import('./views/LayoutView.vue'),
      redirect: '/overview',
      children: [
        { path: 'overview', name: 'overview', component: () => import('./views/Analytics.vue') },
        { path: 'analytics', redirect: '/analytics/access' },
        { path: 'analytics/:tab(access|users|features)', component: () => import('./views/Analytics.vue') },
        { path: 'space', component: () => import('./views/Space.vue') },
        { path: 'security', redirect: '/security/logins' },
        { path: 'security/:tab(logins|audit|alerts|access|blocks)', component: () => import('./views/Security.vue') },
        {
          path: 'logs', component: () => import('./views/logs/Center.vue'), redirect: '/logs/overview',
          children: [
            { path: 'overview', component: () => import('./views/logs/Overview.vue') },
            { path: 'errors', component: () => import('./views/logs/Errors.vue') },
            { path: 'requests', component: () => import('./views/logs/Requests.vue') },
            { path: 'performance', component: () => import('./views/logs/Performance.vue') },
            { path: 'status', component: () => import('./views/logs/Status.vue') }
          ]
        },
        { path: 'foods', name: 'foods', component: () => import('./views/FoodsView.vue') },
        { path: 'foods/new', name: 'food-new', component: () => import('./views/FoodEditView.vue') },
        { path: 'foods/:id', name: 'food-edit', component: () => import('./views/FoodEditView.vue') },
        { path: 'exercises', name: 'exercises', component: () => import('./views/ExercisesView.vue') },
        { path: 'users', name: 'users', component: () => import('./views/UsersView.vue') }
      ]
    },
    { path: '/:pathMatch(.*)*', redirect: '/overview' }
  ]
})

router.beforeEach((to) => {
  if (to.name !== 'login' && !getToken()) return { name: 'login' }
})
