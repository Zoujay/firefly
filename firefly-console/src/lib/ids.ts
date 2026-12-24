// 标识：真正随机的 uuid（新建、触发流水线的请求里带的 uuid）

// 64 个十六进制字符（32 个随机字节）
export function uuid64(): string {
  const a = new Uint8Array(32)
  crypto.getRandomValues(a)
  return Array.from(a, (b) => b.toString(16).padStart(2, '0')).join('')
}
