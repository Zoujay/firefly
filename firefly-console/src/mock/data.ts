// 模拟数据：和静态页“模拟数据”一节一字不差（数据字面量由脚本从静态页原样搬来）。
// 运行中会变的数据（制品库、制品、流水线）都是 Vue 的响应式对象：页面直接读，数据一变读到它的地方就会重新渲染
// （静态页在哪些时刻刷新页面、重画导航树，见 shell/page.ts 的 usePageRefresh 和 shell/tree.ts 的 renderTree）
import { reactive } from 'vue'
import { hexFrom } from '../lib/ids'
import type { Artifact, DeployJob, JobConfig, JobDef, Pipeline, PipelineDef, Repo, BuildRow, SpecialBuild, StageConfig, StageDef, TextJob } from './types'

// 制品库：字段与 GET /api/artifacts/repositories 一致；seq 只是本页路由里用的短编号
export const REPOS = reactive<Repo[]>([
  { seq: 1, id: 'd470dc93-84de-4bf0-b9f2-348601415f19', name: 'order-artifacts', type: 'JAVA', description: '订单服务的发布包', storageType: 'TOS', bucket: 'firefly-artifacts', status: 'ACTIVE', createdAt: '2026-12-08T08:00:00Z' },
  { seq: 2, id: 'd2a5ee36-2c57-4b5f-bcb3-1cbfb87107ae', name: 'gateway-artifacts', type: 'GOLANG', description: 'API 网关的 Linux 可执行文件（GOOS=linux 交叉编译）', storageType: 'TOS', bucket: 'firefly-artifacts', status: 'ACTIVE', createdAt: '2026-12-10T09:02:17.204331Z' },
  { seq: 3, id: '9ce67dac-d5dd-483b-a7eb-4b54d95ed359', name: 'report-artifacts', type: 'PYTHON', description: '报表任务的源码包和应用压缩包', storageType: 'TOS', bucket: 'firefly-artifacts', status: 'ACTIVE', createdAt: '2026-12-12T03:15:42.518904Z' },
  { seq: 4, id: '5b8f0c3e-7a14-4d2b-9e61-0f3c2a7d8b95', name: 'billing-artifacts', type: 'JAVA', description: '计费服务的发布包，还没有上传过制品', storageType: 'TOS', bucket: 'firefly-billing', status: 'ACTIVE', createdAt: '2026-12-16T03:20:05.611027Z' },
])
const A = (artifactName: string, uploadName: string, version: string, sizeBytes: number, sha256: string, uploadedAt: string): Artifact => ({ artifactName, uploadName, version, snapshot: version.endsWith('-SNAPSHOT'), sizeBytes, sha256, uploadedAt, uploadedBy: '' })
// 制品：字段与 GET .../artifacts 的 8 个字段一致，按上传时间倒序
export const ARTIFACTS = reactive<Record<number, Artifact[]>>({
  1: [
    A('order-service-1.9.0-SNAPSHOT.jar', 'order-service', '1.9.0-SNAPSHOT', 48536920, '6640953412a0c87f06b073b565a85eb0500a6675cdb8b22f0fc3a2a1c327b356', '2026-12-17T06:41:09.733120Z'),
    A('order-service-1.8.2.jar', 'order-service', '1.8.2', 48211736, 'b97841bacfe2dc277aa15e850e04441cd7d69a5bc54bd4393717f234c4f00ecc', '2026-12-15T10:22:31.415926Z'),
    A('admin-2.0.war', 'admin', '2.0', 61937402, '27368459e9d55d4f95707ead660e751ad1b986eefbced0607c19f3f3a58d832e', '2026-12-14T02:05:58.002117Z'),
    A('order-service-1.8.1.jar', 'order-service', '1.8.1', 48190244, 'dab9620df02aa951bf394151dc1ed28f44815ed4efdf33daba8a8db47569ad11', '2026-12-11T07:48:12.640385Z'),
    A('admin-1.9.war', 'admin', '1.9', 61402871, '9835fe3c417154b356ea9f4320547deb803a97d5f8322eeafe10cd85c0da1915', '2026-12-09T11:30:45.118562Z'),
    A('order-service-1.8.0.jar', 'order-service', '1.8.0', 47988105, 'b35e922ac6a5f64585283583155993573563899a597d0bee47f5a75a12247716', '2026-12-08T08:20:03.551209Z'),
  ],
  2: [
    A('gateway-0.4.1', 'gateway', '0.4.1', 18911296, '53c0b737e9a420f2720021d6b5554015f7848efcf765bf2a772ab1c2c039d2c5', '2026-12-17T07:02:33.118204Z'),
    A('gateway-0.4.0', 'gateway', '0.4.0', 18874432, 'ba6a40971d2ffd9b17c434cbe9db93c0fc8d3729b1e321e53a9015349f06daa1', '2026-12-16T01:12:40.287415Z'),
    A('gateway-0.3.2', 'gateway', '0.3.2', 18520064, '6dd6c527968a6ec9be1da3fdb2c26f9753241b113f5365c2266f89300c492ae1', '2026-12-10T12:40:11.804522Z'),
  ],
  3: [
    A('report-job-1.0.0.tar.gz', 'report-job', '1.0.0', 2318736, '3f9a709dc4f9f9d569e7da0cc33d74bbcd40bcd0d273190606852c573c53e1c7', '2026-12-13T05:36:21.905173Z'),
    A('report-job-0.9.0.zip', 'report-job', '0.9.0', 2104512, 'e45e066b19c92b625769af454f42a69e897875aeb816cdbb8d6fbd321086fffe', '2026-12-12T06:02:47.330918Z'),
  ],
  4: [],
})
export const KNOWN_BUCKETS = ['firefly-artifacts', 'firefly-billing', 'firefly-sandbox', 'firefly-release'];

