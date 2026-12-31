<script setup lang="ts">
/**
 * A 端原型预览模式下的跨端交接模拟页（PlatformHandoff）：
 * 在未连接真实后端的独立原型中，根据店铺启用状态、商家账号状态与 `mustChangePassword` 标记，
 * 直观预览 B 端商家登录门禁表现或 C 端公开店铺可见性及对应的正式联调入口路径。
 */
import { computed } from 'vue'
import type { MerchantAccount, Shop } from './model'
import { shopDetailHref, type PreviewKind } from './navigation'

const { kind, shop, account } = defineProps<{ kind: PreviewKind; shop: Shop; account?: MerchantAccount }>()
const merchant = computed(() => kind === 'merchant-preview')
const availability = computed(() => {
  if (shop.approvalStatus === 'pending') return merchant.value ? '店铺申请审核中，登录后仅显示入驻进度页' : '店铺尚未通过审核，C 端不可见'
  if (shop.approvalStatus === 'rejected') return merchant.value ? '店铺申请已被驳回，登录后可查看原因并重提' : '店铺申请已被驳回，C 端不可见'
  if (shop.status === 'disabled') return merchant.value ? '店铺已停用，暂时无法登录' : '店铺暂不可用'
  if (!merchant.value) return '店铺可访问'
  if (account?.status !== 'enabled') return '账号已停用，暂时无法登录'
  return account.mustChangePassword ? '可登录，登录后需先修改临时密码' : '可登录并管理本店商品'
})
const entry = computed(() => merchant.value ? '/live.html' : `/index.html#shop/${shop.id}`)
</script>

<template>
  <a class="back-link" :href="shopDetailHref(shop.id)"><span aria-hidden="true">‹</span> 返回店铺详情</a>
  <div class="page-heading">
    <div><h1>{{ merchant ? 'B 端登录预览' : 'C 端店铺预览' }}</h1><p>{{ shop.name }}</p></div>
  </div>
  <section class="panel detail-panel handoff-preview">
    <div class="panel-heading"><h2>{{ availability }}</h2></div>
    <dl class="detail-list">
      <div v-if="merchant && account"><dt>商家账号</dt><dd>{{ account.username }}</dd></div>
      <div><dt>联调入口</dt><dd><code>{{ entry }}</code></dd></div>
    </dl>
    <p class="change-note">{{ merchant ? '预览根据店铺和账号状态展示登录结果。真实登录和首登改密将在联调时接入。' : '预览根据店铺状态展示公开可见性。真实商品目录将在联调时接入。' }}</p>
  </section>
</template>
