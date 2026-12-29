// localStorage 里的 JSON 值；存储不可用（比如隐私模式）时读到默认值、写入被忽略
export const store = {
  get<T>(k: string, d: T): T {
    try {
      const v = localStorage.getItem(k)
      return v == null ? d : (JSON.parse(v) as T)
    } catch {
      return d
    }
  },
  set(k: string, v: unknown): void {
    try {
      localStorage.setItem(k, JSON.stringify(v))
    } catch {
      /* 存储不可用时忽略 */
    }
  },
}
