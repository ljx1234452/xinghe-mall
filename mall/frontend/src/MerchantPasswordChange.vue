<script setup lang="ts">
/**
 * B 端商家密码修改组件：
 * 复用于两种场景：
 * 1. `dialog = false`：平台开通新店或重置密码后，商家首次登录时的整页“强制修改临时密码”门禁；
 * 2. `dialog = true`：商家在工作台内主动打开原生 `<dialog>` 模态框修改密码（需校验当前密码，且支持保存前脏表单拦截）。
 */
import { nextTick, onBeforeUnmount, onMounted, shallowRef, useTemplateRef } from 'vue'
import { changeMerchantPassword, type MerchantSession } from './product-api'

const { session, dialog = false, beforeSave } = defineProps<{
  session: MerchantSession
  dialog?: boolean
  beforeSave?: () => boolean
}>()
const emit = defineEmits<{ changed: []; expired: []; closed: [] }>()
const busy = shallowRef(false)
const error = shallowRef('')
const panel = useTemplateRef<HTMLDialogElement>('panel')
const passwordForm = useTemplateRef<HTMLFormElement>('passwordForm')
const firstInput = useTemplateRef<HTMLInputElement>('firstInput')

onMounted(() => {
  if (dialog) panel.value?.showModal()
})
// 组件卸载前清空表单字段，避免密码残留在 DOM 中
onBeforeUnmount(() => passwordForm.value?.reset())

function close() {
  if (!busy.value) panel.value?.close()
}

// 提交期间阻止按下 Esc 关闭模态框
function handleCancel(event: Event) {
  if (busy.value) event.preventDefault()
}

function handleClose() {
  passwordForm.value?.reset()
  emit('closed')
}

/** 校验新密码长度与 BCrypt 72 字节上限并提交改密，成功后通知父组件引导重新登录 */
async function submit(event: SubmitEvent) {
  if (busy.value) return
  const form = event.currentTarget as HTMLFormElement
  const fields = new FormData(form)
  const password = String(fields.get('password') ?? '')
  const currentPassword = dialog ? String(fields.get('currentPassword') ?? '') : undefined
  error.value = ''
  // 兼顾 Unicode 字符数下限（>=8）与后端 BCrypt 哈希算法的 UTF-8 72 字节上限
  if (Array.from(password).length < 8 || new TextEncoder().encode(password).length > 72 || !password.trim()) {
    error.value = '请使用至少 8 个字符且不超过 72 字节的新密码。'
    return
  }
  if (password !== fields.get('confirmation')) {
    error.value = '两次输入的密码不一致。'
    return
  }
  // 允许外层工作台在改密导致会话失效前确认是否放弃未保存的编辑内容
  if (beforeSave && !beforeSave()) return

  busy.value = true
  try {
    const result = await changeMerchantPassword(session, password, currentPassword)
    form.reset()
    if (result === 'changed') emit('changed')
    else emit('expired')
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '密码保存失败，请重试。'
    void nextTick(() => firstInput.value?.focus())
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <component :is="dialog ? 'dialog' : 'section'" ref="panel" :class="{ 'password-dialog': dialog }"
    aria-labelledby="change-password-title" aria-describedby="change-password-description" @cancel="handleCancel" @close="handleClose">
    <component :is="dialog ? 'h2' : 'h1'" id="change-password-title">{{ dialog ? '修改密码' : '修改临时密码' }}</component>
    <p id="change-password-description" class="password-description">为 {{ session.shopName || session.username }} 设置新密码后，请使用新密码重新登录。</p>
    <form ref="passwordForm" class="password-form" :aria-busy="busy" @submit.prevent="submit">
      <label v-if="dialog">当前密码<input ref="firstInput" type="password" name="currentPassword" autocomplete="current-password" required autofocus :disabled="busy" /></label>
      <label>新密码<input :ref="dialog ? undefined : 'firstInput'" type="password" name="password" autocomplete="new-password" required :disabled="busy" /></label>
      <label>确认新密码<input type="password" name="confirmation" autocomplete="new-password" required :disabled="busy" /></label>
      <p v-if="error" class="password-error" role="alert">{{ error }}</p>
      <div class="password-actions">
        <button v-if="dialog" type="button" class="button secondary" :disabled="busy" @click="close">取消</button>
        <button type="submit" class="button primary" :disabled="busy">{{ busy ? '正在保存…' : '保存新密码' }}</button>
      </div>
    </form>
  </component>
</template>

<style scoped>
.password-dialog { width: min(438px, calc(100% - 28px)); max-height: calc(100% - 28px); padding: 24px; border: 1px solid var(--line); border-radius: 13px; color: var(--ink); background: var(--surface); box-shadow: 0 15px 55px #0e214660; }
.password-dialog::backdrop { background: #0b1d3b86; }
.password-dialog .password-description { margin-top: 6px; color: var(--muted); }
.password-form { display: grid; gap: 13px; margin-top: 14px; }
.password-form label { display: grid; gap: 4px; font-size: 14px; font-weight: 650; }
.password-form input { min-width: 0; min-height: 40px; padding: 8px 10px; border: 1px solid #ccd9eb; border-radius: 6px; color: inherit; background: #fff; font: inherit; font-size: 16px; }
.password-form .password-error { margin: 0; color: #a13839; }
.password-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.password-dialog .password-actions { justify-content: flex-end; margin-top: 6px; }
</style>
