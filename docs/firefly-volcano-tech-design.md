# Firefly Volcano 模块最小技术设计

> 状态：代码已实现，联调（16.4）还没有做。第 20 节列出尚未确认的选择、已知限制和没有核实的
> 事项
> 版本：v3.2
> 日期：2026-12-17
> 目标代码库：Firefly（Java 25、Spring Boot 3.5、Maven 多模块）
> 相关文档：[Firefly 制品库最小技术设计](firefly-artifact-repository-tech-design.md)（下称"制品库文档"）
>
> 本文整体取代 v2.0-minimal（2026-09-16）。旧方案里的 Volcano Connection、Pipeline Binding、
> 凭据加密、TOS 前缀扫描、`jobInputs`、`volcano_artifact_selection` 和独立的部署执行器全部
> 作废，不再作为实现依据。

## 1. 背景与范围

目标是跑通这样一条流水线：创建时选择一个制品库作为触发源，执行时在这个制品库下选择一个
制品，再把它部署到火山引擎的一台虚拟机（ECS 实例）上。

前半段已经实现：制品库服务（`firefly-artifact`）、`ARTIFACT` 触发源，以及流水线服务里的
`ArtifactDeliveryService`。后者能按构建给出所选制品的快照和一个短期有效的下载地址，本文的
部署插件是它唯一的调用方。

本文只覆盖剩下的一段：一种新的 Plugin，把本次构建所选的制品部署到一台 ECS 实例上。制品
怎样上传、怎样选择、下载地址怎样生成，以制品库文档为准。

### 1.1 本次必须实现

- 新的 Plugin 类型 `VOLCANO_DEPLOY`。创建流水线时，在 Job 配置里写明目标实例、应用名和
  部署脚本。
- 执行到这个 Job 时，取本次构建所选制品的快照和下载地址，通过云助手在目标实例上执行一条
  命令：下载、校验、放进发布目录、切换 `current`、执行部署脚本。
- 等待命令结束，把结果（成功或失败、失败原因、退出码、输出）记成部署记录，Job 随之成功
  或失败。
- 同一次部署，命令最多发送一次。消息被重新处理、服务重启后恢复，都不会让同一个制品被
  部署两遍。
- 失败的构建可以重试：没有成功的部署 Job 用同一个制品重新部署一次，已经成功的部署不重复
  执行（见 2.6）。
- 创建流水线时校验：部署 Job 的配置合法，触发源是 `ARTIFACT`，目标实例存在、是 Linux、
  云助手在线。
- 查询一次构建的部署结果。
- ECS 凭据的配置方式。

### 1.2 明确不做

- 一个 Job 部署多台实例，以及分批、灰度。
- 实例列表、按名称或标签选择实例。目标实例以实例 ID 填写。
- Windows 实例；容器和 Kubernetes；SSH。
- 自动重试。部署失败之后不会自己再来一次，由使用者重试构建（见 2.6）。
- 回滚接口；停止正在执行的命令。
- 服务重启后自动接着等待。需要人工操作一次（见 10.5）。
- 多地域、多账号；把凭据存进数据库并加密。
- 登录和鉴权（见 20.1）。
- 实时日志。只在命令结束后保存输出的末尾一段。
- 清理原有的 `VOLCANO` 触发源（见第 17 节）。

### 1.3 与制品库文档的关系

- 制品库文档负责"部署什么"：制品库、上传、执行时的选择、制品快照、下载地址。本文负责
  "怎么放到虚拟机上"。两边之间只有 `ArtifactDeliveryService` 这一个接口（制品库文档
  第 10 节）。
- 制品库文档按节号引用本文的几处，本文保持在原来的位置：7.3（按扩展名决定处理方式）、
  7.5（预签名地址的使用规则）、8.4（目标机下载后校验大小和 SHA-256）、第 17 节（原有
  `VOLCANO` 触发源的兼容）。
- 制品库文档第 15 节列出的"需要同步修改的火山文档条目"，本文已经全部体现。它在 17.2 留下
  的问题"ECS 凭据放在哪里"，本文的决定是放在配置文件里，取消 Connection 和 Binding
  （见 2.7）。
- 制品库文档里还有几处是按旧方案写的，以本文为准：
  - 它提到的 `firefly-volcano` 模块、Volcano Connection、Pipeline Binding 已经不存在；
  - 它在 4.1 说 TOS SDK"与火山文档第 4 节用的是同一个"，而流水线服务现在不使用 TOS SDK
    （见 4.2）；
  - 它在 10.1 说插件要按 `job_build → stage_build → pipeline_build` 取得
    `pipelineBuildID`，本文改成建单时直接写进部署记录（见 7.1）。

### 1.4 与旧方案的差异

| 旧方案（v2.0-minimal） | 本文 |
| --- | --- |
| 独立的 `firefly-volcano` Maven 模块 | `firefly-app` 里的 `firefly.volcano` 包（见第 4 节） |
| Volcano Connection 加 Pipeline Binding，AK/SK 用 AES-256-GCM 加密后入库 | 一套 AK/SK，放在不提交的配置文件里（见第 6 节） |
| 流水线服务访问 TOS：列对象、`HeadObject`、生成预签名地址 | 流水线服务不访问 TOS，只调用 `ArtifactDeliveryService` |
| 部署 Job 的配置里写 Bucket 和 Prefix，执行时从最近 10 个对象里选 | 制品来自触发源，部署 Job 的配置里没有制品来源 |
| `jobInputs`、`volcano_artifact_selection` | `triggerInput`、`artifact_trigger`（已经实现） |
| 独立的 `VolcanoDeployExecutor`，在 `afterCommit` 里投递 | 现有的 `IPluginRunner`（见 2.4） |
| 连接管理、对象列表、最近制品等一组接口 | 只新增一个查询部署结果的接口（见第 12 节） |

### 1.5 术语

| 术语 | 含义 |
| --- | --- |
| 云助手 | 火山 ECS 提供的远程执行能力：通过 OpenAPI 把命令下发到实例上的 Agent 执行 |
| Invocation | 云助手的一次命令执行，由 `RunCommand` 创建，用 `InvocationId` 标识 |
| Bootstrap | Firefly 渲染并下发的那段 Bash 命令：下载、校验、放置、切换、执行部署脚本 |
| 部署脚本 | 使用者在 Job 配置里写的 Bash 脚本，由 Bootstrap 在最后一步执行 |
| 发布目录 | 目标机上保存一次部署内容的目录：`<root-dir>/<appName>/releases/<releaseId>` |
| 尝试 | 一次构建的第几轮执行（`executionAttempt`）：第一次执行是 0，每重试一次构建加 1 |
| 部署记录 | `volcano_deploy_build` 表里的一行，对应一个部署 Job 的一次尝试 |

## 2. 核心设计决策

### 2.1 部署是一种 Plugin，目标在创建时固定

`VOLCANO_DEPLOY` 与 `TEXT` 一样是一种 Plugin，接入现有的 Pipeline → Stage → Job → Plugin
执行模型，不改变消息流。

目标实例、应用名和部署脚本写在 Job 配置（`pluginRaw`）里，创建流水线时确定。目前没有修改
流水线的接口，所以创建之后不会变。执行时使用者只选择制品，不选择机器。

### 2.2 制品只来自触发源

部署 Job 的配置里没有制品来源。部署的制品就是本次构建的触发记录（`artifact_trigger`）里的
那一份快照，通过 `ArtifactDeliveryService` 取得。

- 包含 `VOLCANO_DEPLOY` Job 的流水线，触发源必须是 `ARTIFACT`，创建流水线时校验。
- 一次构建只有一份制品快照。流水线里有多个部署 Job 时，它们部署的是同一个制品；重试构建
  时用的也是这一份。

### 2.3 通过云助手下发命令，目标机自己下载

- 流水线服务不登录虚拟机：不保存 SSH 密钥，也不要求到虚拟机的网络可达，只调用火山 ECS 的
  OpenAPI。
- 制品不经过流水线服务：目标机用预签名地址直接从 TOS 下载。
- 使用 `RunCommand` 直接下发一次性的命令，不创建和管理"自定义命令"（`CreateCommand`、
  `InvokeCommand`）。

### 2.4 在现有的 Plugin Runner 里同步等待

部署的实际工作放在 `IPluginRunner.run()` 里：发送命令，然后轮询结果，直到命令结束。
`PluginExecutor` 在 Job RUNNING 消息的事务提交之后调用它，线程上没有事务，也没有占用
数据库连接。不新增执行器、定时任务和消息类型。

代价是占用处理名额：`MessageListener` 的四个监听器共用 24 个名额，一次部署在整个等待期间
占着其中一个。为了让这个代价有上限，命令的超时时间有上限（默认最长 480 秒，见 10.6）。

### 2.5 同一次部署，命令最多发送一次

`RunCommand` 没有幂等参数（没有 `ClientToken` 一类的字段），重复调用就是重复执行。而
Runner 可能因为消息被重新处理而再次进入（见 10.5）。所以：

- 调用 `RunCommand` 之前，先把一个全局唯一的作业名称（`InvocationName`）写进部署记录；
- 关闭 SDK 的自动重试，`RunCommand` 只调用一次；
- 不确定命令是否已经发出时，按作业名称查询，查到就接着等，查不到就以"不确定是否已发出"
  结束，**不重发**。

宁可把一次没有发出去的部署记成失败，也不自动再发一次；要不要再部署，由使用者决定（见
2.6）。这里的"一次部署"是部署 Job 的一次尝试，对应一条部署记录。细节见 10.3。

### 2.6 重试构建就是重新部署一次

现有的重试接口（`POST /pipeline-builds/{pipelineBuildID}/retry`）对含部署 Job 的构建同样
有效，规则不变：只接受 `FAILURE` 的构建，已经成功的 Job 不再执行，其余的 Job 进入新的一次
尝试。对部署 Job 来说：

- **已经成功的部署不重复执行。** 没有成功的部署 Job，包括上一次没有轮到的，重新部署一次：
  重新取下载地址，发送一条新的命令。
- **部署的还是这次构建当初选的制品**，目标实例和部署脚本也不变。要换制品，就重新执行
  流水线。
- **每次尝试有自己的一条部署记录**，旧的记录原样保留（见 9.2）。2.5 的保证对每一次尝试
  分别成立。
- **上一次结果未知时，也直接重新部署**，不先查证上一次的命令。它可能已经部署成功，也可能还在
  执行，所以同一个制品可能被部署两遍，这是使用者主动要求的。两份部署脚本不会在目标机上同时
  执行，由部署锁保证（见 8.4）。先查证、已经成功就采用它的结果，可以少部署一遍，但要多一条
  状态分支，不采用。

步骤和重试之前要看的事情见 10.7。

### 2.7 ECS 凭据放在流水线服务的配置文件里

整个流水线服务使用一套 AK/SK，写在不提交的配置文件 `firefly-volcano-secret.yaml` 里，
做法与制品库服务的 TOS 凭据相同。没有 Volcano Connection，没有 Pipeline Binding，数据库里
不保存任何凭据，流水线配置里也没有凭据。

- 一套凭据对应一个账号、一个地域（`firefly.volcano.region`）。目标实例必须在这个地域。
- 更换凭据的办法是改文件并重启。
- 流水线服务没有这份凭据也能启动，只是不能创建和执行部署（见第 6 节）。

### 2.8 目标机上使用固定的目录布局

Firefly 只读写目标机上的一个目录：`<root-dir>/<appName>`。每次部署在它下面新建一个发布
目录，再把 `current` 指过去。部署 Job 的配置里填的是应用名，不是任意路径：Bootstrap 会
删除旧的发布目录，不能让这件事发生在使用者随手填的路径上。

应用需要的其他位置（systemd 单元、配置文件、数据目录）由部署脚本自己处理。

### 2.9 远程调用都在数据库事务之外

调用火山 OpenAPI 和制品库服务时，线程上没有数据库事务。Runner 对部署记录的每一次读写都是
各自提交的短事务；状态的推进用带条件的 `UPDATE` 完成，不依赖长事务和行锁。

## 3. 总体架构

```text
使用者
  │  POST /create/pipeline          部署 Job：实例、应用名、部署脚本
  │  POST /manual_trigger/pipeline  triggerInput：所选制品
  ▼
流水线服务（firefly-app）
  ├─ ARTIFACT 触发源 ───────────────► 制品库服务（firefly-artifact）───► TOS
  │    保存制品快照 artifact_trigger       核对制品，给出预签名 GET 地址
  ├─ Kafka + Inbox/Outbox：Pipeline → Stage → Job → Plugin
  └─ VOLCANO_DEPLOY Plugin（firefly.volcano）
       ├─ ArtifactDeliveryService   快照 + 下载地址
       ├─ BootstrapRenderer         渲染命令
       └─ VolcanoEcsClient ─────────► 火山 ECS OpenAPI（云助手）
                                          │ RunCommand
                                          ▼
                                    目标 ECS 实例（云助手 Agent）
                                      Bootstrap：下载 ◄─── TOS（预签名 GET）
                                                校验 → 放置 → 切换 → 部署脚本
```

一次部署的经过：

1. 使用者执行流水线并选择制品。建单事务里，`savePluginBuild()` 先为部署 Job 写入一条
   `PENDING` 的部署记录，随后 `ARTIFACT` 触发源把制品快照写进 `artifact_trigger`。
2. 消息流走到部署 Job。Job RUNNING 消息的事务里，`startPluginBuild()` 把部署记录的框架
   状态改成 `RUNNING`；事务提交后，`PluginExecutor` 调用 `VolcanoDeployRunner.run()`。
3. Runner 取制品快照，向制品库服务要下载地址，渲染 Bootstrap。
4. Runner 把部署记录从 `PENDING` 认领为 `DISPATCHING`，调用一次 `RunCommand`，把返回的
   `InvocationId` 写进部署记录（`INVOKED`）。
5. 目标机上的 Agent 执行 Bootstrap：下载、校验、放进发布目录、切换 `current`、执行部署
   脚本。
6. Runner 每隔几秒调用 `DescribeInvocationResults`，直到命令结束或超过期限；把结果写进
   部署记录（`FINISHED`），返回 `SUCCESS` 或 `FAILURE`。
7. 框架照常发出 Plugin 结果消息，Job、Stage、Pipeline 依次结束。

重试构建时，没有成功的部署 Job 得到一条新的 `PENDING` 部署记录，从第 2 步重新开始（见
10.7）。

## 4. 代码位置与依赖

### 4.1 包结构

不新建 Maven 模块。旧方案设想的 `firefly-volcano` 模块要承担凭据加密、TOS 和 ECS 三件事，
现在只剩一个调用四个接口的 ECS 客户端，放在 `firefly-app` 的一个包里就够了，写法与
`firefly.artifact` 包相同。

```text
firefly-app/src/main/java/firefly/volcano
├── config/VolcanoProperties.java            firefly.volcano.*，启动时校验
├── config/VolcanoConfiguration.java         有凭据时才创建 VolcanoEcsClient
├── config/VolcanoDeployLimitsCheck.java     有凭据时才有：与别的模块的配置一起校验（第 13 节）
├── config/VolcanoPropertyNamesCheck.java    有凭据时才有：拒绝不认识的配置项（第 13 节）
├── client/VolcanoEcsClient.java             接口：云助手的四个调用
├── client/SdkVolcanoEcsClient.java          唯一实现；SDK 的类型只出现在这个类里
├── client/VolcanoApiException.java          调用失败：被拒绝、被限流，或者结果未知
├── bootstrap/BootstrapRenderer.java         渲染命令（纯函数）
├── bootstrap/OutputSanitizer.java           命令输出的解码、脱敏和截断
├── plugin/VolcanoDeployConfigParser.java    pluginRaw 的解析和校验（纯函数）
├── plugin/VolcanoDeployPluginConfig.java    IPluginConfig
├── plugin/VolcanoDeployPluginBuild.java     IPluginBuild
├── plugin/VolcanoDeployRunner.java          IPluginRunner
├── plugin/DeployCommandFactory.java         Runner 的准备阶段：制品、下载地址、渲染
├── plugin/InvocationResultEvaluator.java    结果判定（8.7，纯函数）
├── service/VolcanoDeployRecordService.java  部署记录的短事务读写和条件更新
├── service/VolcanoDeploymentQueryService.java  查询部署结果
├── controller/VolcanoDeploymentController.java
├── controller/VolcanoExceptionHandler.java
├── exception/VolcanoException.java、VolcanoErrorCodes.java
├── model/VolcanoDeployConfigEntity.java、VolcanoDeployBuildEntity.java
├── model/DeployPhase.java、ArtifactHandling.java
├── dao/...
└── dto/...

firefly-app/src/main/resources/volcano/bootstrap.sh    Bootstrap 模板（见附录 A）
```

