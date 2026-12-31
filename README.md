# Firefly

[简体中文](#简体中文) · [English](#english)

Firefly 是一个基于 Spring Boot、Kafka 和 MySQL 的流水线编排服务，提供顺序 Stage、串行或并行 Job Chain、插件执行、失败重试、GitHub 事件触发以及 Inbox/Outbox 消息可靠性能力。

Firefly is a pipeline orchestration service built with Spring Boot, Kafka, and MySQL. It supports ordered Stages, serial or parallel Job Chains, plugin execution, failed-build retry, GitHub event triggers, and reliable messaging through Inbox and Outbox patterns.

## 简体中文

### 项目概览

Firefly 将流水线定义和执行记录分离：Pipeline、Stage、Job 与 Plugin 都有独立的配置和 Build 数据。运行时由四类构建事件推进状态，并使用独立的 GitHub Webhook Topic 接收代码事件；入站消息和待发送事件持久化到 MySQL，确保故障可定位、可恢复。

核心能力：

- 创建和查询包含 Stage、Job Chain、Job 与 Plugin 的 Pipeline 配置。
- 手动触发 Pipeline，并创建完整的 Pipeline/Stage/Job/Plugin Build 拓扑。
- 同一 Pipeline Build 中的 Stage 按 `stage_order` 串行推进。
- 同一 Job Chain 内的 Job 串行执行，不同 Job Chain 可以并行推进。
- 使用数据库锁和条件状态转换汇聚并行 Job Chain，确保 Stage 终态只触发一次。
- 使用最多 24 个虚拟线程并行处理已归档的 Kafka 业务消息。
- 使用稳定的业务消息 UUID、Inbox 唯一约束和原子领取避免重复业务执行。
- 使用 Outbox 将业务状态修改和下游 Kafka 事件写入同一个 MySQL 事务。
- 在原 Pipeline Build 上重试失败执行，跳过已经成功的 Stage 和 Job。
- 通过 GitHub OAuth App 建立单用户 Connection，自动或手动注册每仓库独占 Webhook，并按事件、PR action 和分支规则一次触发多条 Pipeline。
- 通过管理 API 人工恢复 Inbox 和 Outbox 异常，不扫描或轮询这两类数据。

### 仓库结构

```text
firefly/
├── pom.xml                         # Maven 父工程和 Reactor 聚合入口
├── .env.example                    # 本地环境变量模板
├── config/                         # IntelliJ 代码风格配置
├── docs/                           # 技术设计文档
├── firefly-app/
│   ├── pom.xml                     # Spring Boot 可执行应用
│   └── src/
│       ├── main/java/firefly/      # Controller、Service、Repository、Entity 与 DTO
│       ├── main/resources/
│       │   ├── application.yaml    # 应用配置
│       │   ├── v1.sql              # 新环境完整数据库结构
│       │   └── v2_*.sql … v6_*.sql # 已有环境的升级脚本
│       └── test/                   # 单元测试和集成测试
├── firefly-console/                # Web 控制台（Vite + Vue 3 + TypeScript），不在 Maven Reactor 里
└── firefly-github/
    ├── pom.xml                     # GitHub 协议模块
    └── src/                        # OAuth、REST Client、Webhook 验签与事件解析
```

根工程的 `artifactId` 是 `firefly-parent`，负责统一 Java 版本、插件版本和模块构建顺序。`firefly-app` 的 Maven `artifactId` 保持为 `firefly`，并依赖 `firefly-github`。

### 执行模型

```text
Pipeline Build
└── Stage 1 Build                         按 stage_order 串行
    ├── Job Chain A                      链内串行
    │   ├── Job A1 → Plugin A1
    │   └── Job A2 → Plugin A2
    └── Job Chain B                      可与 Chain A 并行
        └── Job B1 → Plugin B1
└── Stage 2 Build                         Stage 1 成功后触发
```

- Build 状态包括 `PENDING`、`RUNNING`、`SUCCESS` 和 `FAILURE`。
- Pipeline、Stage、Job 和 Plugin Build 都保存 `execution_attempt`。
- 每条 Job Chain 只触发当前可运行的 Job，前一个 Job 成功后才触发下一个 Job。
- Stage 只有在所有 Job Chain 的尾 Job 都为 `SUCCESS` 后才能成功。
- 任意 Plugin 失败会使对应 Job 失败。之后同一个 Stage 不再启动新的 Job，其余 Job Chain 中还没开始的 Job 停在 `PENDING`。
- Stage 要等已经在运行的 Job 全部结束后才变为 `FAILURE`，再向上将 Pipeline 标记为失败。因此 Stage 或 Pipeline 一旦是 `FAILURE`，它下面就没有 Job 还在执行。
- 如果一个 Job 因为进程中断而停在 `RUNNING`，它所在的 Stage 不会结束，需要先[人工恢复](#inbox-人工恢复)对应的 Job 消息。
- 当前内置的 `TEXT` Plugin 是用于验证执行链路的最小模拟插件。

### Kafka、虚拟线程与消息可靠性

```mermaid
flowchart LR
    K1["Kafka 批量拉取"] --> I1["分类写入 Inbox"]
    I1 --> A["Inbox 提交后 ACK"]
    A --> S["24 个并发许可"]
    S --> V["每条新消息一个虚拟线程"]
    V --> C["原子领取 Inbox"]
    C --> T["业务状态 + Inbox SUCCESS + Outbox 同事务提交"]
    T --> P["事务提交后发布一次"]
    P --> K2["下游 Kafka Topic"]
```

#### 消费配置

| 项目 | 当前值 |
| --- | --- |
| 构建 Topic | `pipeline_message`、`stage_message`、`job_message`、`plugin_message` |
| GitHub Topic | `github_webhook_message` |
| Consumer Group | `firefly` |
| Listener 模式 | 批量消费 |
| 单次最大记录数 | `200` |
| ACK 模式 | `manual_immediate` |
| 每个 Listener 的 concurrency | `1` |
| 业务处理并发上限 | 每个应用实例共享 `24` 个许可 |
| 执行线程 | Java 25 虚拟线程，每条新消息一个任务 |

四个构建 Listener 共用同一个 `Semaphore(24)`，因此单个应用实例同时最多执行 24 条 Kafka 业务消息，而不是每个 Topic 各 24 条。批次先整体写入对应 Inbox 表并 ACK，随后才提交虚拟线程任务；业务失败不会依赖 Kafka 重投，而是保存在数据库中等待人工恢复。

`github_webhook_message` 由单独的 Listener 逐条处理，不占用这 24 个许可，也不经过 Inbox 表：它的幂等和重试由 `github_webhook_delivery` 表负责，见 [GitHub 触发](#github-触发)。

#### Inbox

| 消息类别 | Listener | Inbox 表 |
| --- | --- | --- |
| `PIPELINE` | `onPipelineMessage` | `pipeline_message` |
| `STAGE` | `onStageMessage` | `stage_message` |
| `JOB` | `onJobMessage` | `job_message` |
| `PLUGIN` | `onPluginMessage` | `plugin_message` |

```text
ARCHIVED ──原子领取──> PROCESSING ──业务事务提交──> SUCCESS
                            └──业务回滚──> FAILURE
PROCESSING ──人工核对并重置──> FAILURE ──人工重试──> PROCESSING
```

- 每张 Inbox 表唯一约束 `message_uuid` 和 `(topic, kafka_partition, kafka_offset)`。
- 业务消息 UUID 根据消息类型、Build ID、`executionAttempt` 和状态确定性生成；同一逻辑事件再次发送时 UUID 不变。
- 只有成功将 `ARCHIVED` 或 `FAILURE` 原子更新为 `PROCESSING` 的处理器可以执行业务。
- 业务状态修改、下游 Outbox 插入和 Inbox 的 `PROCESSING → SUCCESS` 在同一个事务中提交。
- 单条消息失败不会中断同批其他虚拟线程，错误信息保存在 `last_error`。
- `SUCCESS` 是终态；仓库中没有 Inbox 定时扫描或自动重试。
- 无法归档的消息（不是合法 JSON、不是 JSON 对象，或缺少合法的 `messageUUID`）不会进入 Inbox，也不会让同一批的其他消息归档失败：它被单独跳过，Kafka 位置、Key、原文和原因写入 `invalid_kafka_message` 表，与这一批的 Inbox 写入在同一个事务中提交。这张表目前没有管理接口，需要直接查询数据库。

#### Outbox

```text
PENDING ──原子领取──> PUBLISHING ──Kafka 确认──> SENT
                             └──发送异常──> FAILED
PUBLISHING ──人工核对并重置──> FAILED ──人工发布──> PUBLISHING
```

- 下游事件和业务状态修改在同一个 MySQL 事务中提交。
- 事务提交后只进行一次 Kafka 发布尝试，没有 Outbox 轮询器。发布在独立的虚拟线程上执行，等待 Kafka 确认时不占用数据库连接。
- `message_uuid` 是业务幂等键，`id` 是数据库自增主键。
- `publisher_id` 和条件更新防止多个线程同时发布同一事件。
- `SENT` 是终态；`PENDING`、`PUBLISHING` 和 `FAILED` 由管理员确认后处理。

> 如果 Kafka 已收到消息，但应用在写入 `SENT` 前宕机，Outbox 可能停在 `PUBLISHING`。重置前应先核对 Kafka；重新发布可能产生重复消息，下游 Inbox 会使用稳定 UUID 阻止重复业务执行。

### 失败 Pipeline 重试

`POST /pipeline-builds/{pipelineBuildID}/retry` 只接受状态为 `FAILURE` 的 Pipeline Build，其他状态返回 `409`：

1. 使用条件更新将 Pipeline 从 `FAILURE` 改为 `RUNNING`，同时递增 `execution_attempt`。
2. 继续使用原 Pipeline、Stage、Job 和 Plugin Build 记录，不生成新的 Pipeline Build。`VOLCANO_DEPLOY` 例外：部署 Job 的每次尝试新增一条部署记录，以前的记录保留。
3. 保留已经成功的 Stage 和 Job，不修改它们的 `execution_attempt`。
4. 将失败或未完成的节点重置为 `PENDING` 并写入新的执行轮次。
5. 在同一个事务中写入第一个待执行 Stage 的 Outbox 事件，提交后恢复消息链路。

Pipeline 变为 `FAILURE` 时已经没有 Job 在运行，所以重试不会把正在执行的 Job 再启动一遍。一个 Job 失败后，如果同一个 Stage 里还有 Job 在运行，Pipeline 仍是 `RUNNING`，这时重试返回 `409`，等它们结束后再重试。

旧轮次的迟到消息因为 `executionAttempt` 不匹配，不能修改新轮次状态。

### GitHub 触发

Firefly 通过一个 GitHub OAuth App 接入 GitHub。一个 Repository 只有一个 Subscription/Webhook，多条 Pipeline 通过各自的 `github_trigger_config` 共享该订阅，并使用 Pipeline 自身的 `branchPattern` 与 `triggerMatch` 过滤。接口列表见 [GitHub OAuth 与 Webhook](#github-oauth-与-webhook)。

#### 接入步骤

1. 在[配置](#配置)中填写 `GITHUB_*` 环境变量，并把 OAuth App 的 Callback URL 设置为 `GITHUB_REDIRECT_URI`。
2. 在浏览器中访问 `GET /api/github/oauth/authorize` 完成授权。回调成功后返回 Connection 及其 `connectionId`；OAuth Token 加密后保存。
3. 调用 `GET /api/github/connections/{id}/repositories` 查看可以订阅的仓库。
4. 调用 `PUT /api/github/connections/{id}/repositories/{owner}/{repo}/subscription` 订阅仓库。新订阅的状态是 `PROVISIONING`，收到并校验 GitHub 的 ping 事件后变为 `ACTIVE`。
5. 创建 `triggerOrigin` 为 `GITHUB`、`triggerModel` 为 `AUTOMATIC` 的 Pipeline，在 `originInfo.subscriptionId` 中填写订阅 ID。订阅必须是 `ACTIVE`。
6. 此后该仓库的 `push` 和 `pull_request` 事件会触发所有匹配的 Pipeline。

`AUTO` 模式使用 OAuth Token 创建、更新、ping 和删除 GitHub Repository Webhook；`MANUAL` 模式只在首次创建时返回一次 Secret，由管理员在 GitHub 设置中注册。

`MANUAL` 模式在 GitHub 上添加 Webhook 时，Payload URL 和 Secret 用订阅返回的值，Content type 要选 `application/json`。GitHub 默认的表单格式会得到 `415`，Firefly 不会记下这条 ping。

ping 没有通过时订阅会一直停在 `PROVISIONING`，GitHub 的 Webhook 投递记录里这条 ping 显示 `403` 或 `415`。排除原因之后，让 GitHub 再发一次 ping：`AUTO` 订阅调用 `POST /api/github/subscriptions/{id}/ping`；`MANUAL` 订阅在 GitHub 上这个 Webhook 的 Recent Deliveries 里对那条 ping 点 Redeliver，Firefly 会重新校验它。GitHub 只能重新投递最近 3 天的记录；更早的，在 GitHub 上删除并重新添加这个 Webhook（Payload URL、Secret 不变），或者调用 GitHub 的 `POST /repos/{owner}/{repo}/hooks/{hook_id}/pings`。

#### 匹配规则

| 项目 | 规则 |
| --- | --- |
| 事件 | `originInfo.events`，可选 `push` 和 `pull_request`，默认两者都监听 |
| PR action | `originInfo.pullRequestActions`，默认 `opened`、`reopened`、`synchronize`、`ready_for_review` |
| 匹配的分支 | `push` 使用被推送的分支名（不含 `refs/heads/`），`pull_request` 使用目标分支；Tag 推送不触发任何 Pipeline |
| `triggerMatch` | `ACCURATE` 要求分支名与 `branchPattern` 完全相同，`PREFIX` 要求以 `branchPattern` 开头 |
| 删除分支的 push | `originInfo.ignoreDeletePush` 默认为 `true`，即忽略 |

#### Delivery 处理与重试

- Webhook 入口使用每个仓库独立的 Secret 校验 `X-Hub-Signature-256`，请求体超过 2 MiB 时返回 `413`。同一个 Delivery ID 只入库一次，重复投递不会再次触发 Pipeline。
- Delivery 入库后通过 Outbox 发布到 `github_webhook_message`，再异步处理。

```text
RECEIVED ──领取──> PROCESSING ──全部触发成功──> SUCCESS
                        ├──没有匹配的 Pipeline──> IGNORED
                        └──有 Pipeline 触发失败──> RETRYABLE ──次数用完──> DEAD
```

- 定时任务默认每 60 秒执行一次：回收处理超过 5 分钟的 Delivery，并重试到期的 `RETRYABLE`。失败后默认等待 30 秒再重试，最多处理 5 次，之后变为 `DEAD`。这几个值都可以通过[配置](#配置)调整。
- `POST /api/github/deliveries/{deliveryId}/retry` 可以人工重试 `RETRYABLE` 或 `DEAD` 的 Delivery。
- 一个 Delivery 命中多条 Pipeline 时逐条触发，每条在自己的事务里创建 Build：其中一条失败不影响其余，失败的那条会在 `github_delivery_pipeline` 里记为 `RETRYABLE`（自动重试次数用完时为 `DEAD`）并保存错误摘要。只要有一条失败，Delivery 就会被标记为 `RETRYABLE` 并重试；重试只补上尚未成功的 Pipeline，已经成功的不会再创建 Build。
- 单条 Pipeline 的触发状态目前只能在 `github_delivery_pipeline` 表里查看；查询 Delivery 的接口只返回汇总后的状态和错误信息。

#### 删除订阅与重新订阅

删除订阅或断开 Connection 会禁用相关 Pipeline 的触发配置。之后可以用同一个 `PUT` 接口重新订阅该仓库：`DELETED` 或 `ORPHANED` 的订阅会复用原记录重建（可更换注册模式），并生成新的 Secret，`MANUAL` 模式会再返回一次。删除尚未完成（`DELETING`）时重新订阅返回 `409`，需先重试删除；GitHub 上 Hook 已不存在时删除视为成功。重新订阅不会自动恢复触发配置，需要对每条 Pipeline 调用 `POST /api/github/pipelines/{pipelineId}/trigger/enable`；订阅必须先回到 `ACTIVE`。

`MANUAL` 模式下由管理员注册的 Webhook 不会被 Firefly 删除：删除已经绑定了 Hook 的 `MANUAL` 订阅时，触发配置会被禁用，订阅变为 `ORPHANED`，接口返回 `409`，提示管理员到 GitHub 上手动删除该 Hook。

### 技术栈

| 组件 | 版本或用途 |
| --- | --- |
| Java | 25，包含虚拟线程 |
| Maven | 3.9+，多模块 Reactor 构建 |
| Spring Boot | 3.5.4 |
| Spring Data JPA | MySQL 数据访问 |
| Spring Kafka | Kafka 批量消费和生产 |
| MySQL | 本地示例使用 8.4 |
| Kafka | 本地示例使用 3.9.1 单节点 KRaft |
| HikariCP | 数据库连接池，最大连接数 30 |
| Testcontainers | MySQL 集成测试 |
| Embedded Kafka | Kafka 生产接线测试 |

### 快速开始

#### 1. 环境要求

- JDK 25
- Maven 3.9 或更高版本
- Docker

```bash
java -version
mvn -version
docker version
```

#### 2. 创建本地环境配置

```bash
cp .env.example .env
```

在 `.env` 中填写本机使用的 MySQL 账号和密码。`.env` 和其他 `.env.*` 文件默认被 Git 忽略，只有不包含凭据的 `.env.example` 会提交到仓库。生产环境应通过部署平台的 Secret 机制注入配置。

#### 3. 启动 MySQL

```bash
docker volume create firefly-mysql-data

docker run -d \
  --name firefly-mysql \
  --restart unless-stopped \
  --env-file .env \
  -p 127.0.0.1:3306:3306 \
  -v firefly-mysql-data:/var/lib/mysql \
  -v "$PWD/firefly-app/src/main/resources/v1.sql:/docker-entrypoint-initdb.d/001-schema.sql:ro" \
  mysql:8.4
```

```bash
docker exec firefly-mysql sh -c \
  'mysqladmin ping -u"$MYSQL_USER" --password="$MYSQL_PASSWORD"'
```

数据库脚本都在 `firefly-app/src/main/resources/` 下：

| 脚本 | 用途 |
| --- | --- |
| `v1.sql` | 新环境的完整建表脚本，只会在空数据卷第一次初始化时自动执行 |
| `v2_github_oauth.sql` | 升级没有 GitHub 集成的旧环境：新增 `branch_pattern` 列，并新增或扩展 GitHub 相关的表 |
| `v3_invalid_kafka_message.sql` | 升级已有环境：新增 `invalid_kafka_message` 表 |
| `v4_artifact_trigger.sql` | 升级已有环境：新增制品库触发源的 `artifact_trigger_config` 和 `artifact_trigger` 表 |
| `v5_volcano_deploy.sql` | 升级已有环境：新增部署到火山引擎 ECS 用的 `volcano_deploy_config` 和 `volcano_deploy_build` 表 |
| `v6_build_times.sql` | 升级已有环境：给 `pipeline_build`、`stage_build`、`job_build` 加时间列，并为列表查询加索引 |

新环境只需要 `v1.sql`。已有环境按版本号顺序手动执行尚未执行过的升级脚本，每个脚本只执行一次；脚本只进不退。

#### 4. 启动 Kafka

```bash
docker run -d \
  --name firefly-kafka \
  --restart unless-stopped \
  -p 127.0.0.1:9092:9092 \
  -e KAFKA_NODE_ID=1 \
  -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 \
  -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://localhost:9092 \
  -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
  -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 \
  -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
  -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 \
  -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 \
  -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 \
  -e KAFKA_NUM_PARTITIONS=3 \
  apache/kafka:3.9.1
```

创建应用需要的五个 Topic：

```bash
for topic in pipeline_message stage_message job_message plugin_message github_webhook_message; do
  docker exec firefly-kafka /opt/kafka/bin/kafka-topics.sh \
    --bootstrap-server localhost:9092 \
    --create \
    --if-not-exists \
    --topic "$topic" \
    --partitions 3 \
    --replication-factor 1
done
```

> 这个 Kafka 容器没有挂载数据卷，删除后重新创建时 offset 会从 0 开始。Inbox 按 `(topic, kafka_partition, kafka_offset)` 去重，如果此时 MySQL 里还保留着旧数据，落在旧位置上的新消息会被当作重复消息忽略。本地重建 Kafka 容器时，请连同 `firefly-mysql-data` 数据卷一起重建。

#### 5. 构建与运行

从仓库根目录执行完整构建：

```bash
mvn clean verify
```

开发环境运行 Spring Boot 应用：

```bash
mvn install -DskipTests
mvn -pl firefly-app spring-boot:run
```

或者运行打包后的可执行 JAR：

```bash
mvn clean package -DskipTests
java -jar firefly-app/target/firefly-0.0.1-SNAPSHOT.jar
```

默认服务地址为 `http://localhost:9999`。Spring Boot Maven 插件将运行目录固定为仓库根目录，因此应用可以读取根目录的 `.env`。服务启动后，可以按 [HTTP API](#http-api) 中的示例创建并触发第一条 Pipeline。

### 配置

应用启动时会读取运行目录下的 `.env`，也可以直接使用同名的环境变量。

| 环境变量 | 默认值 | 必填 | 用途 |
| --- | --- | --- | --- |
| `MYSQL_USER` | 无 | 是 | 应用数据库账号 |
| `MYSQL_PASSWORD` | 无 | 是 | 应用数据库密码 |
| `MYSQL_ROOT_PASSWORD` | 无 | 启动本地 MySQL 时 | MySQL root 密码 |
| `MYSQL_DATABASE` | `firefly`（示例文件） | 启动本地 MySQL 时 | 数据库名 |
| `MYSQL_URL` | `jdbc:mysql://localhost:3306/firefly` | 否 | JDBC URL |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | 否 | Kafka Broker 地址 |
| `SERVER_PORT` | `9999` | 否 | HTTP 端口 |
| `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` | 无 | 使用 GitHub 时 | OAuth App 凭据 |
| `GITHUB_REDIRECT_URI` | 无 | 使用 GitHub 时 | OAuth Callback URL，路径为 `/api/github/oauth/callback` |
| `GITHUB_WEBHOOK_CALLBACK_URL` | 无 | 使用 GitHub 时 | 所有仓库共用的 HTTPS Webhook URL，路径为 `/api/github/webhooks` |
| `GITHUB_ENCRYPTION_KEY` | 无 | 使用 GitHub 时 | Base64 编码的 32 字节 Token/Secret 加密密钥，可用 `openssl rand -base64 32` 生成 |
| `GITHUB_ENCRYPTION_KEY_VERSION` | `v1` | 否 | 加密密钥的版本标识 |
| `GITHUB_SCOPES` | `admin:repo_hook` | 否 | OAuth 授权范围 |
| `GITHUB_OAUTH_STATE_TTL` | `10m` | 否 | OAuth state 的有效期 |
| `GITHUB_OAUTH_BASE_URL` | `https://github.com` | 否 | OAuth 授权地址 |
| `GITHUB_API_BASE_URL` | `https://api.github.com` | 否 | GitHub REST API 地址 |
| `GITHUB_API_VERSION` | `2026-03-10` | 否 | GitHub REST API 版本 |
| `GITHUB_USER_AGENT` | `firefly` | 否 | 调用 GitHub 时使用的 User-Agent |
| `GITHUB_PROCESSING_LEASE_TIMEOUT` | `5m` | 否 | Delivery 处理超过这个时间后被回收 |
| `GITHUB_PROCESSING_RETRY_DELAY` | `30s` | 否 | Delivery 失败后到下次重试的等待时间 |
| `GITHUB_PROCESSING_MAX_ATTEMPTS` | `5` | 否 | Delivery 自动处理的最多次数 |
| `GITHUB_PROCESSING_RECOVERY_INTERVAL` | `60s` | 否 | 回收与重试任务的执行间隔 |

其他关键默认值：

- JPA：`ddl-auto: none`、`open-in-view: false`。
- Kafka Consumer：关闭自动提交，`auto-offset-reset: earliest`，`max-poll-records: 200`，`max.poll.interval.ms: 600000`。
- Kafka Listener：批量模式、手动立即 ACK、`concurrency: 1`。
- Kafka Producer：`acks: all`、启用幂等生产、最多 5 个未确认请求。
- HikariCP：最小空闲连接 2，最大连接数 30。

部署到火山引擎 ECS 的配置在 `application.yaml` 的 `firefly.volcano` 下，不使用环境变量。AK/SK 放在运行目录下的 `firefly-volcano-secret.yaml`（从 [`firefly-volcano-secret.example.yaml`](firefly-volcano-secret.example.yaml) 复制，已被 Git 忽略）。没有这个文件时服务照常启动，只是不能创建和执行包含部署 Job 的 Pipeline。各配置项的含义见[部署设计文档](docs/firefly-volcano-tech-design.md)第 13 节。

### HTTP API

Firefly 没有内置的认证和鉴权。只有 `/api/github/webhooks` 需要对 GitHub 公网开放；其余接口，包括 `/admin/**` 和 GitHub 管理接口，都应由反向代理或部署层的管理员认证保护。

#### Pipeline

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/create/pipeline` | 创建完整 Pipeline 配置，返回配置 UUID |
| `GET` | `/pipeline?uuid={uuid}` | 查询 Pipeline、顺序 Stage 和二维 Job Chain |
| `GET` | `/api/pipelines?page=&size=` | 分页查询全部 Pipeline，新建的在前；每条带触发源、Stage 和 Job 的数量，以及最近一次 Build |
| `GET` | `/api/pipelines/{pipelineId}` | 查询一个 Pipeline 的触发源、数量和完整的 Stage、Job 配置（`stageConfigs` 与 `GET /pipeline` 相同） |
| `GET` | `/api/pipelines/{pipelineId}/deploy-locks` | 查询这个 Pipeline 的部署 Job 被哪些正在运行的 Build 占着：同一个实例上的同一个应用正在部署 |
| `POST` | `/manual_trigger/pipeline` | 创建并触发 Pipeline Build，返回 Build ID |
| `GET` | `/pipeline-builds?pipelineId=&status=&repositoryId=&artifactName=&page=&size=` | 分页查询 Build，新的在前，带各个状态的数量；可按 Pipeline、状态和用过的制品筛选（按制品只看最近 1000 次） |
| `GET` | `/pipeline-builds/{pipelineBuildID}` | 查询一次 Build 的概要、各个 Stage 和 Job 的状态与时间，以及部署记录 |
| `GET` | `/pipeline-builds/stats?days=&utcOffsetMinutes=` | 按天统计最近几天触发的 Build，按当前状态计数；`utcOffsetMinutes` 决定按哪个时区分天 |
| `POST` | `/pipeline-builds/{pipelineBuildID}/retry` | 在原记录上重试失败的 Pipeline Build |
| `GET` | `/pipeline-builds/{pipelineBuildID}/deployments` | 查询一次 Build 中各部署 Job 每次尝试的结果、错误和命令输出 |

`/api/pipelines`、`/api/pipelines/{pipelineId}`、`/api/pipelines/{pipelineId}/deploy-locks`、`/pipeline-builds`、`/pipeline-builds/{pipelineBuildID}` 和 `/pipeline-builds/stats` 这几个查询接口的约定：

- 两个列表（`/api/pipelines` 和 `/pipeline-builds`）分页：`page` 从 1 开始（默认 1），`size` 是 1–100（默认 20），响应里有 `items`、`page`、`size` 和 `total`；页码超出范围时 `items` 是空的。
- 时间是 UTC 的 ISO-8601 字符串，还没有发生时是 `null`。Build 的 `startedAt`、`finishedAt` 描述当前这一轮尝试，重试时重新记；`createdAt` 是触发时间。
- 业务错误返回 `{code, message, timestamp}`：`PIPELINE_NOT_FOUND`（404）、`PIPELINE_BUILD_NOT_FOUND`（404）、`PIPELINE_QUERY_INVALID`（400，按制品筛选时 `repositoryId` 和 `artifactName` 只给了一个）。参数格式和范围不对时是 Spring 默认的 `400`。

创建请求的规则：

- `uuid` 使用 64 个字符，`name` 使用 10–64 个字符。Pipeline 和 Stage 的这两个字段不符合要求时返回 `400`；Job 的 `uuid` 和 `name` 目前不做校验，需要调用方自行保证。
- `stageConfigs` 至少要有一个 Stage，每个 Stage 至少要有一个 Job：`jobConfigs` 和其中的每条 Job Chain 都不能为空，否则返回 `400`。
- `jobConfigs` 是二维数组：外层的每个元素是一条 Job Chain，链内的 Job 按顺序串行执行，不同的链并行。
- `triggerModel` 可选 `MANUAL` 和 `AUTOMATIC`，`triggerMatch` 可选 `ACCURATE` 和 `PREFIX`，`triggerOrigin` 可选 `VOLCANO`、`GITHUB` 和 `ARTIFACT`。
- `branchPattern` 只有 GitHub 自动触发的 Pipeline（`triggerOrigin` 为 `GITHUB` 且 `triggerModel` 为 `AUTOMATIC`）必须填写，其余 Pipeline 可以省略。
- `pluginType` 可选 `TEXT` 和 `VOLCANO_DEPLOY`。`TEXT` 的 `pluginRaw.text` 最长 64 个字符。`VOLCANO_DEPLOY` 把触发时选择的制品部署到一台火山引擎 ECS 实例，只能用在 `triggerOrigin` 为 `ARTIFACT` 的 Pipeline 中；`pluginRaw` 的字段和完整示例见[部署设计文档](docs/firefly-volcano-tech-design.md)的 8.3 和 12.1 节。

以下请求创建一个包含单 Stage、单 Job Chain 和 `TEXT` Plugin 的配置：

```bash
curl -X POST http://localhost:9999/create/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "uuid": "1111111111111111111111111111111111111111111111111111111111111111",
    "name": "demo-pipeline",
    "triggerModel": "MANUAL",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "VOLCANO",
    "originInfo": {
      "ak": "<volcano-access-key>",
      "sk": "<volcano-secret-key>"
    },
    "stageConfigs": [{
      "uuid": "2222222222222222222222222222222222222222222222222222222222222222",
      "name": "demo-stage-one",
      "jobConfigs": [[{
        "uuid": "3333333333333333333333333333333333333333333333333333333333333333",
        "name": "demo-job-one",
        "pluginType": "TEXT",
        "pluginRaw": {"text": "hello-firefly"}
      }]]
    }]
  }'
```

查询配置，并从返回值中取得内部 `id`：

```bash
curl 'http://localhost:9999/pipeline?uuid=1111111111111111111111111111111111111111111111111111111111111111'
```

使用该 `id` 触发 Build；请求中的 `uuid` 是本次触发的 64 字符业务 UUID：

```bash
curl -X POST http://localhost:9999/manual_trigger/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "pipelineId": 1,
    "uuid": "4444444444444444444444444444444444444444444444444444444444444444",
    "triggerModel": "MANUAL",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "VOLCANO"
  }'
```

如果 Build 以 `FAILURE` 结束，可以在原记录上重试，返回 Build ID 和新的 `executionAttempt`：

```bash
curl -X POST http://localhost:9999/pipeline-builds/1/retry
```

#### GitHub OAuth 与 Webhook

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/github/oauth/authorize` | 发起带 state 与 PKCE 的 OAuth 授权 |
| `GET` | `/api/github/oauth/callback` | 换取并加密保存 OAuth App Access Token |
| `GET` / `DELETE` | `/api/github/connections[/{id}]` | 查询或断开唯一 Connection |
| `GET` | `/api/github/connections/{id}/repositories` | 查询 OAuth 用户可见仓库 |
| `PUT` | `/api/github/connections/{id}/repositories/{owner}/{repo}/subscription` | 以 `AUTO` 或 `MANUAL` 模式建立仓库订阅 |
| `POST` / `DELETE` | `/api/github/subscriptions/{id}/ping`、`/api/github/subscriptions/{id}` | 测试或删除 Webhook |
| `POST` | `/api/github/webhooks` | 共享的 GitHub HMAC-SHA256 Webhook 入口 |
| `GET` / `POST` | `/api/github/deliveries/{deliveryId}`、`.../retry` | 查询或重试 Delivery |
| `POST` | `/api/github/pipelines/{pipelineId}/trigger/enable` | 显式重新启用 Pipeline 的 GitHub 触发 |

数据库逻辑关联由应用维护，GitHub 表不使用外键，数据访问不执行 SQL JOIN。

订阅仓库；`events` 可以省略，默认同时监听 `push` 和 `pull_request`：

```bash
curl -X PUT \
  'http://localhost:9999/api/github/connections/{connectionId}/repositories/{owner}/{repo}/subscription' \
  -H 'Content-Type: application/json' \
  -d '{"registrationMode": "AUTO", "events": ["push", "pull_request"]}'
```

订阅变为 `ACTIVE` 后，创建由该仓库 `main` 分支触发的 Pipeline；`originInfo` 中除 `subscriptionId` 外的字段都可以省略，默认值见[匹配规则](#匹配规则)：

```bash
curl -X POST http://localhost:9999/create/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "uuid": "5555555555555555555555555555555555555555555555555555555555555555",
    "name": "github-pipeline",
    "triggerModel": "AUTOMATIC",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "GITHUB",
    "branchPattern": "main",
    "originInfo": {
      "subscriptionId": "{subscriptionId}",
      "events": ["push", "pull_request"],
      "pullRequestActions": ["opened", "reopened", "synchronize", "ready_for_review"],
      "ignoreDeletePush": true
    },
    "stageConfigs": [{
      "uuid": "6666666666666666666666666666666666666666666666666666666666666666",
      "name": "github-stage-one",
      "jobConfigs": [[{
        "uuid": "7777777777777777777777777777777777777777777777777777777777777777",
        "name": "github-job-one",
        "pluginType": "TEXT",
        "pluginRaw": {"text": "hello-github"}
      }]]
    }]
  }'
```

#### Inbox 人工恢复

路径中的 `category` 使用 `PIPELINE`、`STAGE`、`JOB` 或 `PLUGIN`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/admin/kafka-messages/{category}/{messageUUID}` | 查询单条 Inbox 消息 |
| `GET` | `/admin/kafka-messages/{category}?status={status}` | 按状态分页查询 |
| `POST` | `/admin/kafka-messages/{category}/{messageUUID}/retry` | 人工重试 `ARCHIVED` 或 `FAILURE` 消息 |
| `POST` | `/admin/kafka-messages/{category}/{messageUUID}/reset-processing` | 使用当前 `processorID` 将遗留的 `PROCESSING` 重置为 `FAILURE` |

分页查询支持 Spring Data 的 `page`、`size` 和 `sort` 参数。重置接口要求提供当前记录中的 `processorID`，可选参数 `reason` 默认为 `MANUAL_RESET`。

```bash
curl 'http://localhost:9999/admin/kafka-messages/JOB?status=FAILURE&page=0&size=20'

curl -X POST \
  'http://localhost:9999/admin/kafka-messages/JOB/{messageUUID}/retry'
```

#### Outbox 人工恢复

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/admin/outbox-events/{outboxID}` | 查询单条 Outbox 事件 |
| `GET` | `/admin/outbox-events?status={status}` | 按状态分页查询 |
| `POST` | `/admin/outbox-events/{outboxID}/publish` | 人工发布 `PENDING` 或 `FAILED` 事件 |
| `POST` | `/admin/outbox-events/{outboxID}/reset-publishing` | 使用当前 `publisherID` 将遗留的 `PUBLISHING` 重置为 `FAILED` |

重置接口要求提供当前记录中的 `publisherID`，可选参数 `reason` 默认为 `MANUAL_RESET`。

```bash
curl 'http://localhost:9999/admin/outbox-events?status=FAILED&page=0&size=20'

curl -X POST 'http://localhost:9999/admin/outbox-events/{outboxID}/publish'
```

### 测试

```bash
mvn clean verify
```

测试套件包含普通单元测试、基于 Testcontainers 的 MySQL 集成测试、在 Debian 容器里执行部署脚本的测试，以及验证核心构建 Listener 接线的 Embedded Kafka 测试。运行完整测试需要本机 Docker 可用；第一次运行会下载部署脚本测试使用的 `buildpack-deps:bookworm` 镜像（约 340 MB）。

### 设计文档

| 文档 | 内容 |
| --- | --- |
| [GitHub OAuth2 Tech Design](docs/GitHub%20OAuth2%20Tech%20Design.md) | GitHub OAuth、Webhook 和 Delivery 处理的技术设计 |
| [GitHub Repository Selection Tech Design](docs/GitHub%20Repository%20Selection%20Tech%20Design.md) | Pipeline 选择并绑定 GitHub 仓库的技术设计 |
| [Firefly Volcano 模块最小技术设计](docs/firefly-volcano-tech-design.md) | `VOLCANO_DEPLOY` Plugin 的技术设计：通过云助手把制品库中的制品部署到火山引擎 ECS 实例，以及失败后的恢复和重试。尚未在真实的 ECS 实例上联调 |

设计文档描述的是目标设计，个别细节与当前实现不同，以代码和本文档为准。

---

## English

### Overview

Firefly separates pipeline definitions from execution records: Pipelines, Stages, Jobs, and Plugins each have their own configuration and Build data. Four build-event types advance runtime state, and a dedicated GitHub Webhook topic receives repository events. Inbound messages and outbound events are stored in MySQL so failures remain observable and recoverable.

Key capabilities:

- Create and query Pipeline definitions containing Stages, Job Chains, Jobs, and Plugins.
- Trigger a Pipeline manually and create its complete Pipeline/Stage/Job/Plugin Build graph.
- Advance Stages serially by `stage_order` within one Pipeline Build.
- Run Jobs serially inside a chain while allowing independent Job Chains to progress in parallel.
- Converge parallel chains with database locks and conditional state transitions so a Stage terminal event is emitted once.
- Process archived Kafka business messages concurrently with at most 24 virtual threads.
- Prevent duplicate business execution with stable business-message UUIDs, Inbox uniqueness, and atomic claiming.
- Commit business state and downstream Kafka events together through an Outbox.
- Retry a failed Pipeline on the original Build records while skipping successful Stages and Jobs.
- Connect a single user through a GitHub OAuth App, register one webhook per repository automatically or manually, and fan one event out to several Pipelines by event type, PR action, and branch rule.
- Recover Inbox and Outbox failures through administration APIs, without scanning or polling those records.

### Repository layout

```text
firefly/
├── pom.xml                         # Maven parent and Reactor entry point
├── .env.example                    # Template for local environment variables
├── config/                         # IntelliJ code style
├── docs/                           # Technical design documents
├── firefly-app/
│   ├── pom.xml                     # Executable Spring Boot application
│   └── src/
│       ├── main/java/firefly/      # Controllers, services, repositories, entities, and DTOs
│       ├── main/resources/
│       │   ├── application.yaml    # Application configuration
│       │   ├── v1.sql              # Complete schema for a new environment
│       │   └── v2_*.sql … v6_*.sql # Upgrade scripts for existing environments
│       └── test/                   # Unit and integration tests
├── firefly-console/                # Web console (Vite + Vue 3 + TypeScript), outside the Maven Reactor
└── firefly-github/
    ├── pom.xml                     # GitHub protocol module
    └── src/                        # OAuth, REST client, webhook signature check, and event parsing
```

The root `firefly-parent` project centralizes Java and Maven plugin configuration and defines Reactor build order. The `firefly-app` module keeps the Maven `artifactId` `firefly` and depends on `firefly-github`.

### Execution model

```text
Pipeline Build
└── Stage 1 Build                         serial by stage_order
    ├── Job Chain A                      serial inside the chain
    │   ├── Job A1 → Plugin A1
    │   └── Job A2 → Plugin A2
    └── Job Chain B                      may progress beside Chain A
        └── Job B1 → Plugin B1
└── Stage 2 Build                         starts after Stage 1 succeeds
```

- Build states are `PENDING`, `RUNNING`, `SUCCESS`, and `FAILURE`.
- Pipeline, Stage, Job, and Plugin Builds all store `execution_attempt`.
- A Job Chain starts only its currently runnable Job; the next Job starts after its predecessor succeeds.
- A Stage succeeds only after every Job Chain tail has reached `SUCCESS`.
- A Plugin failure fails its Job. After that the Stage starts no further Jobs; Jobs that have not started in the other Job Chains stay `PENDING`.
- The Stage becomes `FAILURE` only after every Job that is already running has finished, and then fails the Pipeline. So once a Stage or Pipeline is `FAILURE`, none of its Jobs is still executing.
- If a Job is stuck in `RUNNING` because the process was interrupted, its Stage does not finish until the Job message is [recovered manually](#manual-inbox-recovery).
- The built-in `TEXT` Plugin is a minimal mock used to exercise the complete execution path.

### Kafka, virtual threads, and reliable messaging

```mermaid
flowchart LR
    K1["Kafka batch poll"] --> I1["Archive by Inbox type"]
    I1 --> A["ACK after Inbox commit"]
    A --> S["24 shared permits"]
    S --> V["One virtual-thread task per new message"]
    V --> C["Atomically claim Inbox row"]
    C --> T["Business state + Inbox SUCCESS + Outbox in one transaction"]
    T --> P["One post-commit publish attempt"]
    P --> K2["Downstream Kafka topic"]
```

#### Consumer settings

| Item | Current value |
| --- | --- |
| Build topics | `pipeline_message`, `stage_message`, `job_message`, `plugin_message` |
| GitHub topic | `github_webhook_message` |
| Consumer group | `firefly` |
| Listener mode | Batch |
| Maximum records per poll | `200` |
| ACK mode | `manual_immediate` |
| Listener concurrency | `1` per listener |
| Business-processing limit | `24` shared permits per application instance |
| Execution threads | Java 25 virtual threads, one task per new message |

The four build listeners share one `Semaphore(24)`. A single application instance therefore executes no more than 24 Kafka business messages at once, rather than 24 for each topic. A batch is committed to its Inbox and acknowledged before virtual-thread tasks are submitted. Business failures are recovered from MySQL instead of relying on Kafka redelivery.

`github_webhook_message` has its own listener, which handles records one by one. It does not use the 24 permits or the Inbox tables: idempotency and retries for it live in the `github_webhook_delivery` table, see [GitHub triggers](#github-triggers).

#### Inbox

| Category | Listener | Inbox table |
| --- | --- | --- |
| `PIPELINE` | `onPipelineMessage` | `pipeline_message` |
| `STAGE` | `onStageMessage` | `stage_message` |
| `JOB` | `onJobMessage` | `job_message` |
| `PLUGIN` | `onPluginMessage` | `plugin_message` |

```text
ARCHIVED ──atomic claim──> PROCESSING ──business commit──> SUCCESS
                               └──business rollback──> FAILURE
PROCESSING ──operator reset after verification──> FAILURE ──manual retry──> PROCESSING
```

- Every Inbox table uniquely constrains `message_uuid` and `(topic, kafka_partition, kafka_offset)`.
- A business UUID is derived deterministically from message type, Build ID, `executionAttempt`, and state. Resending the same logical event preserves its UUID.
- Only a processor that atomically changes `ARCHIVED` or `FAILURE` to `PROCESSING` may run the business operation.
- Business state, downstream Outbox rows, and `PROCESSING → SUCCESS` commit in one transaction.
- One failed message does not stop other virtual-thread tasks from the same batch; diagnostic text is stored in `last_error`.
- `SUCCESS` is terminal. There is no Inbox scheduler, scanner, or automatic retry.
- A message that cannot be archived (not valid JSON, not a JSON object, or without a valid `messageUUID`) never enters the Inbox and does not fail the rest of its batch. It is skipped on its own, and its Kafka position, key, payload, and reason are written to the `invalid_kafka_message` table in the same transaction as the batch's Inbox rows. The table has no admin endpoint yet; query the database directly.

#### Outbox

```text
PENDING ──atomic claim──> PUBLISHING ──Kafka acknowledgment──> SENT
                                └──send exception──> FAILED
PUBLISHING ──operator reset after verification──> FAILED ──manual publish──> PUBLISHING
```

- A downstream event and its business-state update commit in one MySQL transaction.
- Exactly one normal publish attempt runs after commit; there is no Outbox poller. It runs on its own virtual thread, so no database connection is held while waiting for the Kafka acknowledgment.
- `message_uuid` is the business idempotency key, while `id` is the auto-increment database key.
- `publisher_id` ownership and conditional updates prevent concurrent publication of one event.
- `SENT` is terminal. Operators explicitly handle `PENDING`, `PUBLISHING`, and `FAILED` records.

> If Kafka accepted an event but the application stopped before recording `SENT`, the row can remain `PUBLISHING`. Verify Kafka before resetting it. Republishing may produce a duplicate event, which the downstream Inbox suppresses with the stable UUID.

### Failed Pipeline retry

`POST /pipeline-builds/{pipelineBuildID}/retry` accepts only a Pipeline Build in `FAILURE` and returns `409` for any other state:

1. Conditionally transition the Pipeline from `FAILURE` to `RUNNING` and increment `execution_attempt`.
2. Reuse the original Pipeline, Stage, Job, and Plugin Build rows; no new Pipeline Build is created. `VOLCANO_DEPLOY` is the exception: every attempt of a deploy Job adds its own deployment row and the earlier rows are kept.
3. Preserve successful Stages and Jobs without changing their `execution_attempt`.
4. Reset failed or unfinished nodes to `PENDING` with the new attempt number.
5. Insert the first runnable Stage event into the Outbox in the same transaction and resume after commit.

No Job is running by the time a Pipeline becomes `FAILURE`, so a retry never starts a Job that is still executing. After a Job fails, the Pipeline stays `RUNNING` while other Jobs of the same Stage are running; a retry in that window returns `409`, so retry once they have finished.

Late messages from an older attempt cannot change the new attempt because their `executionAttempt` no longer matches.

### GitHub triggers

Firefly connects to GitHub through one GitHub OAuth App. A repository has exactly one Subscription/Webhook; several Pipelines share it through their own `github_trigger_config` and filter events with their own `branchPattern` and `triggerMatch`. The endpoints are listed under [GitHub OAuth and Webhooks](#github-oauth-and-webhooks).

#### Setup

1. Fill in the `GITHUB_*` variables described in [Configuration](#configuration), and set the OAuth App's callback URL to `GITHUB_REDIRECT_URI`.
2. Open `GET /api/github/oauth/authorize` in a browser and authorize. The callback returns the Connection and its `connectionId`; the OAuth token is stored encrypted.
3. Call `GET /api/github/connections/{id}/repositories` to see the repositories that can be subscribed.
4. Call `PUT /api/github/connections/{id}/repositories/{owner}/{repo}/subscription` to subscribe a repository. A new subscription is `PROVISIONING` and becomes `ACTIVE` once GitHub's ping event has been received and verified.
5. Create a Pipeline with `triggerOrigin` `GITHUB` and `triggerModel` `AUTOMATIC`, and put the subscription ID in `originInfo.subscriptionId`. The subscription must be `ACTIVE`.
6. From then on, `push` and `pull_request` events of that repository trigger every matching Pipeline.

`AUTO` mode uses the OAuth token to create, update, ping, and delete the GitHub repository webhook. `MANUAL` mode returns the secret once, when the subscription is first created, and an administrator registers the webhook in the GitHub settings.

When you add the webhook for a `MANUAL` subscription on GitHub, use the payload URL and secret the subscription returned, and set Content type to `application/json`. GitHub's default form encoding gets `415`, and Firefly does not record that ping.

If the ping does not pass, the subscription stays `PROVISIONING` and the ping shows `403` or `415` in the webhook's deliveries on GitHub. Once the cause is fixed, have GitHub send the ping again. An `AUTO` subscription can call `POST /api/github/subscriptions/{id}/ping`. For a `MANUAL` subscription, click Redeliver on that ping under the webhook's Recent Deliveries on GitHub, and Firefly checks it again. GitHub can only redeliver deliveries from the last 3 days; for an older one, delete the webhook on GitHub and add it again with the same payload URL and secret, or call GitHub's `POST /repos/{owner}/{repo}/hooks/{hook_id}/pings`.

#### Matching rules

| Item | Rule |
| --- | --- |
| Events | `originInfo.events`, any of `push` and `pull_request`; both by default |
| PR actions | `originInfo.pullRequestActions`; `opened`, `reopened`, `synchronize`, and `ready_for_review` by default |
| Branch to match | The pushed branch name for `push` (without `refs/heads/`), the target branch for `pull_request`; tag pushes trigger nothing |
| `triggerMatch` | `ACCURATE` requires the branch to equal `branchPattern`; `PREFIX` requires it to start with `branchPattern` |
| Branch-deletion pushes | Ignored, because `originInfo.ignoreDeletePush` defaults to `true` |

#### Delivery processing and retries

- The webhook endpoint verifies `X-Hub-Signature-256` with the repository's own secret and returns `413` for a body larger than 2 MiB. A Delivery ID is stored once; a redelivery does not trigger the Pipelines again.
- A stored Delivery is published to `github_webhook_message` through the Outbox and processed asynchronously.

```text
RECEIVED ──claim──> PROCESSING ──every Pipeline triggered──> SUCCESS
                         ├──no Pipeline matched──> IGNORED
                         └──a Pipeline failed──> RETRYABLE ──attempts exhausted──> DEAD
```

- A scheduled task runs every 60 seconds by default: it reclaims Deliveries that have been processing for more than 5 minutes and retries `RETRYABLE` Deliveries that are due. A failed Delivery waits 30 seconds before its next attempt and is processed at most 5 times before it becomes `DEAD`. All of these values can be changed in [Configuration](#configuration).
- `POST /api/github/deliveries/{deliveryId}/retry` retries a `RETRYABLE` or `DEAD` Delivery by hand.
- A Delivery that matches several Pipelines triggers them one by one, each in its own transaction: a Pipeline that fails does not stop the others and is recorded in `github_delivery_pipeline` as `RETRYABLE` (`DEAD` once automatic retries are exhausted) with an error summary. The Delivery is then marked `RETRYABLE` and retried; a retry only runs the Pipelines that have not succeeded yet, so no Pipeline gets a second Build.
- The per-Pipeline status is currently visible only in the `github_delivery_pipeline` table; the Delivery endpoint returns the aggregated status and error.

#### Deleting and resubscribing

Deleting a subscription or disconnecting the Connection disables the affected Pipeline triggers. The same repository can be subscribed again with the same `PUT` endpoint: a `DELETED` or `ORPHANED` subscription is recreated on its existing row with a new secret, optionally in the other registration mode, and `MANUAL` mode returns the secret once more. Resubscribing returns `409` while a deletion is still `DELETING`; retry the deletion first, and a Hook that no longer exists in GitHub counts as deleted. Triggers are never restored automatically; once the subscription is `ACTIVE` again, enable each Pipeline with `POST /api/github/pipelines/{pipelineId}/trigger/enable`.

Firefly never deletes a webhook that an administrator registered in `MANUAL` mode: deleting a `MANUAL` subscription that already has a Hook bound disables its triggers, marks it `ORPHANED`, and returns `409` to tell the administrator to delete the Hook in GitHub.

### Technology

| Component | Version or purpose |
| --- | --- |
| Java | 25, including virtual threads |
| Maven | 3.9+, multi-module Reactor build |
| Spring Boot | 3.5.4 |
| Spring Data JPA | MySQL persistence |
| Spring Kafka | Batch consumption and production |
| MySQL | 8.4 in the local example |
| Kafka | 3.9.1 single-node KRaft in the local example |
| HikariCP | Connection pool, maximum size 30 |
| Testcontainers | MySQL integration tests |
| Embedded Kafka | Production listener-wiring tests |

### Quick start

#### 1. Requirements

- JDK 25
- Maven 3.9 or newer
- Docker

```bash
java -version
mvn -version
docker version
```

#### 2. Create local configuration

```bash
cp .env.example .env
```

Fill in the local MySQL user and passwords in `.env`. Git ignores `.env` and other `.env.*` files; only the credential-free `.env.example` is tracked. Inject production credentials through the deployment platform's secret mechanism.

#### 3. Start MySQL

```bash
docker volume create firefly-mysql-data

docker run -d \
  --name firefly-mysql \
  --restart unless-stopped \
  --env-file .env \
  -p 127.0.0.1:3306:3306 \
  -v firefly-mysql-data:/var/lib/mysql \
  -v "$PWD/firefly-app/src/main/resources/v1.sql:/docker-entrypoint-initdb.d/001-schema.sql:ro" \
  mysql:8.4
```

```bash
docker exec firefly-mysql sh -c \
  'mysqladmin ping -u"$MYSQL_USER" --password="$MYSQL_PASSWORD"'
```

The database scripts are in `firefly-app/src/main/resources/`:

| Script | Purpose |
| --- | --- |
| `v1.sql` | Complete schema for a new environment; the MySQL image runs it only when initializing an empty volume |
| `v2_github_oauth.sql` | Upgrades an environment from before the GitHub integration: adds the `branch_pattern` column and adds or extends the GitHub tables |
| `v3_invalid_kafka_message.sql` | Upgrades an existing environment: adds the `invalid_kafka_message` table |
| `v4_artifact_trigger.sql` | Upgrades an existing environment: adds the `artifact_trigger_config` and `artifact_trigger` tables of the artifact repository trigger |
| `v5_volcano_deploy.sql` | Upgrades an existing environment: adds the `volcano_deploy_config` and `volcano_deploy_build` tables for deployments to Volcano Engine ECS |
| `v6_build_times.sql` | Upgrades an existing environment: adds the time columns of `pipeline_build`, `stage_build` and `job_build` and the indexes of the list queries |

A new environment needs only `v1.sql`. For an existing environment, run the upgrade scripts that have not been applied yet by hand, in version order and once each; they are forward-only.

#### 4. Start Kafka

```bash
docker run -d \
  --name firefly-kafka \
  --restart unless-stopped \
  -p 127.0.0.1:9092:9092 \
  -e KAFKA_NODE_ID=1 \
  -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 \
  -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://localhost:9092 \
  -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
  -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 \
  -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
  -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 \
  -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 \
  -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 \
  -e KAFKA_NUM_PARTITIONS=3 \
  apache/kafka:3.9.1
```

Create the five application topics:

```bash
for topic in pipeline_message stage_message job_message plugin_message github_webhook_message; do
  docker exec firefly-kafka /opt/kafka/bin/kafka-topics.sh \
    --bootstrap-server localhost:9092 \
    --create \
    --if-not-exists \
    --topic "$topic" \
    --partitions 3 \
    --replication-factor 1
done
```

> This Kafka container has no data volume, so offsets restart from 0 when it is removed and created again. The Inbox deduplicates by `(topic, kafka_partition, kafka_offset)`: if MySQL still holds the old rows, a new message that lands on an old position is ignored as a duplicate. When you recreate the local Kafka container, recreate the `firefly-mysql-data` volume as well.

#### 5. Build and run

Run the complete Reactor build from the repository root:

```bash
mvn clean verify
```

Run the Spring Boot application during development:

```bash
mvn install -DskipTests
mvn -pl firefly-app spring-boot:run
```

Or run the executable JAR:

```bash
mvn clean package -DskipTests
java -jar firefly-app/target/firefly-0.0.1-SNAPSHOT.jar
```

The default base URL is `http://localhost:9999`. The Spring Boot Maven plugin keeps the working directory at the repository root so the application can load the root `.env` file. Once the service is up, create and trigger a first Pipeline with the examples under [HTTP API](#http-api-1).

### Configuration

The application reads `.env` from its working directory at startup; environment variables with the same names work as well.

| Environment variable | Default | Required | Purpose |
| --- | --- | --- | --- |
| `MYSQL_USER` | none | yes | Application database user |
| `MYSQL_PASSWORD` | none | yes | Application database password |
| `MYSQL_ROOT_PASSWORD` | none | for local MySQL startup | MySQL root password |
| `MYSQL_DATABASE` | `firefly` in the example file | for local MySQL startup | Database name |
| `MYSQL_URL` | `jdbc:mysql://localhost:3306/firefly` | no | JDBC URL |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | no | Kafka broker address |
| `SERVER_PORT` | `9999` | no | HTTP port |
| `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` | none | for GitHub | OAuth App credentials |
| `GITHUB_REDIRECT_URI` | none | for GitHub | OAuth callback URL; its path is `/api/github/oauth/callback` |
| `GITHUB_WEBHOOK_CALLBACK_URL` | none | for GitHub | Shared HTTPS webhook URL for every repository; its path is `/api/github/webhooks` |
| `GITHUB_ENCRYPTION_KEY` | none | for GitHub | Base64-encoded 32-byte Token/Secret encryption key; generate one with `openssl rand -base64 32` |
| `GITHUB_ENCRYPTION_KEY_VERSION` | `v1` | no | Version label of the encryption key |
| `GITHUB_SCOPES` | `admin:repo_hook` | no | OAuth scopes |
| `GITHUB_OAUTH_STATE_TTL` | `10m` | no | Lifetime of an OAuth state |
| `GITHUB_OAUTH_BASE_URL` | `https://github.com` | no | OAuth authorization address |
| `GITHUB_API_BASE_URL` | `https://api.github.com` | no | GitHub REST API address |
| `GITHUB_API_VERSION` | `2026-03-10` | no | GitHub REST API version |
| `GITHUB_USER_AGENT` | `firefly` | no | User-Agent sent to GitHub |
| `GITHUB_PROCESSING_LEASE_TIMEOUT` | `5m` | no | A Delivery that has been processing for longer is reclaimed |
| `GITHUB_PROCESSING_RETRY_DELAY` | `30s` | no | Wait between a failed Delivery attempt and the next one |
| `GITHUB_PROCESSING_MAX_ATTEMPTS` | `5` | no | Maximum number of automatic attempts for a Delivery |
| `GITHUB_PROCESSING_RECOVERY_INTERVAL` | `60s` | no | Interval of the reclaim-and-retry task |

Other important defaults:

- JPA: `ddl-auto: none`, `open-in-view: false`.
- Kafka Consumer: auto-commit disabled, `auto-offset-reset: earliest`, `max-poll-records: 200`, `max.poll.interval.ms: 600000`.
- Kafka Listener: batch mode, immediate manual ACK, `concurrency: 1`.
- Kafka Producer: `acks: all`, idempotence enabled, at most 5 in-flight requests.
- HikariCP: minimum idle 2, maximum pool size 30.

Deployments to Volcano Engine ECS are configured under `firefly.volcano` in `application.yaml`, not through environment variables. The AK/SK belong in `firefly-volcano-secret.yaml` in the working directory (copy [`firefly-volcano-secret.example.yaml`](firefly-volcano-secret.example.yaml); Git ignores the copy). Without that file the service starts as usual, but Pipelines with a deploy Job can be neither created nor executed. Section 13 of the [deployment design](docs/firefly-volcano-tech-design.md) explains every setting.

### HTTP API

Firefly has no built-in authentication or authorization. Only `/api/github/webhooks` is meant to be reachable by GitHub from the public internet; protect every other endpoint, including `/admin/**` and the GitHub management APIs, with administrator access control at the reverse proxy or deployment layer.

#### Pipeline

| Method | Path | Description |
| --- | --- | --- |
| `POST` | `/create/pipeline` | Create a complete Pipeline definition and return its UUID |
| `GET` | `/pipeline?uuid={uuid}` | Read a Pipeline with ordered Stages and two-dimensional Job Chains |
| `GET` | `/api/pipelines?page=&size=` | List all Pipelines a page at a time, newest first, each with its trigger origin, Stage and Job counts, and latest Build |
| `GET` | `/api/pipelines/{pipelineId}` | Read one Pipeline with its trigger origin, counts, and complete Stage and Job configuration (`stageConfigs` as in `GET /pipeline`) |
| `GET` | `/api/pipelines/{pipelineId}/deploy-locks` | Read which running Builds hold the deploy Jobs of this Pipeline: they are deploying the same app on the same instance |
| `POST` | `/manual_trigger/pipeline` | Create and trigger a Pipeline Build; returns its Build ID |
| `GET` | `/pipeline-builds?pipelineId=&status=&repositoryId=&artifactName=&page=&size=` | List Builds a page at a time, newest first, with the count of each status; filter by Pipeline, status, and the artifact used (only the newest 1000 Builds of an artifact) |
| `GET` | `/pipeline-builds/{pipelineBuildID}` | Read one Build: its summary, the status and times of every Stage and Job, and its deploy records |
| `GET` | `/pipeline-builds/stats?days=&utcOffsetMinutes=` | Count the Builds triggered on each of the last days by current status; `utcOffsetMinutes` sets the time zone of the days |
| `POST` | `/pipeline-builds/{pipelineBuildID}/retry` | Retry a failed Pipeline on its existing Build rows |
| `GET` | `/pipeline-builds/{pipelineBuildID}/deployments` | Read the result, error, and command output of every attempt of the deploy Jobs in a Build |

Rules of the read endpoints `/api/pipelines`, `/api/pipelines/{pipelineId}`, `/api/pipelines/{pipelineId}/deploy-locks`, `/pipeline-builds`, `/pipeline-builds/{pipelineBuildID}`, and `/pipeline-builds/stats`:

- The two lists (`/api/pipelines` and `/pipeline-builds`) are paged: `page` starts at 1 (default 1) and `size` is 1–100 (default 20); responses carry `items`, `page`, `size`, and `total`. A page past the end has empty `items`.
- Times are ISO-8601 strings in UTC, and `null` when the moment has not happened yet. `startedAt` and `finishedAt` of a Build describe its current attempt and start over on a retry; `createdAt` is the trigger time.
- Business errors return `{code, message, timestamp}`: `PIPELINE_NOT_FOUND` (404), `PIPELINE_BUILD_NOT_FOUND` (404), and `PIPELINE_QUERY_INVALID` (400, when only one of `repositoryId` and `artifactName` is given). Malformed or out-of-range parameters get Spring's default `400`.

Rules for the create request:

- A `uuid` has exactly 64 characters and a `name` has 10–64 characters. A Pipeline or Stage that breaks these rules is rejected with `400`; the `uuid` and `name` of a Job are not validated yet, so the caller has to get them right.
- `stageConfigs` must contain at least one Stage, and every Stage at least one Job: neither `jobConfigs` nor any Job Chain in it may be empty, otherwise the request returns `400`.
- `jobConfigs` is a two-dimensional array: each outer element is a Job Chain, the Jobs of a chain run serially in order, and different chains run in parallel.
- `triggerModel` is `MANUAL` or `AUTOMATIC`, `triggerMatch` is `ACCURATE` or `PREFIX`, and `triggerOrigin` is `VOLCANO`, `GITHUB`, or `ARTIFACT`.
- `branchPattern` is required only for automatically triggered GitHub Pipelines (`triggerOrigin` `GITHUB` with `triggerModel` `AUTOMATIC`); other Pipelines may omit it.
- `pluginType` is `TEXT` or `VOLCANO_DEPLOY`. The `pluginRaw.text` of a `TEXT` Plugin has at most 64 characters. `VOLCANO_DEPLOY` deploys the artifact chosen at trigger time to one Volcano Engine ECS instance and is allowed only in a Pipeline whose `triggerOrigin` is `ARTIFACT`; sections 8.3 and 12.1 of the [deployment design](docs/firefly-volcano-tech-design.md) describe its `pluginRaw` and give a complete example.

The following request creates a definition with one Stage, one Job Chain, and a `TEXT` Plugin:

```bash
curl -X POST http://localhost:9999/create/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "uuid": "1111111111111111111111111111111111111111111111111111111111111111",
    "name": "demo-pipeline",
    "triggerModel": "MANUAL",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "VOLCANO",
    "originInfo": {
      "ak": "<volcano-access-key>",
      "sk": "<volcano-secret-key>"
    },
    "stageConfigs": [{
      "uuid": "2222222222222222222222222222222222222222222222222222222222222222",
      "name": "demo-stage-one",
      "jobConfigs": [[{
        "uuid": "3333333333333333333333333333333333333333333333333333333333333333",
        "name": "demo-job-one",
        "pluginType": "TEXT",
        "pluginRaw": {"text": "hello-firefly"}
      }]]
    }]
  }'
```

Read the definition and take the internal `id` from the response:

```bash
curl 'http://localhost:9999/pipeline?uuid=1111111111111111111111111111111111111111111111111111111111111111'
```

Trigger a Build with that `id`; the `uuid` in the request is the 64-character business UUID of this trigger:

```bash
curl -X POST http://localhost:9999/manual_trigger/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "pipelineId": 1,
    "uuid": "4444444444444444444444444444444444444444444444444444444444444444",
    "triggerModel": "MANUAL",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "VOLCANO"
  }'
```

If the Build ends in `FAILURE`, retry it on its existing rows; the response contains the Build ID and the new `executionAttempt`:

```bash
curl -X POST http://localhost:9999/pipeline-builds/1/retry
```

#### GitHub OAuth and Webhooks

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/api/github/oauth/authorize` | Start OAuth authorization with state and PKCE |
| `GET` | `/api/github/oauth/callback` | Exchange the code and store the encrypted OAuth App access token |
| `GET` / `DELETE` | `/api/github/connections[/{id}]` | Read or disconnect the single Connection |
| `GET` | `/api/github/connections/{id}/repositories` | List the repositories visible to the OAuth user |
| `PUT` | `/api/github/connections/{id}/repositories/{owner}/{repo}/subscription` | Subscribe a repository in `AUTO` or `MANUAL` mode |
| `POST` / `DELETE` | `/api/github/subscriptions/{id}/ping`, `/api/github/subscriptions/{id}` | Test or delete the webhook |
| `POST` | `/api/github/webhooks` | Shared GitHub HMAC-SHA256 webhook endpoint |
| `GET` / `POST` | `/api/github/deliveries/{deliveryId}`, `.../retry` | Read or retry a Delivery |
| `POST` | `/api/github/pipelines/{pipelineId}/trigger/enable` | Explicitly re-enable the GitHub trigger of a Pipeline |

GitHub persistence uses application-managed logical references, without foreign keys or SQL JOINs.

Subscribe a repository; `events` may be omitted and defaults to both `push` and `pull_request`:

```bash
curl -X PUT \
  'http://localhost:9999/api/github/connections/{connectionId}/repositories/{owner}/{repo}/subscription' \
  -H 'Content-Type: application/json' \
  -d '{"registrationMode": "AUTO", "events": ["push", "pull_request"]}'
```

Once the subscription is `ACTIVE`, create a Pipeline triggered by the `main` branch of that repository. Every `originInfo` field except `subscriptionId` may be omitted; the defaults are listed under [Matching rules](#matching-rules):

```bash
curl -X POST http://localhost:9999/create/pipeline \
  -H 'Content-Type: application/json' \
  -d '{
    "uuid": "5555555555555555555555555555555555555555555555555555555555555555",
    "name": "github-pipeline",
    "triggerModel": "AUTOMATIC",
    "triggerMatch": "ACCURATE",
    "triggerOrigin": "GITHUB",
    "branchPattern": "main",
    "originInfo": {
      "subscriptionId": "{subscriptionId}",
      "events": ["push", "pull_request"],
      "pullRequestActions": ["opened", "reopened", "synchronize", "ready_for_review"],
      "ignoreDeletePush": true
    },
    "stageConfigs": [{
      "uuid": "6666666666666666666666666666666666666666666666666666666666666666",
      "name": "github-stage-one",
      "jobConfigs": [[{
        "uuid": "7777777777777777777777777777777777777777777777777777777777777777",
        "name": "github-job-one",
        "pluginType": "TEXT",
        "pluginRaw": {"text": "hello-github"}
      }]]
    }]
  }'
```

#### Manual Inbox recovery

Use `PIPELINE`, `STAGE`, `JOB`, or `PLUGIN` for the `category` path variable.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/admin/kafka-messages/{category}/{messageUUID}` | Read one Inbox message |
| `GET` | `/admin/kafka-messages/{category}?status={status}` | Page through messages by status |
| `POST` | `/admin/kafka-messages/{category}/{messageUUID}/retry` | Retry an `ARCHIVED` or `FAILURE` message |
| `POST` | `/admin/kafka-messages/{category}/{messageUUID}/reset-processing` | Reset abandoned `PROCESSING` to `FAILURE` with its current `processorID` |

Pagination accepts Spring Data `page`, `size`, and `sort` parameters. The reset endpoint requires the current `processorID`; optional `reason` defaults to `MANUAL_RESET`.

```bash
curl 'http://localhost:9999/admin/kafka-messages/JOB?status=FAILURE&page=0&size=20'

curl -X POST \
  'http://localhost:9999/admin/kafka-messages/JOB/{messageUUID}/retry'
```

#### Manual Outbox recovery

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/admin/outbox-events/{outboxID}` | Read one Outbox event |
| `GET` | `/admin/outbox-events?status={status}` | Page through events by status |
| `POST` | `/admin/outbox-events/{outboxID}/publish` | Publish a `PENDING` or `FAILED` event once |
| `POST` | `/admin/outbox-events/{outboxID}/reset-publishing` | Reset abandoned `PUBLISHING` to `FAILED` with its current `publisherID` |

The reset endpoint requires the current `publisherID`; optional `reason` defaults to `MANUAL_RESET`.

```bash
curl 'http://localhost:9999/admin/outbox-events?status=FAILED&page=0&size=20'

curl -X POST 'http://localhost:9999/admin/outbox-events/{outboxID}/publish'
```

### Tests

```bash
mvn clean verify
```

The suite contains regular unit tests, MySQL integration tests backed by Testcontainers, tests that run the deploy script in a Debian container, and Embedded Kafka tests for the core build listeners. Docker must be available for the complete suite; the first run downloads the `buildpack-deps:bookworm` image (about 340 MB) used by the deploy script tests.

### Design documents

| Document | Content |
| --- | --- |
| [GitHub OAuth2 Tech Design](docs/GitHub%20OAuth2%20Tech%20Design.md) | Technical design of GitHub OAuth, webhooks, and Delivery processing |
| [GitHub Repository Selection Tech Design](docs/GitHub%20Repository%20Selection%20Tech%20Design.md) | Technical design of selecting and binding a GitHub repository for a Pipeline |
| [Firefly Volcano minimal tech design](docs/firefly-volcano-tech-design.md) | Technical design of the `VOLCANO_DEPLOY` Plugin: deploying an artifact from the artifact repository to a Volcano Engine ECS instance through Cloud Assistant, with recovery and retry after failures; not tried on a real ECS instance yet |

The design documents are written in Chinese and describe the target design; a few details differ from the current implementation, so the code and this README take precedence.
