const yuan = new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' })

export function formatPrice(cents: number): string {
  return yuan.format(cents / 100)
}
