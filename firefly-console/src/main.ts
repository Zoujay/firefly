// 入口。第一个 import 先把地址规范好（见 shell/boot.ts），样式只在这里导入一次
import { restoreBodyTransition } from './shell/boot'
import { createApp } from 'vue'
import './styles/index.css'
import App from './App.vue'
import { router } from './router'
import { refreshTreeCounts } from './shell/tree'
import { setApi, ui } from './shell/ui'

// 接口标注的初始状态只放到 body 上，不保存（?api=1 只对这次打开有效）
setApi(ui.api, false)

createApp(App).use(router).mount('#app')
restoreBodyTransition()
// 导航树上流水线和制品库的数量：读两个列表接口的 total，读不到的不显示
void refreshTreeCounts()
