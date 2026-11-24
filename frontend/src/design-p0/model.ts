export interface ProductVariant {
  id?: string
  name: string
  priceCents: number
  stock: number
  imageUrl: string
}

export interface ProductInput {
  name: string
  priceCents: number
  stock: number
  published: boolean
  imageUrl: string
  description: string
  variants?: ProductVariant[]
}

export interface Product extends ProductInput {
  id: string
  updatedAt: string
  revision: number | string
  maxPriceCents?: number
  variantCount?: number
  outOfStockVariantCount?: number
}

export type PublicationItem = Pick<Product, 'id' | 'name' | 'stock' | 'published' | 'revision'>
export type PublicationOutcome = 'saved' | 'skipped' | 'missing' | 'conflict' | 'failed'
export type PublicationResult = { id: string; state: PublicationOutcome }

interface MockProduct extends Product {
  revision: number
}

export interface ListQuery {
  keyword: string
  status: 'all' | 'published' | 'unpublished'
  inventory: 'all' | 'inStock' | 'outOfStock'
  sort: 'newest' | 'oldest' | 'nameAsc' | 'nameDesc' | 'priceAsc' | 'priceDesc' | 'stockAsc' | 'stockDesc'
  minPriceCents?: number
  maxPriceCents?: number
  page: number
  pageSize: 20 | 50
}

export interface ProductPage {
  items: Product[]
  total: number
  counts: { all: number; published: number; unpublished: number }
  shopTotal: number
  page: number
}

export const shops = {
  a: { name: '青屿文具', mark: '青', category: '纸笔与桌面好物' },
  b: { name: '山岚杂货', mark: '山', category: '日常器物与家居杂货' },
} as const

export type ShopId = keyof typeof shops
export const shopIds: ShopId[] = ['a', 'b']
export const defaultQuery: ListQuery = {
  keyword: '', status: 'all', inventory: 'all', sort: 'newest', page: 1, pageSize: 20,
}

const deskMat = './demo-assets/cloud-desk-mat.webp'
const stationery = [
  '云朵护腕桌垫', '雾蓝网格手账', '青柚便签组 · 草稿', '松烟中性笔套装', '淡墨书签尺',
  '象牙白活页本', '日落黄长尾夹', '晚星纸胶带', '棉纸文稿袋', '低饱和荧光笔',
  '线装方格本', '薄荷简约笔袋', '石墨速写本', '栗色手账夹', '棉麻收纳袋',
  '极细勾线笔', '青瓷笔筒', '木质桌面笔架', '月历计划贴', '砂白文件夹',
  '雾蓝周计划本', '纸质标签 100%_', '青屿信笺套装', '雾蓝方格本', '橄榄绿便签',
  '透明索引贴', '轻便算盘尺', '原木印章托', '月白书衣', '棕色绘图铅笔',
  '山茶插页卡', '雾蓝书签组', '北岛软抄本', '竹纹便签座', '陶白修正带',
  '素色牛皮纸袋', '钴蓝万用尺', '长页书写垫板', '豆沙红档案袋', '青灰笔记夹',
  '细纹书写纸', '方孔活页替芯', '米灰信封组', '松木便签夹', '折页月计划',
  '交叉纹文件盒', '晨光分隔卡', '函套空白本', '横线读书卡', '翡翠回形针',
  '年度计划台历', '雾蓝窄版手账', '墨蓝方格纸', '青灰铅笔套',
]
const homeGoods = [
  '砂岩陶瓷杯', '棉麻杯垫', '白瓷餐盘 · 草稿', '胡桃木托盘', '亚麻茶巾',
  '素色香薰罐', '水纹玻璃杯', '山岚收纳篮', '针织午休毯', '圆边竹餐匙',
  '浅灰随行袋', '墨绿水壶', '藤编餐垫', '浅陶色花器', '米白置物盒',
  '砂白皂碟', '橡木衣钩', '松石小碗', '松纹门垫', '茶色双层杯',
  '山白折叠伞', '灰雾餐桌布', '麻布抽绳袋', '浅木筷架', '麦白便当袋', '深棕置物盘',
]

