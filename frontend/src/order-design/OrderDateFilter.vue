<script setup lang="ts">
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
