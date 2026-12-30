"""Offline Playwright coverage for the real student build; every response is synthetic."""
from pathlib import Path
from urllib.parse import urlsplit
from playwright.sync_api import expect, sync_playwright
import os

root = Path(__file__).with_name('student')
base = 'http://127.0.0.1:18009/'
artifacts = os.environ.get('GLASS_PREVIEWS')
errors = []
events = []
calls = []


def fixture(route):
    req = route.request
    if req.url == 'https://api.deepseek.com/chat/completions':
        assert req.headers['authorization'] == 'Bearer mock-only'
        question = req.post_data_json['messages'][-1]['content']
        assert 'mock-only' not in question
        calls.append(question)
        reply = '模型已回答'
        if question == '我适合哪个方向？':
            reply = '{"read":["成长档案","目标"]}'
        if question == '制定学习计划':
            reply = '{"answer":"明天复习","steps":["复习积分"],"date":"2030-01-02"}'
        return route.fulfill(headers={'Access-Control-Allow-Origin':'*'},json={
            'choices':[{'message':{'content':reply}}],
            'usage':{'prompt_tokens':42,'completion_tokens':12,'total_tokens':54}})
    assert req.url.startswith(base), urlsplit(req.url).hostname
    path = urlsplit(req.url).path
    if not path.startswith('/student/api/v1/'):
        asset = root / (path.lstrip('/') or 'index.html')
        if asset.is_file() and asset.resolve().is_relative_to(root.resolve()):
            return route.fulfill(path=asset)
        return route.fulfill(status=404)
    path = path.removeprefix('/student/api/v1')
    data = {'items': []}
    if path == '/me':
        data = dict(account='fixture', username='校园同学', isolated=True)
    elif path == '/school/profile/verification':
        data = {'bound': True}
    elif path == '/notices':
        data = dict(items=[], activities=[], targeting=False)
    elif path in ('/school/exams', '/school/scores'):
        data = []
    elif path == '/school/schedule/snapshot':
        data = dict(weeks=[], version='0')
    elif path == '/market/inbox':
        data = dict(me=dict(id='test', name='校园同学'), threads=[], schoolsReady=True)
    elif path == '/teams' and 'view=alerts' in req.url:
        data = dict(items=events)
    elif path == '/teams' and 'view=mine' in req.url:
        data = dict(items=[dict(id='demo',title='周末羽毛球搭子',unread=len(events),waiting=0)])
    elif path == '/friendship/status':
        data = {'unread': 0}
    route.fulfill(json=data)


def capture(page, label):
    page.wait_for_timeout(320)
    assert page.locator('main').evaluate('el => el.clientWidth >= el.scrollWidth - 1'), label
    if artifacts:
        page.locator('.toast').wait_for(state='hidden')
        dest = Path(artifacts)
        dest.mkdir(parents=True, exist_ok=True)
        page.screenshot(path=dest / (label + '.png'),timeout=30000)


