import { copyFileSync, readFileSync, writeFileSync, mkdirSync, readdirSync } from 'node:fs'

const out = 'entry/src/main/resources/base/media/'
mkdirSync(out, { recursive: true })
const dark = out.replace('/base/', '/dark/')
mkdirSync(dark, { recursive: true })
const icons = '../Android/app/src/main/res/drawable/'
// CampusTools tones, Compose Oklab lerp to white at 24% (jade uses MintAccent) and 30%.
const tones = [
  ['jade', '#147B88', '#85CED1', '#68A2AB', ['calendar_days', 'folder_open', 'book_open', 'messages_square']],
  ['blue', '#3D85E8', '#6EA4F0', '#79ABF2', ['chart_no_axes_combined', 'graduation_cap', 'list_checks', 'briefcase_business', 'users_round']],
  ['orange', '#E48429', '#EDA368', '#EFAA74', ['book_open_check', 'bell', 'notebook_pen', 'megaphone', 'shopping_bag']],
  ['violet', '#8963DC', '#A38AE7', '#AA93E9', ['landmark', 'chart_column', 'newspaper', 'users_round']],
  ['coral', '#E05C60', '#EC8685', '#EF908E', ['timer', 'gift']]
]

function tile(lines, color, start) {
  const size = start ? 46 : 43
  const gradient = start ? `<defs><linearGradient id="bg" x2="100%" y2="100%"><stop offset="0" stop-color="${start}"/><stop offset="1" stop-color="${color}"/></linearGradient></defs>` : ''
  const fill = start ? 'fill="url(#bg)"' : `fill="${color}" fill-opacity="0.13"`
  const strokes = lines.join('').replaceAll('#005E70', start ? '#FFFFFF' : color)
  const inset = (size - 23) / 2
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}">${gradient}<rect width="${size}" height="${size}" rx="14" ${fill}/><g transform="translate(${inset} ${inset}) scale(0.958333)">${strokes}</g></svg>`
}

for (const name of readdirSync(icons).filter(n => n.startsWith('mint_') && n.endsWith('.xml'))) {
  const paths = [...readFileSync(icons + name, 'utf8').matchAll(/android:pathData="([^"]+)"/g)]
  const lines = paths.map(p => name.endsWith('_on.xml') ? '<path fill="#005E70" d="' + p[1] + '"/>' :
    '<path fill="none" stroke="#005E70" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round" d="' + p[1] + '"/>')
  const svg = '<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24">' + lines.join('') + '</svg>'
  const file = name.replace('.xml', '.svg')
  writeFileSync(out + file, svg)
  writeFileSync(dark + file, svg.replaceAll('#005E70', '#85CED1'))
  if (name === 'mint_arrow_up_right.xml') writeFileSync(out + 'mint_white_arrow.svg', svg.replaceAll('#005E70', '#FFFFFF'))
  const glyph = name.slice(5, -4)
  for (const [tone, color, start, shade, glyphs] of tones) {
    if (!glyphs.includes(glyph)) continue
    const suffix = tone + '_' + glyph + '.svg'
    writeFileSync(out + 'mint_' + suffix, tile(lines, color))
    writeFileSync(dark + 'mint_' + suffix, tile(lines, shade))
    writeFileSync(out + 'mint_pin_' + suffix, tile(lines, color, start))
  }
  if (glyph === 'graduation_cap') writeFileSync(out + 'mint_education.svg', svg.replaceAll('#005E70', '#3D85E8'))
  if (glyph === 'x') {
    writeFileSync(out + 'mint_remove.svg', svg.replaceAll('#005E70', '#BA1A1A'))
    writeFileSync(dark + 'mint_remove.svg', svg.replaceAll('#005E70', '#FFB4AB'))
  }
  if (glyph === 'bell' || glyph === 'search' || glyph === 'chevron_right') {
    writeFileSync(out + 'mint_' + glyph + '_neutral.svg', svg.replaceAll('#005E70', glyph === 'bell' ? '#0E2731' : '#506D75'))
    writeFileSync(dark + 'mint_' + glyph + '_neutral.svg', svg.replaceAll('#005E70', glyph === 'bell' ? '#E6F4F5' : '#ACC7CC'))
  }
}

// Reuse the Android focus widget coast, including its stroked reflections.
const coast = readFileSync(icons + 'focus_coast.xml', 'utf8')
const waves = [...coast.matchAll(/<path\s+([^>]+)\/>/g)].map(([, attrs]) => {
  const field = name => new RegExp('android:' + name + '="([^"]+)"').exec(attrs)?.[1]
  return '<path d="' + field('pathData') + '" fill="' + (field('fillColor') ?? 'none') +
    '" stroke="' + (field('strokeColor') ?? 'none') + '" stroke-width="' + (field('strokeWidth') ?? 0) +
    '" stroke-linecap="round"/>'
})
writeFileSync(out + 'mint_focus_coast.svg', '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 320 150" width="320" height="150">' + waves.join('') + '</svg>')

// Use the same layer order and eye visibility rules as Android's FrogAvatar.
const art = JSON.parse(readFileSync('../contracts/avatar/frog.json', 'utf8'))
for (const [i, [base, shade, light]] of art.palettes.entries()) {
  const face = i % 4
  const palette = { base, shade, light }
  const selected = ['face' + face, 'outfit' + (i % 4), 'accessory' + (i % 5)]
  const paths = art.layers.filter(({name}) => {
    if (/^(face|outfit|accessory)/.test(name)) return selected.includes(name)
    if (name === 'leftEye') return face !== 1
    if (name === 'rightEye') return face !== 1 && face !== 2
    return true
  }).flatMap(layer => layer.paths)
  const svg = paths.map(([color,path]) => '<path fill="' + (palette[color] ?? color) + '" d="' + path + '"/>')
  writeFileSync(out + 'frog_' + i + '.svg', '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="240" viewBox="0 0 240 240">' + svg.join('') + '</svg>')
}
for (const name of ['yellow_solo.png','yellow_duo.png']) {
  copyFileSync('../Android/app/src/main/res/drawable-nodpi/' + name, out + 'frog_' + name)
}
// Independent layers retain Android's paint order without pre-rendering every combination.
function frogLayer(name, names, palette = {}) {
  const svg = art.layers.filter(layer => names.includes(layer.name)).flatMap(layer => layer.paths)
    .map(([color, path]) => '<path fill="' + (palette[color] ?? color) + '" d="' + path + '"/>').join('')
  writeFileSync(out + 'frog_' + name + '.svg', '<svg xmlns="http://www.w3.org/2000/svg" width="240" height="240" viewBox="0 0 240 240">' + svg + '</svg>')
}
art.palettes.forEach(([base, shade, light], i) => {
  frogLayer('body' + i, ['shadow','body'], {base, shade, light})
  frogLayer('head' + i, ['arms','hand','head'], {base, shade, light})
})
for (let i=0; i<4; i++) {
  frogLayer('outfit' + i, ['outfit' + i])
  frogLayer('face' + i, ['face' + i])
  frogLayer('eyes' + i, i === 1 ? [] : i === 2 ? ['leftEye'] : ['leftEye','rightEye'])
  frogLayer('accessory' + (i+1), ['accessory' + (i+1)])
}

// Use the same lunisolar month lengths as Android TaskRules.
const lunarYears = JSON.parse(readFileSync('../contracts/calendar/lunar-years.json', 'utf8'))
writeFileSync('entry/src/main/ets/LunarYears.ets', 'export const lunarYears: string[] = ' + JSON.stringify(lunarYears) + '\n')
