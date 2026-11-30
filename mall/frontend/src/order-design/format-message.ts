/**
 * 轻量级客服消息富文本解析器（安全 AST 方案，不使用 v-html 以杜绝 XSS）。
 * 将智能客服输出的 Markdown 子集及订单分组标题解析为块级（MessageBlock）与行内（InlineToken）节点，
 * 交由 AssistantMessageBody.vue 按模板渲染。
 */
export type InlineToken =
  | { kind: 'text'; text: string }
  | { kind: 'strong'; text: string }
  | { kind: 'code'; text: string }
  | { kind: 'em'; text: string }
  | { kind: 'sep' }

export type MessageBlock =
  | { kind: 'heading'; text: InlineToken[] }
  | { kind: 'paragraph'; lines: InlineToken[][] }
  | { kind: 'ordered-list'; start: number; items: InlineToken[][][] }
  | { kind: 'unordered-list'; items: InlineToken[][][] }
  | { kind: 'table'; headers: InlineToken[][]; rows: InlineToken[][][] }
  | { kind: 'divider' }

const HEADING_RE = /^#{1,6}\s+(.+?)\s*#*$/
const STANDALONE_BOLD_RE = /^\*\*([^*\n]+)\*\*[：:]?$/
// 识别如“待发货（2 笔）：”等电商订单状态分组行，提升为小标题展示
const STATUS_GROUP_RE = /^(?:待发货|已发货|已完成|已取消|售后中|退款中)(?:\s*[（(]\s*\d+\s*[笔单件条]?\s*[）)])?[：:]?$/
const DIVIDER_RE = /^(?:-{3,}|\*{3,}|_{3,})$/
const ORDERED_ITEM_RE = /^\s*(\d+)[.、)]\s+(.*)$/
const UNORDERED_ITEM_RE = /^\s*(?:[-*•]|·)\s+(.*)$/
const TABLE_SEP_RE = /^\s*\|?(?:\s*:?-{2,}:?\s*\|)+\s*:?-{2,}:?\s*\|?\s*$/

// 行内词法匹配：`行内代码`、**加粗**、__加粗__、紧凑包裹的 *斜体*，以及两侧带空格的竖线分隔符 ` | `
const INLINE_RE = /(`[^`\n]+`|\*\*[^*\n]+\*\*|__[^_\n]+__|(?<!\*)\*(?!\s)[^*\n]+?(?<!\s)\*(?!\*)|\s+\|\s+)/g

/** 将单行文本切分为行内样式 Token 序列 */
export function parseInline(raw: string): InlineToken[] {
  const tokens: InlineToken[] = []
  let last = 0
  for (const match of raw.matchAll(INLINE_RE)) {
    const index = match.index ?? 0
    if (index > last) tokens.push({ kind: 'text', text: raw.slice(last, index) })
    const part = match[0]
    if (part.startsWith('`') && part.endsWith('`') && part.length > 2) {
      tokens.push({ kind: 'code', text: part.slice(1, -1) })
    } else if ((part.startsWith('**') && part.endsWith('**')) || (part.startsWith('__') && part.endsWith('__'))) {
      tokens.push({ kind: 'strong', text: part.slice(2, -2) })
    } else if (part.startsWith('*') && part.endsWith('*') && part.length > 2) {
      tokens.push({ kind: 'em', text: part.slice(1, -1) })
    } else if (/^\s+\|\s+$/.test(part)) {
      tokens.push({ kind: 'sep' })
    } else {
      tokens.push({ kind: 'text', text: part })
    }
    last = index + part.length
  }
  if (last < raw.length) tokens.push({ kind: 'text', text: raw.slice(last) })
  return tokens
}

function splitTableRow(line: string): string[] {
  let trimmed = line.trim()
  if (trimmed.startsWith('|')) trimmed = trimmed.slice(1)
  if (trimmed.endsWith('|')) trimmed = trimmed.slice(0, -1)
  return trimmed.split('|').map(cell => cell.trim())
}

// 判断第 index 行是否开启了新的块级结构（用于决定列表续行或普通段落何时截断）
function isBlockStarter(lines: string[], index: number): boolean {
  const trimmed = lines[index].trim()
  if (!trimmed) return true
  if (
    trimmed.startsWith('```') ||
    HEADING_RE.test(trimmed) ||
    STANDALONE_BOLD_RE.test(trimmed) ||
    STATUS_GROUP_RE.test(trimmed) ||
    DIVIDER_RE.test(trimmed)
  ) return true
  if (ORDERED_ITEM_RE.test(lines[index]) || UNORDERED_ITEM_RE.test(lines[index])) return true
  if (trimmed.includes('|') && index + 1 < lines.length && TABLE_SEP_RE.test(lines[index + 1])) return true
  return false
}

