// 入口。第一个 import 先把地址规范好（见 shell/boot.ts），样式只在这里导入一次
import { restoreBodyTransition } from './shell/boot'
import { createApp } from 'vue'
import './styles/index.css'
import App from './App.vue'
import { router } from './router'
// 每秒检查正在运行的部署是否超过了 timeoutSeconds（静态页启动时的全局计时器）：不管哪个页面在显示都要跑
import './mock/rec'
import { setApi, ui } from './shell/ui'

// 接口标注的初始状态只放到 body 上，不保存（?api=1 只对这次打开有效）
setApi(ui.api, false)

createApp(App).use(router).mount('#app')
restoreBodyTransition()
