import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv, type Plugin, type ProxyOptions } from 'vite'

// 两个后端服务都没有配置 CORS，浏览器直接跨端口调用会被拦下，所以页面只向控制台自己的源发请求：
// /pipeline-api/ 开头的转给流水线服务（firefly-app），/artifact-api/ 开头的转给制品库服务（firefly-artifact），转发时去掉前缀。
// 开发和预览时由这里的代理转发；部署时由反向代理（比如 nginx）按同样的规则转发。
// 两个服务都没有鉴权，所以有些地址不转发：流水线服务的 /admin/（消息和 Outbox 的管理接口）不转发，其余地址都转发；
// 制品库服务只转发 /api/，/internal/ 下的接口（会发出预签名下载地址）只给流水线服务用，不能开放给浏览器
const PIPELINE_PREFIX = '/pipeline-api'
const ARTIFACT_PREFIX = '/artifact-api'

// 检查用的路径段，要和后端最终匹配的一样。转发时代理（http-proxy-3）会按 URL 的规则改写去掉前缀后的原始路径：
// 处理“.”和“..”（包括 %2e 的写法）、把“\”当成“/”、丢掉“#”后面的部分等；
// 后端（Tomcat 和 Spring）再按“/”分段、解码、忽略“;”后面的路径参数，Tomcat 还会处理去掉路径参数后出现的“..”。
// 所以只接受按 URL 规则改写后不变、每段解码后不是“.”或“..”、也不含“/”和“\”的路径，其余的返回 null。
// 控制台发出的路径都满足这些条件：浏览器发请求前已经按 URL 的规则处理过路径，控制台的路径段也只有字母、数字和“._-”
function backendSegments(url: string | undefined, prefix: string): string[] | null {
  const path = (url ?? '').split('?')[0].slice(prefix.length)
  try {
    if (new URL(path, 'http://localhost').pathname !== path) return null
    // 先解码再去掉“;”后面的部分：编码过的 %3B 也当成路径参数，比后端更严
    const segments = path.split('/').map((seg) => decodeURIComponent(seg).split(';')[0])
    if (segments.some((seg) => seg === '.' || seg === '..' || seg.includes('/') || seg.includes('\\'))) return null
    // 连续的“/”会被 Tomcat 合并，空段不算
    return segments.filter((seg) => seg !== '')
  } catch {
    // “%”后面不是两位十六进制等解码失败的情况
    return null
  }
}

// allowed 看后端匹配的路径段：不允许的由开发服务器直接回 404（bypass 返回 false），不转发给后端
function backend(prefix: string, target: string, allowed: (segments: string[]) => boolean): ProxyOptions {
  return {
    target,
    changeOrigin: true,
    rewrite: (path) => path.slice(prefix.length),
    bypass: (req) => {
      const segments = backendSegments(req.url, prefix)
      return segments !== null && allowed(segments) ? undefined : false
    },
  }
}
const pipelineAllowed = (segments: string[]): boolean => segments[0] !== 'admin'
const artifactAllowed = (segments: string[]): boolean => segments[0] === 'api'

// 上传大文件可能超过 5 分钟：Node 的 http 服务默认 requestTimeout 是 300000 毫秒，到时间会断开还在发送请求体的连接。
// 开发服务器和预览服务器都关掉这个超时
function noRequestTimeout(): Plugin {
  return {
    name: 'firefly-no-request-timeout',
    configureServer(server) {
      const s = server.httpServer
      if (s && 'requestTimeout' in s) s.requestTimeout = 0
    },
    configurePreviewServer(server) {
      const s = server.httpServer
      if ('requestTimeout' in s) s.requestTimeout = 0
    },
  }
}

export default defineConfig(({ mode }) => {
  // 后端地址默认是本机的 9999 和 9998；不一样时在 .env.local 里或环境变量中设置 FIREFLY_PIPELINE_URL、FIREFLY_ARTIFACT_URL
  const env = loadEnv(mode, import.meta.dirname, 'FIREFLY_')
  const proxy: Record<string, ProxyOptions> = {
    [`${PIPELINE_PREFIX}/`]: backend(PIPELINE_PREFIX, env.FIREFLY_PIPELINE_URL || 'http://127.0.0.1:9999', pipelineAllowed),
    [`${ARTIFACT_PREFIX}/`]: backend(ARTIFACT_PREFIX, env.FIREFLY_ARTIFACT_URL || 'http://127.0.0.1:9998', artifactAllowed),
  }
  return {
    plugins: [vue(), noRequestTimeout()],
    server: { proxy },
    preview: { proxy },
  }
})