- 火山 SDK 的类型只出现在 `SdkVolcanoEcsClient` 里。以后要拆成独立模块，或者换成自己签名
  的 HTTP 调用，只动这一个类。
- `BootstrapRenderer`、`VolcanoDeployConfigParser`、`OutputSanitizer` 不访问数据库和网络，
  便于单独测试。
- 错误处理沿用制品功能的写法：`VolcanoException(HttpStatusCode, code, message)` 加一个
  `@RestControllerAdvice`，响应体为 `code`、`message`、`timestamp`。
- 三个 Plugin Bean 始终存在，这样 `PluginServiceParser` 的映射里总有 `VOLCANO_DEPLOY`。
  没有配置凭据时不存在的只是 `VolcanoEcsClient`。

### 4.2 依赖

`firefly-app` 增加火山引擎 Java SDK 的 ECS 模块：

```xml
<dependency>
    <groupId>com.volcengine</groupId>
    <artifactId>volcengine-java-sdk-ecs</artifactId>
</dependency>
```

- 版本通过 `volcengine-java-sdk-bom` 管理，用的是 2.0.43。它与制品库服务用的 TOS SDK
  （`ve-tos-java-sdk`）是两个不同的 SDK，流水线服务不引入后者。
- SDK 文档要求在 Java 9 及以上引入 `javax.annotation:javax.annotation-api`，这个版本已经
  把它作为传递依赖带上了。
- SDK 的 HTTP 客户端是 OkHttp 2.x（`com.squareup.okhttp`）。已经确认它在 Java 25 上可以与
  火山的 OpenAPI 正常通信（用的是无效的凭据，见 20.3 第 3 条）。
- 不要打开 SDK 的调试输出：它会打印请求内容，其中包含命令正文。`SdkVolcanoEcsClient` 在
  代码里关掉了它，调整日志级别也打不开。

## 5. 公共接口

### 5.1 `VolcanoEcsClient`

```java
public interface VolcanoEcsClient {

    /** 查询云助手 Agent 的状态；返回结果里没有这台实例时为空。 */
    Optional<CloudAssistantStatus> describeCloudAssistantStatus(String instanceId);

    /** 发送一次命令，返回 InvocationId 和 RequestId。实现不得重试。 */
    DispatchedCommand runCommand(RunCommandSpec spec);

    /** 按作业名称查找执行记录，名称必须完全相同；没有时为空。 */
    Optional<String> findInvocationIdByName(String invocationName);

    /** 查询命令在这台实例上的执行结果；还没有结果记录时为空。 */
    Optional<InvocationResult> describeInvocationResult(String invocationId, String instanceId);
}
```

| 类型 | 字段 |
| --- | --- |
| `RunCommandSpec` | `instanceId`、`invocationName`、`invocationDescription`、`commandContent`（已经 Base64 编码）、`username`、`timeoutSeconds` |
| `DispatchedCommand` | `invocationId`、`requestId` |
| `InvocationResult` | `status`、`exitCode`、`errorCode`、`errorMessage`、`output`（Base64）、`startTime`、`endTime` |
| `CloudAssistantStatus` | `instanceId`、`osType`、`status`、`clientVersion`、`lastHeartbeatTime` |

对应的 OpenAPI（版本 `2020-04-01`，域名 `ecs.<region>.volcengineapi.com`）：

| 方法 | OpenAPI | 说明 |
| --- | --- | --- |
| `describeCloudAssistantStatus` | `DescribeCloudAssistantStatus` | 传 `InstanceIds.1` |
| `runCommand` | `RunCommand` | 参数见 8.6 |
| `findInvocationIdByName` | `DescribeInvocations` | `InvocationName` 是模糊匹配，实现要翻页并在客户端按完全相等过滤 |
| `describeInvocationResult` | `DescribeInvocationResults` | 传 `InvocationId` 和 `InstanceId` |

`RunCommandSpec` 和 `SdkVolcanoEcsClient` 的 `toString()`、日志都不输出 `commandContent`。

### 5.2 调用失败的分类

`VolcanoApiException` 带着 HTTP 状态码、火山的错误码和消息、RequestId，并分成三类：

| 分类 | 判断 | 含义 |
| --- | --- | --- |
| `REJECTED` | HTTP 4xx，并且带有火山的错误码（限流和超时的除外） | 请求被明确拒绝，没有执行，再试多半也不会成功 |
| `THROTTLED` | HTTP 429，或者火山的限流类错误码（以 SDK 重试文档列出的为准） | 请求没有执行，稍后再试可能成功 |
| `UNKNOWN` | 网络错误、超时（SDK 的 `ApiException.getCode()` 为 0）、HTTP 5xx，以及其他任何情况 | 不知道请求有没有被执行 |

- "其他任何情况"包括：HTTP 408 和 3xx；4xx 但响应体里没有火山的错误码（多半是中间的代理
  返回的），或者错误码说的是超时、出错（`RequestTimeout`、`ResponseTimeout` 等，取自 SDK
  内置的重试错误码）；HTTP 200 但响应体解析不了，或者里面没有 `InvocationId`。错误码直接从
  响应体里取，因为 SDK 在取不到时会自己填上一个。
- 对 `RunCommand`：`REJECTED` 和 `THROTTLED` 都说明命令没有发出，部署失败；`UNKNOWN` 需要
  查证（见 10.3）。Runner 不重试 `RunCommand`，被限流也不重试。
- 对查询类接口：三种失败都可以再试；`REJECTED` 多半不会好转，只多试一小段时间（10.3、10.4）。
- 客户端的方法不向外抛出别的异常。SDK 抛出的其他任何异常（不只是 `ApiException`，也包括
  `LinkageError` 这样的错误）同样转成 `VolcanoApiException`，归为 `UNKNOWN`。
- 调用因为线程被中断而失败时也归为 `UNKNOWN`，并且保留线程的中断标志（见 10.2）。
- 火山的错误消息会带上 AccessKey ID（例如 AK 无效时），放进异常之前先去掉。SDK 的原始异常
  里可能有整个请求地址，不作为 `cause` 带上。

`SdkVolcanoEcsClient` 创建 SDK 客户端时：

- 关闭自动重试：`setAutoRetry(false)`。SDK 默认会对网络错误、超时和 5xx 自动重试。
- 关闭连接层的重试：`getHttpClient().setRetryOnConnectionFailure(false)`；不跟随重定向。
- 不复用连接：`setMaxIdleConns(0)`。关闭连接层的重试之后，用到一条已经被对方关闭的旧连接
  时，请求根本没有发出，看起来却和"发出之后断线"一样，会让一次正常的部署失败。
- 设置连接和读取超时（见第 13 节）。SDK 的默认值是各 10 秒。

### 5.3 `BootstrapRenderer`

一个没有依赖的类，对外有两个方法：

```java
/** 渲染一次部署的命令；输入不合法或结果超过大小上限时抛出 VolcanoException。 */
public RenderedCommand render(BootstrapInput input);

/** 启动时用：按最坏情况试算，scriptBytes 大小的部署脚本放不下时抛出异常。 */
public void assertFits(int scriptBytes);
```

- `BootstrapInput`：应用名、根目录、发布 ID、处理方式、目标文件名、是否可执行、大小、
  SHA-256、制品名、版本、下载地址和请求头、部署脚本、命令的超时、保留的发布个数、
  `pipelineBuildID`。
- `RenderedCommand`：Base64 编码后的命令正文。它的 `toString()` 不输出内容。
- 渲染规则和大小上限见 8.4、8.5。

## 6. 凭据管理

凭据放在流水线服务的启动目录下的 `firefly-volcano-secret.yaml` 里：

```yaml
firefly:
  volcano:
    access-key-id: <AK>
    secret-access-key: <SK>
```

- 这个文件不提交：写进 `.gitignore`，仓库里只放一份 `firefly-volcano-secret.example.yaml`。
  `application.yaml` 用 `spring.config.import` 以 `optional:` 的方式引入它。
- 只让运行流水线服务的账号读取这个文件。
- 这套凭据需要的权限见第 14 节，不需要任何 TOS 权限。

启动时的规则（`VolcanoProperties` 实现 `InitializingBean`，写法与 `ArtifactClientProperties`
相同）：

| 情况 | 结果 |
| --- | --- |
| AK 和 SK 都没有填 | 照常启动，部署功能不可用 |
| 只填了其中一个 | 启动失败 |
| 都填了 | 校验 `firefly.volcano.*` 的其余配置（见第 13 节），不合法时启动失败 |

与制品库服务不同，流水线服务没有这份凭据也必须能启动：不做部署的流水线不应该受影响。
部署功能不可用时：

- 创建包含 `VOLCANO_DEPLOY` Job 的流水线，返回 `503 VOLCANO_NOT_CONFIGURED`；
- 已有的部署流水线执行到部署 Job 时，以 `VOLCANO_NOT_CONFIGURED` 失败。

AK/SK 不出现在数据库、流水线配置、Kafka、日志和接口响应里。启动时不调用火山接口验证
凭据是否有效：无效的凭据会在创建流水线的实例校验里暴露出来。

## 7. 制品交付

### 7.1 取得所选制品

`ArtifactDeliveryService.findSelectedArtifact(pipelineBuildID)` 返回本次构建的制品快照
`SelectedArtifact`：制品库名、制品名、上传名、版本、扩展名、是否 SNAPSHOT、大小、SHA-256。

- `pipelineBuildID` 在建单时写进部署记录（见第 11 节），Runner 不需要再经
  `job_build → stage_build` 反查。
- 返回空说明这次构建不是由制品库触发的。创建时的校验已经排除了这种情况；万一发生，部署以
  `VOLCANO_DEPLOY_ARTIFACT_MISSING` 失败。

### 7.2 取得下载地址

`ArtifactDeliveryService.prepareDownload(pipelineBuildID)` 返回 `ArtifactDownload`：预签名
地址、过期时间、下载时必须带上的请求头，以及制品名、大小、SHA-256。

- 这是一次远程调用，Runner 在事务之外调用它，并且只在发送命令之前调用一次。
- 制品库服务返回错误时它抛出 `ArtifactException`，部署以同一个错误码失败，例如
  `ARTIFACT_OVERWRITTEN`（所选的 SNAPSHOT 在触发之后被覆盖）、`ARTIFACT_OBJECT_MISSING`、
  `ARTIFACT_SERVICE_UNAVAILABLE`。这时命令还没有发送。
- 每次尝试各取一次地址，制品库服务每次都重新核对制品。所选的 SNAPSHOT 已经被覆盖时，重试
  构建同样以 `ARTIFACT_OVERWRITTEN` 失败，只能重新执行流水线。

### 7.3 处理方式

制品库只给出扩展名，怎么处理由部署插件决定。输入是 `SelectedArtifact.extension`（不带
开头的点）：

| 扩展名 | 处理方式 | Bootstrap 的动作 |
| --- | --- | --- |
| `tar.gz` | `TAR_GZ` | 解压到发布目录 |
| `zip` | `ZIP` | 解压到发布目录 |
| 其他（`jar`、`war`、没有扩展名） | `FILE` | 作为单个文件放进发布目录 |

- `war` 虽然是 ZIP 格式，但按 `FILE` 处理，不解压。
- 解压时不保留压缩包里记录的属主，文件属于执行命令的用户。
- `tar.gz` 里的权限位套用 umask（022），去掉 setuid，以 `root` 执行时也一样
  （`--no-same-permissions`）；压缩包里的 `./` 不改变发布目录自己的权限
  （`--no-overwrite-dir`）。`zip` 里的权限位由 `unzip` 处理：去掉 setuid，但不套用 umask。
- `zip` 里有同名的条目时以后面的为准（`unzip -o`），不停下来询问。
- 压缩包里的路径由 `tar` 和 `unzip` 自身的保护处理（不使用 `tar -P`），Bootstrap 不另外
  检查。
- `tar` 或 `unzip` 以非 0 退出时一律按失败处理，包括 `unzip` 只给出警告的情况（退出码 1）。

### 7.4 文件名与可执行权限

按 `FILE` 处理时，发布目录里的文件名不带版本号：`<上传名>.<扩展名>`，没有扩展名时就是
`<上传名>`。例如 `order-service-1.8.2.jar` 放成 `order-service.jar`，`gateway-0.4.0` 放成
`gateway`。这样 `current/order-service.jar` 是一个不随版本变化的路径，可以直接写进
systemd 单元。

- 没有扩展名的制品（`GOLANG` 制品库里的二进制）权限设为 `755`，其余设为 `644`。可执行权限
  由 Bootstrap 统一补上，不需要部署脚本处理。
- 上传名和扩展名的字符集由制品库服务限定为 `[A-Za-z0-9._-]`。流水线服务保存的是制品库
  服务返回的值，没有再检查过，所以渲染命令之前要按这个字符集再校验一次（见 8.4）。

### 7.5 预签名地址的使用规则

- 地址只允许 `GET` 所选制品这一个对象，由制品库服务生成；Bucket 保持私有。
- 有效期是制品库服务的 `download.presign-ttl`（默认 10 分钟）。它要覆盖"命令在云助手里
  排队"加"目标机下载"的时间。已经开始的下载在地址过期后会不会被中断没有核实，按"会"来
  估算。
- 下载时必须带上 `ArtifactDownload.headers` 里的请求头（例如 `If-Match`）。对象在核对之后
  又被改写时，下载会直接失败。
- 目标机必须能访问制品库服务配置的 `tos.endpoint`。地址是按这个域名签的，目前是公网域名
  （见 20.2）。
- 流水线服务只把地址用于渲染命令：不写日志、数据库、Kafka，不出现在任何接口响应里。
  Runner 取到地址之后只在内存里保留到 `RunCommand` 返回。
- 在目标机上，地址和请求头从标准输入交给 `curl`，不出现在进程参数里；Bootstrap 不打印
  地址，保存命令输出之前还要再脱敏一次（见 8.7）。
- 地址会出现在云助手自己的执行记录里：`DescribeInvocations` 会返回命令正文，记录保留
  60 天。这是使用 `RunCommand` 的固有结果（见 20.2）。

## 8. ECS 部署

### 8.1 前置条件

下面这些由管理员事先准备，Firefly 不代为完成。

1. **账号级的"云助手命令执行"开关已经打开。** 火山引擎从 2026-12-04 起增加了这个开关，对
   所有地域生效：新账号默认关闭；近期没有用过云助手的老账号按地域分批关闭（北京是
   2026-12-10）。关闭时实例不再接收新的命令，`RunCommand` 不可用。由主账号在控制台打开
   （云服务器控制台 → 运维与监控 → 云助手），不需要重启实例或重装 Agent。
2. 目标实例是 Linux，处于运行中，装有云助手 Agent 且状态为 `Running`，并且在
   `firefly.volcano.region` 指定的地域。
3. 目标实例上有这些命令：`bash`、`curl`、`base64`、`sha256sum`、`flock`、`wc`、`readlink`、
   `tail`、`timeout`；部署 `tar.gz` 制品还需要 `tar` 和 `gzip`，部署 `zip` 制品还需要 `unzip`。
   完整安装的发行版通常自带前面几个，`unzip` 常常需要另外安装。Bootstrap 还用到了 GNU
   coreutils 才有的 `mv -T` 和 `head -n -N`；只带 BusyBox 的系统（例如 Alpine）没有测试过。
4. `runAs` 指定的用户存在，并且可以创建和写入 `<root-dir>/<appName>`。
5. 目标实例可以访问制品库服务配置的 `tos.endpoint`（见 7.5）。
6. 流水线服务可以访问 `ecs.<region>.volcengineapi.com`。
7. 配置文件里的凭据有第 14 节列出的权限。

Firefly 检查不了第 1 条：开关关闭时 `RunCommand` 返回什么错误没有在文档里找到，部署会以
`VOLCANO_RUN_COMMAND_REJECTED` 失败，火山的原始错误码记在部署记录里。

### 8.2 目标实例

目标实例以实例 ID 填在 Job 配置里。创建流水线时做三项检查：

1. 格式：`i-` 开头，后面是字母和数字，总长不超过 64。
2. 白名单：`firefly.volcano.deploy.allowed-instance-ids` 不为空时，实例 ID 必须在其中，
   否则返回 `400 VOLCANO_INSTANCE_NOT_ALLOWED`。为空表示不限制（见 20.1）。
