# Firefly 制品库最小技术设计

> 状态：Draft（待评审，第 17 节列出尚未确定的事项）
> 版本：v0.6
> 日期：2026-12-08
> 目标代码库：Firefly（Java 25、Spring Boot 3.5、Maven 多模块）
> 相关文档：[Firefly Volcano 模块最小技术设计](firefly-volcano-tech-design.md)（下称"火山文档"）

## 1. 背景与范围

目标是跑通这样一条流水线：创建时选择一个制品库作为触发源，执行时在这个制品库下选择一个
制品，再把它部署到火山引擎的一台虚拟机上。

火山文档把制品范围（Bucket + Prefix）写在每个部署 Job 的配置里，执行时扫描 TOS 前缀取最近
10 个对象，并要求上传方自己在对象元数据里写 SHA-256。本文改为在 Firefly 内部做一个简易
制品库：TOS 只负责存储，制品的索引、命名和校验值由 Firefly 自己维护。

本文只覆盖制品库本身，以及它与触发源、部署插件之间的接口。虚拟机部署（云助手、Bootstrap、
部署记录和状态机）仍以火山文档为准。

### 1.1 本次必须实现

- 制品库作为 Firefly 内的一等资源：新建、查询、删除（空库）。
- 制品库有类型，新建时指定：`JAVA`、`GOLANG`、`PYTHON` 三种。类型决定这个库接受哪些
  文件，例如 `JAVA` 库只接受 `.jar` 和 `.war`。
- 制品是平铺的：一个制品就是一个文件，制品名由上传名和版本号拼成，在制品库内唯一。
- 经 Firefly 上传制品：边接收边转存到 TOS，由 Firefly 计算 SHA-256。
- 重名规则：正式版本不可覆盖；版本号以 `-SNAPSHOT` 结尾的制品可以覆盖。
- 按制品名查询制品，直接查索引，不扫描 Bucket。
- 新的触发源类型 `ARTIFACT`：创建流水线时必须选择一个制品库；每次手动执行时必须在这个
  制品库下选择一个制品。
- 执行时只能选择最近的 N 个制品；N 默认 100，在配置文件里设置。
- 每次执行保存一份不可变的制品快照，供本次构建里所有部署 Job 共用。
- 向部署插件提供"取本次制品快照"和"生成单对象下载地址"两个能力。

### 1.2 明确不做

- 不做删除制品、保留策略、配额和生命周期管理；被覆盖的 SNAPSHOT 旧内容也不清理（见 7.3）。
- 不做这三种以外的制品库类型（Node.js 暂不支持，以后需要时再加），也没有"任意文件"的
  通用类型。
- 不实现 Maven、npm、PyPI、Go 模块代理、Docker 等包管理协议，只有本文定义的 HTTP 接口。
  制品库只是按类型存放构建产物的地方：`JAVA` 库不是 Maven 仓库，`PYTHON` 库不是 PyPI，
  `GOLANG` 库不是 Go 模块代理，都不能配置成构建工具的依赖源。
- 不做新制品自动触发流水线；`ARTIFACT` 触发源只支持手动执行。
- 不提供经 Firefly 下载制品的接口；部署时由虚拟机用预签名地址直接从 TOS 拉取。
- Firefly 自己不扫描、不解压、不执行制品内容；判断文件类型只看文件名，`GOLANG` 库再看
  一眼文件头（见 2.2）。
- 不清理上传失败留下的孤儿对象（见 7.7）。
- 不支持 TOS 以外的存储；表里保留 `storage_type` 只是为以后留位置。
- 不做修改制品库的接口；名称、类型、Connection、Region、Bucket、Prefix 新建后不可变。
- 不自动创建 TOS Bucket；新建制品库使用已经存在的 Bucket（见 6.4）。

### 1.3 与火山文档的关系

本文依赖火山文档中的两部分，并假定它们先实现：

- `firefly-volcano` 模块和其中的 TOS 客户端（火山文档第 4、5.1 节）；
- 加密保存 AK/SK 的 Volcano Connection（火山文档第 6.1、6.2 节）。

火山文档中关于"如何选择制品"的内容由本文取代，需要同步修改的条目见第 15 节。

### 1.4 术语

| 术语 | 含义 |
| --- | --- |
| 制品库 | Firefly 里的一个资源，对应 TOS 中一个 Bucket 下的一个前缀；它的类型决定能放什么文件 |
| 制品 | 制品库里的一个文件，由制品名唯一确定。执行流水线时选择的就是一个制品 |
| 上传名 | 上传时的文件名去掉扩展名（和末尾的版本号）之后的部分，例如 `order-service` |
| 版本 | 上传时指定的版本号，例如 `1.8.2`、`1.9.0-SNAPSHOT` |
| 制品名 | `<上传名>-<版本>.<扩展名>`，例如 `order-service-1.8.2.jar`；在制品库内唯一。`GOLANG` 库的二进制没有扩展名，是 `<上传名>-<版本>` |
| SNAPSHOT / 正式版本 | 版本号以 `-SNAPSHOT` 结尾的是 SNAPSHOT，可以覆盖；其余是正式版本，不可变 |
| 修订 | 一次成功的上传。正式版本的制品只有一个修订；SNAPSHOT 每覆盖一次多一个，制品指向最新的 |

## 2. 核心设计决策

### 2.1 制品库是 Firefly 内的一等资源

制品库有自己的表和接口，不依附于某条流水线，也不另起进程。多条流水线可以引用同一个制品库；
制品库可以在流水线创建之前先建好、先上传制品。

结构上与 GitHub 集成保持同一形状：凭据（Connection）→ 制品库 → 流水线的触发源引用制品库。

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

### 2.3 TOS 只做存储，索引在 MySQL

"有哪些制品、大小和校验值是多少"以 MySQL 中的索引为准，不从 Bucket 推导。因此：

- 列表不需要 `ListObjects`，没有扫描上限；
- 绕过 Firefly 直接放进 Bucket 的对象不属于制品库，不会出现在列表里；
- Bucket 中的对象被外部删除或替换后，索引不会自动感知，在生成下载地址时核对（见 10.2）。

### 2.4 制品经 Firefly 上传

上传请求的文件内容经过 Firefly，由 Firefly 流式转存到 TOS，同时计算 SHA-256。校验值是服务端
真实算出来的，不依赖上传方申报，也不要求对象带自定义元数据。

代价是文件流量经过 Firefly，所以必须有大小上限和并发上限（见 7.6）。直传 TOS（预签名 PUT）
不在本次范围内。

### 2.5 制品名由上传名和版本号拼成

制品库里不分层级，制品是平铺的。上传时给出版本号和文件，Firefly 生成制品名：

```text
<上传名>-<版本>.<扩展名>
```

例如以版本 `1.8.2` 上传 `order-service.jar`，得到制品 `order-service-1.8.2.jar`。制品名在
制品库内唯一，查询、选择和部署都只认制品名。`GOLANG` 库的二进制没有扩展名，制品名是
`<上传名>-<版本>`。