const SCRIPT_ORDER = [
  'set -euo pipefail',
  'echo "restarting order-service with $FIREFLY_ARTIFACT_NAME"',
  'ln -sfn "$FIREFLY_ARTIFACT_FILE" "$FIREFLY_APP_DIR/order-service.jar"',
  'systemctl restart order-service',
  'echo "waiting for order-service to become healthy"',
  'for i in 1 2 3 4 5 6; do',
  '  sleep 10',
  '  curl -fsS http://127.0.0.1:8080/actuator/health > /dev/null && exit 0',
  'done',
  'echo "health check failed after 60s, last service log:"',
  'journalctl -u order-service -n 6 --no-pager || true',
  'exit 3', ''].join('\n');
const SCRIPT_ADMIN = [
  'set -euo pipefail',
  'echo "publishing $FIREFLY_ARTIFACT_NAME to tomcat"',
  'cp "$FIREFLY_ARTIFACT_FILE" /opt/tomcat/webapps/admin.war.tmp',
  'mv -f /opt/tomcat/webapps/admin.war.tmp /opt/tomcat/webapps/admin.war',
  'sleep 15',
  'curl -fsS http://127.0.0.1:8081/admin/health > /dev/null',
  'echo "admin console is up"', ''].join('\n');
const SCRIPT_GATEWAY = [
  'set -euo pipefail',
  'echo "installing gateway $FIREFLY_ARTIFACT_VERSION"',
  'install -m 0755 "$FIREFLY_ARTIFACT_FILE" "$FIREFLY_APP_DIR/gateway"',
  'systemctl restart gateway',
  'systemctl is-active --quiet gateway',
  'echo "gateway $FIREFLY_ARTIFACT_VERSION is active"', ''].join('\n');
const SCRIPT_REPORT = [
  'set -euo pipefail',
  'echo "preparing report-job $FIREFLY_ARTIFACT_VERSION in $FIREFLY_RELEASE_DIR"',
  'python3 -m venv .venv',
  '.venv/bin/pip install --quiet -r requirements.txt',
  'systemctl restart report-job',
  'echo "report-job restarted"', ''].join('\n');

