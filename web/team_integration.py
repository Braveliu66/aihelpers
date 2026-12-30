"""Two synthetic users, scoped to test-service.ps1 -Teams."""
from playwright.sync_api import sync_playwright, expect
from live_smoke import base, sql
import secrets
import os

assert base in ('http://127.0.0.1:18778', 'http://127.0.0.1:30778')
assert sql('SELECT current_database()') == 'aihelper_test'


def register(browser, name, width):
    p = browser.new_page(viewport={'width':width,'height':855})
    p.set_default_timeout(18000)
    p.on('dialog',lambda d:d.accept())
    p.goto(base)
    expect(p.locator('.connection')).to_contain_text('隔离测试')
    p.get_by_role('button',name='注册',exact=True).click()
    p.locator('[name=username]').fill(name)
    p.locator('[name=password]').fill(secrets.token_hex(15))
    p.get_by_role('button',name='注册并登录').click()
    expect(p.locator('.welcome')).to_contain_text(name)
    return p


def hall(page):
    page.evaluate("location.hash='#'+['校园生活','临时组队',''].map(encodeURIComponent).join('/')")
    page.locator('.team-hall').wait_for()


def send(page, body, pinned=False):
    if pinned:
        page.locator('.team-write').get_by_text('公告',exact=True).click()
    page.locator('.team-write textarea').fill(body)
    page.locator('.team-write').get_by_role('button',name='发送').click()
    expect(page.locator('.team-pin' if pinned else '.ll-log')).to_contain_text(body)


path = os.environ.get('WEB_BROWSER')
with sync_playwright() as pw, pw.chromium.launch(executable_path=path,channel=None if path else 'msedge') as browser:
    a = register(browser,'组队测试甲',1366)
    b = register(browser,'组队测试乙',390)
    sql("""INSERT INTO school_identity(school,student,profile_id,account_id)
        SELECT 'hitwh','team-'||id,uuidv7(),id FROM app_account
        WHERE username IN ('组队测试甲','组队测试乙') AND current_database()='aihelper_test'""")
    hall(a)
    a.get_by_role('button',name='发起组队').click()
    expect(a.locator('.team-form .team-switch button')).to_have_count(4)
    a.locator('.team-form').get_by_text('运动',exact=True).click()
    a.get_by_role('button',name='核对并发布').click()
    send(a,'新成员请自带球拍')
    send(a,'集合请看留言',pinned=True)
    a.locator('.team-room').get_by_text('群聊',exact=True).click()
    send(a,'入队前的消息')
    hall(b)
    b.locator('.team-card').click()
    b.get_by_role('button',name='申请加入').click()
    b.locator('.team-info [name=consent]').check()
    b.get_by_role('button',name='提交申请').click()
    a.evaluate("location.hash='#'+['消息','通知',''].map(encodeURIComponent).join('/')")
    notice = a.locator('.wi-list button').filter(has_text='收到入队申请')
    expect(notice).to_contain_text('羽毛球',timeout=18000)
    notice.click()
    a.get_by_role('button',name='同意申请').click()
    expect(b.locator('.ll-log')).to_contain_text('新成员请自带球拍',timeout=18000)
    b.locator('.team-pin summary').click()
    b.get_by_role('button',name='我知道了').click()
    expect(b.locator('.team-pin summary')).to_contain_text('已确认')
    b.locator('.team-room').get_by_text('群聊',exact=True).click()
    expect(b.locator('.ll-log')).to_contain_text('还没有消息')
    a.locator('.team-switch').get_by_text('群聊').click()
    send(a,'好')
    bubble = b.locator('.chat-bubble').filter(has_text='好')
    bubble.wait_for()
    assert bubble.bounding_box()['width'] < 100
    expect(b.locator('.ll-log')).not_to_contain_text('入队前的消息')
    expect(b.locator('.chat-by span')).to_have_text('发起者')
    b.wait_for_function("""async () => {
        const r = await fetch('/student/api/v1/teams?view=alerts', {
          headers:{'X-Student-Web':'1','X-Web-Session':sessionStorage.getItem('wxd:session')}})
        return r.ok && (await r.json()).items.some(a => a.kind === 'chat' && a.read === true)
    }""",polling=750)
    bubble.click(button='right')
    b.screenshot(path='shots/team-mobile.png')
    b.get_by_role('menuitem',name='回复').click()
    send(b,'收到')
    expect(a.locator('.ll-log blockquote')).to_contain_text('好',timeout=18000)
    a.locator('.own .chat-bubble').filter(has_text='好').press('Shift+F10')
    a.get_by_role('menuitem',name='撤回').click()
    for page in [a,b]:
        expect(page.locator('.ll-log blockquote')).to_have_text('消息已撤回',timeout=18000)
        expect(page.locator('.ll-log')).to_contain_text('撤回了一条消息')
        expect(page.locator('.ll-log')).not_to_contain_text('好')
    b.get_by_role('button',name='队伍详情').click()
    b.get_by_role('button',name='加入我的安排').click()
    expect(b.get_by_text('已加入本机待办')).to_be_visible()
    b.get_by_role('button',name='加入我的安排').click()
    expect(b.get_by_text('已添加过，请在待办中核对时间')).to_be_visible()
    b.get_by_role('button',name='群聊免打扰').click()
    a.locator('.team-switch').get_by_text('成员').click()
    a.get_by_role('button',name='邀请接任队长').click()
    b.get_by_role('button',name='队伍详情').click()
    expect(b.get_by_role('button',name='恢复群聊提醒')).to_be_visible()
    b.get_by_role('button',name='确认接任队长').click()
    b.locator('.team-switch').get_by_text('审批').wait_for()
    a.locator('.team-switch').get_by_text('群聊').click()
    send(a,'转让后的消息')
    own = b.locator('.trade-row').filter(has_text='转让后的消息')
    expect(own).to_contain_text('发起者',timeout=18000)
    b.screenshot(path='shots/team-handover.png')
    a.get_by_role('button',name='队伍详情').click()
    a.get_by_role('button',name='退出队伍').click()
    a.locator('.team-hall').wait_for()
    a.go_back()
    expect(a.locator('.team-public')).to_contain_text('申请加入')
    expect(a.locator('.ll-log')).to_have_count(0)
    sql("""UPDATE teams.person SET suspended=true WHERE account IN
        (SELECT id FROM app_account WHERE username='组队测试乙') AND current_database()='aihelper_test'""")
    b.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
    expect(b.locator('.ll-state').filter(has_text='无法访问组队')).to_be_visible()
    expect(b.locator('.ll-log')).to_have_count(0)
    print('PASS: team notification, approval, history, pin, author, reply/recall, task, mute, handover, leave and revocation')
