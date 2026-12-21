<script setup lang="ts">
// 新建制品库可能返回的错误（静态页 pageRepoNew 里的 errTable()）：放在表单里，打开“接口标注”时才显示
import ApiTag from '../../components/ApiTag.vue'
import { REPO_CREATE_ERRORS } from '../../mock/naming'
</script>

<template>
  <section class="card rx-errs" aria-label="可能返回的错误">
    <div class="rx-errs-h">
      <h2 class="card-title">可能返回的错误</h2>
      <ApiTag m="POST" path="/api/artifacts/repositories" :svc="9998" />
    </div>
    <p class="help" style="margin-top:6px">服务端按 名称 → 类型 → 描述 → bucket 格式 → HeadBucket 的顺序检查，只报告第一个问题。业务错误的响应体是 <code>{code, message, timestamp}</code>，message 是英文，页面按 code 翻译。</p>
    <div class="rx-etw">
      <table class="rx-et">
        <thead>
          <tr>
            <th>code</th>
            <th>HTTP</th>
            <th>什么时候</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="([c, s, m], i) in REPO_CREATE_ERRORS" :key="i">
            <td :class="['c', { none: !c }]">{{ c || '（没有 code）' }}</td>
            <td class="s">{{ s }}</td>
            <td>{{ m }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