with sync_playwright() as pw, pw.chromium.launch(executable_path=os.environ.get('WEB_BROWSER')) as browser:
    ctx = browser.new_context(viewport={'width': 1366, 'height': 860}, color_scheme='light')
    ctx.add_init_script("""sessionStorage.setItem('wxd:session','isolated-fixture')
      window.alerts=[]
      window.Notification=class {
        static permission='default'
        static async requestPermission(){return this.permission='granted'}
        constructor(_,opts){alerts.push(opts.body)}
        close(){}
      }""")
    ctx.route('**/*', fixture)
    ctx.on('page',lambda p: p.on('pageerror',lambda e: errors.append(str(e))))
    ctx.set_default_timeout(12000)
    page = ctx.new_page()
    page.goto(base)
    app = page.locator('.app')
    expect(page.locator('.welcome')).to_be_visible()
    expect(app).to_have_attribute('data-palette','celadon')
    capture(page, 'home')
    second = ctx.new_page()
    second.goto(base+'?window=1#功能')
    expect(second.locator('.tool-directory')).to_be_visible()
    page.bring_to_front()
    page.locator('.left [title="个人设置"]').click()
    page.locator('.tabs').get_by_text('外观与主题', exact=True).click()
    for key in ('coral', 'mist', 'cream', 'celadon'):
        page.locator('.appearance [data-palette="'+key+'"]').click()
        for mode, scheme in [('夜间', 'dark'), ('日间','light')]:
            page.get_by_role('button',name=mode,exact=True).click()
            for p in (page,second):
                expect(p.locator('.app')).to_have_attribute('data-palette', key)
                expect(p.locator('.app')).to_have_css('color-scheme', scheme)
            if key == 'celadon' and scheme == 'light' or key == 'coral' and scheme == 'dark':
                capture(page, key+'-'+scheme)
    page.get_by_role('button',name='跟随系统').click()
    page.emulate_media(color_scheme='dark')
    expect(app).to_have_css('color-scheme','dark')
    page.emulate_media(color_scheme='light',reduced_motion='reduce')
    page.set_viewport_size({'width':390, 'height':844})
    capture(page, 'appearance')
    bar=page.locator('.mobile-bar')
    expect(bar.locator('button')).to_have_count(4)
    bar.get_by_text('功能').click()
    capture(page,'directory')
    page.get_by_placeholder('搜索功能').fill('组队')
    expect(page.locator('.directory-grid button')).to_have_count(1)
    page.get_by_placeholder('搜索功能').clear()
    page.locator('.fast-tools').get_by_text('奶蛙助手').click()
    field=page.locator('main .na-compose textarea')
    page.locator('main .na-compose input[type=file]').set_input_files({
        'name':'本机资料.md','mimeType':'text/markdown','buffer':'复习函数。整理错题。'.encode()})
    expect(page.locator('main .na-quote')).to_contain_text('复习函数')
    page.locator('main [title="取消引用"]').click()
    field.fill('你好')
    field.press('Enter')
    page.get_by_label('API Key').fill('mock-only')
    page.get_by_text('保存模型',exact=True).click()
    assert not calls and 'mock-only' not in page.evaluate('JSON.stringify(localStorage)')
    page.get_by_text('返回当前问题',exact=True).click()
    expect(field).to_have_value('你好')
    field.press('Enter')
    expect(page.locator('main .na-answer')).to_be_visible()
    expect(page.locator('main .na-answer')).to_contain_text('模型已回答')
    assert calls == ['你好']
    capture(page, 'assistant')
    tabs = page.locator('main .na-wrap .tabs')
    tabs.get_by_text('成长档案',exact=True).click()
    capture(page,'growth')
    page.get_by_label('标题',exact=True).fill('校园机器人项目')
    page.locator('.frog-settings input[type=file]').set_input_files({
        'name':'证书.pdf','mimeType':'application/pdf','buffer': b'fixture-proof'})
    page.get_by_text('仅自己可见',exact=False).click()
    page.get_by_text('保存经历',exact=True).click()
    expect(page.get_by_text('校园机器人项目',exact=False)).to_be_visible()
    tabs.get_by_text('新对话',exact=True).click()
    field.fill('我适合哪个方向？')
    field.press('Enter')
    page.get_by_text('读取并预览',exact=True).click()
    expect(page.locator('.frog-preview')).to_contain_text('校园机器人项目')
    expect(page.locator('.frog-preview')).to_contain_text('目标（只读')
    page.locator('.na-compose').get_by_text('取消',exact=True).click()
    expect(field).to_have_value('我适合哪个方向？')
    assert not any('机器人项目' in q for q in calls)
    field.press('Enter')
    page.get_by_text('读取并预览',exact=True).click()
    page.get_by_text('本次允许',exact=True).click()
    expect(page.locator('main .na-answer')).to_contain_text('模型已回答')
    assert '机器人项目' in calls[-1] and '证书' not in calls[-1]
    field.fill('制定学习计划')
    field.press('Enter')
    expect(page.locator('main .na-answer').last).to_contain_text('复习积分')
    page.get_by_text('查看草案',exact=True).click()
    expect(page.locator('input[value="复习积分"]')).to_be_visible()
    tabs.get_by_text('个人数据备份',exact=True).click()
    capture(page,'backup')
    page.once('dialog',lambda d:d.accept())
    with page.expect_download() as download:
        page.get_by_text('导出明文 ZIP',exact=True).click()
    from zipfile import ZipFile
    with ZipFile(download.value.path()) as z:
        assert z.read('成长档案/原件/1-证书.pdf') == b'fixture-proof'
        assert '校园机器人项目' in z.read('成长档案/经历.md').decode()
        assert all(b'mock-only' not in z.read(n) for n in z.namelist())
    tabs.get_by_text('模型与费用',exact=True).click()
    capture(page,'limits')
    page.get_by_label('每日次数',exact=True).fill(str(len(calls)))
    page.get_by_text('保存限额',exact=True).click()
    expect(page.get_by_text('已保存限额',exact=True)).to_be_visible()
    tabs.get_by_text('新对话',exact=True).click()
    field.fill('今天有什么课')
    field.press('Enter')
    expect(page.get_by_text('超出模型限额',exact=False)).to_be_visible()
    expect(field).to_have_value('今天有什么课')
    assert len(calls) == 5
    assert 'mock-only' not in page.evaluate('JSON.stringify(localStorage)')
    bar.get_by_text('功能').click()
    page.locator('.directory-grid').get_by_text('学习统计').click()
    expect(page.locator('.usage-summary strong')).to_have_text('3')
    expect(page.locator('.usage-summary')).to_contain_text('模型请求 5 次')
    expect(page.locator('.usage-summary')).to_contain_text('5 次费用未知')
    capture(page, 'usage')
    bar.get_by_text('功能').click()
    page.locator('.directory-grid').get_by_text('日历',exact=True).click()
    page.locator('.pl-view').get_by_text('年',exact=True).click()
    expect(page.locator('.frog-year button')).to_have_count(12)
    capture(page,'calendar-year')
    page.get_by_label('上一期').click()
    page.locator('.frog-year button').nth(1).click()
    expect(page.locator('.pl-view .on')).to_have_text('月')
    page.locator('.pl-view').get_by_text('日',exact=True).click()
    expect(page.locator('.pl-view .on')).to_have_text('日')
    bar.get_by_text('消息').click()
    expect(page.locator('.thread-list')).to_contain_text('周末羽毛球搭子')
    events.append(dict(id=1,room='demo',title='周末羽毛球搭子',kind='chat',created=1800000000,label='收到一条消息'))
    page.evaluate("dispatchEvent(new Event('student-notices-dot'))")
    expect(bar.locator('b')).to_have_text('1')
    expect(page.locator('.thread-list b')).to_have_text('1')
    assert page.title().startswith('(1)') and not page.evaluate("alerts")
    capture(page, 'messages')
    events.clear()
    page.evaluate("dispatchEvent(new Event('student-notices-dot'))")
    expect(bar.locator('b')).to_have_count(0)
    page.get_by_role('button',name='通知设置').click()
    desktop=page.get_by_role('switch',name='聊天和消息桌面通知')
    page.evaluate("Notification.requestPermission=async()=>Notification.permission='denied'")
    desktop.click()
    expect(page.get_by_text('站内提醒仍可使用',exact=False)).to_be_visible()
    for p in (page,second):
        p.evaluate("""() => {
          document.hasFocus=()=>false
          Notification.permission='default'
          Notification.requestPermission=async()=>Notification.permission='granted'
        }""")
    desktop.click()
    expect(desktop).to_be_checked()
    second.evaluate("Notification.permission='granted'")
    page.wait_for_timeout(800)
    events.append(dict(id=2,room='demo',title='周末羽毛球搭子',kind='chat',created=1800000001,label='收到一条消息'))
    for p in (page,second):
        p.evaluate("dispatchEvent(new Event('student-notices-dot'))")
    expect(bar.locator('b')).to_have_text('1')
    expect(second.locator('[title="消息中心"] i')).to_have_count(1)
    page.wait_for_timeout(400)
    assert page.evaluate("alerts")+second.evaluate("alerts")==['临时组队 · 有新动态']
    second.close()
    page.reload()
    expect(bar).to_be_visible()
    bar.get_by_text('首页').click()
    capture(page,'mobile-home')
    assert not errors, errors
    print('OK: eight themes, system mode, two windows, mobile tabs, search, AI usage, unread and recall')
