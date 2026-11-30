<script setup lang="ts">
/**
 * A 端多模式目录列表组件（PlatformDirectory）：
 * 复用于店铺列表（`shops`）、商家账号列表（`accounts`）与顾客账号列表（`customers`）：
 * - 店铺模式顶部展示全平台启用/停用统计卡片，行内关联展示首个商家账号及快捷查看/启停按钮；
 * - 商家与顾客账号模式共用账号表格结构，支持“待改密 / 店铺已停用”状态标记、启停切换、重置密码及顾客分页浏览。
 */
import { computed, nextTick, shallowRef, useTemplateRef, watch } from 'vue'
import { formatDate, type CustomerAccount, type DemoData, type MerchantAccount, type Shop, type Status, type StatusFilter } from './model'
import type { CustomerPage, DirectoryMode, DirectoryQuery } from './platform-api'

const props = defineProps<{
  mode: DirectoryMode
  query: DirectoryQuery
  shops: Shop[]
  accounts: MerchantAccount[]
  matchingRecords?: DemoData
  customerPage?: CustomerPage
  customerPageIndex: number
  loading: boolean
  error: string
}>()

const emit = defineEmits<{
  'open-shop': []
  'shop-detail': [shop: Shop]
  'shop-status': [shop: Shop]
  'account-status': [account: MerchantAccount | CustomerAccount]
  'reset-password': [account: MerchantAccount | CustomerAccount]
  'change-customer-page': [direction: -1 | 1]
  search: [query: DirectoryQuery]
  retry: []
}>()

const searchText = shallowRef(props.query.q)
watch([() => props.mode, () => props.query.q], () => { searchText.value = props.query.q })
const searchInput = useTemplateRef<HTMLInputElement>('searchInput')
const isShopList = computed(() => props.mode === 'shops')
const isCustomerList = computed(() => props.mode === 'customers')
const searched = computed(() => props.query.q !== '' || props.query.status !== 'all')
const hasFilters = computed(() => searchText.value !== '' || searched.value)
const titles = { shops: '店铺管理', accounts: '商家账号', customers: '顾客管理' }
const searchLabels = { shops: '搜索店铺名称或编号', accounts: '搜索账号或所属店铺', customers: '搜索顾客用户名或昵称' }
const title = computed(() => titles[props.mode])
const searchLabel = computed(() => searchLabels[props.mode])
const listLabel = computed(() => isShopList.value ? '店铺' : isCustomerList.value ? '顾客账号' : '商家账号')

const accountsByShop = computed(() => new Map(props.accounts.map(account => [account.shopId, account])))
const shopsById = computed(() => new Map(props.shops.map(shop => [shop.id, shop])))
const shopSummary = computed(() => {
  const enabled = props.shops.filter(shop => shop.status === 'enabled').length
  return [
    { label: '全部店铺', value: props.shops.length, tone: 'all' },
    { label: '已启用', value: enabled, tone: 'enabled' },
    { label: '已停用', value: props.shops.length - enabled, tone: 'disabled' },
  ]
})

function matchesFilters(status: Status, ...values: string[]) {
  const { q, status: requiredStatus } = props.query
  return (requiredStatus === 'all' || status === requiredStatus)
    && values.some(value => value.toLocaleLowerCase().includes(q.toLocaleLowerCase()))
}

// 联调模式下优先采用后端过滤返回的 `matchingRecords`，离线原型模式下回退本地大小写不敏感匹配
const shopRows = computed(() => {
  const shops = props.matchingRecords?.shops ?? props.shops.filter(shop => matchesFilters(shop.status, shop.name, shop.id))
  return shops.map(shop => ({ shop, account: accountsByShop.value.get(shop.id) }))
})
const accountRows = computed(() => {
  if (isCustomerList.value) return props.customerPage?.accounts.map(account => ({ account, shop: undefined })) ?? []
  const rows = (props.matchingRecords?.accounts ?? props.accounts)
    .map(account => ({ account, shop: shopsById.value.get(account.shopId) }))
  return props.matchingRecords ? rows : rows.filter(({ account, shop }) => matchesFilters(account.status, account.username, account.shopId, shop?.name ?? ''))
})
const resultCount = computed(() => isShopList.value ? shopRows.value.length : accountRows.value.length)

