// 等一会儿：模拟请求的耗时
export const wait = (ms: number): Promise<void> => new Promise((r) => setTimeout(r, ms))
