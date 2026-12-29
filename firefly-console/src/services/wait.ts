// 等一会儿：让出主线程，比如先让“正在计算”显示出来
export const wait = (ms: number): Promise<void> => new Promise((r) => setTimeout(r, ms))
