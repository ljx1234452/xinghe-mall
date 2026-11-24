import { readFile, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import vue from '@vitejs/plugin-vue'
import { build } from 'vite'

const fromScript = path => fileURLToPath(new URL(path, import.meta.url))
const platform = process.argv.includes('--platform')
const orders = process.argv.includes('--orders')
const entryPage = orders ? '../orders-design.html' : platform ? '../platform.html' : '../p0-design.html'
const outputPage = orders ? '../../docs/星河商城-顾客与订单交互原型.html'
  : platform ? '../../docs/星河商城-A端平台管理交互原型.html' : '../../docs/星河商城-P0交互原型.html'
const result = await build({
  configFile: false,
  mode: platform ? 'platform-preview' : 'production',
  root: fromScript('../'),
  base: './',
  publicDir: false,
  plugins: [vue()],
  build: {
    write: false,
    modulePreload: false,
    cssCodeSplit: false,
    rollupOptions: { input: fromScript(entryPage) },
  },
})

const output = (Array.isArray(result) ? result : [result]).flatMap(bundle => bundle.output)
const html = output.find(file => file.type === 'asset' && file.fileName.endsWith('.html'))
const css = output.find(file => file.type === 'asset' && file.fileName.endsWith('.css'))
const entry = output.find(file => file.type === 'chunk' && file.isEntry)
if (!html || !css || !entry || entry.imports.length || entry.dynamicImports.length) {
  throw new Error('预期生成一个页面、一个样式和一个无外部模块的入口。')
}

let script = entry.code.replaceAll(/<\/script/gi, '<\\/script')
if (!platform && !orders) {
  const cover = await readFile(fromScript('../public/demo-assets/cloud-desk-mat.webp'))
  script = script.replaceAll('./demo-assets/cloud-desk-mat.webp', `data:image/webp;base64,${cover.toString('base64')}`)
}
const standalone = String(html.source)
  .replace(/<link[^>]+rel="stylesheet"[^>]*>/, () => `<style>${css.source}</style>`)
  .replace(/<script[^>]+type="module"[^>]*><\/script>/, () => `<script type="module">${script}</script>`)

const destination = fromScript(outputPage)
await writeFile(destination, standalone, 'utf8')
console.log(destination)