// 流水线：补全成 GET /pipeline 的响应形状（originInfo 是控制台自己记下的，接口不返回）。
// pipeline_config 表没有时间列，所以流水线没有创建时间，这里也不编造
// 编号计数器（静态页的 stageSeq、jobSeq、pluginSeq 和“派生数据”里的 deploySeq）：新建流水线、生成部署记录时往上加
export const SEQ = reactive({ stage: 30, job: 56, plugin: { TEXT: 39, VOLCANO_DEPLOY: 8 }, deploy: 0 })
const T = (name: string, text: string): JobDef => ({ name, pluginType: 'TEXT', pluginRaw: { text } })
const D = (name: string, instanceId: string, appName: string, deployScript: string, runAs = 'root', timeoutSeconds = 300): JobDef => ({ name, pluginType: 'VOLCANO_DEPLOY', pluginRaw: { instanceId, appName, deployScript, runAs, timeoutSeconds } })
// 把定义补全成 GET /pipeline 的形状：分配阶段、任务和插件的编号，没有 uuid 的按编号生成一个固定的
export function mkPipeline(def: PipelineDef): Pipeline {
  const d = def as PipelineDef & { uuid: string; stageConfigs?: StageConfig[]; stages?: StageDef[] }
  d.uuid = d.uuid || hexFrom('pipeline-' + d.id, 64)
  d.stageConfigs = def.stages.map((s, i): StageConfig => {
    const sid = ++SEQ.stage
    return {
      id: sid, pipelineID: d.id, uuid: s.uuid || hexFrom(`stage-${d.id}-${i}`, 64), name: s.name, stageOrder: i,
      jobs: s.chains.map((chain) => chain.map((j): JobConfig => {
        const jid = ++SEQ.job, pid = ++SEQ.plugin[j.pluginType]
        const job = { id: jid, stageID: sid, uuid: j.uuid || hexFrom(`job-${d.id}-${j.name}`, 64), name: j.name, pluginType: j.pluginType, pluginID: pid, pluginRaw: { ...j.pluginRaw, jobConfigID: jid, id: pid } }
        return j.pluginType === 'TEXT' ? (job as TextJob) : (job as DeployJob)
      })),
    }
  })
  delete (d as { stages?: StageDef[] }).stages
  return d as unknown as Pipeline
}
export const GH_SUB = '7c1e5a2b-3d4f-4a8e-9b6c-2f1d0e8a7b35';
export const PIPELINES = reactive<Pipeline[]>([
  mkPipeline({ id: 12, uuid: '5e10438d489b4633a33018eb6c3a04ccf7c07cb0bbb841c9af70c791e95c611f', name: 'order-service-release', triggerMode: 'MANUAL', triggerMatch: 'ACCURATE', triggerOrigin: 'ARTIFACT', branchPattern: '',
    originInfo: { repositoryId: REPOS[0].id, uploadName: 'order-service' },
    stages: [
      { name: 'prepare-release', chains: [[T('release-notice', 'order-service release check')]] },
      { name: 'deploy-to-ecs', chains: [
        [D('deploy-order-a', 'i-yc8m3k2q7w1z5x9v4b6n', 'order-service', SCRIPT_ORDER), T('verify-order-a', 'verify order-service on node a')],
        [D('deploy-order-b', 'i-yc2p6r9t3w7z1x5v8b4n', 'order-service', SCRIPT_ORDER), T('verify-order-b', 'verify order-service on node b')]] },
      { name: 'notify-release', chains: [[T('release-announcement', 'order-service release finished')]] },
    ] }),
  mkPipeline({ id: 13, name: 'admin-console-release', triggerMode: 'MANUAL', triggerMatch: 'ACCURATE', triggerOrigin: 'ARTIFACT', branchPattern: '',
    originInfo: { repositoryId: REPOS[0].id, uploadName: 'admin' },
    stages: [{ name: 'deploy-admin-war', chains: [[D('deploy-admin-console', 'i-yc5h8j2k6m9n3p7q1r4s', 'admin-console', SCRIPT_ADMIN, 'tomcat', 240)]] }] }),
  mkPipeline({ id: 14, name: 'gateway-canary-deploy', triggerMode: 'MANUAL', triggerMatch: 'ACCURATE', triggerOrigin: 'ARTIFACT', branchPattern: '',
    originInfo: { repositoryId: REPOS[1].id, uploadName: '' },
    stages: [
      { name: 'prepare-gateway', chains: [[T('gateway-precheck', 'gateway canary precheck')]] },
      { name: 'deploy-canary-node', chains: [[D('deploy-gateway-canary', 'i-yc7t1v5x9z3b6n2m8k4j', 'gateway', SCRIPT_GATEWAY, 'root', 480)]] },
      { name: 'full-rollout-nodes', chains: [[D('deploy-gateway-node1', 'i-yc9w3e7r1t5y8u2i6o0p', 'gateway', SCRIPT_GATEWAY)], [D('deploy-gateway-node2', 'i-yc6a0s4d8f2g5h9j3k7l', 'gateway', SCRIPT_GATEWAY)]] },
    ] }),
  mkPipeline({ id: 15, name: 'report-job-release', triggerMode: 'MANUAL', triggerMatch: 'ACCURATE', triggerOrigin: 'ARTIFACT', branchPattern: '',
    originInfo: { repositoryId: REPOS[2].id, uploadName: 'report-job' },
    stages: [{ name: 'deploy-report-job', chains: [[D('deploy-report-worker', 'i-yc3c6v9b2n5m8q1w4e7r', 'report-job', SCRIPT_REPORT, 'root', 420), T('report-smoke-check', 'report-job smoke check')]] }] }),
  mkPipeline({ id: 16, name: 'firefly-main-ci-check', triggerMode: 'AUTOMATIC', triggerMatch: 'ACCURATE', triggerOrigin: 'GITHUB', branchPattern: 'main',
    originInfo: { subscriptionId: GH_SUB, events: ['push', 'pull_request'], pullRequestActions: ['opened', 'reopened', 'synchronize', 'ready_for_review'], ignoreDeletePush: true },
    stages: [
      { name: 'lint-and-unit-test', chains: [[T('checkstyle-report', 'checkstyle passed')], [T('unit-test-report', 'unit tests passed')]] },
      { name: 'package-summary', chains: [[T('package-summary-note', 'package summary ready')]] },
    ] }),
  mkPipeline({ id: 17, name: 'feature-branch-smoke', triggerMode: 'AUTOMATIC', triggerMatch: 'PREFIX', triggerOrigin: 'GITHUB', branchPattern: 'feature/',
    originInfo: { subscriptionId: GH_SUB, events: ['push'], ignoreDeletePush: true },
    stages: [{ name: 'smoke-check-stage', chains: [[T('smoke-check-note', 'feature branch smoke check')]] }] }),
  mkPipeline({ id: 9, name: 'legacy-volcano-demo', triggerMode: 'MANUAL', triggerMatch: 'ACCURATE', triggerOrigin: 'VOLCANO', branchPattern: '',
    originInfo: null,
    stages: [{ name: 'legacy-text-stage', chains: [[T('legacy-hello-text', 'hello from the legacy volcano origin')]] }] }),
])

