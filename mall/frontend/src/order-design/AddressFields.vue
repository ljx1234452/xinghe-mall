<script setup lang="ts">
/**
 * 通用收货人三要素表单字段组件（收货人、11 位手机号、详细地址），供地址簿与确认订单页复用。
 */
const recipient = defineModel<string>('recipient', { required: true })
const phone = defineModel<string>('phone', { required: true })
const address = defineModel<string>('address', { required: true })
</script>

<template>
  <div class="fields">
    <div class="field-grid">
      <label>收货人<input v-model="recipient" autocomplete="off" required maxlength="40" placeholder="输入姓名" /></label>
      <label>联系电话<input v-model="phone" type="tel" inputmode="numeric" autocomplete="off" required pattern="1[0-9]{10}" maxlength="11" placeholder="11 位手机号" /></label>
    </div>
    <label>详细地址<textarea v-model="address" autocomplete="off" required rows="3" maxlength="180" placeholder="省市区、街道、楼栋及门牌号"></textarea></label>
  </div>
</template>
