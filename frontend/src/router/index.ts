import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '@/layouts/AppLayout.vue'
import LoginView from '@/views/login/LoginView.vue'
import QueryWorkspaceView from '@/views/query/QueryWorkspaceView.vue'
import MetadataManageView from '@/views/metadata/MetadataManageView.vue'
import ExampleManageView from '@/views/knowledge/ExampleManageView.vue'
import HistoryListView from '@/views/history/HistoryListView.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: LoginView
    },
    {
      path: '/',
      component: AppLayout,
      redirect: '/query',
      children: [
        {
          path: 'query',
          name: 'query',
          component: QueryWorkspaceView,
          meta: { title: '自然语言查询工作台' }
        },
        {
          path: 'metadata',
          name: 'metadata',
          component: MetadataManageView,
          meta: { title: '元数据与业务规则' }
        },
        {
          path: 'knowledge',
          name: 'knowledge',
          component: ExampleManageView,
          meta: { title: '示例库与索引快照' }
        },
        {
          path: 'history',
          name: 'history',
          component: HistoryListView,
          meta: { title: '查询历史与修正轨迹' }
        }
      ]
    }
  ]
})

export default router
