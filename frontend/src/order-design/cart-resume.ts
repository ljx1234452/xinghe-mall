import type { CartAdd } from './model'

export interface CartDraft extends CartAdd {
  requestId: string
  itemName?: string
  variantName?: string
}

const pendingKey = 'xinghe-cart-add'
const noticeKey = 'xinghe-cart-added'

export function cartHref(shop?: string) {
  return `/orders.html${shop ? '?' + new URLSearchParams({ shop }) : ''}#cart`
}

export function resumeCartAfterLogin(input: CartDraft) {
  const params = new URLSearchParams({ shop: input.shopId, product: input.productId })
  if (input.variantId) params.set('variant', input.variantId)
  return `/orders.html?${params}#add-to-cart`
}

function read(key: string, shop: string, product: string): CartDraft | undefined {
  const value = sessionStorage.getItem(key)
  if (!value) return
  try {
    const input = JSON.parse(value) as CartDraft
    if (input?.shopId === shop && input.productId === product) return input
  } catch { sessionStorage.removeItem(key) }
}

export const savePendingCart = (input: CartDraft) => sessionStorage.setItem(pendingKey, JSON.stringify(input))

export function readPendingCart(shop: string, product: string) {
  const input = read(pendingKey, shop, product)
  if (input && !input.requestId) {
    input.requestId = crypto.randomUUID()
    savePendingCart(input)
  }
  return input
}

export function clearPendingCart(input: CartDraft) {
  if (read(pendingKey, input.shopId, input.productId)?.requestId === input.requestId) sessionStorage.removeItem(pendingKey)
}

export function takeCartNotice(shop: string, product: string) {
  const notice = read(noticeKey, shop, product)
  if (notice) sessionStorage.removeItem(noticeKey)
  return notice
}

export const saveCartNotice = (input: CartDraft) => sessionStorage.setItem(noticeKey, JSON.stringify(input))
