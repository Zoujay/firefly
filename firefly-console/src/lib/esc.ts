// HTML 转义：只在拼给 v-html 的字符串里用（提示消息、对话框标题这类），模板里的插值 Vue 会自己转义
const ESC_MAP: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }
export const esc = (v: unknown): string => String(v ?? '').replace(/[&<>"']/g, (c) => ESC_MAP[c] ?? c)
