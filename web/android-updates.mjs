import { lstat } from 'node:fs/promises'
import { createReadStream } from 'node:fs'
import { join } from 'node:path'
import { pipeline } from 'node:stream/promises'

// 独立只读目录，不从网页构建产物、会话卷或用户上传区取文件。
export async function serveUpdate(req, res, directory = '/student-updates') {
  if (req.method !== 'GET' && req.method !== 'HEAD') return res.writeHead(405).end()
  const match = /^\/android\/(latest\.json|WenXiaoDong-\d{1,6}\.\d{1,6}(?:\.\d{1,6})?\.apk)$/.exec(req.url)
  if (!match) return res.writeHead(404).end()
  const name = match[1]
  const manifest = name === 'latest.json'
  const file = join(directory, name)
  try {
    const info = await lstat(file)
    if (!info.isFile() || info.size < 1 || info.size > (manifest ? 16384 : 268435456)) return res.writeHead(404).end()
    res.writeHead(200, {
      'Content-Type': manifest ? 'application/json; charset=utf-8' : 'application/vnd.android.package-archive',
      'Content-Length': info.size,
      'Cache-Control': manifest ? 'no-store' : 'public,max-age=86400,immutable',
      ...(!manifest && { 'Content-Disposition': 'attachment; filename="' + name + '"' }),
    })
    if (req.method === 'HEAD') return res.end()
    await pipeline(createReadStream(file), res)
  } catch {
    if (!res.headersSent) return res.writeHead(404).end()
    res.destroy()
  }
}
