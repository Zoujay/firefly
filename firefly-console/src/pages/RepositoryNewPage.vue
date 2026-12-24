<script setup lang="ts">
// 新建制品库（静态页的 pageRepoNew）：名称、类型、bucket、描述；提交后制品库服务用 HeadBucket 检查一次 bucket，成功后换成结果卡片。
// 打开页面时读出全部制品库：名称是否已被占用的本地检查（省掉一次慢的 HeadBucket）、默认的 bucket 和“其他制品库在用”的 bucket。
// 这一页没有 watch：错误提示、计数和右边的说明只在静态页调用 sync() 的时候变（输入、离开字段、换类型、点 bucket、提交……）
import { computed, nextTick, reactive, ref, shallowRef, type Directive } from 'vue'
import { createRepository, listAllRepositories, type Repo, type RepoType } from '../api/artifact'
import { errorText } from '../api/errors'
import { attempt, type ApiError } from '../api/http'
import ApiTag from '../components/ApiTag.vue'
import CmdBlock from '../components/CmdBlock.vue'
import CopyLine from '../components/CopyLine.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import TypeBadge from '../components/TypeBadge.vue'
import { esc } from '../lib/esc'
import { curlUpload, sampleFile } from '../lib/repos'
import { clen, RE } from '../lib/validate'
import { toast } from '../services/toast'
import { apiRef, usePage, usePageSignal } from '../shell/page'
import { refreshTreeCounts, renderTree } from '../shell/tree'
import NewRepoSide from './repositories/NewRepoSide.vue'
import RepoCreateErrors from './repositories/RepoCreateErrors.vue'

usePage(() => ({
  title: '新建制品库', nav: 'repository-new', crumbs: [['制品库', '#/repositories'], ['新建制品库']],
  api: {
    level: 'yes', title: '新建制品库',
    uses: [
      [apiRef('POST', '/api/artifacts/repositories', 9998), 'JSON 请求体，成功返回 201 和完整的制品库；可能的错误列在表单下面'],
      [apiRef('GET', '/api/artifacts/repositories?page=&size=', 9998), '打开页面时（和建好之后）读出全部制品库：名称是否已被占用的本地检查、默认的 bucket 和“其他制品库在用”的 bucket'],
      [apiRef('GET', '/api/pipelines?page=1&size=1'), '建好之后刷新导航树上的两个数量，流水线总数从这里读'],
    ],
    missing: ['没有接口列出 bucket、给出地域或说明各类型的规则，只能写死在页面上', '服务端只报告第一个不合法的字段，没有逐字段的错误', 'HeadBucket 是实时调用，可能较慢，也可能返回 502', '不是幂等的，重复提交会得到 409；创建后不能修改'],
  },
}))

type TextKey = 'name' | 'bucket' | 'description'
type Form = { name: string; type: RepoType; bucket: string; description: string }

const signal = usePageSignal()
const res = await attempt(() => listAllRepositories({ signal }))
const loadError = res.ok ? null : res.error
// 已知的制品库（新的在前）：打开页面时读到的，加上在这一页建好的；建好之后在后台再读一次，“再建一个”时用
let known: Repo[] = res.ok ? res.value : []
// 服务端说已经被占用的名字（409 ARTIFACT_REPOSITORY_NAME_EXISTS：在打开页面之后别处建了同名的库）
const takenNames = new Set<string>()
const isTaken = (n: string): boolean => takenNames.has(n) || known.some((r) => r.name === n)
// 默认的 bucket：已有的制品库里用得最多的那个（一样多时取较新的库用的那个），还没有制品库时空着
function defaultBucket(list: readonly Repo[]): string {
  const count = new Map<string, number>()
  for (const r of list) count.set(r.bucket, (count.get(r.bucket) ?? 0) + 1)
  let best = ''
  let most = 0
  for (const [b, n] of count) if (n > most) { best = b; most = n }
  return best
}
// 生成表单时的初始值（打开页面、点“再建一个”）
const blank = (): Form => ({ name: '', type: 'JAVA', bucket: defaultBucket(known), description: '' })
const F = reactive(blank())
// 碰过（离开过）的字段：只有碰过的字段才提示错误，点过提交后全部提示
const touched = reactive(new Set<TextKey>())
const st = reactive({ showAll: false, submitting: false })
// 服务端对某个字段报的错（HeadBucket 说 bucket 不存在或者不在 cn-beijing、某一项不合服务端的规则）：记下是哪个字段、提交时的值和说明，
// 这个字段一改就清掉（bucket 改了或者点了别的 bucket 也一样），“再建一个”不清
const serverErr = reactive<Partial<Record<TextKey, { value: string; msg: string }>>>({})
// 创建成功的制品库：有它时显示结果卡片，代替表单
const created = ref<Repo | null>(null)