function seedShop(shop: ShopId, names: string[]): MockProduct[] {
  return names.map((name, index) => ({
    id: `${shop.toUpperCase()}-${String(index + 1).padStart(4, '0')}`,
    name,
    priceCents: index === 0 ? 3990 : [1590, 2990, 4200, 1650, 8900][index % 5],
    stock: index === 0 ? 12 : index % 6 === 1 ? 0 : (index * 7) % 86 + 3,
    published: index % 4 !== 2,
    imageUrl: shop === 'a' && index === 0 ? deskMat : '',
    variants: shop === 'a' && index === 0 ? [
      { id: 'A-0001-L', name: '标准款', priceCents: 3990, stock: 12, imageUrl: deskMat },
      { id: 'A-0001-XL', name: '加宽款', priceCents: 5990, stock: 0, imageUrl: '' },
    ] : undefined,
    description: shop === 'a' && index === 0
      ? '雾蓝色云朵造型，柔软承托手腕。适合书桌与办公桌日常使用。'
      : `${name.replace(' · 草稿', '')}，适合日常使用。`,
    updatedAt: new Date(Date.UTC(2026, 10, 21, 2, 36) - Math.floor(index / 2) * 6_000_000).toISOString(),
    revision: 1,
  }))
}

type Catalog = Record<ShopId, MockProduct[]>
const catalogKey = 'xinghe-p0-design-catalog-v1'
let catalog: Catalog = { a: seedShop('a', stationery), b: seedShop('b', homeGoods) }
let useStorage = true

function readCatalog(): Catalog {
  if (useStorage) {
    try {
      const saved = localStorage.getItem(catalogKey)
      if (saved) {
        const candidate = JSON.parse(saved) as Catalog
        if (Array.isArray(candidate.a) && Array.isArray(candidate.b)) catalog = candidate
      }
    } catch {
      useStorage = false
    }
  }
  return catalog
}

function writeCatalog(value: Catalog) {
  catalog = value
  if (useStorage) {
    try { localStorage.setItem(catalogKey, JSON.stringify(value)) }
    catch { useStorage = false }
  }
}

export function resetCatalog() {
  writeCatalog({ a: seedShop('a', stationery), b: seedShop('b', homeGoods) })
}

export function emptyShop(shop: ShopId) {
  writeCatalog({ ...readCatalog(), [shop]: [] })
}

const asciiLower = (value: string) => value.replace(/[A-Z]/g, letter => letter.toLowerCase())

export function matchesQuery(product: Product, query: ListQuery) {
  const keyword = asciiLower(query.keyword.trim())
  const matchesText = !keyword || asciiLower(product.name).includes(keyword) || asciiLower(product.id) === keyword
  const matchesStock = query.inventory === 'all' || (query.inventory === 'inStock' ? product.stock > 0 : product.stock === 0)
  const matchesStatus = query.status === 'all' || product.published === (query.status === 'published')
  if (!matchesText || !matchesStock || !matchesStatus) return false
  if (query.minPriceCents === undefined && query.maxPriceCents === undefined) return true
  const lower = query.minPriceCents ?? 0
  const upper = query.maxPriceCents ?? Infinity
  if (product.variants?.length) {
    return product.variants.some(variant => variant.priceCents >= lower && variant.priceCents <= upper)
  }
  return product.priceCents >= lower && product.priceCents <= upper
}

const productNames = new Intl.Collator('zh-CN')

const sortFunctions: Record<ListQuery['sort'], (a: Product, b: Product) => number> = {
  newest: (a, b) => b.updatedAt.localeCompare(a.updatedAt),
  oldest: (a, b) => a.updatedAt.localeCompare(b.updatedAt),
  nameAsc: (a, b) => productNames.compare(a.name, b.name),
  nameDesc: (a, b) => productNames.compare(b.name, a.name),
  priceAsc: (a, b) => a.priceCents - b.priceCents,
  priceDesc: (a, b) => highestPrice(b) - highestPrice(a),
  stockAsc: (a, b) => a.stock - b.stock,
  stockDesc: (a, b) => b.stock - a.stock,
}

export function getPage(shop: ShopId, query: ListQuery): ProductPage {
  const products = readCatalog()[shop]
  const candidates = products.filter(product => matchesQuery(product, { ...query, status: 'all' }))
  const published = candidates.filter(product => product.published).length
  const counts = { all: candidates.length, published, unpublished: candidates.length - published }
  const sorted = candidates
    .filter(product => query.status === 'all' || product.published === (query.status === 'published'))
    .sort((a, b) => sortFunctions[query.sort](a, b) || a.id.localeCompare(b.id))
  const page = Math.min(query.page, Math.max(1, Math.ceil(sorted.length / query.pageSize)))
  const offset = (page - 1) * query.pageSize
  return { items: sorted.slice(offset, offset + query.pageSize), total: sorted.length, counts, shopTotal: products.length, page }
}

