<script setup lang="ts">
/**
 * B 端商家店铺入驻与审核状态页（MerchantOnboarding）：
 * - 未开店（approvalStatus === 'none'）：填写店铺名称与店铺编号提交开店申请；
 * - 审核中（approvalStatus === 'pending'）：展示申请信息，支持手动刷新审核状态（通过后无缝进入完整工作台）；
 * - 已驳回（approvalStatus === 'rejected'）：展示驳回原因，锁定店铺编号仅允许修改店铺名称后重新提交审核。
 */
import { computed, onMounted, shallowRef, watch } from 'vue'
import * as api from './live-api'

const { session, handleSessionError } = defineProps<{
  session: api.MerchantSession
  handleSessionError: (error: unknown) => Promise<boolean>
}>()
const emit = defineEmits<{ updated: [session: api.MerchantSession] }>()

const onboarding = shallowRef<api.MerchantOnboardingState>({
  username: session.username,
  approvalStatus: session.approvalStatus,
  shopId: session.tenantId,
  shopName: session.shopName,
  shopReady: session.shopReady,
  reviewReason: session.reviewReason,
  reviewedAt: null,
})

const shopId = shallowRef('')
const shopName = shallowRef(session.shopName ?? '')
const busy = shallowRef(false)
const refreshing = shallowRef(false)
const error = shallowRef('')
const fieldErrors = shallowRef<api.FieldErrors>()
const notice = shallowRef('')

const status = computed(() => onboarding.value.approvalStatus)
const formattedReviewedAt = computed(() => {
  const value = onboarding.value.reviewedAt
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(date.valueOf())
    ? value
    : new Intl.DateTimeFormat('sv-SE', {
      dateStyle: 'short',
      timeStyle: 'short',
      hourCycle: 'h23',
      timeZone: 'Asia/Shanghai',
    }).format(date)
})

watch(() => session, next => {
  onboarding.value = {
    username: next.username,
    approvalStatus: next.approvalStatus,
    shopId: next.tenantId,
    shopName: next.shopName,
    shopReady: next.shopReady,
    reviewReason: next.reviewReason,
    reviewedAt: onboarding.value.shopId === next.tenantId ? onboarding.value.reviewedAt : null,
  }
  if (next.approvalStatus === 'rejected' && next.shopName && !shopName.value) {
    shopName.value = next.shopName
  }
})

async function syncOnboarding(announce = false) {
  if (refreshing.value) return
  refreshing.value = true
  error.value = ''
  if (announce) notice.value = ''
  try {
    const [latestSession, latestState] = await Promise.all([
      api.getMerchantSession(),
      api.loadOnboarding(session),
    ])
    onboarding.value = latestState
    if (latestState.approvalStatus === 'rejected' && latestState.shopName) {
      shopName.value = latestState.shopName
    }
    if (latestSession) {
      emit('updated', latestSession)
      if (announce && !latestSession.shopReady) {
        notice.value = latestSession.approvalStatus === 'pending'
          ? '审核仍在进行中，请稍后再试。'
          : latestSession.approvalStatus === 'rejected'
            ? '审核状态已更新：申请已被驳回，请查看驳回原因。'
            : '状态已刷新。'
      }
    }
  } catch (cause) {
    if (await handleSessionError(cause)) return
    error.value = cause instanceof Error ? cause.message : '暂时无法刷新入驻状态，请重试。'
  } finally {
    refreshing.value = false
  }
}

async function submitApplication() {
  if (busy.value) return
  error.value = ''
  fieldErrors.value = undefined
  notice.value = ''
  const trimmedName = shopName.value.trim()
  const trimmedId = shopId.value.trim().toLowerCase()
  if (!trimmedName) {
    fieldErrors.value = { shopName: '请输入店铺名称。' }
    return
  }
  if (!trimmedId) {
    fieldErrors.value = { shopId: '请输入店铺编号。' }
    return
  }
  busy.value = true
  try {
    const state = await api.applyShop(session, trimmedId, trimmedName)
    onboarding.value = state
    const fresh = await api.getMerchantSession()
    if (fresh) emit('updated', fresh)
    notice.value = '开店申请已提交，正在等待平台审核。'
  } catch (cause) {
    if (await handleSessionError(cause)) return
    if (cause instanceof api.LiveRequestError) {
      fieldErrors.value = cause.fieldErrors
      error.value = cause.message
    } else {
      error.value = '提交开店申请失败，请重试。'
    }
  } finally {
    busy.value = false
  }
}

