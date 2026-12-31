<script setup lang="ts">
/**
 * A 端平台管理后台主应用（PlatformApp）：
 * 负责平台管理员登录态管理与自动恢复、三类目录（店铺管理 / 商家账号 / 顾客管理）筛选与翻页、
 * 店铺详情及审计轨迹查看，并统一调度开通店铺、修改店名、启停状态切换与密码重置模态框。
 */
import { computed, nextTick, onMounted, onUnmounted, reactive, shallowRef, useTemplateRef } from 'vue'
import PlatformDialog, { type PlatformAction } from './PlatformDialog.vue'
import PlatformDirectory from './PlatformDirectory.vue'
import PlatformHandoff from './PlatformHandoff.vue'
import PlatformShop from './PlatformShop.vue'
import { DesignError, readData, type CustomerAccount, type DemoData, type MerchantAccount, type Shop } from './model'
import { readRoute, shopDetailHref } from './navigation'
import * as api from './platform-api'

const live = import.meta.env.MODE !== 'prototype'
const demoAdmin = (import.meta.env.MODE === 'prototype' ? { username: 'platform-demo', password: 'demo-platform' } : undefined)!
const demoSessionKey = 'xinghe-platform-preview-signed-in'
const emptyQuery: api.DirectoryQuery = { q: '', status: 'all' }
const emptyShopQuery: api.DirectoryQuery = { q: '', status: 'all', approvalStatus: 'all' }
const queries = reactive({ shops: { ...emptyShopQuery }, accounts: { ...emptyQuery }, customers: { ...emptyQuery } })
const loginForm = reactive({ username: '', password: '' })
const loginError = shallowRef('')
const demoSignedIn = shallowRef(false)
const session = shallowRef<api.PlatformSession>()
const checkingSession = shallowRef(live)
const submittingLogin = shallowRef(false)
const signingOut = shallowRef(false)
const records = shallowRef<DemoData>({ shops: [], accounts: [] })
const matchingRecords = shallowRef<DemoData>()
const customerPage = shallowRef<api.CustomerPage>()
const customerPageIndex = shallowRef(0)
const detail = shallowRef<api.ShopDetail>()
const reading = shallowRef(false)
const readError = shallowRef('')
const notice = shallowRef('')
const nextFailure = shallowRef<'read' | 'write'>()
const action = shallowRef<PlatformAction>()
const route = shallowRef(currentRoute())
const main = useTemplateRef<HTMLElement>('main')
const actionDialog = useTemplateRef<InstanceType<typeof PlatformDialog>>('actionDialog')
const loginUsername = useTemplateRef<HTMLInputElement>('loginUsername')
const loginSubmit = useTemplateRef<HTMLButtonElement>('loginSubmit')
const previewControls = useTemplateRef<HTMLDetailsElement>('previewControls')
let pendingRead: AbortController | undefined

const operator = computed(() => live ? session.value?.username : demoSignedIn.value ? demoAdmin.username : undefined)
const writer = computed(() => live
  ? (session.value ? api.liveWriter(session.value) : undefined)
  : api.demoWriter(demoAdmin.username))
const usesShop = computed(() => 'id' in route.value)
const breadcrumb = computed(() => {
  switch (route.value.kind) {
    case 'accounts': return '商家账号'
    case 'customers': return '顾客管理'
    case 'shop': return '店铺详情'
    case 'merchant-preview': return 'B 端登录预览'
    case 'shop-preview': return 'C 端店铺预览'
    default: return '店铺管理'
  }
})

function currentRoute() {
  const parsed = readRoute(window.location.hash)
  if (!live && parsed.kind === 'customers') return { kind: 'shops' as const }
  if (live && 'id' in parsed && parsed.kind !== 'shop') return { kind: 'shop' as const, id: parsed.id }
  return parsed
}

/** 加载店铺或商家账号目录：同时拉取全量列表（用于顶部概览统计与跨表关联店名/账号）及当前筛选匹配结果 */
async function loadDirectory(mode: 'shops' | 'accounts', signal: AbortSignal) {
  const query = queries[mode]
  const narrowed = query.q !== '' || query.status !== 'all'
    || (mode === 'shops' && (query.approvalStatus ?? 'all') !== 'all')
  const allShops = api.loadShops(emptyShopQuery, signal)
  const allAccounts = api.loadAccounts(emptyQuery, signal)
  const [shops, accounts, matchingShops, matchingAccounts] = await Promise.all([
    allShops,
    allAccounts,
    narrowed && mode === 'shops' ? api.loadShops(query, signal) : allShops,
    narrowed && mode === 'accounts' ? api.loadAccounts(query, signal) : allAccounts,
  ])
  if (signal.aborted) return
  records.value = { shops, accounts }
  matchingRecords.value = { shops: matchingShops, accounts: matchingAccounts }
}

