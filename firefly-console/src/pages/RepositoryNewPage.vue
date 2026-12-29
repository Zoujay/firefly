<script setup lang="ts">
// 新建制品库（静态页的 pageRepoNew）：名称、类型、bucket、描述；提交时模拟一次 HeadBucket 检查，成功后换成结果卡片。
// 这一页没有 watch：错误提示、计数和右边的说明只在静态页调用 sync() 的时候变（输入、离开字段、换类型、点 bucket、提交……）
import { computed, nextTick, reactive, ref, shallowRef, type Directive } from 'vue'
import ApiTag from '../components/ApiTag.vue'
import CmdBlock from '../components/CmdBlock.vue'
import CopyLine from '../components/CopyLine.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import TypeBadge from '../components/TypeBadge.vue'
import { esc } from '../lib/esc'
import { nowIso } from '../lib/format'
import { uuid36 } from '../lib/ids'
import { clen, RE } from '../lib/validate'
import { CORS_NOTE } from '../mock/constants'
import { ARTIFACTS, KNOWN_BUCKETS, REPOS } from '../mock/data'
import { curlUpload, sampleFile } from '../mock/repos'
import type { Repo, RepoType } from '../mock/types'
import { toast } from '../services/toast'
import { wait } from '../services/wait'
import { apiRef, usePage } from '../shell/page'
import { renderTree } from '../shell/tree'
import NewRepoSide from './repositories/NewRepoSide.vue'
import RepoCreateErrors from './repositories/RepoCreateErrors.vue'

usePage(() => ({
  title: '新建制品库', nav: 'repository-new', crumbs: [['制品库', '#/repositories'], ['新建制品库']],
  api: { level: 'yes', title: '新建制品库', uses: [[apiRef('POST', '/api/artifacts/repositories', 9998), 'JSON 请求体，成功返回 201 和完整的制品库；可能的错误列在表单下面']], missing: ['没有接口列出 bucket、给出地域或说明各类型的规则，只能写死在页面上', '服务端只报告第一个不合法的字段，没有逐字段的错误', 'HeadBucket 是实时调用，可能较慢，也可能返回 502', '不是幂等的，重复提交会得到 409；创建后不能修改', CORS_NOTE] },
}))

type TextKey = 'name' | 'bucket' | 'description'
const BLANK: { name: string; type: RepoType; bucket: string; description: string } = { name: '', type: 'JAVA', bucket: 'firefly-artifacts', description: '' }
const F = reactive({ ...BLANK })
// 碰过（离开过）的字段：只有碰过的字段才提示错误，点过提交后全部提示
const touched = reactive(new Set<TextKey>())
const st = reactive({ showAll: false, submitting: false })
// HeadBucket 说 bucket 不存在：记下是哪个 bucket，bucket 一改就清掉
const serverErr = ref<{ bucket: string; msg: string } | null>(null)
// 创建成功的制品库：有它时显示结果卡片，代替表单
const created = ref<Repo | null>(null)

const TYPE_CARDS: ReadonlyArray<readonly [RepoType, string, string]> = [
  ['JAVA', 'Java', '接受 jar 或 war 包，文件名必须以小写的 .jar 或 .war 结尾，不检查内容。部署时作为单个文件放置。'],
  ['GOLANG', 'Go', '接受没有扩展名的 Linux 可执行文件，内容必须以 ELF 魔数开头（用 GOOS=linux 编译），不检查 CPU 架构。'],
  ['PYTHON', 'Python', '接受 .tar.gz 或 .zip 的源码包或应用目录，部署时会在机器上自动解包。'],
]
// 其他制品库在用的 bucket：生成表单时（打开页面、点“再建一个”）取一次，和静态页 formHtml() 一样
const buckets = ref<string[]>([])
const takeBuckets = () => { buckets.value = [...new Set(REPOS.map((r) => r.bucket))] }
takeBuckets()
// 单选框的 checked 属性只在生成表单时写一次（静态页拼 HTML 时写的），之后选中哪个由浏览器自己维护，change 时记到 F.type
const vInitChecked: Directive<HTMLInputElement, boolean> = {
  beforeMount(el, { value }) { if (value) el.setAttribute('checked', '') },
}

