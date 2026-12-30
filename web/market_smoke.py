"""Isolated browser fixtures for the student market. All API traffic stays inside the page."""
from datetime import datetime
from pathlib import Path
import os
import sys
from urllib.parse import urlsplit
from playwright.sync_api import sync_playwright, expect

url = sys.argv[1]
assert url.startswith('http://127.0.0.1:')
now = int(datetime.now().timestamp() * 1000)
def person(id, name):
    return dict(id=id, name=name, student=True, label='本校')
me, peer = person('self','测试同学'), person('other','小林')
def thread(id, **kw):
    return dict(dict(id=id, item='lamp', peer=peer, selling=True, price=3200, state='pending',
        title='护眼台灯', blocked=False, mode='normal', folded=False, lastAt=now, lastId='m1', unread=1), **kw)

threads = [thread('hidden',mode='mute'), thread('blocked',blocked=True), thread('folded',folded=True)]
actions, reads, errors = [], [], []
def mock(route):
    req = route.request
    path = urlsplit(req.url).path.removeprefix('/student/api/v1')
    reads.append(path)
    data = {'items':[]}
    if path=='/me': data = dict(account='fixture',username=me['name'],isolated=True)
    elif path=='/school/profile/verification': data={'bound':True}
    elif path=='/notices': data=dict(items=[],activities=[],targeting=False)
    elif path in ('/school/exams','/school/scores'): data=[]
    elif path=='/school/schedule/snapshot': data=dict(weeks=[],version='0')
    elif path=='/market/inbox': data=dict(me=me,threads=threads,schoolsReady=True)
    elif path=='/market/pending':
        assert 'images=true' in req.url and 'thread=' in req.url
        data=dict(messages=[dict(id='m1',thread='new',text='你好，台灯还在吗？今晚能在图书馆面交吗？',at=now)],partial=False)
    elif path=='/market/items':
        data=dict(items=[dict(id='book',title='高等数学教材',seller=peer,price=1500,place='图书馆',
            description='书页整洁',category='学习用品',condition='九成新',createdAt=now)])
    elif path=='/market/action':
        body = req.post_data_json
        op = body['op']
        actions.append(op)
        assert op in ['read','accept','ask','send','ignore'],op
        data={'ok':True}
        if op=='ask':
            threads.append(thread('out',selling=False,unread=0,item='book',title='高等数学教材'))
            data.update(thread='out',id='m2',at=now+1)
        else:
            t=next(t for t in threads if t['id']==body['thread'])
            if op=='accept': t['state']='accepted'
            elif op=='ignore': threads.remove(t)
            elif op=='read':
                assert body['lastId']=='m1' and t['id']=='new'
                t['unread']=0
            elif op=='send':
                assert t['state']=='accepted'
                if 'photo' in body:
                    assert 'text' not in body and body['photo'].startswith('/9j/') and len(body['photo']) <= 699048
                    data.update(thread=t['id'],id='m5',at=now+3)
                else:
                    data.update(thread=t['id'],id='m3',at=now+2)
    route.fulfill(json=data)

