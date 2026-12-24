// 概览页自己的模块状态（静态页的 OVX）：页面每次导航都会重新挂载，放在模块里才能离开页面再回来还在，刷新页面就没有了。
// table：近 7 天的执行是否改用表格显示。
// seq：外壳刷新概览的次数（页面的 update，见 OverviewPage.vue：轮询读到的数据变了、确认重试之后重新读到了变化、
// 某条部署刚刚超时，都只在页面显示出来以后）。静态页的 ovxUpdate 每次刷新都按当时的时间重新算一遍会变的六个部分，
// “几分钟前”和“三天内新上传”也跟着更新；这六个部分看着 seq，在同样的时机重新计算（见 part.ts）
import { reactive } from 'vue'

export const OVX = reactive({ table: false, seq: 0 })