// 执行：[id, pipelineId, status, executionAttempt, 创建时间, 耗时秒, 触发输入]
export const BUILD_ROWS: BuildRow[] = [
  [1001, 16, 'SUCCESS', 0, '2026-12-15T01:12:05Z', 64, { event: 'push', branch: 'main', sha: '2cab62d4bcc74bee091112a3757c7cb47213c434' }],
  [1002, 12, 'SUCCESS', 0, '2026-12-15T02:05:40Z', 192, 'order-service-1.8.1.jar'],
  [1003, 17, 'SUCCESS', 0, '2026-12-15T03:40:18Z', 48, { event: 'push', branch: 'feature/coupon-api', sha: '9683a019a934ae372960ddd525ebce218a98122e' }],
  [1004, 13, 'SUCCESS', 0, '2026-12-15T06:22:51Z', 125, 'admin-2.0.war'],
  [1005, 15, 'FAILURE', 0, '2026-12-15T08:30:12Z', 74, 'report-job-1.0.0.tar.gz'],
  [1006, 15, 'SUCCESS', 0, '2026-12-15T09:05:33Z', 98, 'report-job-1.0.0.tar.gz'],
  [1007, 16, 'SUCCESS', 0, '2026-12-15T11:47:09Z', 62, { event: 'pull_request', branch: 'main', head: 'feature/coupon-api', pr: 218, action: 'synchronize', sha: '52cc0c7c3f1de4dd8d6e45c18f04ac1d2a76b5f7' }],
  [1008, 14, 'SUCCESS', 0, '2026-12-16T01:40:27Z', 266, 'gateway-0.4.0'],
  [1009, 16, 'SUCCESS', 0, '2026-12-16T02:15:02Z', 67, { event: 'push', branch: 'main', sha: 'cab1a36cb0119a34f6348a1a660b4c644f8fb9d1' }],
  [1010, 12, 'SUCCESS', 1, '2026-12-16T08:09:31Z', 1301, 'order-service-1.8.2.jar'],
  [1011, 17, 'SUCCESS', 0, '2026-12-16T09:20:45Z', 51, { event: 'push', branch: 'feature/refund-flow', sha: 'a276e87e134401bf53342f3ff1206e790036debc' }],
  [1012, 13, 'SUCCESS', 0, '2026-12-16T10:02:10Z', 131, 'admin-2.0.war'],
  [1013, 9, 'SUCCESS', 0, '2026-12-16T10:40:55Z', 12, null],
  [1014, 16, 'SUCCESS', 0, '2026-12-16T12:31:37Z', 65, { event: 'push', branch: 'main', sha: '0871e8e131024f8c60586cbdafff38990db4eaa9' }],
  [1015, 16, 'SUCCESS', 0, '2026-12-17T01:02:14Z', 63, { event: 'push', branch: 'main', sha: '684c7ab80a122483d0f8140c6cc1d97cbc735eba' }],
  [1016, 14, 'FAILURE', 0, '2026-12-17T01:48:20Z', 225, 'gateway-0.4.0'],
  [1017, 14, 'SUCCESS', 0, '2026-12-17T02:15:41Z', 362, 'gateway-0.4.0'],
  [1018, 17, 'SUCCESS', 0, '2026-12-17T02:52:06Z', 49, { event: 'push', branch: 'feature/coupon-api', sha: '13587385d46a5d225b6ad0afc9e89aa460a9e57d' }],
  [1019, 13, 'SUCCESS', 0, '2026-12-17T03:30:29Z', 128, 'admin-2.0.war'],
  [1020, 16, 'SUCCESS', 0, '2026-12-17T04:06:53Z', 66, { event: 'pull_request', branch: 'main', head: 'feature/refund-flow', pr: 224, action: 'opened', sha: '3839f6265bba0f422ba404dbe298e005772f4553' }],
  [1021, 15, 'SUCCESS', 0, '2026-12-17T05:15:08Z', 101, 'report-job-1.0.0.tar.gz'],
  [1022, 16, 'SUCCESS', 0, '2026-12-17T06:20:37Z', 64, { event: 'push', branch: 'main', sha: '6de51bd26fff0cda5ca178d0a7203f794979c7a1' }],
  [1023, 12, 'SUCCESS', 0, '2026-12-17T06:44:02Z', 214, 'order-service-1.8.2.jar'],
  [1024, 12, 'FAILURE', 1, '2026-12-17T06:46:18Z', 753, 'order-service-1.9.0-SNAPSHOT.jar'],
  [1025, 14, 'RUNNING', 0, '2026-12-17T07:16:08Z', null, 'gateway-0.4.1'],
  // 12-15 的第一次：部署了 1.9.0-SNAPSHOT 当时的内容，之后同名 SNAPSHOT 被重新上传，重试时以 ARTIFACT_OVERWRITTEN 失败
  [1000, 12, 'FAILURE', 1, '2026-12-15T00:40:12Z', 4075, 'order-service-1.9.0-SNAPSHOT.jar'],
  // 12-11 到 12-14 的历史执行，都已成功（不能重试），让“近 7 天的执行”每天都有数据；放在最后，前面执行的发布 ID 不变
  [989, 16, 'SUCCESS', 0, '2026-12-11T02:14:09Z', 63, { event: 'push', branch: 'main', sha: '4e1f0a9c72b35d8e6a0f1c2b9d74e3a5c8b61f07' }],
  [990, 12, 'SUCCESS', 0, '2026-12-11T08:05:22Z', 188, 'order-service-1.8.1.jar'],
  [991, 13, 'SUCCESS', 0, '2026-12-12T01:35:47Z', 127, 'admin-1.9.war'],
  [992, 15, 'SUCCESS', 0, '2026-12-12T06:20:13Z', 96, 'report-job-0.9.0.zip'],
  [993, 17, 'SUCCESS', 0, '2026-12-12T09:02:51Z', 47, { event: 'push', branch: 'feature/coupon-api', sha: 'b7d20c4e91a3f58d2e6c0a7b4f19d83e5c2a6b90' }],
  [994, 14, 'SUCCESS', 0, '2026-12-13T02:41:30Z', 251, 'gateway-0.3.2'],
  [995, 16, 'SUCCESS', 0, '2026-12-13T07:12:44Z', 61, { event: 'push', branch: 'main', sha: '91c3e5a7d0b24f68e1a9c3d57b0e2f4a6c8d1e3b' }],
  [996, 13, 'SUCCESS', 0, '2026-12-14T02:30:18Z', 133, 'admin-2.0.war'],
  [997, 16, 'SUCCESS', 0, '2026-12-14T03:18:06Z', 65, { event: 'pull_request', branch: 'main', head: 'feature/order-search', pr: 212, action: 'opened', sha: 'c58a1e7f3b09d24e6a8c1f5b7d3e90a2b4c6d8e1' }],
  [998, 15, 'SUCCESS', 0, '2026-12-14T06:47:55Z', 99, 'report-job-1.0.0.tar.gz'],
  [999, 9, 'SUCCESS', 0, '2026-12-14T08:55:31Z', 11, null],
]
const OUT_1010 = ['restarting order-service with order-service-1.8.2.jar', 'waiting for order-service to become healthy']
  .concat(Array(6).fill('curl: (22) The requested URL returned error: 503'))
  .concat(['health check failed after 60s, last service log:',
    'Dec 16 16:10:58 order-a java[30117]: liquibase.lockservice : Waiting for changelog lock....',
    'Dec 16 16:11:08 order-a java[30117]: liquibase.lockservice : Waiting for changelog lock....',
    'firefly: deploy script exited with 3', '']).join('\n');
