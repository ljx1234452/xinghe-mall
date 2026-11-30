<script setup lang="ts">
/**
 * 商家工作台订单列表日期筛选输入组件。
 * 采用“可控文本输入 + 隐藏原生 <input type="date"> 唤起系统日历面板（showPicker）”双轨方案，
 * 既支持直接键入 YYYY-MM-DD 并做精确非法日期提示，也在现代浏览器中保留一键选日历体验。
 */
import { useId, useTemplateRef } from 'vue'

const { label, invalid, errorId } = defineProps<{ label: string; invalid: boolean; errorId: string }>()
const date = defineModel<string>({ required: true })
const inputId = useId()
const picker = useTemplateRef<HTMLInputElement>('picker')
const hasPicker = typeof HTMLInputElement.prototype.showPicker === 'function'

function updateDate(event: Event) {
  const input = event.currentTarget as HTMLInputElement
  input.value = input.value.trim()
  date.value = input.value
}
</script>

<template>
  <div class="order-filter-field">
    <label :for="inputId">{{ label }}</label>
    <div class="order-filter-control">
      <input :id="inputId" :value="date" type="text" placeholder="年-月-日" maxlength="10" autocomplete="off"
        :aria-invalid="invalid || undefined" :aria-describedby="invalid ? errorId : undefined"
        @change="updateDate" @keydown.enter.prevent="updateDate" />
      <template v-if="hasPicker">
        <input ref="picker" class="order-native-date" type="date" :value="date" tabindex="-1" aria-hidden="true" @change="updateDate" />
        <button type="button" class="order-calendar-button" :aria-label="'选择' + label" @click="picker?.showPicker()">
          <span class="order-calendar-icon" aria-hidden="true"></span>
        </button>
      </template>
    </div>
  </div>
</template>
