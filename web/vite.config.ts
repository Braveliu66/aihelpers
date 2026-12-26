import { defineConfig, type Plugin } from 'vite'
import { viteSingleFile } from 'vite-plugin-singlefile'
import sharp from 'sharp'

// The mark is shown at most 44 CSS pixels wide. Keep the Android source intact.
const icons: Plugin = {
  name: 'student-icons',
  enforce: 'pre',
  async load(id) {
    if (!/\/drawable-nodpi\/(wenxiaodong|frog)\.png$/.test(id)) return
    const data = await sharp(id)
      .resize({ width: 112, withoutEnlargement: true })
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
