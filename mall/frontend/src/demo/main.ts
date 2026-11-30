import { createApp } from 'vue'
import DemoApp from './DemoApp.vue'
import './demo.css'

const mount = document.querySelector<HTMLElement>('#app')
if (mount) createApp(DemoApp, { live: mount.dataset.mode === 'live' }).mount(mount)
