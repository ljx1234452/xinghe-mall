<script setup lang="ts">
/**
 * 智能客服回复正文的无 XSS 结构化富文本渲染组件。
 * 将 format-message.ts 解析出的块级节点（小标题、多行段落、有序/无序列表、表格、分割线）与行内强调安全映射为原生标签。
 */
import { computed } from 'vue'
import { parseMessageBlocks, type InlineToken } from './format-message'

const props = defineProps<{ text: string }>()
const blocks = computed(() => parseMessageBlocks(props.text))

function isText(token: InlineToken): token is { kind: 'text'; text: string } {
  return token.kind === 'text'
}
</script>

<template>
  <div class="msg-body">
    <template v-for="(block, index) in blocks" :key="index">
      <p v-if="block.kind === 'heading'" class="msg-heading">
        <template v-for="(token, ti) in block.text" :key="ti">
          <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
          <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
          <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
          <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
          <template v-else-if="isText(token)">{{ token.text }}</template>
        </template>
      </p>

      <p v-else-if="block.kind === 'paragraph'" class="msg-paragraph">
        <template v-for="(line, li) in block.lines" :key="li">
          <br v-if="li > 0" />
          <template v-for="(token, ti) in line" :key="ti">
            <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
            <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
            <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
            <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
            <template v-else-if="isText(token)">{{ token.text }}</template>
          </template>
        </template>
      </p>

      <ol v-else-if="block.kind === 'ordered-list'" class="msg-list msg-ol" :start="block.start">
        <li v-for="(item, ii) in block.items" :key="ii">
          <template v-for="(line, li) in item" :key="li">
            <br v-if="li > 0" />
            <template v-for="(token, ti) in line" :key="ti">
              <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
              <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
              <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
              <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
              <template v-else-if="isText(token)">{{ token.text }}</template>
            </template>
          </template>
        </li>
      </ol>

      <ul v-else-if="block.kind === 'unordered-list'" class="msg-list msg-ul">
        <li v-for="(item, ii) in block.items" :key="ii">
          <template v-for="(line, li) in item" :key="li">
            <br v-if="li > 0" />
            <template v-for="(token, ti) in line" :key="ti">
              <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
              <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
              <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
              <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
              <template v-else-if="isText(token)">{{ token.text }}</template>
            </template>
          </template>
        </li>
      </ul>

      <div v-else-if="block.kind === 'table'" class="msg-table-wrap">
        <table class="msg-table">
          <thead>
            <tr>
              <th v-for="(cell, ci) in block.headers" :key="ci">
                <template v-for="(token, ti) in cell" :key="ti">
                  <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
                  <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
                  <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
                  <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
                  <template v-else-if="isText(token)">{{ token.text }}</template>
                </template>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, ri) in block.rows" :key="ri">
              <td v-for="(cell, ci) in row" :key="ci">
                <template v-for="(token, ti) in cell" :key="ti">
                  <strong v-if="token.kind === 'strong'">{{ token.text }}</strong>
                  <code v-else-if="token.kind === 'code'" class="msg-code">{{ token.text }}</code>
                  <em v-else-if="token.kind === 'em'">{{ token.text }}</em>
                  <span v-else-if="token.kind === 'sep'" class="msg-sep" aria-hidden="true">·</span>
                  <template v-else-if="isText(token)">{{ token.text }}</template>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <hr v-else-if="block.kind === 'divider'" class="msg-divider" />
    </template>
  </div>
</template>

<style scoped>
.msg-body {
  display: grid;
  gap: 8px;
  color: #1a2d49;
  font-size: 14px;
  line-height: 1.68;
}
.msg-body p {
  margin: 0;
  white-space: normal;
}
.msg-heading {
  font-weight: 650;
  color: #142540;
  letter-spacing: -0.005em;
}
.msg-heading:not(:first-child) {
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px solid #eef2f8;
}
.msg-body strong {
  font-weight: 650;
  color: #142540;
}
.msg-list {
  display: grid;
  gap: 6px;
  margin: 0;
  padding-left: 1.35em;
}
.msg-ol {
  list-style: decimal;
}
.msg-ul {
  list-style: disc;
}
.msg-list li {
  padding-left: 2px;
}
.msg-list li::marker {
  color: #6b7f9c;
  font-size: 0.92em;
  font-weight: 500;
}
.msg-code {
  display: inline-block;
  padding: 0 5px;
  border-radius: 4px;
  background: #f1f5fb;
  color: #2b456d;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 0.88em;
  line-height: 1.5;
  vertical-align: baseline;
  word-break: break-all;
}
.msg-sep {
  display: inline-block;
  margin-inline: 6px;
  color: #98a9c2;
  font-weight: 600;
}
.msg-divider {
  margin: 2px 0;
  border: 0;
  border-top: 1px solid #e6edf7;
}
.msg-table-wrap {
  overflow-x: auto;
  border: 1px solid #e3ebf6;
  border-radius: 7px;
}
.msg-table {
  width: 100%;
  min-width: 0;
  border-collapse: collapse;
  font-size: 13px;
}
.msg-table th,
.msg-table td {
  padding: 6px 10px;
  border-top: 1px solid #edf2f8;
  text-align: left;
  vertical-align: top;
}
.msg-table thead th {
  border-top: 0;
  background: #f5f8fd;
  color: #415672;
  font-weight: 600;
}
</style>
