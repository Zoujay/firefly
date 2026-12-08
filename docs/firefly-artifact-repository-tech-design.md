# Firefly 制品库最小技术设计

> 状态：Draft（待评审，第 17 节列出尚未确定的事项）
> 版本：v0.7
> 日期：2026-12-08
> 目标代码库：Firefly（Java 25、Spring Boot 3.5、Maven 多模块）
> 相关文档：[Firefly Volcano 模块最小技术设计](firefly-volcano-tech-design.md)（下称"火山文档"）

## 1. 背景与范围

目标是跑通这样一条流水线：创建时选择一个制品库作为触发源，执行时在这个制品库下选择一个
制品，再把它部署到火山引擎的一台虚拟机上。

火山文档把制品范围（Bucket + Prefix）写在每个部署 Job 的配置里，执行时扫描 TOS 前缀取最近
10 个对象，并要求上传方自己在对象元数据里写 SHA-256。本文改为做一个简易的制品库服务：它是
一个独立的进程，TOS 只负责存储，制品的索引、命名和校验值由它自己维护；流水线通过 HTTP
接口使用它。

本文覆盖制品库服务本身，以及流水线一侧（触发源、部署插件）怎样使用它。虚拟机部署（云助手、
Bootstrap、部署记录和状态机）仍以火山文档为准。

### 1.1 本次必须实现

- 制品库服务是一个独立的进程：有自己的启动入口、配置文件、端口和数据库表，不和流水线放在
  同一个进程里。
- 制品库：新建、查询、删除（空库）。
- 制品库有类型，新建时指定：`JAVA`、`GOLANG`、`PYTHON` 三种。类型决定这个库接受哪些
  文件，例如 `JAVA` 库只接受 `.jar` 和 `.war`。
- 制品是平铺的：一个制品就是一个文件，制品名由上传名和版本号拼成，在制品库内唯一。
- 制品在 TOS 里的位置固定为 `<Bucket>/<制品库名>/<制品名>`。
- 经制品库服务上传制品：边接收边转存到 TOS，由制品库服务计算 SHA-256。
- 重名规则：上传时先查有没有同名的制品。同名的正式版本禁止上传；版本号以 `-SNAPSHOT`
  结尾的制品可以覆盖，覆盖后旧内容不保留。
- 按制品名查询制品，直接查索引，不扫描 Bucket。
- 新的触发源类型 `ARTIFACT`：创建流水线时必须选择一个制品库；每次手动执行时必须在这个
  制品库下选择一个制品。
- 执行时只能选择最近的 N 个制品；N 默认 100，在配置文件里设置。
- 每次执行保存一份制品快照，供本次构建里所有部署 Job 共用。
- 流水线服务通过 HTTP 接口使用制品库服务：核对制品库、列出可选制品、查出所选制品、取得
  下载地址。
- 向部署插件提供"取本次制品快照"和"取单对象下载地址"两个能力。

### 1.2 明确不做

- 不做删除制品、保留策略、配额和生命周期管理。
- 不保留被覆盖的 SNAPSHOT 旧内容，也没有上传历史（见 2.6）。
- 不处理上传失败，以及同时上传同名制品造成的不一致；等 MVP 实现之后再考虑（见 7.7）。
- 不做这三种以外的制品库类型（Node.js 暂不支持，以后需要时再加），也没有"任意文件"的
  通用类型。
- 不实现 Maven、npm、PyPI、Go 模块代理、Docker 等包管理协议，只有本文定义的 HTTP 接口。
  制品库只是按类型存放构建产物的地方：`JAVA` 库不是 Maven 仓库，`PYTHON` 库不是 PyPI，
  `GOLANG` 库不是 Go 模块代理，都不能配置成构建工具的依赖源。
- 不做新制品自动触发流水线；`ARTIFACT` 触发源只支持手动执行。
- 不提供下载制品内容的接口；部署时由虚拟机用预签名地址直接从 TOS 拉取。
- 制品库服务不扫描、不解压、不执行制品内容；判断文件类型只看文件名，`GOLANG` 库再看
  一眼文件头（见 2.2）。
- 不支持 TOS 以外的存储；表里保留 `storage_type` 只是为以后留位置。
- 不做修改制品库的接口；名称、类型、Bucket 新建后不可变。
- 不自动创建 TOS Bucket；新建制品库使用已经存在的 Bucket（见 6.4）。
- 不按制品库分别配置 TOS 凭据：整个制品库服务只用一套 AK/SK 和一个 Region（见 2.10）。

### 1.3 与火山文档的关系

制品库服务不依赖火山文档里的任何实现：它直接使用 TOS SDK，凭据来自自己的配置文件，不使用
`firefly-volcano` 模块和 Volcano Connection，可以先于火山部署实现。

反过来，火山文档中与 TOS 和"如何选择制品"有关的内容由本文取代：流水线服务不再访问 TOS，
Volcano Connection 只剩下给 ECS 使用。需要同步修改的条目见第 15 节。

### 1.4 术语

| 术语 | 含义 |
| --- | --- |
| 制品库服务 | 本文新增的独立进程（Maven 模块 `firefly-artifact`）。管理制品库和制品，也是唯一访问 TOS 的一方 |
| 流水线服务 | 现有的 Firefly 应用（Maven 模块 `firefly-app`）。管理流水线、触发和部署 |
| 制品库 | 制品库服务里的一个资源，对应 TOS 中一个 Bucket 下以制品库名命名的目录；它的类型决定能放什么文件 |
| 制品 | 制品库里的一个文件，由制品名唯一确定。执行流水线时选择的就是一个制品 |
| 上传名 | 上传时的文件名去掉扩展名（和末尾的版本号）之后的部分，例如 `order-service` |
| 版本 | 上传时指定的版本号，例如 `1.8.2`、`1.9.0-SNAPSHOT` |
| 制品名 | `<上传名>-<版本>.<扩展名>`，例如 `order-service-1.8.2.jar`；在制品库内唯一。`GOLANG` 库的二进制没有扩展名，是 `<上传名>-<版本>` |
| SNAPSHOT / 正式版本 | 版本号以 `-SNAPSHOT` 结尾的是 SNAPSHOT，可以覆盖；其余是正式版本，不可变 |
| 制品快照 | 流水线服务在触发时记下的、所选制品当时的名称、大小和 SHA-256 |

## 2. 核心设计决策

### 2.1 制品库服务是独立进程

制品库服务和流水线服务是两个进程，各自启动、各自部署：

- 制品库服务有自己的 Maven 模块（`firefly-artifact`）、启动入口、配置文件和端口，代码仍然
  放在这个代码仓库里。
- 它有自己的数据库表（制品库、制品）。流水线服务不读也不写这些表；流水线一侧的表（触发源
  配置、触发记录）留在流水线服务。
- 两个进程之间只通过 HTTP 接口往来，而且是单向的：流水线服务调用制品库服务。制品库服务
  不调用流水线服务，也不知道有哪些流水线。
- TOS 只由制品库服务访问。流水线服务没有 TOS 凭据，也不使用 TOS SDK。
- 两个模块互不依赖、不共享代码，接口约定以本文为准（见 8.2）。

制品库不依附于某条流水线：可以在流水线创建之前先建好、先上传制品，多条流水线可以引用
同一个制品库。

制品库服务不可用时：

- 上传、制品库管理和查询都不可用；
- 使用 `ARTIFACT` 触发源的流水线不能创建，也不能执行；已经触发的构建运行到部署 Job 时
  失败。错误码都是 `ARTIFACT_SERVICE_UNAVAILABLE`（见 9.5）；
- 其他触发源的流水线不受影响。

### 2.2 制品库有类型，类型决定能放什么

新建制品库时必须指定类型，之后不可修改。目前只有三种，各自规定这个库接受哪些文件：

| 类型 | 接受的文件 | 判断方式 |
| --- | --- | --- |
| `JAVA` | jar 包、war 包 | 文件名以 `.jar` 或 `.war` 结尾 |
| `GOLANG` | 编译好的可执行文件（二进制） | 文件名不带扩展名，并且文件以 ELF 文件头开头 |
| `PYTHON` | 源码包，或应用目录打成的压缩包 | 文件名以 `.tar.gz` 或 `.zip` 结尾 |

- `JAVA`、`PYTHON` 只按扩展名判断，不检查文件内容：有些可执行 jar 前面带启动脚本，并不以
  ZIP 文件头开头，按内容判断反而会误拒。
- `GOLANG` 的二进制没有扩展名可看，所以再看一眼文件头：前 4 个字节必须是 ELF 魔数
  （`0x7F 'E' 'L' 'F'`）。Go 默认按本机系统编译，在 macOS 或 Windows 上直接 `go build`
  得到的不是 ELF，传上来也无法在 Linux 虚拟机上运行（需要 `GOOS=linux` 交叉编译）；这一步
  在上传时就把它挡住。不检查 CPU 架构。
- 部署时怎么处理由扩展名决定，沿用火山文档第 7.3 节的规则：`.tar.gz`、`.zip` 在目标机上
  解压；`.jar`、`.war` 和 `GOLANG` 的二进制作为单个文件交付，不解压。

以后要支持别的语言或别的文件，做法是增加类型，或者调整某个类型的规则。

### 2.3 TOS 只做存储，索引在数据库

"有哪些制品、大小和校验值是多少"以制品库服务数据库里的索引为准，不从 Bucket 推导。因此：

- 列表不需要 `ListObjects`，没有扫描上限；
- 绕过制品库服务直接放进 Bucket 的对象不属于制品库，不会出现在列表里；
- Bucket 中的对象被外部删除或替换后，索引不会自动感知，在生成下载地址时核对（见 10.3）。

### 2.4 制品经制品库服务上传

上传请求的文件内容经过制品库服务，由它流式转存到 TOS，同时计算 SHA-256。校验值是服务端
真实算出来的，不依赖上传方申报，也不要求对象带自定义元数据。

代价是文件流量经过制品库服务，所以必须有大小上限和并发上限（见 7.6）。这些流量不经过
流水线服务。直传 TOS（预签名 PUT）不在本次范围内。

### 2.5 制品名由上传名和版本号拼成

