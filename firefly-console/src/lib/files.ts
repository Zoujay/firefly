// 文件名和命令行的折行规则（静态页“精修：执行、制品库、上传”一节）；显示用的组件是 FileName、CmdBlock

// 文件名：只在“上传名-”和“版本.扩展名”之间换行，一段名字内部不断开
export function splitArtifactName(name: string, uploadName?: string | null): string[] {
  if (uploadName && name.startsWith(uploadName + '-') && name.length > uploadName.length + 1) return [uploadName + '-', name.slice(uploadName.length + 1)]
  const m = /^(.+?-)(\d[\s\S]*)$/.exec(name)
  return m ? [m[1], m[2]] : [name]
}

// 命令行切成的片段：文字、带类名的 span（nobr 整体不断开，brk 可以随处断开）、<wbr>。
// 相邻的文字合成一段，和静态页拼出来的 HTML 的文字节点一一对应
type CmdSeg = { kind: 'text'; text: string } | { kind: 'span'; cls: 'nobr' | 'brk'; text: string } | { kind: 'wbr' }
// 命令行：URL 按“/”分段换行，长的十六进制串可以随处断开，其余每个词都保持完整
export function cmdSegments(text: string): CmdSeg[] {
  const out: CmdSeg[] = []
  const pushText = (t: string) => {
    if (!t) return
    const last = out[out.length - 1]
    if (last && last.kind === 'text') last.text += t
    else out.push({ kind: 'text', text: t })
  }
  text.replace(/ \\\n/g, '\u00a0\\\n').split(/([ \t\n]+)/).forEach((tok) => {
    if (!tok || /^[ \t\n]+$/.test(tok)) { pushText(tok); return }
    const [, a, body, z] = /^("?)([\s\S]*?)("?)$/.exec(tok) as RegExpExecArray
    pushText(a)
    if (/^https?:\/\//.test(body)) body.split('/').forEach((s, i, arr) => { if (i) out.push({ kind: 'wbr' }); out.push({ kind: 'span', cls: 'nobr', text: s + (i < arr.length - 1 ? '/' : '') }) })
    else if (/^[0-9a-f]{40,}$/.test(body)) out.push({ kind: 'span', cls: 'brk', text: body })
    else out.push({ kind: 'span', cls: 'nobr', text: body })
    pushText(z)
  })
  return out
}
