import { createRouter, createWebHistory } from 'vue-router'
import DashboardView from '@/views/DashboardView.vue'
import DevicesView from '@/views/DevicesView.vue'
import AlertsView from '@/views/AlertsView.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'dashboard', component: DashboardView, meta: { title: '产线实时大屏' } },
    { path: '/devices', name: 'devices', component: DevicesView, meta: { title: '设备监控与影子控制' } },
    { path: '/alerts', name: 'alerts', component: AlertsView, meta: { title: '告警规则与事件中心' } }
  ]
})

export default router
