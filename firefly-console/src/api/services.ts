// 控制台访问两个后端服务时用的同源前缀：开发时由 vite.config.ts 里的代理转发，部署时由反向代理转发，转发时会去掉前缀。
// 这里的前缀要和 vite.config.ts 里的保持一致。
export const PIPELINE_API = '/pipeline-api'
export const ARTIFACT_API = '/artifact-api'
