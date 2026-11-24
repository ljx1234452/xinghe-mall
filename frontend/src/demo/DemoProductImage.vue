<script setup lang="ts">
import { shallowRef } from 'vue'

defineProps<{ src: string; alt?: string; loading?: 'lazy' | 'eager' }>()
const failedSource = shallowRef('')
</script>

<template>
  <img
    v-if="src && failedSource !== src"
    class="demo-product-image"
    :src="src"
    :alt="alt ?? ''"
    :loading="loading"
    @error="failedSource = src"
  />
  <span
    v-else
    class="demo-product-image demo-image-fallback"
    :role="alt ? 'img' : undefined"
    :aria-label="alt ? '暂无商品封面' : undefined"
  />
</template>

<style scoped>
.demo-product-image { display: block; width: 100%; height: 100%; object-fit: cover; }
.demo-image-fallback { display: grid; }
</style>
