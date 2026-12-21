// 执行状态页：失败说明里的建议用到的错误码分类和修复提示（静态页“精修：执行、制品库、上传”一节）
export const RETRY_USELESS = ['ARTIFACT_OVERWRITTEN', 'VOLCANO_DEPLOY_ARTIFACT_MISSING']
export const RETRY_RISKY = ['VOLCANO_DISPATCH_UNKNOWN', 'VOLCANO_DEPLOY_RESULT_UNKNOWN']
export const FIX_HINT: Record<string, string> = {
  VOLCANO_DEPLOY_SCRIPT_FAILED: '环境的问题到机器上修好；脚本本身写错了只能新建一条流水线，因为流水线不能修改。',
  VOLCANO_DEPLOY_LOCKED: '等同一台机器上这个应用的另一次部署结束。',
  VOLCANO_DEPLOY_TOOL_MISSING: '按输出在目标机器上装好缺少的命令。',
  VOLCANO_DEPLOY_DOWNLOAD_FAILED: '检查实例访问 TOS 的网络和出网策略。',
  VOLCANO_DEPLOY_VERIFY_FAILED: '确认制品没有被改动；大小或 SHA-256 对不上时重新触发。',
  VOLCANO_DEPLOY_PREPARE_FAILED: '检查磁盘空间和 /opt/firefly 下的目录权限。',
  VOLCANO_DEPLOY_COMMAND_TIMEOUT: '超时写在流水线里改不了；脚本确实需要更久，就新建一条超时更长的流水线。',
  VOLCANO_DEPLOY_DELIVERY_TIMEOUT: '确认实例上的云助手在线，目标机器这次没有任何变化。',
}
