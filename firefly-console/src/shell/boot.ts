// 启动时最先执行（main.ts 要把这个文件放在第一个 import）：
// 1. 地址先按静态页的规则规范好（比如 #pipelines → #/pipelines、#/builds/ → #/builds），再让路由读取；路由一创建就会读地址并顺手改写。
// 2. 开发时样式由脚本注入，浏览器可能先按默认样式画出 body，样式到了以后 body 的颜色过渡会从默认颜色慢慢变过来（深色主题下很明显）；
//    静态页的样式写在 <head> 里，没有这一下。所以先关掉 body 的过渡，main.ts 在页面画好之后再恢复
import { navState } from './nav'
import { routexCanon } from './routex'

const canon = routexCanon(location.hash)
if (canon) {
  history.replaceState(history.state, '', canon)
  navState.initialRedirect = true
}

document.body.style.transition = 'none'
// 样式生效、画完两帧之后恢复 body 原来的过渡（之后切换主题照常有过渡）
export function restoreBodyTransition(): void {
  requestAnimationFrame(() => requestAnimationFrame(() => {
    document.body.style.removeProperty('transition')
    if (!document.body.getAttribute('style')) document.body.removeAttribute('style')
  }))
}