// 校验（静态页的 validate()）：名称、bucket 的格式，名称是否已被占用，HeadBucket 报过的错，描述的长度
function validate(): Partial<Record<TextKey, string>> {
  const E: Partial<Record<TextKey, string>> = {}
  const n = F.name
  if (!n) E.name = '请填写名称。'
  else if (n.length < 2 || n.length > 64 || !RE.repoName.test(n)) E.name = '2–64 个字符，只能用小写字母、数字和短横线，以字母或数字开头。'
  else if (REPOS.some((r) => r.name === n)) E.name = `已经有叫 ${n} 的制品库了（ARTIFACT_REPOSITORY_NAME_EXISTS），名称在整个服务里唯一，与类型无关。`
  if (!RE.bucket.test(F.bucket)) E.bucket = '3–63 个字符，只能用小写字母、数字和短横线，不能以短横线开头或结尾，也不要带 tos:// 前缀。'
  else if (serverErr.value && serverErr.value.bucket === F.bucket) E.bucket = serverErr.value.msg
  if (clen(F.description) > 512) E.description = `最多 512 个字符，现在是 ${clen(F.description)} 个。`
  return E
}
// 静态页的 sync()：重新校验，再整块重新生成右边的说明栏。静态页只在输入、离开字段、换类型、点 bucket、提交、HeadBucket 报错和
// 生成表单时调用它，所以名称是否已被占用也只在这些时刻重新看（别处这期间建好了同名的库，要到下一次 sync() 才提示）。
// 重新生成的说明栏和原地保留的在像素上差一点（落在小数位置上的分隔线和文字差 1 像素），所以 syncs 用作它的 key，Vue 也每次重新生成
const errors = shallowRef(validate())
const syncs = ref(0)
function sync() {
  errors.value = validate()
  syncs.value++
}
// 显示出来的错误（静态页 sync() 的规则）：提交过、离开过这个字段，或者 HeadBucket 报了 bucket 的错，才显示
const shown = computed(() => {
  const E = errors.value
  const show = (k: TextKey): string => { const m = E[k]; return m && (st.showAll || touched.has(k) || (k === 'bucket' && serverErr.value)) ? m : '' }
  return { name: show('name'), bucket: show('bucket'), description: show('description') }
})

// 每输入一个字（包括输入法组字的过程中）都更新，和静态页表单上的 input 监听一样，所以不用 v-model；改了 bucket 就不再提示 HeadBucket 的错误。
// 描述框只有用户自己会改（生成表单时总是空的），所以和静态页一样不绑定 value
function onField(k: TextKey, e: Event) {
  F[k] = (e.target as HTMLInputElement | HTMLTextAreaElement).value
  if (k === 'bucket') serverErr.value = null
  sync()
}
function onBlur(k: TextKey) {
  touched.add(k)
  sync()
}
function onType(e: Event) {
  F.type = (e.target as HTMLInputElement).value as RepoType
  sync()
}
function pickBucket(b: string) {
  F.bucket = b
  serverErr.value = null
  sync()
}
// 在单行输入框里按回车不提交：制品库创建后不能修改，只能点“创建制品库”按钮提交
function onKeydown(e: KeyboardEvent) {
  const t = e.target as HTMLInputElement
  if (e.key === 'Enter' && t.tagName === 'INPUT' && !/^(submit|button|reset|image)$/i.test(t.type)) e.preventDefault()
}