制品库里不分层级，制品是平铺的。上传时给出版本号和文件，制品库服务生成制品名：

```text
<上传名>-<版本>.<扩展名>
```

例如以版本 `1.8.2` 上传 `order-service.jar`，得到制品 `order-service-1.8.2.jar`。制品名在
制品库内唯一，查询、选择和部署都只认制品名。`GOLANG` 库的二进制没有扩展名，制品名是
`<上传名>-<版本>`。

上传名和版本仍然分别保存，但只有两个用途：按上传名过滤列表、限定流水线可选的制品；按版本
判断是不是 SNAPSHOT。完整规则见 7.2。

### 2.6 正式版本不可变，SNAPSHOT 原地覆盖

上传时先查制品库里有没有同名的制品：

- **没有**：新建。
- **有，是正式版本**：禁止上传。要发布新内容只能用新的版本号。
- **有，是 SNAPSHOT**：覆盖。

一个制品在 TOS 里只有一个固定的位置（见 7.4）。覆盖就是把新内容写到同一个位置上，再把
索引里的大小、校验值和上传时间改成新的。旧内容不保留，也没有上传历史。

由此带来的结果：

- 反复上传 SNAPSHOT 不会让存储增长。
- 已经选中某个 SNAPSHOT、还没有部署的构建，如果这个 SNAPSHOT 随后被覆盖，部署时会失败
  （`ARTIFACT_OVERWRITTEN`），需要重新执行流水线。它不会改为部署新内容：一次构建只部署
  触发时选中的那一份（见 10.3）。
- "有没有同名制品"是在写入 TOS 之前判断的，判断和写入之间没有加锁。两个请求同时上传同一个
  制品名的情况，以及上传失败的情况，本次都不处理（见 7.7）。

### 2.7 创建时选制品库，执行时选制品

使用 `ARTIFACT` 触发源的流水线遵守三条规则：

- **创建时必须选择一个制品库，且只能选一个**。它保存在流水线的触发源配置里。本次没有修改
  流水线的接口，所以创建后不能更换。创建时还可以同时限定一个上传名。
- **每次执行时必须选择一个制品，且只能从这条流水线的制品库里选**。执行请求不能指定
  制品库，也就选不到别的制品库里的制品。流水线服务向制品库服务查出这个制品，把它此刻的
  名称、大小和 SHA-256 存成快照，随本次构建保存。
- **能选的只有最近的 N 个制品**。"最近"按上传时间倒序，正式版本和 SNAPSHOT 都可以选；
  N 默认 100，写在配置文件里。更早的制品仍然在制品库里，只是执行时选不到（见 9.3）。

制品的选择属于"这一次触发"，而不是某个 Job：同一次构建里的所有部署 Job 使用同一个制品。
这对应 GitHub 触发时一次触发携带一个提交。

选中 SNAPSHOT 时，快照记下的是触发那一刻的内容。之后这个 SNAPSHOT 如果被覆盖，这次构建
在部署时失败，而不是部署成别的内容（见 2.6）。

### 2.8 调用制品库服务都在数据库事务之外

现有 `PipelineBuildServiceImpl.triggerPipeline()` 在一个数据库事务里完成建单、写触发记录和
写 Outbox；`PipelineConfigServiceImpl.createPipeline()` 也在一个事务里保存流水线和触发源
配置。制品库服务成为独立进程之后，"这个制品库存在吗""选中的制品是什么"都要通过 HTTP
去问。远程调用不能放进这两个事务：事务会一直占着数据库连接等对方响应。

所以创建和执行都分成两步（见 9.2、9.4）：

1. 事务开始之前调用制品库服务，把需要的信息取回来；
2. 进入原有的事务，只读写流水线服务自己的数据库。

部署时取下载地址的调用发生在 `IPluginRunner.run` 里，那里本来就在事务之外。

对象是否仍在 TOS、是否与索引一致，推迟到生成下载地址时才核对（见 10.3）。代价是对象被
外部删除时，要到部署阶段才失败，而不是触发时。

### 2.9 下载走单对象预签名 GET

虚拟机拿到的是一个短期有效、只允许 `GET` 指定对象的预签名地址，沿用火山文档第 7.5 节的
规则。地址由制品库服务生成，流水线服务只把它渲染进部署命令。AK/SK 不离开制品库服务。

### 2.10 TOS 凭据放在制品库服务的配置文件里

整个制品库服务使用一套 TOS 凭据（AK/SK）和一个 Region。凭据写在制品库服务自己的配置文件
里，这个文件不提交到代码仓库（见 12.1）。

- 新建制品库时只需要指定 Bucket，不选择凭据，也不填写 Region。
- 所有制品库的 Bucket 都必须在配置的 Region 里，并且能用这套凭据访问。
- 制品库服务不使用火山文档的 Volcano Connection，数据库里不保存任何凭据。

## 3. 总体架构

```mermaid
flowchart LR
    CI["CI / 开发者"] -->|上传制品| AS
    UI["管理端"] -->|管理制品库、查询制品| AS
    UI -->|创建、执行流水线| PS
    subgraph ARTIFACT["制品库服务（独立进程）"]
        AS["firefly-artifact"]
        ADB[("MySQL 索引<br/>artifact_repository<br/>artifact")]
        AS --> ADB
    end
    subgraph PIPELINE["流水线服务（现有的 Firefly）"]
        PS["firefly-app"]
        PDB[("MySQL<br/>artifact_trigger_config<br/>artifact_trigger")]
        PS --> PDB
    end
    PS -->|HTTP：核对制品库、可选制品、所选制品、下载地址| AS
    AS -->|PutObject / HeadObject / 预签名| TOS["Volcengine TOS"]
    PS -->|RunCommand + 预签名地址| ECS["ECS"]
    ECS -->|GET 预签名地址| TOS
```

- 上传和制品库管理直接访问制品库服务，不经过流水线服务。
- 流水线服务在创建流水线、列出可选制品、手动执行和部署时调用制品库服务。
- 访问 TOS 的只有制品库服务和虚拟机：前者用 AK/SK，后者用预签名地址。

## 4. 代码位置

根 `pom.xml` 增加一个模块：

```xml
<modules>
    <module>firefly-github</module>
    <module>firefly-artifact</module>
    <module>firefly-app</module>
</modules>
```

`firefly-artifact` 是一个可以单独启动的 Spring Boot 应用。它不依赖 `firefly-app`，
`firefly-app` 也不依赖它。

### 4.1 制品库服务（`firefly-artifact`）

```text
firefly-artifact
├── pom.xml
└── src/main
    ├── java/firefly/artifact
    │   ├── FireflyArtifactApplication.java
    │   ├── config/ArtifactProperties.java
    │   ├── controller/ArtifactRepositoryController.java
    │   ├── controller/ArtifactUploadController.java
    │   ├── controller/ArtifactController.java
    │   ├── controller/ArtifactInternalController.java
    │   ├── controller/ArtifactExceptionHandler.java
    │   ├── dao/...
    │   ├── dto/...
    │   ├── model/ArtifactRepositoryType.java
    │   ├── model/ArtifactRepositoryEntity.java
    │   ├── model/ArtifactEntity.java
    │   ├── service/ArtifactRepositoryService.java
    │   ├── service/ArtifactNaming.java
    │   ├── service/ArtifactUploadService.java
    │   ├── service/ArtifactQueryService.java
    │   ├── service/ArtifactDownloadService.java
    │   ├── storage/ArtifactStorage.java
    │   └── storage/TosArtifactStorage.java
    └── resources
        ├── application.yaml
        └── v1.sql
```

- 依赖：Spring Web、Spring Data JPA、Validation、MySQL 驱动和 TOS SDK（`ve-tos-java-sdk`，
  与火山文档第 4 节用的是同一个）。不需要 Kafka。
- `ArtifactRepositoryType` 是制品库类型的枚举，每个值带着自己的文件规则：允许的扩展名，
  或者要求的文件头。
- `ArtifactNaming` 只做一件事：由制品库类型、版本和上传的文件名得出上传名、制品名和是否
  SNAPSHOT（见 7.2）。它不访问数据库和存储，便于单独测试。
- `ArtifactStorage` 是制品库对存储的全部要求：检查 Bucket、写入、查询元数据、生成预签名
  GET。`TosArtifactStorage` 是唯一实现，TOS SDK 的类型只出现在这个类里。
- `ArtifactInternalController` 放供流水线服务调用的三个接口（见 8.2）。
- 错误处理沿用 GitHub 集成的写法：`ArtifactException(HttpStatus, code, message)` 加一个
  `@RestControllerAdvice`，响应体为 `code`、`message`、`timestamp`。

### 4.2 流水线服务（`firefly-app`）

```text
firefly-app/src/main/java/firefly/artifact
├── client/ArtifactServiceClient.java
├── config/ArtifactClientProperties.java
├── controller/PipelineArtifactController.java
├── controller/ArtifactExceptionHandler.java
├── dao/...
├── dto/...
├── model/ArtifactTriggerConfigEntity.java
├── model/ArtifactTriggerEntity.java
└── service/ArtifactDeliveryService.java

firefly-app/src/main/java/firefly/service/triggerorigin/impl/
└── ArtifactTriggerOriginServiceImpl.java

firefly-app/src/main/java/firefly/service/trigger/impl/
└── ArtifactTrigger.java
```

- `ArtifactServiceClient` 是流水线服务访问制品库服务的唯一入口，用 `RestClient` 实现，
  写法与 `GitHubApiClient` 相同（见 9.5）。
- 流水线服务这一侧没有 `ArtifactStorage`，也不引用 TOS SDK。
- 接口用到的请求和响应类型两边各自定义，不抽公共模块。
- 错误处理与制品库服务相同：`ArtifactException` 加一个 `@RestControllerAdvice`。

## 5. 持久化设计

一共四张表，分属两个进程。全部字段 `NOT NULL`，时间按 UTC 保存。

| 表 | 属于 | 库 |
| --- | --- | --- |
| `artifact_repository`、`artifact` | 制品库服务 | `firefly_artifact` |
| `artifact_trigger_config`、`artifact_trigger` | 流水线服务 | `firefly` |

