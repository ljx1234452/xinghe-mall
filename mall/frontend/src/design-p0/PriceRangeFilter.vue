<script setup lang="ts">
/**
 * B 端商品列表价格区间筛选下拉组件：
 * 接收以“分”为单位的上下限属性，在面板内以“元”（最多两位小数）编辑并完成校验与分值换算。
 */
import { computed, shallowRef, useTemplateRef } from 'vue'
import { priceLabel } from './model'

const { min, max } = defineProps<{ min?: number; max?: number }>()
const emit = defineEmits<{ apply: [min?: number, max?: number] }>()
const details = useTemplateRef<HTMLDetailsElement>('details')
const trigger = useTemplateRef<HTMLElement>('trigger')
const minText = shallowRef('')
const maxText = shallowRef('')
const error = shallowRef('')
const rangeLabel = computed(() => {
  if (min !== undefined && max !== undefined) return `${priceLabel(min)} – ${priceLabel(max)}`
  if (min !== undefined) return `${priceLabel(min)} 以上`
  if (max !== undefined) return `${priceLabel(max)} 以下`
  return ''
})

// 每次展开下拉面板时用外部生效的分值回填输入框，丢弃未提交的草稿输入
function resetInputs() {
  if (!details.value?.open) return
  minText.value = min === undefined ? '' : (min / 100).toFixed(2)
  maxText.value = max === undefined ? '' : (max / 100).toFixed(2)
  error.value = ''
}

/** 将用户输入的“元”字符串精确转换为整数“分”（空串视作不限，格式非法返回 NaN） */
function toCents(value: string) {
  const normalized = value.trim()
  if (!normalized) return undefined
  if (!/^\d{1,7}(?:\.\d{1,2})?$/.test(normalized)) return NaN
  const [yuan, cents = ''] = normalized.split('.')
  return Number(yuan) * 100 + Number(cents.padEnd(2, '0'))
}

function close() {
  if (details.value) details.value.open = false
  trigger.value?.focus()
}

function apply() {
  const start = toCents(minText.value)
  const end = toCents(maxText.value)
  if (Number.isNaN(start) || Number.isNaN(end)) {
    error.value = '请输入 0–9,999,999.99 元，最多两位小数。'
    return
  }
  if (start !== undefined && end !== undefined && start > end) {
    error.value = '最低价不能高于最高价。'
    return
  }
  emit('apply', start, end)
  close()
}

function clear() {
  emit('apply', undefined, undefined)
  close()
}
</script>

<template>
  <details ref="details" class="price-filter" @toggle="resetInputs" @keydown.esc.stop.prevent="close">
    <summary ref="trigger" :class="{ applied: rangeLabel }" :aria-label="rangeLabel ? `价格区间，当前 ${rangeLabel}` : '价格区间'">
      <span>价格区间</span><strong v-if="rangeLabel" :title="rangeLabel">{{ rangeLabel }}</strong>
    </summary>
    <form class="price-panel" aria-label="设置价格区间" @submit.prevent="apply" @input="error = ''">
      <div class="price-bounds">
        <label>最低价（元） <input v-model="minText" type="text" inputmode="decimal" placeholder="不限" :aria-invalid="Boolean(error)" /></label>
        <label>最高价（元） <input v-model="maxText" type="text" inputmode="decimal" placeholder="不限" :aria-invalid="Boolean(error)" /></label>
      </div>
      <p v-if="error" class="price-error" role="alert">{{ error }}</p>
      <div class="price-actions">
        <button class="button ghost" type="button" @click="clear">清除区间</button>
        <button class="button primary" type="submit">应用</button>
      </div>
    </form>
  </details>
</template>

<style scoped>
.price-filter { position: relative; min-width: 0; max-width: 100%; }
.price-filter summary {
  display: flex; align-items: center; gap: 8px; min-height: 40px; padding: 0 11px;
  border: 1px solid #d4deec; border-radius: 7px; background: var(--surface);
  color: var(--ink); font-size: .875rem; cursor: pointer; list-style: none; white-space: nowrap;
}
.price-filter summary::-webkit-details-marker { display: none; }
.price-filter summary::after {
  content: ''; flex: 0 0 6px; width: 6px; height: 6px; margin: -3px 2px 0 3px;
  border: solid var(--muted); border-width: 0 1.5px 1.5px 0; transform: rotate(45deg);
}
.price-filter[open] summary::after { transform: rotate(225deg); margin-top: 3px; }
.price-filter summary.applied { border-color: #a8bee8; background: #f2f6ff; color: var(--blue-deep); }
.price-filter summary strong { min-width: 0; max-width: 9rem; overflow: hidden; text-overflow: ellipsis; font-family: var(--font-numeric); font-weight: 600; }
.price-panel {
  position: absolute; z-index: 4; top: calc(100% + 6px); inset-inline-start: 0;
  width: min(286px, calc(100vw - 56px)); display: grid; gap: 9px; padding: 13px;
  border: 1px solid var(--line); border-radius: 9px; background: var(--surface); box-shadow: 0 10px 24px #1425401c;
}
.price-bounds { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.price-bounds label { display: grid; gap: 4px; color: var(--muted); font-size: .8125rem; }
.price-bounds input {
  width: 100%; min-width: 0; min-height: 38px; padding: 6px 9px;
  border: 1px solid var(--line); border-radius: 6px; color: var(--ink); font: inherit; font-size: 1rem;
}
.price-error { color: var(--danger); font-size: .8125rem; }
.price-actions { display: flex; justify-content: flex-end; gap: 6px; }
.price-actions .button { min-height: 34px; padding-block: 5px; }

@container catalog (max-width: 1040px) {
  .price-panel { position: static; margin-top: 6px; box-shadow: none; }
}
</style>
