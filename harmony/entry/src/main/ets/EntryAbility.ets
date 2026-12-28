import { usage } from './StatsUsage'
import { UIAbility, ConfigurationConstant } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'

export default class EntryAbility extends UIAbility {
  onCreate(): void {
    try {
      this.context.getApplicationContext().setColorMode(ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET)
    } catch {
      console.warn('Could not follow system color mode')
    }
  }

  onBackground(): void { usage.background() }

  onWindowStageDestroy(): void { usage.background() }

  onWindowStageCreate(stage: window.WindowStage): void {
    try {
      stage.on('windowStageEvent',(event:window.WindowStageEventType) => {
        if (event === window.WindowStageEventType.ACTIVE) usage.focus(true)
        if (event === window.WindowStageEventType.INACTIVE || event === window.WindowStageEventType.PAUSED) usage.focus(false)
      })
      stage.loadContent('pages/Index').catch(() => console.error('Failed to load home'))
    } catch {
      console.error('Failed to create home')
    }
  }
}