const OUT_1024 = ['restarting order-service with order-service-1.9.0-SNAPSHOT.jar', 'waiting for order-service to become healthy']
  .concat(Array(6).fill("curl: (7) Failed to connect to 127.0.0.1 port 8080 after 0 ms: Couldn't connect to server"))
  .concat(['health check failed after 60s, last service log:',
    'Dec 17 14:57:58 order-a java[48213]: ***************************',
    'Dec 17 14:57:58 order-a java[48213]: APPLICATION FAILED TO START',
    'Dec 17 14:57:58 order-a java[48213]: ***************************',
    "Dec 17 14:57:58 order-a java[48213]: Description: Failed to bind properties under 'order.payment.timeout' to java.time.Duration",
    'Dec 17 14:57:59 order-a systemd[1]: order-service.service: Main process exited, code=exited, status=1/FAILURE',
    "Dec 17 14:57:59 order-a systemd[1]: order-service.service: Failed with result 'exit-code'.",
    'firefly: deploy script exited with 3', '']).join('\n');
const OUT_1000 = ['restarting order-service with order-service-1.9.0-SNAPSHOT.jar', 'waiting for order-service to become healthy']
  .concat(Array(6).fill('curl: (22) The requested URL returned error: 503'))
  .concat(['health check failed after 60s, last service log:',
    'Dec 15 08:41:19 order-a java[21877]: HikariPool-1 - Exception during pool initialization.',
    "Dec 15 08:41:19 order-a java[21877]: java.sql.SQLSyntaxErrorException: Unknown column 'refund_reason' in 'field list'",
    'firefly: deploy script exited with 3', '']).join('\n');