const TYPE_CARDS: ReadonlyArray<readonly [RepoType, string, string]> = [
  ['JAVA', 'Java', '接受 jar 或 war 包，文件名必须以小写的 .jar 或 .war 结尾，不检查内容。部署时作为单个文件放置。'],
  ['GOLANG', 'Go', '接受没有扩展名的 Linux 可执行文件，内容必须以 ELF 魔数开头（用 GOOS=linux 编译），不检查 CPU 架构。'],
  ['PYTHON', 'Python', '接受 .tar.gz 或 .zip 的源码包或应用目录，部署时会在机器上自动解包。'],
]
// 其他制品库在用的 bucket：生成表单时（打开页面、点“再建一个”）取一次，和静态页 formHtml() 一样
const buckets = ref<string[]>([])
const takeBuckets = () => { buckets.value = [...new Set(known.map((r) => r.bucket))] }
takeBuckets()
// 单选框的 checked 属性只在生成表单时写一次（静态页拼 HTML 时写的），之后选中哪个由浏览器自己维护，change 时记到 F.type
const vInitChecked: Directive<HTMLInputElement, boolean> = {
  beforeMount(el, { value }) { if (value) el.setAttribute('checked', '') },
}

// 服务端对这个字段、对现在的值报过的错
const srv = (k: TextKey): string => { const e = serverErr[k]; return e && e.value === F[k] ? e.msg : '' }
// 校验（静态页的 validate()）：名称、bucket 的格式，名称是否已被占用，服务端报过的错，描述的长度
function validate(): Partial<Record<TextKey, string>> {
  const E: Partial<Record<TextKey, string>> = {}
  const n = F.name
  if (!n) E.name = '请填写名称。'
  else if (n.length < 2 || n.length > 64 || !RE.repoName.test(n)) E.name = '2–64 个字符，只能用小写字母、数字和短横线，以字母或数字开头。'
  else if (isTaken(n)) E.name = `已经有叫 ${n} 的制品库了（ARTIFACT_REPOSITORY_NAME_EXISTS），名称在整个服务里唯一，与类型无关。`
  else if (srv('name')) E.name = srv('name')
  if (!RE.bucket.test(F.bucket)) E.bucket = '3–63 个字符，只能用小写字母、数字和短横线，不能以短横线开头或结尾，也不要带 tos:// 前缀。'
  else if (srv('bucket')) E.bucket = srv('bucket')
  if (clen(F.description) > 512) E.description = `最多 512 个字符，现在是 ${clen(F.description)} 个。`
  else if (srv('description')) E.description = srv('description')
  return E
}
// 静态页的 sync()：重新校验，再整块重新生成右边的说明栏。静态页只在输入、离开字段、换类型、点 bucket、提交、服务端报错和
// 生成表单时调用它，所以名称是否已被占用也只在这些时刻重新看（别处这期间建好了同名的库，要到下一次 sync() 才提示，或者由服务端的 409 报出来）。
// 重新生成的说明栏和原地保留的在像素上差一点（落在小数位置上的分隔线和文字差 1 像素），所以 syncs 用作它的 key，Vue 也每次重新生成
const errors = shallowRef(validate())
const syncs = ref(0)
function sync() {
  errors.value = validate()
  syncs.value++
}
// 显示出来的错误（静态页 sync() 的规则）：提交过、离开过这个字段，或者服务端报了这个字段的错，才显示
const shown = computed(() => {
  const E = errors.value
  const show = (k: TextKey): string => { const m = E[k]; return m && (st.showAll || touched.has(k) || !!serverErr[k]) ? m : '' }
  return { name: show('name'), bucket: show('bucket'), description: show('description') }
})