- 制品库服务使用自己的库 `firefly_artifact`，可以和 `firefly` 放在同一个 MySQL 实例上。
  建表语句放在 `firefly-artifact/src/main/resources/v1.sql`。
- 流水线服务的两张表同时写入 `firefly-app` 的 `v1.sql` 和面向已有环境的迁移脚本
  `v4_artifact_trigger.sql`。
- 两个库之间没有外键，也不做跨库查询。流水线服务用制品库的 `public_id` 引用制品库。

### 5.1 制品库

```sql
CREATE TABLE `firefly_artifact`.`artifact_repository`
(
    `id`              BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `public_id`       VARCHAR(64)  NOT NULL,
    `repository_name` VARCHAR(64)  NOT NULL,
    `description`     VARCHAR(512) NOT NULL DEFAULT '',
    `repository_type` VARCHAR(32)  NOT NULL,
    `storage_type`    VARCHAR(32)  NOT NULL DEFAULT 'TOS',
    `bucket_name`     VARCHAR(255) NOT NULL,
    `status`          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    `created_by`      VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`      DATETIME(6)  NOT NULL,
    `updated_at`      DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_repository_public` (`public_id`),
    UNIQUE INDEX `uidx_artifact_repository_name` (`repository_name`)
);
```

- `repository_name` 在制品库服务内唯一，同时是这个库在 Bucket 里的目录名（见 7.4），所以
  新建后不能修改。
- `repository_type` 取 `JAVA`、`GOLANG`、`PYTHON` 之一，决定这个库接受哪些文件（见 2.2）。
  没有默认值：新建时必须明确给出。
- 表里没有凭据和 Region：它们来自配置文件，对所有制品库都一样（见 2.10）。
- 新建时会核对 Bucket 是否存在、是否在配置的 Region 里（见第 6 节）。
- 多个制品库可以共用一个 Bucket：各自的对象放在以自己名称命名的目录下，不会重叠。

### 5.2 制品

```sql
CREATE TABLE `firefly_artifact`.`artifact`
(
    `id`                BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `repository_id`     BIGINT(20)   NOT NULL,
    `artifact_name`     VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`       VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`         VARCHAR(16)  NOT NULL DEFAULT '',
    `is_snapshot`       TINYINT(1)   NOT NULL,
    `object_version_id` VARCHAR(512) NOT NULL DEFAULT '',
    `object_etag`       VARCHAR(512) NOT NULL,
    `size_bytes`        BIGINT       NOT NULL,
    `sha256`            CHAR(64)     NOT NULL,
    `uploaded_by`       VARCHAR(128) NOT NULL DEFAULT '',
    `uploaded_at`       DATETIME(6)  NOT NULL,
    `created_at`        DATETIME(6)  NOT NULL,
    `updated_at`        DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_name` (`repository_id`, `artifact_name`),
    INDEX `idx_artifact_recent` (`repository_id`, `uploaded_at`),
    INDEX `idx_artifact_upload_name` (`repository_id`, `upload_name`, `uploaded_at`)
);
```

- 一行对应一个制品名。行只在上传成功之后写入或更新，所以表里没有"上传中"的制品。
- `artifact_name`、`upload_name`、`version` 使用区分大小写的 ASCII 排序规则。MySQL 默认
  排序规则不区分大小写，会让 `App` 和 `app` 在唯一索引里相等，而它们在 TOS 中是两个不同的
  Key。
- `upload_name`、`version`、`extension` 是拼出制品名的三个部分，写入后不变。`extension`
  不带开头的点，`.tar.gz` 记为 `tar.gz`；`GOLANG` 库的二进制没有扩展名，记为空字符串。
  `is_snapshot` 由 `version` 得出，单独保存是为了判断和查询时不必再解析版本号。
- `object_version_id`、`object_etag`、`size_bytes`、`sha256`、`uploaded_by`、`uploaded_at`
  描述当前内容。覆盖 SNAPSHOT 时这几列一起更新，旧值不保留；正式版本的这几列写入后不再
  变化。`object_version_id` 在 Bucket 未开启版本控制时为空字符串。
- `created_at` 是这个制品名第一次上传的时间，`uploaded_at` 是当前内容的上传时间。排序和
  "最近 N 个"用的都是 `uploaded_at`。
- 表里没有对象 Key：它由制品库名和制品名拼出来（见 7.4）。
- 制品只通过"制品库 + 制品名"引用，所以没有 `public_id`。

### 5.3 触发源配置

```sql
CREATE TABLE `firefly`.`artifact_trigger_config`
(
    `id`            BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `pipeline_id`   BIGINT(20)   NOT NULL,
    `repository_id` VARCHAR(64)  NOT NULL,
    `upload_name`   VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    `created_at`    DATETIME(6)  NOT NULL,
    `updated_at`    DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_config_pipeline` (`pipeline_id`)
);
```

- `pipeline_config.origin_id` 保存本表的 `id`，与其他触发源的做法一致。
- `repository_id` 保存的是制品库的 `public_id`，也就是制品库服务对外的标识，不是它的自增
  主键。
- `upload_name` 为空字符串表示不限定，执行时可以选制品库里的任意制品。限定之后，只能选
  这个上传名的制品（它的各个版本）。是否限定由创建流水线的人决定；部署脚本只适用于某一个
  应用时，建议限定，避免执行时选错。

### 5.4 触发记录（制品快照）

```sql
CREATE TABLE `firefly`.`artifact_trigger`
(
    `id`                BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `pipeline_id`       BIGINT(20)   NOT NULL,
    `pipeline_build_id` BIGINT(20)   NOT NULL,
    `repository_id`     VARCHAR(64)  NOT NULL,
    `repository_name`   VARCHAR(64)  NOT NULL,
    `artifact_name`     VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`       VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`           VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`         VARCHAR(16)  NOT NULL DEFAULT '',
    `is_snapshot`       TINYINT(1)   NOT NULL,
    `size_bytes`        BIGINT       NOT NULL,
    `sha256`            CHAR(64)     NOT NULL,
    `uploaded_at`       DATETIME(6)  NOT NULL,
    `selected_by`       VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`        DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_pipeline_build` (`pipeline_build_id`),
    INDEX `idx_artifact_trigger_pipeline` (`pipeline_id`)
);
```

- 一次构建只有一条触发记录，与 `github_trigger` 的 `pipeline_build_id` 唯一约束相同。
- 快照记下的是所选制品在触发那一刻的内容：名称、大小、SHA-256 和上传时间。即使制品库
  以后被删除，历史构建仍能说明当时选的是什么。
- 快照里没有 Bucket、对象 Key 和 ETag：流水线服务不访问 TOS，部署时凭"制品库 + 制品名 +
  SHA-256"向制品库服务取下载地址（见 10.2）。
- 快照绑定的是 Pipeline Build，不是某一次执行尝试：重试使用同一份快照。所选的 SNAPSHOT
  已经被覆盖时，重试同样会失败，只能重新执行流水线（见 10.3）。

## 6. 新建制品库

本节和第 7、8 节的接口都由制品库服务提供。

### 6.1 接口

```http
POST /api/artifacts/repositories
Content-Type: application/json

{
  "name": "order-artifacts",
  "type": "JAVA",
  "description": "订单服务的发布包",
  "bucket": "firefly-artifacts"
}
```

| 字段 | 必填 | 规则 |
| --- | --- | --- |
| `name` | 是 | 2～64 个字符，`[a-z0-9][a-z0-9-]*`；在制品库服务内唯一，同时是这个库在 Bucket 里的目录名 |
| `type` | 是 | 制品库类型：`JAVA`、`GOLANG`、`PYTHON` 之一（见 2.2） |
| `description` | 否 | 最多 512 个字符，默认空 |
| `bucket` | 是 | 已经存在的 TOS Bucket 名称，必须在配置的 Region 里 |

请求里没有凭据、Region 和前缀：凭据和 Region 来自配置文件（见 2.10），对象的位置由制品库名
决定（见 7.4）。

成功返回 `201`：

```json
{
  "id": "<制品库 public_id>",
  "name": "order-artifacts",
  "type": "JAVA",
  "description": "订单服务的发布包",
  "storageType": "TOS",
  "bucket": "firefly-artifacts",
  "status": "ACTIVE",
  "createdAt": "2026-12-08T08:00:00Z"
}
```

查询制品库的两个接口返回同样的结构。

### 6.2 流程

1. **校验字段**：按 6.1 的规则校验，不访问数据库和 TOS。不合法（包括缺少 `type` 或类型
   未知）返回 `400 ARTIFACT_REPOSITORY_INVALID`。
2. **核对 Bucket（无事务）**：用配置文件里的凭据调用 `HeadBucket`。
   - Bucket 不存在：`400 ARTIFACT_BUCKET_NOT_FOUND`；
   - Bucket 不在配置的 Region 里：`400 ARTIFACT_BUCKET_REGION_MISMATCH`；
   - 其他失败（凭据无效、没有权限、网络错误）：`502 ARTIFACT_BUCKET_CHECK_FAILED`，
     消息里带脱敏后的 Provider 错误码和 RequestId。
3. **写入（短事务）**：插入 `artifact_repository`，`status=ACTIVE`。名称与已有制品库冲突时
   返回 `409 ARTIFACT_REPOSITORY_NAME_EXISTS`，以唯一索引为准。
4. 返回 `201`。

说明：

- 第 2 步访问 TOS，期间线程上不能有数据库事务，也不能占着池化连接。
- 新建不向 Bucket 写入任何对象，所以写权限不在这时验证。凭据缺少 `PutObject` 权限时，会在
  第一次上传时以 `ARTIFACT_STORAGE_FAILED` 暴露。
- 接口不是幂等的：同名的第二次请求返回 `409`。
- `HeadBucket` 对"不存在""无权限""Region 不一致"的实际返回需要在合同测试中确认，上面的
  映射以实测为准。

### 6.3 新建之后

- 制品库立即可用：可以上传制品，也可以被流水线的触发源引用，不要求先有流水线。
- 名称、类型、Bucket 不可修改。要换类型或存储位置，只能新建另一个制品库。
- 删除只在"没有任何制品"时允许，否则返回 `409 ARTIFACT_REPOSITORY_NOT_EMPTY`。本次不能
  删除制品，所以传过制品的库删不掉。删除只移除索引里的记录，不触碰 Bucket。
- 制品库服务不知道有哪些流水线引用了它，删除时不检查这一点。一个空库被删除之后，仍然引用
  它的流水线在执行时得到 `ARTIFACT_REPOSITORY_NOT_FOUND`。

### 6.4 不自动创建 Bucket

新建制品库只是建立一个指向已有 Bucket 的资源，制品库服务不调用 `CreateBucket`：

- 创建 Bucket 需要的权限远大于制品库日常所需的对象读写权限，会破坏第 13 节的最小权限；
- 创建 Bucket 还要决定存储类型、版本控制和访问权限，这些应由管理员统一规划；
- 多个制品库可以共用一个 Bucket，用各自的目录区分，不需要一库一桶。

因此 Bucket 由管理员事先建好并保持私有（火山文档第 7.5 节）。制品库服务不检查 Bucket 的
访问权限设置。

一个 Bucket 只给一套制品库服务使用。两套服务（例如测试环境和生产环境）共用一个 Bucket
时，两边同名的制品库会把对象写到同一个目录下，互相覆盖。

## 7. 上传

### 7.1 接口

```http
PUT /api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}
Content-Length: <必填>
X-Firefly-Sha256: <可选，64 位小写十六进制>

