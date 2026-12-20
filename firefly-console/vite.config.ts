import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv, type ProxyOptions } from 'vite'

// 两个后端服务都没有配置 CORS，浏览器直接跨端口调用会被拦下，所以页面只向控制台自己的源发请求：
// /pipeline-api/ 开头的转给流水线服务（firefly-app），/artifact-api/ 开头的转给制品库服务（firefly-artifact），转发时去掉前缀。
// 开发和预览时由这里的代理转发；部署时由反向代理（比如 nginx）按同样的规则转发。前缀要和 src/api/services.ts 里的保持一致。
const PIPELINE_PREFIX = '/pipeline-api'
const ARTIFACT_PREFIX = '/artifact-api'

function backend(prefix: string, target: string): ProxyOptions {
  return { target, changeOrigin: true, rewrite: (path) => path.slice(prefix.length) }
}

export default defineConfig(({ mode }) => {
  // 后端地址默认是本机的 9999 和 9998；不一样时在 .env.local 里或环境变量中设置 FIREFLY_PIPELINE_URL、FIREFLY_ARTIFACT_URL
  const env = loadEnv(mode, import.meta.dirname, 'FIREFLY_')
  const proxy: Record<string, ProxyOptions> = {
    [`${PIPELINE_PREFIX}/`]: backend(PIPELINE_PREFIX, env.FIREFLY_PIPELINE_URL || 'http://127.0.0.1:9999'),
    [`${ARTIFACT_PREFIX}/`]: backend(ARTIFACT_PREFIX, env.FIREFLY_ARTIFACT_URL || 'http://127.0.0.1:9998'),
  }
  return {
    plugins: [vue()],
    server: { proxy },
    preview: { proxy },
  }
})
