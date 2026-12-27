"""Use synthetic student responses only. Exercise the actual student bundle without a server."""
from datetime import datetime, timezone, timedelta
from pathlib import Path
from urllib.parse import urlsplit
import os
import sys
from playwright.sync_api import sync_playwright, expect

root = Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).parent / "student"
now = datetime.now(timezone.utc)
def stamp(days):
    return (now + timedelta(days=days)).isoformat()
def exam(key, days):
    return dict(scope="测试",key=key,revision=1,checkedAt=stamp(0),data={
        "课程名称":key,"考试具体时间":stamp(days)[:10]+" 09:00","start":"09:00","end":"10:00","考试地点":"A201"})
exams = [exam("高数",3),exam("英语",7),exam("物理",10)]
grades = []
schedule = dict(weeks=[],version="0")
notices = [dict(id=str(i),channel="notice",revision=1,title=title,publishedAt=stamp(-1),
                activeUntil=stamp(days),facts={},site="today",link="",verifiedAt=stamp(0))
           for i,(title,days) in enumerate([("紧急调整",3),("短期报名",1),("普通通知",5),("重要但已过期",-1)])]
errors = []
notice_reads = []
def reply(route):
    path = urlsplit(route.request.url).path
    if path.startswith('/student/api/v1/'):
        path = path.removeprefix('/student/api/v1')
        if path == "/campus/articles" and "limit=100" in route.request.url:
            notice_reads.append(route.request.url)
        values = {"/me":dict(account="demo-only",username="测试同学",schoolLogin=True),
                  "/me/local":dict(account="demo-only",username="同学",localOnly=True),
                  "/health":dict(ok=True,isolated=True), "/school/profile/verification":dict(bound=True),
                  "/school/exams":exams,"/school/scores":grades,"/school/schedule/snapshot":schedule,
                  "/campus/articles":(dict(items=notices[1:],nextCursor=None) if "cursor=" in route.request.url
                                      else dict(items=notices[:1],nextCursor="next"))}
        if path in values:
            route.fulfill(json=values[path])
        else:
            route.fulfill(status=404,json={})
    elif path=='/':
        route.fulfill(path=root/'index.html')
    elif path.startswith('/assets/') and (root / 'assets' / Path(path).name).is_file():
        route.fulfill(path=root/'assets'/Path(path).name)
    else:
        route.abort()

