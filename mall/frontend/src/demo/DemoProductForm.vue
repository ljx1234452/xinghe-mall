<script setup lang="ts">
import { formatPrice } from '../format-price'
import { computed, reactive, shallowRef } from 'vue'
import ProductImage from '../ProductImage.vue'
import { demoExample, type DemoProduct, type DemoProductInput } from './demo-products'

const { product, submitProduct } = defineProps<{
  product?: DemoProduct
  submitProduct: (input: DemoProductInput, publish: boolean) => Promise<void>
}>()

const draft = reactive({
  name: product?.name ?? '',
  imageUrl: product?.imageUrl ?? '',
  description: product?.description ?? '',
  price: product ? (product.priceCents / 100).toFixed(2) : '',
  stock: product ? String(product.stock) : '',
})
const saving = shallowRef(false)
const readingImage = shallowRef(false)
const error = shallowRef('')
const imageError = shallowRef('')

function toCents(value: string) {
  const normalized = value.trim()
  if (!/^\d{1,7}(?:\.\d{1,2})?$/.test(normalized)) return null
  const [yuan, cents = ''] = normalized.split('.')
  return Number(yuan) * 100 + Number(cents.padEnd(2, '0'))
}

const previewPrice = computed(() => {
  const cents = toCents(draft.price)
  return cents === null || cents === 0 ? '设置售价后显示' : formatPrice(cents)
})

function fillExample() {
  Object.assign(draft, {
    name: demoExample.name,
    imageUrl: demoExample.imageUrl,
    description: demoExample.description,
    price: (demoExample.priceCents / 100).toFixed(2),
    stock: String(demoExample.stock),
  })
  error.value = ''
  imageError.value = ''
}

function readImage(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => typeof reader.result === 'string' ? resolve(reader.result) : reject(new Error())
    reader.onerror = () => reject(reader.error)
    reader.readAsDataURL(file)
  })
}

async function chooseImage(event: Event) {
  const input = event.currentTarget as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  input.value = ''
  imageError.value = ''
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 1024 * 1024) {
    imageError.value = '请选择 1 MB 以内的 JPG、PNG 或 WebP 图片。'
    return
  }
  readingImage.value = true
  try {
    draft.imageUrl = await readImage(file)
  } catch {
    imageError.value = '图片读取失败，请重新选择。'
  } finally {
    readingImage.value = false
  }
}

