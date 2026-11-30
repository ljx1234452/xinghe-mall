<script setup lang="ts">
import { shallowRef } from 'vue'

const { signIn, shopHref } = defineProps<{
  signIn: (username: string, password: string) => Promise<void>
  shopHref: string
}>()

const demoAccounts = [
  { shopName: '青屿文具', username: 'merchant-a', password: 'demo-a' },
  { shopName: '山岚杂货', username: 'merchant-b', password: 'demo-b' },
]

const username = shallowRef('')
const password = shallowRef('')
const submitting = shallowRef(false)
const error = shallowRef('')

function fillAccount(account: typeof demoAccounts[number]) {
  username.value = account.username
  password.value = account.password
  error.value = ''
}

async function submit() {
  if (submitting.value) return
  error.value = ''
  submitting.value = true

  try {
    await signIn(username.value.trim(), password.value)
    password.value = ''
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '登录失败，请重试。'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <main class="login-page">
    <div class="login-shell">
      <header class="login-header">
        <span class="login-mark" aria-hidden="true">✦</span>
        <span>星河商城服务平台</span>
      </header>

      <div class="login-body">
        <section class="login-form-section" aria-labelledby="merchant-login-title">
          <h1 id="merchant-login-title">商家登录</h1>
          <form class="login-form" :aria-busy="submitting" @submit.prevent="submit">
            <label class="login-field">
              <span>账号</span>
              <input v-model.trim="username" name="username" autocomplete="username" :disabled="submitting" required />
            </label>
            <label class="login-field">
              <span>密码</span>
              <input v-model="password" name="password" type="password" autocomplete="current-password" :disabled="submitting" required />
            </label>
            <p v-if="error" class="login-error" role="alert">{{ error }}</p>
            <button class="demo-button demo-button-primary" type="submit" :disabled="submitting">
              {{ submitting ? '正在登录…' : '登录' }}
            </button>
          </form>
          <a class="login-store-link" :href="shopHref">前往消费者店铺</a>
        </section>

        <section class="login-accounts" aria-labelledby="login-accounts-title">
          <h2 id="login-accounts-title">本地测试账号</h2>
          <button
            v-for="account in demoAccounts"
            :key="account.username"
            class="login-account"
            type="button"
            :disabled="submitting"
            :aria-label="`填入${account.shopName}账号`"
            @click="fillAccount(account)"
          >
            <strong>{{ account.shopName }}</strong>
            <span>{{ account.username }} / {{ account.password }}</span>
          </button>
        </section>
      </div>
    </div>
  </main>
</template>

<style scoped>
.login-page {
  display: grid;
  min-height: 100svh;
  place-items: center;
  padding: 1.25rem;
}

.login-shell {
  width: min(100%, 45rem);
  overflow: hidden;
  border: 1px solid var(--demo-line);
  border-radius: .9rem;
  background: var(--demo-paper);
}

.login-header {
  display: flex;
  align-items: center;
  gap: .6rem;
  padding: 1rem clamp(1rem, 4vw, 2rem);
  color: #f2f6ff;
  background: var(--demo-navy);
  font-weight: 670;
}

.login-mark {
  display: grid;
  width: 2rem;
  height: 2rem;
  place-items: center;
  border-radius: .5rem;
  background: var(--demo-blue);
}

.login-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(12rem, .85fr);
}

.login-form-section,
.login-accounts {
  padding: clamp(1rem, 4vw, 2rem);
}

.login-form-section h1 { margin-bottom: 1.05rem; font-size: 1.55rem; }
.login-form { display: grid; gap: .85rem; }
.login-field { display: grid; gap: .3rem; font-size: .875rem; font-weight: 620; }

.login-field input {
  width: 100%;
  min-height: 2.5rem;
  padding: .5rem .65rem;
  border: 1px solid var(--demo-line);
  border-radius: .4rem;
  color: var(--demo-ink);
  background: #fff;
  font-size: 1rem;
}

.login-error { color: var(--demo-danger); font-size: .875rem; }
.login-store-link { display: inline-block; margin-top: .8rem; color: var(--demo-blue); font-size: .875rem; }
.login-store-link:hover { text-decoration: underline; }

.login-accounts {
  display: flex;
  flex-direction: column;
  gap: .65rem;
  border-left: 1px solid var(--demo-line);
  background: #f7f9fe;
}

.login-accounts h2 { color: var(--demo-muted); font-size: .875rem; }

.login-account {
  display: grid;
  gap: .15rem;
  padding: .6rem .75rem;
  border: 1px solid var(--demo-line);
  border-radius: .42rem;
  color: var(--demo-ink);
  background: #fff;
  text-align: left;
}

.login-account:hover:not(:disabled) { border-color: #a4bbec; }
.login-account span { color: var(--demo-muted); font-size: .8rem; }

@media (max-width: 580px) {
  .login-body { grid-template-columns: minmax(0, 1fr); }
  .login-accounts { border-top: 1px solid var(--demo-line); border-left: 0; }
}
</style>