上传名和版本仍然分别保存，但只有两个用途：按上传名过滤列表、限定流水线可选的制品；按版本
判断是不是 SNAPSHOT。完整规则见 7.2。

### 2.6 正式版本不可变，SNAPSHOT 可覆盖

上传时如果制品名已经存在：

- **正式版本**：拒绝。要发布新内容只能用新的版本号。
- **SNAPSHOT**：覆盖。制品名改为指向新上传的内容。

覆盖不是原地改写对象。每次上传都写入各自独立的对象 Key（见 7.4），覆盖只是在索引里新增一个
修订，并让制品指向它。这样：

- 并发或重试的上传之间不会互相改写，不会出现"对象是甲的内容、索引里是乙的校验值"；
- 不依赖 TOS 的 `x-tos-forbid-overwrite`（该请求头在 Bucket 开启或暂停版本控制时无效）；
- 已经选中旧内容的构建，仍然部署它当时选中的那一份（见 7.3）。

### 2.7 创建时选制品库，执行时选制品

使用 `ARTIFACT` 触发源的流水线遵守三条规则：

- **创建时必须选择一个制品库，且只能选一个**。它保存在流水线的触发源配置里。本次没有修改
  流水线的接口，所以创建后不能更换。创建时还可以同时限定一个上传名。
- **每次执行时必须选择一个制品，且只能从这条流水线的制品库里选**。执行请求不能指定
  制品库，也就选不到别的制品库里的制品。后端从索引生成不可变快照并随本次构建保存。
- **能选的只有最近的 N 个制品**。"最近"按上传时间倒序，正式版本和 SNAPSHOT 都可以选；
  N 默认 100，写在配置文件里。更早的制品仍然在制品库里，只是执行时选不到（见 9.3）。

制品的选择属于"这一次触发"，而不是某个 Job：同一次构建里的所有部署 Job 使用同一个制品。
这对应 GitHub 触发时一次触发携带一个提交。

选中 SNAPSHOT 时，快照固定的是触发那一刻的修订，之后的覆盖不影响这次构建。

### 2.8 触发时只查索引，下发前才访问 TOS

现有 `PipelineBuildServiceImpl.triggerPipeline()` 在一个数据库事务里完成建单、写触发记录和
写 Outbox。本文不在这个事务里做任何远程调用：触发时只校验索引里有这个制品。

对象是否仍在 TOS、是否与快照一致，推迟到部署插件下发命令之前核对。那一步本来就在事务之外
执行（`IPluginRunner.run`）。代价是对象被外部删除时，要到部署阶段才失败，而不是触发时。

### 2.9 下载走单对象预签名 GET

虚拟机拿到的是一个短期有效、只允许 `GET` 指定对象的预签名地址，沿用火山文档第 7.5 节的
规则。AK/SK 不离开 Firefly。

## 3. 总体架构

```mermaid
flowchart LR
    CI["CI / 开发者"] -->|PUT 制品| UP["上传接口"]
    UI["Firefly 管理端"] --> API["制品库管理与查询接口"]
    UP --> AS["Artifact Service"]
    API --> AS
    AS --> IDX[("MySQL 索引<br/>artifact_repository<br/>artifact<br/>artifact_revision")]
    AS --> ST["ArtifactStorage"]
    ST --> TOSC["TOS Client（firefly-volcano）"]
    TOSC --> TOS["Volcengine TOS"]
    PIPE["Pipeline 触发源 ARTIFACT"] --> TRG["artifact_trigger<br/>本次构建的制品快照"]
    TRG --> DLV["ArtifactDeliveryService"]
    DLV --> ST
    DEP["VOLCANO_DEPLOY 插件"] --> DLV
    DEP -->|RunCommand + 预签名地址| ECS["ECS"]
    ECS -->|GET 预签名地址| TOS
```

## 4. 代码位置

制品库的表、服务和接口放在 `firefly-app`，包结构与现有的 `firefly/github` 对齐：

```text
firefly-app/src/main/java/firefly/artifact
├── config/ArtifactProperties.java
├── controller/ArtifactRepositoryController.java
├── controller/ArtifactController.java
├── controller/ArtifactUploadController.java
├── controller/ArtifactExceptionHandler.java
├── dao/...
├── dto/...
├── model/ArtifactRepositoryType.java
├── model/ArtifactRepositoryEntity.java
├── model/ArtifactEntity.java
├── model/ArtifactRevisionEntity.java
├── model/ArtifactTriggerConfigEntity.java
├── model/ArtifactTriggerEntity.java
├── service/ArtifactRepositoryService.java
├── service/ArtifactNaming.java
├── service/ArtifactUploadService.java
├── service/ArtifactQueryService.java
├── service/ArtifactDeliveryService.java
├── storage/ArtifactStorage.java
└── storage/TosArtifactStorage.java

firefly-app/src/main/java/firefly/service/triggerorigin/impl/
└── ArtifactTriggerOriginServiceImpl.java

firefly-app/src/main/java/firefly/service/trigger/impl/
└── ArtifactTrigger.java
```

- `ArtifactRepositoryType` 是制品库类型的枚举，每个值带着自己的文件规则：允许的扩展名，
  或者要求的文件头。
- `ArtifactNaming` 只做一件事：由制品库类型、版本和上传的文件名得出上传名、制品名和是否
  SNAPSHOT（见 7.2）。它不访问数据库和存储，便于单独测试。
- `ArtifactStorage` 是制品库对存储的全部要求：检查 Bucket、写入、查询元数据、生成预签名
  GET、删除。
  `TosArtifactStorage` 是唯一实现，内部调用 `firefly-volcano` 的 TOS 客户端。
- `firefly-app` 不直接引用火山 SDK 类型，这一点与火山文档第 19 节的完成标准一致。
- 火山文档第 5.1 节的 `VolcanoObjectStorageClient` 需要增加 `headBucket`、`putObject` 和
  `deleteObject`；制品库不再使用 `listObjects`。
- 错误处理沿用 GitHub 集成的写法：`ArtifactException(HttpStatus, code, message)` 加一个
  `@RestControllerAdvice`，响应体为 `code`、`message`、`timestamp`。

## 5. 持久化设计

新增五张表，全部字段 `NOT NULL`，时间按 UTC 保存。表同时写入 `v1.sql` 和面向已有环境的
迁移脚本 `v4_artifact_repository.sql`。

### 5.1 制品库

