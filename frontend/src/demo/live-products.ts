import {
  checkResponse, createProduct, getMerchantSession, getPublicShops, getShopCatalog, getShopProduct,
  listMerchantProducts, loginBlockMessage, postSessionForm, setPublished, submitLogin, updateProduct,
  type MerchantSession, type Product, type SessionCsrf,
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

export class MerchantSignInError extends Error {}

export async function signIn(username: string, password: string): Promise<MerchantSession> {
  const response = await submitLogin('/login', '/api/session/csrf', username, password)
  const blocked = loginBlockMessage(response)
  if (blocked) throw new MerchantSignInError(blocked)
  if (response.status === 403) throw new MerchantSignInError('登录校验失败，请重新点击登录。')
  await checkResponse(response)
  if (response.redirected && new URL(response.url).searchParams.has('error')) {
    throw new MerchantSignInError('用户名或密码错误。')
  }
  const session = await getLiveSession()
  if (!session) throw new MerchantSignInError('登录会话已失效，请重新点击登录。')
  return session
}

export async function signOut(session: SessionCsrf): Promise<void> {
  await checkResponse(await postSessionForm('/logout', session))
}

export async function loadLiveProducts(): Promise<DemoProduct[]> {
  return (await listMerchantProducts()).map(normalizeProduct)
}

export async function createLiveProduct(session: MerchantSession, input: DemoProductInput): Promise<DemoProduct> {
  return normalizeProduct(await createProduct(session, toProductForm(input)))
}

export async function updateLiveProduct(session: MerchantSession, id: string, input: DemoProductInput): Promise<DemoProduct> {
  return normalizeProduct(await updateProduct(session, id, toProductForm(input)))
}

export async function setLiveProductPublished(session: MerchantSession, id: string, published: boolean): Promise<void> {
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