async function save(event: SubmitEvent) {
  if (saving.value || readingImage.value) return
  error.value = ''
  const priceCents = toCents(draft.price)
  const stock = Number(draft.stock)
  if (!draft.name.trim()) {
    error.value = '请输入商品名称。'
    return
  }
  if (priceCents === null || priceCents < 1) {
    error.value = '请输入 0.01 至 9,999,999.99 元的售价，最多两位小数。'
    return
  }
  if (!/^\d+$/.test(draft.stock) || stock > 2147483647) {
    error.value = '库存需要是 0 至 2147483647 的整数。'
    return
  }

  const publish = event.submitter instanceof HTMLButtonElement && event.submitter.value === 'publish'
  saving.value = true
  try {
    await submitProduct({
      name: draft.name.trim(),
      imageUrl: draft.imageUrl,
      description: draft.description.trim(),
      priceCents,
      stock,
      published: publish || Boolean(product?.published),
    }, publish)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '保存失败，请重试。'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="demo-page-header form-heading">
    <div>
      <a class="form-back" href="#products">返回商品列表</a>
      <h1>{{ product ? '编辑商品' : '新增商品' }}</h1>
    </div>
    <button v-if="!product" type="button" class="demo-button demo-button-light" :disabled="saving || readingImage" @click="fillExample">填入鼠标垫示例</button>
  </div>

  <p v-if="error" class="demo-feedback demo-error" role="alert">{{ error }}</p>
  <form class="form-layout" @input="error = ''" @submit.prevent="save">
    <div class="form-fields">
      <section class="demo-card form-section" aria-labelledby="product-basics">
        <h2 id="product-basics">基础信息</h2>
        <label class="form-field">
          <span>商品名称 <span class="form-required" aria-hidden="true">*</span></span>
          <input v-model.trim="draft.name" name="name" type="text" maxlength="80" placeholder="例如 云灰鼠标垫" required />
        </label>
        <div class="form-field">
          <span>商品封面 <small>可选</small></span>
          <div class="form-cover">
            <div class="form-thumb"><ProductImage :src="draft.imageUrl" alt="商品封面" /></div>
            <div class="form-cover-controls">
              <input id="demo-cover-file" type="file" class="form-file-input" accept="image/jpeg,image/png,image/webp"
                :disabled="saving || readingImage" @change="chooseImage" />
              <label for="demo-cover-file" class="demo-button demo-button-light">{{ draft.imageUrl ? '更换封面' : '选择封面' }}</label>
              <button v-if="draft.imageUrl" class="form-remove" type="button" :disabled="saving || readingImage" @click="draft.imageUrl = ''">移除</button>
            </div>
          </div>
          <small>JPG、PNG 或 WebP，最大 1 MB</small>
          <small v-if="imageError" class="form-image-error" role="alert">{{ imageError }}</small>
        </div>
        <label class="form-field">
          <span>商品简介 <small>可选</small></span>
          <textarea v-model="draft.description" name="description" maxlength="500" rows="3" placeholder="简要介绍商品特色或用途"></textarea>
        </label>
      </section>

      <section class="demo-card form-section" aria-labelledby="product-pricing">
        <h2 id="product-pricing">定价与库存</h2>
        <div class="form-number-grid">
          <label class="form-field">
            <span>售价（元） <span class="form-required" aria-hidden="true">*</span></span>
            <input v-model.trim="draft.price" name="price" type="text" inputmode="decimal" placeholder="39.90" required />
          </label>
          <label class="form-field">
            <span>库存（件） <span class="form-required" aria-hidden="true">*</span></span>
            <input v-model.trim="draft.stock" name="stock" type="text" inputmode="numeric" placeholder="20" required />
          </label>
        </div>
      </section>

      <div class="form-buttons">
        <a class="demo-button demo-button-light" href="#products">取消</a>
        <button type="submit" value="save" class="demo-button"
          :class="product?.published ? 'demo-button-primary' : 'demo-button-light'" :disabled="saving || readingImage">
          {{ saving ? '正在保存…' : product ? '保存修改' : '保存草稿' }}
        </button>
        <button v-if="!product?.published" type="submit" value="publish" class="demo-button demo-button-primary" :disabled="saving || readingImage">保存并上架</button>
      </div>
    </div>

    <aside class="demo-card form-preview" aria-label="商品预览">
      <h2>商品预览</h2>
      <div class="form-preview-image"><ProductImage :src="draft.imageUrl" alt="商品封面预览" /></div>
      <h3>{{ draft.name || '商品名称' }}</h3>
      <strong>{{ previewPrice }}</strong>
      <p v-if="draft.description">{{ draft.description }}</p>
      <p v-if="draft.stock">库存 {{ draft.stock }} 件</p>
    </aside>
  </form>
</template>

<style scoped>
.form-back { display: inline-block; margin-bottom: 6px; color: var(--demo-blue); font-size: 14px; }
.form-back:hover { text-decoration: underline; text-underline-offset: 3px; }
.form-layout { display: grid; grid-template-columns: minmax(0, 1fr) minmax(230px, 315px); gap: 20px; align-items: start; }
.form-fields { display: grid; gap: 16px; min-width: 0; }
.form-section, .form-preview { padding: 20px clamp(15px, 2vw, 23px); }
.form-section h2, .form-preview h2 { font-size: 18px; margin-bottom: 16px; }
.form-field { display: grid; gap: 6px; font-size: 14px; font-weight: 650; }
.form-section > .form-field + .form-field { margin-top: 16px; }
.form-field small { color: var(--demo-muted); font-size: 12px; font-weight: 500; }
.form-field small.form-image-error, .form-required { color: var(--demo-danger); }
.form-field input:not([type="file"]), .form-field textarea {
  width: 100%; padding: 9px 11px; min-height: 41px; border: 1px solid #cfdbea; border-radius: 6px;
  background: #fcfdff; color: var(--demo-ink); font-weight: 400; font-size: 15px;
}
.form-field input::placeholder, .form-field textarea::placeholder { color: #687a92; }
.form-field textarea { resize: vertical; }
.form-cover { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.form-thumb { width: 78px; height: 63px; overflow: hidden; border: 1px solid var(--demo-line); border-radius: 7px; background: #f0f4fa; }
.form-cover-controls { display: flex; align-items: center; gap: 11px; }
.form-cover-controls label { cursor: pointer; }
.form-file-input { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip-path: inset(50%); }
.form-file-input:focus-visible + label { outline: 3px solid #6c95f0; outline-offset: 3px; }
.form-file-input:disabled + label { opacity: .62; cursor: not-allowed; }
.form-remove { border: 0; background: transparent; color: var(--demo-muted); font-size: 14px; }
.form-remove:hover:not(:disabled) { color: var(--demo-danger); }
.form-number-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
.form-buttons { display: flex; justify-content: end; align-items: center; gap: 8px; flex-wrap: wrap; }
.form-preview-image { aspect-ratio: 1.3; margin-bottom: 10px; border-radius: 7px; overflow: hidden; background: #eef3f9; }
.form-preview h3 { font-size: 17px; line-height: 1.4; overflow-wrap: anywhere; }
.form-preview strong { display: block; margin-top: 4px; color: var(--demo-blue); font-size: 16px; }
.form-preview p { margin-top: 5px; color: var(--demo-muted); font-size: 13px; overflow-wrap: anywhere; }
@media (max-width: 1000px) { .form-layout { grid-template-columns: minmax(0, 1.3fr) minmax(180px, 1fr); } }
@media (max-width: 850px) { .form-layout { grid-template-columns: minmax(0, 1fr); } .form-preview { max-width: 430px; } }
</style>
