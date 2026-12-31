import {
  createProduct, getMerchantSession, getPublicShops, getShopCatalog, getShopProduct,
  listMerchantProducts, setPublished, updateProduct, type Product, type ReadyMerchantSession,
} from '../product-api'
import type { DemoProduct, DemoProductInput } from './demo-products'

export type { MerchantSession } from '../product-api'

function normalizeProduct(product: Product): DemoProduct {
  return {
    ...product,
    imageUrl: product.imageUrl ?? '',
    description: product.description ?? '',
    updatedAt: product.updatedAt ?? '',
  }
}

function toProductForm({ priceCents, ...input }: DemoProductInput) {
  const wholeYuan = Math.trunc(priceCents / 100)
  const remainingCents = String(priceCents % 100).padStart(2, '0')
  return { ...input, price: `${wholeYuan}.${remainingCents}` }
}

export const getLiveSession = getMerchantSession

export async function loadLiveProducts(): Promise<DemoProduct[]> {
  return (await listMerchantProducts()).map(normalizeProduct)
}

export async function createLiveProduct(session: ReadyMerchantSession, input: DemoProductInput): Promise<DemoProduct> {
  return normalizeProduct(await createProduct(session, toProductForm(input)))
}

export async function updateLiveProduct(session: ReadyMerchantSession, id: string, input: DemoProductInput): Promise<DemoProduct> {
  return normalizeProduct(await updateProduct(session, id, toProductForm(input)))
}

export async function setLiveProductPublished(session: ReadyMerchantSession, id: string, published: boolean): Promise<void> {
  await setPublished(session, { id }, published)
}

export async function loadLiveShopCatalog(shopId: string): Promise<{ shopName: string; products: DemoProduct[] }> {
  const catalog = await getShopCatalog(shopId)
  return { shopName: catalog.shopName, products: catalog.products.map(normalizeProduct) }
}

export async function loadLiveShopProduct(shopId: string, id: string): Promise<DemoProduct | null> {
  const product = await getShopProduct(shopId, id)
  return product ? normalizeProduct(product) : null
}

export async function loadLiveShops(): Promise<{ id: string; name: string }[]> {
  return getPublicShops()
}