<文件内容>
```

用 curl 上传。地址以 `/` 结尾时，curl 会把本地文件名补在后面：

```bash
curl --fail -T target/order-service.jar \
  "https://<制品库服务地址>/api/artifacts/repositories/<repositoryId>/uploads/1.8.2/"
```

- `repositoryId` 是制品库的 `public_id`。
- `version` 是这次上传的版本号。`fileName` 是上传的文件名，只用来得出上传名和扩展名
  （见 7.2）。
- 请求体是文件原始字节，不使用 multipart。
- 必须带 `Content-Length`，否则返回 `411 ARTIFACT_LENGTH_REQUIRED`。这样可以在读取请求体
  之前拒绝超限文件，并把长度传给 TOS。
- `X-Firefly-Sha256` 可选。提供时，制品库服务把它与自己算出的值比较，不一致则上传失败
  （`400 ARTIFACT_CHECKSUM_MISMATCH`）；用来发现从上传方到制品库服务这一段的传输损坏。
- 新建制品返回 `201`，覆盖已有的 SNAPSHOT 返回 `200`。响应体相同：

```json
{
  "artifactName": "order-service-1.8.2.jar",
  "uploadName": "order-service",
  "version": "1.8.2",
  "snapshot": false,
  "overwritten": false,
  "sizeBytes": 48211736,
  "sha256": "<64 位小写十六进制>",
  "uploadedAt": "2026-12-08T08:00:00Z"
}
```

### 7.2 制品名的生成

输入是路径里的 `version` 和 `fileName`，以及制品库的类型。

| 字段 | 规则 |
| --- | --- |
| `version` | 1～64 个字符，`[A-Za-z0-9][A-Za-z0-9._-]*` |
| `fileName` | 1～255 个字符，`[A-Za-z0-9][A-Za-z0-9._-]*`，并符合制品库类型对文件名的要求（见 2.2） |
| 上传名 | 由 `fileName` 得出；1～128 个字符 |

步骤：

1. **取扩展名**。
   - `JAVA`、`PYTHON`：在该类型允许的扩展名里找出文件名结尾的那一个，`.tar.gz`
     整体算一个扩展名；只认小写。找不到时返回 `400 ARTIFACT_FILE_TYPE_NOT_ALLOWED`。
   - `GOLANG`：没有扩展名，整个文件名进入下一步。
2. **取上传名**。文件名去掉扩展名；如果剩下的部分以 `-<version>` 结尾，再去掉这一段。
   Maven、Gradle 等工具产出的文件名已经带版本号，去掉之后
   `order-service-1.8.2.jar` 不会变成 `order-service-1.8.2-1.8.2.jar`。
   `GOLANG` 库的上传名里不能有 `.`，否则视为带了扩展名，返回
   `400 ARTIFACT_FILE_TYPE_NOT_ALLOWED`。
3. **拼制品名**：`<上传名>-<版本>.<扩展名>`；`GOLANG` 库没有扩展名，是 `<上传名>-<版本>`。
4. **判断 SNAPSHOT**：版本以 `-SNAPSHOT` 结尾（区分大小写）的是 SNAPSHOT，否则是正式版本。

| 制品库类型 | 上传的文件 | 版本 | 上传名 | 制品名 | 可覆盖 |
| --- | --- | --- | --- | --- | --- |
| `JAVA` | `order-service.jar` | `1.8.2` | `order-service` | `order-service-1.8.2.jar` | 否 |
| `JAVA` | `order-service-1.8.2.jar` | `1.8.2` | `order-service` | `order-service-1.8.2.jar` | 否 |
| `JAVA` | `order-service.jar` | `1.9.0-SNAPSHOT` | `order-service` | `order-service-1.9.0-SNAPSHOT.jar` | 是 |
| `JAVA` | `admin.war` | `2.0` | `admin` | `admin-2.0.war` | 否 |
| `JAVA` | `order-service.tar.gz` | `1.8.2` | — | 拒绝：`JAVA` 库只接受 `.jar`、`.war` | — |
| `GOLANG` | `gateway` | `0.4.0` | `gateway` | `gateway-0.4.0` | 否 |
| `GOLANG` | `gateway.tar.gz` | `0.4.0` | — | 拒绝：`GOLANG` 库只接受不带扩展名的二进制 | — |
| `PYTHON` | `report-job.tar.gz` | `1.0.0` | `report-job` | `report-job-1.0.0.tar.gz` | 否 |
| `PYTHON` | `report-job.zip` | `1.0.0-SNAPSHOT` | `report-job` | `report-job-1.0.0-SNAPSHOT.zip` | 是 |

`GOLANG` 库的文件头检查不在这里做：它要读到请求体的前 4 个字节，放在转存开始的时候
（见 7.5）。

补充规则：

- `version` 和 `fileName` 都不允许出现 `/`、`..`、空白和控制字符；不符合上面的字段规则时
  返回 `400 ARTIFACT_NAME_INVALID`。
- 版本里出现 `snapshot` 字样（不区分大小写）时，必须正好以大写的 `-SNAPSHOT` 结尾，否则
  同样返回 `400 ARTIFACT_NAME_INVALID`。这是为了避免把 `1.9.0-snapshot` 传成一个再也不能
  覆盖的正式版本。
- 扩展名不同就是不同的制品：`admin-2.0.jar` 和 `admin-2.0.war` 互不影响。
- 不同的上传名和版本可能拼出同一个制品名：`a-1` 加 `2-SNAPSHOT`，与 `a` 加
  `1-2-SNAPSHOT`，都是 `a-1-2-SNAPSHOT.jar`。这种情况不覆盖，按 7.3 返回冲突。
- 对象 Key 只由制品库名和通过校验的制品名拼接而成，不接受调用方直接指定 Key，也不会被当作
  本地路径使用。

### 7.3 重名与覆盖

上传时先按制品名查制品库里的同名制品，再决定要不要接收文件：

| 制品库里的同名制品 | 结果 |
| --- | --- |
| 不存在 | 新建制品，`201` |
| 存在，但上传名或版本与本次不同 | `409 ARTIFACT_NAME_CONFLICT`，原制品不变 |
| 存在，是正式版本 | `409 ARTIFACT_ALREADY_EXISTS`，原制品不变 |
| 存在，是 SNAPSHOT | 覆盖，`200` |

结果是 `409` 时直接返回：不读取请求体，也不向 TOS 写入，原制品和它的对象都不受影响。

覆盖的含义：

- 新内容写到这个制品原来的位置上（见 7.4），索引里的大小、SHA-256、上传时间和上传人改成
  新的。列表、详情和执行时的选择从此只看到新内容。
- 旧内容不保留，没有上传历史，也不能恢复。
- 已经选中旧内容、还没有部署的构建，部署时以 `ARTIFACT_OVERWRITTEN` 失败，需要重新执行
  流水线（见 10.3）。已经部署完成的构建不受影响。

正式版本没有"强制覆盖"的开关，本次也不能删除制品：传错了只能换一个版本号重新上传。

Bucket 开启了版本控制时，TOS 自己会把被覆盖的对象留作历史版本。制品库服务不记录也不使用
这些历史版本；要不要清理，由 Bucket 的生命周期规则决定。

### 7.4 对象位置

```text
<Bucket>/<制品库名>/<制品名>
```

例如制品库 `order-artifacts` 使用 Bucket `firefly-artifacts` 时，制品
`order-service-1.8.2.jar` 的对象 Key 是 `order-artifacts/order-service-1.8.2.jar`。

- 一个制品只对应一个对象。它的位置由制品库名和制品名完全确定，不带随机标识，也不按上传名
  或版本再分目录。
- 制品库名在制品库服务内唯一，制品名在制品库内唯一，所以同一个 Bucket 里不同制品库、不同
  制品的对象不会重叠。
- 没有可以配置的前缀：制品库在 Bucket 里的目录名就是它的名称。
- 覆盖 SNAPSHOT 就是往同一个 Key 再写一次。

### 7.5 流程

1. **校验请求**：按 7.2 得出上传名、制品名和是否 SNAPSHOT；检查 `Content-Length`（存在、
   大于 0、不超过上限）和并发上限。此时还没有读取请求体。
2. **查同名制品（短读取）**：读取制品库，不存在或不是 `ACTIVE` 时返回
   `404 ARTIFACT_REPOSITORY_NOT_FOUND`。按制品名查已有制品，按 7.3 判断；结果是 `409` 时
   直接返回。
3. **转存（无事务）**：`GOLANG` 库先读请求体的前 4 个字节，不是 ELF 文件头时返回
   `400 ARTIFACT_FILE_TYPE_NOT_ALLOWED`，不向 TOS 写入。然后把请求体流式写到 7.4 的位置，
   读取过程中同时计算 SHA-256 并计数。实际字节数与 `Content-Length` 不符则失败
   （`400 ARTIFACT_UPLOAD_INCOMPLETE`）；TOS 返回错误时为 `502 ARTIFACT_STORAGE_FAILED`。
4. **核对**：与 `X-Firefly-Sha256` 比较（如提供）。ETag 和 VersionId（Bucket 开启版本控制
   时才有）取自这一次 `PutObject` 的响应，不再另外调用 `HeadObject`：同一个位置可能同时被
   别的上传写入，`HeadObject` 看到的不一定是自己写的那一份。
5. **登记（短事务）**：
   - 第 2 步没有查到同名制品：插入制品行，返回 `201`。
   - 第 2 步查到的是 SNAPSHOT：把这一行的大小、SHA-256、ETag、VersionId、上传人和上传时间
     改成本次的，返回 `200`。

说明：

- 第 3、4 步期间线程上不能有数据库事务，也不能占着池化连接。实现时在入口处断言，做法与
  流水线服务 `PluginExecutor` 里的检查相同，避免以后回归成"事务包住整个上传"。
- 索引只在第 5 步变化，而且是在对象已经完整写入之后，所以索引里没有"上传中"的状态。
- 第 5 步插入时如果撞上唯一索引，说明另一个请求刚刚新建了同名制品：正式版本返回
  `409 ARTIFACT_ALREADY_EXISTS`，SNAPSHOT 改为更新那一行。这时 TOS 里的对象已经被本次
  上传写过，属于 7.7 里"同时上传"的情况。
- 任何一步失败都直接返回错误：不清理，也不回滚已经写入 TOS 的对象（见 7.7）。

### 7.6 限制

- **大小上限**：默认 1 GiB，可配置，但不得超过 5 GB；超过上限返回 `413 ARTIFACT_TOO_LARGE`。
  TOS 的 `PutObject` 单次上传有上限（官方文档有 5GB 和 5GiB 两种写法，这里按较小的 5 GB
  取），本次不做分片上传。配置值超过 5 GB 时启动失败。
- **并发上限**：默认同时 4 个上传。每个上传在整个传输期间占用制品库服务的一个请求线程，
  超过上限直接返回 `429 ARTIFACT_UPLOAD_BUSY`，不排队。
- 不落本地临时文件；内存占用与文件大小无关。

### 7.7 已知限制：上传失败和同时上传

上传不是原子的：先写 TOS，再改索引，两步之间没有保护；判断同名和写入 TOS 之间也没有加锁。
下面这些情况本次不处理，等 MVP 实现之后再考虑：

| 情况 | 结果 |
| --- | --- |
| 写入 TOS 的过程中失败（连接中断、TOS 报错） | 索引不变。按对象存储的通常语义，没有写完的 `PutObject` 不会改动原来的对象（合同测试里确认） |
| 新制品，写入 TOS 之后失败（校验值不一致、登记失败、进程崩溃） | 索引里没有这个制品，TOS 里留下一个对象。重新上传同名制品时会把它覆盖掉 |
| 覆盖 SNAPSHOT，写入 TOS 之后失败 | 旧内容已经被改写，索引里还是旧的大小和校验值。重新上传成功之前，选中它的构建在部署时失败（`ARTIFACT_OBJECT_CHANGED`） |
| 两个请求同时上传同一个新的制品名 | 两边都通过了同名判断，写到同一个位置，后写完的留在 TOS 里。正式版本只有先登记的一方成功，SNAPSHOT 两边都成功。索引里的校验值不一定是 TOS 里那一份的 |
| 两个请求同时覆盖同一个 SNAPSHOT | 两边都成功。TOS 里是后写完的那一份，索引里是后登记的那一份，两者不一定是同一份 |

这些情况的共同点是索引和 TOS 里的对象可能对不上：

- 制品库服务不会主动发现，也不清理留下的对象。
- 对不上的制品不会被部署成错误的内容：生成下载地址时要核对对象与索引（见 10.3），不一致就
  失败；虚拟机下载之后还要再按 SHA-256 校验一次。
- 恢复的办法是重新上传。SNAPSHOT 再覆盖一次即可；正式版本不能覆盖也不能删除，对不上时
  只能换一个版本号。

没有用 TOS 的 `x-tos-forbid-overwrite` 来拦截同名写入：失败的上传会在这个位置留下对象，
带上这个请求头之后，同名的重新上传会一直被拒绝；它在 Bucket 开启或暂停版本控制时也不生效。

## 8. 查询

### 8.1 制品列表和详情

查询的结果直接来自索引，只包含已经上传成功的制品。

- **制品列表**：制品库下的全部制品，按上传时间倒序，分页；可以用 `uploadName` 参数过滤。
  每一项包含 `artifactName`、`uploadName`、`version`、`snapshot`、`sizeBytes`、`sha256`、
  `uploadedAt`、`uploadedBy`。
- **制品详情**：按制品名查询单个制品，字段同上。

SNAPSHOT 只有当前内容这一份，没有上传历史可查。

响应不包含 Bucket、对象 Key、ETag、预签名地址和任何凭据信息。

### 8.2 供流水线服务调用的接口

下面三个接口只给流水线服务使用，路径以 `/internal/` 开头（怎样保护见 17.1）。

**可选制品**

```http
GET /internal/artifacts/repositories/{repositoryId}/selectable-artifacts?limit=100&uploadName=order-service&page=1&size=20
```

- `limit` 必填，正整数，就是 9.3 里的 N，由流水线服务从自己的配置里带过来。
- `uploadName` 可选，对应触发源限定的上传名；给出时，范围只在这个上传名的制品里算。
- 返回可选范围内的制品，按上传时间倒序，分页在范围之内进行。每一项的字段与制品列表相同；
  响应同时带上制品库的 `id`、`name` 和 `type`。

**所选制品**

```http
GET /internal/artifacts/repositories/{repositoryId}/selectable-artifacts/{artifactName}?limit=100&uploadName=order-service
```

按下面的顺序核对，全部通过后返回这个制品此刻的信息：

1. 制品库存在且为 `ACTIVE`，否则 `404 ARTIFACT_REPOSITORY_NOT_FOUND`；
2. 制品存在，否则 `404 ARTIFACT_NOT_FOUND`；
3. 给了 `uploadName` 时，制品的上传名必须与它相同，否则
   `400 ARTIFACT_SELECTION_NOT_ALLOWED`；
4. 制品在可选范围内（见 9.3），否则 `400 ARTIFACT_SELECTION_OUT_OF_RANGE`。

返回的字段：`artifactName`、`uploadName`、`version`、`extension`、`snapshot`、`sizeBytes`、
`sha256`、`uploadedAt`，以及制品库的 `id` 和 `name`。

第 4 步不需要把 N 个制品都读出来：只要数一下范围内比它更新的制品（`uploaded_at` 更晚，
或者相同而 `id` 更大）有没有达到 N 个。查询带 `LIMIT N`，走 `artifact` 表已有的索引，
代价不随制品库里的制品总数增长。

**下载地址**

```http
POST /internal/artifacts/repositories/{repositoryId}/artifacts/{artifactName}/download-url
Content-Type: application/json