/** 根据当前路由拉取对应视图数据，切换请求时通过 `AbortController` 取消上一条未完成的读取请求 */
async function loadCurrent() {
  pendingRead?.abort()
  const request = new AbortController()
  pendingRead = request
  const { signal } = request
  const current = route.value
  reading.value = true
  readError.value = ''
  try {
    if (nextFailure.value === 'read') {
      nextFailure.value = undefined
      notice.value = ''
      throw new DesignError('查询失败，请重试。')
    }

    if (live) {
      if ('id' in current) {
        const result = await api.loadShop(current.id, signal)
        if (!signal.aborted) detail.value = result
      } else if (current.kind === 'customers') {
        const result = await api.loadCustomers(queries.customers, customerPageIndex.value, signal)
        if (!signal.aborted) customerPage.value = result
      } else await loadDirectory(current.kind, signal)
    } else {
      const data = readData()
      records.value = data
      if ('id' in current) {
        const shop = data.shops.find(item => item.id === current.id)
        detail.value = shop ? { shop, accounts: data.accounts.filter(account => account.shopId === shop.id) } : undefined
      }
    }
  } catch (error) {
    if (signal.aborted || await recoverSession(error, signal) || signal.aborted) return
    readError.value = error instanceof DesignError ? error.message : '查询失败，请重试。'
  } finally {
    if (!signal.aborted) reading.value = false
  }
}

function searchDirectory(query: api.DirectoryQuery) {
  const { kind } = route.value
  if (kind !== 'shops' && kind !== 'accounts' && kind !== 'customers') return
  if (kind === 'customers') customerPageIndex.value = 0
  queries[kind] = query
  void loadCurrent()
}

function changeCustomerPage(direction: -1 | 1) {
  if (reading.value || (direction === -1 ? customerPageIndex.value === 0 : !customerPage.value?.hasNext)) return
  customerPageIndex.value += direction
  void loadCurrent()
}

/** 响应 Hash 路由变化：若当前弹窗正展示一次性临时密码交接结果（`retainHandoff`），保持弹窗不关闭以免凭证丢失 */
function updateRoute() {
  const retainHandoff = actionDialog.value?.retainHandoff
  route.value = currentRoute()
  if (!retainHandoff) action.value = undefined
  notice.value = ''
  if (!operator.value) return
  void loadCurrent()
  if (!retainHandoff) void nextTick(() => main.value?.focus())
}

function setDemoSession(active: boolean) {
  demoSignedIn.value = active
  try {
    if (active) window.sessionStorage.setItem(demoSessionKey, '1')
    else window.sessionStorage.removeItem(demoSessionKey)
  } catch {
    // The standalone preview can use an in-memory login.
  }
}

function resetSession(message = '') {
  pendingRead?.abort()
  reading.value = false
  session.value = undefined
  if (!live) setDemoSession(false)
  records.value = { shops: [], accounts: [] }
  matchingRecords.value = undefined
  customerPage.value = undefined
  customerPageIndex.value = 0
  detail.value = undefined
  action.value = undefined
  nextFailure.value = undefined
  queries.shops = { ...emptyShopQuery }
  queries.accounts = { ...emptyQuery }
  queries.customers = { ...emptyQuery }
  loginForm.username = ''
  loginForm.password = ''
  loginError.value = message
  window.history.replaceState(null, '', '#shops')
  updateRoute()
  void nextTick(() => loginUsername.value?.focus())
}

/** 会话异常自愈：401 清空状态退回登录；403 时重新拉取平台会话更新 CSRF 令牌，若管理员身份未变则保留当前上下文供用户重试 */
async function recoverSession(error: unknown, signal?: AbortSignal) {
  if (!live || !(error instanceof api.PlatformRequestError)) return false
  if (error.status === 401) {
    resetSession('登录已失效，请重新登录。')
    return true
  }
  if (error.status !== 403) return false

  const previousSession = session.value
  try {
    const refreshed = await api.getSession()
    if (signal?.aborted || session.value !== previousSession) return false
    if (!refreshed || refreshed.username !== previousSession?.username) {
      resetSession('平台登录已失效，请重新登录。')
      return true
    }
    session.value = refreshed
  } catch {
    // Keep the original operation error available for retry.
  }
  return false
}

function useDemoAccount() {
  loginError.value = ''
  loginForm.username = demoAdmin.username
  loginForm.password = demoAdmin.password
  loginSubmit.value?.focus()
}