const formEl = ref<HTMLFormElement | null>(null)
const nameEl = ref<HTMLInputElement | null>(null)
const bucketEl = ref<HTMLInputElement | null>(null)
const doneTitle = ref<HTMLElement | null>(null)
async function onSubmit() {
  if (st.submitting) return
  st.showAll = true
  sync()
  const n = Object.keys(errors.value).length
  if (n) {
    toast(`还有 ${n} 处需要修改`, 'bad')
    await nextTick()
    const f = formEl.value && formEl.value.querySelector<HTMLElement>('[aria-invalid="true"]')
    if (f) f.focus()
    return
  }
  // 请求按校验通过那一刻的内容发出：等待期间表单不能再改（inert），创建出来的库也用这份快照
  const S = { ...F }
  st.submitting = true
  await wait(900)
  st.submitting = false
  if (!KNOWN_BUCKETS.includes(S.bucket)) {
    serverErr.value = { bucket: S.bucket, msg: `Bucket 不存在：${S.bucket}（ARTIFACT_BUCKET_NOT_FOUND）。请先让管理员在 cn-beijing 创建它。` }
    sync()
    toast('HeadBucket 没有找到这个 bucket', 'bad')
    // 等表单不再 inert 才能把焦点放回 bucket 输入框
    await nextTick()
    if (bucketEl.value) bucketEl.value.focus()
    return
  }
  const seq = Math.max(0, ...REPOS.map((r) => r.seq), ...Object.keys(ARTIFACTS).map(Number)) + 1
  REPOS.unshift({ seq, id: uuid36(), name: S.name, type: S.type, description: S.description, storageType: 'TOS', bucket: S.bucket, status: 'ACTIVE', createdAt: nowIso() })
  ARTIFACTS[seq] = []
  created.value = REPOS[0]
  renderTree()
  toast(`制品库 ${esc(S.name)} 已创建`)
  await nextTick()
  // 提交按钮已经不在了：焦点放到结果卡片的标题上（tabindex="-1"），读屏会读出“已创建”
  if (doneTitle.value) doneTitle.value.focus({ preventScroll: true })
  window.scrollTo({ top: 0, behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
}
// 再建一个：表单回到初始状态重新生成（HeadBucket 记下的错误和静态页一样不清），焦点放进名称
async function again() {
  Object.assign(F, BLANK)
  created.value = null
  st.showAll = false
  touched.clear()
  takeBuckets()
  sync()
  await nextTick()
  if (nameEl.value) nameEl.value.focus()
}
</script>

<template>
  <header class="ph">
    <div class="ph-eyebrow">制品库</div>
    <h1 class="ph-title">新建制品库 <ApiTag m="POST" path="/api/artifacts/repositories" :svc="9998" /></h1>
    <p class="ph-lede">起个名字，选一种类型，再指定一个已经存在的 bucket。之后上传的制品都会放在这个库的目录下。</p>
  </header>
  <div id="rn-body">
    <div v-if="created" class="card pad done-card">
      <div class="done-head">
        <span class="done-ico">
          <Icon name="check" />
        </span>
        <div>
          <h2 ref="doneTitle" class="card-title" tabindex="-1">制品库 <span class="mono">{{ created.name }}</span> 已创建</h2>
          <p class="card-sub">201 Created · 状态 ACTIVE · <TypeBadge :t="created.type" /> · bucket <span class="mono">{{ created.bucket }}</span></p>
        </div>
      </div>
      <dl class="dl one" style="margin-top:16px">
        <div>
          <dt>ID<code>id</code></dt>
          <dd>
            <CopyLine :text="created.id" />
          </dd>
        </div>
        <div>
          <dt>对象路径</dt>
          <dd class="mono">{{ created.bucket }}/{{ created.name }}/&lt;制品名&gt;</dd>
        </div>
      </dl>
      <h3 class="mini-title" style="margin-top:20px">在命令行上传第一个制品</h3>
      <CmdBlock :text="curlUpload(created, '1.0.0', sampleFile(created.type), '')" />
      <p class="help" style="margin-top:8px">URL 以 <code>/</code> 结尾时，curl 会把本地文件名接在后面当作 fileName。请求体是文件本身，不是 multipart。</p>
      <div class="row" style="margin-top:20px">
        <a class="btn primary" :href="`#/upload?repository=${created.seq}`"><Icon name="upload" />在浏览器里上传</a>
        <a class="btn" :href="`#/repositories/${created.seq}`">查看制品库</a>
        <a class="btn" :href="`#/pipelines/new?repository=${created.seq}`"><Icon name="pipeline" />用它新建流水线</a>
        <button type="button" class="btn ghost" data-act="again" @click="again">再建一个</button>
      </div>
    </div>
    <div v-else class="rx-split">
      <form
        ref="formEl"
        id="rn"
        novalidate
        class="stack"
        :inert="st.submitting"
        @keydown="onKeydown"
        @submit.prevent="onSubmit"
      >
        <section class="card form-sec">
          <div class="field">
            <label class="lbl" for="rn-name">名称 <code>name</code></label>
            <input
              ref="nameEl"
              class="inp mono"
              id="rn-name"
              data-f="name"
              :value="F.name"
              placeholder="例如 payment-artifacts"
              autocomplete="off"
              spellcheck="false"
              :aria-invalid="shown.name ? 'true' : undefined"
              @input="onField('name', $event)"
              @focusout="onBlur('name')"
            >
            <div class="field-foot">
              <span class="err" data-err="name">{{ shown.name }}</span>
              <span :class="['counter', { over: F.name.length > 64 }]" data-count="name">{{ F.name.length }} / 64</span>
            </div>
            <p class="help">2–64 个小写字母、数字和短横线，以字母或数字开头。它也是 bucket 里的目录名，在整个服务里唯一。</p>
          </div>
          <div class="field" style="margin-top:22px">
            <span class="lbl">类型 <code>type</code></span>
            <div class="choices">
              <label v-for="[t, label, d] in TYPE_CARDS" :key="t" class="choice">
                <input v-init-checked="F.type === t" type="radio" name="rn-type" :value="t" data-type @change="onType">
                <span class="radio-dot" aria-hidden="true"></span>
                <span style="min-width:0">
                  <span class="ch-t">
                    <TypeBadge :t="t" />
                    <span>{{ label }}</span>
                  </span>
                  <span class="ch-d">{{ d }}</span>
                </span>
              </label>
            </div>
          </div>
          <div class="field" style="margin-top:22px">
            <label class="lbl" for="rn-bucket">Bucket <code>bucket</code><NoApiTag tip="没有列出 bucket 或显示地域的接口，只能手动填写" label="需手动填写" /></label>
            <input
              ref="bucketEl"
              class="inp mono"
              id="rn-bucket"
              data-f="bucket"
              :value="F.bucket"
              placeholder="firefly-artifacts"
              autocomplete="off"
              spellcheck="false"
              :aria-invalid="shown.bucket ? 'true' : undefined"
              @input="onField('bucket', $event)"
              @focusout="onBlur('bucket')"
            >
            <div class="field-foot">
              <span class="err" data-err="bucket">{{ shown.bucket }}</span>
            </div>
            <div class="chips">
              <span class="help">其他制品库在用：</span>
              <button
                v-for="b in buckets"
                :key="b"
                type="button"
                class="chip mono"
                :data-bucket="b"
                @click="pickBucket(b)"
              >{{ b }}</button>
            </div>
            <p class="help">必须是 cn-beijing 地域里已经存在的 TOS bucket，服务不会创建 bucket。创建时会用 HeadBucket 检查一次；写权限要到第一次上传才知道。多个库可以共用一个 bucket。</p>
          </div>
          <div class="field" style="margin-top:22px">
            <label class="lbl" for="rn-desc">描述 <code>description</code><span class="opt">可选</span></label>
            <textarea
              class="ta"
              id="rn-desc"
              data-f="description"
              rows="3"
              placeholder="这个库放什么，给谁用"
              :aria-invalid="shown.description ? 'true' : undefined"
              @input="onField('description', $event)"
              @focusout="onBlur('description')"
            ></textarea>
            <div class="field-foot">
              <span class="err" data-err="description">{{ shown.description }}</span>
              <span :class="['counter', { over: clen(F.description) > 512 }]" data-count="description">{{ clen(F.description) }} / 512</span>
            </div>
          </div>
        </section>
        <div class="callout warn">
          <Icon name="lock" />
          <div>
            <div class="co-t">名称、类型、bucket 和描述创建后都不能修改</div>
            <div class="co-d">没有修改接口；重复提交会得到 409。提交前请再确认一遍。</div>
          </div>
        </div>
        <div class="row" style="justify-content:flex-end">
          <a class="btn ghost" href="#/repositories">取消</a>
          <button type="submit" class="btn primary lg" id="rn-submit" :disabled="st.submitting">
            <template v-if="st.submitting"><span class="spin"></span>正在检查 bucket…</template>
            <template v-else><Icon name="check" />创建制品库</template>
          </button>
        </div>
        <RepoCreateErrors />
      </form>
      <aside class="card pad sticky" id="rn-side">
        <NewRepoSide :key="syncs" :form="F" />
      </aside>
    </div>
  </div>
</template>
