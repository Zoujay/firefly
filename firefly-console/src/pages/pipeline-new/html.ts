// 静态页的表单和结构预览是拼成 HTML 字符串、再交给浏览器解析出来的，这里重现其中看得见的两点：
// 1. 输入框的 value 是写在 HTML 里的属性，只在整块重画时才换。v-init-attr:value="x" 只在元素创建时写一次属性，之后由用户
//    输入，页面要改值时像静态页一样直接设 .value。不用 :value 是因为 Vue 每次重新渲染组件都会把 value 写回绑定的值（还会
//    顺带改 HTML 属性）
// 2. HTML 解析器会改掉几个字符：属性值和 <textarea> 里的 NUL 换成 U+FFFD，正文里的 NUL 直接丢掉，<textarea> 开头的第一个
//    换行也被去掉。下面三个函数按同样的规则处理要显示的文字，用户输入的 NUL（比如粘贴进来的）、部署脚本开头的空行在整块
//    重画之后就和静态页显示得一样；草稿里的值不变，和静态页一样，等用户在那个输入框里再输入时才换成输入框里的值
import type { Directive } from 'vue'

export const htmlAttr = (s: string): string => s.replace(/\0/g, '\uFFFD')
export const htmlText = (s: string): string => s.replace(/\0/g, '')
export const htmlTextarea = (s: string): string => htmlAttr(s).replace(/^\n/, '')

export const vInitAttr: Directive<HTMLElement, string> = {
  beforeMount(el, { arg, value }) {
    if (arg) el.setAttribute(arg, htmlAttr(value))
  },
}
