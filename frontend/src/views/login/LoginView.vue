<template>
  <div class="login-shell">
    <section class="login-hero">
      <div class="hero-brand">
        <div class="hero-mark mono">SQL</div>
        <span>NL2SQL RAG System</span>
      </div>
      <h1>基于检索增强生成的自然语言数据库查询系统</h1>
      <p class="hero-sub">
        融合结构感知 Schema 混合检索（Apache Lucene BM25 + 向量 RRF + 外键图 BFS 最短路径补全）、无泄漏相似示例检索、JSqlParser 四层静态校验与受控有限次自动修正。
      </p>
      <div class="hero-grid">
        <div class="hero-stat">
          <div class="mono stat-v">Java 21</div>
          <div class="stat-k">Spring Boot 3 受控引擎</div>
        </div>
        <div class="hero-stat">
          <div class="mono stat-v">PostgreSQL 16</div>
          <div class="stat-k">元数据与审计存储</div>
        </div>
        <div class="hero-stat">
          <div class="mono stat-v">mode=ro</div>
          <div class="stat-k">物理只读双库隔离</div>
        </div>
        <div class="hero-stat">
          <div class="mono stat-v">RAG vs AST</div>
          <div class="stat-k">双轨可信依据分离</div>
        </div>
      </div>
    </section>

    <section class="login-card-col">
      <div class="login-card">
        <h2>登录系统工作台</h2>
        <p class="login-tip">支持管理员（元数据与索引治理）与普通查询员两种角色</p>

        <el-form label-position="top" @submit.prevent="handleLogin">
          <el-form-item label="账号">
            <el-input v-model="form.username" placeholder="输入账号" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password placeholder="输入密码" />
          </el-form-item>
          <el-button type="primary" style="width: 100%; height: 40px" :loading="submitting" @click="handleLogin">
            进入查询工作台
          </el-button>
        </el-form>

        <div class="quick-accounts">
          <span>快捷演示账号：</span>
          <button type="button" class="quick-btn" @click="fillAccount('admin')">管理员 (ADMIN)</button>
          <button type="button" class="quick-btn" @click="fillAccount('analyst')">业务员 (USER)</button>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { apiService } from '@/api/service'
import { useAppStore } from '@/stores/appStore'

const router = useRouter()
const store = useAppStore()
const submitting = ref(false)
const form = ref({ username: 'admin', password: 'demo-password' })

function fillAccount(username: string): void {
  form.value.username = username
  form.value.password = 'demo-password'
}

async function handleLogin(): Promise<void> {
  submitting.value = true
  try {
    const res = await apiService.login(form.value)
    store.setAuth(res.token, res.user)
    ElMessage.success(`欢迎回来，${res.user.displayName}`)
    await router.push('/query')
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.login-shell {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.15fr 1fr;
  background: var(--bg-canvas);
}

.login-hero {
  background: #0F172A;
  color: #F8FAFC;
  padding: 56px 52px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}

.hero-brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-weight: 700;
  margin-bottom: 24px;
}

.hero-mark {
  width: 30px;
  height: 30px;
  border-radius: 7px;
  background: #1D4ED8;
  display: grid;
  place-items: center;
  font-size: 12px;
}

.login-hero h1 {
  font-size: 28px;
  line-height: 1.35;
  margin: 0 0 14px;
  max-width: 520px;
}

.hero-sub {
  color: #94A3B8;
  font-size: 14px;
  max-width: 520px;
  margin: 0 0 32px;
}

.hero-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  max-width: 500px;
}

.hero-stat {
  border: 1px solid rgba(255, 255, 255, 0.12);
  background: rgba(255, 255, 255, 0.04);
  border-radius: 8px;
  padding: 12px 14px;
}

.stat-v {
  font-weight: 700;
  font-size: 15px;
  color: #93C5FD;
}

.stat-k {
  font-size: 12px;
  color: #CBD5E1;
  margin-top: 2px;
}

.login-card-col {
  display: grid;
  place-items: center;
  padding: 32px;
}

.login-card {
  width: 100%;
  max-width: 400px;
  background: var(--bg-surface);
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 28px 26px;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.05);
}

.login-card h2 {
  margin: 0 0 6px;
  font-size: 20px;
}

.login-tip {
  margin: 0 0 22px;
  font-size: 13px;
  color: var(--ink-muted);
}

.quick-accounts {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed var(--border);
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--ink-muted);
}

.quick-btn {
  border: 1px solid var(--border-strong);
  background: var(--bg-canvas);
  color: var(--ink-primary);
  padding: 4px 9px;
  border-radius: 6px;
  font-size: 12px;
  cursor: pointer;
}

.quick-btn:hover {
  border-color: var(--accent);
  color: var(--accent);
}

@media (max-width: 900px) {
  .login-shell {
    grid-template-columns: 1fr;
  }
  .login-hero {
    padding: 32px 24px;
  }
}
</style>
