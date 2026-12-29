// #top-actions 里的内容：最后登记的那一组页面按钮（见 components/PageActions.vue）。
// 每一次登记自成一棵带 key 的子树：换页时整组换成新元素，而不是拿上一页的按钮元素来打补丁
// （编译后的模板只更新绑定的属性，上一页按钮上静态的 class、title、data-* 会留下来）。
// 静态页每次 render() 都重写 #top-actions：页面原地重画（renderInstant）时这一组也整个重新生成
import { Fragment, defineComponent, h } from 'vue'
import { navState } from './nav'
import { actionsStack } from './page'

export const PageActionsOutlet = defineComponent({
  name: 'PageActionsOutlet',
  setup() {
    return () => {
      const top = actionsStack[actionsStack.length - 1]
      return top ? h(Fragment, { key: `${top.id}-${navState.redraws}` }, top.render()) : null
    }
  },
})
