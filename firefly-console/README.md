# Firefly Console

[简体中文](#简体中文) · [English](#english)

## 简体中文

Firefly 的 Web 控制台，用 Vite、Vue 3、Vue Router 和 TypeScript 搭建。它是一个独立的前端工程，不在 Maven Reactor 里：用 npm 单独构建，`mvn verify` 不会构建它。

### 环境要求

- Node.js 20.19+ 或 22.12+（Vite 8 的要求）
- 两个后端服务都已经启动：流水线服务 `firefly-app` 和制品库服务 `firefly-artifact`（地址见下面的“连接后端”）
- 已有环境的流水线数据库执行过升级脚本 `firefly-app/src/main/resources/v6_build_times.sql`（新环境用 `v1.sql` 建库，不需要这一步）

### 常用命令

在 `firefly-console/` 目录下运行：

```bash
npm install        # 安装依赖
npm run dev        # 启动开发服务器，默认 http://localhost:5173
npm run build      # 类型检查，再构建到 dist/
npm run preview    # 在本地预览 dist/ 里的构建结果
```

### 页面

控制台分概览、流水线和制品库三部分：

- 流水线：流水线列表、新建流水线、触发流水线、执行记录、执行状态
- 制品库：制品库列表、新建制品库、制品库详情、制品详情、上传制品

地址用 hash 路由，比如 `#/builds/1024`。

页面读写的都是两个后端服务里的真实数据，原来 `src/mock/` 里的模拟数据已经删除。这些操作会改变后端的数据：触发流水线、重试、上传制品、新建流水线、新建和删除制品库。

按 Shift+A，或者在 `#` 前面加上 `?api=1`（比如 `http://localhost:5173/?api=1#/builds`），页面上会标出每一处对应的后端接口，以及还缺哪些接口。按 `?` 可以查看全部快捷键。

### 连接后端

两个后端服务都没有配置 CORS，浏览器不能直接跨端口调用它们。所以控制台只向自己的源发请求，再按前缀转发：

| 前缀 | 转发到 | 默认地址 |
| --- | --- | --- |
| `/pipeline-api/` | 流水线服务 `firefly-app` | `http://127.0.0.1:9999` |
| `/artifact-api/` | 制品库服务 `firefly-artifact` | `http://127.0.0.1:9998` |

转发时会去掉前缀，比如 `/artifact-api/api/artifacts/repositories` 会转成制品库服务的 `/api/artifacts/repositories`。两个服务都没有鉴权，所以有些地址不转发：流水线服务的 `/admin/`（消息和 Outbox 的管理接口）不转发，其余地址都转发；制品库服务只转发 `/api/`，`/internal/` 下的接口会发出预签名下载地址，只给流水线服务用。不转发的地址直接回 404。

开发和预览时由 `vite.config.ts` 里的代理转发。后端不在默认地址时，在 `firefly-console/.env.local` 里设置（这个文件不会提交）：

```dotenv
FIREFLY_PIPELINE_URL=http://127.0.0.1:9999
FIREFLY_ARTIFACT_URL=http://127.0.0.1:9998
```

部署时由反向代理按同样的规则转发，比如下面的 nginx 配置。路径里带“;”的请求也不转发：后端匹配路径时会忽略“;”后面的参数，带上它能绕过前缀的检查。上传的请求体就是文件本身，大小由制品库服务自己检查，所以上传的路径不限制请求体大小，也不先把整个文件缓存在 nginx 里：

```nginx
location ~ "^/(pipeline|artifact)-api/.*;" { return 404; }
location ~ "^/pipeline-api/admin(/|$)" { return 404; }
location /pipeline-api/ { proxy_pass http://127.0.0.1:9999/; }
location /artifact-api/api/ {
    proxy_pass http://127.0.0.1:9998/api/;
    client_max_body_size 0;
    proxy_request_buffering off;
}
location /artifact-api/ { return 404; }
location / {
    root /path/to/firefly-console/dist;
    try_files $uri $uri/ /index.html;
}
```

## English

The web console for Firefly, built with Vite, Vue 3, Vue Router, and TypeScript. It is a standalone frontend project outside the Maven Reactor: build it with npm; `mvn verify` does not build it.

### Requirements

- Node.js 20.19+ or 22.12+ (required by Vite 8)
- Both backend services running: the pipeline service `firefly-app` and the artifact service `firefly-artifact` (addresses under "Connecting to the backend")
- For an existing environment, the upgrade script `firefly-app/src/main/resources/v6_build_times.sql` applied to the pipeline database (a new environment built from `v1.sql` does not need it)

### Commands

Run these in `firefly-console/`:

```bash
npm install        # install dependencies
npm run dev        # start the dev server, http://localhost:5173 by default
npm run build      # type-check, then build into dist/
npm run preview    # preview the build in dist/ locally
```

### Pages

The console has three parts: the overview, pipelines, and artifact repositories.

- Pipelines: pipeline list, new pipeline, trigger a pipeline, builds, build status
- Artifact repositories: repository list, new repository, repository details, artifact details, upload an artifact

Addresses use hash routing, for example `#/builds/1024`.

The pages read and write the real data of the two backend services; the former mock data in `src/mock/` has been removed. These actions change data in the backend: triggering a pipeline, retrying, uploading an artifact, creating a pipeline, and creating or deleting a repository.

Press Shift+A, or add `?api=1` before the `#` (for example `http://localhost:5173/?api=1#/builds`), to mark the backend endpoint behind each part of a page and the endpoints that are still missing. Press `?` to see all keyboard shortcuts.

### Connecting to the backend

Neither backend service enables CORS, so the browser cannot call them across ports. The console therefore sends every request to its own origin, and a proxy forwards it by prefix:

| Prefix | Forwarded to | Default address |
| --- | --- | --- |
| `/pipeline-api/` | Pipeline service `firefly-app` | `http://127.0.0.1:9999` |
| `/artifact-api/` | Artifact service `firefly-artifact` | `http://127.0.0.1:9998` |

The prefix is removed when forwarding. For example, `/artifact-api/api/artifacts/repositories` becomes `/api/artifacts/repositories` on the artifact service. Neither service has authentication, so some paths are not forwarded. Of the pipeline service, everything except `/admin/` (the message and outbox admin endpoints) is forwarded. Of the artifact service, only `/api/` is forwarded, because its `/internal/` endpoints hand out presigned download URLs and are meant for the pipeline service alone. Paths that are not forwarded get a 404 from the proxy.

During development and preview, the proxy in `vite.config.ts` forwards the requests. If the services are not at the default addresses, set them in `firefly-console/.env.local` (this file is not committed):

```dotenv
FIREFLY_PIPELINE_URL=http://127.0.0.1:9999
FIREFLY_ARTIFACT_URL=http://127.0.0.1:9998
```

In production, a reverse proxy forwards them with the same rules, for example the nginx configuration below. It also refuses paths that contain `;`: the backends ignore the parameters after a `;` when they match a path, so a `;` could get past the prefix checks. An upload's request body is the file itself and the artifact service checks its size, so the upload path sets no body size limit and does not buffer the whole file in nginx first:

```nginx
location ~ "^/(pipeline|artifact)-api/.*;" { return 404; }
location ~ "^/pipeline-api/admin(/|$)" { return 404; }
location /pipeline-api/ { proxy_pass http://127.0.0.1:9999/; }
location /artifact-api/api/ {
    proxy_pass http://127.0.0.1:9998/api/;
    client_max_body_size 0;
    proxy_request_buffering off;
}
location /artifact-api/ { return 404; }
location / {
    root /path/to/firefly-console/dist;
    try_files $uri $uri/ /index.html;
}
```
