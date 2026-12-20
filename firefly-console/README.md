# Firefly Console

[简体中文](#简体中文) · [English](#english)

## 简体中文

Firefly 的 Web 控制台，用 Vite、Vue 3 和 TypeScript 搭建。它是一个独立的前端工程，不在 Maven Reactor 里：用 npm 单独构建，`mvn verify` 不会构建它。

### 环境要求

- Node.js 20.19+ 或 22.12+（Vite 8 的要求）

### 常用命令

在 `firefly-console/` 目录下运行：

```bash
npm install        # 安装依赖
npm run dev        # 启动开发服务器，默认 http://localhost:5173
npm run build      # 类型检查，再构建到 dist/
npm run preview    # 在本地预览 dist/ 里的构建结果
```

### 连接后端

两个后端服务都没有配置 CORS，浏览器不能直接跨端口调用它们。所以控制台只向自己的源发请求，再按前缀转发：

| 前缀 | 转发到 | 默认地址 |
| --- | --- | --- |
| `/pipeline-api/` | 流水线服务 `firefly-app` | `http://127.0.0.1:9999` |
| `/artifact-api/` | 制品库服务 `firefly-artifact` | `http://127.0.0.1:9998` |

转发时会去掉前缀，比如 `/artifact-api/api/artifacts/repositories` 会转成制品库服务的 `/api/artifacts/repositories`。

开发和预览时由 `vite.config.ts` 里的代理转发。后端不在默认地址时，在 `firefly-console/.env.local` 里设置（这个文件不会提交）：

```dotenv
FIREFLY_PIPELINE_URL=http://127.0.0.1:9999
FIREFLY_ARTIFACT_URL=http://127.0.0.1:9998
```

部署时由反向代理按同样的规则转发，比如 nginx：

```nginx
location /pipeline-api/ { proxy_pass http://127.0.0.1:9999/; }
location /artifact-api/ { proxy_pass http://127.0.0.1:9998/; }
location / {
    root /path/to/firefly-console/dist;
    try_files $uri $uri/ /index.html;
}
```

首页会用只读接口检查两个服务能不能通过代理连上。

## English

The web console for Firefly, built with Vite, Vue 3, and TypeScript. It is a standalone frontend project outside the Maven Reactor: build it with npm; `mvn verify` does not build it.

### Requirements

- Node.js 20.19+ or 22.12+ (required by Vite 8)

### Commands

Run these in `firefly-console/`:

```bash
npm install        # install dependencies
npm run dev        # start the dev server, http://localhost:5173 by default
npm run build      # type-check, then build into dist/
npm run preview    # preview the build in dist/ locally
```

### Connecting to the backend

Neither backend service enables CORS, so the browser cannot call them across ports. The console sends every request to its own origin, and a proxy forwards it by prefix:

| Prefix | Forwarded to | Default address |
| --- | --- | --- |
| `/pipeline-api/` | Pipeline service `firefly-app` | `http://127.0.0.1:9999` |
| `/artifact-api/` | Artifact service `firefly-artifact` | `http://127.0.0.1:9998` |

The prefix is removed when forwarding. For example, `/artifact-api/api/artifacts/repositories` becomes `/api/artifacts/repositories` on the artifact service.

During development and preview, the proxy in `vite.config.ts` forwards the requests. If the services are not at the default addresses, set them in `firefly-console/.env.local` (this file is not committed):

```dotenv
FIREFLY_PIPELINE_URL=http://127.0.0.1:9999
FIREFLY_ARTIFACT_URL=http://127.0.0.1:9998
```

In production, a reverse proxy forwards them with the same rules, for example nginx:

```nginx
location /pipeline-api/ { proxy_pass http://127.0.0.1:9999/; }
location /artifact-api/ { proxy_pass http://127.0.0.1:9998/; }
location / {
    root /path/to/firefly-console/dist;
    try_files $uri $uri/ /index.html;
}
```

The home page calls read-only endpoints to check that both services are reachable through the proxy.