3. 调用 `DescribeCloudAssistantStatus` 查询这台实例：

   | 结果 | 返回 |
   | --- | --- |
   | 返回结果里没有这台实例 | `400 VOLCANO_INSTANCE_NOT_FOUND` |
   | `OSType` 不是 Linux | `400 VOLCANO_INSTANCE_NOT_SUPPORTED` |
   | `Status` 不是 `Running` | `409 VOLCANO_AGENT_NOT_RUNNING` |
   | 调用失败 | `502 VOLCANO_API_FAILED` |

第 3 项是远程调用，在创建流水线的事务之外进行（见第 11 节）。它只说明创建的那一刻实例
可用；之后实例被停止或释放，部署会在执行时失败。

执行时不再查询 Agent 状态，直接调用 `RunCommand`，由它的错误码说明原因。白名单在执行时
再核对一次，因为配置可能在创建之后改过。

### 8.3 Plugin 配置

`VOLCANO_DEPLOY` Job 的 `pluginRaw`：

```json
{
  "instanceId": "i-ycexample0000000000",
  "appName": "order-service",
  "deployScript": "systemctl restart order-service\n",
  "runAs": "root",
  "timeoutSeconds": 300
}
```

| 字段 | 必填 | 规则 |
| --- | --- | --- |
| `instanceId` | 是 | 见 8.2 |
| `appName` | 是 | 1～64 个字符，`[a-z0-9][a-z0-9_-]*`；决定目标机上的目录 `<root-dir>/<appName>` |
| `deployScript` | 是 | 不能为空白；UTF-8 编码后不超过 `max-script-bytes`（默认 2048 字节）；不能包含 NUL 字符；保存前把 `\r\n` 换成 `\n` |
| `runAs` | 否 | 执行命令的用户，默认 `root`；1～32 个字符，`[a-z_][a-z0-9_-]*` |
| `timeoutSeconds` | 否 | 整条命令的超时，默认 `default-timeout`（300）；最小 30，最大 `max-timeout`（480） |

- 出现表里没有的字段时拒绝，避免把 `instanceID` 之类的拼写错误当成"没填"。
- 不合法时返回 `400 VOLCANO_DEPLOY_CONFIG_INVALID`，消息里说明是哪个字段。
- `max-script-bytes` 以内的脚本一定放得进命令里，这一点在启动时校验（见 8.5）。
- 配置里没有地域、凭据和制品来源。

部署脚本的约定：

- 用 `/bin/bash` 执行，不看脚本自己的 `#!` 行；工作目录是新的发布目录；标准输入是
  `/dev/null`。
- 执行的用户是 `runAs`。云助手用非交互、非登录的 Shell 执行命令，不加载 `/etc/profile`、
  `~/.bash_profile` 和 `~/.bashrc`；Bootstrap 只把标准的几个目录补进了 `PATH`，其余的环境
  变量要脚本自己 `source`。
- 开始执行时，`current` 已经指向新的发布目录。
- 返回 0 表示部署成功，其他值表示失败。退出码 200～210 留给 Bootstrap 使用，脚本以这个
  范围内的值退出时统一记成 210。
- 脚本要能重复执行：重试构建和重新执行流水线都会再执行一次，而上一次可能只做到一半。
- `timeoutSeconds` 管的是整条命令：下载和解压的时间算在里面，最后 10 秒留给 Bootstrap 收尾，
  剩下的才是脚本能用的。到了上限，脚本和它启动的子进程一起收到 SIGTERM，5 秒之后还没有结束
  就强制终止，部署以 `VOLCANO_DEPLOY_COMMAND_TIMEOUT` 失败。
- 长时间运行的进程交给 systemd 之类的进程管理器。脚本里用 `nohup … &` 启动的进程在命令
  结束之后是否存活没有核实。
- 不要用 `kill 0` 清理子进程：脚本自己也会收到信号，本来成功的部署可能因此按失败处理。
- 不要把密钥写进脚本：脚本以明文保存，查询流水线配置的接口（`GET /pipeline`）会返回它
  （见第 11 节）。
- 放不下的逻辑写成制品里的文件或者目标机上的脚本，再从 `deployScript` 里调用。

脚本可以使用的环境变量：

| 变量 | 内容 |
| --- | --- |
| `FIREFLY_APP_NAME` | 应用名 |
| `FIREFLY_APP_DIR` | `<root-dir>/<appName>` |
| `FIREFLY_RELEASE_DIR` | 新的发布目录的绝对路径 |
| `FIREFLY_ARTIFACT_FILE` | 按 `FILE` 处理时是发布目录里那个文件的绝对路径；解压的制品为空 |
| `FIREFLY_ARTIFACT_NAME` | 制品名，例如 `order-service-1.8.2.jar` |
| `FIREFLY_ARTIFACT_VERSION` | 版本 |
| `FIREFLY_ARTIFACT_SHA256` | 制品的 SHA-256 |
| `FIREFLY_PIPELINE_BUILD_ID` | 本次构建的 ID |

### 8.4 Bootstrap 执行步骤

目标机上的目录：

```text
<root-dir>/<appName>/
├── .lock                    部署锁
├── current -> releases/<releaseId>
├── releases/<releaseId>/    一次部署的内容
├── logs/<releaseId>.log     这次部署脚本的完整输出
└── tmp/                     下载中的文件和部署脚本，命令结束时清空
```

`<releaseId>` 是 `<UTC 时间 yyyyMMddHHmmss>-<部署记录 ID>`，例如 `20261216081000-12`。时间
取流水线服务的时钟，所以按名字排序就是按部署的先后排序。

步骤（参考脚本见附录 A）：

1. **检查工具和参数。** 缺少 8.1 第 3 条里的命令时以 202 退出。应用名或目标文件名不能
   直接当作目录名、文件名（为空、带 `/`、是 `.` 或 `..`）时以 205 退出。此时还没有创建
   任何目录。
2. **加锁。** 先创建应用目录（已经存在时不变），再对 `<appDir>/.lock` 执行 `flock -n`。
   同一台机器上同一个应用已经有部署在进行时，以 201 退出，不等待。重试构建时，上一次的
   命令如果还在执行，新的命令就是在这里被挡住的。
3. **准备目录。** 同名的发布目录已经存在时以 205 退出；清空 `tmp`（拿到锁之后，里面剩下
   的只可能是上一次被强制终止留下的）；创建发布目录和这次部署的日志文件；把部署脚本写到
   `tmp` 下。
4. **下载。** 用 `curl --fail` 下载到 `tmp`，带上要求的请求头。地址和请求头通过
   `--config -` 从标准输入读入。失败时以 203 退出，输出里有 HTTP 状态码（`403` 多半是
   地址已过期，`404` 是对象不存在，`412` 是对象已被改写）。不跟随重定向，状态码不是 200 都
   算失败。超时、`429` 和 `5xx` 这类错误最多再试 2 次。每次下载的时间上限是整条命令剩下的
   时间减去 10 秒，已经用掉这么久就不再试；Bootstrap 被单独终止时 `curl` 也会到时间退出，不会
   一直占着锁。
5. **校验。** 文件大小和 SHA-256 必须与制品快照一致，否则以 204 退出。这是最后一道防线：
   前面的核对都没有拦住时，部署会失败，而不是部署错误的内容。
6. **放进发布目录。** 按 7.3 解压或放置，按 7.4 设置文件名和权限。失败时以 205 退出。
7. **切换。** 先算出部署脚本的时间上限，也是整条命令剩下的时间减去 10 秒；已经没有时间时以
   206 退出，不去执行注定会被中途终止的脚本。然后记下 `current` 原来指向哪里，再把它指向新的
   发布目录。切换用"建临时链接再 `mv -T`"完成，是一次原子的重命名。
8. **执行部署脚本。** 输出写入 `logs/<releaseId>.log`，结束后把末尾 8 KB 打印出来。
   - 脚本由 `timeout` 放在单独的进程组里执行。到了上限，整个进程组先收到 SIGTERM；脚本 5 秒
     之后还没有结束，整个进程组再收到 SIGKILL。脚本正在等待的子进程因此也一起终止，除非它自己
     忽略 SIGTERM 或者换了进程组。
   - 脚本不继承锁的文件描述符，它启动的后台进程不会一直占着锁；拿着锁的是等它结束的
     `timeout`。Bootstrap 被终止时（单独，或者连同它的进程组），脚本不受影响，继续执行到结束
     或者到达时间上限。在那之前锁不会放开，后来的部署不会与它同时执行。
9. **脚本失败时**，把 `current` 指回第 7 步记下的位置（原来没有就删除 `current`），以脚本
   的退出码退出；脚本是到了时间上限被终止的，以 206 退出。先指回再打印输出，这样 Agent 已经
   退出、没有人读输出时也能做完。新的发布目录保留，便于排查。
10. **脚本成功时**，删除多余的发布目录和日志，只保留最近 `keep-releases` 个（默认 5），
    `current` 指向的那个不删。清理失败不影响结果。以 0 退出。

第 1～7 步失败时，`current` 没有变，这一次新建的发布目录和日志文件会被删除。

脚本失败后的回退只动 `current` 这个链接：Bootstrap 不会再次执行部署脚本，脚本已经做过的
事情（例如已经重启了服务）不会被撤销。这样 `current` 始终是"最后一次部署脚本成功的那个
发布"，除了下面这种情况。

下载和部署脚本的时间上限都留出了最后 10 秒，所以 Bootstrap 通常赶在整条命令超时之前自己收尾，
轮不到云助手来终止。但是解压这样的步骤没有单独的上限，命令也可能在控制台上被人停止。被强制
终止时，上面的收尾可能来不及做：`current` 可能已经指向新的发布目录，`tmp` 和不完整的发布目录
可能留下。`tmp` 会在下一次部署开始时清空，留下的发布目录随保留个数被清理。已经开始执行的部署
脚本可能不会一起终止，在它结束或者到达时间上限之前，新的部署会以 201 失败。

这时如果紧接着的一次部署也失败，`current` 会指回这个没有部署完的发布：Bootstrap 只知道
`current` 在部署开始时指向哪里，不知道那个发布有没有成功过。无论在哪一步被终止，`current`
都不会指向已经删除的目录。

退出码：

| 退出码 | 含义 | 部署记录里的错误码 |
| --- | --- | --- |
| 0 | 成功 | — |
| 201 | 同一个应用已有部署在进行 | `VOLCANO_DEPLOY_LOCKED` |
| 202 | 缺少必需的命令 | `VOLCANO_DEPLOY_TOOL_MISSING` |
| 203 | 下载失败 | `VOLCANO_DEPLOY_DOWNLOAD_FAILED` |
| 204 | 大小或 SHA-256 不一致 | `VOLCANO_DEPLOY_VERIFY_FAILED` |
| 205 | 参数不合法，或者目录、解压、放置、切换失败 | `VOLCANO_DEPLOY_PREPARE_FAILED` |
| 206 | 时间不够：部署脚本到了时间上限，或者还没有轮到它时间就用完了 | `VOLCANO_DEPLOY_COMMAND_TIMEOUT` |
| 210 | 部署脚本以 200～210 之间的值退出 | `VOLCANO_DEPLOY_SCRIPT_FAILED` |
| 其他非 0 | 部署脚本的退出码 | `VOLCANO_DEPLOY_SCRIPT_FAILED` |

渲染规则：

- 模板的第一行是 `#!/bin/bash`，这是 `RunCommand` 对 Shell 命令的要求。
- 所有字符串都以 Base64 嵌入模板，在目标机上解码后使用。模板里没有任何需要转义的地方，
  部署脚本和地址里的引号、`$`、反引号都不会被解释。直接嵌入的只有数字、十六进制的
  SHA-256、处理方式和发布 ID。
- 渲染之前逐个校验来自制品快照的值：SHA-256 必须是 64 个小写的十六进制字符；大小必须是
  非负整数；目标文件名按 7.4 的字符集校验，并且不能是 `.` 或 `..`。任何一项不符合都不
  渲染，部署以 `VOLCANO_COMMAND_INVALID` 失败。这些值是制品库服务返回的，流水线服务没有
  检查过，而命令是以 `runAs` 的身份在目标机上执行的，不能原样信任。Bootstrap 自己也会
  再检查一次应用名和目标文件名（第 1 步）。
- `curl` 的配置文本（`url = "…"` 和 `header = "…"`）由 `BootstrapRenderer` 生成，其中的
  `\` 和 `"` 按 `curl` 配置文件的规则转义，然后整体做 Base64。地址或请求头里出现控制字符
  时不渲染，部署以 `VOLCANO_COMMAND_INVALID` 失败。
- 渲染时去掉模板里的注释行（第一行除外），节省空间。
- 标准错误并入标准输出，Bootstrap 自己的提示都以 `firefly:` 开头。

附录 A 的参考脚本在一个 Oracle Linux 9 容器里按 37 个场景执行过，145 项检查全部通过，去掉
注释行前后各跑了一遍（bash 5.1、curl 7.76、GNU tar 1.34、coreutils 8.32；`flock` 和
`unzip` 用的是 BusyBox 1.37）。它**没有**在火山 ECS 实例上通过云助手执行过，见 16.4。

### 8.5 命令大小

`RunCommand` 的文档要求命令内容不超过 16 KB。这个上限按 Base64 编码之前还是之后计算，
文档说得不够明确，本文按编码之后计算：Base64 编码后的 `CommandContent` 不超过 16384 字节，
也就是 Bootstrap 的原文不超过 12288 字节。

原文由四部分组成：

| 部分 | 大小 |
| --- | --- |
| 去掉注释的模板 | 约 5.2 KB |
| 应用名、根目录、文件名、制品名、版本等短的值，都取允许的最大长度 | 约 0.8 KB |
| `curl` 的配置（地址和请求头），Base64 之后 | 2048 字节的原文是 2732 字节 |
| 部署脚本，Base64 之后 | 2048 字节的原文是 2732 字节 |

- 启动时试算一次：部署脚本取 `max-script-bytes` 那么大，`curl` 的配置用 2048 字节的占位
  内容，其余的值取允许的最大长度，渲染之后超过上限就启动失败。所以创建流水线时只需要检查
  `max-script-bytes`。
- 按附录 A 的模板，部署脚本最多可以有 2550 字节左右。默认的 `max-script-bytes`（2048）
  留了大约 0.7 KB 的余量，模板以后变长一些也不必调整。
- 执行时按真实的值再算一次，超过上限时以 `VOLCANO_COMMAND_TOO_LARGE` 失败，不发送命令。
  只有预签名地址异常地长（`curl` 的配置超过 2048 字节）才会走到这里。

### 8.6 发送命令的参数

| `RunCommand` 参数 | 取值 |
| --- | --- |
| `Type` | `Shell` |
| `ContentEncoding` | `Base64` |
| `CommandContent` | Base64 编码的 Bootstrap |
| `InstanceIds.1` | 配置里的 `instanceId` |
| `InvocationName` | `firefly-` 加 32 个十六进制字符，共 40 个字符 |
| `InvocationDescription` | `Firefly deploy: pipelineBuild=<id> jobBuild=<id> attempt=<n> app=<appName>`，上限是 256 个字符 |
| `Username` | 配置里的 `runAs` |
| `Timeout` | 配置里的 `timeoutSeconds`；超过当前的 `max-timeout` 时取 `max-timeout` |

- `InvocationName` 的要求是不超过 64 个字符，只能有中文、字母、数字、`_` 和 `-`，不能以
  数字或 `-` 开头。同一地域下名称可以重复，所以唯一性由 Firefly 自己保证（随机生成，
  部署记录上有唯一索引）。
- `Timeout` 的允许范围是 30～86400 秒；超时之后云助手会强制终止命令进程。
- 不传 `WorkingDir`（Linux 上默认是 `/home`），Bootstrap 里全部使用绝对路径。
- 不使用 `RepeatMode`（默认只执行一次）、`EnableParameter`、`Parameters`、`Tags` 和
  `ProjectName`。

`RunCommand` 被拒绝时常见的错误码（原样记进部署记录的 `provider_error_code`）：

| 火山的错误码 | 含义 |
| --- | --- |
| `InvalidInstanceId.Unregister` | 实例没有注册云助手 Agent |
| `InvalidCloudAssistantStatus.Malformed` | Agent 的状态不支持这个操作 |
| `LimitExceeded.MaximumCommandContent` | 命令内容超过上限 |
| `LimitExceeded.MaximumInvocations` | 执行中的作业数量超过上限 |
| `LimitExceeded.MaximumTimeout` | 超时时间超过上限 |