with sync_playwright() as driver:
    browser = driver.chromium.launch(executable_path=os.environ.get("WEB_BROWSER"))
    page = browser.new_page(viewport={"width":390,"height":844}, is_mobile=True, has_touch=True)
    page.set_default_timeout(12000)
    page.add_init_script("sessionStorage.setItem('wxd:session','isolated-demo')")
    # Seed before the first IndexedDB migration, never recreate legacy records on reload.
    page.add_init_script("""if (!sessionStorage.getItem('seeded')) {
        for (const account of ['demo-only','another']) localStorage.setItem('wxd:student:'+account+':tasks',
          JSON.stringify([{id:'local',title:'本机待办-'+account,date:'2020-01-01',done:false}]))
        sessionStorage.setItem('seeded','1')
    }""")
    page.route("**/*",reply)
    page.on("pageerror",lambda e: errors.append(str(e)))
    page.goto('https://test.invalid/')
    try:
        expect(page.locator('.wx-events .side-title')).to_contain_text('全部 5',timeout=15000)
        expect(page.locator('.wx-events .wx-event')).to_have_count(2)
        expect(page.locator('.wx-events .wx-event').first).to_contain_text('短期报名')
        expect(page.locator('.wx-assistant')).to_contain_text('问问奶蛙')
        before = len(notice_reads)
        page.evaluate("location.hash = '#我的收藏//'")
        expect(page.locator('main .home')).not_to_be_visible()
        page.evaluate("location.hash = '#首页//'")
        expect(page.locator('.wx-events .side-title')).to_be_visible()
        page.wait_for_timeout(300)
        page.set_viewport_size({"width":1440,"height":960})
        expect(page.locator('.agenda .wx-events .side-title')).to_be_visible()
        page.set_viewport_size({"width":390,"height":844})
        expect(page.locator('.home-personal .wx-events .side-title')).to_be_visible()
        assert before > 0 and len(notice_reads) == before, (before, len(notice_reads))
        page.locator('.wx-events .wx-event button').first.click()
        expect(page.locator('.wx-events .side-title')).to_contain_text('全部 4')
        expect(page.locator('.wx-events .wx-event')).to_have_count(2)
        page.get_by_text('一键清空',exact=True).click()
        expect(page.locator('.wx-events')).to_have_count(0)
        page.reload()
        page.get_by_text("全部重要事情",exact=True).click()
        expect(page.locator('.wx-sheet')).to_contain_text('已收起 5')
        page.keyboard.press('Escape')
        exams[0]['data']['考试地点']='B101'
        grades.append(dict(scope='测试',key='成绩1',revision=1,data={'course':{'课程名称':'物理','成绩':'96'}}))
        page.evaluate("window.dispatchEvent(new Event('refresh-school'))")
        expect(page.locator('.wx-events .side-title')).to_contain_text('全部 2')
        expect(page.locator('.wx-events')).to_contain_text('B101')
        expect(page.locator('.wx-events')).not_to_contain_text('96')
        assert 'B101' not in page.evaluate('JSON.stringify(localStorage)')
        page.locator('.wx-events .side-title').click()
        page.locator('.wx-layer .wx-event button:last-child').filter(has_text='成绩更新').click()
        expect(page.locator('.wx-layer')).to_contain_text('96')
        # Cold reload with a slow WAN. The local gateway resolves the account before /me.
        page.set_viewport_size({"width":1440,"height":960})
        assert page.evaluate("localStorage.getItem('wxd:student:demo-only:tasks')") is None
        delayed = []
        page.route('**/student/api/v1/me',lambda r:delayed.append(r),times=1)
        page.reload(wait_until="domcontentloaded")
        expect(page.locator('.agenda')).to_contain_text('本机待办-demo-only')
        expect(page.locator('.agenda')).not_to_contain_text('本机待办-another')
        expect(page.locator('.wx-events')).to_have_count(0)
        assert len(delayed)==1
        task = page.locator('.side-task').first.element_handle()
        reply(delayed.pop())
        expect(page.locator('.wx-events')).to_contain_text('B101')
        assert task.evaluate('node => node.isConnected')
        # An outage still leaves local records available without disclosing school data.
        page.route('**/student/api/v1/me',lambda r:r.fulfill(status=502),times=1)
        page.reload()
        expect(page.locator('.agenda')).to_contain_text('本机待办-demo-only')
        expect(page.locator('.wx-events')).to_have_count(0)
        expect(page.locator(".status")).to_contain_text("仅存本机")
        page.evaluate("window.dispatchEvent(new Event('online'))")
        expect(page.locator('.wx-events')).to_contain_text('B101')
        # An old local response cannot downgrade an already verified online session.
        page.route('**/student/api/v1/me/local',lambda r:delayed.append(r),times=1)
        page.reload(wait_until='domcontentloaded')
        expect(page.locator('.wx-events')).to_contain_text('B101')
        reply(delayed.pop())
        page.wait_for_timeout(250)
        expect(page.locator('.wx-events')).to_contain_text('B101')
        # No saved gateway authorization: do not mount personal cards while /me is pending.
        page.route('**/student/api/v1/me/local',lambda r:r.fulfill(status=403,json={}),times=1)
        page.route('**/student/api/v1/me',lambda r:delayed.append(r),times=1)
        with page.expect_response('**/student/api/v1/me/local') as local:
            page.reload(wait_until='domcontentloaded')
        assert local.value.status == 403
        expect(page.locator('.side-task')).to_have_count(0)
        reply(delayed.pop())
        expect(page.locator('.wx-events')).to_contain_text('B101')
        # A fresh browser profile has one exam and one urgent notice. Reading is not dismissal.
        page = browser.new_page(viewport={"width":390,"height":844})
        page.add_init_script("sessionStorage.setItem('wxd:session','isolated-events')")
        page.route("**/*",reply)
        page.on("pageerror",lambda e: errors.append(str(e)))
        exams[:] = [exam("期末数学",3)]
        grades.clear()
        notices[:] = [dict(notices[0],activeUntil=stamp(10))]
        exam_day = exams[0]['data']['考试具体时间'][:10]
        page.clock.set_fixed_time(datetime.fromisoformat(exam_day+'T08:59:00+08:00'))
        page.goto('https://test.invalid/')
        card = page.locator('.wx-events')
        expect(card).to_contain_text('全部 2')
        card.locator('.side-title').click()
        page.locator('.wx-layer .wx-event button:last-child').filter(has_text='期末数学').click()
        page.get_by_text('‹ 返回列表',exact=True).click()
        page.keyboard.press('Escape')
        page.clock.set_fixed_time(datetime.fromisoformat(exam_day+'T09:59:00+08:00'))
        page.reload()
        expect(card).to_contain_text('全部 2')
        expect(card).to_contain_text('进行中')
        page.clock.set_fixed_time(datetime.fromisoformat(exam_day+'T10:00:00+08:00'))
        page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
        expect(card).to_contain_text('全部 1')
        expect(card).not_to_contain_text('期末数学')
        card.locator('.side-title').click()
        page.locator('.wx-layer .wx-event button:last-child').filter(has_text='紧急调整').click()
        page.get_by_role('button',name='关闭此事项').click()
        expect(card).to_have_count(0)
        page.reload()
        page.get_by_text('全部重要事情',exact=True).click()
        expect(page.locator('.wx-sheet')).to_contain_text('已收起 1')
        expect(card).to_have_count(0)
        print('PASS: ongoing exam retained, expired on resume, last notice dismissed across reload')
        # Only a separately granted, scheduled task may turn an exam into an interruption.
        now = datetime.fromisoformat('2027-03-01T00:00:00+00:00')
        exams[:] = [exam('测试考试',0)]
        notices.clear()
        lesson = dict(day=1,period='1-2',name='测试课程',sessions=[dict(place='A201')])
        schedule['weeks'] = [dict(key='第1周',scope='2027春',checkedAt=stamp(0),data=dict(
            term='2027春',week='第1周',dates=[f'03/0{i}' for i in range(1,8)],entries=[lesson]))]
        page = browser.new_page(viewport={"width":390,"height":844},timezone_id="Asia/Shanghai")
        page.add_init_script("""sessionStorage.setItem('wxd:session','isolated-companion')
          if (!sessionStorage.getItem('seeded')) {
            localStorage.setItem('wxd:student:demo-only:tasks',JSON.stringify([
              {id:'t',title:'私有任务',date:'2027-03-01',start:'2027-03-01T09:20',end:'2027-03-01T09:40',done:false},
              {id:'d',title:'私有截止任务',date:'2027-03-01',start:'2027-03-01T11:15',end:'2027-03-01T12:15',
               deadline:'2027-03-01T11:45',done:false},
              {id:'next',title:'下一项',date:'2027-03-01',start:'2027-03-01T13:30',end:'2027-03-01T14:30',
               deadline:'2027-03-01T14:00',done:false}]))
            sessionStorage.setItem('seeded','1')
          }""")
        page.route("**/*",reply)
        page.on("pageerror",lambda e: errors.append(str(e)))
        def at(t):
            page.clock.set_fixed_time(datetime.fromisoformat('2027-03-01T'+t+':00+08:00'))
            page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
        at("08:30")
        page.goto('https://test.invalid/')
        assistant = page.locator('.wx-assistant')
        settings = page.get_by_role('button',name='管理奶蛙建议')
        sheet = page.locator('.wx-sheet')
        settings.click()
        expect(sheet.get_by_role('radio',name='弱陪伴')).to_be_checked()
        sheet.get_by_label('考试',exact=True).check()
        sheet.get_by_label('课表',exact=True).check()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('测试考试')
        expect(assistant).not_to_contain_text('重叠')
        settings.click()
        sheet.get_by_label('待办时段',exact=True).check()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('重叠')
        expect(assistant).not_to_contain_text('私有任务')
        shown = "localStorage.getItem('wxd:student:demo-only:advice-warnings')"
        assert not page.evaluate(shown)
        settings.click()
        sheet.get_by_role('radio',name='强提醒').check()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('重叠')
        assert not page.evaluate(shown), 'unknown class time'
        settings.click()
        sheet.get_by_text('课程作息',exact=True).click()
        sheet.get_by_label('1-2 节开始').fill('08:00')
        sheet.get_by_label('1-2 节结束').fill('08:40')
        page.keyboard.press('Escape')
        assert not page.evaluate(shown), 'in class'
        page.evaluate("""() => {
          const key='wxd:student:demo-only:focus-session'
          localStorage.setItem(key,JSON.stringify({minutes:25,end:Date.parse('2027-03-01T08:49:00+08:00'),history:[]}))
          dispatchEvent(new StorageEvent('storage',{key}))
        }""")
        at("08:42")
        assert not page.evaluate(shown), 'in focus'
        settings.click()
        sheet.get_by_label('免打扰',exact=True).check()
        page.keyboard.press('Escape')
        at("08:50")
        assert not page.evaluate(shown), 'quiet'
        settings.click()
        sheet.get_by_label('免打扰',exact=True).uncheck()
        sheet.get_by_role('button',name='忙碌 30 分钟').click()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('忙碌中')
        assert not page.evaluate(shown), 'manually busy'
        settings.click()
        sheet.get_by_role('button',name='结束忙碌').click()
        page.keyboard.press('Escape')
        expect(page.locator('.toast')).to_contain_text('时间冲突')
        assert page.evaluate(shown) and '私有任务' not in page.evaluate(shown)
        page.reload()
        expect(assistant).to_contain_text('重叠')
        expect(page.locator('.toast')).to_have_count(0)
        settings.click()
        sheet.get_by_label('待办时段',exact=True).uncheck()
        page.keyboard.press('Escape')
        expect(assistant).not_to_contain_text('重叠')
        # Calendar entries last an hour. A touching edge is safe, a one-minute overlap is not.
        def personal(t, day='2027-03-01'):
            page.evaluate("""([time,date]) => {
              const key='wxd:student:demo-only:events'
              localStorage.setItem(key,JSON.stringify([{kind:2,id:'p',title:'私人安排',date,time}]))
              dispatchEvent(new StorageEvent('storage',{key}))
            }""", [t,day])
        personal('09:10')
        expect(assistant).not_to_contain_text('重叠')
        personal('10:00')
        settings.click()
        sheet.get_by_label('免打扰',exact=True).check()
        sheet.get_by_label('个人日程',exact=True).check()
        page.keyboard.press('Escape')
        expect(assistant).not_to_contain_text('重叠')
        personal('09:59')
        expect(assistant).to_contain_text('日程时段重叠')
        assistant.get_by_text('忽略',exact=True).click()
        settings.click()
        sheet.get_by_label('免打扰',exact=True).uncheck()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('问问奶蛙')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 1, 'ignored conflict must not reappear'
        personal('08:15','2027-03-02')
        schedule['weeks'][0]['data']['entries'].append(dict(lesson,day=2))
        page.evaluate("window.dispatchEvent(new Event('refresh-school'))")
        expect(assistant).to_contain_text('课表与已安排的日程时段重叠')
        expect(page.locator('.toast')).to_contain_text('时间冲突')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 2
        # Restore the current, still-readable exam. Restoring does not clear warning history.
        assistant.get_by_text('忽略',exact=True).click()
        settings.click()
        sheet.get_by_role('button',name='恢复 测试考试 · 考试').click()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('测试考试')
        # A known calendar appointment postpones a task deadline warning. Expired events
        # drop out on resume. Revoking access while busy must suppress the pending warning.
        schedule['weeks'][0]['data']['entries'].pop()
        page.evaluate("window.dispatchEvent(new Event('refresh-school'))")
        personal('10:00')
        at('10:01')
        settings.click()
        sheet.get_by_label('待办时段',exact=True).check()
        page.keyboard.press('Escape')
        expect(assistant).to_contain_text('晚于截止时间')
        expect(assistant).to_contain_text('日程进行中')
        expect(assistant).not_to_contain_text('私有截止任务')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 2
        settings.click()
        sheet.get_by_label('待办时段',exact=True).uncheck()
        page.keyboard.press('Escape')
        at('11:00')
        expect(assistant).not_to_contain_text('晚于截止时间')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 2
        settings.click()
        sheet.get_by_label('待办时段',exact=True).check()
        sheet.get_by_role('button',name='忙碌 30 分钟').click()
        page.keyboard.press('Escape')
        at('11:29')
        expect(assistant).to_contain_text('忙碌中')
        at('11:30')
        expect(assistant).to_contain_text('待办进行中')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 2
        at('11:45')
        assistant.get_by_text('查看详情',exact=True).click()
        expect(sheet).to_contain_text('14:00')
        expect(sheet).not_to_contain_text('11:45')
        page.keyboard.press('Escape')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 2
        at('12:15')
        expect(page.locator('.toast')).to_contain_text('晚于截止时间')
        assert len(page.evaluate("JSON.parse("+shown+")")) == 3
        at('14:00')
        expect(assistant).not_to_contain_text('晚于截止时间')
        print('PASS: manual busy, calendar, task, revoke, restore and deadline expiry')
        print('PASS: weak and strong, grants, class hours, focus, quiet mode, foreground recheck and deduplication')
        assert not errors, errors
        print('PASS: two slots, urgency, grade change, clear, reload, updated room, private details, cold local resume, slow network, offline, account isolation')
    except Exception:
        print(page.locator('body').inner_text()[:600],errors)
        raise
    finally:
        browser.close()