function submitSearch(status: StatusFilter = props.query.status) {
  emit('search', { q: searchText.value.trim(), status })
}

function changeStatus(event: Event) {
  submitSearch((event.target as HTMLSelectElement).value as StatusFilter)
}

function clearSearch() {
  searchText.value = ''
  submitSearch('all')
  void nextTick(() => searchInput.value?.focus())
}
</script>

<template>
  <header class="page-heading">
    <h1>{{ title }}</h1>
    <button v-if="isShopList" type="button" class="button primary" @click="emit('open-shop')">
      <span class="plus-icon" aria-hidden="true">+</span> 开通店铺
    </button>
  </header>

  <dl v-if="isShopList" class="shop-summary" aria-label="店铺状态概览">
    <div v-for="item in shopSummary" :key="item.tone" :class="['summary-item', item.tone]">
      <dt class="summary-label">{{ item.label }}</dt>
      <dd class="summary-value numeric">{{ item.value }}</dd>
    </div>
  </dl>

  <section class="panel directory-panel" :aria-busy="loading" :aria-label="listLabel + '列表'">
    <div class="toolbar">
      <form class="filter-form" role="search" :aria-label="searchLabel" @submit.prevent="submitSearch()">
        <label class="search-field">
          <span class="search-icon" aria-hidden="true"></span>
          <input
            ref="searchInput"
            v-model="searchText"
            type="search"
            maxlength="120"
            :aria-label="searchLabel"
            :placeholder="searchLabel"
          />
        </label>
        <select class="filter-status" :value="query.status" aria-label="按状态筛选" @change="changeStatus">
          <option value="all">全部状态</option>
          <option value="enabled">启用</option>
          <option value="disabled">停用</option>
        </select>
        <button class="button secondary" type="submit">搜索</button>
        <button v-if="hasFilters" class="text-button" type="button" @click="clearSearch">清空筛选</button>
      </form>
    </div>

    <div v-if="loading" class="table-state" role="status"><p>正在读取{{ listLabel }}…</p></div>
    <div v-else-if="error" class="table-state">
      <h2>查询失败</h2>
      <p role="alert">{{ error }}</p>
      <button type="button" class="button secondary" @click="emit('retry')">重试</button>
    </div>

    <template v-else>
      <div class="directory-meta">
        <p role="status">{{ isCustomerList ? '本页' : '共' }} {{ resultCount }} {{ isShopList ? '家店铺' : '个账号' }}</p>
        <p v-if="resultCount" class="scroll-hint">左右滑动查看完整表格</p>
      </div>
      <div v-if="!resultCount" class="table-state">
        <h2>{{ isCustomerList && customerPageIndex > 0 ? '本页暂无账号' : searched ? '没有匹配的结果' : '还没有' + listLabel }}</h2>
        <p v-if="searched">可调整关键词或状态后再次搜索。</p>
        <p v-else-if="!isCustomerList || customerPageIndex === 0">{{ isCustomerList ? '顾客在 C 端注册后会显示在这里。' : '开通店铺时会同步创建首个商家账号。' }}</p>
        <button v-if="searched" type="button" class="button secondary" @click="clearSearch">清空筛选</button>
        <button v-else-if="isShopList" type="button" class="button primary" @click="emit('open-shop')">开通店铺</button>
      </div>

      <div v-else class="table-scroll" tabindex="0" role="region" :aria-label="listLabel + '表格'">
        <table v-if="isShopList" class="directory-table">
          <thead>
            <tr>
              <th scope="col">店铺名称</th>
              <th scope="col">店铺编号</th>
              <th scope="col">状态</th>
              <th scope="col">商家账号</th>
              <th scope="col">创建时间</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="{ shop, account } in shopRows" :key="shop.id">
              <th scope="row">
                <div class="entity-name">
                  <span class="entity-mark" :class="{ alternate: shop.id.charCodeAt(0) % 2 === 0 }" aria-hidden="true">{{ Array.from(shop.name)[0] }}</span>
                  <span>{{ shop.name }}</span>
                </div>
              </th>
              <td><span class="numeric">{{ shop.id }}</span></td>
              <td><span :class="['status-pill', shop.status]">{{ shop.status === 'enabled' ? '启用' : '停用' }}</span></td>
              <td>{{ account?.username ?? '—' }}</td>
              <td><time class="numeric" :datetime="shop.createdAt">{{ formatDate(shop.createdAt) }}</time></td>
              <td>
                <div class="table-actions">
                  <button type="button" class="text-button" :aria-label="`查看 ${shop.name}`" @click="emit('shop-detail', shop)">查看</button>
                  <button
                    type="button"
                    class="text-button"
                    :class="{ 'danger-text': shop.status === 'enabled' }"
                    :aria-label="`${shop.status === 'enabled' ? '停用' : '恢复'} ${shop.name}`"
                    @click="emit('shop-status', shop)"
                  >{{ shop.status === 'enabled' ? '停用' : '恢复' }}</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>

        <table v-else class="directory-table">
          <thead>
            <tr>
              <th scope="col">{{ isCustomerList ? '顾客用户名' : '商家账号' }}</th>
              <th scope="col">{{ isCustomerList ? '昵称' : '所属店铺' }}</th>
              <th scope="col">账号状态</th>
              <th v-if="isCustomerList" scope="col">注册时间</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="{ account, shop } in accountRows" :key="account.username">
              <th scope="row">
                <div class="entity-name">
                  <span class="entity-mark alternate" aria-hidden="true">{{ account.username.charAt(0).toUpperCase() }}</span>
                  <div>
                    <span>{{ account.username }}</span>
                    <small v-if="'mustChangePassword' in account && account.mustChangePassword" class="entity-note">待改密</small>
                  </div>
                </div>
              </th>
              <td>
                <span v-if="'nickname' in account">{{ account.nickname }}</span>
                <template v-else-if="shop">
                  <button type="button" class="text-button" @click="emit('shop-detail', shop)">{{ shop.name }}</button>
                  <small v-if="shop.status === 'disabled'" class="entity-note">店铺已停用</small>
                </template>
                <span v-else>{{ account.shopId }}</span>
              </td>
              <td><span :class="['status-pill', account.status]">{{ account.status === 'enabled' ? '启用' : '停用' }}</span></td>
              <td v-if="'createdAt' in account"><time class="numeric" :datetime="account.createdAt">{{ formatDate(account.createdAt) }}</time></td>
              <td>
                <div class="table-actions">
                  <button
                    type="button"
                    class="text-button"
                    :class="{ 'danger-text': account.status === 'enabled' }"
                    :aria-label="`${account.status === 'enabled' ? '停用' : '恢复'} ${account.username}`"
                    @click="emit('account-status', account)"
                  >{{ account.status === 'enabled' ? '停用' : '恢复' }}</button>
                  <button
                    type="button"
                    class="text-button"
                    :aria-label="`重置密码 ${account.username}`"
                    @click="emit('reset-password', account)"
                  >重置密码</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
    <nav v-if="isCustomerList && (customerPageIndex > 0 || customerPage?.hasNext)" class="directory-pagination" aria-label="顾客账号分页">
      <button type="button" class="button secondary" :disabled="loading || customerPageIndex === 0" @click="emit('change-customer-page', -1)">上一页</button>
      <span class="numeric">第 {{ customerPageIndex + 1 }} 页</span>
      <button type="button" class="button secondary" :disabled="loading || !!error || !customerPage?.hasNext" @click="emit('change-customer-page', 1)">下一页</button>
    </nav>
  </section>
</template>