### 8.7 结果判定

`DescribeInvocationResults` 返回这台实例上的执行结果。`InvocationResultStatus` 为
`Pending`（等待调度）或 `Running` 时继续等待；为 `Success`、`Failed` 或 `Timeout` 时命令
已经结束，按下面的顺序判定：

| 顺序 | 条件 | 结果 | 错误码 |
| --- | --- | --- | --- |
| 1 | 状态是 `Timeout` | 失败 | `VOLCANO_DEPLOY_COMMAND_TIMEOUT` |
| 2 | `ErrorCode` 是 `TaskDeliveryTimeout`（命令下发超时） | 失败 | `VOLCANO_DEPLOY_DELIVERY_TIMEOUT` |
| 3 | 给出了非 0 的 `ExitCode` | 失败 | 按 8.4 的退出码表 |
| 4 | 状态是 `Success` | 成功 | — |
| 5 | 其余情况（`Failed`，没有可用的退出码） | 失败 | `VOLCANO_DEPLOY_COMMAND_FAILED` |

表里没有的状态值不当成结束，继续等待，到期限为止（10.4）。

部署脚本用完时间时，Bootstrap 通常赶在命令超时之前以 206 退出（8.4），走到的是第 3 行；第 1 行
对应的是它没能按时结束。两种情况的错误码相同。

先看状态和错误码，再看退出码。这样不管"退出码非 0"在云助手那里对应哪一种状态组合，
判定都成立。火山返回的 `ErrorCode` 和 `ErrorMessage` 记进部署记录的 `provider_error_code`
和 `provider_error_message`。

命令输出（`Output`）的处理由 `OutputSanitizer` 完成：

1. Base64 解码，按 UTF-8 解释，不合法的字节用替换字符代替；
2. 脱敏：输出里所有 `http://`、`https://` 地址的查询串换成 `<redacted>`。规则只看文本
   本身，不依赖 Runner 是否还记得地址，所以恢复执行时同样有效；
3. 超过 16 KB 时只保留末尾的 16 KB，写进部署记录的 `command_output`。

云助手返回的 `Output` 最多 16 KB。这个上限如果是按 Base64 编码之后计算的，原文就只有
12 KB。Bootstrap 只打印部署脚本输出的末尾 8 KB，加上它自己的几行提示，两种算法下都放
得下。完整的输出在目标机的 `logs/<releaseId>.log` 里。

火山返回的错误消息在保存之前同样按第 2 条脱敏，并截断到 1024 个字符。

## 9. 持久化设计

新增两张表，都在流水线服务自己的库里。它们与原有的 `volcano_engine`、`volcano_trigger`
（旧的 `VOLCANO` 触发源，见第 17 节）没有关系，与没有任何代码使用的 `volcano_config` 也
没有关系。

### 9.1 部署配置