// 需要特别说明的执行：任务状态 [status, executionAttempt] 和部署记录（新的尝试在前）
export const SPECIAL: Record<number, SpecialBuild> = {
  1005: { jobs: { 'deploy-report-worker': ['FAILURE', 0], 'report-smoke-check': ['PENDING', 0] },
    deploy: { 'deploy-report-worker': [{ att: 0, result: 'FAILURE', exit: 202, start: '2026-12-15T08:30:20.441207Z', end: '2026-12-15T08:31:22.918355Z', out: 'firefly: required tool not found: tar\n' }] } },
  1010: { jobs: { 'deploy-order-a': ['SUCCESS', 1], 'verify-order-a': ['SUCCESS', 1], 'release-announcement': ['SUCCESS', 1] },
    deploy: {
      'deploy-order-a': [
        { att: 1, result: 'SUCCESS', start: '2026-12-16T08:30:05.118204Z', end: '2026-12-16T08:30:41.902377Z' },
        { att: 0, result: 'FAILURE', exit: 3, start: '2026-12-16T08:10:00.507311Z', end: '2026-12-16T08:11:12.035618Z', out: OUT_1010 }],
      'deploy-order-b': [{ att: 0, result: 'SUCCESS', start: '2026-12-16T08:10:00.512944Z', end: '2026-12-16T08:10:39.406121Z' }] } },
  1016: { jobs: { 'deploy-gateway-canary': ['FAILURE', 0], 'deploy-gateway-node1': ['PENDING', 0], 'deploy-gateway-node2': ['PENDING', 0] },
    deploy: { 'deploy-gateway-canary': [{ att: 0, result: 'FAILURE', code: 'VOLCANO_DEPLOY_DELIVERY_TIMEOUT', exit: null, pcode: 'TaskDeliveryTimeout', pmsg: 'The task was not delivered to the instance before the timeout.', start: '2026-12-17T01:48:29.660147Z', end: '2026-12-17T01:52:01.227093Z', out: '' }] } },
  1023: { deploy: { 'deploy-order-a': [{ att: 0, result: 'SUCCESS', start: '2026-12-17T06:44:12.118506Z', end: '2026-12-17T06:47:28.402761Z' }] } },
  1024: { jobs: { 'deploy-order-a': ['FAILURE', 1], 'verify-order-a': ['PENDING', 1], 'verify-order-b': ['SUCCESS', 1], 'release-announcement': ['PENDING', 1] },
    deploy: {
      'deploy-order-a': [
        { att: 1, result: 'FAILURE', exit: 3, start: '2026-12-17T06:57:44.208117Z', end: '2026-12-17T06:58:47.553902Z', out: OUT_1024 },
        { att: 0, result: 'FAILURE', exit: 201, start: '2026-12-17T06:46:31.402518Z', end: '2026-12-17T06:46:39.917344Z', out: 'firefly: another deployment of order-service is running on this host\n' }],
      'deploy-order-b': [{ att: 0, result: 'SUCCESS', start: '2026-12-17T06:46:31.455091Z', end: '2026-12-17T06:47:20.130775Z' }] } },
  1025: { jobs: { 'deploy-gateway-canary': ['RUNNING', 0], 'deploy-gateway-node1': ['PENDING', 0], 'deploy-gateway-node2': ['PENDING', 0] },
    deploy: { 'deploy-gateway-canary': [{ att: 0, phase: 'INVOKED', start: '2026-12-17T07:16:15.374829Z' }] } },
  // frozen 是触发时冻结的快照：那时的 1.9.0-SNAPSHOT 还是旧内容，和制品库里现在的不一样
  1000: { frozen: { sizeBytes: 48467292, sha256: '9a51c3e07d2b4f86a1e0c5d9b37f2a64e8c1d05b9f73a2e64c8b0d1f5a6e3c92' },
    jobs: { 'deploy-order-a': ['FAILURE', 1], 'verify-order-a': ['PENDING', 1], 'release-announcement': ['PENDING', 1] },
    deploy: {
      'deploy-order-a': [
        { att: 1, nodispatch: true, code: 'ARTIFACT_OVERWRITTEN', msg: 'Artifact order-service-1.9.0-SNAPSHOT.jar was uploaded again after it was selected; run the pipeline again', end: '2026-12-15T01:48:07.311540Z' },
        { att: 0, result: 'FAILURE', exit: 3, start: '2026-12-15T00:40:20.118733Z', end: '2026-12-15T00:41:24.672019Z', out: OUT_1000 }],
      'deploy-order-b': [{ att: 0, result: 'SUCCESS', start: '2026-12-15T00:40:20.140286Z', end: '2026-12-15T00:40:58.905512Z' }] } },
}
export const DEPLOY_MSG: Record<string, string> = {
  VOLCANO_DEPLOY_LOCKED: 'another deployment of this application is running on the instance',
  VOLCANO_DEPLOY_TOOL_MISSING: 'a required tool is missing on the instance',
  VOLCANO_DEPLOY_DOWNLOAD_FAILED: 'the instance failed to download the artifact',
  VOLCANO_DEPLOY_VERIFY_FAILED: 'the downloaded file does not match the selected artifact',
  VOLCANO_DEPLOY_PREPARE_FAILED: 'the release could not be prepared on the instance',
  VOLCANO_DEPLOY_COMMAND_TIMEOUT: 'the command exceeded its timeout and was terminated',
  VOLCANO_DEPLOY_DELIVERY_TIMEOUT: 'the command was not delivered to the instance in time',
  VOLCANO_DEPLOY_COMMAND_FAILED: 'the command failed without an exit code',
}
export const EXIT_CODES: Record<number, string> = { 201: 'VOLCANO_DEPLOY_LOCKED', 202: 'VOLCANO_DEPLOY_TOOL_MISSING', 203: 'VOLCANO_DEPLOY_DOWNLOAD_FAILED', 204: 'VOLCANO_DEPLOY_VERIFY_FAILED', 205: 'VOLCANO_DEPLOY_PREPARE_FAILED', 206: 'VOLCANO_DEPLOY_COMMAND_TIMEOUT' };
// 错误码的中文解读：[发生了什么, 接下来怎么做]
export const CODE_ZH: Record<string, [string, string]> = {
  VOLCANO_DEPLOY_SCRIPT_FAILED: ['部署脚本以非 0 退出。', '实例上的 current 已切回上一个版本。先看下面的输出找原因；如果是环境问题，修好后可以重试。'],
  VOLCANO_DEPLOY_LOCKED: ['同一台机器上，这个应用的另一次部署还没有结束（退出码 201）。', '等那次部署结束后再重试。'],
  VOLCANO_DEPLOY_TOOL_MISSING: ['目标机器缺少必需的命令（退出码 202）。', '按输出装好缺少的工具后重试。'],
  VOLCANO_DEPLOY_DOWNLOAD_FAILED: ['实例从 TOS 下载制品失败（退出码 203）。', '检查实例的出网和 TOS 访问后重试。'],
  VOLCANO_DEPLOY_VERIFY_FAILED: ['下载到的文件大小或 SHA-256 与快照不一致（退出码 204）。', '确认制品没有被改动后，重新触发一次。'],
  VOLCANO_DEPLOY_PREPARE_FAILED: ['创建目录、解包、放置或切换 current 失败（退出码 205）。', '检查磁盘空间和目录权限后重试。'],
  VOLCANO_DEPLOY_COMMAND_TIMEOUT: ['没有在 timeoutSeconds 内完成。', '流水线不能修改；需要更长的超时，请新建一条流水线。'],
  VOLCANO_DEPLOY_DELIVERY_TIMEOUT: ['命令一直没有送达实例，目标机器没有任何变化。', '确认云助手在线后重试。'],
  VOLCANO_DEPLOY_COMMAND_FAILED: ['命令失败了，但没有退出码。', '看一下云助手返回的错误信息，再决定是否重试。'],
  VOLCANO_DEPLOY_RESULT_UNKNOWN: ['截止时间前没有拿到结果，目标可能其实已经部署好了。', '先到机器上人工确认；重试可能让脚本执行两次。'],
  VOLCANO_DISPATCH_UNKNOWN: ['不确定命令是否已经发出（没有重发）。', '先到机器上人工确认；重试可能让脚本执行两次。'],
  VOLCANO_DEPLOY_ARTIFACT_MISSING: ['这次执行没有制品快照。', '重试没有用，请重新触发。'],
  ARTIFACT_OVERWRITTEN: ['选中的 SNAPSHOT 在选择之后被重新上传了。', '重试没有用，请重新触发。'],
}
