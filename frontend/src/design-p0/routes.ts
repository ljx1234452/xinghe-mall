import { defaultQuery, type ListQuery } from './model'

export type ProductRoute = 'new' | 'edit' | 'preview'
export type Route = { kind: 'list' | 'new' } | { kind: 'edit' | 'preview'; id: string }
  | { kind: 'shop'; shop: string; id?: string }
  | { kind: 'orders'; number?: string }
  | { kind: 'after-sales'; id?: string }
  | { kind: 'support' }

export interface ShopFilters { keyword: string; inStock: boolean }

function decodeSegment(value = '') {
  try { return decodeURIComponent(value) } catch { return '' }
}

const stockFromUrl = { in: 'inStock', out: 'outOfStock' } as const
const sortableFields = { nameAsc: 'nameAsc', nameDesc: 'nameDesc', priceAsc: 'priceAsc', priceDesc: 'priceDesc', stockAsc: 'stockAsc', stockDesc: 'stockDesc' } as const
const sortFromUrl = { updatedAsc: 'oldest', ...sortableFields } as const
const stockToUrl = { all: 'all', inStock: 'in', outOfStock: 'out' } as const
const sortToUrl = { newest: 'updatedDesc', oldest: 'updatedAsc', ...sortableFields } as const

function parseChoice<T extends string>(value: string | null, choices: Record<string, T>, fallback: T): T {
  return value && Object.hasOwn(choices, value) ? choices[value] : fallback
}

function parsePriceBound(value: string | null) {
  return value && /^\d{1,9}$/.test(value) ? Number(value) : undefined
}

export function readRoute(hash: string): { route: Route; query: ListQuery } {
  const [path, search] = hash.replace(/^#/, '').split('?')
  const params = new URLSearchParams(search)
  const status = params.get('status')
  const page = Number(params.get('page'))
  const min = parsePriceBound(params.get('minPriceCents'))
  const max = parsePriceBound(params.get('maxPriceCents'))
  const validPriceRange = min === undefined || max === undefined || min <= max
  const query: ListQuery = {
    keyword: (params.get('q') ?? '').trim(),
    status: status === 'published' || status === 'unpublished' ? status : 'all',
    inventory: parseChoice<ListQuery['inventory']>(params.get('stock'), stockFromUrl, 'all'),
    sort: parseChoice<ListQuery['sort']>(params.get('sort'), sortFromUrl, 'newest'),
    minPriceCents: validPriceRange ? min : undefined,
    maxPriceCents: validPriceRange ? max : undefined,
    page: Number.isSafeInteger(page) && page > 0 ? page : 1,
    pageSize: params.get('pageSize') === '50' ? 50 : 20,
  }
  const [section, id, action, ...rest] = path.split('/')
  if (section === 'shop') {
    return { route: { kind: 'shop', shop: rest.length ? '' : decodeSegment(id), id: decodeSegment(action) || undefined }, query }
  }
  if (section === 'orders' && !action && !rest.length) {
    return { route: { kind: 'orders', number: decodeSegment(id) || undefined }, query }
  }
  if (section === 'after-sales' && !action && !rest.length) {
    return { route: { kind: 'after-sales', id: decodeSegment(id) || undefined }, query }
  }
  if (section === 'support' && !id) return { route: { kind: 'support' }, query }
  if (section === 'products') {
    if (id === 'new' && !action) return { route: { kind: 'new' }, query }
    if (id && !rest.length && (action === 'edit' || action === 'preview')) {
      return { route: { kind: action, id }, query }
    }
  }
  return { route: { kind: 'list' }, query }
}

export function ordersHref(number?: string) {
  return number ? `#orders/${encodeURIComponent(number)}` : '#orders'
}

export function afterSalesHref(id?: string) {
  return id ? `#after-sales/${encodeURIComponent(id)}` : '#after-sales'
}

export function readShopFilters(hash: string): ShopFilters {
  const params = new URLSearchParams(hash.split('?', 2)[1])
  return { keyword: (params.get('q') ?? '').trim(), inStock: params.get('inStock') === '1' }
}

export function shopHref(shop: string, id?: string, filters?: ShopFilters) {
  const params = new URLSearchParams()
  if (filters?.keyword) params.set('q', filters.keyword)
  if (filters?.inStock) params.set('inStock', '1')
  const path = `#shop/${encodeURIComponent(shop)}${id ? `/${encodeURIComponent(id)}` : ''}`
  return params.size ? `${path}?${params}` : path
}

export function queryParams(query: ListQuery) {
  const params = new URLSearchParams()
  if (query.keyword) params.set('q', query.keyword)
  if (query.status !== 'all') params.set('status', query.status)
  if (query.inventory !== 'all') params.set('stock', stockToUrl[query.inventory])
  if (query.sort !== 'newest') params.set('sort', sortToUrl[query.sort])
  if (query.minPriceCents !== undefined) params.set('minPriceCents', String(query.minPriceCents))
  if (query.maxPriceCents !== undefined) params.set('maxPriceCents', String(query.maxPriceCents))
  if (query.page !== 1) params.set('page', String(query.page))
  if (query.pageSize !== 20) params.set('pageSize', String(query.pageSize))
  return params
}

export function routeHref(route: Route, query: ListQuery = defaultQuery) {
  const params = queryParams(query)
  const suffix = params.size > 0 ? `?${params}` : ''
  switch (route.kind) {
    case 'shop': return shopHref(route.shop, route.id)
    case 'orders': return ordersHref(route.number)
    case 'after-sales': return afterSalesHref(route.id)
    case 'support': return '#support'
    case 'edit':
    case 'preview': return `#products/${route.id}/${route.kind}${suffix}`
    case 'new': return `#products/new${suffix}`
    case 'list': return `#products${suffix}`
  }
}