async function submitResubmission() {
  if (busy.value) return
  error.value = ''
  fieldErrors.value = undefined
  notice.value = ''
  const trimmedName = shopName.value.trim()
  if (!trimmedName) {
    fieldErrors.value = { shopName: '请输入店铺名称。' }
    return
  }
  busy.value = true
  try {
    const state = await api.resubmitShop(session, trimmedName)
    onboarding.value = state
    const fresh = await api.getMerchantSession()
    if (fresh) emit('updated', fresh)
    notice.value = '已重新提交开店申请，请等待平台审核。'
  } catch (cause) {
    if (await handleSessionError(cause)) return
    if (cause instanceof api.LiveRequestError) {
      fieldErrors.value = cause.fieldErrors
      error.value = cause.message
    } else {
      error.value = '重新提交失败，请重试。'
    }
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  void syncOnboarding(false)
})
</script>

<template>
  <section class="onboarding-panel" aria-labelledby="onboarding-title">
    <header class="onboarding-header">
      <div>
        <span :class="['onboarding-badge', status]">
          {{ status === 'pending' ? '审核中' : status === 'rejected' ? '已驳回' : '未开店' }}
        </span>
        <h1 id="onboarding-title">
          {{ status === 'pending' ? '店铺入驻审核中' : status === 'rejected' ? '开店申请已被驳回' : '申请开通店铺' }}
        </h1>
        <p class="onboarding-subtitle">
          当前商家账号 <strong>{{ onboarding.username }}</strong>
        </p>
      </div>
      <button v-if="status !== 'none'" type="button" class="button secondary" :disabled="refreshing || busy" @click="syncOnboarding(true)">
        {{ refreshing ? '正在刷新…' : '刷新审核状态' }}
      </button>
    </header>

    <p v-if="notice" class="onboarding-notice" role="status">{{ notice }}</p>
    <p v-if="error" class="onboarding-error" role="alert">{{ error }}</p>

    <template v-if="status === 'none'">
      <p class="onboarding-copy">
        提交店铺名称与公开店铺编号后，申请将进入平台审核队列。审核通过前暂不可使用商品、订单、售后与客服功能。
      </p>
      <form class="onboarding-form" :aria-busy="busy" @submit.prevent="submitApplication">
        <label>
          店铺名称
          <input v-model="shopName" name="shopName" required maxlength="50" :disabled="busy" placeholder="例如 测试小店" />
          <small v-if="fieldErrors?.shopName" class="onboarding-field-error">{{ fieldErrors.shopName }}</small>
          <small v-else>展示给顾客的店铺名称，最多 50 个字符。</small>
        </label>
        <label>
          店铺编号
          <input v-model="shopId" name="shopId" required maxlength="32" autocapitalize="off" spellcheck="false" :disabled="busy" placeholder="例如 test-shop" />
          <small v-if="fieldErrors?.shopId" class="onboarding-field-error">{{ fieldErrors.shopId }}</small>
          <small v-else>1–32 位小写字母、数字或连字符，首尾须为字母或数字，提交后不可修改。</small>
        </label>
        <div class="onboarding-actions">
          <button type="submit" class="button primary" :disabled="busy">{{ busy ? '正在提交…' : '提交开店申请' }}</button>
        </div>
      </form>
    </template>

    <template v-else-if="status === 'pending'">
      <p class="onboarding-copy">
        您的店铺申请已提交，平台管理员审核通过后将自动启用店铺，届时点击「刷新审核状态」或刷新页面即可直接进入商家工作台。
      </p>
      <dl class="onboarding-summary">
        <div><dt>店铺名称</dt><dd>{{ onboarding.shopName }}</dd></div>
        <div><dt>店铺编号</dt><dd class="numeric">{{ onboarding.shopId }}</dd></div>
        <div><dt>审核状态</dt><dd>待平台管理员审核</dd></div>
      </dl>
    </template>

    <template v-else-if="status === 'rejected'">
      <div class="onboarding-rejection" role="alert">
        <strong>驳回原因</strong>
        <p>{{ onboarding.reviewReason || '平台管理员未填写具体原因。' }}</p>
        <small v-if="formattedReviewedAt">审核时间：{{ formattedReviewedAt }}</small>
      </div>
      <p class="onboarding-copy">
        请根据驳回原因修改店铺名称后重新提交审核。店铺编号固定不可修改。
      </p>
      <form class="onboarding-form" :aria-busy="busy" @submit.prevent="submitResubmission">
        <label>
          店铺编号（不可修改）
          <input :value="onboarding.shopId ?? ''" readonly disabled class="numeric" />
        </label>
        <label>
          店铺名称
          <input v-model="shopName" name="shopName" required maxlength="50" :disabled="busy" placeholder="修改后的店铺名称" />
          <small v-if="fieldErrors?.shopName" class="onboarding-field-error">{{ fieldErrors.shopName }}</small>
        </label>
        <div class="onboarding-actions">
          <button type="submit" class="button primary" :disabled="busy">{{ busy ? '正在重新提交…' : '修改并重新提交审核' }}</button>
        </div>
      </form>
    </template>
  </section>