path = os.environ.get('WEB_BROWSER')
with sync_playwright() as pw, pw.chromium.launch(executable_path=path,channel=None if path else 'msedge') as browser:
    page=browser.new_page(viewport={'width':1440,'height':900})
    page.set_default_timeout(4000)
    page.on('pageerror',lambda e:errors.append(e.name))
    page.route('**/student/api/v1/**',mock)
    page.add_init_script("sessionStorage.setItem('wxd:session','isolated-fixture')")
    page.clock.install()
    page.goto(url)
    expect(page.locator('.welcome')).to_be_visible()
    expect(page.locator('[title="消息中心"] i')).to_have_count(0)
    threads.append(thread('new',unread=0))
    page.clock.fast_forward(21000)
    expect(page.locator('[title="消息中心"] i')).to_have_count(1,timeout=3000)
    expect(page.locator('.market-alert')).to_contain_text('联系申请')
    assert '/market/pending' not in reads and not actions
    page.locator('[title="消息中心"]').click()
    expect(page.locator('.wi-inbox')).to_contain_text('收到联系申请')
    page.locator('.wi-inbox .market-notice').click()
    expect(page.locator('.market-chat')).to_contain_text('台灯还在吗')
    expect(page.locator('.market-threads button')).to_have_count(1)
    assert 'messages' in page.url
    expect(page.locator('.trade-picker')).to_have_count(0)
    page.get_by_role('button',name='同意联系',exact=True).click()
    page.get_by_placeholder('输入消息…').fill('还在，可以面交。')
    page.get_by_role('button',name='发送',exact=True).click()
    expect(page.locator('.ll-log')).to_contain_text('还在，可以面交。')
    avatars = page.locator('.ll-log .trade-avatar')
    expect(avatars).to_have_count(2)
    assert avatars.nth(0).bounding_box()['x'] < avatars.nth(1).bounding_box()['x']
    picker=page.locator('.trade-picker input')
    picture=Path(__file__).resolve().parents[1]/'Android/app/src/main/res/drawable-nodpi/frog.png'
    picker.set_input_files(picture)
    page.locator('.trade-preview').get_by_text('取消').click()
    assert actions.count('send')==1
    picker.set_input_files(picture)
    page.locator('.trade-preview').get_by_text('发送图片').click()
    page.get_by_role('button',name='查看聊天图片').click()
    expect(page.locator('dialog.trade-viewer')).to_be_visible()
    page.keyboard.press('Escape')
    expect(page.locator('dialog.trade-viewer')).not_to_be_visible()
    assert not page.evaluate("JSON.stringify(localStorage).includes('/9j/')")
    expect(page.locator('[title="消息中心"] i')).to_have_count(0)
    threads[3]['unread']=1
    page.clock.fast_forward(6000)
    expect(page.locator('[title="集市聊天"] .market-count')).to_have_count(0)
    page.wait_for_timeout(300)
    assert 'read' in actions
    threads.append(thread('second',title='全新羽毛球拍',peer=person('two','小陈'),lastId='m4',lastAt=now+5000))
    page.clock.fast_forward(6000)
    expect(page.locator('.market-threads button')).to_have_count(2)
    Path('shots').mkdir(exist_ok=True)
    page.screenshot(path='shots/market-chat.png')
    for width in [1440,390]:
        page.set_viewport_size(dict(width=width,height=855))
        form=page.locator('.market-chat .ll-write')
        assert form.evaluate("e=>e.scrollWidth<=e.clientWidth+1")
        for label in ['图片','发送']:
            assert form.get_by_role('button',name=label,exact=True).evaluate("""e=>{
                const range=document.createRange()
                range.selectNodeContents(e.lastChild)
                return range.getClientRects().length===1
            }"""),(width,label)
    page.set_viewport_size(dict(width=1440,height=900))
    page.locator('.market-threads button').filter(has_text='羽毛球拍').click()
    page.get_by_role('button',name='忽略申请').click()
    expect(page.locator('.market-threads button')).to_have_count(1)
    page.get_by_role('button',name='返回集市').click()
    page.get_by_text('高等数学教材',exact=True).first.click()
    page.get_by_label('联系内容').fill('请问还在吗')
    page.get_by_role('button',name='发送联系申请').click()
    expect(page.locator('.market-chat')).to_contain_text('等待卖家')
    expect(page.locator('.ll-log')).to_contain_text('请问还在吗')
    page.locator('.ll-log .own .chat-bubble').click(button='right')
    expect(page.get_by_role('menuitem',name='复制')).to_be_visible()
    expect(page.get_by_role('menuitem',name='撤回')).to_have_count(0)
    page.keyboard.press('Escape')
    page.locator('nav [title="首页"]').click()
    expect(page.locator('.welcome')).to_be_visible()
    page.locator('[title="集市聊天"]').click()
    page.locator('.market-threads button').filter(has_text='高等数学教材').click()
    expect(page.locator('.ll-log')).to_contain_text('请问还在吗')
    assert actions.count('ask')==actions.count('accept')==actions.count('ignore')==1 and actions.count('send')==2
    assert 'ack' not in actions and not errors, (actions,errors)
    assert not page.evaluate("JSON.stringify(localStorage).includes('还在')")
    for width in [1280,900,620]:
        page.set_viewport_size(dict(width=width,height=750))
        assert page.locator('main').evaluate("e=>e.scrollWidth<=e.clientWidth+1")
    print('PASS: isolated seller and buyer flows, scope, foreground notification, pending even without unread, read, accept, ignore, send, mobile relay retained and responsive chat')
