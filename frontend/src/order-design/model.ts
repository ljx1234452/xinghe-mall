import blueNotebook from './images/notebook-blue.jpg?inline'
import greenNotebook from './images/notebook-green.jpg?inline'
import penSet from './images/pen-set.jpg?inline'

export type ShopId = 'a' | 'b'
export type Role = 'customer' | 'merchant'
export type OrderStatus = 'pending' | 'shipped' | 'completed' | 'cancelled'
export interface Variant {
  id: string
  name: string
  price: number
  stock: number
  image: string
}
export interface CatalogItem {
  shopId: ShopId
  shopName: string
  name: string
  description: string
  enabled: boolean
  published: boolean
  variants: Variant[]
}
export interface Address { recipient: string; phone: string; address: string }
export interface SavedAddress { id: string; delivery: Address }
export interface OrderLine { lineNumber?: number; itemName: string; variantName?: string | null; price: number; quantity: number; image?: string }
export interface CartAdd { shopId: string; productId: string; variantId: string | null; quantity: number; requestId?: string }
export interface CartItem extends CartAdd, OrderLine {
  id: string; shopName: string; stock: number; unavailable: string; variantName: string; image: string
}
export interface CartSelection { id: string; quantity: number; confirmedPrice: number }
export interface Shipping { carrier: string; tracking: string }
export interface Cancellation { by: Role; reason: string }
export interface CancelRequest {
  id: string; status: 'pending' | 'approved' | 'rejected'; reason: string; reviewReason?: string | null; requestedAt: number; reviewedAt?: number | null
}
export type OrderAction = { type: 'ship'; shipping: Shipping } | { type: 'cancel'; reason: string } | { type: 'receive' }
  | { type: 'approve-cancel'; requestId: string } | { type: 'reject-cancel'; requestId: string; reason: string }
export const cancellationReasonLimit = 200
export interface OrderView {
  items?: OrderLine[]
  totalCents?: number
  number: string
  shopId: string
  shopName: string
  itemName: string
  variantName: string
  image: string
  price: number
  quantity: number
  address: Address
  buyer?: { username: string; nickname: string }
  cancellation?: Cancellation
  cancelRequest?: CancelRequest
  status: OrderStatus
  createdAt: number
  shipping?: Shipping
  shippedAt?: number
  closedAt?: number
}
export interface Order extends OrderView {
  requestId: string
  owner: string
  shopId: ShopId
  optionId: string
}
export interface CheckoutRequest extends Address {
  requestId: string
  shopId: string
  optionId: string
  quantity: number
  confirmedPrice: number
}
export interface Customer { username: string; nickname: string }

export const statusLabels: Record<OrderStatus, string> = {
  pending: '待发货', shipped: '已发货', completed: '已完成', cancelled: '已取消',
}
export const statuses = ['pending', 'shipped', 'completed', 'cancelled'] as const
export const exampleAddress: Address = { recipient: '林小满', phone: '13800000000', address: '示例市青屿区星河路 18 号 2 单元 301（演示地址）' }
export const examples = [
  { username: 'customer-a', nickname: '小满', password: 'demo-order' },
  { username: 'customer-b', nickname: '阿澄', password: 'demo-order' },
]
export const shops: ShopId[] = ['a', 'b']

export function initialCatalog(): Record<ShopId, CatalogItem> {
  return {
    a: {
      shopId: 'a', shopName: '青屿文具', name: '织纹布面笔记本',
      description: 'A5 布面精装，内页平摊书写。用来记录日常、整理笔记，或随身带上旅途。',
      enabled: true, published: true,
      variants: [
        { id: 'blue', name: '深海蓝', price: 3290, stock: 12, image: blueNotebook },
        { id: 'green', name: '苔原绿', price: 3590, stock: 5, image: greenNotebook },
        { id: 'grid', name: '深海蓝（方格）', price: 3290, stock: 0, image: blueNotebook },
      ],
    },
    b: {
      shopId: 'b', shopName: '山岚杂货', name: '复古色中性笔组合',
      description: '0.5 mm 笔尖，四支一组，适合手账、书写和笔记标记。',
      enabled: true, published: true,
      variants: [{ id: 'single', name: '', price: 2490, stock: 9, image: penSet }],
    },
  }
}