</template>

<style scoped>
.onboarding-panel {
  max-width: 640px;
  margin: clamp(18px, 5vh, 52px) auto 0;
  padding: clamp(22px, 4vw, 38px);
  border: 1px solid var(--line);
  border-radius: 12px;
  background: var(--surface);
}
.onboarding-header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.onboarding-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 700;
  margin-bottom: 8px;
}
.onboarding-badge.none { color: #244882; background: #eaf2ff; border: 1px solid #c9dcfa; }
.onboarding-badge.pending { color: #8a4f0e; background: #fff5e3; border: 1px solid #edd4a8; }
.onboarding-badge.rejected { color: #a13839; background: #fff1f1; border: 1px solid #f0c4c4; }
.onboarding-header h1 { font-size: clamp(22px, 3.2vw, 28px); line-height: 1.3; }
.onboarding-subtitle { margin-top: 4px; color: var(--muted); font-size: 14px; }
.onboarding-copy { margin: 0 0 18px; color: var(--muted); font-size: 14px; }
.onboarding-notice {
  margin-bottom: 14px;
  padding: 10px 12px;
  border: 1px solid #c9daef;
  border-radius: 8px;
  color: #24457a;
  background: #f4f8ff;
  font-size: 14px;
}
.onboarding-error {
  margin-bottom: 14px;
  padding: 10px 12px;
  border: 1px solid #f0c4c4;
  border-radius: 8px;
  color: var(--danger);
  background: #fff4f4;
  font-size: 14px;
}
.onboarding-rejection {
  margin-bottom: 16px;
  padding: 12px 14px;
  border: 1px solid #f0c4c4;
  border-left: 3px solid var(--danger);
  border-radius: 8px;
  background: #fff7f7;
  color: #6b2224;
}
.onboarding-rejection strong { display: block; margin-bottom: 4px; }
.onboarding-rejection p { margin: 0; overflow-wrap: anywhere; }
.onboarding-rejection small { display: block; margin-top: 6px; color: #8b4a4c; }
.onboarding-summary {
  display: grid;
  gap: 0;
  margin: 0;
  border: 1px solid var(--line);
  border-radius: 8px;
  overflow: hidden;
}
.onboarding-summary > div {
  display: grid;
  grid-template-columns: 96px minmax(0, 1fr);
  gap: 10px;
  padding: 12px 14px;
  border-top: 1px solid var(--line);
}
.onboarding-summary > div:first-child { border-top: 0; }
.onboarding-summary dt { color: var(--muted); font-size: 13px; }
.onboarding-summary dd { margin: 0; font-weight: 600; overflow-wrap: anywhere; }
.onboarding-form { display: grid; gap: 14px; }
.onboarding-form label { display: grid; gap: 5px; font-size: 14px; font-weight: 650; }
.onboarding-form input {
  min-width: 0;
  min-height: 40px;
  padding: 8px 10px;
  border: 1px solid #ccd9eb;
  border-radius: 6px;
  color: var(--ink);
  background: #fff;
  font-size: 16px;
  font-weight: 450;
}
.onboarding-form input:disabled { background: #f3f6fb; color: var(--muted); }
.onboarding-form small { color: var(--muted); font-size: 12px; font-weight: 450; }
.onboarding-field-error { color: var(--danger) !important; font-weight: 600 !important; }
.onboarding-actions { display: flex; gap: 10px; margin-top: 4px; }
</style>