```sql
CREATE TABLE `firefly`.`volcano_deploy_config`
(
    `id`              BIGINT(20)  NOT NULL AUTO_INCREMENT,
    `job_config_id`   BIGINT(20)  NOT NULL,
    `instance_id`     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `app_name`        VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `run_as`          VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `timeout_seconds` INT         NOT NULL,
    `deploy_script`   TEXT        NOT NULL,
    `created_at`      DATETIME(6) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_volcano_deploy_config_job` (`job_config_id`)
);
```

- 一个 Job 一行，由 `savePlugin()` 在创建流水线的事务里写入。`run_as` 和
  `timeout_seconds` 存的是补上默认值之后的结果，之后修改默认值不影响已有的流水线。
- `max-timeout` 是例外：它在之后被调小时，已有流水线里超过它的 `timeout_seconds` 在执行时
  按新的 `max-timeout` 计算（见 10.2），这样 10.6 的时间上限对所有部署都成立。
- 与 `TEXT` 一样，原始的 `pluginRaw` 仍然保存在 `job_config.plugin_raw` 里。
- 表里没有凭据、地域和制品来源。

### 9.2 部署记录

```sql
CREATE TABLE `firefly`.`volcano_deploy_build`
(
    `id`                    BIGINT(20)    NOT NULL AUTO_INCREMENT,
    `plugin_id`             BIGINT(20)    NOT NULL,
    `job_build_id`          BIGINT(20)    NOT NULL,
    `pipeline_build_id`     BIGINT(20)    NOT NULL,
    `volcano_deploy_status` VARCHAR(64)   NOT NULL,
    `execution_attempt`     INT           NOT NULL DEFAULT 0,
    `phase`                 VARCHAR(16)   NOT NULL,
    `result`                VARCHAR(16)   NOT NULL DEFAULT '',
    `invocation_name`       VARCHAR(64)   CHARACTER SET ascii COLLATE ascii_bin NULL,
    `invocation_id`         VARCHAR(64)   NOT NULL DEFAULT '',
    `release_id`            VARCHAR(40)   NOT NULL DEFAULT '',
    `exit_code`             INT           NULL,
    `error_code`            VARCHAR(64)   NOT NULL DEFAULT '',
    `error_message`         VARCHAR(1024) NOT NULL DEFAULT '',
    `provider_error_code`   VARCHAR(128)  NOT NULL DEFAULT '',
    `provider_error_message` VARCHAR(1024) NOT NULL DEFAULT '',
    `provider_request_id`   VARCHAR(128)  NOT NULL DEFAULT '',
    `command_output`        TEXT          NULL,
    `created_at`            DATETIME(6)   NOT NULL,
    `dispatch_started_at`   DATETIME(6)   NULL,
    `invoked_at`            DATETIME(6)   NULL,
    `finished_at`           DATETIME(6)   NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_volcano_deploy_build_job` (`job_build_id`, `execution_attempt`),
    UNIQUE INDEX `uidx_volcano_deploy_build_invocation` (`invocation_name`),
    INDEX `idx_volcano_deploy_build_pipeline` (`pipeline_build_id`),
    INDEX `idx_volcano_deploy_build_plugin` (`plugin_id`)
);
```

| 列 | 说明 |
| --- | --- |
| `plugin_id` | `volcano_deploy_config.id` |
| `job_build_id`、`execution_attempt` | 哪个部署 Job 的第几次尝试：建单时是 0，重试构建时是构建新的 `execution_attempt`。写入之后不变 |
| `pipeline_build_id` | 用来取制品快照、按构建查询部署结果 |
| `volcano_deploy_status` | 框架状态，含义和写法与 `text_plugin_build.text_plugin_status` 相同 |
| `phase`、`result` | Runner 自己的进度和结论，见 10.1 |
| `invocation_name` | 发送命令之前写入；`NULL` 表示还没有尝试发送 |
| `invocation_id` | `RunCommand` 返回的 ID |
| `release_id` | 目标机上的发布目录名 |
| `exit_code` | 命令的退出码；没有时为 `NULL` |
| `error_code`、`error_message` | Firefly 的错误码（见第 15 节）和一段不含敏感信息的说明 |
| `provider_error_code`、`provider_error_message` | 火山返回的错误码和消息：`RunCommand` 失败，或者直到放弃时查询仍然失败，是接口的错误；命令有结果时是结果里的 `ErrorCode` 和 `ErrorMessage`（8.7） |
| `provider_request_id` | `RunCommand` 那次调用的 RequestId，拿得到时才有 |
| `command_output` | 脱敏、截断之后的命令输出 |

- 制品信息不复制到这张表里：同一次构建的制品快照在 `artifact_trigger` 里，按
  `pipeline_build_id` 取。
- 表里不保存命令正文和预签名地址。
- 一个部署 Job 每次尝试一行，`execution_attempt` 最大的那一行是当前的。重试构建时插入新的
  一行，不重置旧的：上一次的 `invocation_name`、错误和输出要留着核对，上一次尝试的迟到写入
  也不会落到新的一行上（见 10.7）。
- 每一行只插入一次，之后只用按列的 `UPDATE` 语句修改（见 10.1）。

### 9.3 脚本

- `v1.sql` 增加这两张表，供新环境使用。
- 新增 `v5_volcano_deploy.sql`，供已有环境执行一次；写法与 `v4_artifact_trigger.sql`
  相同（只进不退，在外部记录校验和）。
- 原有的表不改。

## 10. 状态机、事务与同步等待

### 10.1 两个状态

部署记录上有两个状态，各管一件事：

| 列 | 取值 | 谁来写 |
| --- | --- | --- |
| `volcano_deploy_status` | `PENDING` → `RUNNING` → `SUCCESS` / `FAILURE` | 框架：建单和重试构建时插入 `PENDING`，之后由 `startPluginBuild()` 和 `updatePluginBuild()` 在消息事务里更新 |
| `phase` + `result` | `PENDING` → `DISPATCHING` → `INVOKED` → `FINISHED`，结论是 `SUCCESS` 或 `FAILURE` | 只有 Runner，在事务之外用各自提交的短事务写 |

`phase` 的含义：

| `phase` | 含义 |
| --- | --- |
| `PENDING` | 还没有尝试发送命令 |
| `DISPATCHING` | 即将或者正在调用 `RunCommand`，或者调用之后不知道结果；`invocation_name` 已经写入 |
| `INVOKED` | 命令已经发出，`invocation_id` 已经写入 |
| `FINISHED` | 结论已定，写在 `result` 里 |

`phase` 只向前走。Runner 的每一次写入都是带条件的 `UPDATE`，条件是它动手时看到的那个
`phase`，更新到 1 行才算成功：

| 转换 | 条件 | 同时写入 | 什么时候 |
| --- | --- | --- | --- |
| `PENDING → DISPATCHING`（认领） | `phase = 'PENDING'` | `invocation_name`、`release_id`、`dispatch_started_at` | 准备完成，即将发送 |
| `PENDING → FINISHED` | `phase = 'PENDING'` | 失败的结论、错误信息、`finished_at` | 准备失败，命令没有发送 |
| `DISPATCHING → INVOKED` | `phase = 'DISPATCHING'` | `invocation_id`、`invoked_at` | 拿到了 `InvocationId` |
| `DISPATCHING → FINISHED` | `phase = 'DISPATCHING'` | 失败的结论、错误信息、`finished_at` | `RunCommand` 被拒绝，或者不确定命令是否发出 |
| `INVOKED → FINISHED` | `phase = 'INVOKED'` | 结论、`exit_code`、错误信息、`command_output`、`finished_at` | 命令有了结果，或者期限内没有拿到结果 |
| 补写 `invocation_id` | `invocation_id = ''` | `invocation_id` | 手里有 `InvocationId`，但记录已经是 `FINISHED`（见 10.3） |

三条规则：

1. **没有更新到行，就重新读取记录，按新的 `phase` 回到 10.2 的第 1 步。** 这说明另一次执行
   已经把记录往前推了，或者自己上一次的写入其实已经提交，只是没有收到应答。`phase` 只向前
   走，所以这样的回头最多三次。条件不成立就不写，一次执行因此不会覆盖另一次执行写下的更
   靠后的状态：还在准备阶段的执行，不会把已经是 `INVOKED` 的记录改成"准备失败"。
2. **每一行只插入一次，之后只用按列的 `UPDATE` 语句修改，不通过实体的 `save()` 写回。**
   框架那一侧的 `startPluginBuild()` 和 `updatePluginBuild()` 也一样，只改
   `volcano_deploy_status` 这一列。`save()` 会把读到的整行写回去，可能把另一次执行刚写入
   的 `phase` 和 `invocation_name` 冲掉，"命令最多发送一次"就不成立了。
3. **框架状态只会被写成 Runner 已经写下的结论。**
   - `triggerPluginBuild()` 在 `completePluginExecution()` 的事务里执行。它要求部署记录
     已经是 `FINISHED`，并且 `result` 与传入的状态相同，否则抛出异常。
   - `updatePluginBuild()` 写终态时带着同样的条件：`phase = 'FINISHED'`，并且 `result`
     等于要写入的状态。更新不到行就返回 `false`。

第 3 条是为了接住 Runner 抛出异常的情况。`PluginExecutor` 把 `run()` 抛出的
`RuntimeException` 一律记成 `FAILURE`，而这时 Runner 可能还没有得出结论（线程被中断、
数据库暂时不可用），记录里的结论也可能不是 `FAILURE`（已经写下 `SUCCESS`，重新进入时读取
记录失败）。两种情况下 `triggerPluginBuild()` 都会抛出异常：事务回滚，不产生 Plugin 结果
消息，Job RUNNING 消息在 Inbox 里成为 `FAILURE`，Job 保持 `RUNNING`。人工重试这条消息
之后，Runner 从记录的当前状态接着处理（见 10.5）。这样部署记录的结论和 Job 的状态不会
对不上，命令还在执行的时候也不会把部署记成失败。

消息的 `lastError` 只说明部署没有得出与框架一致的结论，以及当时的 `phase` 和 `result`。
Runner 抛出的那个异常在服务的日志里（`PluginExecutor` 的 `Plugin run failed`）。

### 10.2 Runner 的流程

`VolcanoDeployRunner.run(execution)`，全程不在事务里：

1. **读取部署记录**，按 `phase` 分支：
   - `FINISHED`：直接返回记录里的 `result`，不做别的事；
   - `INVOKED`：转到第 5 步；
   - `DISPATCHING`：转到第 4 步；
   - `PENDING`：继续第 2 步。
2. **准备。** 任何一项失败都以"`PENDING → FINISHED`"结束，命令没有发送：
   - 没有配置凭据：`VOLCANO_NOT_CONFIGURED`；
   - 实例不在白名单里：`VOLCANO_INSTANCE_NOT_ALLOWED`；
   - 取制品快照（7.1）和下载地址（7.2）；
   - 生成 `invocation_name` 和 `release_id`，渲染命令（8.4、8.5）。命令的超时取配置里的
     `timeoutSeconds`，超过当前的 `max-timeout` 时取 `max-timeout`。
3. **发送。**
   - 认领：`PENDING → DISPATCHING`。没有更新到行时重新读取记录：如果记录是
     `DISPATCHING`，并且 `invocation_name` 就是这次执行生成的那个，说明认领其实已经成功，
     只是没有收到应答，继续发送；其他情况回到第 1 步。
   - 调用一次 `RunCommand`：
     - 返回了 `InvocationId`：`DISPATCHING → INVOKED`，转到第 5 步；
     - 没有被接受（`REJECTED`、`THROTTLED`）：以"`DISPATCHING → FINISHED`"结束，错误码是
       `VOLCANO_RUN_COMMAND_REJECTED`；
     - 结果未知（`UNKNOWN`）：转到第 4 步。
4. **查证命令是否已经发出**（见 10.3）。查到 `InvocationId` 就 `DISPATCHING → INVOKED`，
   转到第 5 步；否则以"`DISPATCHING → FINISHED`"结束，错误码是 `VOLCANO_DISPATCH_UNKNOWN`。
5. **等待结果**（见 10.4），以"`INVOKED → FINISHED`"结束。
6. **返回。** Runner 只在读到或者写下 `FINISHED` 之后返回，返回值就是记录里的 `result`。

补充：

- 第 2 步在认领之前完成，所以 `DISPATCHING` 只有一个含义：命令即将发出，或者已经发出。
  制品被覆盖、地址取不到这类失败，记录是从 `PENDING` 直接到 `FINISHED` 的。
- 只有完成认领的那一次执行会发送命令。别的执行即使也渲染了命令，认领不成就把它丢弃；从
  `DISPATCHING` 进入的执行不会渲染命令，想重发也发不了。
- **得不出结论时不写结论。** 下面这些情况 Runner 直接抛出异常，记录保持原样，由 10.1 的
  第 3 条规则接住：
  - 读写部署记录失败。每次读写重试 3 次，间隔 1 秒，仍然失败才算；
  - 线程被中断（见 10.5）。Runner 在每次等待之前和每次写结论之前检查线程的中断标志；
  - 记录是 `DISPATCHING` 或 `INVOKED`，而服务没有配置凭据，无法查证和等待；
  - 其他没有预料到的异常。
- Runner 的日志只记录部署记录 ID、实例 ID、`invocation_name`、`invocation_id`、RequestId
  和状态，不记录命令正文、地址和命令输出。

### 10.3 命令最多发送一次

`RunCommand` 的结果有三种，只有第三种需要查证：

| 情况 | 处理 |
| --- | --- |
| 返回了 `InvocationId` | 命令已经发出，记下 ID，开始等待 |
| 被拒绝或被限流 | 命令没有发出，部署失败，原因是火山的错误码 |
| 超时、网络错误、5xx | 不知道命令有没有发出 |

另外，Runner 再次进入时也可能看到一条停在 `DISPATCHING` 的记录：上一次执行在调用
`RunCommand` 的前后中断了（见 10.5）。

两种情况的查证办法相同，依据是事先写进部署记录的 `invocation_name`：

1. 如果记录不是这次执行认领的（记录里的 `invocation_name` 不是它生成的），先等认领的那
   一次把话说完：在 `dispatch_started_at` 之后的 `connect-timeout + read-timeout + 5 秒`
   之内，那次 `RunCommand` 可能还没有返回。这段时间里每隔 `poll-interval` 重读一次记录，
   记录变成 `INVOKED` 或 `FINISHED` 就按新的状态处理。自己刚发送过的那一次不需要等。
2. 调用 `DescribeInvocations`，按 `invocation_name` 查找，名称必须完全相同。
   - 查到：命令已经发出，记下 `InvocationId`，开始等待。
   - 没查到：每隔 `poll-interval` 再查，持续 `dispatch-lookup-window`（默认 30 秒），
     因为新的执行记录多久能查到没有核实。
   - 查询失败：不管是哪一类，在这段时间里都接着查。
   - 到时间仍然没有查到，或者查询仍然失败：以 `VOLCANO_DISPATCH_UNKNOWN` 结束，**不重发**。

`VOLCANO_DISPATCH_UNKNOWN` 的意思是"不确定命令有没有发出"。多数情况下命令没有发出，但不能
排除它稍后才出现。`invocation_name` 留在部署记录里，可以拿它到云助手里核对。

如果两次执行同时在处理同一条记录（见 10.5），它们的写入可能交错，这时按 10.1 的第 1 条
规则处理。两个例子：

- 一次执行已经以 `VOLCANO_DISPATCH_UNKNOWN` 结束，另一次的 `RunCommand` 随后返回了
  `InvocationId`。后者的"`DISPATCHING → INVOKED`"更新不到行，重新读取后看到 `FINISHED`：
  它把 `InvocationId` 补写进记录，然后返回已有的结论。结论不变，但记录上能看到命令实际上
  发出了。
- 两次执行都按名称查到了同一个 `InvocationId`。后写的那一次更新不到行，重新读取后看到
  `INVOKED`，接着等待同一条命令。

### 10.4 等待与期限

- 每隔 `poll-interval`（默认 3 秒）调用一次 `DescribeInvocationResults`，按 8.7 判定。
  还没有结果记录、状态是 `Pending` 或 `Running`、或者状态不认识时继续等待。
- 期限是 `dispatch_started_at + 命令的超时 + wait-grace`（`wait-grace` 默认 60 秒）。
  命令的超时是 `timeout_seconds` 和当前 `max-timeout` 里较小的那个，与发送时的算法相同。
  Bootstrap 通常赶在它之前自己结束（8.4），否则由云助手终止进程并返回 `Timeout`。
  `wait-grace` 留给命令下发的等待和轮询的间隔。Firefly 自己的期限只在命令迟迟没有开始，
  或者火山接口一直不可用时才会用到。
- 每次都是先查询、再看期限：恢复执行时即使期限早就过了，也会先查一次，命令已经结束就
  采用它的结果。
- 查询失败时继续轮询。被拒绝（`REJECTED`）时也不马上下结论：命令已经发出，这时放弃就再也不会
  去取它的结果了，而原因可能是暂时的，例如刚创建的作业还查不到。连续被拒绝
  `dispatch-lookup-window`（默认 30 秒）那么久，例如一直没有权限，才提前结束；中间只要有一次
  别的回答，就重新计时。
- 超过期限仍然没有结果，或者查询一直被拒绝：以 `VOLCANO_DEPLOY_RESULT_UNKNOWN` 结束。它的
  意思是"命令已经发出，但 Firefly 没有拿到结果"，命令可能还在执行，也可能已经成功。
  Firefly 不会去停止它。

### 10.5 中断后的恢复

本节说的是部署的结果还没有记到 Job 上、构建停在 `RUNNING` 时怎样接着处理，属于同一次
尝试。部署已经失败、构建是 `FAILURE` 时要重试构建，见 10.7。

Runner 再次进入，都是因为 Job RUNNING 消息被重新处理：`MessageCenter.startJob()` 发现
Job 已经是同一次尝试的 `RUNNING`，会再次调用 `startPluginBuild()` 并重新运行 Plugin。
Inbox 没有自动重试，所以每一次都是人工触发的。有三种起因：

| 起因 | 消息的状态 |
| --- | --- |
| 部署进行中服务重启 | 停在 `PROCESSING` |
| `run()` 已经返回，随后的 `completePluginExecution()` 失败 | `FAILURE` |
| Runner 没有得出结论就抛出了异常，`triggerPluginBuild()` 拒绝记录结果（10.1） | `FAILURE` |

再次进入时按 10.2 第 1 步的分支处理，都不会重新发送命令：

| 再次进入时的 `phase` | 处理 |
| --- | --- |
| `PENDING` | 上一次还没有认领，正常执行 |
| `DISPATCHING` | 查证（10.3） |
| `INVOKED` | 用记录里的 `invocation_id` 接着等待；云助手的执行记录保留 60 天 |
| `FINISHED` | 返回已有的结论 |

**消息是 `FAILURE` 时**，原因在服务的日志里（`Plugin run failed`，见 10.1），消息的
`lastError` 里有部署记录的 ID 和状态。排除原因之后用
`POST /admin/kafka-messages/JOB/{messageUUID}/retry` 重试。

**服务重启之后。** 部署进行中重启流水线服务（`MessageListener` 关闭时最多等待 30 秒，不会
中断正在运行的 Plugin），目标机上的命令不受影响，但 Firefly 不再等待它：Job RUNNING 消息
停在 `PROCESSING`，Job 一直是 `RUNNING`。恢复的步骤：

1. 用 `GET /admin/kafka-messages/JOB?status=PROCESSING` 找到这条消息和它的 `processorID`。
   `PROCESSING` 也是正在进行的部署的正常状态（最长约 9 分钟），所以只处理
   `processingStartedAt` 早于这次重启的消息；
2. 用 `POST /admin/kafka-messages/JOB/{messageUUID}/reset-processing?processorID=…` 把它
   改成 `FAILURE`；
3. 用 `POST /admin/kafka-messages/JOB/{messageUUID}/retry` 重新处理。Runner 会接着等待
   原来的那条命令，不会再发一次。

处理名额全部占满时停止服务，还要多看一种消息。监听线程先把消息存进 Inbox、向 Kafka 确认，
再等处理名额（10.6）；这时停止服务，还在等名额的消息停在 `ARCHIVED`，Kafka 不会再投递，构建
也停在 `RUNNING`。启动之后用 `GET /admin/kafka-messages/{category}?status=ARCHIVED` 查一遍
四类消息（`PIPELINE`、`STAGE`、`JOB`、`PLUGIN`），直接用重试接口处理，不需要先重置。

如果部署恰好在关闭时等待的 30 秒之内结束，结论会正常写进部署记录，Job 也会完成，没有消息
需要重试。但是通知下一步的 Outbox 事件已经发不出去（发布事件的线程池和 Kafka 生产者先于
`MessageListener` 关闭），它停在 `PENDING`，构建也停在 `RUNNING`。启动之后用
`GET /admin/outbox-events?status=PENDING` 找到它，再用
`POST /admin/outbox-events/{outboxID}/publish` 发布一次，构建就会继续。

重试消息的接口有两个特点：

- 它在处理请求的线程上同步执行整个处理过程，所以这次调用要到部署结束才返回，最长约
  9 分钟。调用方或者中间的代理先超时，不影响服务端继续处理。这样运行的 Runner 不占用
  `MessageListener` 的处理名额。
- 这期间服务如果又被停止，Web 容器会中断这个线程。Runner 不写结论（10.2），消息成为
  `FAILURE`，或者停在 `PROCESSING`。服务启动之后按上面的办法再重试一次。

如果重置并重试了一条仍然有执行在处理的消息，会有两次执行同时处理同一条部署记录。条件
更新保证命令只发送一次，部署记录里只保留先写下的那个结论。原来那次执行的结果在
`completePluginExecution()` 处被丢弃；框架只接受新的那一次提交的结果，而它返回的也是
记录里的那个结论。

### 10.6 对处理名额的占用

`MessageListener` 的四个监听器共用一个 24 个名额的信号量，每条新消息在监听线程里取得
名额之后才交给虚拟线程处理。一次部署从开始到结束占着一个名额。

- 默认配置下，一次部署最长占用约 9 分钟：发送之前的准备通常只要几秒（其中向制品库服务取
  下载地址的调用最长 13 秒），之后最多等待 `max-timeout + wait-grace`（480 + 60 秒），
  最后一次查询最长 20 秒。
- 启动时校验这个上限：`max-timeout + wait-grace`，加上一次火山调用的最长时间
  （`ecs.connect-timeout + ecs.read-timeout`）、取下载地址的最长时间（制品库客户端的
  `connect-timeout + read-timeout`）和 10 秒的余量，不能超过 Kafka 的
  `max.poll.interval.ms`（目前 600 秒）。默认配置下是 480 + 60 + 20 + 13 + 10 = 583 秒。
  这样即使 24 个名额都被部署占着，监听线程等到一个名额的时间也不会超过一次 poll 的间隔。
  它不是完整的保证：同一批消息里有很多条要等名额时，仍然可能超过。
- 同时进行的部署达到 24 个时，所有流水线的消息处理都会停下来，直到有部署结束。第一版
  不处理这种情况（见 20.2）。
- 通过重试消息恢复的部署在处理请求的线程上运行，不占用名额（见 10.5）。重试构建之后的
  部署走消息流，与第一次执行一样占用一个名额。

### 10.7 重试构建

重试构建开始新的一次尝试，与 10.5 的重试消息是两回事：

| | 重试消息（10.5） | 重试构建 |
| --- | --- | --- |
| 接口 | `POST /admin/kafka-messages/JOB/{messageUUID}/retry` | `POST /pipeline-builds/{pipelineBuildID}/retry` |
| 什么时候用 | 部署的结果还没有记到 Job 上，构建停在 `RUNNING` | 部署已经失败，构建是 `FAILURE` |
| 部署记录 | 接着用原来的那一条 | 插入新的一条 |
| 命令 | 不重发 | 发送一条新的 |
| 接口什么时候返回 | 部署结束之后 | 立即；部署在消息流里进行 |

`retryPipeline()` 在一个事务里完成下面几步，只有第 3 步需要改动：

1. 构建从 `FAILURE` 改成 `RUNNING`，`execution_attempt` 加 1。这是带条件的更新：同时来几个
   重试请求时只有一个成功，其余的返回 `409`。
2. 没有成功的 Stage 和 Job 改回 `PENDING`，写入新的 `execution_attempt`；已经成功的不动。
3. 对每个改回 `PENDING` 的 Job，调用它的 Plugin 的 `prepareRetry()`（见第 11 节）。部署
   Job 在这里插入一条新的部署记录：`execution_attempt` 是新的值，两个状态都是 `PENDING`，
   `plugin_id` 和 `pipeline_build_id` 与上一条相同。
4. 写入第一个要执行的 Stage 的消息。

事务提交之后，部署 Job 与第一次执行时一样，走 10.2 的完整流程。

两次尝试互不影响：

- 构建成为 `FAILURE` 时已经没有 Job 在运行，所以上一条部署记录要么是 `FINISHED`，要么是
  `PENDING`（那一次没有轮到它）。`prepareRetry()` 仍然核对一遍，看到 `DISPATCHING` 或
  `INVOKED` 就抛出异常，整个重试回滚。
- Runner 按部署记录的 ID 读写。上一次尝试即使还有没退出的执行（见 10.5 的最后一段），它改
  的也是旧的那一条。
- 上一次尝试的消息带着旧的 `executionAttempt`，按现有的规则改不了新一次尝试的状态。

上一次的命令却可能还在。上一次以 `VOLCANO_DISPATCH_UNKNOWN`、`VOLCANO_DEPLOY_RESULT_UNKNOWN`
或 `VOLCANO_DEPLOY_COMMAND_TIMEOUT` 结束时，命令可能还在云助手里排队，部署脚本也可能还在
目标机上执行。重试不查证、不等待，也不停止它：

- 它还在执行：新的命令拿不到部署锁，这次尝试以 `VOLCANO_DEPLOY_LOCKED` 失败，过一会儿再
  重试。
- 它比新的命令晚开始：撞上时它自己拿不到锁，直接退出；错开时同一个制品会再部署一遍。它的
  下载地址过期之后（默认 10 分钟）就不会了，那时它会下载失败，`current` 不变。

重试之前先看上一次失败的原因：

| 上一次失败的原因 | 怎么做 |
| --- | --- |
| 制品：`ARTIFACT_OVERWRITTEN`、`VOLCANO_DEPLOY_ARTIFACT_MISSING` | 重试没有用，制品快照不会变。重新执行流水线 |
| 流水线配置：部署脚本有错、`timeoutSeconds` 太短、实例填错 | 重试没有用，流水线配置不能修改。新建流水线 |
| 结果未知：`VOLCANO_DISPATCH_UNKNOWN`、`VOLCANO_DEPLOY_RESULT_UNKNOWN` | 可以直接重试，代价是部署脚本可能多执行一次。想先确认，就拿部署记录里的 `invocation_name` 到云助手核对 |
| `VOLCANO_DEPLOY_LOCKED` | 等目标机上正在进行的部署结束 |
| 其他，例如目标机缺少命令、磁盘满、应用启动失败 | 排除原因之后重试 |

## 11. Plugin 接入

对现有代码的改动：

1. `PluginType` 增加 `VOLCANO_DEPLOY`。
2. `IPluginConfig` 增加一个事务外的校验步骤，默认什么都不做，`TEXT` 不受影响：

   ```java
   default void validateBeforeCreate(JsonNode pluginRaw, PipelineConfigRequest request) {
   }
   ```

3. 新增 `PluginConfigPreparer`：遍历请求里的每个 Job，调用对应 Plugin 的
   `validateBeforeCreate()`。`PipelineConfigController` 在
   `triggerOriginPreparer.validateBeforeCreate(request)` 之后、`createPipeline(request)`
   之前调用它。`createPipeline()` 是事务方法，校验里有远程调用，所以放在它外面；现有的
   代码也没有把 `IllegalArgumentException` 转成 `400` 的全局处理。

   现有的请求校验到不了 Job 这一层：`StageConfigRequest.jobConfigs` 上的 `@Valid` 不会
   级联到内层的列表，`JobConfigRequest` 上的 `@NotNull` 实际不生效。所以这里要自己处理
   空值：`pluginType` 为空的 Job 跳过，这样的请求和今天一样在创建事务里失败；`pluginRaw`
   为空或者不是 JSON 对象时，由 `VolcanoDeployPluginConfig` 按
   `400 VOLCANO_DEPLOY_CONFIG_INVALID` 拒绝。本文不改动这个校验本身。
4. `JobBuildContext` 增加 `pipelineBuildID`，`buildPipeline()` 建单时填上。`TEXT` 不用它。
5. `IPluginBuild` 增加重试构建时的准备，由每种 Plugin 自己实现，没有默认实现：

   ```java
   /**
    * 在 retryPipeline() 的事务里，为这个 Job 的新一次尝试准备 Plugin 构建。调用时这个 Job
    * 没有成功，也没有在运行。不能调用远程接口。
    */
   void prepareRetry(Long jobBuildID, Integer executionAttempt);
   ```

   `retryPipeline()` 现在直接用 `ITextPluginBuildDao` 重置 `TEXT` 的记录，不认识别的 Plugin，
   含部署 Job 的构建重试之后会在 `startPluginBuild()` 处失败。改成按 Job 配置里的
   `pluginType` 取得对应的 `IPluginBuild` 再调用 `prepareRetry()`，取法与
   `MessageCenter.startJob()` 相同。`TEXT` 的实现就是现在的那几行重置，移到
   `TextPluginBuildServiceImpl`，行为不变。
6. `application.yaml` 增加 `firefly.volcano.*`，`spring.config.import` 增加
   `optional:file:./firefly-volcano-secret.yaml`；`.gitignore` 增加
   `firefly-volcano-secret.yaml`；仓库根目录增加 `firefly-volcano-secret.example.yaml`。
7. `v1.sql` 和 `v5_volcano_deploy.sql`（见 9.3）；`firefly-app/pom.xml` 增加 SDK 依赖
   （见 4.2）。
8. `ArtifactDeliveryService` 的类注释还写着"按 `job_build → stage_build → pipeline_build`
   取得 `pipelineBuildID`"，改成与 7.1 一致。
9. 两个现有的测试类要跟着改：
   - `PipelineConfigControllerTests` 用 `@InjectMocks` 构造被测对象，要补上
     `PluginConfigPreparer`，否则对应的字段是空的；
   - `PipelineBuildRetryTests` 直接核对 `TextPluginBuild` 的字段，改成核对 `prepareRetry()`
     的调用；重置本身的测试移到 `TextPluginBuildServiceImplTests`。

`MessageCenter`、`PluginExecutor`、`KafkaMessageProcessingCoordinator` 和消息类型都不改。

三个实现类：

**`VolcanoDeployPluginConfig`（`IPluginConfig`）**

- 类上不加 `@Transactional`。`TextPluginConfigImpl` 是加在类上的，这里不能照搬：
  `validateBeforeCreate()` 里有远程调用，必须在事务之外。只有 `savePlugin()` 和
  `getPlugin()` 使用事务。
- `validateBeforeCreate()` 依次检查，前一项不通过就不做后一项：
  1. 已经配置凭据：`503 VOLCANO_NOT_CONFIGURED`；
  2. `pluginRaw` 的字段（8.3）：`400 VOLCANO_DEPLOY_CONFIG_INVALID`；
  3. 请求的 `triggerOrigin` 必须是 `ARTIFACT`：`400 VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID`；
  4. 实例白名单和 `DescribeCloudAssistantStatus`（8.2）。
- `savePlugin()` 在创建事务里再解析一次 `pluginRaw`，写入 `volcano_deploy_config`，不做
  远程调用。
- `getPlugin()` 返回 `VolcanoDeployPluginDto`（`AbstractPluginDto` 的子类），字段是
  `jobConfigID`、`instanceId`、`appName`、`deployScript`、`runAs` 和 `timeoutSeconds`。
  `GET /pipeline` 返回的 `pluginRaw` 是这个对象序列化的结果，不是 `job_config.plugin_raw`
  的原文，所以其中的 `runAs` 和 `timeoutSeconds` 是补上默认值之后的值。序列化它的是一个
  没有注册任何模块的 `ObjectMapper`，所以这个 DTO 里不能有 `java.time` 类型的字段。

**`VolcanoDeployPluginBuild`（`IPluginBuild`）**

| 方法 | 做法 |
| --- | --- |
| `savePluginBuild()` | 插入部署记录：`volcano_deploy_status = PENDING`、`phase = PENDING`，带上 `pipeline_build_id`。不读取制品快照：这时 `artifact_trigger` 还没有写入 |
| `getPluginBuildIDByJobBuildID()` | 返回这个 Job 当前的部署记录的 ID，也就是 `execution_attempt` 最大的那一条 |
| `startPluginBuild()` | 要求在调用方的事务里；把 `volcano_deploy_status` 改成 `RUNNING`，对同一次尝试重复调用也成功；不调用任何远程接口 |
| `updatePluginBuild()` | 把 `volcano_deploy_status` 改成终态，条件是部署记录已经是 `FINISHED` 并且 `result` 相同（10.1）；更新不到行时返回 `false` |
| `triggerPluginBuild()` | 先核对部署记录已经是 `FINISHED` 并且 `result` 与传入的状态相同，不是就抛出 `IllegalStateException`（10.1）；然后与 `TEXT` 相同，组装 `TriggerPluginMessage` |
| `prepareRetry()` | 读取当前的部署记录，`phase` 不是 `PENDING` 或 `FINISHED` 时抛出 `IllegalStateException`；插入新的一次尝试的记录（10.7） |

这些方法对部署记录的修改都是按列的 `UPDATE`（10.1）。

**`VolcanoDeployRunner`（`IPluginRunner`）**

- 流程见 10.2。类上不加 `@Transactional`。
- 它只在部署记录已经是 `FINISHED` 时返回，返回值与记录里的 `result` 一致；得不出结论时
  抛出异常。

## 12. API

### 12.1 创建流水线

`POST /create/pipeline`，接口不变。一个完整的例子：

```json
{
  "uuid": "<64 个字符>",
  "name": "deploy-order-service",
  "triggerModel": "MANUAL",
  "triggerMatch": "ACCURATE",
  "triggerOrigin": "ARTIFACT",
  "originInfo": {
    "repositoryId": "<制品库 public_id>",
    "uploadName": "order-service"
  },
  "stageConfigs": [{
    "uuid": "<64 个字符>",
    "name": "deploy-stage",
    "jobConfigs": [[{
      "uuid": "<64 个字符>",
      "name": "deploy-to-ecs",
      "pluginType": "VOLCANO_DEPLOY",
      "pluginRaw": {
        "instanceId": "i-ycexample0000000000",
        "appName": "order-service",
        "deployScript": "systemctl restart order-service\n"
      }
    }]]
  }]
}
```

校验的顺序：请求体本身的校验 → 触发源（制品库文档 9.2）→ 各个 Job 的 Plugin 配置（见
第 11 节）。全部通过之后才开始创建事务。请求体本身的校验目前到不了 Job 这一层，见第 11 节
的第 3 条。

### 12.2 执行和重试

- `POST /manual_trigger/pipeline` 不变，`triggerInput` 里选择制品（制品库文档 9.4）。
- `POST /pipeline-builds/{pipelineBuildID}/retry` 不变，含部署 Job 的构建也可以重试（见
  10.7）。构建不是 `FAILURE` 时返回 `409`。重试的事务提交之后就返回，不等部署结束，响应是
  构建的 ID 和新的 `executionAttempt`。

### 12.3 查询部署结果

```http
GET /pipeline-builds/{pipelineBuildID}/deployments
```

路径与现有的 `POST /pipeline-builds/{pipelineBuildID}/retry` 在同一个前缀下。

```json
{
  "pipelineBuildId": 5001,
  "pipelineBuildStatus": "FAILURE",
  "executionAttempt": 0,
  "artifact": {
    "repositoryName": "backend-release",
    "artifactName": "order-service-1.8.2.jar",
    "version": "1.8.2",
    "snapshot": false,
    "sizeBytes": 48211736,
    "sha256": "<64 个十六进制字符>"
  },
  "deployments": [
    {
      "jobBuildId": 7003,
      "jobName": "deploy-to-ecs",
      "executionAttempt": 0,
      "instanceId": "i-ycexample0000000000",
      "appName": "order-service",
      "phase": "FINISHED",
      "result": "FAILURE",
      "errorCode": "VOLCANO_DEPLOY_SCRIPT_FAILED",
      "errorMessage": "deploy script exited with 3",
      "exitCode": 3,
      "providerErrorCode": "",
      "providerErrorMessage": "",
      "providerRequestId": "<RunCommand 的 RequestId>",
      "invocationName": "firefly-5f0c2b7e9a1d4c3e8b6a7d2f1e0c9b8a",
      "invocationId": "ivk-example",
      "releaseId": "20261216081000-12",
      "output": "…",
      "dispatchStartedAt": "2026-12-16T08:10:00Z",
      "finishedAt": "2026-12-16T08:10:42Z",
      "timeoutSeconds": 300
    }
  ]
}
```

- 这次构建没有部署记录时（构建不存在，或者流水线里没有部署 Job），返回
  `404 VOLCANO_DEPLOYMENT_NOT_FOUND`。
- 每个部署 Job 每次尝试一条，按 `jobBuildId` 从小到大、`executionAttempt` 从大到小排列，
  所以每个 Job 的第一条是当前的。旧的尝试里 `phase` 是 `PENDING`，说明那一次没有轮到它。
- 顶层的 `executionAttempt` 是构建当前的尝试。已经成功的部署不再产生新的记录，所以它的
  `executionAttempt` 可能比顶层的小。
- `result` 在 `phase` 不是 `FINISHED` 时为空字符串。
- `providerErrorCode`、`providerErrorMessage` 和 `providerRequestId` 是火山返回的原始信息
  （9.2），没有时为空字符串。`RunCommand` 被拒绝时，原因就在这里。
- `output` 是脱敏、截断之后的命令输出（8.7）。
- `timeoutSeconds` 是这个部署 Job 配置的超时（`volcano_deploy_config.timeout_seconds`），控制台
  用它判断一次正在进行的部署是不是已经超时。
- 响应里没有部署脚本、命令正文和预签名地址。
- 只读数据库，不调用火山接口。

同样的部署记录（字段和顺序都相同）也嵌在执行详情 `GET /pipeline-builds/{pipelineBuildID}` 的
`deployments` 里；在那里，没有部署 Job 的构建得到的是空数组，不是 404。

### 12.4 错误响应

与制品功能相同：

```json
{
  "code": "VOLCANO_INSTANCE_NOT_FOUND",
  "message": "Instance was not found in region cn-beijing: i-ycexample0000000000",
  "timestamp": "2026-12-16T08:00:00Z"
}
```

消息里不出现 AK/SK、命令正文和预签名地址。

## 13. 配置项

`firefly-app` 的 `application.yaml` 增加下面的内容。这些值直接写在文件里，不引用环境
变量，与 `firefly.artifact.*` 的做法相同。

```yaml
firefly:
  volcano:
    region: cn-beijing
    ecs:
      endpoint: ""
      connect-timeout: 5s
      read-timeout: 15s
    deploy:
      root-dir: /opt/firefly
      allowed-instance-ids: []
      default-timeout: 300s
      max-timeout: 480s
      wait-grace: 60s
      poll-interval: 3s
      dispatch-lookup-window: 30s
      max-script-bytes: 2048
      keep-releases: 5
```

| 配置项 | 说明 |
| --- | --- |
| `region` | 目标实例所在的地域，也决定 OpenAPI 的域名 |
| `ecs.endpoint` | 留空时使用 `ecs.<region>.volcengineapi.com`；需要走其他域名时填写，格式是 `host` 或 `host:port`，一律用 HTTPS 访问 |
| `ecs.connect-timeout`、`ecs.read-timeout` | 调用火山 OpenAPI 的超时 |
| `deploy.root-dir` | 目标机上的根目录；绝对路径，只能有字母、数字和 `._/-`，不能是 `/`，不能有 `.` 和 `..` 这样的一级，不超过 128 个字符 |
| `deploy.allowed-instance-ids` | 允许部署的实例 ID；为空表示不限制 |
| `deploy.default-timeout` | `timeoutSeconds` 的默认值 |
| `deploy.max-timeout` | `timeoutSeconds` 的上限 |
| `deploy.wait-grace` | 命令超时之外，Firefly 再多等的时间（10.4） |
| `deploy.poll-interval` | 查询结果的间隔，不小于 1 秒 |
| `deploy.dispatch-lookup-window` | 不确定命令是否发出时，按名称查找的持续时间（10.3）；查询结果连续被拒绝这么久时，提前放弃（10.4） |
| `deploy.max-script-bytes` | 部署脚本的大小上限（8.3、8.5） |
| `deploy.keep-releases` | 目标机上保留的发布个数，1 到 100 之间 |

启动时的校验（只在配置了凭据时进行，见第 6 节）：

- `firefly.volcano` 下面没有不认识的配置项。Spring 默认忽略它们，`allowed-instance-ids` 写错
  名字或者放错层级时，就成了不限制实例，而且没有人会发现。报错里只有名字，没有值：写错名字的
  也可能是密钥；
- `region` 不能为空；各个时间都是正数；
- `30s ≤ default-timeout ≤ max-timeout ≤ 86400s`（上限是 `RunCommand` 的要求）；
- `max-timeout + wait-grace + ecs.connect-timeout + ecs.read-timeout`，加上制品库客户端的
  `firefly.artifact.service.connect-timeout + read-timeout` 和 10 秒，不超过
  `spring.kafka.consumer.properties.max.poll.interval.ms`（10.6）。查证命令是否发出的那一段
  同样占着名额：`dispatch-lookup-window` 加上一次火山调用的时间比 `max-timeout + wait-grace`
  长时，按它计算；
- `max-script-bytes` 大小的部署脚本按 8.5 试算放得下；
- `root-dir`、`allowed-instance-ids`、`keep-releases` 符合上表的要求。

凭据在 `firefly-volcano-secret.yaml` 里（见第 6 节）。

与部署有关、但不在这里的配置：预签名地址的有效期和 TOS 的域名属于制品库服务
（`firefly.artifact.download.presign-ttl`、`firefly.artifact.tos.endpoint`）。

## 14. IAM 最小权限

配置文件里的那套凭据需要这些权限：

```text
ecs:RunCommand
ecs:DescribeInvocations
ecs:DescribeInvocationResults
ecs:DescribeCloudAssistantStatus
```

- `DescribeCloudAssistantStatus` 只在创建流水线时使用；`DescribeInvocations` 只在不确定
  命令是否发出时使用。
- 动作名按火山文档里 `ecs:<接口名>` 的写法给出，授权之后要实际调用一次确认。
- 不需要任何 TOS 权限，也不需要创建、修改、删除实例和自定义命令的权限。
- 使用单独的子账号，不要使用主账号的密钥。
- 有 `ecs:RunCommand` 的凭据可以在它够得着的每一台实例上以 `root` 执行任意命令。能不能
  把它限制到指定的实例或项目，**没有核实**，上线前需要在访问控制里确认；在此之前至少
  配置 `allowed-instance-ids`。

## 15. 错误码

接口返回的：

| 错误码 | HTTP | 含义 |
| --- | --- | --- |
| `VOLCANO_DEPLOY_CONFIG_INVALID` | 400 | `pluginRaw` 不合法 |
| `VOLCANO_DEPLOY_TRIGGER_ORIGIN_INVALID` | 400 | 流水线里有部署 Job，但触发源不是 `ARTIFACT` |
| `VOLCANO_INSTANCE_NOT_ALLOWED` | 400 | 实例不在白名单里 |
| `VOLCANO_INSTANCE_NOT_FOUND` | 400 | 在配置的地域里查不到这台实例的云助手信息 |
| `VOLCANO_INSTANCE_NOT_SUPPORTED` | 400 | 实例不是 Linux |
| `VOLCANO_AGENT_NOT_RUNNING` | 409 | 实例上的云助手 Agent 不是 `Running` |
| `VOLCANO_DEPLOYMENT_NOT_FOUND` | 404 | 这次构建没有部署记录 |
| `VOLCANO_API_FAILED` | 502 | 调用火山 OpenAPI 失败 |
| `VOLCANO_NOT_CONFIGURED` | 503 | 没有配置 ECS 凭据 |

记在部署记录里的（`error_code`）：

| 错误码 | 命令是否发出 | 含义 |
| --- | --- | --- |
| `VOLCANO_NOT_CONFIGURED` | 否 | 没有配置 ECS 凭据 |
| `VOLCANO_INSTANCE_NOT_ALLOWED` | 否 | 实例已经不在白名单里 |
| `VOLCANO_DEPLOY_ARTIFACT_MISSING` | 否 | 这次构建没有制品快照 |
| `ARTIFACT_*` | 否 | 取下载地址失败，错误码来自制品库服务（制品库文档第 14 节） |
| `VOLCANO_COMMAND_INVALID` | 否 | 下载地址、请求头或制品快照里有不能渲染的内容（8.4） |
| `VOLCANO_COMMAND_TOO_LARGE` | 否 | 命令超过大小上限 |
| `VOLCANO_RUN_COMMAND_REJECTED` | 否 | `RunCommand` 被拒绝，原因见 `provider_error_code` |
| `VOLCANO_DISPATCH_UNKNOWN` | 不确定 | 不确定命令有没有发出，没有重发 |
| `VOLCANO_DEPLOY_RESULT_UNKNOWN` | 是 | 命令已经发出，但期限内没有拿到结果 |
| `VOLCANO_DEPLOY_DELIVERY_TIMEOUT` | 是 | 命令没有送达实例 |
| `VOLCANO_DEPLOY_COMMAND_TIMEOUT` | 是 | 在 `timeoutSeconds` 之内没有部署完：部署脚本到了时间上限，或者整条命令被云助手终止 |
| `VOLCANO_DEPLOY_COMMAND_FAILED` | 是 | 命令失败，没有可用的退出码 |
| `VOLCANO_DEPLOY_LOCKED` | 是 | 目标机上同一个应用已有部署在进行，包括上一次尝试留下的 |
| `VOLCANO_DEPLOY_TOOL_MISSING` | 是 | 目标机缺少必需的命令 |
| `VOLCANO_DEPLOY_DOWNLOAD_FAILED` | 是 | 目标机下载制品失败 |
| `VOLCANO_DEPLOY_VERIFY_FAILED` | 是 | 下载的内容与制品快照不一致 |
| `VOLCANO_DEPLOY_PREPARE_FAILED` | 是 | 目标机上创建目录、解压、放置或切换失败 |
| `VOLCANO_DEPLOY_SCRIPT_FAILED` | 是 | 部署脚本返回了非 0 的退出码 |

- 部署失败时 Job 是 `FAILURE`，流水线随之失败，可以重试构建；哪些失败重试有用见 10.7。
- `VOLCANO_DISPATCH_UNKNOWN` 和 `VOLCANO_DEPLOY_RESULT_UNKNOWN` 这两种，流水线是失败的，但
  目标机上可能已经部署成功，需要人工核对。
- "命令是否发出"为"否"的失败，目标机没有任何变化。
- Runner 得不出结论时（10.2）没有错误码：部署记录保持原样，Job 保持 `RUNNING`，Job
  RUNNING 消息成为 `FAILURE`，原因在服务的日志里（10.5）。

## 16. 测试

### 16.1 单元测试

- `VolcanoDeployConfigParser`：每个字段的合法值和非法值、默认值、未知字段、`\r\n` 的
  处理、脚本大小的边界。
- `BootstrapRenderer`：每种处理方式的渲染结果；字符串都以 Base64 出现，渲染结果里没有
  原样的部署脚本和地址；`curl` 配置里引号和反斜杠的转义；控制字符被拒绝；不合法的
  SHA-256、大小和目标文件名被拒绝；大小的试算和上限；`toString()` 不输出内容。
- `OutputSanitizer`：Base64 解码、非法字节、查询串脱敏、截断。
- 结果判定（8.7）：每一行，以及"状态是 `Success` 但退出码非 0"。
- `VolcanoProperties`：第 6 节的三种情况和第 13 节的每一条校验；拒绝不认识的配置项时，报错和
  日志里没有它的值。
- `VolcanoDeployRunner`（`VolcanoEcsClient` 和 `ArtifactDeliveryService` 用假实现，时间
  可控）：
  - 正常部署成功、部署脚本失败、命令超时；
  - 取下载地址失败时不认领、不发送；
  - `RunCommand` 被拒绝；
  - `RunCommand` 结果未知：按名称查到、一直查不到、查询一直被拒绝；
  - 以 `DISPATCHING`、`INVOKED`、`FINISHED` 再次进入，都不调用 `RunCommand`；
  - 两次执行并发时 `RunCommand` 只被调用一次；
  - 认领的应答丢失：凭 `invocation_name` 认出是自己认领的，`RunCommand` 仍然只调用一次；
  - 准备失败时记录已经被另一次执行推进：不覆盖，改按新的状态处理；
  - 线程被中断、读写记录失败、`INVOKED` 的记录遇上没有凭据：不写结论，抛出异常；
  - `timeout_seconds` 超过当前的 `max-timeout` 时，按 `max-timeout` 发送和计算期限；
  - 查询失败时继续轮询，超过期限以 `VOLCANO_DEPLOY_RESULT_UNKNOWN` 结束；连续被拒绝时提前
    结束，中间有一次别的回答就重新计时；
  - 期限已过时仍然先查询一次。
- `SdkVolcanoEcsClient`：把 SDK 的 `ApiException` 分成 `REJECTED`、`THROTTLED` 和
  `UNKNOWN`；`findInvocationIdByName` 只接受完全相同的名称。

### 16.2 集成测试

使用现有的 `@FireflyIntegrationTest`（MySQL Testcontainers），`VolcanoEcsClient` 和制品库
服务用假实现：

- 创建流水线：配置非法（包括 `pluginRaw` 为空）、触发源不是 `ARTIFACT`、没有凭据、实例
  不在白名单、实例查不到、Agent 不在线，各返回对应的错误码，并且不留下任何流水线记录。
- `GET /pipeline` 能返回含部署 Job 的流水线，`pluginRaw` 里是 `VolcanoDeployPluginDto`
  的字段。
- 建单：部署 Job 得到一条 `PENDING` 的部署记录，`pipeline_build_id` 正确。
- 完整的消息流：部署成功时 Job、Stage、Pipeline 依次成功；部署失败时依次失败。
- 条件更新：同一条记录的两次认领只有一次成功；每个转换只在它要求的 `phase` 下生效；
  `FINISHED` 之后不能再改结论；框架一侧的更新不会改动 `phase` 和 `invocation_name`。
- Runner 抛出异常而记录没有结论，或者记录里的结论与框架要记录的状态不同：
  `triggerPluginBuild()` 抛出异常，Job RUNNING 消息成为 `FAILURE`，Job 保持 `RUNNING`；
  重试这条消息之后，Job 的状态与部署记录一致。
- `updatePluginBuild()` 只在部署记录是 `FINISHED` 并且 `result` 相同时更新。
- 重试构建：
  - 部署失败之后重试：多出一条 `execution_attempt = 1` 的部署记录，旧的记录不变；
    `RunCommand` 再被调用一次，用的是新的 `invocation_name` 和同一份制品快照；部署成功之后
    Job、Stage、Pipeline 依次成功；
  - 部署成功、别的 Job 失败之后重试：不新增部署记录，不发送命令；
  - 上一次没有轮到部署 Job：重试之后照常部署；
  - 上一次以 `VOLCANO_DISPATCH_UNKNOWN` 或 `VOLCANO_DEPLOY_RESULT_UNKNOWN` 失败：直接发送
    新的命令，不查询上一次的命令；
  - 所选的 SNAPSHOT 已经被覆盖：重试仍然以 `ARTIFACT_OVERWRITTEN` 失败；
  - 当前的部署记录是 `DISPATCHING` 或 `INVOKED`：重试整体回滚，构建仍然是 `FAILURE`；
  - 重试之后再写旧的部署记录，或者重新处理旧的 Job 消息：新的记录不受影响；
  - 同时重试两次：只有一次成功，只多出一条部署记录；
  - 只有 `TEXT` Job 的构建照常重试，行为与现在相同。
- 查询部署结果的接口；响应和日志里没有预签名地址。
- 没有凭据时应用可以启动，原有的测试不受影响。

### 16.3 脚本测试

Bootstrap 需要 Linux 的工具（`flock`、GNU `mv -T`），不能在 macOS 上直接执行。用
Testcontainers 在一个 Linux 容器里执行渲染之后的脚本，制品由测试里起的 HTTP 服务提供。镜像
用 `buildpack-deps:bookworm`（Debian 12），它自带 Bootstrap 需要的全部命令。

场景：

- `FILE`（权限 `644`）、没有扩展名的二进制（权限 `755`）、`TAR_GZ`（属主是执行用户，套用
  umask，没有 setuid）、`ZIP`（包括有同名条目的）；
- 缺少命令（202）、锁被占用（201）、下载返回 `301`、`403` 和 `412`（203）、大小不一致和
  SHA-256 不一致（204）、根目录不可写和 `current` 是一个真实目录（205）、同一个发布 ID 再次
  执行（205）；
- 部署脚本失败：`current` 指回上一个发布，没有人读输出时也一样；第一次部署时没有
  `current`；部署脚本以保留的退出码退出（210）；
- 刚切换完就收到 SIGTERM：`current` 指向的发布目录还在；
- 保留个数：多次部署之后只剩最近的几个发布和日志；
- 部署脚本启动的后台进程不拖住 Bootstrap，也不占着锁；
- Bootstrap 被终止（单独，或者连同它的进程组）而部署脚本还在执行：脚本结束之前新的部署以
  201 退出，结束之后恢复正常；脚本一直不结束时，到了时间上限锁也会放开；
- 部署脚本到了时间上限（206）：赶在整条命令超时之前结束，脚本的子进程也一起终止，`current`
  指回上一个发布；脚本可以捕获 SIGTERM 来收尾，忽略它时被强制终止；
- 切换之前时间已经用完（206）：不执行脚本，`current` 不变；
- 部署脚本里有 `kill 0`：Bootstrap 照常收尾；
- 停住不动的下载到了时间上限以 203 结束，赶在整条命令超时之前；不留下发布目录和日志，也不占着
  锁；
- 应用名是 `..`、目标文件名带 `/` 或者为空（205），并且没有创建任何目录；
- 切换失败之后不留下临时链接；
- 部署脚本的输出很多时只打印末尾 8 KB，完整的日志在磁盘上；
- 环境变量、工作目录；部署脚本里的引号、`$` 和反引号原样到达；
- 失败时的输出里没有下载地址。

### 16.4 联调

实现之后在本机完整走过一遍：真实的制品库服务和流水线服务、独立的 MySQL 和 Kafka，TOS 和
云助手用本机的 HTTPS 假服务代替，假的云助手在一个 Debian 容器里真正执行收到的命令。覆盖了
从上传制品到部署成功、失败后重试构建、`RunCommand` 没有返回响应，以及部署进行中停止或者强制
终止服务之后的恢复。

下面这些只能在真实的火山账号和 ECS 实例上确认，是完成标准的一部分：

1. SDK 在 Java 25 上可以调用四个接口。
2. 账号级的"云助手命令执行"开关关闭时 `RunCommand` 返回的错误，记下错误码。
3. 三种制品各部署一次：`jar`、没有扩展名的二进制、`tar.gz`。
4. 部署脚本失败、命令超时、目标机缺少 `unzip`、制品被覆盖，各得到预期的错误码。
5. 部署进行中重启流水线服务，按 10.5 的步骤恢复，目标机上只有一次部署。恢复的过程中再停止
   一次服务，之后仍然可以接着恢复。
6. 部署脚本失败之后修好目标机，重试构建，部署成功，两次尝试各有一条部署记录。命令超时之后
   马上重试，得到 `VOLCANO_DEPLOY_LOCKED` 或者部署成功，两份部署脚本没有同时执行。
7. 第 14 节的四个权限够用；去掉其中一个时得到明确的错误。
8. 20.3 里列出的没有核实的事项，逐条确认或者修正本文。

## 17. 兼容与迁移

- **原有的 `VOLCANO` 触发源不动。** 它的表（`volcano_engine`、`volcano_trigger`）和代码
  保持原样，仍然只保存和传递明文 AK/SK，不调用任何火山接口。部署插件不读这些表，也不使用
  其中的 AK/SK。`v1.sql` 里还有一张没有任何代码使用的 `volcano_config`，同样不动。
- 触发源是 `VOLCANO` 或 `GITHUB` 的流水线不能包含 `VOLCANO_DEPLOY` Job（2.2），已有的
  流水线不受影响。
- 新表的名字是 `volcano_deploy_config` 和 `volcano_deploy_build`，注意与原有的
  `volcano_config` 区分。
- 已有环境执行一次 `v5_volcano_deploy.sql`。没有数据需要迁移。
- 配置是新增的：没有 `firefly-volcano-secret.yaml` 时流水线服务照常启动（第 6 节）。
- 旧方案没有实现过，没有需要清理的代码和数据。
- README 已经随实现更新：文档索引不再按旧方案描述本文；"失败 Pipeline 重试"一节说明了部署
  Job 每次尝试有一条新的记录；另外补上了新的 Plugin 类型、查询接口、凭据文件和升级脚本。
- 是否删除旧的 `VOLCANO` 触发源另行决定，不在本文范围内。

## 18. 实施顺序

前置条件：制品库服务和 `ARTIFACT` 触发源（已经完成）。

1. **确认 SDK 可用**（已经确认，见 20.3 第 3 条）。在 Java 25 上用 SDK 调用一次
   `DescribeCloudAssistantStatus`。
2. `VolcanoProperties`、配置文件和示例文件；`VolcanoEcsClient`、`SdkVolcanoEcsClient` 和
   测试用的假实现；失败的分类。
3. 两张表、实体和 `VolcanoDeployRecordService`（条件更新）。
4. `VolcanoDeployConfigParser`；`IPluginConfig.validateBeforeCreate()`、
   `PluginConfigPreparer`；`PluginType.VOLCANO_DEPLOY` 和 `VolcanoDeployPluginConfig`。
5. Bootstrap 模板、`BootstrapRenderer`、`OutputSanitizer` 和脚本测试。
6. `IPluginBuild.prepareRetry()`：先把 `TEXT` 的重置移过去，确认行为不变；然后是
   `VolcanoDeployPluginBuild` 和 `JobBuildContext.pipelineBuildID`。
7. `VolcanoDeployRunner`。
8. 查询部署结果的接口和异常处理。
9. 单元测试、集成测试；在真实的实例上联调（16.4）。

## 19. 完成标准

- 可以创建一条触发源是制品库、包含 `VOLCANO_DEPLOY` Job 的流水线；配置不合法、触发源
  不对、实例不可用时创建失败，并且有明确的错误码。
- 执行流水线并选择一个制品之后，这个制品被部署到配置的那台实例上：`jar`、`war` 和没有
  扩展名的二进制作为单个文件放置，`tar.gz` 和 `zip` 解压；`current` 指向新的发布目录；
  部署脚本被执行。
- 目标机上的内容与所选制品的大小和 SHA-256 一致；制品被覆盖、对象缺失或者内容不一致时
  部署失败，不会部署成别的内容。
- 部署脚本返回 0 时 Job 成功，否则 Job 失败；失败的原因、退出码和输出可以通过接口查到。
- 同一次部署，`RunCommand` 最多调用一次：消息被重新处理、服务重启之后恢复、两次执行并发，
  都不会产生第二次部署。
- 不确定命令是否发出、或者拿不到结果时，部署以专门的错误码失败，不会被记成成功。
- 部署记录里的结论与 Job 的状态一致。Runner 得不出结论时 Job 保持 `RUNNING`，人工重试
  消息之后接着处理，不会被记成失败或成功。
- 失败的构建可以重试：没有成功的部署 Job 用同一个制品重新部署，已经成功的不重复部署，每次
  尝试的部署记录都能查到。同一台机器上同一个应用的两份部署脚本不会同时执行。
- 等待部署期间不持有数据库事务和连接。
- ECS 的 AK/SK 只在不提交的配置文件里；预签名地址不出现在流水线服务的日志、数据库、
  Kafka 和接口响应里。
- 没有配置 ECS 凭据时流水线服务照常启动，原有的功能不受影响。
- 16.4 的联调项全部完成。

## 20. 待确定事项、已知限制和没有核实的事项

### 20.1 尚未确认的选择

下面这些是本文做出的选择，需要评审时确认。

1. **接口保护。** 项目目前没有登录和鉴权（制品库文档 17.1），这个问题在这里变得更重：
   能访问流水线服务的人，就能在允许的实例上以 `root` 执行任意脚本。部署功能上线前，至少
   要把流水线服务放在受控的网络里。
2. **实例白名单是否必填。** 本文是可选的，为空表示不限制。在没有鉴权、也没有核实 IAM
   能否限制到实例之前，建议配置它；是否改成"不配置就不允许部署"待定。
3. **目录由应用名决定**（2.8），不接受任意的部署路径。
4. **部署脚本失败后 `current` 指回上一个发布**（8.4），但不重新执行脚本。另一种做法是
   保持指向新的发布目录。
5. **命令超时的上限是 480 秒**（10.6）。更长的部署需要先解决处理名额的占用问题。
6. **创建流水线时调用火山接口校验实例**（8.2）。好处是填错实例 ID 马上能发现，代价是
   火山接口不可用时不能创建部署流水线。
7. **使用官方 SDK**（4.2），而不是自己签名调用。
8. **Runner 得不出结论时不把 Job 记成失败**（10.1），而是让 Job RUNNING 消息失败，等人工
   重试。好处是部署记录不会与实际情况不符；代价是这样的构建会停在 `RUNNING`，直到有人
   处理。另一种做法是直接记成失败。

### 20.2 已知限制

- **部署占用处理名额**（10.6）。同时进行的部署达到 24 个时，所有流水线都会停下来等待。
  彻底的办法是把等待改成不占名额的异步轮询，需要定时任务和新的状态推进方式。
- **服务重启之后，以及 Runner 得不出结论时，需要人工恢复**（10.5）。Inbox 没有自动重试，
  这是现有框架的限制。恢复之前构建停在 `RUNNING`，不能重试构建；用来恢复的重试消息接口要到
  部署结束才返回。
- **有两种失败不代表目标机没有变化**：`VOLCANO_DISPATCH_UNKNOWN` 和
  `VOLCANO_DEPLOY_RESULT_UNKNOWN`（第 15 节）。
- **重试旧的构建可能把目标机换回旧版本。** 重试部署的是那次构建当初选的制品。它失败之后，
  别的构建可能已经在同一台机器上部署了更新的版本，Firefly 不检查这一点。
- **失败的部署也会留下发布目录**，到下一次部署成功时才清理，并且计入保留个数。反复重试会
  占用磁盘，也会把更早的可用版本挤出保留的范围。
- **预签名地址在云助手的执行记录里可见。** 有 `ecs:DescribeInvocations` 权限的人可以在
  60 天内读到命令正文，其中有 Base64 编码的地址。地址默认 10 分钟后失效，只能下载那一个
  制品。
- **制品从 `tos.endpoint` 下载，目前是公网域名。** 目标机需要能访问公网，并且会产生公网
  流量费用。要走内网域名（例如 `tos-cn-beijing.ivolces.com`），需要制品库服务支持"签名用的
  域名"和"自己访问 TOS 用的域名"分开配置，这是制品库服务的改动。
- **部署脚本和命令输出以明文保存**，查询接口没有鉴权；目标机上的日志文件，本机的所有用户都能
  读。不要在部署脚本里输出密钥。
- **输出只保留末尾的一段**（8.7）；完整的输出在目标机上。
- **命令被强制终止时**，目标机上可能留下不完整的状态（8.4）。在云助手的控制台上停止一条命令，
  不一定能停止已经开始执行的部署脚本：它在自己的进程组里，会执行到结束或者到达时间上限。
- **只支持一个地域、一个账号。**
- **流水线配置不能修改。** 更换目标实例或部署脚本需要新建流水线。

### 20.3 没有核实的事项

下面这些在火山的文档里没有找到明确的说法，或者只能实际运行才能确认。本文按保守的假设
设计，联调时逐条确认（16.4）。

1. 账号级开关关闭时 `RunCommand` 返回的错误。
2. `ecs:RunCommand` 能否限制到指定的实例或项目；第 14 节四个动作名的确切写法。
3. SDK 在 Java 25 上用有效的凭据能否正常调用。已经确认的是：四个方法能对本地的假服务正常
   工作；用一个无效的 AccessKey 访问 `ecs.cn-beijing.volcengineapi.com` 时，TLS、签名的
   格式和错误响应的解析都正常，得到 `InvalidAccessKey`。
4. 16 KB 的命令上限按 Base64 编码之前还是之后计算。本文按之后。
5. `Output` 的 16 KB 上限按 Base64 编码之前还是之后计算，超过时保留开头还是结尾，是否
   包含标准错误。Bootstrap 已经把标准错误并入标准输出，并且只打印日志末尾的 8 KB。
6. 命令超时时 Agent 用什么方式终止进程，是否连同子进程；`nohup … &` 启动的进程在命令
   结束之后是否存活。Bootstrap 赶在超时之前自己结束，正常情况下不依赖前一点；万一被终止，它按
   "子进程可能还活着"设计：下载和部署脚本都有时间上限，不会一直占着锁，部署脚本还在执行时锁
   不放开。
7. `DescribeCloudAssistantStatus` 对不存在的实例和没有安装 Agent 的实例返回什么；
   `OSType` 的取值。
8. `RunCommand` 之后多久能在 `DescribeInvocations` 里按名称查到新的记录；在能查到之前，
   `DescribeInvocationResults` 返回空的结果还是 4xx。两种情况都会接着查（10.3、10.4）。
9. `Username` 指定的用户不存在时的表现。
10. 预签名地址过期之后，已经开始的下载是否会被中断。
11. 火山 OpenAPI 的限流阈值，3 秒的轮询间隔是否合适。
12. 命令下发超时（`TaskDeliveryTimeout`）要等多久，`wait-grace` 默认的 60 秒是否足够。
13. 退出码非 0 时 `InvocationResultStatus` 和 `ErrorCode` 的组合。8.7 的判定顺序对各种
    组合都成立。
14. 附录 A 的脚本只在容器里执行过，没有通过云助手在 ECS 实例上执行过。
15. 服务停止时 Web 容器会中断正在处理请求的线程（10.5）。这一条已经核实：重试消息的请求
    还在等待部署时停止服务，Spring Boot 先等 30 秒，然后 Tomcat 中断这个线程。Runner 没有写
    结论，消息成为 `FAILURE`；启动之后再重试一次，部署正常结束，命令只发送了一次。
16. SDK 用 GET 调用 `RunCommand`，整条命令都在请求地址里，接近 16 KB 上限时地址有一万多个字符。
    用一个无效的 AccessKey 试过 40,000 个字符的地址：请求到达了火山，得到的是
    `InvalidAccessKey`，不是"地址过长"。用有效的凭据发送接近上限的命令没有试过。

## 附录 A：Bootstrap 参考脚本

`@NAME@` 是渲染时替换的占位符，带 `_B64` 的是 Base64 编码后的值。注释行在渲染时去掉。

```bash
#!/bin/bash
# Firefly 部署 Bootstrap：由流水线服务渲染，随 RunCommand 下发，不要手工修改。
set -u
set -o pipefail
umask 022
exec 2>&1
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:${PATH:-}"

fail() { echo "firefly: $2" >&2; exit "$1"; }
b64() { printf '%s' "$1" | base64 -d; }
# 只接受能直接当作一级目录名或文件名的值
plain() { case "$1" in '' | */* | . | ..) return 1 ;; esac; }
# 给下一步算出时间上限 limit：最后 10 秒留给收尾，赶在整条命令超时、被云助手强制终止之前结束
set_limit() {
  limit=$((TIMEOUT_SECONDS - SECONDS - 10))
  [ "$limit" -gt 0 ] || fail 206 "no time left: the command times out after ${TIMEOUT_SECONDS}s"
}

RELEASE_ID='@RELEASE_ID@'
HANDLING='@HANDLING@'
EXECUTABLE='@EXECUTABLE@'
EXPECTED_SIZE='@SIZE_BYTES@'
EXPECTED_SHA256='@SHA256@'
KEEP_RELEASES='@KEEP_RELEASES@'
TIMEOUT_SECONDS='@TIMEOUT_SECONDS@'

# 1. 检查工具
tools="base64 curl sha256sum flock wc readlink tail timeout"
case "$HANDLING" in
  TAR_GZ) tools="$tools tar gzip" ;;
  ZIP) tools="$tools unzip" ;;
esac
for tool in $tools; do
  command -v "$tool" > /dev/null 2>&1 || fail 202 "required tool not found: $tool"
done

APP_NAME="$(b64 '@APP_NAME_B64@')"
ROOT_DIR="$(b64 '@ROOT_DIR_B64@')"
TARGET_NAME="$(b64 '@TARGET_NAME_B64@')"
plain "$APP_NAME" && [ "${ROOT_DIR#/}" != "$ROOT_DIR" ] || fail 205 "invalid bootstrap parameters"
[ "$HANDLING" != FILE ] || plain "$TARGET_NAME" || fail 205 "invalid bootstrap parameters"

APP_DIR="$ROOT_DIR/$APP_NAME"
RELEASE_DIR="$APP_DIR/releases/$RELEASE_ID"
WORK_DIR="$APP_DIR/tmp/$RELEASE_ID"
LOG_FILE="$APP_DIR/logs/$RELEASE_ID.log"

# 2. 同一台机器上，同一个应用同时只允许一次部署
mkdir -p "$APP_DIR/releases" "$APP_DIR/logs" || fail 205 "cannot create $APP_DIR"
exec 9> "$APP_DIR/.lock" || fail 205 "cannot open lock file"
flock -n 9 || fail 201 "another deployment of $APP_NAME is running on this host"

# 3. 准备目录；拿到锁之后 tmp 里剩下的都是上次被强制终止留下的
[ ! -e "$RELEASE_DIR" ] || fail 205 "release already exists: $RELEASE_ID"
RELEASE_READY=0
cleanup() {
  rm -rf "$WORK_DIR"
  # 先删临时链接：第 7 步里没有执行完的 mv 不会再改动 current，接着看到的就是最终的指向。
  # 刚切换完就收到 SIGTERM 时 current 已经指向这次的发布目录，这时不能删它
  rm -f "$APP_DIR/.current.new"
  [ "$RELEASE_READY" = 1 ] || [ "$(readlink "$APP_DIR/current")" = "releases/$RELEASE_ID" ] \
    || rm -rf "$RELEASE_DIR" "$LOG_FILE"
}
trap cleanup EXIT
rm -rf "$APP_DIR/tmp"
mkdir -p "$WORK_DIR" "$RELEASE_DIR" && chmod 700 "$WORK_DIR" && : > "$LOG_FILE" \
  || fail 205 "cannot create release directory"
b64 '@DEPLOY_SCRIPT_B64@' > "$WORK_DIR/deploy.sh" || fail 205 "cannot write deploy script"

# 4. 下载：地址和请求头从标准输入交给 curl，不出现在进程参数和输出里。
#    curl 不把 3xx 当成失败，所以要核对状态码
DOWNLOAD="$WORK_DIR/artifact"
set_limit
http_code="$(b64 '@CURL_CONFIG_B64@' | curl --config - --fail --silent --show-error \
  --connect-timeout 10 --max-time "$limit" \
  --retry 2 --retry-delay 2 --retry-max-time "$limit" \
  --output "$DOWNLOAD" --write-out '%{http_code}')" && [ "$http_code" = 200 ] \
  || fail 203 "download failed (http ${http_code:-000})"

# 5. 校验大小和 SHA-256
actual_size="$(wc -c < "$DOWNLOAD")" || fail 204 "cannot read the downloaded file"
actual_size="${actual_size//[[:space:]]/}"
[ "$actual_size" = "$EXPECTED_SIZE" ] \
  || fail 204 "size mismatch: expected $EXPECTED_SIZE, got $actual_size"
actual_sha256="$(sha256sum "$DOWNLOAD")" || fail 204 "cannot compute sha256"
actual_sha256="${actual_sha256%% *}"
[ "$actual_sha256" = "$EXPECTED_SHA256" ] || fail 204 "sha256 mismatch: got $actual_sha256"

# 6. 放入发布目录
case "$HANDLING" in
  TAR_GZ)
    # 以 root 解压时也套用 umask、去掉 setuid；压缩包里的 ./ 不改变发布目录自己的权限
    tar -xzf "$DOWNLOAD" -C "$RELEASE_DIR" --no-same-owner --no-same-permissions \
      --no-overwrite-dir || fail 205 "cannot unpack tar.gz"
    ;;
  ZIP)
    # -o：有同名的条目时以后面的为准，不停下来询问
    unzip -q -o "$DOWNLOAD" -d "$RELEASE_DIR" || fail 205 "cannot unpack zip"
    ;;
  FILE)
    mv "$DOWNLOAD" "$RELEASE_DIR/$TARGET_NAME" || fail 205 "cannot place the artifact"
    if [ "$EXECUTABLE" = 1 ]; then mode=755; else mode=644; fi
    chmod "$mode" "$RELEASE_DIR/$TARGET_NAME" || fail 205 "cannot set the file mode"
    ;;
  *)
    fail 205 "unknown handling: $HANDLING"
    ;;
esac

# 7. 把 current 指向新的发布目录（rename 是原子的）
switch_current() {
  ln -sfn "$1" "$APP_DIR/.current.new" && mv -Tf "$APP_DIR/.current.new" "$APP_DIR/current"
}
set_limit
PREVIOUS="$(readlink "$APP_DIR/current" 2> /dev/null || true)"
switch_current "releases/$RELEASE_ID" || fail 205 "cannot switch current"
RELEASE_READY=1

# 8. 执行部署脚本：工作目录是发布目录
export FIREFLY_APP_NAME="$APP_NAME"
export FIREFLY_APP_DIR="$APP_DIR"
export FIREFLY_RELEASE_DIR="$RELEASE_DIR"
export FIREFLY_ARTIFACT_FILE=""
[ "$HANDLING" = FILE ] && FIREFLY_ARTIFACT_FILE="$RELEASE_DIR/$TARGET_NAME"
export FIREFLY_ARTIFACT_NAME="$(b64 '@ARTIFACT_NAME_B64@')"
export FIREFLY_ARTIFACT_VERSION="$(b64 '@ARTIFACT_VERSION_B64@')"
export FIREFLY_ARTIFACT_SHA256="$EXPECTED_SHA256"
export FIREFLY_PIPELINE_BUILD_ID='@PIPELINE_BUILD_ID@'

# timeout 让脚本在自己的进程组里执行，到了时间上限连同它的子进程一起终止。脚本自己不继承锁的
# 文件描述符，拿着锁的是等它结束的 timeout：Bootstrap 被强制终止时，锁要到脚本结束才放开
started=$SECONDS
{
  timeout -k 5 "$limit" /bin/bash -c 'exec 9>&-; cd "$1" && exec /bin/bash "$2"' \
    firefly "$RELEASE_DIR" "$WORK_DIR/deploy.sh"
} > "$LOG_FILE" 2>&1 < /dev/null
rc=$?
timed_out=0
case "$rc" in 124 | 137) [ $((SECONDS - started)) -lt "$limit" ] || timed_out=1 ;; esac

# 9. 部署脚本失败：把 current 指回原来的位置，不重新执行脚本。做完这件事再输出：读输出的
#    一方已经不在时，Bootstrap 一输出就会被 SIGPIPE 终止
if [ "$rc" -ne 0 ]; then
  if [ -n "$PREVIOUS" ]; then
    switch_current "$PREVIOUS" || echo "firefly: cannot restore current to $PREVIOUS" >&2
  else
    rm -f "$APP_DIR/current"
  fi
fi
tail -c 8192 "$LOG_FILE"
[ "$timed_out" = 0 ] || fail 206 "deploy script was stopped after $limit seconds"
if [ "$rc" -ne 0 ]; then
  echo "firefly: deploy script exited with $rc" >&2
  if [ "$rc" -ge 200 ] && [ "$rc" -le 210 ]; then exit 210; fi
  exit "$rc"
fi

# 10. 清理旧的发布目录：保留最近 KEEP_RELEASES 个，失败不影响结果
active="$(readlink "$APP_DIR/current" 2> /dev/null || true)"
ls -1 "$APP_DIR/releases" | LC_ALL=C sort | head -n "-$KEEP_RELEASES" | while IFS= read -r old; do
  [ "releases/$old" = "$active" ] && continue
  rm -rf "$APP_DIR/releases/$old" "$APP_DIR/logs/$old.log"
done
echo "firefly: deployed $RELEASE_ID"
exit 0
```

## 附录 B：参考资料

火山引擎的文档，查阅于 2026-12-15：

- [RunCommand - 执行命令](https://docs.volcengine.com/docs/ecs/runcommand-execute-command)
- [DescribeInvocationResults - 查看命令执行结果](https://docs.volcengine.com/docs/ecs/describeinvocationresults-view-command-execution-results)
- [DescribeInvocations - 查询任务列表](https://docs.volcengine.com/docs/ecs/describeinvocations-query-task-list)
- [DescribeCloudAssistantStatus - 查询云助手 Agent 的状态](https://docs.volcengine.com/docs/ecs/describecloudassistantstatus-queries-install-status-cloud-assistant-agent-insts)
- [云助手账号级开关的发布公告](https://docs.volcengine.com/docs/ecs/cloud-assistant-account-switch-release-notice)
- [云助手概述](https://docs.volcengine.com/docs/ecs/overview-of-cloud-assistant)
- [云助手执行与实例内执行的差异](https://docs.volcengine.com/docs/ecs/differences-between-cloud-assistant-execution-and-in-instance-execution)
- [查看作业执行结果](https://docs.volcengine.com/docs/ecs/view-job-execution-results)
- [配置使用自定义命令的权限](https://docs.volcengine.com/docs/ecs/configuring-permissions-for-using-custom-commands)
- [对象存储 TOS 的访问域名](https://docs.volcengine.com/docs/torch-object-storage/parameter-configuration)
- 火山引擎 Java SDK：[仓库](https://github.com/volcengine/volcengine-java-sdk)、
  [重试](https://github.com/volcengine/volcengine-java-sdk/blob/master/docs/6-Retry-zh.md)、
  [超时](https://github.com/volcengine/volcengine-java-sdk/blob/master/docs/5-Timeout-zh.md)、
  [错误处理](https://github.com/volcengine/volcengine-java-sdk/blob/master/docs/7-ErrorHandling-zh.md)
