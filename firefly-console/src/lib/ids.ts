// 演示用的标识：确定性的伪随机十六进制串和真正随机的 uuid

// 确定性的伪随机十六进制串，只用来生成演示用的标识
export function hexFrom(seed: string | number, len: number): string {
  let h = 2166136261 >>> 0
  for (const c of String(seed)) h = Math.imul(h ^ c.charCodeAt(0), 16777619) >>> 0
  let out = ''
  while (out.length < len) {
    h ^= h << 13; h >>>= 0; h ^= h >>> 17; h ^= h << 5; h >>>= 0
    out += h.toString(16).padStart(8, '0')
  }
  return out.slice(0, len)
}
export const b36From = (seed: string | number, len: number): string =>
  (hexFrom(seed, len * 2).match(/../g) ?? []).map((x) => '0123456789abcdefghijklmnopqrstuvwxyz'[parseInt(x, 16) % 36]).join('').slice(0, len)
export function uuid64(): string {
  const a = new Uint8Array(32)
  crypto.getRandomValues(a)
  return Array.from(a, (b) => b.toString(16).padStart(2, '0')).join('')
}
export function uuid36(): string {
  const h = uuid64()
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-4${h.slice(13, 16)}-a${h.slice(17, 20)}-${h.slice(20, 32)}`
}
