import { createApp } from 'vue'
import DesignApp from './DesignApp.vue'
import './shell.css'

const app = document.querySelector<HTMLElement>('#app')!
createApp(DesignApp, { live: app.dataset.mode === 'live' }).mount(app)
