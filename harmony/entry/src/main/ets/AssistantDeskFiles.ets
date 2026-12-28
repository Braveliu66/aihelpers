import { common } from '@kit.AbilityKit'
import { util } from '@kit.ArkTS'
import { fileIo as fs, picker } from '@kit.CoreFileKit'
import { SkillPreview, skillDraft } from './AssistantDeskData'

export async function selectSkill(context: common.UIAbilityContext, current: () => boolean): Promise<SkillPreview | undefined> {
  const selected = await new picker.DocumentViewPicker(context).select({ maxSelectNumber: 1 })
  if (!selected.length || !current()) return undefined
  const file = await fs.open(selected[0], fs.OpenMode.READ_ONLY)
  try {
    const bytes = new Uint8Array(65536)
    const buffer = new ArrayBuffer(4096)
    let total = 0
    while (current()) {
      const count = await fs.read(file.fd, buffer)
      if (!count) return skillDraft(util.TextDecoder.create('utf-8', { fatal: true }).decodeToString(bytes.slice(0, total)))
      if (total + count > bytes.length) throw new Error('Too large')
      bytes.set(new Uint8Array(buffer, 0, count), total)
      total += count
    }
    return undefined
  } finally {
    await fs.close(file)
  }
}
