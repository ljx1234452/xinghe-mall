/**
 * 纯前端内存态交互原型页面挂载入口（OrderDesign.vue）。
 */
import { createApp } from 'vue'
import OrderDesign from './OrderDesign.vue'
import './orders.css'
import './prototype.css'

createApp(OrderDesign).mount('#app')
