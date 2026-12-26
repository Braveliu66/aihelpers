import { getDocument, GlobalWorkerOptions } from 'pdfjs-dist'
import worker from 'pdfjs-dist/build/pdf.worker.min.mjs?raw'

export { TextLayer } from 'pdfjs-dist'

export function pdfOpen(data: ArrayBuffer) {
  if (!GlobalWorkerOptions.workerSrc) {
    GlobalWorkerOptions.workerSrc = URL.createObjectURL(new Blob([worker], { type: 'text/javascript' }))
  }
  return getDocument({ data, isEvalSupported: false })
}
