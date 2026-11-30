<script setup lang="ts">
/**
 * 顾客常用收货地址簿管理组件。
 * 支持收货地址的新增、原地编辑与二次确认删除；从确认订单页跳入时展示“返回确认订单”回跳链接。
 */
import { nextTick, onMounted, reactive, shallowRef, useTemplateRef } from 'vue'
import AddressFields from './AddressFields.vue'
import { deleteAddress, listAddresses, saveAddress, type CustomerSession } from './live-api'
import type { SavedAddress } from './model'

const { session, checkoutLink } = defineProps<{ session: CustomerSession; checkoutLink?: string }>()
const addresses = shallowRef<SavedAddress[]>([])
const draft = reactive({ recipient: '', phone: '', address: '' })
// undefined 表示未打开编辑面板，空字符串 '' 表示新增地址，非空字符串表示正在编辑目标地址 ID
const editing = shallowRef<string>()
const removing = shallowRef('')
const loading = shallowRef(true)
const busy = shallowRef(false)
const loadError = shallowRef('')
const actionError = shallowRef('')
const notice = shallowRef('')
const editor = useTemplateRef<HTMLElement>('editor')

async function load() {
  loading.value = true
  loadError.value = ''
  try { addresses.value = await listAddresses() }
  catch (error) { loadError.value = error instanceof Error ? error.message : '无法读取地址簿，请重试。' }
  finally { loading.value = false }
}

function edit(entry?: SavedAddress) {
  editing.value = entry?.id ?? ''
  Object.assign(draft, entry?.delivery ?? { recipient: '', phone: '', address: '' })
  removing.value = ''
  actionError.value = ''
  notice.value = ''
  void nextTick(() => editor.value?.focus())
}

async function save() {
  if (busy.value || editing.value === undefined) return
  busy.value = true
  actionError.value = ''
  try {
    const saved = await saveAddress(session, { ...draft }, editing.value || undefined)
    addresses.value = [saved, ...addresses.value.filter(entry => entry.id !== saved.id)]
    editing.value = undefined
    notice.value = '收货地址已保存。'
  } catch (error) {
    actionError.value = error instanceof Error ? error.message : '地址保存失败，请重试。'
  } finally { busy.value = false }
}

function requestRemoval(id: string) {
  removing.value = id
  editing.value = undefined
  actionError.value = ''
  notice.value = ''
}

async function remove(entry: SavedAddress) {
  if (busy.value || removing.value !== entry.id) return
  busy.value = true
  actionError.value = ''
  try {
    await deleteAddress(session, entry.id)
    addresses.value = addresses.value.filter(candidate => candidate.id !== entry.id)
    removing.value = ''
    notice.value = '收货地址已删除。'
  } catch (error) {
    actionError.value = error instanceof Error ? error.message : '地址删除失败，请重试。'
  } finally { busy.value = false }
}

onMounted(load)
</script>

<template>
  <a v-if="checkoutLink" class="back text" :href="checkoutLink">‹ 返回确认订单</a>
  <header class="heading">
    <h1>地址簿</h1>
    <button type="button" class="button primary" :disabled="loading || !!loadError || busy" @click="edit()">新增地址</button>
  </header>
  <p v-if="notice" class="feedback success address-feedback" role="status">{{ notice }}</p>
  <section v-if="loading" class="card empty" role="status">正在加载地址簿…</section>
  <section v-else-if="loadError" class="card empty" role="alert">
    <p>{{ loadError }}</p>
    <button type="button" class="button secondary" @click="load">重试</button>
  </section>
  <template v-else>
    <section v-if="editing !== undefined" class="card form-panel address-editor" aria-labelledby="address-edit-title">
      <header class="panel-heading"><h2 id="address-edit-title" ref="editor" tabindex="-1">{{ editing ? '编辑收货地址' : '新增收货地址' }}</h2></header>
      <form class="fields" @submit.prevent="save">
        <AddressFields v-model:recipient="draft.recipient" v-model:phone="draft.phone" v-model:address="draft.address" />
        <p v-if="actionError" class="feedback error" role="alert">{{ actionError }}</p>
        <div class="address-actions">
          <button type="button" class="button secondary" :disabled="busy" @click="editing = undefined">取消</button>
          <button type="submit" class="button primary" :disabled="busy">{{ busy ? '正在保存…' : '保存地址' }}</button>
        </div>
      </form>
    </section>
    <section v-if="!addresses.length && editing === undefined" class="card empty">
      <h2>还没有常用地址</h2><p class="subtle">新增地址后，下单时可以直接选择。</p>
    </section>
    <ul v-else-if="addresses.length" class="address-list" aria-label="已保存的地址">
      <li v-for="entry in addresses" :key="entry.id" class="card form-panel address-item">
        <div class="address-copy">
          <p><strong>{{ entry.delivery.recipient }}</strong> <span class="subtle numeric">{{ entry.delivery.phone }}</span></p>
          <p>{{ entry.delivery.address }}</p>
        </div>
        <div v-if="removing === entry.id" class="address-confirm">
          <p class="subtle small">删除此常用地址？已下单的收货信息会保留。</p>
          <p v-if="actionError" class="feedback error" role="alert">{{ actionError }}</p>
          <div class="address-actions">
            <button type="button" class="button secondary" :disabled="busy" @click="removing = ''">返回</button>
            <button type="button" class="button danger" :disabled="busy" @click="remove(entry)">确认删除</button>
          </div>
        </div>
        <div v-else class="address-actions">
          <button type="button" class="button secondary" :disabled="busy" @click="edit(entry)">编辑</button>
          <button type="button" class="button secondary danger-text" :disabled="busy" @click="requestRemoval(entry.id)">删除</button>
        </div>
      </li>
    </ul>
  </template>
</template>

<style scoped>
.address-editor { max-width: 640px; margin-bottom: 16px; }
.address-feedback { margin-bottom: 12px; }
.address-list { display: grid; gap: 12px; margin: 0; padding: 0; list-style: none; }
.address-item { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px 20px; }
.address-copy { flex: 1 1 240px; min-width: 0; overflow-wrap: anywhere; white-space: pre-wrap; }
.address-copy strong { margin-inline-end: 8px; }
.address-copy p + p { margin-top: 4px; }
.address-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
.address-confirm { display: grid; gap: 8px; }
</style>
