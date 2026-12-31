<script setup lang="ts">
/**
 * 顾客端统一顶栏导航组件。
 * - 独立 C 端商城模式（`index.html` 与 `orders.html`）：展示品牌入口、「商城首页」「全部店铺」、全站搜索框，
 *   以及个人中心导航（我的订单 / 购物车 / 地址簿 / 带实时未读角标的消息）；
 * - 商家新窗口预览模式（`previewMode = true`）：隐藏个人中心导航、禁止挂载 `CustomerMessagesLink` 防止 401/轮询，
 *   并隐藏商城首页/全部店铺与全站搜索，避免进入无 `targetShopId` 的未定义状态；
 * - 离线原型模式（`MODE === 'prototype'`）：保持极简店铺导航，不触发跨页跳转。
 */
import { computed, shallowRef, watch } from 'vue'
import CustomerMessagesLink from './CustomerMessagesLink.vue'
import './customer-shell.css'

const props = withDefaults(defineProps<{
  storeHref: string
  homeHref?: string
  shopsHref?: string
  mallBase?: string
  customerPages?: string
  current?: 'home' | 'shops' | 'search' | 'store' | 'orders' | 'cart' | 'addresses' | 'messages'
  messagesEnabled?: boolean
  previewMode?: boolean
  searchKeyword?: string
}>(), {
  messagesEnabled: true,
  previewMode: false,
  searchKeyword: '',
})

const emit = defineEmits<{
  search: [keyword: string]
}>()

const isPrototype = import.meta.env.MODE === 'prototype'
const showMallNav = computed(() => !props.previewMode && !isPrototype && (Boolean(props.homeHref) || Boolean(props.mallBase)))
const resolvedHomeHref = computed(() => props.homeHref ?? (props.mallBase ? `${props.mallBase}#home` : props.storeHref))
const resolvedShopsHref = computed(() => props.shopsHref ?? (props.mallBase ? `${props.mallBase}#shops` : undefined))
const brandHref = computed(() => showMallNav.value ? resolvedHomeHref.value : props.storeHref)

const queryText = shallowRef(props.searchKeyword)
watch(() => props.searchKeyword, value => { queryText.value = value })

function submitSearch() {
  const keyword = queryText.value.trim()
  if (props.mallBase) {
    const params = new URLSearchParams()
    if (keyword) params.set('q', keyword)
    window.location.href = `${props.mallBase}#search${params.size ? '?' + params : ''}`
    return
  }
  emit('search', keyword)
}
</script>

<template>
  <header class="customer-header" :class="{ 'customer-header-mall': showMallNav }">
    <div class="customer-header-inner">
      <a class="customer-brand" :href="brandHref">
        <span class="customer-brand-mark" aria-hidden="true">星</span>
        <span>星河商城</span>
      </a>

      <form v-if="showMallNav" class="customer-search" role="search" aria-label="全站商品搜索" @submit.prevent="submitSearch">
        <input
          v-model="queryText"
          type="search"
          maxlength="80"
          placeholder="搜索全站商品或店铺…"
          aria-label="搜索全站商品或店铺"
        />
        <button type="submit" aria-label="提交搜索">搜索</button>
      </form>

      <nav
        class="customer-nav"
        aria-label="顾客导航"
        :class="{
          'customer-nav-preview': previewMode || customerPages === undefined,
          'customer-nav-mall': showMallNav && customerPages !== undefined,
        }"
      >
        <template v-if="previewMode">
          <a :href="storeHref" :aria-current="current === 'store' ? 'page' : undefined">当前预览店铺</a>
        </template>
        <template v-else-if="showMallNav">
          <a :href="resolvedHomeHref" :aria-current="current === 'home' ? 'page' : undefined">商城首页</a>
          <a v-if="resolvedShopsHref" :href="resolvedShopsHref" :aria-current="current === 'shops' ? 'page' : undefined">全部店铺</a>
          <template v-if="customerPages !== undefined">
            <a :href="customerPages + '#orders'" :aria-current="current === 'orders' ? 'page' : undefined">我的订单</a>
            <a :href="customerPages + '#cart'" :aria-current="current === 'cart' ? 'page' : undefined">购物车</a>
            <a :href="customerPages + '#addresses'" :aria-current="current === 'addresses' ? 'page' : undefined">地址簿</a>
            <CustomerMessagesLink :active="current === 'messages'" :enabled="messagesEnabled" />
          </template>
        </template>
        <template v-else>
          <a :href="storeHref" :aria-current="current === 'store' ? 'page' : undefined">返回店铺</a>
          <template v-if="customerPages !== undefined">
            <a :href="customerPages + '#orders'" :aria-current="current === 'orders' ? 'page' : undefined">我的订单</a>
            <a :href="customerPages + '#cart'" :aria-current="current === 'cart' ? 'page' : undefined">购物车</a>
            <a :href="customerPages + '#addresses'" :aria-current="current === 'addresses' ? 'page' : undefined">地址簿</a>
            <CustomerMessagesLink :active="current === 'messages'" :enabled="messagesEnabled" />
          </template>
        </template>
      </nav>

      <div class="customer-header-actions"><slot /></div>
    </div>
  </header>
</template>
