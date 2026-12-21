// 删除制品库的两个对话框（静态页“精修：执行、制品库、上传”一节的 confirmRepoDelete、explainRepoUndeletable）：
// 空库要输入名字确认；有制品的库只说明为什么不能删
import { esc } from '../../lib/esc'
import { artifactsOf } from '../../mock/derived'
import { pipesFor } from '../../mock/repos'
import type { Repo } from '../../mock/types'
import { openModal } from '../../services/modal'
import { wait } from '../../services/wait'
import ConfirmRepoDeleteBody from './ConfirmRepoDeleteBody.vue'
import RepoUndeletableBody from './RepoUndeletableBody.vue'

// 确认后等一会儿（模拟 DELETE 请求），再调用 done() 真正删掉
export function confirmRepoDelete(repo: Repo, done: () => void): void {
  // 对话框里的文字在打开时定下来：传快照，不传响应式对象
  const pipes = pipesFor(repo).map((p) => ({ id: p.id, name: p.name }))
  openModal({
    title: `删除制品库 <span class="mono">${esc(repo.name)}</span>？`, danger: true, confirm: '删除制品库',
    body: ConfirmRepoDeleteBody, bodyProps: { name: repo.name, bucket: repo.bucket, pipes },
    // 危险操作打开时焦点先在取消按钮上，再放进输入名字的输入框（静态页 openModal 之后的 inp.focus()）
    initialFocus: '#rx-del-name',
    onConfirm: async () => { await wait(600); done() },
  })
}

export function explainRepoUndeletable(repo: Repo): void {
  const n = artifactsOf(repo).length
  openModal({
    title: `<span class="mono">${esc(repo.name)}</span> 不能删除`, confirm: '', cancel: '知道了',
    body: RepoUndeletableBody, bodyProps: { n },
  })
}
