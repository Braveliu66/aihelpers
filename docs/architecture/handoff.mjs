// Pure helpers for the existing Sandglass MCP responses. No storage, network or credentials.
export function summary(hits, marker, expectedId) {
  if (!/^\[SG[a-z0-9]{12}\]$/i.test(marker) || hits.length!==1) return null
  const [{id,project,snippet}]=hits
  if (project!=='AIHelper'||!id||id!==expectedId||typeof snippet!=='string') return null
  const pieces=snippet.split(marker)
  if (pieces.length!==2) return null
  const end=pieces[1].indexOf('〔完〕')
  if (end<0) return null
  const raw=pieces[1].slice(0,end)
  if (/[\r\n]|\[SG[a-z0-9]{12}\]/i.test(raw)) return null
  const body=raw.trim()
  return body && body.length<=96 ? {id,body} : null
}

// Merge into the latest project read. A write still needs an immediate independent reread.
export function mergeTopic(before, latest, key, replacement) {
  const prefix=key+'｜'
  const marker=replacement.match(/\[SG[a-z0-9]{12}\]$/i)?.[0]
  if (!key || /[｜\r\n]/.test(key) || /[\r\n]/.test(replacement) ||
      !replacement.startsWith(prefix) || !marker)
    throw Error('无效专题行')
  const lines=text=>text ? text.split('\n') : []
  function find(text) {
    const rows=lines(text).filter(s=>s.startsWith(prefix))
    if (rows.length>1) throw Error('重复专题，先核对原记录')
    return rows[0]
  }
  const current=find(latest)
  if (current===replacement) return latest
  if (current!==find(before)) throw Error('同一专题已更新，重新核对')
  if (latest.toLowerCase().includes(marker.toLowerCase())) throw Error('摘要标记已使用，请核对原记录')
  const next=lines(latest)
  if (current) next[next.indexOf(current)]=replacement
  else next.push(replacement)
  const result=next.join('\n')
  if (result.length>500) throw Error('现场过长，保留原记录，先压缩本题')
  return result
}
