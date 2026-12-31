<script setup lang="ts">
/**
 * B 端智能客服配置与政策发布工作台：
 * 驱动店铺知识库从编辑到上线的完整闭环状态机：
 * 1. 编辑保存草稿（`save`）：保存发货时效、快递、包邮、售后说明及最多 30 条 FAQ，乐观校验 `expectedDraftId`；
 * 2. 索引异步构建（`poll` / `rebuild`）：草稿处于 `pending` 时每 1.8s 轮询构建状态，`failed` 时支持手动重试（不影响线上在服版本）；
 * 3. 草稿试聊验证（`ask`）：索引 `ready` 且无未保存改动时，模拟顾客提问并核对回答与政策引用（成功后标记 `previewed = true`）；
 * 4. 发布与启停（`publish` / `toggle`）：必须完成至少一次试聊后才允许将当前草稿发布为 `activeVersion`，并独立控制顾客端智能客服总开关。
 */
import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import AssistantMessageBody from '../order-design/AssistantMessageBody.vue'
import * as api from './live-api'

const { session, handleSessionError } = defineProps<{
  session: api.ReadyMerchantSession
  handleSessionError: (error: unknown) => Promise<boolean>
}>()
const empty = (): api.AssistantPolicy => ({ shipping: '', carrier: '', freeShipping: '', afterSales: '', faqs: [] })
const state = shallowRef<api.AssistantSettings>()
const form = ref(empty())
const saved = ref('')
const question = ref('')
const preview = shallowRef<api.AssistantPreview>()
const previewQuestion = ref('')
const busy = ref(false)
const stale = ref(false)
const error = ref('')
const notice = ref('')
let poller: ReturnType<typeof setInterval> | undefined
let disposed = false

const fields = [
  { field: 'shipping', label: '发货时效', limit: 300, placeholder: '如 16 点前下单当日发' },
  { field: 'carrier', label: '常用快递', limit: 300, placeholder: '如 默认发中通快递' },
  { field: 'freeShipping', label: '包邮条件', limit: 300, placeholder: '如 实付满 99 元包邮' },
  { field: 'afterSales', label: '售后补充说明', limit: 500, placeholder: '如 破损时可凭照片申请补发' },
] as const
const draft = computed(() => state.value?.draft)
const changed = computed(() => JSON.stringify(form.value) !== saved.value)
// 仅当草稿知识库索引构建就绪、本地表单无未保存修改且未被其他会话覆盖时，才开放试聊与发布操作
const ready = computed(() => draft.value?.buildStatus === 'ready' && !changed.value && !stale.value)
const buildLabels = { pending: '索引构建中', ready: '索引就绪', failed: '构建失败' }
const shortVersion = (id?: string | null) => id ? id.slice(0, 8) : '尚未发布'

/** 用服务端最新配置同步本地表单快照，并清空上一版草稿的试聊结果与过期标记 */
function apply(value: api.AssistantSettings) {
  state.value = value
  const content = value.draft?.content ?? empty()
  form.value = { ...content, faqs: content.faqs.map(item => ({ ...item })) }
  saved.value = JSON.stringify(form.value)
  preview.value = undefined
  stale.value = false
}

async function report(failure: unknown) {
  if (disposed || await handleSessionError(failure)) return
  error.value = failure instanceof Error ? failure.message : '请求失败，请重试。'
}

async function run(action: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try { await action() }
  catch (failure) { await report(failure) }
  finally { busy.value = false }
}

const refresh = () => run(async () => apply(await api.loadAssistant(session.tenantId)))
function save() {
  void run(async () => {
    apply(await api.saveAssistant(session, draft.value?.id ?? null, form.value))
    notice.value = '草稿已保存。'
  })
}
function rebuild() {
  const id = draft.value?.id
  if (id) void run(async () => { state.value = await api.buildAssistant(session, id) })
}
function ask() {
  const id = draft.value?.id
  const message = question.value.trim()
  if (!id || !message || !ready.value) return
  void run(async () => {
    preview.value = await api.previewAssistant(session, id, message)
    previewQuestion.value = message
    if (state.value?.draft?.id === id) state.value = { ...state.value, draft: { ...state.value.draft, previewed: true } }
  })
}
function publish() {
  const id = draft.value?.id
  if (id && ready.value) void run(async () => {
    state.value = await api.publishAssistant(session, id)
    notice.value = '店铺政策已发布。'
  })
}
function toggle() {
  if (state.value) void run(async () => {
    state.value = await api.enableAssistant(session, !state.value?.enabled)
    notice.value = state.value.enabled
      ? (state.value.activeVersion ? '智能客服已开启，使用已发布的店铺政策。' : '默认客服已开启。')
      : '智能客服已关闭，顾客仍可联系本店人工。'
  })
}

