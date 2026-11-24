import { createApp } from 'vue'
import LiveOrders from './LiveOrders.vue'
import { ordersHref } from '../design-p0/routes'
import './orders.css'

const previous = /^#merchant(?:\/([^/]+))?$/.exec(window.location.hash)
if (previous) {
  let number: string | undefined
  try { number = previous[1] ? decodeURIComponent(previous[1]) : undefined } catch { /* Use the order list. */ }
  window.location.replace('/live.html' + ordersHref(number))
} else {
  createApp(LiveOrders).mount('#app')
}
