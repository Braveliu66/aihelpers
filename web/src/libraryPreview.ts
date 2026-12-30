import { marked } from 'marked'
import DOMPurify from 'dompurify'
import katex from 'katex'
import 'katex/dist/katex.min.css'

export function preview(body: string) {
  // Keep remote images, raw links and embedded pages out of a private local note.
  const parser = new DOMParser()
  const html = marked.parse(body, { async: false, breaks: true })
  const safe = DOMPurify.sanitize(html, {
    ALLOWED_TAGS: [
      'p',
      'br',
      'strong',
      'em',
      'code',
      'pre',
      'table', 'thead', 'tbody', 'tr', 'th', 'td',
      'blockquote',
      'ol',
      'ul',
      'li',
      'h1',
      'h2',
      'h3',
      'h4',
      'hr',
      'del',
      'img',
      'input',
    ],
    ALLOWED_ATTR: ['src', 'alt', 'disabled', 'checked', 'type'],
    ALLOWED_URI_REGEXP: /^data:image\/(?:png|jpeg|webp);base64,/i,
  })
  const doc = parser.parseFromString(safe, 'text/html')
  doc.querySelectorAll('img').forEach((img) => {
    if (!/^data:image\/(png|jpeg|webp);base64,/i.test(img.getAttribute('src') || '')) img.remove()
  })
  doc.querySelectorAll('input').forEach((i) => {
    i.disabled = true
    i.type = 'checkbox'
  })
  doc.querySelectorAll('p,li').forEach((el) => {
    for (const node of Array.from(el.childNodes)) {
      if (node.nodeType !== Node.TEXT_NODE) continue
      const parts = node.textContent!.split(/\$([^$\n]+)\$/)
      if (parts.length < 3) continue
      node.replaceWith(
        ...parts.map((part, i) => {
          if (i % 2 === 0) return part
          const span = document.createElement('span')
          span.innerHTML = katex.renderToString(part, { throwOnError: false, trust: false, maxSize: 20 })
          return span
        })
      )
    }
  })
  return doc.body.innerHTML
}