// 每输入一个字（包括输入法组字的过程中）都更新，和静态页表单上的 input 监听一样，所以不用 v-model；改了一个字段就不再提示服务端对它报的错。
// 描述框只有用户自己会改（生成表单时总是空的），所以和静态页一样不绑定 value
function onField(k: TextKey, e: Event) {
  F[k] = (e.target as HTMLInputElement | HTMLTextAreaElement).value
  delete serverErr[k]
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
  delete serverErr.bucket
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
const descEl = ref<HTMLTextAreaElement | null>(null)
const submitEl = ref<HTMLButtonElement | null>(null)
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
  // 请求按校验通过那一刻的内容发出：等待期间表单不能再改（inert）；请求体的字段顺序和右边的请求预览一样
  const S = { ...F }
  st.submitting = true
  const r = await attempt(() => createRepository({ name: S.name, type: S.type, description: S.description, bucket: S.bucket }))
  st.submitting = false
  if (r.ok) await done(r.value)
  else await failed(S, r.error)
}
// 201：换成结果卡片，导航树上的数字重新读一次
async function done(repo: Repo) {
  created.value = repo
  known = [repo, ...known.filter((x) => x.id !== repo.id)]
  void refreshTreeCounts()
  renderTree()
  toast(`制品库 ${esc(repo.name)} 已创建`)
  // 后台再读一次全部制品库（别处这期间新建或删除的也算上），给“再建一个”的本地检查和 bucket 按钮用；读不到就用手里的
  void attempt(() => listAllRepositories({ signal })).then((x) => { if (x.ok) known = x.value })
  // 等待的时候离开了页面：制品库照样建好了（上面的提示和导航树），只是不再动这一页
  if (signal.aborted) return
  await nextTick()
  // 提交按钮已经不在了：焦点放到结果卡片的标题上（tabindex="-1"），读屏会读出“已创建”
  if (doneTitle.value) doneTitle.value.focus({ preventScroll: true })
  window.scrollTo({ top: 0, behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
}

// ARTIFACT_REPOSITORY_INVALID 的英文说明以出错的字段开头（name must be…、bucket must be…、description must not be…）。
// 页面的规则和服务端一样，只有描述的长度算法不同：服务端按 UTF-16 编码单元计数，页面按字符计数
const INVALID_FIELD = /^(name|bucket|description)\b/
const INVALID_MSG: Record<TextKey, string> = {
  name: '服务端不接受这个名称（ARTIFACT_REPOSITORY_INVALID）：2–64 个字符，只能用小写字母、数字和短横线，以字母或数字开头。',
  bucket: '服务端不接受这个 bucket 名（ARTIFACT_REPOSITORY_INVALID）：3–63 个字符，只能用小写字母、数字和短横线，不能以短横线开头或结尾。',
  description: '描述太长了：服务端按 UTF-16 编码单元计数（表情符号这类字符算 2 个），最多 512（ARTIFACT_REPOSITORY_INVALID）。',
}
// 创建失败：表单恢复可用，填的内容都留着；按错误码把说明放到相关的字段下面（HeadBucket 的两种结果、名称被占用、某一项不合服务端的规则），
// 其余的只提示。焦点放到相关的字段上，没有相关的字段时放回提交按钮
async function failed(S: Form, e: ApiError) {
  let focus: HTMLElement | null = submitEl.value
  const field = e.code === 'ARTIFACT_REPOSITORY_INVALID' ? INVALID_FIELD.exec(e.detail) : null
  if (e.code === 'ARTIFACT_BUCKET_NOT_FOUND') {
    serverErr.bucket = { value: S.bucket, msg: `Bucket 不存在：${S.bucket}（ARTIFACT_BUCKET_NOT_FOUND）。请先让管理员在 cn-beijing 创建它。` }
    toast('HeadBucket 没有找到这个 bucket', 'bad')
    focus = bucketEl.value
  } else if (e.code === 'ARTIFACT_BUCKET_REGION_MISMATCH') {
    serverErr.bucket = { value: S.bucket, msg: `Bucket 不在 cn-beijing 地域：${S.bucket}（ARTIFACT_BUCKET_REGION_MISMATCH）。制品库服务只能用 cn-beijing 的 bucket。` }
    toast('这个 bucket 不在 cn-beijing 地域', 'bad')
    focus = bucketEl.value
  } else if (e.code === 'ARTIFACT_REPOSITORY_NAME_EXISTS') {
    // 打开页面之后别处建了同名的库：名称下面显示和本地检查一样的说明
    takenNames.add(S.name)
    toast(errorText(e), 'bad')
    focus = nameEl.value
  } else if (field) {
    const k = field[1] as TextKey
    serverErr[k] = { value: S[k], msg: INVALID_MSG[k] }
    toast(errorText(e), 'bad')
    focus = k === 'name' ? nameEl.value : k === 'bucket' ? bucketEl.value : descEl.value
  } else if ((e.code === 'ARTIFACT_BUCKET_CHECK_FAILED' || e.code === 'ARTIFACT_REPOSITORY_INVALID') && e.detail) {
    // HeadBucket 本身失败：服务端的英文说明里有 TOS 的状态码、错误码和 requestId；请求体本身的问题：说明里有是哪一项。都一起显示
    toast(`${errorText(e)}服务端的说明：<span class="mono">${esc(e.detail)}</span>`, 'bad', 8000)
  } else toast(errorText(e), 'bad', 6000)
  sync()
  // 等表单不再 inert 才能把焦点放回去；离开了页面就不动
  await nextTick()
  if (focus && !signal.aborted) focus.focus()
}
// 再建一个：表单回到初始状态重新生成（服务端报过的错和静态页一样不清），焦点放进名称
async function again() {
  Object.assign(F, blank())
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
  <ServiceErrorView v-if="loadError" :error="loadError" nav="repository-new" :crumbs="[['制品库', '#/repositories'], ['读不到数据']]" />
  <template v-else>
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
            <p class="card-sub">201 Created · 状态 {{ created.status }} · <TypeBadge :t="created.type" /> · bucket <span class="mono">{{ created.bucket }}</span></p>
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
        <CmdBlock :text="curlUpload(created.id, '1.0.0', sampleFile(created.type), '')" />
        <p class="help" style="margin-top:8px">URL 以 <code>/</code> 结尾时，curl 会把本地文件名接在后面当作 fileName。请求体是文件本身，不是 multipart。</p>
        <div class="row" style="margin-top:20px">
          <a class="btn primary" :href="`#/upload?repository=${created.id}`"><Icon name="upload" />在浏览器里上传</a>
          <a class="btn" :href="`#/repositories/${created.id}`">查看制品库</a>
          <a class="btn" :href="`#/pipelines/new?repository=${created.id}`"><Icon name="pipeline" />用它新建流水线</a>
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
              <!-- 还没有制品库时没有可以点的 bucket，整行不显示 -->
              <div v-if="buckets.length" class="chips">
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
                ref="descEl"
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
            <button ref="submitEl" type="submit" class="btn primary lg" id="rn-submit" :disabled="st.submitting">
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
</template>
