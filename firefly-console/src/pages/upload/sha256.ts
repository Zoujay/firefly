// 在浏览器里算 SHA-256（静态页“精修：执行、制品库、上传”一节的 SHA256_K、sha256Js、hasSubtle、sha256Hex）
import { wait } from '../../services/wait'
import { isMock, type UpFile } from './logic'

// 页面里内置的 SHA-256：浏览器不是安全上下文、没有 crypto.subtle 时用它；逐块处理，不复制整个文件
const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2])
function sha256Js(bytes: Uint8Array): string {
  const H = new Uint32Array([0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19])
  const w = new Uint32Array(64)
  const block = (dv: DataView, off: number): void => {
    for (let i = 0; i < 16; i++) w[i] = dv.getUint32(off + i * 4)
    for (let i = 16; i < 64; i++) {
      const x = w[i - 15], y = w[i - 2]
      w[i] = (w[i - 16] + ((x >>> 7 | x << 25) ^ (x >>> 18 | x << 14) ^ (x >>> 3)) + w[i - 7] + ((y >>> 17 | y << 15) ^ (y >>> 19 | y << 13) ^ (y >>> 10))) | 0
    }
    let a = H[0], b = H[1], c = H[2], d = H[3], e = H[4], f = H[5], g = H[6], h = H[7]
    for (let i = 0; i < 64; i++) {
      const t1 = (h + ((e >>> 6 | e << 26) ^ (e >>> 11 | e << 21) ^ (e >>> 25 | e << 7)) + ((e & f) ^ (~e & g)) + SHA256_K[i] + w[i]) | 0
      const t2 = (((a >>> 2 | a << 30) ^ (a >>> 13 | a << 19) ^ (a >>> 22 | a << 10)) + ((a & b) ^ (a & c) ^ (b & c))) | 0
      h = g; g = f; f = e; e = (d + t1) | 0; d = c; c = b; b = a; a = (t1 + t2) | 0
    }
    H[0] += a; H[1] += b; H[2] += c; H[3] += d; H[4] += e; H[5] += f; H[6] += g; H[7] += h
  }
  const n = bytes.length, full = n - (n % 64)
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  for (let off = 0; off < full; off += 64) block(dv, off)
  // 最后不满一块的字节加上填充和长度，凑成一到两块
  const tail = new Uint8Array(n % 64 < 56 ? 64 : 128)
  tail.set(bytes.subarray(full))
  tail[n % 64] = 0x80
  const tv = new DataView(tail.buffer)
  tv.setUint32(tail.length - 8, Math.floor(n / 0x20000000))
  tv.setUint32(tail.length - 4, (n * 8) >>> 0)
  for (let off = 0; off < tail.length; off += 64) block(tv, off)
  return Array.from(H, (x) => x.toString(16).padStart(8, '0')).join('')
}
// 在浏览器里算 SHA-256：真实文件整个读进内存，优先交给 crypto.subtle；示例文件没有内容，用名字和大小代替
export const hasSubtle = (): boolean => !!(window.crypto && crypto.subtle && crypto.subtle.digest)
export async function sha256Hex(file: UpFile): Promise<string> {
  const bytes = isMock(file) ? new TextEncoder().encode(`firefly-sample:${file.name}:${file.size}`) : new Uint8Array(await file.arrayBuffer())
  if (hasSubtle()) return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), (x) => x.toString(16).padStart(2, '0')).join('')
  // 先让出一下，让“正在计算”先显示出来，再同步计算
  await wait(30)
  return sha256Js(bytes)
}