/** 将完整消息文本按行扫描，归并为标题、列表、表格、分割线与多行段落块 */
export function parseMessageBlocks(input: string): MessageBlock[] {
  const lines = input.replace(/\r\n?/g, '\n').split('\n')
  const blocks: MessageBlock[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]
    const trimmed = line.trim()

    if (!trimmed) {
      i++
      continue
    }

    // 围栏代码块：剥离 ``` 标记，将内部非空行作为等宽代码段落平铺展示
    if (trimmed.startsWith('```')) {
      i++
      const codeLines: InlineToken[][] = []
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        if (lines[i].trim()) codeLines.push([{ kind: 'code', text: lines[i] }])
        i++
      }
      if (i < lines.length) i++
      if (codeLines.length) blocks.push({ kind: 'paragraph', lines: codeLines })
      continue
    }

    if (DIVIDER_RE.test(trimmed)) {
      blocks.push({ kind: 'divider' })
      i++
      continue
    }

    const headingMatch = trimmed.match(HEADING_RE)
    if (headingMatch) {
      blocks.push({ kind: 'heading', text: parseInline(headingMatch[1].trim()) })
      i++
      continue
    }

    // 独立整行加粗文本及订单状态分组行均归入小标题块，统一视觉层级
    const boldTitleMatch = trimmed.match(STANDALONE_BOLD_RE)
    if (boldTitleMatch) {
      blocks.push({ kind: 'heading', text: parseInline(boldTitleMatch[1].trim()) })
      i++
      continue
    }

    if (STATUS_GROUP_RE.test(trimmed)) {
      blocks.push({ kind: 'heading', text: parseInline(trimmed.replace(/[：:]$/, '')) })
      i++
      continue
    }

    // Markdown 表格：当前行含 `|` 且下一行为表头分隔线时成表
    if (trimmed.includes('|') && i + 1 < lines.length && TABLE_SEP_RE.test(lines[i + 1])) {
      const headers = splitTableRow(trimmed).map(parseInline)
      i += 2
      const rows: InlineToken[][][] = []
      while (i < lines.length && lines[i].trim() && lines[i].includes('|')) {
        rows.push(splitTableRow(lines[i]).map(parseInline))
        i++
      }
      blocks.push({ kind: 'table', headers, rows })
      continue
    }

    // 有序列表：保留首项起始编号，并支持同一列表项下的缩进/非块级续行
    const orderedMatch = line.match(ORDERED_ITEM_RE)
    if (orderedMatch) {
      const start = Number.parseInt(orderedMatch[1], 10) || 1
      const items: InlineToken[][][] = []
      while (i < lines.length) {
        const match = lines[i].match(ORDERED_ITEM_RE)
        if (!match) break
        const itemLines: InlineToken[][] = [parseInline(match[2].trim())]
        i++
        while (i < lines.length && lines[i].trim() && !isBlockStarter(lines, i)) {
          itemLines.push(parseInline(lines[i].trim()))
          i++
        }
        items.push(itemLines)
      }
      blocks.push({ kind: 'ordered-list', start, items })
      continue
    }

    // 无序列表：支持 `-`、`*`、`•`、`·` 前缀及多行续行
    const unorderedMatch = line.match(UNORDERED_ITEM_RE)
    if (unorderedMatch) {
      const items: InlineToken[][][] = []
      while (i < lines.length) {
        const match = lines[i].match(UNORDERED_ITEM_RE)
        if (!match) break
        const itemLines: InlineToken[][] = [parseInline(match[1].trim())]
        i++
        while (i < lines.length && lines[i].trim() && !isBlockStarter(lines, i)) {
          itemLines.push(parseInline(lines[i].trim()))
          i++
        }
        items.push(itemLines)
      }
      blocks.push({ kind: 'unordered-list', items })
      continue
    }

    // 普通段落：合并连续的非块级行，段内软换行由模板渲染为 <br />
    const paragraphLines: InlineToken[][] = []
    while (i < lines.length && lines[i].trim() && (paragraphLines.length === 0 || !isBlockStarter(lines, i))) {
      paragraphLines.push(parseInline(lines[i].trim()))
      i++
    }
    if (paragraphLines.length) blocks.push({ kind: 'paragraph', lines: paragraphLines })
  }

  return blocks
}