export const getProduct = (shop: ShopId, id: string) => readCatalog()[shop].find(product => product.id === id)

export function getPublicProducts(shop: ShopId) {
  return readCatalog()[shop].filter(product => product.published)
    .sort((a, b) => sortFunctions.newest(a, b) || a.id.localeCompare(b.id))
}

const isPublishedAndOutOfStock = (product: Product) => product.published && product.stock === 0

export function getOutOfStockPublications(shop: ShopId) {
  return readCatalog()[shop].filter(isPublishedAndOutOfStock)
}

export function createProduct(shop: ShopId, input: ProductInput) {
  const source = readCatalog()
  const product = {
    ...input, ...withVariantIds(input.variants),
    id: `${shop.toUpperCase()}-${crypto.randomUUID().slice(0, 8).toUpperCase()}`,
    revision: 1,
    updatedAt: new Date().toISOString(),
  }
  writeCatalog({ ...source, [shop]: [...source[shop], product] })
  return product
}

export type UpdateResult = { state: 'saved'; product: Product } | { state: 'missing' | 'conflict' }

function reviseProduct(product: MockProduct, input: Partial<ProductInput>): MockProduct {
  return { ...product, ...input, ...withVariantIds(input.variants), revision: product.revision + 1, updatedAt: new Date().toISOString() }
}

function withVariantIds(variants?: ProductVariant[]) {
  return variants === undefined ? {} : { variants: variants.map(variant => ({ ...variant, id: variant.id ?? crypto.randomUUID() })) }
}

export function updateProduct(shop: ShopId, id: string, revision: Product['revision'], input: Partial<ProductInput>): UpdateResult {
  const source = readCatalog()
  const previous = source[shop].find(product => product.id === id)
  if (!previous) return { state: 'missing' }
  if (previous.revision !== revision) return { state: 'conflict' }
  const product = reviseProduct(previous, input)
  writeCatalog({ ...source, [shop]: source[shop].map(item => item.id === id ? product : item) })
  return { state: 'saved', product }
}

export function updatePublications(
  shop: ShopId, targets: Pick<Product, 'id' | 'revision'>[], published: boolean,
  options: { onlyOutOfStock?: boolean } = {},
) {
  const source = readCatalog()
  const versions = new Map(targets.map(target => [target.id, target.revision]))
  const outcomes = new Map<string, PublicationOutcome>()
  let changed = false

  const products = source[shop].map(product => {
    const version = versions.get(product.id)
    if (version === undefined) return product
    if (product.published === published || (options.onlyOutOfStock && !isPublishedAndOutOfStock(product))) {
      outcomes.set(product.id, 'skipped')
      return product
    }
    if (product.revision !== version) {
      outcomes.set(product.id, 'conflict')
      return product
    }
    outcomes.set(product.id, 'saved')
    changed = true
    return reviseProduct(product, { published })
  })

  if (changed) writeCatalog({ ...source, [shop]: products })
  return targets.map(({ id }) => ({ id, state: outcomes.get(id) ?? 'missing' }))
}

export const priceLabel = (cents: number) => (cents / 100).toLocaleString('zh-CN', {
  style: 'currency', currency: 'CNY', minimumFractionDigits: 2,
})

export function highestPrice(product: Product) {
  if (product.maxPriceCents !== undefined) return product.maxPriceCents
  return Math.max(product.priceCents, ...(product.variants ?? []).map(variant => variant.priceCents))
}

export function variantCount(product: Product) {
  return product.variantCount ?? product.variants?.length ?? 0
}

export function hasPartialStock(product: Product) {
  return product.stock > 0 && (product.outOfStockVariantCount ?? product.variants?.filter(variant => !variant.stock).length ?? 0) > 0
}

export function priceRangeLabel(product: Product) {
  const high = highestPrice(product)
  return high === product.priceCents ? priceLabel(high) : `${priceLabel(product.priceCents)} – ${priceLabel(high)}`
}
