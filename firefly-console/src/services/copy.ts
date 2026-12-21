// 复制到剪贴板：先用 Clipboard API，不行（比如不是安全上下文）再退回 execCommand
import { toast } from './toast'

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    try {
      const ta = document.createElement('textarea')
      ta.value = text; ta.setAttribute('readonly', ''); ta.style.cssText = 'position:fixed;opacity:0;top:0;left:0'
      document.body.appendChild(ta); ta.select()
      const ok = document.execCommand('copy')
      ta.remove()
      return ok
    } catch {
      return false
    }
  }
}
// 复制按钮（静态页全局点击处理里的 [data-copy]）：复制成功提示“已复制到剪贴板”，失败请用户手动选择；返回是否成功，按钮据此闪一下“已复制”
export async function copyWithToast(text: string): Promise<boolean> {
  const ok = await copyText(text)
  if (ok) toast('已复制到剪贴板', 'ok', 1800)
  else toast('复制失败，请手动选择文本', 'bad')
  return ok
}
