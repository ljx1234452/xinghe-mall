<script setup lang="ts">
/**
 * 商家新窗口预览模式顶部常驻横幅：
 * 高对比度标识当前处于“商家预览模式”，展示店铺名、预览类型（店铺预览/单品预览）与上下架状态，
 * 并提供返回商家工作台、去编辑商品、打开真实 C 端页（仅已上架）与关闭预览页操作。
 */
import { shallowRef } from 'vue'

defineProps<{
  shopName: string
  kind: 'shop' | 'product'
  published?: boolean
  workbenchHref: string
  editHref?: string
  liveCustomerHref?: string
}>()

const closeHint = shallowRef(false)

function closePreview() {
  window.close()
  window.setTimeout(() => {
    closeHint.value = true
  }, 150)
}
</script>

<template>
  <aside class="preview-banner" role="region" aria-label="商家预览模式提示">
    <div class="preview-banner-inner">
      <div class="preview-banner-meta">
        <span class="preview-pill">商家预览模式</span>
        <strong class="preview-shop">{{ shopName }}</strong>
        <span class="preview-kind">{{ kind === 'product' ? '单品预览' : '店铺预览' }}</span>
        <span v-if="kind === 'product' && published === false" class="preview-state draft">未上架草稿，仅本店商家可见</span>
        <span v-else-if="kind === 'product' && published === true" class="preview-state live">已上架，顾客可见</span>
        <span v-else-if="kind === 'shop'" class="preview-state">仅展示已上架商品 · 购买与客服按钮已禁用</span>
      </div>

      <div class="preview-banner-actions">
        <a class="preview-btn" :href="workbenchHref">返回商家工作台</a>
        <a v-if="editHref" class="preview-btn" :href="editHref">去编辑商品</a>
        <a v-if="liveCustomerHref" class="preview-btn accent" :href="liveCustomerHref">打开真实 C 端页</a>
        <button type="button" class="preview-btn" @click="closePreview">关闭预览页</button>
      </div>
    </div>
    <p v-if="closeHint" class="preview-close-hint" role="status">
      浏览器限制脚本关闭当前标签页，请手动关闭本标签页或点击「返回商家工作台」。
    </p>
  </aside>
</template>

<style scoped>
.preview-banner {
  position: sticky;
  z-index: 9;
  top: 0;
  border-bottom: 1px solid #d7a645;
  background: linear-gradient(90deg, #1d2c48 0%, #24395f 100%);
  color: #f8fafc;
}

.preview-banner-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 16px;
  max-width: var(--customer-width, 1232px);
  min-height: 50px;
  margin-inline: auto;
  padding: 8px var(--customer-gutter, 24px);
}

.preview-banner-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px 10px;
  min-width: 0;
  font-size: 13px;
}

.preview-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background: #f5b942;
  color: #1c2434;
  font-size: 12px;
  font-weight: 760;
  white-space: nowrap;
}

.preview-shop {
  font-size: 14px;
  font-weight: 700;
  color: #fff;
}

.preview-kind {
  padding: 2px 7px;
  border-radius: 5px;
  background: #ffffff1f;
  color: #e6eefc;
  font-size: 12px;
  font-weight: 600;
}

.preview-state {
  color: #d6e2f5;
  font-size: 12px;
}

.preview-state.draft {
  padding: 2px 8px;
  border-radius: 5px;
  background: #5a3813;
  color: #ffdf9e;
  font-weight: 650;
}

.preview-state.live {
  padding: 2px 8px;
  border-radius: 5px;
  background: #174c34;
  color: #b8f2d1;
  font-weight: 650;
}

.preview-banner-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.preview-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 32px;
  padding: 4px 10px;
  border: 1px solid #ffffff3b;
  border-radius: 6px;
  background: #ffffff14;
  color: #fff;
  font-size: 12px;
  font-weight: 620;
  text-decoration: none;
  white-space: nowrap;
}

.preview-btn:hover {
  border-color: #ffffff78;
  background: #ffffff29;
}

.preview-btn.accent {
  border-color: #82aef7;
  background: #2f65cb;
}

.preview-btn.accent:hover {
  background: #2452aa;
}

.preview-close-hint {
  max-width: var(--customer-width, 1232px);
  margin: 0 auto;
  padding: 0 var(--customer-gutter, 24px) 8px;
  color: #ffdf9e;
  font-size: 12px;
}
</style>
