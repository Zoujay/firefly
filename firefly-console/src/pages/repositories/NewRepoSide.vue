<script setup lang="ts">
// 新建制品库右边的说明栏（静态页 pageRepoNew 里的 side()）：对象会放在哪里、这种类型的命名例子和请求预览，跟着表单内容变化
import { computed } from 'vue'
import type { RepoType } from '../../api/artifact'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import JsonHtml from '../../components/JsonHtml.vue'
import NamingExampleIo from '../../components/NamingExampleIo.vue'
import ObjectPath from '../../components/ObjectPath.vue'
import { acceptLine, NAMING_RULES } from '../../lib/naming'

const props = defineProps<{ form: { name: string; type: RepoType; bucket: string; description: string } }>()
const R = computed(() => NAMING_RULES[props.form.type])
// 请求体：字段顺序和静态页的 body() 一样
const body = computed(() => ({ name: props.form.name, type: props.form.type, description: props.form.description, bucket: props.form.bucket }))
</script>

<template>
  <h2 class="card-title">对象会放在这里</h2>
  <div class="path" style="margin-top:10px">
    <ObjectPath :bucket="form.bucket || '<bucket>'" :repo-name="form.name || '<制品库名>'" :artifact-name="R.ok[0][2]" />
  </div>
  <p class="help" style="margin-top:8px">TOS key 就是 <code>库名/制品名</code>，没有前缀、随机 ID 或版本目录。</p>
  <div class="divider"></div>
  <h3 class="mini-title">{{ form.type }} 制品库{{ acceptLine(form.type) }}</h3>
  <ul class="rx-ex" style="margin-top:10px">
    <li v-for="([f, v, out], i) in R.ok.slice(0, 2)" :key="'ok' + i" class="ok">
      <Icon name="check" />
      <span>
        <NamingExampleIo :f="f" :v="v" :out="out" />
      </span>
    </li>
    <li v-for="([f, v, code, why], i) in R.bad.slice(0, 2)" :key="'no' + i" class="no">
      <Icon name="x" />
      <span>
        <NamingExampleIo :f="f" :v="v" out="" />
        <span class="rx-why"><span class="rx-ec">{{ code }}</span> {{ why }}</span>
      </span>
    </li>
  </ul>
  <div class="divider"></div>
  <h3 class="mini-title">请求预览 <ApiTag m="POST" path="/api/artifacts/repositories" :svc="9998" /></h3>
  <pre class="code" style="margin-top:8px"><JsonHtml :value="body" /></pre>
</template>