async function signIn() {
  if (submittingLogin.value || checkingSession.value) return
  loginError.value = ''
  submittingLogin.value = true
  try {
    const username = loginForm.username.trim()
    if (live) session.value = await api.signIn(username, loginForm.password)
    else {
      if (username !== demoAdmin.username || loginForm.password !== demoAdmin.password) {
        throw new DesignError('演示账号或密码有误。可点击「填入演示账号」后重试。')
      }
      setDemoSession(true)
    }
    loginForm.password = ''
    window.history.replaceState(null, '', '#shops')
    updateRoute()
  } catch (error) {
    loginForm.password = ''
    loginError.value = error instanceof DesignError ? error.message : '暂时无法登录，请重试。'
  } finally {
    submittingLogin.value = false
  }
}

async function signOut() {
  if (signingOut.value) return
  signingOut.value = true
  try {
    if (session.value) await api.signOut(session.value)
    resetSession()
  } catch (error) {
    if (!await recoverSession(error)) notice.value = error instanceof DesignError ? error.message : '退出失败，请重试。'
  } finally {
    signingOut.value = false
  }
}

function shopStatus(shop: Shop) {
  action.value = { kind: 'shop-status', shop }
}

function approveShop(shop: Shop) {
  action.value = { kind: 'approve', shop }
}

function rejectShop(shop: Shop) {
  action.value = { kind: 'reject', shop }
}

function showShop(shop: Shop) {
  window.location.hash = shopDetailHref(shop.id)
}

function accountStatus(account: MerchantAccount | CustomerAccount) {
  action.value = { kind: 'account-status', account }
}

function queueFailure(kind: 'read' | 'write') {
  nextFailure.value = kind
  closePreviewControls()
  notice.value = kind === 'read' ? '已设置下次查询模拟失败。' : '已设置下次保存模拟失败。'
}

function closePreviewControls() {
  if (previewControls.value) {
    previewControls.value.open = false
    previewControls.value.querySelector('summary')?.focus()
  }
}

function checkWrite() {
  if (nextFailure.value !== 'write') return
  nextFailure.value = undefined
  notice.value = ''
  throw new DesignError('保存失败，已保留输入，请重试。')
}

function committed(message: string) {
  notice.value = message
  void loadCurrent()
}

onMounted(async () => {
  window.addEventListener('hashchange', updateRoute)
  if (live) {
    try {
      session.value = await api.getSession() ?? undefined
    } catch {
      loginError.value = '暂时无法查询登录状态，请重试。'
    } finally {
      checkingSession.value = false
    }
  } else {
    try { demoSignedIn.value = window.sessionStorage.getItem(demoSessionKey) === '1' } catch { /* keep in-memory login */ }
  }
  if (operator.value) void loadCurrent()
})
onUnmounted(() => {
  pendingRead?.abort()
  window.removeEventListener('hashchange', updateRoute)
})
</script>

