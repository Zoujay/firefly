// 删除制品库的两个对话框（静态页“精修：执行、制品库、上传”一节的 confirmRepoDelete、explainRepoUndeletable）：
// 空库要输入名字确认；有制品的库只说明为什么不能删
import type { Repo } from '../../api/artifact'
import { esc } from '../../lib/esc'
import { openModal } from '../../services/modal'
import ConfirmRepoDeleteBody from './ConfirmRepoDeleteBody.vue'
import RepoUndeletableBody from './RepoUndeletableBody.vue'

// 确认后执行 onConfirm（发出删除请求、处理结果）：它进行的时候确认按钮转圈，结束后对话框关上。
// pipes 是引用这个库的流水线，流水线服务没有响应时是 null
export function confirmRepoDelete(repo: Repo, pipes: ReadonlyArray<{ id: number; name: string }> | null, onConfirm: () => Promise<void>): void {
  openModal({
    title: `删除制品库 <span class="mono">${esc(repo.name)}</span>？`, danger: true, confirm: '删除制品库',
    // 对话框里的文字在打开时定下来：传快照
    body: ConfirmRepoDeleteBody, bodyProps: { name: repo.name, bucket: repo.bucket, pipes: pipes ? pipes.map((p) => ({ id: p.id, name: p.name })) : null },
    // 危险操作打开时焦点先在取消按钮上，再放进输入名字的输入框（静态页 openModal 之后的 inp.focus()）
    initialFocus: '#rx-del-name',
    onConfirm,
  })
}

// n 是刚读到的这个库的制品数
export function explainRepoUndeletable(repo: Repo, n: number): void {
  openModal({
    title: `<span class="mono">${esc(repo.name)}</span> 不能删除`, confirm: '', cancel: '知道了',
    body: RepoUndeletableBody, bodyProps: { n },
  })
}

// 确认对话框在 onConfirm 结束之后才关上（services/modal.ts 的 runConfirm），在 onConfirm 里打开的对话框会跟着被关掉。
// 要接着打开另一个（删除时才发现库里有了制品），就等它真的关上：外壳在 close 事件里先把焦点放回打开它之前的元素，
// 再打开新的，新的关上时焦点回到同一个地方
export function afterModalClose(fn: () => void): void {
  const d = document.querySelector<HTMLDialogElement>('#modal')
  if (d && d.open) d.addEventListener('close', fn, { once: true })
  else fn()
}