{
  "sha256": "<快照里的 SHA-256>",
  "sizeBytes": 48211736
}
```

核对通过后返回预签名地址、过期时间和下载时必须带上的请求头，步骤见 10.3。

## 9. 触发源接入

本节的改动都在流水线服务里。

### 9.1 新的触发源类型

`TriggerOrigin` 增加 `ARTIFACT`。`pipeline_config.trigger_origin` 是 `VARCHAR`，按枚举名
保存，不需要改表。

新增两个实现，接入现有的 `OriginCenter` 和 `TriggerCenter`：

- `ArtifactTriggerOriginServiceImpl implements ITriggerOrigin`；
- `ArtifactTrigger extends AbstractTrigger<ArtifactTriggerEntity, ArtifactMessageEntity>`。

`ITriggerOrigin` 增加两个默认方法，默认什么都不做，所以现有的触发源不受影响：

- `validateBeforeCreate()`：创建流水线的事务开始之前调用（见 9.2）；
- `prepareTrigger()`：建单事务开始之前调用（见 9.4）。

这两个方法是给远程调用留的位置。`ARTIFACT` 触发源在这里调用制品库服务。

原有的 `VOLCANO` 触发源不动。它只保存明文 AK/SK，按火山文档第 17 节保留兼容；新的部署
流水线使用 `ARTIFACT`。

### 9.2 创建流水线

`POST /create/pipeline` 中与触发源有关的字段（其余字段不变，这里省略）：

```json
{
  "triggerOrigin": "ARTIFACT",
  "triggerModel": "MANUAL",
  "originInfo": {
    "repositoryId": "<制品库 public_id>",
    "uploadName": "order-service"
  }
}
```

创建分成两步（见 2.8）。

**第一步，事务之外。** `createPipeline()` 是事务方法，所以 `validateBeforeCreate()` 要在它
外面调用，例如放在 `PipelineConfigController` 里。`ARTIFACT` 触发源在这一步完成校验：

- `repositoryId` 必填；
- `uploadName` 可选；提供时必须符合 7.2 对上传名的要求（长度和字符集），但不要求此时已有
  这个上传名的制品；
- `triggerModel` 必须是 `MANUAL`，否则 `400 ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED`；
- `branchPattern` 不适用，忽略；
- 调用制品库服务查询这个制品库，它必须存在且为 `ACTIVE`，否则返回
  `404 ARTIFACT_REPOSITORY_NOT_FOUND`。

**第二步，原有的事务。** `saveTriggerOrigin()` 只把 `repositoryId` 和 `uploadName` 写入
`artifact_trigger_config`，不再访问制品库服务。`originInfo` 里没有任何凭据。

一条流水线只能选择一个制品库，选定后不能更换：本次没有修改流水线的接口，要换制品库只能
新建流水线。制品库服务不知道哪些流水线引用了它，引用关系不会阻止制品库被删除（见 6.3）。

### 9.3 可选范围：最近 N 个制品

执行流水线时，不是制品库里的所有制品都能选，只能选最近的 N 个。N 默认 100，写在流水线
服务的配置文件里（见 12.2），对所有流水线生效。

"最近 N 个"按下面的方式确定：

1. 先确定这条流水线的范围：它的制品库下的全部制品；触发源限定了上传名时，只算这个上传名的
   制品。
2. 在这个范围内按当前内容的上传时间倒序排列（`uploaded_at` 相同时按 `id` 倒序），取前 N
   个。

范围由制品库服务在收到请求时现算（见 8.2），不单独保存；N 和限定的上传名由流水线服务在
每次调用时带上。

说明：

- SNAPSHOT 制品可以选。它和正式版本放在一起排序，一起计入这 N 个，没有区别对待。
- 排序用的是当前内容的上传时间，所以 SNAPSHOT 被覆盖之后会重新排到最前面。
- 限定了上传名的流水线，N 个只在这个上传名里算。没有限定时，N 个是整个制品库合在一起算的：
  制品库被多个应用共用时，上传少的应用可能一个制品都排不进来。这样的流水线建议限定上传名。
- 有新制品上传之后，排在最后的那个随即退出范围。
- 这个限制只管"执行时能选什么"：
  - 制品库自己的制品列表不受影响，仍然能看到全部制品；
  - 已经触发的构建不受影响，即使它选中的制品后来退出了范围；
  - 退出范围的制品仍然留在制品库和 TOS 里，它不是清理规则。

**流水线可选制品接口**由流水线服务提供，给执行页面用：

```http
GET /api/pipelines/{pipelineId}/selectable-artifacts?page=1&size=20
```

它按流水线读取触发源配置，带上制品库、限定的上传名和 N 去调用制品库服务的"可选制品"
接口，把结果分页返回。响应同时带上制品库的引用、名称和类型，触发源限定的上传名（没有限定
时为空），以及 N 的当前值。

这个接口和手动执行时的校验（见 9.4）使用同一个范围：列表里没有的制品，提交时也不会被接受。

### 9.4 手动执行

`PipelineBuildRequest` 增加一个字段 `triggerInput`（`JsonNode`），含义由触发源自己解释，
与创建时的 `originInfo` 对应；其他触发源不使用它，对 `ARTIFACT` 触发源则是必填的。

```json
{
  "pipelineId": 1001,
  "uuid": "<64-char-request-uuid>",
  "triggerModel": "MANUAL",
  "triggerMatch": "ACCURATE",
  "triggerOrigin": "ARTIFACT",
  "triggerInput": {
    "artifactName": "order-service-1.8.2.jar"
  }
}
```

执行同样分成两步（见 2.8）。

**第一步，事务之外。** `PipelineBuildServiceImpl` 整个类都是事务性的，所以 `prepareTrigger()`
要在它外面调用，例如放在 `PipelineBuildController` 里；结果由 `PipelineBuildDto` 带进事务。
`ARTIFACT` 触发源在这一步完成选择：

1. 校验 `triggerInput`：必须有 `artifactName`，并且没有别的字段；
2. 按 `pipelineId` 读取 `artifact_trigger_config`（短读取），得到制品库和限定的上传名；
3. 调用制品库服务的"所选制品"接口（见 8.2），带上制品库、制品名、限定的上传名和 N。
   制品库服务核对这个制品存在、符合上传名限定、在可选范围内，并返回它此刻的信息。

**第二步，原有的建单事务。** `buildMessage()` 把上一步的结果放进 `ArtifactMessageEntity`，
`ArtifactTrigger.saveRealTrigger()` 再把它写成 `artifact_trigger` 里的快照。这一步只访问
流水线服务自己的数据库。

要求：

- 每次执行都必须选中一个制品。缺少 `triggerInput` 或 `artifactName` 时返回
  `400 ARTIFACT_SELECTION_REQUIRED`。
- 制品只在这条流水线创建时选定的制品库里查找。`triggerInput` 只有 `artifactName` 一个
  字段，带有 `repositoryId` 等其他字段时返回 `400 ARTIFACT_SELECTION_INVALID`。
- 别的制品库里即使有同名的制品，也不会被选中；在本制品库里查不到时返回
  `404 ARTIFACT_NOT_FOUND`。
- 触发源限定了上传名，而所选制品不是这个上传名时，返回
  `400 ARTIFACT_SELECTION_NOT_ALLOWED`。
- 所选制品不在最近 N 个之内时，返回 `400 ARTIFACT_SELECTION_OUT_OF_RANGE`。打开列表之后、
  提交之前如果又有新的上传，排在末尾的制品可能已经退出范围，这时同样返回这个错误，重新
  选择即可。
- 选中 SNAPSHOT 时，快照记下的是这一刻的内容。之后它被覆盖的话，本次构建在部署时以
  `ARTIFACT_OVERWRITTEN` 失败；要部署新上传的内容，需要重新执行流水线。
- 第一步失败时还没有开始建单，不留下 Pipeline Build、Stage Build、Job Build 或触发记录。
  制品库服务不可用时返回 `503 ARTIFACT_SERVICE_UNAVAILABLE`（见 9.5）。
- 第一步不调用 TOS：对象是否还在，到部署时才核对（见 10.3）。
- 请求里的 `triggerOrigin` 必须与流水线配置一致，不一致返回 `400`，不能落到 `500`。
- 客户端只提交制品名，不接受客户端提交的大小或 SHA-256。
- 制品信息不进入 Kafka：`TriggerPipelineMessage` 仍然只带构建 ID，插件按构建 ID 取快照。

### 9.5 调用制品库服务

流水线服务通过 `ArtifactServiceClient` 调用制品库服务，一共四处：

| 时机 | 调用的接口 |
| --- | --- |
| 创建流水线（见 9.2） | 查询单个制品库 |
| 打开执行页面（见 9.3） | 可选制品 |
| 手动执行（见 9.4） | 所选制品 |
| 部署 Job 运行（见 10.2） | 下载地址 |

- 制品库服务的地址和超时来自配置（见 12.2）。
- 四处调用都在数据库事务之外（见 2.8）。实现时在 `ArtifactServiceClient` 的入口断言线程上
  没有事务和池化连接，做法与 `PluginExecutor` 里的检查相同。
- 制品库服务的响应里带有错误码时，流水线服务原样使用它的状态码、错误码和消息。
- 连接失败、超时，或者响应里没有错误码（例如网关返回的 `502`）时，结果是
  `503 ARTIFACT_SERVICE_UNAVAILABLE`。
- 不自动重试。创建和执行由使用者重新提交；部署 Job 以失败结束。
- 请求和响应里都没有 AK/SK。下载地址接口的响应带有预签名地址，客户端不把它的响应体写进
  日志。

## 10. 向部署插件提供制品

### 10.1 接口

`ArtifactDeliveryService` 在流水线服务里，是部署插件取得制品的唯一入口：

```java
public interface ArtifactDeliveryService {

