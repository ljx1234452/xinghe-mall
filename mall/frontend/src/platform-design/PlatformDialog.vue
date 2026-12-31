<script lang="ts">
import type { CustomerAccount, MerchantAccount, Shop } from './model'

export type PlatformAction = { kind: 'open' }
  | { kind: 'rename' | 'shop-status' | 'approve' | 'reject'; shop: Shop }
  | { kind: 'account-status' | 'reset'; account: MerchantAccount | CustomerAccount }
</script>

<script setup lang="ts">
/**
 * A 端平台管理操作统一模态框（PlatformDialog）：
 * 承载五类平台管控写操作：
 * 1. `open`（开通店铺）：录入店铺名、固定公开编号与首个商家账号，成功后单次展示生成的临时密码及 B/C 端交接入口；
 * 2. `rename`（修改店名）：更新显示名称，保持公开编号与历史链接不变；
 * 3. `shop-status`（停用/恢复店铺）：停用采用“填写停用原因 -> 二次确认影响范围（`confirmDisable`）”两步防误触流程；
 * 4. `account-status`（停用/恢复商家或顾客账号）：展示对应端会话与店铺可见性影响说明后执行切换；
 * 5. `reset`（重置密码）：使旧密码与在途会话立即失效，单次展示新临时密码（商家首登须改密）或顾客新密码。
 */
import { computed, nextTick, onMounted, onUnmounted, reactive, shallowRef, useTemplateRef, watch } from 'vue'
import { DesignError, type OpenShopInput } from './model'
import { liveMerchantHref, liveShopHref, previewHref, shopDetailHref } from './navigation'
import type { PlatformWriter } from './platform-api'

const { action, writer, checkWrite, live } = defineProps<{
  action: PlatformAction
  writer: PlatformWriter
  checkWrite: () => void
  live: boolean
}>()
const emit = defineEmits<{ close: []; committed: [message: string]; failed: [error: unknown] }>()

const dialog = useTemplateRef<HTMLDialogElement>('dialog')
const focusNext = useTemplateRef<HTMLElement>('focusNext')
const passwordField = useTemplateRef<HTMLInputElement>('passwordField')
const input = reactive<OpenShopInput>({ name: 'shop' in action ? action.shop.name : '', id: '', username: '' })
const reason = shallowRef('')
const confirmDisable = shallowRef(false)
const error = shallowRef('')
const field = shallowRef<keyof OpenShopInput>()
const credential = shallowRef<{ username: string; password: string; shopId?: string }>()
const copyNote = shallowRef('')
const pending = shallowRef(false)
let active = true
// 开店或重置密码生成一次性凭证期间，锁定 Esc 取消与浏览器刷新关闭（beforeunload），防止管理员未复制临时密码即误关窗口
const retainHandoff = computed(() => (action.kind === 'open' || action.kind === 'reset')
  && (pending.value || credential.value !== undefined))

defineExpose({ retainHandoff })

watch(retainHandoff, (retaining, _, onCleanup) => {
  if (!retaining) return
  window.addEventListener('beforeunload', confirmLeave)
  onCleanup(() => window.removeEventListener('beforeunload', confirmLeave))
}, { flush: 'sync' })

function confirmLeave(event: BeforeUnloadEvent) {
  event.preventDefault()
  event.returnValue = ''
}

const disabling = computed(() => 'shop' in action ? action.shop.status === 'enabled' : 'account' in action && action.account.status === 'enabled')
const customerAction = computed(() => 'account' in action && 'id' in action.account)
const accountLabel = computed(() => customerAction.value ? '顾客账号' : '商家账号')
const passwordLabel = computed(() => customerAction.value ? '新密码' : '临时密码')
const verb = computed(() => disabling.value ? '停用' : '恢复')
const title = computed(() => {
  if (credential.value) return credential.value.shopId ? '店铺已开通' : customerAction.value ? '顾客密码已重置' : '临时密码已重置'
  switch (action.kind) {
    case 'open': return '开通店铺'
    case 'rename': return '修改店名'
    case 'approve': return '通过店铺审核'
    case 'reject': return '驳回店铺申请'
    case 'shop-status': return `${confirmDisable.value ? '确认' : ''}${verb.value}店铺`
    case 'account-status': return verb.value + accountLabel.value
    case 'reset': return customerAction.value ? '重置顾客密码' : '重置初始密码'
  }
})