let polling = false
/** 后台轮询草稿索引构建进度；若检测到远端草稿 ID 已变化，标记 `stale` 阻止覆盖另一会话的新草稿 */
async function poll() {
  if (busy.value || polling || stale.value || draft.value?.buildStatus !== 'pending') return
  const id = draft.value.id
  polling = true
  try {
    const latest = await api.loadAssistant(session.tenantId)
    if (disposed || busy.value || draft.value?.id !== id) return
    if (latest.draft?.id === id) state.value = latest
    else stale.value = true
  } catch (failure) {
    if (failure instanceof api.LiveRequestError && failure.status === 401) await report(failure)
  } finally { polling = false }
}

onMounted(() => {
  void refresh()
  poller = setInterval(poll, 1800)
})
onUnmounted(() => {
  disposed = true
  clearInterval(poller)
})
</script>

<template>
  <section class="assistant-settings" aria-labelledby="assistant-settings-title">
    <header class="assistant-heading">
      <div>
        <h1 id="assistant-settings-title">智能客服</h1>
        <p>{{ session.shopName }}的店铺政策</p>
      </div>
      <div v-if="state" class="assistant-online">
        <div>
          <strong>{{ state.enabled ? '已开启' : '已关闭' }}</strong>
          <small>{{ state.activeVersion ? `已发布政策 ${shortVersion(state.activeVersion)}` : '默认客服 · 使用平台通用政策' }}</small>
        </div>
        <button type="button" :class="['button', state.enabled ? 'secondary' : 'primary']"
          :disabled="busy" @click="toggle">{{ state.enabled ? '关闭' : '开启' }}</button>
      </div>
    </header>

    <p v-if="notice" class="assistant-notice" role="status">{{ notice }}</p>
    <p v-if="error" class="assistant-error" role="alert">{{ error }}</p>
    <p v-if="stale" class="assistant-error" role="alert">草稿已在另一会话更新。请重新加载，再核对编辑内容。</p>
    <button v-if="stale || (!state && error)" class="button secondary" :disabled="busy" @click="refresh">重新加载</button>
    <p v-if="!state && !error" role="status">正在加载店铺配置…</p>

    <div v-if="state" class="assistant-grid">
      <form class="assistant-panel" @submit.prevent="save">
        <div class="assistant-panel-heading">
          <h2>店铺政策</h2>
          <span v-if="changed">有未保存的编辑</span>
        </div>
        <fieldset :disabled="busy">
          <div class="assistant-fields">
            <label v-for="entry in fields" :key="entry.field">
              {{ entry.label }}
              <textarea v-model="form[entry.field]" :maxlength="entry.limit" :placeholder="entry.placeholder" rows="3"></textarea>
            </label>
          </div>
          <div class="assistant-faq-heading">
            <h3>常见问题</h3>
            <button type="button" class="button secondary" :disabled="form.faqs.length >= 30"
              @click="form.faqs.push({ question: '', answer: '' })">添加问题</button>
          </div>
          <p v-if="!form.faqs.length" class="assistant-muted">添加店铺常见问题，顾客就能直接询问智能客服。</p>
          <div v-for="(faq, index) in form.faqs" :key="index" class="assistant-faq">
            <div class="assistant-faq-heading">
              <label>问题 {{ index + 1 }} <input v-model="faq.question" maxlength="120" required></label>
              <button type="button" class="button secondary" :aria-label="'移除问题 ' + (index + 1)" @click="form.faqs.splice(index, 1)">移除</button>
            </div>
            <label>回答 <textarea v-model="faq.answer" maxlength="500" rows="2" required></textarea></label>
          </div>
          <div class="assistant-footer">
            <button class="button primary" :disabled="stale || (!!draft && !changed)">保存草稿</button>
          </div>
        </fieldset>
      </form>

      <section class="assistant-panel assistant-preview" aria-labelledby="assistant-preview-title">
        <div class="assistant-panel-heading">
          <h2 id="assistant-preview-title">草稿试聊</h2>
          <span v-if="draft" role="status">{{ buildLabels[draft.buildStatus] }}</span>
        </div>
        <p v-if="!draft" class="assistant-muted">保存草稿后，可以像顾客一样提问并核对引用。</p>
        <p v-else class="assistant-muted">草稿版本 {{ shortVersion(draft.id) }} · 使用模拟订单</p>
        <div v-if="draft?.buildStatus === 'failed'" class="assistant-build-error">
          <p>草稿索引未能构建。{{ state.activeVersion ? '已发布的政策仍可使用。' : '开启时可继续使用默认客服。' }}</p>
          <button type="button" class="button secondary" :disabled="busy || stale" @click="rebuild">重试构建</button>
        </div>
        <form class="assistant-question" @submit.prevent="ask">
          <label>模拟顾客提问
            <textarea v-model="question" placeholder="如 这家店一般多久发货？" maxlength="500" rows="3" :disabled="busy"></textarea>
          </label>
          <button class="button secondary" :disabled="busy || !ready || !question.trim()">发送试聊</button>
        </form>
        <div v-if="preview" class="assistant-answer" aria-live="polite">
          <p class="assistant-muted">{{ previewQuestion }}</p>
          <div class="assistant-reply"><AssistantMessageBody :text="preview.reply" /></div>
          <ul v-if="preview.citations.length" aria-label="政策引用">
            <li v-for="(citation, index) in preview.citations" :key="index">{{ citation.source }} · {{ citation.title }}</li>
          </ul>
        </div>
        <div class="assistant-footer">
          <span class="assistant-muted">{{ draft && draft.id === state.activeVersion ? '当前草稿已发布' : '试聊后可发布到顾客端' }}</span>
          <button type="button" class="button primary" :disabled="busy || !ready || !draft?.previewed || draft.id === state.activeVersion"
            @click="publish">发布政策</button>
        </div>
      </section>
    </div>
  </section>
