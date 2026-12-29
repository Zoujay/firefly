<script setup lang="ts">
// 删除空制品库的确认（静态页 confirmRepoDelete 的正文）：输入库名一致才能点“删除制品库”。
// 文字在打开对话框时定下来，所以 props 是打开那一刻的快照；pipes 是引用这个库的流水线（流水线列表里制品库来源、
// originInfo.repositoryId 是它的那些），流水线服务没有响应时是 null
import ApiTag from '../../components/ApiTag.vue'
import { useModal } from '../../services/modal'

const props = defineProps<{ name: string; bucket: string; pipes: ReadonlyArray<{ id: number; name: string }> | null }>()
const modal = useModal()
// 打开时确认按钮先禁用
modal.setConfirmDisabled(true)
// 和静态页一样每次 input 都比较一次（输入法组字时也算），所以不用 v-model；删除已经开始后（对话框标着 busy）不再改按钮状态
function onInput(e: Event) {
  if (!modal.isBusy()) modal.setConfirmDisabled((e.target as HTMLInputElement).value.trim() !== props.name)
}
// 在输入框里按回车：和点确认按钮一样，按钮禁用或删除已经开始时什么也不做，不会点第二次
function onEnter(e: KeyboardEvent) {
  e.preventDefault()
  modal.confirm()
}
</script>

<template>
  <p>这个库里没有制品，可以删除。删除只会去掉索引记录：</p>
  <ul>
    <li>bucket <code class="idn">{{ bucket }}</code> 里的对象不会被动到。</li>
    <li v-if="!pipes">引用它的流水线之后触发会以 <code>ARTIFACT_REPOSITORY_NOT_FOUND</code> 失败；<span class="dim">流水线服务没有响应</span>。删除接口本身不检查这一点。</li>
    <li v-else>引用它的流水线之后触发会以 <code>ARTIFACT_REPOSITORY_NOT_FOUND</code>{{ pipes.length ? ` 失败，有 ${pipes.length} 条流水线引用它：` : ' 失败；现在没有流水线引用它。删除接口本身不检查这一点。' }}<template v-if="pipes.length"><template v-for="(p, i) in pipes" :key="p.id">{{ i ? '、' : '' }}<code class="idn">{{ p.name }}</code></template>。删除接口本身不检查这一点。</template></li>
    <li>名字 <code class="idn">{{ name }}</code> 之后可以再次使用。</li>
  </ul>
  <div class="rx-del">
    <label class="lbl" for="rx-del-name">输入 <code class="idn">{{ name }}</code> 确认删除</label>
    <input
      id="rx-del-name"
      class="inp mono"
      autocomplete="off"
      spellcheck="false"
      :placeholder="name"
      @input="onInput"
      @keydown.enter="onEnter"
    >
    <p class="help">删除成功返回 204，没有响应体，不要按 JSON 解析。<ApiTag m="DELETE" path="/api/artifacts/repositories/{repositoryId}" :svc="9998" /></p>
  </div>
</template>