    /** 本次构建所选制品的快照；构建不是由制品库触发时返回空。 */
    Optional<SelectedArtifact> findSelectedArtifact(Long pipelineBuildID);

    /**
     * 向制品库服务取本次所选制品的下载地址：只允许 GET 这一个对象，短期有效。
     * 这是一次远程调用，必须在事务之外调用。
     */
    ArtifactDownload prepareDownload(Long pipelineBuildID);
}
```

- `SelectedArtifact`：制品库名、制品名、上传名、版本、扩展名、是否 SNAPSHOT、大小、
  SHA-256、触发记录 ID。
- `ArtifactDownload`：预签名地址、过期时间、下载时必须带上的请求头，以及上面的制品名、
  大小、SHA-256。它的 `toString()` 不输出地址。
- 制品库只给出扩展名，怎么处理由部署插件决定，沿用火山文档第 7.3 节的规则：
  `.tar.gz` 按 `TAR_GZ` 解压，`.zip` 按 `ZIP` 解压，其余（`.jar`、`.war` 和没有扩展名的
  二进制）按 `FILE` 作为单个文件交付。
- `GOLANG` 的二进制下载到目标机后没有可执行权限，需要在部署时补上（见第 15 节）。
- 上传名和扩展名单独给出，是为了让部署脚本可以使用不随版本变化的文件名，例如
  `order-service.jar`。
- 插件运行时拿到的是 `jobBuildID`，按 `job_build → stage_build → pipeline_build` 取得
  `pipelineBuildID`。

### 10.2 流水线服务取下载地址

`prepareDownload()` 的步骤：

1. 读取 `artifact_trigger` 里的快照（短读取，不开长事务）；
2. 调用制品库服务的下载地址接口（见 8.2），带上快照里的 SHA-256 和大小；
3. 把返回的地址、过期时间和请求头，连同快照里的制品名、大小和 SHA-256 交给调用方。

制品库服务返回错误时，`prepareDownload()` 抛出带同一个错误码的异常，部署 Job 以它作为
失败原因。

流水线服务只用预签名地址渲染部署命令，不写日志、数据库、Kafka，也不让它出现在自己的任何
接口响应里。

### 10.3 制品库服务生成下载地址

下载地址接口（见 8.2）的步骤：

1. **读取索引（短读取）**：制品库不存在或不是 `ACTIVE` 时返回
   `404 ARTIFACT_REPOSITORY_NOT_FOUND`；制品不存在时返回 `404 ARTIFACT_NOT_FOUND`。
2. **核对内容没有被覆盖**：请求里的 SHA-256 和大小必须与索引里的当前值相同，否则返回
   `409 ARTIFACT_OVERWRITTEN`。这说明制品在触发之后被重新上传过，内容已经不是当时选中的
   那一份。
3. **核对对象（无事务）**：对这个制品的对象调用 `HeadObject`，索引里有 VersionId 时按这个
   版本查。
   - 对象不存在：`409 ARTIFACT_OBJECT_MISSING`；
   - 大小或 ETag 与索引不一致：`409 ARTIFACT_OBJECT_CHANGED`；
   - TOS 调用失败：`502 ARTIFACT_STORAGE_FAILED`。
4. **生成预签名 GET**：索引里有 VersionId 时绑定 VersionId；没有时要求下载请求带上
   `If-Match: <ETag>`，并把这个请求头放进响应的 `headers`。有效期取配置的
   `download.presign-ttl`，默认 10 分钟（见 12.1）。

响应：

```json
{
  "url": "<预签名地址>",
  "expiresAt": "2026-12-08T08:10:00Z",
  "headers": { "If-Match": "\"<ETag>\"" }
}
```

地址里绑定了 VersionId 时，`headers` 为空。

说明：

- 第 2 步发现的是"被正常覆盖"，第 3 步发现的是"索引和对象对不上"（外部改动，或者 7.7 的
  情况）。两者的处理办法不同：前者重新执行流水线即可，后者需要重新上传制品。
- 重新上传的内容与原来完全相同时（SHA-256 和大小都没变）不算被覆盖，已经触发的构建可以
  照常部署。
- 被覆盖之后不改为部署新内容：使用者选的是触发时看到的那一份，要部署新内容需要重新执行
  流水线。
- `If-Match` 让"核对之后、下载之前对象又被改写"的情况在下载时就失败。
- 预签名地址只出现在这一次响应里。制品库服务不保存它，也不写进日志。
- 虚拟机下载后仍要按快照里的大小和 SHA-256 校验（火山文档第 8.4 节）。这是最后一道防线：
  即使前面的核对都没有拦住，部署也会失败，而不是部署错误的内容。

## 11. API

制品库服务：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/artifacts/repositories` | 新建制品库（见第 6 节） |
| `GET` | `/api/artifacts/repositories` | 分页查询制品库 |
| `GET` | `/api/artifacts/repositories/{repositoryId}` | 查询单个制品库 |
| `DELETE` | `/api/artifacts/repositories/{repositoryId}` | 删除制品库，仅当没有任何制品 |
| `PUT` | `/api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}` | 上传制品（见第 7 节） |
| `GET` | `/api/artifacts/repositories/{repositoryId}/artifacts` | 制品列表（分页，可按 `uploadName` 过滤） |
| `GET` | `/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}` | 制品详情 |
| `GET` | `/internal/artifacts/repositories/{repositoryId}/selectable-artifacts` | 可选制品，只给流水线服务用（见 8.2） |
| `GET` | `/internal/artifacts/repositories/{repositoryId}/selectable-artifacts/{artifactName}` | 所选制品，只给流水线服务用（见 8.2） |
| `POST` | `/internal/artifacts/repositories/{repositoryId}/artifacts/{artifactName}/download-url` | 下载地址，只给流水线服务用（见 10.3） |

