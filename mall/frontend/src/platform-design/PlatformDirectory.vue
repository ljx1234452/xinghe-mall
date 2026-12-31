<script setup lang="ts">
/**
 * A 端多模式目录列表组件（PlatformDirectory）：
 * 复用于店铺列表（`shops`）、商家账号列表（`accounts`）与顾客账号列表（`customers`）：
 * - 店铺模式顶部展示全平台「全部 / 待审核 / 已启用 / 已停用」统计卡片（待审核与已驳回不误计入已停用），
 *   支持按审核状态与营业状态组合筛选，操作列严格按 `approvalStatus` 分流（pending: 查看/通过/驳回；approved: 查看/停用或恢复；rejected: 仅查看）；
 * - 商家账号模式对未开店账号（`shopId === null`）执行空值守卫，展示“未开店”标记。
 */
import { computed, nextTick, shallowRef, useTemplateRef, watch } from 'vue'
import {
  formatDate,
  type ApprovalFilter, type CustomerAccount, type DemoData, type MerchantAccount, type Shop, type Status, type StatusFilter,
} from './model'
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
  'approve-shop': [shop: Shop]
  'reject-shop': [shop: Shop]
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
const approvalFilter = computed<ApprovalFilter>(() => props.query.approvalStatus ?? 'all')
const searched = computed(() => props.query.q !== '' || props.query.status !== 'all'
  || (isShopList.value && approvalFilter.value !== 'all'))
const hasFilters = computed(() => searchText.value !== '' || searched.value)
const titles = { shops: '店铺管理', accounts: '商家账号', customers: '顾客管理' }
const searchLabels = { shops: '搜索店铺名称或编号', accounts: '搜索账号或所属店铺', customers: '搜索顾客用户名或昵称' }
const title = computed(() => titles[props.mode])
const searchLabel = computed(() => searchLabels[props.mode])
const listLabel = computed(() => isShopList.value ? '店铺' : isCustomerList.value ? '顾客账号' : '商家账号')

const accountsByShop = computed(() => {
  const map = new Map<string, MerchantAccount>()
  for (const account of props.accounts) {
    if (account.shopId) map.set(account.shopId, account)
  }
  return map
})
const shopsById = computed(() => new Map(props.shops.map(shop => [shop.id, shop])))
const shopSummary = computed(() => {
  const pending = props.shops.filter(shop => shop.approvalStatus === 'pending').length
  const enabled = props.shops.filter(shop => shop.approvalStatus === 'approved' && shop.status === 'enabled').length
  const disabled = props.shops.filter(shop => shop.approvalStatus === 'approved' && shop.status === 'disabled').length
  return [
    { label: '全部店铺', value: props.shops.length, tone: 'all' },
    { label: '待审核', value: pending, tone: 'pending' },
    { label: '已启用', value: enabled, tone: 'enabled' },
    { label: '已停用', value: disabled, tone: 'disabled' },
  ]
})

function matchesFilters(status: Status, ...values: string[]) {
  const { q, status: requiredStatus } = props.query
  return (requiredStatus === 'all' || status === requiredStatus)
    && values.some(value => value.toLocaleLowerCase().includes(q.toLocaleLowerCase()))
}

// 联调模式下优先采用后端过滤返回的 `matchingRecords`，离线原型模式下回退本地匹配（同时应用审核状态筛选）
const shopRows = computed(() => {
  const shops = props.matchingRecords?.shops ?? props.shops.filter(shop =>
    (approvalFilter.value === 'all' || shop.approvalStatus === approvalFilter.value)
    && matchesFilters(shop.status, shop.name, shop.id))
  return shops.map(shop => ({ shop, account: accountsByShop.value.get(shop.id) }))
})
const accountRows = computed(() => {
  if (isCustomerList.value) return props.customerPage?.accounts.map(account => ({ account, shop: undefined })) ?? []
  const rows = (props.matchingRecords?.accounts ?? props.accounts)
    .map(account => ({ account, shop: account.shopId ? shopsById.value.get(account.shopId) : undefined }))
  return props.matchingRecords
    ? rows
    : rows.filter(({ account, shop }) => matchesFilters(account.status, account.username, account.shopId ?? '', shop?.name ?? ''))
})
const resultCount = computed(() => isShopList.value ? shopRows.value.length : accountRows.value.length)

function shopBadge(shop: Shop): { tone: string; label: string } {
  if (shop.approvalStatus === 'pending') return { tone: 'pending', label: '待审核' }
  if (shop.approvalStatus === 'rejected') return { tone: 'rejected', label: '已驳回' }
  return shop.status === 'enabled' ? { tone: 'enabled', label: '启用' } : { tone: 'disabled', label: '停用' }
}

function submitSearch(status: StatusFilter = props.query.status, nextApproval: ApprovalFilter = approvalFilter.value) {
  emit('search', isShopList.value
    ? { q: searchText.value.trim(), status, approvalStatus: nextApproval }
    : { q: searchText.value.trim(), status })
}

function changeStatus(event: Event) {
  submitSearch((event.target as HTMLSelectElement).value as StatusFilter)
}

function changeApprovalStatus(event: Event) {
  submitSearch(props.query.status, (event.target as HTMLSelectElement).value as ApprovalFilter)
}

function clearSearch() {
  searchText.value = ''
  submitSearch('all', 'all')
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
        <select v-if="isShopList" class="filter-status" :value="approvalFilter" aria-label="按审核状态筛选" @change="changeApprovalStatus">
          <option value="all">全部审核状态</option>
          <option value="pending">待审核</option>
          <option value="approved">已通过</option>
          <option value="rejected">已驳回</option>
        </select>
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
        <p v-else-if="!isCustomerList || customerPageIndex === 0">{{ isCustomerList ? '顾客在 C 端注册后会显示在这里。' : '开通店铺或商家提交入驻申请后会显示在这里。' }}</p>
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
              <td><span :class="['status-pill', shopBadge(shop).tone]">{{ shopBadge(shop).label }}</span></td>
              <td>{{ shop.merchantUsername ?? account?.username ?? '—' }}</td>
              <td><time class="numeric" :datetime="shop.createdAt">{{ formatDate(shop.createdAt) }}</time></td>
              <td>
                <div class="table-actions">
                  <button type="button" class="text-button" :aria-label="`查看 ${shop.name}`" @click="emit('shop-detail', shop)">查看</button>
                  <template v-if="shop.approvalStatus === 'pending'">
                    <button type="button" class="text-button" :aria-label="`通过 ${shop.name}`" @click="emit('approve-shop', shop)">通过</button>
                    <button type="button" class="text-button danger-text" :aria-label="`驳回 ${shop.name}`" @click="emit('reject-shop', shop)">驳回</button>
                  </template>
                  <button
                    v-else-if="shop.approvalStatus === 'approved'"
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
                  <small v-if="shop.approvalStatus === 'pending'" class="entity-note">待审核</small>
                  <small v-else-if="shop.approvalStatus === 'rejected'" class="entity-note">已驳回</small>
                  <small v-else-if="shop.status === 'disabled'" class="entity-note">店铺已停用</small>
                </template>
                <span v-else-if="account.shopId">{{ account.shopId }}</span>
                <span v-else class="entity-note">未开店</span>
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