const submitLabel = computed(() => {
  switch (action.kind) {
    case 'open': return '确认开通'
    case 'rename': return '保存店名'
    case 'approve': return '确认通过'
    case 'reject': return '确认驳回'
    case 'shop-status': return disabling.value && !confirmDisable.value ? '继续' : `确认${verb.value}`
    case 'account-status': return `确认${verb.value}`
    case 'reset': return '确认重置'
  }
})
const dangerous = computed(() => action.kind === 'reset' || action.kind === 'reject'
  || (action.kind === 'account-status' && disabling.value)
  || (action.kind === 'shop-status' && confirmDisable.value))

onMounted(() => dialog.value?.showModal())
onUnmounted(() => { active = false })

function close() {
  if (pending.value) return
  credential.value = undefined
  dialog.value?.close()
}

function followHandoff() {
  if (!live) close()
}

function preventCancel(event: Event) {
  if (pending.value || retainHandoff.value) event.preventDefault()
}

function reviseReason() {
  confirmDisable.value = false
  error.value = ''
  void nextTick(() => dialog.value?.querySelector('textarea')?.focus())
}

function clearFieldError(editedField: keyof OpenShopInput) {
  if (field.value !== editedField) return
  field.value = undefined
  error.value = ''
}

/** 提交当前管控动作：停用店铺首次提交先校验原因并转入二次确认态；开店与重置密码成功后留在凭证展示视图，其余操作成功后直接关闭 */
async function commit() {
  if (pending.value) return
  error.value = ''
  field.value = undefined
  if (action.kind === 'reject' && !reason.value.trim()) {
    error.value = '请填写驳回原因。'
    dialog.value?.querySelector('textarea')?.focus()
    return
  }
  if (action.kind === 'shop-status' && disabling.value && !confirmDisable.value) {
    if (!reason.value.trim()) {
      error.value = '请填写停用原因。'
      dialog.value?.querySelector('textarea')?.focus()
      return
    }
    confirmDisable.value = true
    void nextTick(() => focusNext.value?.focus())
    return
  }

  let message: string
  pending.value = true
  try {
    checkWrite()
    switch (action.kind) {
      case 'open': {
        const { shop, account, temporaryPassword } = await writer.openShop({ ...input })
        credential.value = { username: account.username, password: temporaryPassword, shopId: shop.id }
        message = `已开通${shop.name}。`
        break
      }
      case 'rename':
        await writer.renameShop(action.shop.id, input.name)
        message = '店名已更新。'
        break
      case 'approve':
        await writer.approveShop(action.shop.id)
        message = `已通过${action.shop.name}的入驻审核并启用店铺。`
        break
      case 'reject':
        await writer.rejectShop(action.shop.id, reason.value.trim())
        message = `已驳回${action.shop.name}的开店申请。`
        break
      case 'shop-status':
        await writer.changeShopStatus(action.shop.id, disabling.value ? 'disabled' : 'enabled', reason.value)
        message = `已${verb.value}${action.shop.name}。`
        break
      case 'account-status':
        await writer.changeAccountStatus(action.account, disabling.value ? 'disabled' : 'enabled')
        message = `已${verb.value}账号 ${action.account.username}。`
        break
      case 'reset': {
        const password = await writer.resetAccountPassword(action.account)
        credential.value = { username: action.account.username, password }
        message = `已重置账号 ${action.account.username} 的${customerAction.value ? '密码' : '初始密码'}。`
        break
      }
    }
  } catch (cause) {
    if (!active) return
    emit('failed', cause)
    error.value = cause instanceof DesignError ? cause.message : '保存失败，请重试。'
    field.value = cause instanceof DesignError ? cause.field : undefined
    const currentField = field.value
    if (currentField) void nextTick(() => dialog.value?.querySelector<HTMLInputElement>(`[name="${currentField}"]`)?.focus())
    return
  } finally {
    pending.value = false
  }

  if (!active) return
  emit('committed', message)
  if (credential.value) void nextTick(() => focusNext.value?.focus())
  else close()
}