流水线服务：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/api/pipelines/{pipelineId}/selectable-artifacts` | 该流水线执行时可选的制品（最近 N 个，分页，见 9.3） |
| `POST` | `/create/pipeline` | 已有接口；`originInfo` 选择制品库 |
| `POST` | `/manual_trigger/pipeline` | 已有接口；`triggerInput` 提交所选制品 |

查询接口里制品不存在时返回 `404 ARTIFACT_NOT_FOUND`。

## 12. 配置项

两个进程各有各的配置文件。所有的值都直接写在文件里，不引用环境变量；要改就改文件，改完重启
生效。

### 12.1 制品库服务

`firefly-artifact/src/main/resources/application.yaml`，提交到代码仓库：

```yaml
server:
  port: 9998

spring:
  config:
    import: optional:file:./firefly-artifact-secret.yaml
  datasource:
    url: jdbc:mysql://localhost:3306/firefly_artifact
  jpa:
    open-in-view: false

firefly:
  artifact:
    upload:
      max-size: 1GB
      max-concurrent: 4
    download:
      presign-ttl: 10m
    tos:
      endpoint: https://tos-cn-beijing.volces.com
      region: cn-beijing
      connect-timeout: 3s
      read-timeout: 60s
```

`firefly-artifact-secret.yaml`，不提交到代码仓库：

```yaml
spring:
  datasource:
    username: <数据库账号>
    password: <数据库密码>

firefly:
  artifact:
    tos:
      access-key-id: <AK>
      secret-access-key: <SK>
```

- `firefly-artifact-secret.yaml` 放在启动制品库服务的目录下。`.gitignore` 里加上它，仓库里
  只放一份不含真实值的 `firefly-artifact-secret.example.yaml`。文件只让运行制品库服务的
  账号读取。
- `tos.access-key-id` 或 `tos.secret-access-key` 为空时启动失败，这个文件不存在时也一样。
- 整个服务只有这一套凭据和一个 Region，所有制品库的 Bucket 都要在这个 Region 里
  （见 2.10）。
- AK/SK 不写进日志，也不出现在任何接口响应和错误消息里。
- `tos.endpoint` 只允许 `https`。预签名地址用的也是这个 Endpoint，所以目标虚拟机必须能
  访问到它。
- `download.presign-ttl` 是预签名地址的有效期，要覆盖云助手排队和虚拟机下载的时间
  （火山文档第 7.5 节）。
- `upload.max-size` 和 `upload.max-concurrent` 见 7.6。

### 12.2 流水线服务

`firefly-app` 的 `application.yaml` 增加：

```yaml
firefly:
  artifact:
    service:
      base-url: http://localhost:9998
      connect-timeout: 3s
      read-timeout: 10s
    trigger:
      selectable-limit: 100
