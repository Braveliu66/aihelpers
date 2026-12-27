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
                  "/school/exams":exams,"/school/scores":grades,"/school/schedule/snapshot":dict(weeks=[],version="0"),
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
        assert not errors, errors
        print('PASS: two slots, urgency, grade change, clear, reload, updated room, private details, cold local resume, slow network, offline, account isolation')
    except Exception:
        print(page.locator('body').inner_text()[:600],errors)
        raise
    finally:
        browser.close()
