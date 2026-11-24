import { createApp } from 'vue'
import PlatformApp from './PlatformApp.vue'
import './platform.css'

const live = import.meta.env.MODE !== 'platform-preview'
if (!live) document.title = '星河商城 · 平台管理原型'
createApp(PlatformApp, { live }).mount('#app')
