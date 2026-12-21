// 表单校验用的规则：新建流水线、新建制品库和上传几个页面共用（静态页“页面：新建流水线”一节里的 RE、clen、segOk）
export const RE = {
  instanceId: /^i-[A-Za-z0-9]{1,62}$/,
  appName: /^[a-z0-9][a-z0-9_-]{0,63}$/,
  runAs: /^[a-z_][a-z0-9_-]{0,31}$/,
  seg: /^[A-Za-z0-9][A-Za-z0-9._-]*$/,
  repoName: /^[a-z0-9][a-z0-9-]*$/,
  bucket: /^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$/,
}
// 按 Unicode 字符计数（一个中文字算一个）
export const clen = (s: unknown): number => [...String(s)].length
export const segOk = (s: string, max: number): boolean => s.length >= 1 && s.length <= max && RE.seg.test(s) && !s.includes('..')
