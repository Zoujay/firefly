// 部署记录里的错误码（deployments[].errorCode）：[发生了什么, 接下来怎么做]。
// 和 docs/firefly-volcano-tech-design.md 第 15 节“记在部署记录里的”那张表一一对应；ARTIFACT_* 是取下载地址时
// 制品库服务返回的（docs/firefly-artifact-repository-tech-design.md 第 10.3 节和第 14 节）。用到它的地方都有自己的兜底文字
export const CODE_ZH: Record<string, [string, string]> = {
  VOLCANO_DEPLOY_SCRIPT_FAILED: ['部署脚本以非 0 退出。', '实例上的 current 已切回上一个版本。先看下面的输出找原因；如果是环境问题，修好后可以重试。'],
  VOLCANO_DEPLOY_LOCKED: ['同一台机器上，这个应用的另一次部署还没有结束（退出码 201）。', '等那次部署结束后再重试。'],
  VOLCANO_DEPLOY_TOOL_MISSING: ['目标机器缺少必需的命令（退出码 202）。', '按输出装好缺少的工具后重试。'],
  VOLCANO_DEPLOY_DOWNLOAD_FAILED: ['实例从 TOS 下载制品失败（退出码 203）。', '检查实例的出网和 TOS 访问后重试。'],
  VOLCANO_DEPLOY_VERIFY_FAILED: ['下载到的文件大小或 SHA-256 与快照不一致（退出码 204）。', '确认制品没有被改动后，重新触发一次。'],
  VOLCANO_DEPLOY_PREPARE_FAILED: ['创建目录、解包、放置或切换 current 失败（退出码 205）。', '检查磁盘空间和目录权限后重试。'],
  VOLCANO_DEPLOY_COMMAND_TIMEOUT: ['没有在 timeoutSeconds 内完成。', '流水线不能修改；需要更长的超时，请新建一条流水线。'],
  VOLCANO_DEPLOY_DELIVERY_TIMEOUT: ['命令一直没有送达实例，目标机器没有任何变化。', '确认云助手在线后重试。'],
  VOLCANO_DEPLOY_COMMAND_FAILED: ['命令失败了，但没有退出码。', '看一下云助手返回的错误信息，再决定是否重试。'],
  VOLCANO_DEPLOY_RESULT_UNKNOWN: ['截止时间前没有拿到结果，目标可能其实已经部署好了。', '先到机器上人工确认；重试可能让脚本执行两次。'],
  VOLCANO_DISPATCH_UNKNOWN: ['不确定命令是否已经发出（没有重发）。', '先到机器上人工确认；重试可能让脚本执行两次。'],
  VOLCANO_DEPLOY_ARTIFACT_MISSING: ['这次执行没有制品快照。', '重试没有用，请重新触发。'],
  ARTIFACT_OVERWRITTEN: ['选中的 SNAPSHOT 在选择之后被重新上传了。', '重试没有用，请重新触发。'],
  // 下面这些都发生在命令发出之前，目标机器没有任何变化
  VOLCANO_NOT_CONFIGURED: ['流水线服务没有配置 ECS 凭据，命令没有发出。', '在流水线服务上配置好火山引擎凭据后重试。'],
  VOLCANO_INSTANCE_NOT_ALLOWED: ['实例已经不在允许部署的白名单里，命令没有发出。', '把实例加回 allowed-instance-ids 后重试；不再部署到这台机器，就新建一条流水线。'],
  VOLCANO_COMMAND_INVALID: ['下载地址、请求头或制品快照里有不能放进部署命令的内容，命令没有发出。', '按错误信息找原因；这类问题重试一般没有用。'],
  VOLCANO_COMMAND_TOO_LARGE: ['渲染出来的部署命令超过了大小上限，命令没有发出。', '流水线不能修改；请新建一条部署脚本更短的流水线。'],
  VOLCANO_RUN_COMMAND_REJECTED: ['火山引擎拒绝了 RunCommand，命令没有发出。', '原因见 providerErrorCode 和 providerErrorMessage，处理好后重试。'],
  ARTIFACT_OBJECT_MISSING: ['TOS 里找不到这个制品的对象，命令没有发出。', '确认 bucket 里的对象还在；对象丢了只能重新上传制品、重新触发。'],
  ARTIFACT_OBJECT_CHANGED: ['TOS 里这个制品的对象和制品库的索引对不上（大小或 ETag 变了），命令没有发出。', '重新上传这个制品，成功之后重新触发。'],
  ARTIFACT_STORAGE_FAILED: ['向 TOS 查询制品对象失败，命令没有发出。', '稍后重试。'],
  ARTIFACT_NOT_FOUND: ['制品库里已经没有这个制品，命令没有发出。', '重试没有用，请选一个现有的制品重新触发。'],
  ARTIFACT_REPOSITORY_NOT_FOUND: ['制品库已经不存在或者不可用，命令没有发出。', '重试没有用；这条流水线不能再部署，请新建一条指向现有制品库的流水线。'],
}