export function initialOrders(catalog: Record<ShopId, CatalogItem>): Order[] {
  const item = catalog.b
  const option = item.variants[0]
  const createdAt = Date.now() - 3 * 86_400_000
  return [{
    number: 'XH-DEMO-001', requestId: 'seed', owner: examples[0].username, shopId: item.shopId, shopName: item.shopName,
    itemName: item.name, optionId: option.id, variantName: option.name, image: option.image,
    price: option.price, quantity: 1, address: { ...exampleAddress }, status: 'completed', createdAt,
    shipping: { carrier: '示例快递', tracking: 'DEMO88910001' },
    shippedAt: createdAt + 86_400_000, closedAt: createdAt + 2 * 86_400_000,
  }]
}

export type CheckoutResult = { order: OrderView } | { error: string; latestPrice?: number; available?: number; latestPrices?: Record<string, number> }

export function placeOrder(catalog: Record<ShopId, CatalogItem>, orders: Order[], owner: string, input: CheckoutRequest): CheckoutResult {
  const existing = orders.find(order => order.owner === owner && order.requestId === input.requestId)
  if (existing) return { order: existing }
  if (input.shopId !== 'a' && input.shopId !== 'b') return { error: '店铺暂不可用。' }
  const item = catalog[input.shopId]
  if (!item.enabled) return { error: '店铺暂时停止接单，请稍后再试。' }
  if (!item.published) return { error: '商品已下架，请返回店铺查看其他商品。' }
  const option = item.variants.find(variant => variant.id === input.optionId)
  if (!option) return { error: '该款式已不可选，请返回商品详情重新选款。' }
  if (!Number.isSafeInteger(input.quantity) || input.quantity < 1) return { error: '请输入有效的购买数量。' }
  if (option.stock < input.quantity) return { error: '可售数量已变化，请调整数量后再提交。', available: option.stock }
  if (option.price !== input.confirmedPrice) return { error: '商品售价已更新，请核对最新金额后重新提交。', latestPrice: option.price }
  const address = { recipient: input.recipient.trim(), phone: input.phone.trim(), address: input.address.trim() }
  if (!address.recipient || !address.address || !/^1\d{10}$/.test(address.phone)) return { error: '请核对收货人、11 位手机号和详细地址。' }
  const createdAt = Date.now()
  const order: Order = {
    number: `XH${dateKey(createdAt).replaceAll('-', '')}${String(orders.length + 1).padStart(4, '0')}`,
    requestId: input.requestId, owner, shopId: input.shopId, shopName: item.shopName, itemName: item.name,
    optionId: option.id, variantName: option.name, image: option.image, price: option.price, quantity: input.quantity,
    address, status: 'pending', createdAt,
  }
  option.stock -= input.quantity
  orders.unshift(order)
  return { order }
}

export function cancelOrder(catalog: Record<ShopId, CatalogItem>, order: Order, cancellation: Cancellation) {
  if (order.status !== 'pending') return '订单状态已变化，请查看最新详情。'
  const option = catalog[order.shopId].variants.find(variant => variant.id === order.optionId)
  if (!option) return '暂时无法定位原款库存，请稍后重试。'
  option.stock += order.quantity
  order.status = 'cancelled'
  order.closedAt = Date.now()
  order.cancellation = cancellation
}

export function shipOrder(order: Order, shipping: Shipping) {
  if (order.status !== 'pending') return '订单状态已变化，当前无法发货。'
  const carrier = shipping.carrier.trim()
  const tracking = shipping.tracking.trim()
  if (!carrier || !tracking) return '请填写快递公司和运单号。'
  order.shipping = { carrier, tracking }
  order.status = 'shipped'
  order.shippedAt = Date.now()
}

export function receiveOrder(order: Order) {
  if (order.status !== 'shipped') return '订单状态已变化，请查看最新详情。'
  order.status = 'completed'
  order.closedAt = Date.now()
}

const currency = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' })
const time = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short', hourCycle: 'h23',
})
export const amount = (cents: number) => currency.format(cents / 100)
export const orderItems = (order: OrderView): OrderLine[] => order.items?.length ? order.items : [order]
export const orderTotal = (order: OrderView) => order.totalCents ?? orderItems(order).reduce((sum, item) => sum + item.price * item.quantity, 0)
export const waitingForCancelApproval = (order: OrderView) => order.status === 'pending' && order.cancelRequest?.status === 'pending'
export const orderStatusText = (order: OrderView) => waitingForCancelApproval(order) ? '取消待审批' : statusLabels[order.status]
export const dateTime = (stamp: number) => time.format(stamp)
export const dateKey = (stamp: number) => dateTime(stamp).slice(0, 10)
