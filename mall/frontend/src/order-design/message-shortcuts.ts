/**
 * 聊天输入框快捷键处理：支持单按 Enter 发送、Shift+Enter 换行，并兼容中文输入法（IME）候选词上屏。
 */
export function sendMessageOnEnter(event: KeyboardEvent) {
  // 中文等输入法组字上屏时的 Enter（isComposing 或兼容旧内核的 keyCode 229）及组合修饰键均放行不触发发送
  if (event.isComposing || event.keyCode === 229 || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return

  event.preventDefault()
  // 长按连发不重复提交表单
  if (event.repeat) return

  const form = (event.currentTarget as HTMLTextAreaElement).form
  const send = form?.querySelector<HTMLButtonElement>('button[type="submit"]:enabled')
  if (send) form?.requestSubmit(send)
}
