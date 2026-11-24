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
  return `/live.html#shop/${encodeURIComponent(id)}`
}