async function copyPassword() {
  const password = credential.value?.password
  if (!password) return
  try {
    await navigator.clipboard.writeText(password)
    copyNote.value = `已复制${passwordLabel.value}。`
  } catch {
    passwordField.value?.focus()
    passwordField.value?.select()
    copyNote.value = `已选中${passwordLabel.value}，请按 Ctrl+C 复制。`
  }
}
</script>

<template>
  <dialog ref="dialog" class="platform-dialog" aria-labelledby="platform-dialog-title" @close="emit('close')" @cancel="preventCancel">
    <div class="dialog-heading">
      <h2 id="platform-dialog-title" ref="focusNext" tabindex="-1">{{ title }}</h2>
    </div>

    <template v-if="credential">
      <div class="dialog-content">
        <p v-if="customerAction" class="impact-box info">新密码仅在当前窗口显示，请私下交给顾客。账号启用后，顾客可在 C 端用新密码登录。</p>
        <p v-else class="impact-box info">临时密码仅在当前窗口显示。请交给商家，商家下次登录时需先改密。</p>
        <div class="credential-box">
          <div class="credential-row"><span>{{ accountLabel }}</span><strong>{{ credential.username }}</strong></div>
          <div class="credential-row">
            <label for="temporary-password">{{ passwordLabel }}</label>
            <input id="temporary-password" ref="passwordField" :value="credential.password" readonly autocomplete="off" spellcheck="false" />
            <button type="button" class="button secondary" @click="copyPassword">复制</button>
          </div>
        </div>
        <p v-if="copyNote" class="copy-note" role="status">{{ copyNote }}</p>
        <div v-if="credential.shopId" class="handoff-links">
          <a class="text-link" :href="live ? liveMerchantHref : previewHref('merchant-preview', credential.shopId)" :target="live ? '_blank' : undefined" rel="noopener" @click="followHandoff">{{ live ? 'B 端登录入口' : 'B 端登录预览' }}</a>
          <a class="text-link" :href="live ? liveShopHref(credential.shopId) : previewHref('shop-preview', credential.shopId)" :target="live ? '_blank' : undefined" rel="noopener" @click="followHandoff">{{ live ? 'C 端店铺链接' : 'C 端店铺预览' }}</a>
        </div>
      </div>
      <div class="dialog-actions">
        <a v-if="credential.shopId" class="button secondary" :href="shopDetailHref(credential.shopId)" @click="close">查看店铺详情</a>
        <button type="button" class="button primary" @click="close">完成</button>
      </div>
    </template>

    <form v-else :aria-busy="pending" @submit.prevent="commit">
      <div class="dialog-content">
        <template v-if="action.kind === 'open'">
          <fieldset class="form-section">
            <legend>店铺信息</legend>
            <label class="field">店铺名称
              <input v-model="input.name" name="name" required maxlength="50" :readonly="pending" autofocus :aria-invalid="field === 'name' || undefined" :aria-describedby="field === 'name' ? 'dialog-error' : undefined" placeholder="例如 云栖生活" @input="clearFieldError('name')" />
            </label>
            <label class="field"><span id="shop-id-label">公开编号</span>
              <input v-model="input.id" name="id" aria-labelledby="shop-id-label" required maxlength="32" :readonly="pending" autocapitalize="off" spellcheck="false" :aria-invalid="field === 'id' || undefined" :aria-describedby="field === 'id' ? 'shop-id-hint dialog-error' : 'shop-id-hint'" placeholder="例如 yunqi" @input="clearFieldError('id')" />
              <small id="shop-id-hint">使用字母、数字或连字符。编号用于店铺链接，开通后固定。</small>
            </label>
          </fieldset>
          <fieldset class="form-section">
            <legend>首个商家账号</legend>
            <label class="field"><span id="merchant-id-label">登录账号</span>
              <input v-model="input.username" name="username" aria-labelledby="merchant-id-label" required minlength="3" maxlength="40" :readonly="pending" autocapitalize="off" spellcheck="false" :aria-invalid="field === 'username' || undefined" :aria-describedby="field === 'username' ? 'merchant-id-hint dialog-error' : 'merchant-id-hint'" placeholder="例如 merchant-yunqi" @input="clearFieldError('username')" />
              <small id="merchant-id-hint">开通成功后生成临时密码，并在当前窗口展示一次。</small>
            </label>
          </fieldset>
        </template>
        <template v-else-if="action.kind === 'rename'">
          <label class="field">店铺名称
            <input v-model="input.name" name="name" required maxlength="50" :readonly="pending" autofocus :aria-invalid="field === 'name' || undefined" :aria-describedby="field === 'name' ? 'dialog-error' : undefined" @input="clearFieldError('name')" />
          </label>
          <p class="change-note">公开编号 <code>{{ action.shop.id }}</code> 固定，原店铺链接继续可用。</p>
        </template>
        <template v-else-if="action.kind === 'approve'">
          <p class="dialog-target"><strong>{{ action.shop.name }}</strong> <code>{{ action.shop.id }}</code></p>
          <p class="impact-box info">审核通过后，该店铺将立即启用并在 C 端公开可见；商家刷新页面即可进入完整工作台，无需重新登录。</p>
        </template>
        <template v-else-if="action.kind === 'reject'">
          <p class="dialog-target"><strong>{{ action.shop.name }}</strong> <code>{{ action.shop.id }}</code></p>
          <p class="impact-box warning">驳回后店铺保持未启用且 C 端不可见。商家登录后将看到驳回原因，可修改店铺名称重新提交审核。</p>
          <label class="field">驳回原因
            <textarea v-model="reason" rows="3" maxlength="200" :readonly="pending" required autofocus placeholder="填写驳回原因，商家登录后可见（最多 200 字）" />
          </label>
        </template>
        <template v-else-if="action.kind === 'shop-status'">
          <p class="dialog-target"><strong>{{ action.shop.name }}</strong> <code>{{ action.shop.id }}</code></p>
          <p v-if="disabling" class="impact-box warning">B 端商家将无法登录和管理商品，已登录会话的后续请求也会受限。C 端会隐藏该店，旧店铺及商品链接将暂不可用。</p>
          <p v-else class="impact-box info">所有原已上架商品将重新公开。启用中的账号可以登录，已停用的账号继续受限。</p>
          <p v-if="confirmDisable" class="change-note">停用原因：{{ reason.trim() }}</p>
          <label v-else class="field">{{ disabling ? '停用原因' : '恢复原因（可选）' }}
            <textarea v-model="reason" rows="3" maxlength="200" :readonly="pending" :required="disabling" autofocus
              :placeholder="disabling ? '填写停用原因，供同事查看' : '留空时记录为恢复店铺营业'" />
          </label>
        </template>
        <template v-else-if="action.kind === 'account-status'">
          <p class="dialog-target"><strong>{{ action.account.username }}</strong></p>
          <p v-if="customerAction && disabling" class="impact-box warning">该顾客将无法登录，已登录会话也会失效。订单、地址和购物车记录会保留。</p>
          <p v-else-if="customerAction" class="impact-box info">恢复后，顾客可以用当前密码重新登录 C 端。</p>
          <p v-else-if="disabling" class="impact-box warning">该账号无法继续登录，已登录会话的后续请求也会被拒绝。正常营业的店铺仍会在 C 端展示已上架商品。</p>
          <p v-else class="impact-box info">所属店铺启用时，该账号可重新登录。若店铺已停用，仍须先恢复店铺。</p>
        </template>
        <template v-else-if="action.kind === 'reset'">
          <p class="dialog-target"><strong>{{ action.account.username }}</strong></p>
          <p v-if="customerAction" class="impact-box warning">旧密码和已登录会话将失效。系统生成的新密码只在本次重置结果里显示。</p>
          <p v-else class="impact-box warning">旧密码和已登录会话将失效。新临时密码只在重置时展示，商家下次登录须先改密。</p>
        </template>
        <p v-if="error" id="dialog-error" class="field-error" role="alert">{{ error }}</p>
      </div>
      <div class="dialog-actions">
        <button v-if="confirmDisable" type="button" class="button secondary" :disabled="pending" @click="reviseReason">返回修改</button>
        <button type="button" class="button secondary" :disabled="pending" @click="close">取消</button>
        <button type="submit" class="button" :class="dangerous ? 'danger' : 'primary'" :disabled="pending">{{ pending ? '正在保存…' : submitLabel }}</button>
      </div>
    </form>
  </dialog>
</template>