```

- `service.base-url` 是制品库服务的地址，`connect-timeout` 和 `read-timeout` 是调用它的
  超时（见 9.5）。
- `trigger.selectable-limit` 是执行流水线时可以选择的制品数量，也就是 9.3 里的 N：
  - 必须是正整数，否则启动失败；
  - 对所有流水线生效，不能按流水线或制品库单独设置。
- 流水线服务的配置里没有任何 TOS 设置。

## 13. IAM 最小权限

制品库服务配置文件里的那套凭据，只需要对制品库用到的 Bucket 有下列权限：

```text
tos:HeadBucket
tos:PutObject
tos:HeadObject
tos:GetObject
tos:GetObjectVersion
```

- `HeadBucket` 只在新建制品库时使用。
- `GetObject`、`GetObjectVersion` 用于让预签名 GET 生效。
- 不需要 `tos:DeleteObject`：制品库服务不删除任何对象。
- 不需要 `tos:ListObjects`。
- 这套凭据不需要任何 ECS 权限。反过来，流水线服务部署用的凭据（火山文档的 Volcano
  Connection）不再需要任何 TOS 权限。

## 14. 错误码

制品库服务返回的：

```text
ARTIFACT_REPOSITORY_NOT_FOUND
ARTIFACT_REPOSITORY_INVALID
ARTIFACT_REPOSITORY_NAME_EXISTS
ARTIFACT_REPOSITORY_NOT_EMPTY
ARTIFACT_BUCKET_NOT_FOUND
ARTIFACT_BUCKET_REGION_MISMATCH
ARTIFACT_BUCKET_CHECK_FAILED
ARTIFACT_NAME_INVALID
ARTIFACT_FILE_TYPE_NOT_ALLOWED
ARTIFACT_LENGTH_REQUIRED
ARTIFACT_TOO_LARGE
ARTIFACT_UPLOAD_BUSY
ARTIFACT_ALREADY_EXISTS
ARTIFACT_NAME_CONFLICT
ARTIFACT_UPLOAD_INCOMPLETE
ARTIFACT_CHECKSUM_MISMATCH
ARTIFACT_STORAGE_FAILED
ARTIFACT_NOT_FOUND
ARTIFACT_SELECTION_NOT_ALLOWED
ARTIFACT_SELECTION_OUT_OF_RANGE
ARTIFACT_OVERWRITTEN
ARTIFACT_OBJECT_MISSING
ARTIFACT_OBJECT_CHANGED
```

流水线服务自己产生的：

```text
ARTIFACT_SELECTION_REQUIRED
ARTIFACT_SELECTION_INVALID
ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED
ARTIFACT_SERVICE_UNAVAILABLE
```

流水线服务会把制品库服务返回的错误码原样交给自己的调用方（见 9.5）。

错误响应只返回错误码和脱敏消息，不返回凭据、对象 Key 或预签名地址。

## 15. 需要同步修改的火山文档条目

| 火山文档 | 变化 |
| --- | --- |
| 1.1、2.5 | "从 Job 配置的 TOS Prefix 选择最近 10 个制品"改为"从触发源引用的制品库里最近 N 个制品中选择"（见本文 9.3） |
| 2.3 | 第 1、2 步（`HeadObject`、生成预签名地址）改由制品库服务完成；流水线服务通过 `ArtifactDeliveryService` 取得地址 |
| 4、5.1 | `firefly-volcano` 不再需要 TOS SDK 和 `VolcanoObjectStorageClient`：TOS 只由制品库服务访问 |
| 6.1、6.2 | Volcano Connection 只用于 ECS，不再用于 TOS |
| 6.3 | Pipeline Binding 只剩下给 ECS 使用，是否保留需要另行决定（见 17.2） |
| 7.1～7.4 | 由本文第 7～9 节取代。其中按扩展名推断 `artifact_handling` 的规则保留，输入改为制品快照里的扩展名 |
| 7.5 | 规则保留，改由制品库服务实现（见本文 10.3） |
| 8.3 | `VOLCANO_DEPLOY` 的配置去掉 `artifactSource` |
| 8.4 | 下载命令要带上 `ArtifactDownload` 给出的请求头（`If-Match`）。`GOLANG` 制品是可执行文件：按 `FILE` 放入发布目录后要加可执行权限，由 Bootstrap 统一做还是留给部署脚本，在火山文档中决定 |
| 9.2 | `volcano_artifact_selection` 由 `artifact_trigger` 取代 |
| 9.3 | `artifact_selection_id` 改为引用 `artifact_trigger`；同一个制品可以被多个部署 Job 使用，对应的唯一索引要去掉 |
| 11 | 第 3、4 条（`jobInputs`、`JobBuildContext.artifactSelectionId`）由 `triggerInput` 取代 |
| 12 | 去掉 TOS 对象列表、对象元数据和"最近 10 个制品"三个接口 |
| 13 | 去掉 `firefly.volcano.tos.*`；TOS 的超时和预签名有效期改在制品库服务配置（见本文 12.1） |
| 14 | 去掉全部 TOS 权限；它们属于制品库服务的凭据（见本文第 13 节） |
| 15 | `ARTIFACT_SCAN_LIMIT_EXCEEDED`、`TOS_CHECKSUM_MISSING`、`TOS_URI_INVALID` 不再需要；`TOS_OBJECT_NOT_FOUND`、`TOS_OBJECT_CHANGED` 由本文的 `ARTIFACT_OBJECT_MISSING`、`ARTIFACT_OBJECT_CHANGED` 取代 |
| 18、19 | 去掉与 TOS 有关的步骤和标准（TOS Client、列表/Head/预签名、"TOS 对象可列举"） |

包含 `VOLCANO_DEPLOY` Job 的流水线，触发源必须是 `ARTIFACT`；这条校验放在创建流水线时，
属于部署插件的配置校验。

## 16. 测试

### 16.1 单元测试

制品库服务：

- 制品名生成：7.2 示例表里的每一行；三种类型各自允许和不允许的文件名，`.tar.gz` 按整体
  匹配，`GOLANG` 的上传名不能带 `.`；末尾版本号的去除；扩展名的大小写；`-SNAPSHOT` 的
  判定，以及大小写写错时的拒绝；长度边界；对象 Key 是 `<制品库名>/<制品名>`。
- ELF 文件头的识别：正常的 ELF、Mach-O、PE，以及不足 4 个字节的文件。
- 流式读取：SHA-256 计算、字节数与 `Content-Length` 不符、超过大小上限。
- 新建制品库的字段规则：名称和类型的合法与非法取值。
- AK/SK 为空、`max-size` 超过 5 GB 时启动失败。

流水线服务：

- `triggerInput` 的校验：缺少 `artifactName`、带有多余字段。
- `ArtifactServiceClient` 的错误处理：带错误码的响应原样传递；连接失败、超时和没有错误码
  的响应都变成 `ARTIFACT_SERVICE_UNAVAILABLE`。
- `ArtifactDownload.toString()` 不含地址。
- `selectable-limit` 小于 1 时启动失败。

### 16.2 集成测试

制品库服务，Testcontainers MySQL 加一个假的 `ArtifactStorage`：

- 新建制品库：三种类型都能成功落库；缺少类型或类型未知返回 `400`；名称重复返回 `409`；
  Bucket 不存在、Region 不一致、检查失败时返回对应错误且不落库；检查 Bucket 期间线程上
  没有数据库事务。
- 删除制品库：有制品时返回 `409`。
- 上传成功后可以查到制品，大小和 SHA-256 正确，对象写在 `<制品库名>/<制品名>`；文件名
  带不带版本号，得到的都是同一个制品名。
- 不符合制品库类型要求的文件被拒绝，且没有向存储写入；三种类型各验证一次，`GOLANG` 库
  另外验证文件头不是 ELF 的情况。
- 正式版本再次上传返回 `409`：没有读取请求体，没有访问存储，原制品和它的对象不变。
- SNAPSHOT 再次上传返回 `200`：对象还在同一个 Key 上，内容是新的；索引里的大小、SHA-256
  和上传时间更新；这个制品名仍然只有一行。
- 制品名相同而上传名、版本的拆分不同：返回 `409 ARTIFACT_NAME_CONFLICT`，原制品不变。
- 调用存储期间线程上没有数据库事务。
- 并发上传数超过上限返回 `429`。
- 制品列表的排序、分页和按上传名过滤；带 `.` 的制品名在路径里被完整匹配。
- 可选制品接口：制品数量超过 `limit` 时只返回最近的 `limit` 个，分页在这个范围之内；
  给了 `uploadName` 时只在这个上传名里算；制品库自己的制品列表仍然返回全部。
- 所选制品接口：第 N 个成功，第 N+1 个返回 `ARTIFACT_SELECTION_OUT_OF_RANGE`；再上传一个
  新制品之后，原来的第 N 个也被拒绝；范围外的 SNAPSHOT 被覆盖之后重新可选；上传名不符
  返回 `ARTIFACT_SELECTION_NOT_ALLOWED`；另一个制品库里有同名制品时仍返回 `404`。
- 下载地址接口：SHA-256 或大小与索引不一致返回 `ARTIFACT_OVERWRITTEN`；覆盖成完全相同的
  内容时仍然成功；对象不存在、大小或 ETag 变化时失败；正常时按 VersionId 或 ETag 生成
  地址，没有 VersionId 时响应里带 `If-Match`。

流水线服务，Testcontainers MySQL 加一个模拟的制品库服务（`MockRestServiceServer`）：

- 创建 `ARTIFACT` 触发源的流水线；缺少 `repositoryId`、制品库不存在、`AUTOMATIC` 都被拒绝，
  且不留下流水线配置；调用制品库服务时线程上没有数据库事务。
- 手动执行：缺少选择、带多余字段，以及制品库服务返回各个错误码时，返回对应错误，且不留下
  任何构建记录；调用发生在建单事务开始之前。
- 手动执行成功后 `artifact_trigger` 与构建一一对应，快照字段与制品库服务返回的一致。
- 制品库服务不可用（连接失败、超时、没有错误码的 `5xx`）：创建和执行都返回
  `503 ARTIFACT_SERVICE_UNAVAILABLE`，不留下任何记录；其他触发源的流水线照常创建和执行。
- 流水线可选制品接口：带着本流水线的制品库、上传名限定和 N 调用制品库服务，结果原样分页
  返回。
- `prepareDownload()`：把快照里的 SHA-256 和大小交给制品库服务；制品库服务返回的错误码
  原样成为失败原因；地址不出现在日志里。

### 16.3 合同测试与联调

真实 TOS：

- `HeadBucket`：Bucket 存在、不存在、凭据无权限、Region 不一致时的实际返回，据此确认
  6.2 中的错误映射。
- 流式 `PutObject`、`HeadObject`、预签名 GET，分别在开启和未开启版本控制的 Bucket 上验证。
- 对同一个 Key 再次 `PutObject` 会替换内容，ETag 随之变化；中途断开的 `PutObject` 不改动
  原来的对象。
- 预签名地址只能 `GET` 指定对象，过期后失效；带 `If-Match` 下载时，对象被改写之后下载失败。
- 接近大小上限的文件上传。
- 只授予第 13 节权限的凭据可以完成全部操作。

两个进程一起启动：

- 新建制品库、上传、创建流水线、列出可选制品、手动执行、取下载地址，整条链路走通。
- 选中 SNAPSHOT 触发之后再覆盖它：这次构建取下载地址时得到 `ARTIFACT_OVERWRITTEN`；重新
  执行之后取到新内容的地址。
- 停掉制品库服务：`ARTIFACT` 流水线的创建和执行返回 `ARTIFACT_SERVICE_UNAVAILABLE`，
  其他流水线不受影响。

## 17. 待确定事项

1. **接口保护方式**。项目目前没有任何登录和鉴权。上传接口决定了"什么内容会被部署"，
   新建制品库和手动执行同样敏感；制品库服务成为独立进程之后，`/internal/` 下的接口还会
   交出预签名下载地址。这些接口上线前都必须受保护，其中包括流水线服务调用制品库服务时
   怎样证明自己的身份。建议第一版用共享令牌；尚未决定。`created_by`、`uploaded_by`、
   `selected_by` 三列在有身份来源之前写空字符串。
2. **ECS 凭据放在哪里**。TOS 凭据归制品库服务之后，火山文档里的 Volcano Connection 和
   Pipeline Binding 只剩下给 ECS 用。是保留 Pipeline Binding，还是让部署 Job 自己引用
   Connection，在火山文档中决定。
3. **上传失败和同时上传**（见 7.7）。本次不处理，等 MVP 实现之后再考虑。
4. **清理和保留策略**。包括删除制品，以及上传失败留下的对象。本次都不做，需要时另行设计。

## 18. 实施顺序

没有前置条件：制品库服务不依赖火山文档里的模块，可以先做。

1. 新建 `firefly-artifact` 模块：启动入口、两个配置文件、`ArtifactStorage` 及其假实现、
   `TosArtifactStorage`。
2. `artifact_repository`、`artifact` 两张表；新建制品库；制品名生成；上传与覆盖。
3. 制品列表和制品详情；供流水线服务调用的三个接口。
4. 流水线服务：`ArtifactServiceClient`；`ITriggerOrigin` 的两个事务外步骤；`ARTIFACT`
   触发源（创建流水线、`triggerInput`、`artifact_trigger`）。
5. 流水线服务：流水线可选制品接口；`ArtifactDeliveryService`。
6. 单元测试、集成测试、合同测试与联调。

完成后，部署插件按火山文档接入 `ArtifactDeliveryService`。

## 19. 完成标准

- 制品库服务是独立进程：单独启动、单独部署，有自己的配置文件和数据库表。流水线服务只通过
  HTTP 接口使用它，不读它的表，也不访问 TOS。
- 制品库可以独立于流水线新建：新建时指定类型和 Bucket，成功后立即可以用一条 `curl` 命令
  上传制品。
- 新建制品库时可以选 `JAVA`、`GOLANG`、`PYTHON` 三种类型，每种只接受自己允许的文件；
  制品名由上传名和版本号拼成，在制品库内唯一；制品在 TOS 里的位置是
  `<Bucket>/<制品库名>/<制品名>`。
- 每个制品都有制品库服务计算的 SHA-256。上传前先查同名制品：同名的正式版本被拒绝，且不向
  TOS 写入；同名的 SNAPSHOT 被原地覆盖，旧内容不保留。
- 上传期间不持有数据库事务和连接；大小和并发有上限；不落本地临时文件。
- 查询只读索引，不调用 `ListObjects`。
- 流水线创建时必须选择一个制品库；每次手动执行时必须且只能在这个制品库下选择一个制品，
  流水线服务保存它的快照。
- 执行时只能选到最近的 N 个制品（N 默认 100，可以在配置文件里修改）；可选制品列表和触发时
  的校验使用同一个范围。
- 流水线服务对制品库服务的调用都在数据库事务之外；选择校验失败或制品库服务不可用时，不留下
  任何构建记录。
- 部署插件可以按构建取得制品快照和单对象预签名地址；所选制品被覆盖、对象缺失或与索引
  对不上时明确失败，不会部署成别的内容。
- TOS 的 AK/SK 只在制品库服务那份不提交的配置文件里，不出现在数据库、流水线配置、Kafka、
  日志和接口响应中；预签名地址只出现在下载地址接口的响应里。
- 上传失败和同时上传同名制品可能让索引和对象对不上，这是已知限制（见 7.7）；这样的制品在
  部署时会被发现并失败。
