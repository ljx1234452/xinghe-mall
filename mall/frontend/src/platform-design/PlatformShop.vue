<script setup lang="ts">
/**
 * A 端店铺详情与审计视图（PlatformShop）：
 * 集中展示店铺基础档案、B/C 端跳转入口、最近一次启停状态变更审计信息（操作类型、时间、操作管理员及原因），
 * 以及所属商家账号列表（含账号启停状态与首次登录待改密提示），并提供改名与启停操作入口。
 */
import { formatDate, type MerchantAccount, type Shop } from './model'
import { liveMerchantHref, liveShopHref, previewHref } from './navigation'

defineProps<{ shop: Shop; accounts: MerchantAccount[]; live: boolean }>()
defineEmits<{ rename: []; status: [] }>()
</script>

<template>
  <a href="#shops" class="back-link"><span aria-hidden="true">‹</span> 返回店铺列表</a>
  <div class="page-heading">
    <div>
      <h1>{{ shop.name }}</h1>
      <p>店铺详情</p>
    </div>
    <div class="section-actions">
      <button type="button" class="button secondary" @click="$emit('rename')">修改店名</button>
      <button type="button" class="button" :class="shop.status === 'enabled' ? 'danger-outline' : 'primary'" @click="$emit('status')">
        {{ shop.status === 'enabled' ? '停用店铺' : '恢复店铺' }}
      </button>
    </div>
  </div>

  <div class="detail-grid">
    <section class="panel detail-panel" aria-labelledby="shop-info-title">
      <div class="panel-heading"><h2 id="shop-info-title">店铺信息</h2></div>
      <dl class="detail-list">
        <div><dt>店铺名称</dt><dd>{{ shop.name }}</dd></div>
        <div><dt>公开编号</dt><dd class="numeric">{{ shop.id }}</dd></div>
        <div><dt>营业状态</dt><dd><span class="status-pill" :class="shop.status">{{ shop.status === 'enabled' ? '启用' : '停用' }}</span></dd></div>
        <div><dt>创建时间</dt><dd class="numeric">{{ formatDate(shop.createdAt) }}</dd></div>
        <div><dt>B 端入口</dt><dd><a class="text-link" :href="live ? liveMerchantHref : previewHref('merchant-preview', shop.id)" :target="live ? '_blank' : undefined" rel="noopener">{{ live ? '打开商家登录' : '查看登录预览' }}</a></dd></div>
        <div><dt>C 端店铺</dt><dd><a class="text-link" :href="live ? liveShopHref(shop.id) : previewHref('shop-preview', shop.id)" :target="live ? '_blank' : undefined" rel="noopener">{{ live ? '打开顾客店铺' : '查看店铺预览' }}</a></dd></div>
      </dl>
    </section>
    <section class="panel detail-panel" aria-labelledby="shop-status-title">
      <div class="panel-heading"><h2 id="shop-status-title">最近一次状态变更</h2></div>
      <dl v-if="shop.lastChange" class="detail-list">
        <div><dt>操作</dt><dd>{{ shop.lastChange.status === 'disabled' ? '停用店铺' : '恢复店铺' }}</dd></div>
        <div><dt>操作时间</dt><dd class="numeric">{{ formatDate(shop.lastChange.at) }}</dd></div>
        <div><dt>操作者</dt><dd>{{ shop.lastChange.operator }}</dd></div>
        <div><dt>原因</dt><dd>{{ shop.lastChange.reason }}</dd></div>
      </dl>
      <p v-else class="change-note">暂无状态变更记录。</p>
    </section>
    <section class="panel detail-panel member-panel" aria-labelledby="shop-account-title">
      <div class="panel-heading">
        <h2 id="shop-account-title">关联商家账号</h2>
        <a class="text-link" href="#accounts">管理商家账号</a>
      </div>
      <ul v-if="accounts.length" class="detail-account">
        <li v-for="account in accounts" :key="account.username">
          <strong>{{ account.username }}</strong>
          <span class="status-pill" :class="account.status">{{ account.status === 'enabled' ? '启用' : '停用' }}</span>
          <span v-if="account.mustChangePassword" class="entity-note">待改密</span>
        </li>
      </ul>
      <p v-else class="change-note">暂无关联账号。</p>
      <p v-if="shop.status === 'disabled'" class="change-note">店铺已停用。关联账号暂时无法登录或管理商品。</p>
    </section>
  </div>
</template>
