import { defineConfig, type Plugin } from 'vite'
import { viteSingleFile } from 'vite-plugin-singlefile'
import sharp from 'sharp'

// Brand icons and wardrobe previews share Android originals. Size outputs for their CSS widths.
const icons: Plugin = {
  name: 'student-icons',
  enforce: 'pre',
  async load(id) {
    if (!/\/drawable-nodpi\/(wenxiaodong|frog|yellow_solo|yellow_duo)\.png$/.test(id)) return
    const data = await sharp(id)
      .resize({ width: id.includes('/yellow_') ? 400 : 112, withoutEnlargement: true })
      .webp({ quality: 92 })
      .toBuffer()
    return 'export default ' + JSON.stringify('data:image/webp;base64,' + data.toString('base64'))
  },
}
export default defineConfig(({ mode }) => {
  const student = mode === 'student'
  return {
    base: './',
    plugins: student ? [icons] : [icons, viteSingleFile()],
    esbuild: { jsx: 'automatic' },
    build: { target: 'es2022', outDir: student ? 'student' : 'dist' },
  }
})
