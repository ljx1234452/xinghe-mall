import { createApp } from 'vue'
import DesignApp from './DesignApp.vue'
import './shell.css'

if (import.meta.env.MODE !== 'prototype' && /^#shop(?:\/|$)/.test(window.location.hash)) {
  window.location.replace('/index.html' + window.location.hash)
} else {
  createApp(DesignApp).mount('#app')
}