<template>
  <main v-if="!operator" class="platform-login">
    <section class="login-intro" aria-labelledby="platform-intro-title">
      <div class="platform-brand">
        <span class="platform-brand-mark" aria-hidden="true">星</span>
        <span>星河商城<small>服务平台</small></span>
      </div>
      <div>
        <h1 id="platform-intro-title">平台管理</h1>
        <p>开通店铺，管理商家后台账号。</p>
      </div>
      <ol class="login-flow">
        <li><strong>A 端</strong> 开通店铺</li>
        <li><strong>B 端</strong> 商家管理商品</li>
        <li><strong>C 端</strong> 顾客浏览店铺</li>
      </ol>
    </section>
    <form class="login-card" :aria-busy="checkingSession || submittingLogin" @submit.prevent="signIn">
      <div class="login-form-heading"><h2>平台登录</h2><p>使用平台管理员账号登录。</p></div>
      <label class="field">管理员账号
        <input ref="loginUsername" v-model="loginForm.username" name="username" autocomplete="username" :disabled="checkingSession || submittingLogin" required placeholder="输入管理员账号" />
      </label>
      <label class="field">密码
        <input v-model="loginForm.password" name="password" type="password" autocomplete="current-password" :disabled="checkingSession || submittingLogin" required placeholder="输入密码" />
      </label>
      <p v-if="loginError" class="field-error" role="alert">{{ loginError }}</p>
      <button ref="loginSubmit" type="submit" class="button primary" :disabled="checkingSession || submittingLogin">{{ checkingSession ? '正在检查登录状态…' : submittingLogin ? '正在登录…' : '登录' }}</button>
      <div v-if="!live" class="login-example"><span>原型演示，请使用示例凭证。</span><button type="button" class="text-button" @click="useDemoAccount">填入演示账号</button></div>
    </form>
  </main>

  <div v-else class="platform-shell">
    <aside class="platform-sidebar">
      <a class="platform-brand" href="#shops">
        <span class="platform-brand-mark" aria-hidden="true">星</span>
        <span>星河商城<small>平台管理</small></span>
      </a>
      <nav class="sidebar-nav" :class="{ 'sidebar-nav-live': live }" aria-label="平台导航">
        <a href="#shops" :aria-current="route.kind !== 'accounts' && route.kind !== 'customers' ? 'page' : undefined"><span class="nav-icon shop-icon" aria-hidden="true"></span>店铺管理</a>
        <a href="#accounts" :aria-current="route.kind === 'accounts' ? 'page' : undefined"><span class="nav-icon account-icon" aria-hidden="true"></span>商家账号</a>
        <a v-if="live" href="#customers" :aria-current="route.kind === 'customers' ? 'page' : undefined">
          <svg class="nav-icon" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.2"
            stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">
            <circle cx="6" cy="4.5" r="2.2" />
            <path d="M1.5 13v-1a3.4 3.4 0 0 1 3.4-3.4h2.2a3.4 3.4 0 0 1 3.4 3.4v1M10.6 2.5a2.1 2.1 0 0 1 0 4.2m1.8 2.1a3.5 3.5 0 0 1 2.1 3.2v1" />
          </svg>
          顾客管理
        </a>
      </nav>
      <div v-if="!live" class="sidebar-footer"><span class="preview-badge">原型演示</span><small>数据保存在当前浏览器</small></div>
    </aside>

    <div class="platform-main">
      <header class="platform-topbar">
        <nav class="platform-breadcrumb" aria-label="当前位置">
          <span>平台管理</span><span aria-hidden="true">/</span>
          <template v-if="usesShop"><a href="#shops">店铺管理</a><span aria-hidden="true">/</span></template>
          <strong aria-current="page">{{ breadcrumb }}</strong>
        </nav>
        <div class="topbar-account">
          <details v-if="!live" ref="previewControls" class="preview-controls" @keydown.esc="closePreviewControls">
            <summary>场景模拟</summary>
            <div class="preview-menu">
              <button type="button" class="text-button" @click="queueFailure('read')">下次查询失败</button>
              <button type="button" class="text-button" @click="queueFailure('write')">下次保存失败</button>
            </div>
          </details>
          <span class="operator-mark" aria-hidden="true">管</span>
          <span class="operator-name">{{ operator }}</span>
          <button type="button" class="text-button" :disabled="signingOut" @click="signOut">{{ signingOut ? '正在退出…' : '退出' }}</button>
        </div>
      </header>

      <main ref="main" class="platform-workspace" tabindex="-1">
        <p v-if="notice" class="platform-notice" role="status">{{ notice }}</p>
        <PlatformDirectory v-if="route.kind === 'shops' || route.kind === 'accounts' || route.kind === 'customers'" :mode="route.kind" :query="queries[route.kind]"
          :shops="records.shops" :accounts="records.accounts" :matching-records="matchingRecords" :loading="reading" :error="readError"
          :customer-page="customerPage" :customer-page-index="customerPageIndex" @change-customer-page="changeCustomerPage"
          @search="searchDirectory" @retry="loadCurrent" @open-shop="action = { kind: 'open' }" @shop-detail="showShop" @shop-status="shopStatus"
          @approve-shop="approveShop" @reject-shop="rejectShop"
          @account-status="accountStatus" @reset-password="action = { kind: 'reset', account: $event }" />
        <section v-else-if="reading" class="panel table-state" role="status"><p>正在读取店铺…</p></section>
        <section v-else-if="readError" class="panel table-state" role="alert">
          <h1>读取店铺失败</h1><p>{{ readError }}</p><button type="button" class="button secondary" @click="loadCurrent">重试</button>
        </section>
        <section v-else-if="!detail" class="panel table-state">
          <h1>找不到该店铺</h1><p>请从店铺列表重新选择。</p><a class="button secondary" href="#shops">返回店铺列表</a>
        </section>
        <PlatformShop v-else-if="route.kind === 'shop'" :shop="detail.shop" :accounts="detail.accounts" :live="live"
          @rename="action = { kind: 'rename', shop: detail.shop }" @status="shopStatus(detail.shop)"
          @approve="approveShop(detail.shop)" @reject="rejectShop(detail.shop)" />
        <PlatformHandoff v-else :kind="route.kind" :shop="detail.shop" :account="detail.accounts[0]" />
      </main>
    </div>

    <PlatformDialog v-if="action && writer" ref="actionDialog" :action="action" :writer="writer" :live="live" :check-write="checkWrite"
      @close="action = undefined" @committed="committed" @failed="recoverSession" />
  </div>
</template>
