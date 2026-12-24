import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv, type Plugin, type ProxyOptions } from 'vite'

// 两个后端服务都没有配置 CORS，浏览器直接跨端口调用会被拦下，所以页面只向控制台自己的源发请求：
// /pipeline-api/ 开头的转给流水线服务（firefly-app），/artifact-api/ 开头的转给制品库服务（firefly-artifact），转发时去掉前缀。
// 开发和预览时由这里的代理转发；部署时由反向代理（比如 nginx）按同样的规则转发。
// 两个服务都没有鉴权，所以有些地址不转发：流水线服务的 /admin/（消息和 Outbox 的管理接口）不转发，其余地址都转发；
// 制品库服务只转发 /api/，/internal/ 下的接口（会发出预签名下载地址）只给流水线服务用，不能开放给浏览器
const PIPELINE_PREFIX = '/pipeline-api'
const ARTIFACT_PREFIX = '/artifact-api'

// 判断用的路径：去掉查询参数，解码，去掉每一段里“;”后面的路径参数（Spring 匹配路径时不看它们），合并连续的“/”，
// 再按 URL 的规则处理“.”和“..”。这样 /artifact-api/api/../internal/… 这类写法绕不过下面的检查。解不了的返回 null
function normalizedPath(url: string | undefined): string | null {
  try {
    const path = decodeURIComponent((url ?? '').split('?')[0]).split('/').map((seg) => seg.split(';')[0]).join('/').replace(/\/{2,}/g, '/')
    return new URL(path, 'http://localhost').pathname
  } catch {
    return null
  }
}

// allowed 看规范化后的路径：不允许的由开发服务器直接回 404（bypass 返回 false），不转发给后端
function backend(prefix: string, target: string, allowed: (path: string) => boolean): ProxyOptions {
  return {
    target,
    changeOrigin: true,
    rewrite: (path) => path.slice(prefix.length),
    bypass: (req) => {
      const path = normalizedPath(req.url)
      return path !== null && allowed(path) ? undefined : false
    },
  }
}
const pipelineAllowed = (path: string): boolean =>
  path.startsWith(`${PIPELINE_PREFIX}/`) && path !== `${PIPELINE_PREFIX}/admin` && !path.startsWith(`${PIPELINE_PREFIX}/admin/`)
const artifactAllowed = (path: string): boolean => path.startsWith(`${ARTIFACT_PREFIX}/api/`)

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