```sql
CREATE TABLE `firefly`.`artifact_repository`
(
    `id`              BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `public_id`       VARCHAR(64)  NOT NULL,
    `repository_name` VARCHAR(64)  NOT NULL,
    `description`     VARCHAR(512) NOT NULL DEFAULT '',
    `repository_type` VARCHAR(32)  NOT NULL,
    `storage_type`    VARCHAR(32)  NOT NULL DEFAULT 'TOS',
    `connection_id`   BIGINT(20)   NOT NULL,
    `region`          VARCHAR(64)  NOT NULL,
    `bucket_name`     VARCHAR(255) NOT NULL,
    `key_prefix`      VARCHAR(512) NOT NULL DEFAULT '',
    `status`          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    `created_by`      VARCHAR(128) NOT NULL DEFAULT '',
    `created_at`      DATETIME(6)  NOT NULL,
    `updated_at`      DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_repository_public` (`public_id`),
    UNIQUE INDEX `uidx_artifact_repository_name` (`repository_name`),
    INDEX `idx_artifact_repository_connection` (`connection_id`)
);
```

- `repository_type` 取 `JAVA`、`GOLANG`、`PYTHON` 之一，决定这个库接受哪些文件（见 2.2）。
  没有默认值：新建时必须明确给出。
- `connection_id` 指向火山文档的 `volcano_connection`。该 Connection 只需要 TOS 权限
  （见第 13 节），可以与部署用的 ECS 凭据分开。
- `key_prefix` 为空或以 `/` 结尾，不以 `/` 开头。
- 新建时会核对 Bucket 是否存在、Region 是否一致（见第 6 节）。
- 两个制品库可以指向同一个 Bucket 和前缀：对象 Key 中带有每次上传的随机标识，不会冲突。

### 5.2 制品

```sql
CREATE TABLE `firefly`.`artifact`
(
    `id`                  BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `repository_id`       BIGINT(20)   NOT NULL,
    `artifact_name`       VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`         VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`             VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`           VARCHAR(16)  NOT NULL DEFAULT '',
    `is_snapshot`         TINYINT(1)   NOT NULL,
    `current_revision_id` BIGINT(20)   NOT NULL,
    `uploaded_at`         DATETIME(6)  NOT NULL,
    `created_at`          DATETIME(6)  NOT NULL,
    `updated_at`          DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_name` (`repository_id`, `artifact_name`),
    INDEX `idx_artifact_recent` (`repository_id`, `uploaded_at`),
    INDEX `idx_artifact_upload_name` (`repository_id`, `upload_name`, `uploaded_at`)
);
```

- 一行对应一个制品名。行只在上传成功时写入，所以表里没有"上传中"的制品。
- `artifact_name`、`upload_name`、`version` 使用区分大小写的 ASCII 排序规则。MySQL 默认
  排序规则不区分大小写，会让 `App` 和 `app` 在唯一索引里相等，而它们在 TOS 中是两个不同的
  Key。
- `upload_name`、`version`、`extension` 是拼出制品名的三个部分，写入后不变。`extension`
  不带开头的点，`.tar.gz` 记为 `tar.gz`；`GOLANG` 库的二进制没有扩展名，记为空字符串。
  `is_snapshot` 由 `version` 得出，单独保存是为了判断和查询时不必再解析版本号。
- `current_revision_id` 指向当前内容，`uploaded_at` 是当前内容的上传时间；覆盖 SNAPSHOT 时
  两者一起更新。正式版本的这两列写入后不再变化。
- 制品只通过"制品库 + 制品名"引用，所以没有 `public_id`。

### 5.3 修订

```sql
CREATE TABLE `firefly`.`artifact_revision`
(
    `id`                BIGINT(20)    NOT NULL AUTO_INCREMENT,
    `artifact_id`       BIGINT(20)    NOT NULL,
    `upload_id`         VARCHAR(64)   NOT NULL,
    `object_key`        VARCHAR(1024) NOT NULL,
    `object_version_id` VARCHAR(512)  NOT NULL DEFAULT '',
    `object_etag`       VARCHAR(512)  NOT NULL,
    `size_bytes`        BIGINT        NOT NULL,
    `sha256`            CHAR(64)      NOT NULL,
    `uploaded_by`       VARCHAR(128)  NOT NULL DEFAULT '',
    `uploaded_at`       DATETIME(6)   NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_revision_upload` (`upload_id`),
    INDEX `idx_artifact_revision_artifact` (`artifact_id`, `uploaded_at`)
);
```

- 一行对应一次成功的上传，写入后不修改，本次也不删除。
- 正式版本的制品只有一行；SNAPSHOT 每覆盖一次多一行。
- `upload_id` 是那次上传的随机标识，同时出现在对象 Key 里（见 7.4）。
- `object_version_id` 在 Bucket 未开启版本控制时为空字符串。
- 没有状态列：失败或中断的上传不留记录（见 7.5）。

### 5.4 触发源配置

```sql
CREATE TABLE `firefly`.`artifact_trigger_config`
(
    `id`            BIGINT(20)   NOT NULL AUTO_INCREMENT,
    `pipeline_id`   BIGINT(20)   NOT NULL,
    `repository_id` BIGINT(20)   NOT NULL,
    `upload_name`   VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    `created_at`    DATETIME(6)  NOT NULL,
    `updated_at`    DATETIME(6)  NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_config_pipeline` (`pipeline_id`),
    INDEX `idx_artifact_trigger_config_repository` (`repository_id`)
);
```

- `pipeline_config.origin_id` 保存本表的 `id`，与其他触发源的做法一致。
- `upload_name` 为空字符串表示不限定，执行时可以选制品库里的任意制品。限定之后，只能选
  这个上传名的制品（它的各个版本）。是否限定由创建流水线的人决定；部署脚本只适用于某一个
  应用时，建议限定，避免执行时选错。

### 5.5 触发记录（制品快照）

```sql
CREATE TABLE `firefly`.`artifact_trigger`
(
    `id`                   BIGINT(20)    NOT NULL AUTO_INCREMENT,
    `pipeline_id`          BIGINT(20)    NOT NULL,
    `pipeline_build_id`    BIGINT(20)    NOT NULL,
    `repository_id`        BIGINT(20)    NOT NULL,
    `artifact_id`          BIGINT(20)    NOT NULL,
    `artifact_revision_id` BIGINT(20)    NOT NULL,
    `artifact_name`        VARCHAR(255)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `upload_name`          VARCHAR(128)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version`              VARCHAR(64)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `extension`            VARCHAR(16)   NOT NULL DEFAULT '',
    `region`               VARCHAR(64)   NOT NULL,
    `bucket_name`          VARCHAR(255)  NOT NULL,
    `object_key`           VARCHAR(1024) NOT NULL,
    `object_version_id`    VARCHAR(512)  NOT NULL DEFAULT '',
    `object_etag`          VARCHAR(512)  NOT NULL,
    `size_bytes`           BIGINT        NOT NULL,
    `sha256`               CHAR(64)      NOT NULL,
    `selected_by`          VARCHAR(128)  NOT NULL DEFAULT '',
    `created_at`           DATETIME(6)   NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE INDEX `uidx_artifact_trigger_pipeline_build` (`pipeline_build_id`),
    INDEX `idx_artifact_trigger_pipeline` (`pipeline_id`),
    INDEX `idx_artifact_trigger_revision` (`artifact_revision_id`)
);
```

- 一次构建只有一条触发记录，与 `github_trigger` 的 `pipeline_build_id` 唯一约束相同。
- 快照固定到修订，而不只是制品名：选中的 SNAPSHOT 即使随后被覆盖，这次构建部署的仍是触发
  时的那一份。
- 快照冗余保存对象位置、大小和校验值。本次不提供删除制品，但以后一旦提供，历史构建仍能
  说明当时部署的是什么。
- 快照绑定的是 Pipeline Build，不是某一次执行尝试：如果以后允许重试，重试使用同一个制品。

## 6. 新建制品库

### 6.1 接口

```http
POST /api/artifacts/repositories
Content-Type: application/json

{
  "name": "order-artifacts",
  "type": "JAVA",
  "description": "订单服务的发布包",
  "connectionId": "<Volcano Connection public_id>",
  "region": "cn-beijing",
  "bucket": "firefly-artifacts",
  "keyPrefix": "order-artifacts/"
}
```

| 字段 | 必填 | 规则 |
| --- | --- | --- |
| `name` | 是 | 2～64 个字符，`[a-z0-9][a-z0-9-]*`；在 Firefly 内唯一 |
| `type` | 是 | 制品库类型：`JAVA`、`GOLANG`、`PYTHON` 之一（见 2.2） |
| `description` | 否 | 最多 512 个字符，默认空 |
| `connectionId` | 是 | 已存在且可用的 Volcano Connection |
| `region` | 否 | 省略时取该 Connection 的 `default_region` |
| `bucket` | 是 | 已经存在的 TOS Bucket 名称 |
| `keyPrefix` | 否 | 省略时为 `<name>/`；显式传空字符串表示直接使用 Bucket 根 |

`keyPrefix` 非空时由一段或多段组成，段与段之间用 `/` 分隔，并以 `/` 结尾、不以 `/` 开头；
每一段只能包含 `[A-Za-z0-9._-]`，且不能是 `.` 或 `..`；总长度不超过 512 个字符。

默认前缀取制品库名称，而名称是唯一的，所以多个制品库共用一个 Bucket 时不需要额外约定。

成功返回 `201`：

```json
{
  "id": "<制品库 public_id>",
  "name": "order-artifacts",
  "type": "JAVA",
  "description": "订单服务的发布包",
  "storageType": "TOS",
  "connection": { "id": "<Connection public_id>", "name": "prod-tos" },
  "region": "cn-beijing",
  "bucket": "firefly-artifacts",
  "keyPrefix": "order-artifacts/",
  "status": "ACTIVE",
  "createdAt": "2026-12-08T08:00:00Z"
}
```

响应里的 Connection 只有引用和名称，不包含 AK/SK。查询制品库的两个接口返回同样的结构。

### 6.2 流程

1. **校验字段**：按 6.1 的规则校验，不访问数据库和 TOS。不合法（包括缺少 `type` 或类型
   未知）返回 `400 ARTIFACT_REPOSITORY_INVALID`。
2. **读取 Connection（短读取）**：不存在或不可用时返回火山文档的
   `VOLCANO_CONNECTION_NOT_FOUND`。`region` 省略时在这一步确定。
3. **核对 Bucket（无事务）**：用该 Connection 调用 `HeadBucket`。
   - Bucket 不存在：`400 ARTIFACT_BUCKET_NOT_FOUND`；
   - Bucket 所在 Region 与请求不一致：`400 ARTIFACT_BUCKET_REGION_MISMATCH`；
   - 其他失败（凭据无效、没有权限、网络错误）：`502 ARTIFACT_BUCKET_CHECK_FAILED`，
     消息里带脱敏后的 Provider 错误码和 RequestId。
4. **写入（短事务）**：插入 `artifact_repository`，`status=ACTIVE`。名称与已有制品库冲突时
   返回 `409 ARTIFACT_REPOSITORY_NAME_EXISTS`，以唯一索引为准。
5. 返回 `201`。

说明：

- 第 3 步访问 TOS，期间线程上不能有数据库事务，也不能占着池化连接。
- 新建不向 Bucket 写入任何对象，所以写权限不在这时验证。Connection 缺少 `PutObject` 权限
  时，会在第一次上传时以 `ARTIFACT_STORAGE_FAILED` 暴露。
- 接口不是幂等的：同名的第二次请求返回 `409`。
- `HeadBucket` 对"不存在""无权限""Region 不一致"的实际返回需要在合同测试中确认，上面的
  映射以实测为准。

### 6.3 新建之后

- 制品库立即可用：可以上传制品，也可以被流水线的触发源引用，不要求先有流水线。
- 名称、类型、Connection、Region、Bucket、Prefix 不可修改。要换类型或存储位置，只能新建
  另一个制品库。
- 删除只在"没有任何制品，且没有流水线引用"时允许，否则返回
  `409 ARTIFACT_REPOSITORY_IN_USE`。删除只移除 Firefly 里的记录，不触碰 Bucket。

### 6.4 不自动创建 Bucket

新建制品库只是在 Firefly 里建立一个指向已有 Bucket 的资源，Firefly 不调用 `CreateBucket`：

- 创建 Bucket 需要的权限远大于制品库日常所需的对象读写权限，会破坏第 13 节的最小权限；
- 创建 Bucket 还要决定存储类型、版本控制和访问权限，这些应由管理员统一规划；
- 多个制品库可以共用一个 Bucket，用前缀区分，不需要一库一桶。

因此 Bucket 由管理员事先建好并保持私有（火山文档第 7.5 节）。Firefly 不检查 Bucket 的访问
权限设置。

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
  "https://<firefly>/api/artifacts/repositories/<repositoryId>/uploads/1.8.2/"
```

- `repositoryId` 是制品库的 `public_id`。
- `version` 是这次上传的版本号。`fileName` 是上传的文件名，只用来得出上传名和扩展名
  （见 7.2）。
- 请求体是文件原始字节，不使用 multipart。
- 必须带 `Content-Length`，否则返回 `411 ARTIFACT_LENGTH_REQUIRED`。这样可以在读取请求体
  之前拒绝超限文件，并把长度传给 TOS。
- `X-Firefly-Sha256` 可选。提供时，Firefly 把它与自己算出的值比较，不一致则上传失败
  （`400 ARTIFACT_CHECKSUM_MISMATCH`）；用来发现从上传方到 Firefly 这一段的传输损坏。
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
- 对象 Key 只由通过校验的字段拼接而成，不接受调用方直接指定 Key，也不会被当作本地路径
  使用。

### 7.3 重名与覆盖

| 制品库里的同名制品 | 结果 |
| --- | --- |
| 不存在 | 新建制品，`201` |
| 存在，但上传名或版本与本次不同 | `409 ARTIFACT_NAME_CONFLICT`，原制品不变 |
| 存在，是正式版本 | `409 ARTIFACT_ALREADY_EXISTS`，原制品不变 |
| 存在，是 SNAPSHOT | 覆盖，`200` |

覆盖的含义：

- 新增一个修订，制品改为指向它。列表、详情和执行时的选择从此只看到新内容。
- 旧修订的记录和它在 TOS 中的对象都保留。已经选中旧内容的构建（包括还没运行到部署 Job
  的，以及以后重试的）继续部署它当时固定的那个修订。
- 旧修订只出现在上传历史里（见第 8 节），不能再被选中。

代价是存储：SNAPSHOT 每上传一次，Bucket 里就多一个对象，而本次没有清理手段。上传频繁、
文件又大时需要留意；旧内容的清理留到以后设计（见 17.3）。

没有采用"覆盖成功后立即删除旧对象"：那样存储不会增长，但已经选中旧内容、还没部署的构建会在
部署时以 `ARTIFACT_OBJECT_MISSING` 失败，一次覆盖就能打断正在运行的构建。

正式版本没有"强制覆盖"的开关，本次也不能删除制品：传错了只能换一个版本号重新上传。

### 7.4 对象 Key

```text
<key_prefix><上传名>/<版本>/<uploadId>/<制品名>
```

例如 `order-artifacts/order-service/1.8.2/<uploadId>/order-service-1.8.2.jar`。

`uploadId` 是每次上传随机生成的标识。把它放进 Key 里，使每次上传写入各自的对象：两个上传
即使同时进行，也不会写到同一个 Key 上；覆盖 SNAPSHOT 时，旧对象也不会被改写。

### 7.5 流程

1. **校验请求**：按 7.2 得出上传名、制品名和是否 SNAPSHOT；检查 `Content-Length`（存在、
   大于 0、不超过上限）和并发上限。此时还没有读取请求体。
2. **预检（短读取）**：读取制品库，不存在或不是 `ACTIVE` 时返回
   `404 ARTIFACT_REPOSITORY_NOT_FOUND`。按制品名查已有制品，按 7.3 判断；结果是 `409` 时
   直接返回。这一步只是为了不白传一遍文件，最终以第 5 步为准。
3. **转存（无事务）**：`GOLANG` 库先读请求体的前 4 个字节，不是 ELF 文件头时返回
   `400 ARTIFACT_FILE_TYPE_NOT_ALLOWED`，不向 TOS 写入。然后生成 `uploadId`，解密
   Connection，把请求体流式写入 TOS。读取过程中同时计算 SHA-256 并计数；实际字节数与
   `Content-Length` 不符则失败（`400 ARTIFACT_UPLOAD_INCOMPLETE`）。TOS 返回错误时为
   `502 ARTIFACT_STORAGE_FAILED`。
4. **核对（无事务）**：与 `X-Firefly-Sha256` 比较（如提供）；调用 `HeadObject` 确认对象
   大小，取回 ETag 和 VersionId。
5. **登记（短事务）**：按制品名读取制品行。
   - 不存在：插入制品行和它的第一个修订，返回 `201`。插入时如果撞上唯一索引（另一个请求
     刚刚新建了同名制品），回滚并重新执行这一步，这时走下面"已存在"的分支。
   - 已存在：先对这一行加锁（`SELECT ... FOR UPDATE`），再按 7.3 判断。结果是 `409` 时
     不登记；是覆盖时插入新修订，并把制品行的 `current_revision_id` 和 `uploaded_at`
     指向它，返回 `200`。
6. **失败处理**：第 3～5 步任何失败或被拒绝，都尽力删除本次写入的对象。索引里没有需要
   回滚的东西。

说明：

- 第 3、4 步期间线程上不能有数据库事务，也不能占着池化连接。实现时用与 `PluginExecutor`
  相同的检查在入口处断言，避免以后回归成"事务包住整个上传"。
- 索引只在第 5 步变化，而且是在对象已经完整写入并核对之后。所以没有"上传中"的状态，不需要
  占位、超时和接管。
- 第 5 步只对已经存在的行加锁，不对不存在的制品名做加锁读：后者在 MySQL 默认隔离级别下
  会留下间隙锁，两个同时新建的请求会互相死锁。
- 两个请求同时上传同一个正式版本时，先登记的成功，后登记的得到 `409`，它写入的对象被删除。
- 两个请求同时覆盖同一个 SNAPSHOT 时都会成功，各留下一个修订，制品指向后登记的那一个。

### 7.6 限制

- **大小上限**：默认 1 GiB，可配置，但不得超过 5 GB；超过上限返回 `413 ARTIFACT_TOO_LARGE`。
  TOS 的 `PutObject` 单次上传有上限（官方文档有 5GB 和 5GiB 两种写法，这里按较小的 5 GB
  取），本次不做分片上传。配置值超过 5 GB 时启动失败。
- **并发上限**：默认同时 4 个上传。每个上传在整个传输期间占用一个请求线程，超过上限直接
  返回 `429 ARTIFACT_UPLOAD_BUSY`，不排队。
- 不落本地临时文件；内存占用与文件大小无关。

### 7.7 不一致的情况

| 情况 | 结果 | 处理 |
| --- | --- | --- |
| 上传中途失败 | 索引没有变化，可能残留对象 | 尽力删除；删除失败则成为孤儿对象 |
| Firefly 在上传期间崩溃 | 索引没有变化，可能残留对象 | 成为孤儿对象 |
| 登记时被拒绝（同名正式版本已存在） | 索引没有变化 | 尽力删除本次写入的对象 |
| 对象被外部删除或替换 | 索引仍然指向它 | 生成下载地址时发现并失败（见 10.2） |
| 对象被直接放进 Bucket | 不在索引中 | 不属于制品库，不可见 |

本次不做孤儿对象清理。孤儿对象与正常对象在同一个前缀下，不能用 Bucket 生命周期规则
区分，只能通过对比 Bucket 列表和索引找出。它们的数量以失败的上传次数为上限。

被覆盖的 SNAPSHOT 旧内容不是孤儿对象：它们在 `artifact_revision` 里有记录（见 7.3）。

## 8. 查询

所有查询的结果直接来自索引，只包含已经上传成功的制品。

- **制品列表**：制品库下的全部制品，按当前内容的上传时间倒序，分页；可以用 `uploadName`
  参数过滤。每一项包含 `artifactName`、`uploadName`、`version`、`snapshot`、`sizeBytes`、
  `sha256`、`uploadedAt`、`uploadedBy`。
- **制品详情**：按制品名查询单个制品，字段同上。
- **上传历史**：一个制品的全部修订，按上传时间倒序。每一项包含 `sha256`、`sizeBytes`、
  `uploadedAt`、`uploadedBy` 和 `current`（是否当前内容）。正式版本只有一项。它用来回答
  "这个 SNAPSHOT 被覆盖过几次"和"某次构建部署的是哪一份"（按 SHA-256 对照）。
- **流水线可选制品**：按流水线解析它的触发源配置，分页返回这条流水线执行时可以选择的
  制品，也就是它的可选范围：最近的 N 个（见 9.3），按上传时间倒序。触发源没有限定上传名时
  可以用 `uploadName` 参数过滤；过滤在这 N 个之内进行，不会带出范围以外的制品。每一项的
  字段与制品列表相同。响应同时带上制品库的引用、名称和类型，触发源限定的上传名（没有限定
  时为空），以及 N 的当前值，供执行页面展示。

响应不包含对象 Key、Bucket、ETag、预签名地址和任何凭据信息。

## 9. 触发源接入

### 9.1 新的触发源类型

`TriggerOrigin` 增加 `ARTIFACT`。`pipeline_config.trigger_origin` 是 `VARCHAR`，按枚举名
保存，不需要改表。

新增两个实现，接入现有的 `OriginCenter` 和 `TriggerCenter`：

- `ArtifactTriggerOriginServiceImpl implements ITriggerOrigin`；
- `ArtifactTrigger extends AbstractTrigger<ArtifactTriggerEntity, ArtifactMessageEntity>`。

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

`saveTriggerOrigin()` 的校验：

- `repositoryId` 必填，对应的制品库存在且为 `ACTIVE`，否则
  `400 ARTIFACT_REPOSITORY_NOT_FOUND`；
- `uploadName` 可选；提供时必须符合 7.2 对上传名的要求（长度和字符集），但不要求此时已有
  这个上传名的制品；
- `triggerModel` 必须是 `MANUAL`，否则 `400 ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED`；
- `branchPattern` 不适用，忽略。

校验通过后写入 `artifact_trigger_config`。`originInfo` 里没有任何凭据。

一条流水线只能选择一个制品库，选定后不能更换：本次没有修改流水线的接口，要换制品库只能
新建流水线。被流水线引用的制品库不能删除（见 6.3）。

### 9.3 可选范围：最近 N 个制品

执行流水线时，不是制品库里的所有制品都能选，只能选最近的 N 个。N 默认 100，写在配置文件里
（见第 12 节），对所有流水线生效。

"最近 N 个"按下面的方式确定：

1. 先确定这条流水线的范围：它的制品库下的全部制品；触发源限定了上传名时，只算这个上传名的
   制品。
2. 在这个范围内按当前内容的上传时间倒序排列（`uploaded_at` 相同时按 `id` 倒序），取前 N
   个。

说明：

- SNAPSHOT 制品可以选。它和正式版本放在一起排序，一起计入这 N 个，没有区别对待。
- 排序用的是当前内容的上传时间，所以 SNAPSHOT 被覆盖之后会重新排到最前面。
- 限定了上传名的流水线，N 个只在这个上传名里算。没有限定时，N 个是整个制品库合在一起算的：
  制品库被多个应用共用时，上传少的应用可能一个制品都排不进来。这样的流水线建议限定上传名。
- 范围在用到的时候现算，不单独保存。有新制品上传之后，排在最后的那个随即退出范围。
- 这个限制只管"执行时能选什么"：
  - 制品库自己的制品列表不受影响，仍然能看到全部制品；
  - 已经触发的构建不受影响，它们用的是触发时保存的快照，即使那个制品后来退出了范围；
  - 退出范围的制品仍然留在制品库和 TOS 里，它不是清理规则。

"流水线可选制品"接口（见第 8 节）和手动执行时的校验（见 9.4）使用同一个范围：列表里没有
的制品，提交时也不会被接受。

### 9.4 手动执行

`PipelineBuildRequest` 增加一个字段 `triggerInput`（`JsonNode`），含义由触发源自己解释，
与创建时的 `originInfo` 对应；其他触发源不使用它，对 `ARTIFACT` 触发源则是必填的。
`PipelineBuildDto` 原样携带它。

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

`ArtifactTriggerOriginServiceImpl.buildMessage()` 在现有的建单事务里完成选择：

1. 按 `pipelineID` 读取 `artifact_trigger_config`；
2. 按"制品库 + 制品名"读取 `artifact`，必须存在；
3. 触发源限定了上传名时，这个制品的上传名必须与它相同；
4. 这个制品必须在可选范围内（见 9.3）；
5. 返回 `ArtifactMessageEntity`，其中只带 `artifactId` 和此刻的 `currentRevisionId`。

第 4 步不需要把 N 个制品都读出来：只要数一下范围内比它更新的制品（`uploaded_at` 更晚，
或者相同而 `id` 更大）有没有达到 N 个。查询带 `LIMIT N`，走 `artifact` 表已有的索引，
代价不随制品库里的制品总数增长。

随后 `ArtifactTrigger.saveRealTrigger()` 在同一个事务里按这个修订 ID 读取修订，把快照写入
`artifact_trigger`。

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
- 选中 SNAPSHOT 时，固定的是触发这一刻的当前修订，之后的覆盖不影响本次构建。要部署新上传
  的内容，需要重新执行流水线。
- 整个过程只访问数据库，不调用 TOS（见 2.8）。
- 任何校验失败都抛出 `ArtifactException`，事务回滚，不留下 Pipeline Build、Stage Build、
  Job Build 或触发记录。
- 请求里的 `triggerOrigin` 必须与流水线配置一致，不一致返回 `400`，不能落到 `500`。
- 客户端只提交制品名，不接受客户端提交的对象 Key、大小、ETag 或 SHA-256。
- 制品信息不进入 Kafka：`TriggerPipelineMessage` 仍然只带构建 ID，插件按构建 ID 取快照。

## 10. 向部署插件提供制品

### 10.1 接口

```java
public interface ArtifactDeliveryService {

    /** 本次构建所选制品的快照；构建不是由制品库触发时返回空。 */
    Optional<SelectedArtifact> findSelectedArtifact(Long pipelineBuildID);

    /**
     * 核对对象仍与快照一致，并生成只允许 GET 该对象的短期下载地址。
     * 会访问 TOS，必须在事务之外调用。
     */
    ArtifactDownload prepareDownload(Long pipelineBuildID, Duration ttl);
}
```

- `SelectedArtifact`：制品名、上传名、版本、扩展名、是否 SNAPSHOT、大小、SHA-256、触发
  记录 ID。
- `ArtifactDownload`：预签名地址、过期时间，以及上面的制品名、大小、SHA-256。它的
  `toString()` 不输出地址。
- 制品库只给出扩展名，怎么处理由部署插件决定，沿用火山文档第 7.3 节的规则：
  `.tar.gz` 按 `TAR_GZ` 解压，`.zip` 按 `ZIP` 解压，其余（`.jar`、`.war` 和没有扩展名的
  二进制）按 `FILE` 作为单个文件交付。
- `GOLANG` 的二进制下载到目标机后没有可执行权限，需要在部署时补上（见第 15 节）。
- 上传名和扩展名单独给出，是为了让部署脚本可以使用不随版本变化的文件名，例如
  `order-service.jar`。
- 插件运行时拿到的是 `jobBuildID`，按 `job_build → stage_build → pipeline_build` 取得
  `pipelineBuildID`。

### 10.2 生成下载地址

`prepareDownload()` 的步骤：

1. 读取 `artifact_trigger` 快照和制品库的 Connection（短读取，不开长事务）；
2. 对快照里的 `object_key`（以及 `object_version_id`，如有）调用 `HeadObject`：
   - 对象不存在：`ARTIFACT_OBJECT_MISSING`；
   - 大小或 ETag 与快照不一致：`ARTIFACT_OBJECT_CHANGED`；
3. 生成预签名 GET：有 VersionId 时绑定 VersionId，否则带 `If-Match: <ETag>`；有效期由
   调用方传入，默认 10 分钟。

预签名地址只交给调用方用于渲染部署命令，不写日志、数据库、Kafka，也不出现在任何接口响应里。

虚拟机下载后仍要按快照里的大小和 SHA-256 校验（火山文档第 8.4 节）。这是最后一道防线：
即使对象在核对之后、下载之前被替换，部署也会失败，而不是部署错误的内容。

## 11. API

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/artifacts/repositories` | 新建制品库（见第 6 节） |
| `GET` | `/api/artifacts/repositories` | 分页查询制品库 |
| `GET` | `/api/artifacts/repositories/{repositoryId}` | 查询单个制品库 |
| `DELETE` | `/api/artifacts/repositories/{repositoryId}` | 删除制品库，仅当没有任何制品且没有流水线引用 |
| `PUT` | `/api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}` | 上传制品（见第 7 节） |
| `GET` | `/api/artifacts/repositories/{repositoryId}/artifacts` | 制品列表（分页，可按 `uploadName` 过滤） |
| `GET` | `/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}` | 制品详情 |
| `GET` | `/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}/revisions` | 上传历史 |
| `GET` | `/api/artifacts/pipelines/{pipelineId}/artifacts` | 该流水线执行时可选的制品（最近 N 个，分页） |
| `POST` | `/create/pipeline` | 已有接口；`originInfo` 选择制品库 |
| `POST` | `/manual_trigger/pipeline` | 已有接口；`triggerInput` 提交所选制品 |

查询接口里制品不存在时返回 `404 ARTIFACT_NOT_FOUND`。

## 12. 配置项

```yaml
firefly:
  artifact:
    upload:
      max-size: ${ARTIFACT_UPLOAD_MAX_SIZE:1GB}
      max-concurrent: ${ARTIFACT_UPLOAD_MAX_CONCURRENT:4}
    download:
      presign-ttl: ${ARTIFACT_DOWNLOAD_PRESIGN_TTL:10m}
    trigger:
      selectable-limit: 100
```

`trigger.selectable-limit` 是执行流水线时可以选择的制品数量，也就是 9.3 里的 N。

- 它的值直接写在 `application.yaml` 里，不像上面三项那样引用环境变量；要改就改配置文件，
  改完重启生效。
- 必须是正整数，否则启动失败。
- 对所有流水线生效，不能按流水线或制品库单独设置。

TOS 的连接超时、读超时和 Endpoint 规则沿用火山文档第 13 节的 `firefly.volcano.tos.*`。

## 13. IAM 最小权限

制品库使用的 Connection 只需要对目标 Bucket 的下列权限：

```text
tos:HeadBucket
tos:PutObject
tos:HeadObject
tos:GetObject
tos:GetObjectVersion
tos:DeleteObject
```

- `HeadBucket` 只在新建制品库时使用。
- `GetObject`、`GetObjectVersion` 用于让预签名 GET 生效。
- `DeleteObject` 只用于清理上传失败或被拒绝时自己写入的对象；不授予时上传仍可用，只是会
  多留孤儿对象。
- 不需要 `tos:ListObjects`。

## 14. 错误码

```text
ARTIFACT_REPOSITORY_NOT_FOUND
ARTIFACT_REPOSITORY_INVALID
ARTIFACT_REPOSITORY_NAME_EXISTS
ARTIFACT_REPOSITORY_IN_USE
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
ARTIFACT_SELECTION_REQUIRED
ARTIFACT_SELECTION_INVALID
ARTIFACT_SELECTION_NOT_ALLOWED
ARTIFACT_SELECTION_OUT_OF_RANGE
ARTIFACT_AUTOMATIC_TRIGGER_UNSUPPORTED
ARTIFACT_OBJECT_MISSING
ARTIFACT_OBJECT_CHANGED
```

错误响应只返回错误码和脱敏消息，不返回凭据、对象 Key 或预签名地址。

## 15. 需要同步修改的火山文档条目

| 火山文档 | 变化 |
| --- | --- |
| 1.1、2.5 | "从 Job 配置的 TOS Prefix 选择最近 10 个制品"改为"从触发源引用的制品库里最近 N 个制品中选择"（见本文 9.3） |
| 5.1 | TOS 客户端增加 `headBucket`、`putObject`、`deleteObject`；Firefly 不再使用 `listObjects` |
| 6.3 | 制品的凭据来自制品库的 Connection；Pipeline Binding 是否保留给 ECS 使用需要另行决定（见 17.2） |
| 7.1～7.4 | 由本文第 7～9 节取代。其中按扩展名推断 `artifact_handling` 的规则保留，输入改为制品快照里的扩展名 |
| 7.5 | 规则保留，由 `ArtifactDeliveryService.prepareDownload()` 实现 |
| 8.3 | `VOLCANO_DEPLOY` 的配置去掉 `artifactSource` |
| 8.4 | `GOLANG` 制品是可执行文件：按 `FILE` 放入发布目录后要加可执行权限，由 Bootstrap 统一做还是留给部署脚本，在火山文档中决定 |
| 9.2 | `volcano_artifact_selection` 由 `artifact_trigger` 取代 |
| 9.3 | `artifact_selection_id` 改为引用 `artifact_trigger`；同一个制品可以被多个部署 Job 使用，对应的唯一索引要去掉 |
| 11 | 第 3、4 条（`jobInputs`、`JobBuildContext.artifactSelectionId`）由 `triggerInput` 取代 |
| 12 | 去掉 TOS 对象列表、对象元数据和"最近 10 个制品"三个接口 |
| 14 | 去掉 `tos:ListObjects`，增加 `tos:HeadBucket`、`tos:PutObject`、`tos:DeleteObject` |
| 15 | `ARTIFACT_SCAN_LIMIT_EXCEEDED`、`TOS_CHECKSUM_MISSING`、`TOS_URI_INVALID` 不再需要；`TOS_OBJECT_NOT_FOUND`、`TOS_OBJECT_CHANGED` 由本文的 `ARTIFACT_OBJECT_MISSING`、`ARTIFACT_OBJECT_CHANGED` 取代 |

包含 `VOLCANO_DEPLOY` Job 的流水线，触发源必须是 `ARTIFACT`；这条校验放在创建流水线时，
属于部署插件的配置校验。

## 16. 测试

### 16.1 单元测试

- 制品名生成：7.2 示例表里的每一行；三种类型各自允许和不允许的文件名，`.tar.gz` 按整体
  匹配，`GOLANG` 的上传名不能带 `.`；末尾版本号的去除；扩展名的大小写；`-SNAPSHOT` 的
  判定，以及大小写写错时的拒绝；长度边界；对象 Key 拼接。
- ELF 文件头的识别：正常的 ELF、Mach-O、PE，以及不足 4 个字节的文件。
- 流式读取：SHA-256 计算、字节数与 `Content-Length` 不符、超过大小上限。
- 触发时的上传名限定：限定、未限定、不匹配。
- 新建制品库的字段规则：名称、类型、`keyPrefix` 的合法与非法取值，以及省略时的默认值。
- `ArtifactDownload.toString()` 不含地址。
- `selectable-limit` 小于 1 时启动失败。

### 16.2 集成测试

Testcontainers MySQL 加一个假的 `ArtifactStorage`：

- 新建制品库：三种类型都能成功落库；缺少类型或类型未知返回 `400`；名称重复返回 `409`；Connection
  不存在、Bucket 不存在、Region 不一致、检查失败时返回对应错误且不落库；检查 Bucket 期间
  线程上没有数据库事务。
- 删除制品库：有制品或被流水线引用时返回 `409`。
- 上传成功后可以查到制品，大小和 SHA-256 正确；文件名带不带版本号，得到的都是同一个
  制品名。
- 不符合制品库类型要求的文件被拒绝，且没有向存储写入；三种类型各验证一次，`GOLANG` 库
  另外验证文件头不是 ELF 的情况。
- 正式版本再次上传返回 `409`，原制品和它的对象不变，且没有访问存储（预检命中）。
- SNAPSHOT 再次上传返回 `200`：制品指向新修订，大小和 SHA-256 更新；旧修订和它的对象
  仍在。
- 两个请求同时新建同一个正式版本：只有一个成功，索引指向成功者写入的对象，另一个写入的
  对象被删除。
- 两个请求同时覆盖同一个 SNAPSHOT：都成功，留下两个修订，制品指向后登记的那个。
- 制品名相同而上传名、版本的拆分不同：返回 `409 ARTIFACT_NAME_CONFLICT`，原制品不变。
- 存储中途失败：索引没有任何变化，可以立即重新上传。
- 调用存储期间线程上没有数据库事务。
- 并发上传数超过上限返回 `429`。
- 制品列表的排序、分页和按上传名过滤；上传历史的顺序和 `current` 标记；带 `.` 的制品名
  在路径里被完整匹配。
- 创建 `ARTIFACT` 触发源的流水线；缺少 `repositoryId`、制品库不存在、`AUTOMATIC` 都被拒绝，
  且不留下流水线配置。
- 手动执行：缺少选择、制品不存在、不符合上传名限定时返回对应错误，且不留下任何构建记录。
- 手动执行只能选到本流水线制品库里的制品：另一个制品库里有同名制品时仍返回 `404`；
  `triggerInput` 带有 `repositoryId` 等多余字段时返回 `400`。
- 流水线可选制品接口：只返回本流水线制品库下的制品，遵守上传名限定，分页正确。
- 可选范围：制品数量超过 N 时，流水线可选制品接口只返回最近的 N 个，分页和 `uploadName`
  过滤都在这 N 个之内；触发源限定了上传名时，N 个只在这个上传名里算；制品库自己的制品
  列表仍然返回全部。
- 手动执行与可选范围：选择第 N 个成功；选择第 N+1 个返回
  `400 ARTIFACT_SELECTION_OUT_OF_RANGE`，且不留下任何构建记录；再上传一个新制品之后，
  原来的第 N 个也被拒绝；范围外的 SNAPSHOT 被覆盖之后重新可选。
- 已经触发的构建选中的制品退出范围之后，`prepareDownload()` 仍然成功。
- 手动执行成功后 `artifact_trigger` 与构建一一对应，快照字段与当时的当前修订一致。
- 选中 SNAPSHOT 触发之后再覆盖它：已有构建的快照不变，`prepareDownload()` 给出的仍是旧
  修订的对象；新触发的构建拿到新修订。
- `prepareDownload()`：对象不存在、大小或 ETag 变化时失败；正常时按 VersionId 或 ETag
  生成地址。

### 16.3 合同测试（真实 TOS）

- `HeadBucket`：Bucket 存在、不存在、凭据无权限、Region 不一致时的实际返回，据此确认
  6.2 中的错误映射。
- 流式 `PutObject`、`HeadObject`、预签名 GET，分别在开启和未开启版本控制的 Bucket 上验证。
- 预签名地址只能 `GET` 指定对象，过期后失效。
- 接近大小上限的文件上传。
- 只授予第 13 节权限的凭据可以完成全部操作。

## 17. 待确定事项

1. **接口保护方式**。项目目前没有任何登录和鉴权。上传接口决定了"什么内容会被部署"，
   新建制品库和手动执行同样敏感，上线前必须受保护。建议第一版用共享管理令牌；尚未决定。
   `created_by`、`uploaded_by`、`selected_by` 三列在有身份来源之前写空字符串。
2. **ECS 凭据放在哪里**。制品库有了自己的 Connection 之后，火山文档里的 Pipeline Binding
   只剩下给 ECS 用。是保留它，还是让部署 Job 自己引用 Connection，在火山文档中决定。
3. **清理和保留策略**。包括被覆盖的 SNAPSHOT 旧内容、上传失败留下的孤儿对象，以及删除
   制品。本次都不做，需要时另行设计；旧内容在 `artifact_revision` 里有记录，届时可以按
   "没有被任何构建引用、且早于某个时间"来挑选。

## 18. 实施顺序

前置：火山文档实施顺序的第 1、2 步（`firefly-volcano` 模块、Connection 加密存储）。

1. TOS 客户端补充 `headBucket`、`putObject`、`deleteObject`；`ArtifactStorage` 及其假实现。
2. `artifact_repository`、`artifact`、`artifact_revision` 三张表；新建制品库；制品名生成；
   上传与覆盖。
3. 制品列表、制品详情和上传历史接口。
4. `ARTIFACT` 触发源：创建流水线、`triggerInput`、`artifact_trigger`。
5. `ArtifactDeliveryService`。
6. 单元、集成和合同测试。

完成后，部署插件按火山文档接入 `ArtifactDeliveryService`。

## 19. 完成标准

- 制品库可以独立于流水线新建：新建时指定类型并核对 Bucket，成功后立即可以用一条 `curl`
  命令上传制品。
- 新建制品库时可以选 `JAVA`、`GOLANG`、`PYTHON` 三种类型，每种只接受自己允许的文件；
  制品名由上传名和版本号拼成，在制品库内唯一。
- 每个制品都有 Firefly 计算的 SHA-256；正式版本不能被覆盖，SNAPSHOT 可以覆盖。
- 覆盖 SNAPSHOT 不影响已经触发的构建：它们部署的仍是触发时固定的内容。
- 上传期间不持有数据库事务和连接；大小和并发有上限；不落本地临时文件。
- 并发上传、中途失败和进程崩溃都不会让索引指向不完整或内容对不上的对象。
- 查询只读索引，不调用 `ListObjects`。
- 流水线创建时必须选择一个制品库；每次手动执行时必须且只能在这个制品库下选择一个制品，
  后端生成不可变快照。
- 执行时只能选到最近的 N 个制品（N 默认 100，可以在配置文件里修改）；可选制品列表和触发时
  的校验使用同一个范围。
- 选择校验失败时不留下任何构建记录；触发过程不调用 TOS。
- 部署插件可以按构建取得制品快照和单对象预签名地址；对象缺失或被替换时明确失败。
- AK/SK 和预签名地址不出现在流水线配置、Kafka、日志和接口响应中。
