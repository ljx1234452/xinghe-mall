/**
 * A 端平台管理后台 Hash 路由与跨端跳转链接工具：
 * 解析店铺列表（`#shops`）、商家账号（`#accounts`）、顾客管理（`#customers`）、店铺详情（`#shops/:id`），
 * 并提供跳往真实 B 端登录页（`/live.html`）与 C 端公开店铺页的跨端入口地址。
 */
export type PreviewKind = 'merchant-preview' | 'shop-preview'
export type PlatformRoute = { kind: 'shops' } | { kind: 'accounts' } | { kind: 'customers' }
  | { kind: 'shop' | PreviewKind; id: string }

export function readRoute(hash: string): PlatformRoute {
  if (hash === '#customers') return { kind: 'customers' }
  if (hash === '#accounts') return { kind: 'accounts' }
  const match = /^#(shops|merchant-preview|shop-preview)\/([a-z0-9-]+)$/.exec(hash)
  if (match) {
    const kind = match[1] === 'shops' ? 'shop' : match[1] as PreviewKind
    return { kind, id: match[2] }
  }
  return { kind: 'shops' }
}

export function shopDetailHref(id: string) {
  return `#shops/${id}`
}

export function previewHref(kind: PreviewKind, id: string) {
  return `#${kind}/${id}`
}

export const liveMerchantHref = '/live.html'

export function liveShopHref(id: string) {
  return `/index.html#shop/${encodeURIComponent(id)}`
}