</template>

<style scoped>
.assistant-settings { margin: 0 auto; max-width: 1220px; color: #172b4d; }
.assistant-heading, .assistant-online, .assistant-panel-heading, .assistant-faq-heading, .assistant-footer {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
}
.assistant-heading { margin-bottom: 22px; }
.assistant-heading h1 { margin: 0; font-size: 26px; }
.assistant-heading p, .assistant-online small { margin: 4px 0 0; color: #536783; display: block; }
.assistant-online { border-left: 2px solid #d4e0f0; padding-left: 16px; }
.assistant-grid { display: grid; grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr); align-items: start; gap: 18px; }
.assistant-panel { padding: 20px; background: white; border: 1px solid #d4e0f0; border-radius: 8px; min-width: 0; }
.assistant-panel-heading { margin-bottom: 14px; }
.assistant-panel-heading h2, .assistant-faq-heading h3 { margin: 0; font-size: 17px; }
.assistant-panel-heading span, .assistant-muted { color: #536783; font-size: 13px; }
fieldset { border: 0; padding: 0; margin: 0; min-width: 0; }
.assistant-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; margin-bottom: 22px; }
.assistant-settings label { display: grid; gap: 6px; font-size: 14px; font-weight: 600; }
.assistant-settings textarea, .assistant-settings input {
  width: 100%; min-width: 0; padding: 8px 10px; border: 1px solid #b4c7e0; border-radius: 5px; font: inherit;
  font-weight: 400; color: #172b4d; background: #fff;
}
.assistant-settings textarea { resize: vertical; }
.assistant-settings textarea:focus-visible, .assistant-settings input:focus-visible { outline: 2px solid #245cca; outline-offset: 1px; }
.assistant-faq { border-top: 1px solid #d4e0f0; padding: 12px 0; margin-top: 8px; }
.assistant-faq-heading label { flex: 1; }
.assistant-faq > label { margin-top: 8px; }
.assistant-question { display: grid; gap: 8px; }
.assistant-question button { justify-self: start; }
.assistant-answer, .assistant-build-error { background: #f3f7fe; margin-top: 14px; padding: 12px; overflow-wrap: anywhere; }
.assistant-answer p, .assistant-build-error p { margin: 0 0 8px; }
.assistant-reply { white-space: pre-wrap; line-height: 1.55; }
.assistant-answer ul { margin: 12px 0 0; padding-left: 18px; font-size: 13px; }
.assistant-footer { border-top: 1px solid #d4e0f0; padding-top: 14px; margin-top: 18px; }
.assistant-footer .button { margin-left: auto; flex-shrink: 0; }
.assistant-notice { color: #176343; }
.assistant-error { color: #9c2921; }
@media (max-width: 880px) { .assistant-grid { grid-template-columns: 1fr; } }
@media (max-width: 480px) { .assistant-fields { grid-template-columns: 1fr; } .assistant-panel { padding: 14px; } }
</style>
