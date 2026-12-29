import { setInboxForeground, tapNotice } from './InboxService'
import { appVisible } from './BackgroundInbox'
import { usage } from './StatsUsage'
import { UIAbility, ConfigurationConstant, Want } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'

export default class EntryAbility extends UIAbility {
  onCreate(want:Want): void {
    this.onNewWant(want)
    try {
      this.context.getApplicationContext().setColorMode(ConfigurationConstant.ColorMode.COLOR_MODE_NOT_SET)
    } catch {
      console.warn('Could not follow system color mode')
    }
  }

  onNewWant(want:Want):void {
    if (want.action === 'wenxiaodong.INBOX' || want.uri === 'wenxiaodong://inbox') tapNotice()
  }

  onForeground(): void {
    appVisible(true)
    AppStorage.setOrCreate('appForeground', true)
    setInboxForeground(true)
  }

  onBackground(): void {
    appVisible(false)
    AppStorage.setOrCreate('appForeground', false)
    setInboxForeground(false)
    usage.background()
  }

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
